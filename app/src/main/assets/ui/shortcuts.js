// Quick access: the person's own entries at the top of the wand menu.
// Ported from TauriTavern 2.5.1 (AGPL-3.0): scripts/tauri/setting/extension-menu-shortcuts.js.
import { ctx, el, guard, native, panelPopup, readDevice, writeDevice } from './core.js';
import { openSettings, row, section, toggle } from './settings.js';

const SHORTCUTS = [
    { id: 'settings', label: 'App Settings', icon: 'fa-gear', open: () => openSettings() },
    { id: 'phone', label: 'Phone & Server Settings', icon: 'fa-mobile-screen-button', open: () => native.openSettings() },
    { id: 'logs', label: 'Server Logs', icon: 'fa-server', open: () => native.openLogs?.() },
    { id: 'fullscreen', label: 'Toggle Fullscreen', icon: 'fa-expand', open: () => native.setFullscreen?.(!native.isFullscreen?.()) },
    { id: 'reload', label: 'Reload Page', icon: 'fa-arrows-rotate', open: () => window.location.reload() },
];

export function renderShortcuts() {
    const menu = document.getElementById('extensionsMenu');
    if (!menu) return;
    let box = document.getElementById('jg_shortcuts');
    if (!box) {
        box = el('div.extension_container', { id: 'jg_shortcuts' });
        menu.prepend(box);
    }
    const chosen = readDevice().shortcuts;
    box.replaceChildren(...SHORTCUTS.filter(({ id }) => chosen.includes(id)).map(shortcut =>
        el('div.list-group-item.flex-container.flexGap5.interactable', { id: `jg_shortcut_${shortcut.id}`, role: 'button', tabIndex: 0, onclick: () => void guard(shortcut.open) },
            el(`div.fa-fw.fa-solid.${shortcut.icon}.extensionsMenuExtensionButton`), el('span', {}, shortcut.label))));
}

export async function manageShortcuts() {
    const { POPUP_RESULT } = ctx();
    const chosen = new Set(readDevice().shortcuts);
    const root = el('div.jg-settings-root', {},
        el('header.jg-settings-header', {}, el('b', {}, 'Quick Access Menu')),
        el('small.jg-settings-section-note', {}, 'Choose what appears at the top of the wand menu beside the message box.'),
        section('Shortcuts', 'fa-magic-wand-sparkles', SHORTCUTS.map(({ id, label }) =>
            row(label, toggle(label, chosen.has(id), (on) => { on ? chosen.add(id) : chosen.delete(id); })))));
    if (await panelPopup(root, { okButton: 'Save', cancelButton: 'Cancel' }).show() !== POPUP_RESULT.AFFIRMATIVE) return;
    writeDevice({ shortcuts: SHORTCUTS.map(({ id }) => id).filter(id => chosen.has(id)) });
    renderShortcuts();
}
