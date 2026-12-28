// The App Settings screen.
// Layout, wording and styles from TauriTavern 2.5.1 (AGPL-3.0): scripts/tauri/setting/settings-app/
// and scripts/tauri/setting/setting-panel/, written without React and with the options this app has.
import { ctx, el, guard, icon, message, native, panelPopup, readDevice, saveSynced, synced, writeDevice } from './core.js';
import { manageShortcuts } from './shortcuts.js';
import { currentWallpaper, listWallpapers, syncDynamic, themeNames } from './themes.js';

const HELP = {
    chatThinning: ['Light Chat Thinning',
        'Messages outside the screen are skipped until you scroll near them, so long chats open and scroll faster.',
        'Messages stay in the page: searching, editing and extensions work as before.'],
    menuThinning: ['Menu Thinning',
        'Some style rules make the browser search the whole page, closed menus included, after every change. This answers those searches once, so closed menus stop slowing the chat down.',
        'Nothing is removed from the page. Takes effect after reload.'],
    fullscreenEditor: ['Full-screen Message Editor',
        'A small corner arrow appears in the message box once your message reaches three lines. It opens a full-screen editor.',
        'Your text goes back to the message box when you close it.'],
    editorTools: ['Editor Tools',
        'Adds undo, redo, find and replace, and copy to the full-screen editor.',
        'Some message box features, such as macro autocomplete, are not available in it. Turn this off for a plain text box.'],
    hideInputWhileEditing: ['Hide Message Box While Editing',
        'While you edit a message in the chat, the message box moves out of the way so more of the message fits above the keyboard.'],
    oled: ['OLED Pure Black Background',
        'Use pure black backgrounds and hide wallpaper on this device, keeping theme text and accent colors.'],
    dynamicTheme: ['Dynamic Theme & Wallpaper',
        'Day = your phone\'s light mode. Night = your phone\'s dark mode.',
        'A theme bound to the open chat, character or group, and a wallpaper locked to a chat, stay as they are.'],
};

// --------------------------------------------------------------- components

export function section(title, iconName, ...children) {
    return el('section.jg-settings-section', { 'aria-label': title },
        el('div.jg-settings-section-title', {}, icon(iconName), el('b', {}, title)),
        el('div.jg-settings-section-body', {}, children));
}

export function row(label, control, topic) {
    return el('div.jg-settings-row', {},
        el('div.jg-settings-label-line', {}, el('span', {}, label),
            topic && el('button.jg-settings-icon-button', { type: 'button', title: 'Learn more', onclick: () => void message(...HELP[topic]) }, icon('fa-circle-question'))),
        el('div.jg-settings-control', {}, control));
}

export function toggle(label, checked, onChange) {
    const input = el('input', { type: 'checkbox', checked, 'aria-label': label });
    input.addEventListener('change', () => onChange(input.checked));
    return el('label.jg-settings-switch', {}, input, el('span.jg-settings-switch-track', { ariaHidden: 'true' }));
}

function select(label, value, options, onChange) {
    const known = value && !options.includes(value) ? [...options, value] : options; // a removed theme stays visible
    const node = el('select.text_pole.jg-settings-select', { 'aria-label': label }, known.map(option => el('option', { value: option }, option)));
    node.value = value;
    node.addEventListener('change', () => onChange(node.value));
    return node;
}

function action(label, iconName, onClick) {
    return el('button.menu_button.menu_button_icon.jg-settings-action-button', { type: 'button', title: label, onclick: () => void guard(onClick) }, icon(iconName), el('span', {}, label));
}

const thumbnail = (name) => (/\.(mp4|webm)$/i.test(name) ? '' : `url("${ctx().getThumbnailUrl('bg', name)}")`);

async function chooseWallpaper(names, current) {
    const { callGenericPopup, POPUP_TYPE, POPUP_RESULT } = ctx();
    if (!names.length) return void await message('No backgrounds available');
    let chosen = names.includes(current) ? current : names[0];
    const grid = el('div.jg-wallpaper-picker');
    const mark = () => grid.childNodes.forEach(node => node.classList.toggle('is-selected', node.title === chosen));
    grid.append(...names.map(name => el('button.jg-wallpaper-picker-item', { type: 'button', title: name, onclick: () => { chosen = name; mark(); } },
        el('span.jg-wallpaper-picker-thumb', { style: `background-image: ${thumbnail(name).replaceAll('"', '\'')}` }),
        el('span.jg-wallpaper-picker-label', {}, name))));
    mark();
    const result = await callGenericPopup(grid, POPUP_TYPE.CONFIRM, '', { okButton: 'Select', cancelButton: 'Cancel', allowVerticalScrolling: true, wide: true });
    return result === POPUP_RESULT.AFFIRMATIVE ? chosen : undefined;
}

// ------------------------------------------------------------------- screen

function dynamicSection(draft, wallpapers, wallpaperNow) {
    const themes = themeNames();
    const summary = el('small');
    const details = el('details.jg-settings-disclosure');
    const controls = {};

    const refresh = () => {
        const themeText = draft.themeEnabled ? [draft.dayTheme, draft.nightTheme].filter(Boolean).join(' / ') || 'Enabled' : 'Off';
        summary.textContent = `${themeText} · ${draft.wallpaperEnabled ? 'Enabled' : 'Off'}`;
        for (const key of ['dayTheme', 'nightTheme']) {
            controls[key].disabled = !draft.themeEnabled;
            controls[key].value = draft[key];
        }
        for (const key of ['dayWallpaper', 'nightWallpaper']) {
            const button = controls[key];
            button.disabled = !draft.wallpaperEnabled;
            button.title = draft[key] || 'Choose Wallpaper';
            const [swatch, label] = button.children;
            swatch.style.backgroundImage = draft[key] ? thumbnail(draft[key]) : '';
            swatch.replaceChildren(...(draft[key] ? [] : [icon('fa-image')]));
            label.textContent = button.title;
        }
    };
    for (const [key, label] of [['dayTheme', 'Day Theme'], ['nightTheme', 'Night Theme']]) {
        controls[key] = select(label, draft[key], themes, (value) => { draft[key] = value; refresh(); });
    }
    for (const key of ['dayWallpaper', 'nightWallpaper']) {
        controls[key] = el('button.jg-settings-wallpaper-button', {
            type: 'button',
            onclick: () => void guard(async () => {
                const chosen = await chooseWallpaper(wallpapers, draft[key]);
                if (chosen) draft[key] = chosen;
                refresh();
            }),
        }, el('span.jg-settings-wallpaper-swatch'), el('span.jg-settings-wallpaper-label'), icon('fa-chevron-right'));
    }
    const enableThemes = toggle('Enable Theme Switching', draft.themeEnabled, (on) => {
        draft.themeEnabled = on;
        if (on) {
            draft.dayTheme ||= ctx().powerUserSettings.theme || themes[0] || '';
            draft.nightTheme ||= ctx().powerUserSettings.theme || themes[0] || '';
        }
        refresh();
    });
    const enableWallpapers = toggle('Enable Wallpaper Switching', draft.wallpaperEnabled, (on) => {
        draft.wallpaperEnabled = on;
        if (on) {
            const start = wallpapers.includes(wallpaperNow) ? wallpaperNow : wallpapers[0] || '';
            draft.dayWallpaper ||= start;
            draft.nightWallpaper ||= start;
        }
        refresh();
    });
    details.append(
        el('summary', {}, el('span', {}, 'Dynamic Theme & Wallpaper'), el('span.jg-settings-summary-meta', {}, summary, icon('fa-chevron-down'))),
        el('div.jg-settings-disclosure-body', {},
            row('Enable Theme Switching', enableThemes, 'dynamicTheme'),
            row('Day Theme', controls.dayTheme),
            row('Night Theme', controls.nightTheme),
            row('Enable Wallpaper Switching', enableWallpapers),
            row('Day Wallpaper', controls.dayWallpaper),
            row('Night Wallpaper', controls.nightWallpaper),
            el('small.jg-settings-section-note', {}, 'Follows your phone\'s light and dark mode.')));
    refresh();
    return details;
}

export async function openSettings() {
    if (document.getElementById('jg_app_settings')) return;
    const { POPUP_RESULT } = ctx();
    const before = readDevice();
    const device = { ...before };
    const own = synced();
    const dynamic = { ...own.dynamicTheme };
    const [wallpapers, wallpaperNow] = await Promise.all([listWallpapers(), currentWallpaper()]);
    const option = (label, key) => row(label, toggle(label, device[key], (on) => { device[key] = on; }), HELP[key] && key);

    let popup = null;
    // these leave the screen, so what was changed is saved first
    const leaveFor = (open) => async () => {
        await popup.complete(POPUP_RESULT.AFFIRMATIVE);
        await open();
    };

    const root = el('div.jg-settings-root', { id: 'jg_app_settings' },
        el('header.jg-settings-header', {}, el('b', {}, 'App Settings')),
        section('Interface', 'fa-display',
            option('Full-screen Message Editor', 'fullscreenEditor'),
            option('Editor Tools', 'editorTools'),
            option('Hide Message Box While Editing', 'hideInputWhileEditing')),
        section('Performance', 'fa-gauge-high',
            option('Light Chat Thinning', 'chatThinning'),
            option('Menu Thinning', 'menuThinning')),
        section('Appearance', 'fa-palette',
            option('OLED Pure Black Background', 'oled'),
            dynamicSection(dynamic, wallpapers, wallpaperNow)),
        section('Phone & Server', 'fa-mobile-screen-button',
            el('div.jg-settings-action-grid', {},
                action('Phone & Server Settings', 'fa-up-right-from-square', leaveFor(() => native.openSettings()))),
            el('small.jg-settings-section-note', {}, 'Display, notifications, backups, updates, API key and network options.')),
        section('Tools', 'fa-code',
            el('div.jg-settings-action-grid', {},
                action('Manage Quick Access', 'fa-magic-wand-sparkles', manageShortcuts),
                native.openLogs && action('Server Logs', 'fa-server', leaveFor(() => native.openLogs())),
                action('Reload Page', 'fa-arrows-rotate', leaveFor(() => window.location.reload())))));

    popup = panelPopup(root, { okButton: 'Save', cancelButton: 'Close' });
    if (await popup.show() !== POPUP_RESULT.AFFIRMATIVE) return;

    // shortcuts are saved by their own popup, possibly while this one was open
    const { shortcuts, ...rest } = device;
    writeDevice(rest);
    window.dispatchEvent(new Event('jiuguan:device'));
    if (JSON.stringify(dynamic) !== JSON.stringify(own.dynamicTheme)) {
        own.dynamicTheme = dynamic;
        saveSynced();
        await syncDynamic();
    }
    if (before.menuThinning !== device.menuThinning) window.toastr?.info('Menu Thinning changes after you reload the page.', 'App Settings');
}
