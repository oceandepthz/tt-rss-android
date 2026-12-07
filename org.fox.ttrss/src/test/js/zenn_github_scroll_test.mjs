import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const scrollJsPath = path.resolve(__dirname, '../../main/assets/zenn/zenn-github-scroll.js');
const scrollJsSource = fs.readFileSync(scrollJsPath, 'utf8');

// 1. 静的セキュリティ要件の確認（HTML 埋め込み安全性の保証）
assert.equal(/<\/script/i.test(scrollJsSource), false, 'zenn-github-scroll.js に生の </script> を含めてはならない');

class MockElement {
    constructor(tagName, attrs = {}) {
        this.tagName = tagName.toLowerCase();
        this.attrs = new Map();
        this.children = [];
        this.parentNode = null;
        this.dataset = {};
        this.listeners = new Map();
        this.scrollWidth = 0;
        this.clientWidth = 0;

        for (const [k, v] of Object.entries(attrs)) {
            this.setAttribute(k, v);
        }
    }

    get className() {
        return this.getAttribute('class') || '';
    }

    set className(val) {
        this.setAttribute('class', val);
    }

    hasClass(cls) {
        return this.className.split(/\s+/).includes(cls);
    }

    setAttribute(name, value) {
        const lower = name.toLowerCase();
        this.attrs.set(lower, String(value));
    }

    getAttribute(name) {
        const v = this.attrs.get(name.toLowerCase());
        return v === undefined ? null : v;
    }

    appendChild(child) {
        child.parentNode = this;
        this.children.push(child);
        return child;
    }

    addEventListener(type, fn, opts) {
        if (!this.listeners.has(type)) {
            this.listeners.set(type, []);
        }
        this.listeners.get(type).push({ fn, passive: !!(opts && opts.passive) });
    }

    dispatchEvent(type) {
        const list = this.listeners.get(type) || [];
        for (const item of list) {
            item.fn({ type, target: this });
        }
    }

    querySelectorAll(selector) {
        const out = [];
        const walk = (node) => {
            for (const c of node.children) {
                if (selector === '.fm-zenn-github-pre' && c.hasClass('fm-zenn-github-pre')) {
                    out.push(c);
                }
                walk(c);
            }
        };
        walk(this);
        return out;
    }
}

function createHarness({ readyState = 'complete', withBridge = true } = {}) {
    const lockCalls = [];
    const rootDoc = new MockElement('document');
    rootDoc.readyState = readyState;

    const sandbox = {
        document: rootDoc,
        window: {},
    };
    if (withBridge) {
        sandbox.TtrssMermaidBridge = {
            setHorizontalScrollLocked(locked) {
                lockCalls.push(locked);
            },
        };
    }
    sandbox.window = sandbox;
    sandbox.globalThis = sandbox;

    vm.runInNewContext(scrollJsSource, sandbox, { filename: 'zenn-github-scroll.js' });

    return {
        api: sandbox.__ttrssZennGitHubScrollTest,
        rootDoc,
        lockCalls,
    };
}

// 2. 横スクロール可能な .fm-zenn-github-pre のタッチ操作でロック制御が呼ばれること
{
    const h = createHarness();
    const box = new MockElement('div', { class: 'fm-zenn-github' });
    const preOverflow = new MockElement('pre', { class: 'fm-zenn-github-pre' });
    preOverflow.scrollWidth = 900;
    preOverflow.clientWidth = 360;
    box.appendChild(preOverflow);

    const preFit = new MockElement('pre', { class: 'fm-zenn-github-pre' });
    preFit.scrollWidth = 360;
    preFit.clientWidth = 360;
    box.appendChild(preFit);

    h.api.attachZennGitHubScrollGuards(box);
    // 二重アタッチされてもリスナーが増えないこと
    h.api.attachZennGitHubScrollGuards(box);
    assert.equal(preOverflow.listeners.get('touchstart').length, 1);
    assert.equal(preOverflow.listeners.get('touchstart')[0].passive, true);

    preOverflow.dispatchEvent('touchstart');
    assert.deepEqual(h.lockCalls, [true]);

    preOverflow.dispatchEvent('touchend');
    assert.deepEqual(h.lockCalls, [true, false]);

    preOverflow.dispatchEvent('touchstart');
    preOverflow.dispatchEvent('touchcancel');
    assert.deepEqual(h.lockCalls, [true, false, true, false]);

    // 横スクロール不要な場合は touchstart でロックしないこと
    h.lockCalls.length = 0;
    preFit.dispatchEvent('touchstart');
    assert.deepEqual(h.lockCalls, []);
    preFit.dispatchEvent('touchend');
    assert.deepEqual(h.lockCalls, [false]);
}

// 3. TtrssMermaidBridge 未定義時も例外なく安全にスキップされること
{
    const h = createHarness({ withBridge: false });
    const pre = new MockElement('pre', { class: 'fm-zenn-github-pre' });
    pre.scrollWidth = 800;
    pre.clientWidth = 300;
    h.rootDoc.appendChild(pre);

    h.api.attachZennGitHubScrollGuards(h.rootDoc);
    assert.equal(pre.listeners.size, 0);
}

// 4. DOMContentLoaded での自動実行確認
{
    const h = createHarness({ readyState: 'loading' });
    const pre = new MockElement('pre', { class: 'fm-zenn-github-pre' });
    pre.scrollWidth = 600;
    pre.clientWidth = 300;
    h.rootDoc.appendChild(pre);

    // loading 中はまだアタッチされていない
    assert.equal(pre.listeners.size, 0);

    h.rootDoc.dispatchEvent('DOMContentLoaded');
    assert.equal(pre.listeners.get('touchstart').length, 1);

    pre.dispatchEvent('touchstart');
    pre.dispatchEvent('touchend');
    assert.deepEqual(h.lockCalls, [true, false]);
}

console.log('OK: zenn_github_scroll_test');
