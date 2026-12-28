// The app's extra screens for SillyTavern. Loaded by taverndroid.js into SillyTavern's own page,
// unless "Standard look" is on in the app's settings. See docs/EXTRA_SCREENS.md.
import { applyDeviceClasses, readDevice } from './core.js';
import { installEditor } from './editor.js';
import { installExtras } from './extras.js';
import { installMenuThinning } from './thin.js';
import { installThemes } from './themes.js';

const PARTS = { installMenuThinning, installThemes, installEditor, installExtras };

function install() {
    const device = readDevice();
    applyDeviceClasses(device);
    const failed = [];
    for (const [name, part] of Object.entries(PARTS)) {
        if (name === 'installMenuThinning' && !device.menuThinning) continue;
        try {
            part();
        } catch (error) {
            // one part that doesn't fit this SillyTavern must not take the others, or the page, with it
            failed.push(name);
            console.error('[酒馆]', name, error);
        }
    }
    document.documentElement.dataset.jgScreens = failed.length ? `without ${failed.join(' ')}` : 'ready';
}

// getContext() throws while SillyTavern is still starting; APP_READY fires for late listeners too.
(function wait() {
    let context = null;
    try {
        context = window.SillyTavern?.getContext?.();
    } catch {
        // not yet
    }
    if (!context?.eventSource) return void setTimeout(wait, 100);
    context.eventSource.on(context.eventTypes.APP_READY, install);
})();
