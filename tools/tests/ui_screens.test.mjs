// The parts of the extra screens (assets/ui) that work without a page. Run by test_ui_screens.py from a
// folder that holds a copy of the modules.
import assert from 'node:assert/strict';
import { test } from 'node:test';

globalThis.window = { TavernDroidNative: {} };
globalThis.Node = { ELEMENT_NODE: 1, TEXT_NODE: 3 };
const { rewriteSelector } = await import('./thin.js');
const { resolveTheme } = await import('./themes.js');

test('searches about <body> are answered by a class of the same weight', () => {
    const asked = [];
    const rewrite = (selector) => rewriteSelector(selector, (argument) => { asked.push(argument); return 'X'; });
    assert.equal(rewrite('body:has(#a) .b'), 'body:is(.X, #a) .b');
    assert.equal(rewrite('body.x:has(.a.b, #c) > p, body.y:has([d="1)"]) q'), 'body.x:is(.X, .a.b, #c) > p, body.y:is(.X, [d="1)"]) q');
    assert.equal(rewrite(':is(body:has(.a), x) p'), ':is(body:is(.X, .a), x) p');
    assert.deepEqual(asked, ['#a', '.a.b, #c', '[d="1)"]', '.a']);
});

test('everything whose answer can change without a matching element changing stays as it is', () => {
    for (const selector of [
        'body:has(> .a) p', 'body:has(.a .b) p', 'body:has(.a + .b) p', 'body:has(.a:hover) p', 'body:has(:not(.a)) p',
        'body:not(:has(.a)) p', '.mes:has(.a) p', 'body.x .mes:has(.a) p', 'html:has(.a) p', '.body:has(.a) p', '#body:has(.a)', 'body:has(.a',
    ]) assert.equal(rewriteSelector(selector, () => assert.fail(selector)), selector);
});

test('a chat\'s theme wins over the character\'s, and that over the default', () => {
    const themes = ['Azure', 'Glimmer', 'Dark'];
    assert.deepEqual(resolveTheme(['Azure', 'Glimmer', 'Dark'], themes), { name: 'Azure', missing: [] });
    assert.deepEqual(resolveTheme([undefined, 'Glimmer', 'Dark'], themes), { name: 'Glimmer', missing: [] });
    assert.deepEqual(resolveTheme(['Gone', undefined, 'Dark'], themes), { name: 'Dark', missing: ['Gone'] });
    assert.deepEqual(resolveTheme([undefined, undefined, ''], themes), { name: '', missing: [] });
});
