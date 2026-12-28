// The app's extra screens: shared helpers.
// Everything here talks to SillyTavern through SillyTavern.getContext() and the page itself, so the
// screens keep working when SillyTavern is updated from inside the app.

export const native = window.TavernDroidNative;
export const ctx = () => window.SillyTavern.getContext();

/** Class of the full-height panel popup (ui.css). */
export const PANEL_POPUP = 'jg-panel-popup';

// ---------------------------------------------------------------- settings
// "Device" settings belong to this phone and are needed before SillyTavern has loaded; the app's
// page script (taverndroid.js) reads the same key. "Synced" settings live in SillyTavern's own
// settings, so its backups and the app's data export carry them.

const DEVICE_KEY = 'jiuguan:screens';
export const DEVICE_DEFAULTS = Object.freeze({
    oled: false,
    chatThinning: true,
    menuThinning: true,
    fullscreenEditor: true,
    editorTools: true,
    hideInputWhileEditing: true,
    shortcuts: ['logs', 'reload'],
});

export function readDevice() {
    let stored = {};
    try {
        stored = JSON.parse(localStorage.getItem(DEVICE_KEY) || '{}') || {};
    } catch {
        // unreadable or blocked storage: the defaults apply
    }
    return { ...DEVICE_DEFAULTS, ...stored };
}

export function writeDevice(patch) {
    const next = { ...readDevice(), ...patch };
    localStorage.setItem(DEVICE_KEY, JSON.stringify(next));
    applyDeviceClasses(next);
    return next;
}

export function applyDeviceClasses(device) {
    const list = document.documentElement.classList;
    list.toggle('tt-oled-background', !!device.oled);
    list.toggle('jg-chat-thin', !!device.chatThinning);
}

const SYNCED_KEY = 'jiuguan_app';
const SYNCED_DEFAULTS = {
    dynamicTheme: {
        themeEnabled: false, dayTheme: '', nightTheme: '',
        wallpaperEnabled: false, dayWallpaper: '', nightWallpaper: '',
    },
    themeBindings: { characters: {}, groups: {} },
    themeFallback: '',
    themeApplied: '',
    replyInfo: { firstToken: false, tokenRate: false },
};

/** The live object inside SillyTavern's settings. Change it, then call saveSynced(). */
export function synced() {
    const all = ctx().extensionSettings;
    const own = all[SYNCED_KEY] ??= {};
    for (const [key, value] of Object.entries(SYNCED_DEFAULTS)) {
        if (value && typeof value === 'object') own[key] = Object.assign(structuredClone(value), own[key]);
        else own[key] ??= value;
    }
    return own;
}

export const saveSynced = () => ctx().saveSettingsDebounced();

// -------------------------------------------------------------------- page

/** el('div.a.b', { title: 'x', onclick }, child, 'text') */
export function el(spec, props = {}, ...children) {
    const [tag, ...classes] = spec.split('.');
    const node = document.createElement(tag);
    if (classes.length) node.className = classes.join(' ');
    for (const [key, value] of Object.entries(props)) {
        if (value === undefined || value === null) continue;
        if (key.startsWith('on')) node.addEventListener(key.slice(2), value);
        else if (key === 'dataset') Object.assign(node.dataset, value);
        else if (key in node && key !== 'list') node[key] = value;
        else node.setAttribute(key, value);
    }
    node.append(...children.flat(Infinity).filter(child => child !== null && child !== undefined && child !== false));
    return node;
}

export const icon = (name) => el(`i.fa-solid.${name}`, { ariaHidden: 'true' });

/** Everything that can fail while a person is tapping reports here instead of failing silently. */
export async function guard(action) {
    try {
        return await action();
    } catch (error) {
        console.error('[酒馆]', error);
        window.toastr?.error(String(error?.message || error), 'App settings');
        return undefined;
    }
}

export async function message(title, ...lines) {
    const { callGenericPopup, POPUP_TYPE } = ctx();
    const body = el('div.flex-container.flexFlowColumn', { style: 'gap: 10px' }, el('b', {}, title), lines.map(line => el('div', {}, line)));
    await callGenericPopup(body, POPUP_TYPE.TEXT, '', { okButton: 'Close', allowVerticalScrolling: true });
}

export function panelPopup(content, options) {
    const { Popup, POPUP_TYPE } = ctx();
    const popup = new Popup(content, POPUP_TYPE.CONFIRM, '', { allowVerticalScrolling: true, ...options });
    popup.dlg.classList.add(PANEL_POPUP);
    return popup;
}
