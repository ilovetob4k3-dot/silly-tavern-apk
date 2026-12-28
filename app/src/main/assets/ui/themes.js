// Theme per character, group or chat, and day/night themes and wallpapers.
// Ported from TauriTavern 2.5.1 (AGPL-3.0): scripts/power-user.js, scripts/theme-binding-policy.js,
// tauri/main/services/dynamic-theme/install.js. TauriTavern changes SillyTavern's own files for this;
// here it goes through SillyTavern's theme picker, so themes, Moonlit Echoes and other extensions
// see an ordinary theme change.
import { ctx, el, native, saveSynced, synced } from './core.js';

let picker = null;      // SillyTavern's own theme <select>
let lastKnown = '';     // the theme after our last look, to notice changes made elsewhere
let replaced = '';      // the default theme that a pick made in this chat took over from

const currentTheme = () => String(ctx().powerUserSettings.theme || '');
export const themeNames = () => Array.from(picker?.options ?? [], option => option.value).filter(Boolean);

function pickTheme(name) {
    if (currentTheme() === name) return;
    picker.value = name;
    window.jQuery(picker).trigger('change');
    lastKnown = name;
}

/** The person picked another theme by hand (picker, /theme, an extension): that is the new default. */
function noticeManualChange() {
    const now = currentTheme();
    if (now === lastKnown) return;
    lastKnown = now;
    const own = synced();
    replaced ||= own.themeFallback;
    own.themeFallback = now;
    own.themeApplied = '';
}

function entity() {
    const context = ctx();
    if (context.groupId) return { kind: 'groups', id: String(context.groupId), label: 'Group' };
    const avatar = context.characters[context.characterId]?.avatar;
    return avatar ? { kind: 'characters', id: avatar, label: 'Character' } : null;
}

/** First theme that exists, in the order chat, character or group, default. */
export function resolveTheme(candidates, available) {
    const missing = [];
    for (const name of candidates) {
        if (!name) continue;
        if (available.includes(name)) return { name, missing };
        missing.push(name);
    }
    return { name: '', missing };
}

function applyForContext() {
    noticeManualChange();
    const context = ctx();
    const own = synced();
    const who = entity();
    const bound = [
        context.getCurrentChatId() ? context.chatMetadata.theme : undefined,
        who ? own.themeBindings[who.kind][who.id] : undefined,
    ];
    const fallback = own.themeFallback || currentTheme();
    const { name, missing } = resolveTheme([...bound, fallback], themeNames());
    if (missing.length) {
        window.toastr?.warning(`This theme isn't installed any more: ${missing.join(', ')}`, 'Theme Binding');
    }
    if (name && name !== currentTheme()) {
        own.themeFallback = fallback;
        own.themeApplied = name === fallback ? '' : name;
        pickTheme(name);
        saveSynced();
    }
    updateButtons();
}

async function toggleBinding(scope) {
    const context = ctx();
    const own = synced();
    const who = entity();
    const name = currentTheme();
    noticeManualChange();
    let owner, key;
    if (scope === 'chat' && context.getCurrentChatId()) [owner, key] = [context.chatMetadata, 'theme'];
    else if (scope === 'entity' && who) [owner, key] = [own.themeBindings[who.kind], who.id];
    else return;
    const removing = owner[key] === name;
    if (removing) delete owner[key];
    else {
        owner[key] = name;
        // Picking a theme here and binding it means "this theme, for this one": elsewhere the theme
        // from before the pick stays.
        if (replaced && themeNames().includes(replaced)) own.themeFallback = replaced;
        own.themeFallback ||= name;
    }
    replaced = '';
    if (scope === 'chat') await context.saveMetadata();
    // the bound theme is showing right now, so a restart must not take it for the new default
    own.themeApplied = removing || own.themeFallback === name ? '' : name;
    saveSynced();
    applyForContext();
    window.toastr?.[removing ? 'info' : 'success'](removing ? 'Theme binding removed.' : 'Current theme bound.', 'Theme Binding');
}

// ------------------------------------------------------------------ buttons

let buttons = null;

function bindButton(id, title, scope) {
    return el('button.menu_button.menu_button_icon.margin0', {
        id, type: 'button', title, onclick: () => void toggleBinding(scope).catch(error => window.toastr?.error(String(error), 'Theme Binding')),
    }, el('i.fa-solid.fa-unlock.fa-fw'), el('span', {}, scope === 'chat' ? 'Chat' : 'Character'));
}

function addButtons() {
    const row = picker.closest('.flex-container');
    if (!row || document.getElementById('theme_bindings')) return;
    buttons = {
        entity: bindButton('theme_bind_character', 'Bind the current theme to this character or group. Click again while it is active to remove the binding.', 'entity'),
        chat: bindButton('theme_bind_chat', 'Bind the current theme to this chat. Click again while it is active to remove the binding.', 'chat'),
    };
    row.after(el('div.flex-container.flexnowrap.alignitemscenter', { id: 'theme_bindings' }, el('span', {}, 'Bind:'), buttons.entity, buttons.chat));
    updateButtons();
}

function updateButtons() {
    if (!buttons) return;
    const context = ctx();
    const who = entity();
    const show = (button, enabled, bound) => {
        const active = enabled && !!bound && bound === currentTheme();
        button.disabled = !enabled;
        button.setAttribute('aria-pressed', String(active));
        button.classList.toggle('active', active);
        const lock = button.querySelector('i');
        lock.classList.toggle('fa-lock', active);
        lock.classList.toggle('fa-unlock', !active);
    };
    buttons.entity.querySelector('span').textContent = who?.label ?? 'Character';
    show(buttons.entity, !!who, who && synced().themeBindings[who.kind][who.id]);
    const chat = !!context.getCurrentChatId();
    show(buttons.chat, chat, chat && context.chatMetadata.theme);
}

// ---------------------------------------------------------------- day / night

let night = false;

export async function listWallpapers() {
    const response = await fetch('/api/backgrounds/all', { method: 'POST', headers: ctx().getRequestHeaders(), body: '{}' });
    if (!response.ok) throw new Error(`Could not read the wallpapers (HTTP ${response.status})`);
    const { images } = await response.json();
    return images.map(image => (typeof image === 'string' ? image : image.filename)).filter(Boolean);
}

export async function currentWallpaper() {
    const { background_settings } = await import('/scripts/backgrounds.js');
    return String(background_settings.name || '');
}

async function applyWallpaper(name) {
    const { background_settings, getBackgroundPath, loadBackgroundSettings } = await import('/scripts/backgrounds.js');
    if (background_settings.name === name) return;
    if (!(await listWallpapers()).includes(name)) throw new Error(`This wallpaper isn't there any more: ${name}`);
    // SillyTavern's own path for a saved background: it keeps a wallpaper locked to the open chat
    loadBackgroundSettings({ background: { ...background_settings, name, url: `url("${getBackgroundPath(name)}")` } });
}

export async function syncDynamic() {
    const own = synced();
    const dynamic = own.dynamicTheme;
    if (dynamic.themeEnabled) {
        const target = night ? dynamic.nightTheme : dynamic.dayTheme;
        if (target && themeNames().includes(target)) {
            noticeManualChange();
            if (own.themeFallback !== target) {
                own.themeFallback = target;
                saveSynced();
            }
            applyForContext();
        } else if (target) {
            window.toastr?.warning(`This theme isn't installed any more: ${target}`, 'Dynamic Theme');
        }
    }
    if (dynamic.wallpaperEnabled) {
        const target = night ? dynamic.nightWallpaper : dynamic.dayWallpaper;
        if (target) await applyWallpaper(target);
    }
}

const logged = (promise) => promise.catch(error => {
    console.error('[酒馆] dynamic theme', error);
    window.toastr?.warning(String(error?.message || error), 'Dynamic Theme & Wallpaper');
});

// ------------------------------------------- the app's own screens, same colours

/** Any CSS colour as #rrggbb, laid over `under` when it is see-through. */
function solid(css, under = '#171717') {
    const pen = Object.assign(document.createElement('canvas'), { width: 1, height: 1 }).getContext('2d');
    for (const colour of [under, css]) {
        pen.fillStyle = colour;
        pen.fillRect(0, 0, 1, 1);
    }
    return '#' + Array.from(pen.getImageData(0, 0, 1, 1).data.slice(0, 3), part => part.toString(16).padStart(2, '0')).join('');
}

function shareColors() {
    if (!native.themeColors) return;
    const style = getComputedStyle(document.body); // <body>, where OLED black replaces the theme's backgrounds
    const read = (name) => style.getPropertyValue(`--SmartTheme${name}`).trim();
    const background = solid(read('BlurTintColor'));
    native.themeColors(background, solid(read('BodyColor'), background), solid(read('QuoteColor'), background), solid(read('BorderColor'), background));
}

// ------------------------------------------------------------------- install

export function installThemes() {
    picker = document.getElementById('themes');
    if (!picker) throw new Error('SillyTavern\'s theme picker was not found');
    const context = ctx();
    const { eventSource, eventTypes } = context;
    const own = synced();
    // Closed while a bound theme was showing: that is not the person's default theme.
    lastKnown = currentTheme();
    if (!own.themeFallback || own.themeApplied !== lastKnown) own.themeFallback = lastKnown;

    addButtons();
    window.jQuery(picker).on('change', () => queueMicrotask(() => {
        noticeManualChange();
        updateButtons();
    }));
    eventSource.on(eventTypes.CHAT_CHANGED, () => {
        noticeManualChange();
        replaced = '';
        applyForContext();
    });
    eventSource.on(eventTypes.THEME_UPDATED, updateButtons);
    eventSource.on(eventTypes.THEME_UPDATED, shareColors);
    window.addEventListener('jiuguan:device', shareColors);
    shareColors();
    eventSource.on(eventTypes.CHARACTER_RENAMED, (oldAvatar, newAvatar) => {
        const { characters } = synced().themeBindings;
        if (!Object.hasOwn(characters, oldAvatar)) return;
        characters[newAvatar] = characters[oldAvatar];
        delete characters[oldAvatar];
        saveSynced();
    });
    eventSource.on(eventTypes.CHARACTER_DELETED, ({ character } = {}) => {
        const { characters } = synced().themeBindings;
        if (!character?.avatar || !Object.hasOwn(characters, character.avatar)) return;
        delete characters[character.avatar];
        saveSynced();
    });

    // A WebView always answers "dark" to prefers-color-scheme here (it follows the app's own theme,
    // which is dark), so the app says what the phone is set to.
    night = !!native.nightMode?.();
    window.__jiuguanNight = (value) => {
        if (night === !!value) return;
        night = !!value;
        void logged(syncDynamic());
    };
    applyForContext();
    void logged(syncDynamic());
}
