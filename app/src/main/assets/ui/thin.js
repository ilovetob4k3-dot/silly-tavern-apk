// Keeps closed menus from slowing the chat down.
//
// TauriTavern takes closed menus out of the page ("Panel Runtime"). SillyTavern's and extensions'
// code still looks for those menus, so stock SillyTavern would miss updates to them. What makes a
// closed menu expensive is something else: style rules such as `body:has(#extensionTopBar)` make the
// browser search the whole page, closed menus included, after every change. There are only a few such
// rules. Each search is answered once here and kept up to date as a class on <body>; the rule then
// tests the class. The menus stay in the page and every rule still applies in the same cases.

const PREFIX = 'jg-has-';
/** @type {Map<string, { cls: string, on: boolean }>} searched-for selector -> its class on <body> */
const searches = new Map();
const attributes = new Set(['class', 'id']);
let observer = null;

/** Index of the bracket that closes the one at `open`, or -1. Skips quoted text. */
function closing(text, open) {
    let depth = 0;
    let quote = '';
    for (let i = open; i < text.length; i++) {
        const c = text[i];
        if (quote) {
            if (c === '\\') i++;
            else if (c === quote) quote = '';
        } else if (c === '"' || c === '\'') quote = c;
        else if (c === '(') depth++;
        else if (c === ')' && --depth === 0) return i;
    }
    return -1;
}

/**
 * Only plain things to look for (`#id`, `.class`, `[attr="x"]`, lists of those) are taken over: their
 * answer can change only through an element that itself matches, which is what the observer watches.
 */
function isPlain(argument) {
    const bare = argument.replace(/\[[^\]]*\]/g, '.x'); // what is inside [ ] never matters
    return !/[>+~:()&*]/.test(bare) && !bare.split(',').some(part => /\S\s+\S/.test(part.trim()) || !part.trim());
}

/** `body.x:has(ARG)` -> `body.x:is(.jg-has-N, ARG)`: same meaning, same specificity, no search. */
export function rewriteSelector(selector, classFor) {
    const start = /(^|[\s,(])((?:html|body)[^\s,>+~()]*):has\(/g;
    let out = '';
    let from = 0;
    let match;
    while ((match = start.exec(selector))) {
        const open = match.index + match[0].length - 1;
        const end = closing(selector, open);
        if (end < 0) break;
        const argument = selector.slice(open + 1, end).trim();
        const subject = match[2];
        start.lastIndex = end + 1;
        // the class is kept on <body>, so only selectors about <body> can use it
        if (!subject.startsWith('body') || !isPlain(argument)) continue;
        out += selector.slice(from, open - ':has'.length) + `:is(.${classFor(argument)}, ${argument})`;
        from = end + 1;
    }
    return from ? out + selector.slice(from) : selector;
}

function classFor(argument) {
    let search = searches.get(argument);
    if (!search) {
        search = { cls: PREFIX + (searches.size + 1), on: false };
        searches.set(argument, search);
        for (const [, name] of argument.matchAll(/\[\s*([\w-]+)/g)) attributes.add(name);
        look(argument, search);
        watch();
    }
    return search.cls;
}

function look(argument, search) {
    const on = !!document.body.querySelector(argument);
    if (on === search.on) return;
    search.on = on;
    document.body.classList.toggle(search.cls, on);
}

function onMutations(mutations) {
    // An extension may write <body>'s whole class list and drop these with it.
    if (mutations.some(({ type, target }) => type === 'attributes' && target === document.body)) {
        for (const { cls, on } of searches.values()) {
            if (document.body.classList.contains(cls) !== on) document.body.classList.toggle(cls, on);
        }
    }
    for (const [argument, search] of searches) {
        let again = false;
        for (const { type, target, addedNodes, removedNodes } of mutations) {
            if (type === 'attributes') {
                if (target === document.body) continue;
                // it matches now, or it may have been the one that matched
                again = search.on || target.matches(argument);
            } else if (search.on) {
                again = removedNodes.length > 0;
            } else {
                for (const node of addedNodes) {
                    if (node.nodeType === Node.ELEMENT_NODE && (node.matches(argument) || node.querySelector(argument))) again = true;
                }
            }
            if (again) break;
        }
        if (again) look(argument, search);
    }
}

function watch() {
    observer ??= new MutationObserver(onMutations);
    observer.observe(document.body, { subtree: true, childList: true, attributes: true, attributeFilter: [...attributes] });
}

function rewriteRules(rules) {
    for (const rule of rules) {
        if (rule.selectorText?.includes(':has(')) {
            const next = rewriteSelector(rule.selectorText, classFor);
            if (next !== rule.selectorText) rule.selectorText = next;
        } else if (!rule.selectorText && rule.cssRules) {
            rewriteRules(rule.cssRules); // @media, @supports, @layer
        }
    }
}

function rewriteSheets() {
    for (const sheet of document.styleSheets) {
        try {
            rewriteRules(sheet.cssRules);
        } catch {
            // a style sheet from another site can't be read
        }
    }
}

export function installMenuThinning() {
    rewriteSheets();
    // Extensions add and rewrite style tags at any time (Moonlit Echoes does for every option).
    let queued = 0;
    const later = () => {
        queued ||= requestAnimationFrame(() => {
            queued = 0;
            rewriteSheets();
        });
    };
    new MutationObserver((mutations) => {
        for (const { target, addedNodes } of mutations) {
            const style = (target.nodeType === Node.TEXT_NODE ? target.parentElement : target)?.nodeName === 'STYLE';
            if (style) return later();
            for (const node of addedNodes) {
                if (node.nodeName === 'STYLE') return later();
                if (node.nodeName === 'LINK') node.addEventListener('load', later, { once: true });
            }
        }
    }).observe(document.head, { subtree: true, childList: true, characterData: true });
    window.addEventListener('load', later, { once: true });
}

/** For tests and bug reports: what is being looked for, and whether it is on the page. */
export const thinningState = () => [...searches].map(([selector, { cls, on }]) => ({ selector, cls, on }));
