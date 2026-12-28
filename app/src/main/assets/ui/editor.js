// Full-screen editor for the message box.
// Ported from TauriTavern 2.5.1 (AGPL-3.0): scripts/chat-input-fullscreen-editor.js and
// scripts/tauri/codemirror-editor.js. Text goes back to the message box when the editor closes.
import { ctx, el, icon, readDevice } from './core.js';

const VISIBLE_ROWS = 3;
let bundle = null;

const pixels = (value) => Number.parseFloat(value) || 0;

/** Undo, redo, search and copy around the text (CodeMirror). Returns null when it can't be shown. */
async function mountTools(source, signal, onChange) {
    if (!readDevice().editorTools) return null;
    bundle ??= await import('./editor.bundle.js');
    if (signal.aborted) return null;
    const style = getComputedStyle(source);
    const wrapper = el('div.jg-codemirror');
    Object.assign(wrapper.style, { font: style.font, textAlign: style.textAlign });
    const selection = source.selectionDirection === 'backward'
        ? { anchor: source.selectionEnd, head: source.selectionStart }
        : { anchor: source.selectionStart, head: source.selectionEnd };
    const view = bundle.createCodeMirrorView(wrapper, {
        isolated: true, // in a shadow root: SillyTavern's style rules never look inside it
        doc: source.value,
        readOnly: false,
        ariaLabel: 'Send a message',
        placeholder: source.placeholder,
        selection,
        onChange,
        async onCopy(text) {
            await navigator.clipboard.writeText(text);
            window.toastr?.info('Copied!', '', { timeOut: 1500 });
        },
    });
    source.after(wrapper);
    source.style.display = 'none';
    view.focus();
    return {
        flush() {
            source.value = view.getValue();
            const { from, to, anchor, head } = view.getSelection();
            source.setSelectionRange(from, to, anchor > head ? 'backward' : 'forward');
        },
        destroy() {
            view.destroy();
            wrapper.remove();
            source.style.display = '';
        },
    };
}

function buildDialog(box) {
    const collapse = el('button.jg-editor__button.menu_button.menu_button_icon', { type: 'button', title: 'Close' }, icon('fa-compress'));
    const send = el('button.jg-editor__button.jg-editor__button--send.menu_button.menu_button_icon', { type: 'button', title: 'Send a message' }, icon('fa-paper-plane'));
    const text = el('textarea.jg-editor__textarea.text_pole', { autocomplete: 'off', spellcheck: box.spellcheck, 'aria-label': 'Send a message' });
    const dialog = el('dialog.jg-editor', { id: 'jg_editor', 'aria-label': 'Send a message' },
        el('div.jg-editor__surface', {},
            el('header.jg-editor__header', {},
                el('div.jg-editor__title', {}, 'Send a message'),
                el('div.jg-editor__actions', {}, collapse, send)),
            text));
    document.body.append(dialog);
    return { dialog, text, collapse, send };
}

export function installEditor() {
    const box = document.getElementById('send_textarea');
    const host = document.getElementById('nonQRFormItems');
    if (!box || !host || box.parentElement !== host) throw new Error('The message box was not found where it is expected');

    const expand = el('button.jg-expand.interactable', { type: 'button', id: 'jg_expand', title: 'Expand the editor', hidden: true }, el('span.jg-expand__mark'));
    host.append(expand);
    const { dialog, text, collapse, send } = buildDialog(box);

    let tools = null;
    let opening = null;
    let sending = false;
    let frame = 0;

    const place = () => {
        frame = 0;
        const style = getComputedStyle(box);
        const lineHeight = pixels(style.lineHeight) || pixels(style.fontSize) * 1.2;
        const content = box.scrollHeight - pixels(style.paddingTop) - pixels(style.paddingBottom);
        const show = readDevice().fullscreenEditor && box.value !== '' && content >= lineHeight * VISIBLE_ROWS - 1;
        expand.hidden = !show;
        box.classList.toggle('jg-has-expand', show);
        if (!show) return;
        const inner = box.getBoundingClientRect();
        const outer = host.getBoundingClientRect();
        expand.style.setProperty('--jg-expand-top', `${Math.max(inner.top - outer.top, 0)}px`);
        expand.style.setProperty('--jg-expand-right', `${Math.max(outer.right - inner.right, 0)}px`);
    };
    const later = () => { frame ||= requestAnimationFrame(place); };

    const commit = () => {
        tools?.flush();
        if (box.value !== text.value) {
            box.value = text.value;
            box.dispatchEvent(new Event('input', { bubbles: true }));
        }
        box.setSelectionRange(text.selectionStart, text.selectionEnd, text.selectionDirection);
        later();
    };
    const close = () => { if (dialog.open) dialog.close(); };

    expand.addEventListener('click', async (event) => {
        event.preventDefault();
        if (dialog.open) return;
        text.value = box.value;
        text.placeholder = box.placeholder;
        dialog.showModal();
        text.focus();
        text.setSelectionRange(box.selectionStart, box.selectionEnd, box.selectionDirection);
        opening = new AbortController();
        try {
            tools = await mountTools(text, opening.signal);
        } catch (error) {
            console.warn('[酒馆] editor tools unavailable, plain editor stays', error);
        }
    });
    collapse.addEventListener('click', close);
    send.addEventListener('click', async () => {
        commit();
        sending = true;
        close();
        const { chatInput } = ctx();
        if (chatInput?.send) await chatInput.send();
        else document.getElementById('send_but')?.click();
    });
    dialog.addEventListener('keydown', (event) => {
        // SillyTavern listens for shortcuts on the whole page; what is typed here is not for it.
        event.stopPropagation();
        if (event.key === 'Escape' && !event.defaultPrevented && !event.isComposing) {
            event.preventDefault();
            close();
        }
    });
    dialog.addEventListener('cancel', (event) => {
        event.preventDefault();
        close();
    });
    dialog.addEventListener('close', () => {
        opening?.abort();
        if (!sending) commit();
        sending = false;
        tools?.destroy();
        tools = null;
    });

    box.addEventListener('input', later);
    window.addEventListener('resize', later);
    const sizes = new ResizeObserver(later);
    sizes.observe(box);
    sizes.observe(host);
    window.addEventListener('jiuguan:device', later);
    later();
}
