// Loads app/src/main/assets/taverndroid.js into a stub page and prints what
// window.__taverndroidBack() answers for the page described by argv[3] (JSON).
'use strict';
const fs = require('node:fs');
const vm = require('node:vm');

const [script, pageJson] = process.argv.slice(2);
const page = JSON.parse(pageJson);

class EventTargetStub { addEventListener() {} removeEventListener() {} }
class ElementStub extends EventTargetStub {
    constructor(id) { super(); this.id = id; this.offsetParent = {}; }
    closest() { return null; }
    getAttribute() { return null; }
    hasAttribute() { return false; }
}
class HTMLAnchorElement extends ElementStub { click() {} }
class Document extends EventTargetStub { hasFocus() { return true; } }
const ids = new Set(page.ids || []);
const document = Object.assign(new Document(), {
    readyState: 'complete',
    hidden: false,
    head: { appendChild() {} },
    documentElement: {},
    getElementById: (id) => (ids.has(id) ? new ElementStub(id) : null),
    querySelector: (sel) => (sel === 'dialog[open]' && page.dialogOpen ? new ElementStub('d') : null),
    querySelectorAll: () => [],
    createElement: () => new ElementStub(''),
});
const calls = [];
const window = {
    TavernDroidNative: {},
    document,
    addEventListener() {},
    getComputedStyle: () => ({ visibility: 'visible' }),
};
if (page.clCloseTopLayer !== undefined) {
    window.clCloseTopLayer = () => {
        calls.push('clCloseTopLayer');
        if (page.clCloseTopLayer === 'throw') throw new Error('broken');
        return page.clCloseTopLayer;
    };
}
if (page.clHasOpenLayer !== undefined) {
    window.clHasOpenLayer = () => {
        calls.push('clHasOpenLayer');
        return page.clHasOpenLayer;
    };
}
if (page.clEmbeddedBack !== undefined) {
    window.clEmbeddedBack = () => {
        calls.push('clEmbeddedBack');
        if (page.clEmbeddedBack === 'throw') throw new Error('broken');
        return page.clEmbeddedBack;
    };
}
Object.assign(window, {
    window, self: window, top: window, navigator: { language: 'en-US' }, location: { href: 'http://127.0.0.1:8000/' + (page.path || '') },
    URL, Blob, Event, EventTarget, setTimeout, clearTimeout,
    HTMLAnchorElement, Element: ElementStub, Document,
    MutationObserver: class { observe() {} disconnect() {} },
    FileReader: class {},
    getComputedStyle: window.getComputedStyle,
});
vm.createContext(window);
vm.runInContext(fs.readFileSync(script, 'utf8'), window, { filename: 'taverndroid.js' });
const answer = typeof window.__taverndroidBack === 'function' ? window.__taverndroidBack() : '(no hook)';
process.stdout.write(JSON.stringify({ answer, calls }));
