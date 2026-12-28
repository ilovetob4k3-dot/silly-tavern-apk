// Smaller parts: full-screen toggle, reply details, message box out of the way, entry buttons.
// Ported from TauriTavern 2.5.1 (AGPL-3.0): scripts/message-generation-info.js, scripts/chat-input-focus.js.
import { ctx, el, guard, icon, native, readDevice, saveSynced, synced } from './core.js';
import { openSettings } from './settings.js';
import { renderShortcuts } from './shortcuts.js';

// ------------------------------------------------------------- full screen

function addFullscreenToggle() {
    const menu = document.querySelector('#options .options-content');
    if (!menu || !native.setFullscreen || document.getElementById('option_toggle_fullscreen')) return;
    const item = el('a', { id: 'option_toggle_fullscreen' }, el('i.fa-lg.fa-solid.fa-expand'), el('span', {}, 'Toggle Fullscreen'));
    item.addEventListener('click', () => {
        document.getElementById('options_button')?.click(); // SillyTavern closes its own menu
        native.setFullscreen(!native.isFullscreen());
    });
    (document.getElementById('option_jiuguan_app') ?? menu.firstChild).after(item);
}

// ------------------------------------------------------------ reply details

const counted = new WeakMap(); // message -> { text, tokens }

async function tokensOf(message) {
    if (message.extra?.token_count > 0) return message.extra.token_count;
    const known = counted.get(message);
    if (known?.text === message.mes) return known.tokens;
    const tokens = await ctx().getTokenCountAsync(String(message.mes || ''), 0);
    counted.set(message, { text: message.mes, tokens });
    return tokens;
}

export async function describeReply(message, wanted) {
    if (!message || message.is_user || message.is_system) return { first: '', rate: '' };
    const first = message.extra?.time_to_first_token;
    const seconds = (Date.parse(message.gen_finished) - Date.parse(message.gen_started)) / 1000;
    let rate = '';
    if (wanted.tokenRate && seconds > 0) {
        const tokens = await tokensOf(message);
        if (tokens > 0) rate = `${(tokens / seconds).toFixed(1)} token/s`;
    }
    return { first: wanted.firstToken && first > 0 ? `TTFT ${(first / 1000).toFixed(1)}s` : '', rate };
}

let detailRun = 0;
async function showDetails() {
    const run = ++detailRun;
    const wanted = synced().replyInfo;
    if (!wanted.firstToken && !wanted.tokenRate) {
        document.querySelectorAll('.jg-reply-info').forEach(node => node.remove());
        return;
    }
    const { chat } = ctx();
    // newest first: those are the ones on screen
    for (const node of Array.from(document.querySelectorAll('#chat > .mes')).reverse()) {
        const text = await describeReply(chat[Number(node.getAttribute('mesid'))], wanted);
        if (run !== detailRun) return;
        const parts = [
            ['jg-reply-ttft', 'Time to first streamed result', text.first],
            ['jg-reply-rate', 'Average generation speed: locally counted tokens divided by total generation time', text.rate],
        ];
        for (const [cls, title, value] of parts) {
            let info = node.querySelector(`.${cls}`);
            if (!value) {
                info?.remove();
                continue;
            }
            if (!info) {
                const line = node.querySelector('.ch_name .alignItemsBaseline');
                if (!line) continue;
                info = el(`small.jg-reply-info.${cls}`, { title });
                line.append(info);
            }
            if (info.textContent !== value) info.textContent = value;
        }
    }
}

function installReplyDetails() {
    const { eventSource, eventTypes } = ctx();
    let queued = 0;
    const later = () => {
        clearTimeout(queued);
        queued = setTimeout(() => void showDetails().catch(error => console.warn('[酒馆] reply details', error)), 150);
    };
    for (const type of ['CHAT_CHANGED', 'CHARACTER_MESSAGE_RENDERED', 'MESSAGE_SWIPED', 'MESSAGE_UPDATED', 'MESSAGE_DELETED', 'MORE_MESSAGES_LOADED', 'GENERATION_ENDED']) {
        if (eventTypes[type]) eventSource.on(eventTypes[type], later);
    }
    const after = document.getElementById('messageTimerEnabled')?.closest('label');
    if (after) {
        const toggle = (key, id, label, title) => {
            const input = el('input', { id, type: 'checkbox', checked: synced().replyInfo[key] });
            input.addEventListener('input', () => {
                synced().replyInfo[key] = input.checked;
                saveSynced();
                later();
            });
            const row = el('label.checkbox_label', { title }, input, el('small', {}, label));
            row.setAttribute('for', id);
            return row;
        };
        after.after(
            toggle('firstToken', 'jg_reply_first', 'Time to First Token', 'Time to first streamed result'),
            toggle('tokenRate', 'jg_reply_rate', 'Token Rate', 'Average generation speed: locally counted tokens divided by total generation time'),
        );
    }
    later();
}

// ------------------------------------- message box gives way while editing

function installInputYield() {
    const chat = document.getElementById('chat');
    const mark = (event) => {
        const holdsText = event.type === 'focusin' && event.target.matches(':read-write') && readDevice().hideInputWhileEditing;
        chat.toggleAttribute('data-jg-text-focus', holdsText);
    };
    chat.addEventListener('focusin', mark);
    chat.addEventListener('focusout', mark);
}

// ---------------------------------------------------- App Settings buttons

function addSettingsButtons() {
    const row = document.querySelector('#user-settings-block [name="UserSettingsRowTwo"]');
    row?.prepend(el('div.flex-container', { id: 'jg_settings' },
        el('div.margin0.menu_button_icon.menu_button', { id: 'jg_settings_button', title: 'App Settings', onclick: () => void guard(openSettings) },
            icon('fa-gear'), el('span', {}, 'App Settings'))));
    // The ☰ menu's entry opens this screen; it leads on to the phone and server settings.
    window.__jiuguanOpenSettings = () => void guard(openSettings);
}

export function installExtras() {
    for (const part of [renderShortcuts, addFullscreenToggle, installReplyDetails, installInputYield, addSettingsButtons]) {
        try {
            part();
        } catch (error) {
            console.error('[酒馆]', part.name, error);
        }
    }
}
