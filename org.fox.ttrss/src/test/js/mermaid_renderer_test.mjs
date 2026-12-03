import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/mermaid/mermaid-renderer.js');
const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');

// 1. 静的セキュリティ要件の確認（HTML 埋め込み安全性の保証）
assert.equal(/<\/script/i.test(rendererJsSource), false, 'mermaid-renderer.js に生の </script> を含めてはならない');

function toCamelCase(prop) {
    return prop.replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
}

function parseInlineStyle(styleText, targetStyle) {
    for (const part of styleText.split(';')) {
        const idx = part.indexOf(':');
        if (idx === -1) continue;
        const k = part.slice(0, idx).trim().toLowerCase();
        const v = part.slice(idx + 1).trim();
        if (k) {
            targetStyle[toCamelCase(k)] = v;
        }
    }
}

class MockElement {
    constructor(tagName, attrs = {}) {
        this.tagName = tagName.toLowerCase();
        this.attrs = new Map();
        this.children = [];
        this.parentNode = null;
        this.dataset = {};
        this.style = {};
        this.listeners = new Map();
        this.scrollWidth = 0;
        this.clientWidth = 0;
        this._textContent = '';
        this._innerHTML = '';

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

    get textContent() {
        return this._textContent;
    }

    set textContent(val) {
        this._textContent = String(val);
    }

    get innerHTML() {
        return this._innerHTML;
    }

    set innerHTML(val) {
        this._innerHTML = String(val);
        this.children = [];
        const svgMatch = this._innerHTML.match(/<svg\b([^>]*)>/i);
        if (svgMatch) {
            const attrText = svgMatch[1];
            const svgAttrs = {};
            const attrRe = /([a-zA-Z_:][a-zA-Z0-9_.:-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')/g;
            let m;
            while ((m = attrRe.exec(attrText)) !== null) {
                svgAttrs[m[1]] = m[2] !== undefined ? m[2] : m[3];
            }
            const svgEl = new MockElement('svg', svgAttrs);
            if (svgAttrs.style) {
                parseInlineStyle(svgAttrs.style, svgEl.style);
            }
            this.appendChild(svgEl);
        }
    }

    setAttribute(name, value) {
        this.attrs.set(name.toLowerCase(), String(value));
    }

    getAttribute(name) {
        const v = this.attrs.get(name.toLowerCase());
        return v === undefined ? null : v;
    }

    hasClass(cls) {
        const cur = this.getAttribute('class') || '';
        return cur.split(/\s+/).filter(Boolean).includes(cls);
    }

    appendChild(child) {
        if (child.parentNode) {
            const idx = child.parentNode.children.indexOf(child);
            if (idx !== -1) {
                child.parentNode.children.splice(idx, 1);
            }
        }
        child.parentNode = this;
        this.children.push(child);
        return child;
    }

    replaceChild(newChild, oldChild) {
        const idx = this.children.indexOf(oldChild);
        assert.notEqual(idx, -1, 'replaceChild 対象が子要素に見つかりません');
        oldChild.parentNode = null;
        newChild.parentNode = this;
        this.children[idx] = newChild;
        return oldChild;
    }

    replaceWith(newChild) {
        assert.ok(this.parentNode, 'replaceWith 対象の parentNode が存在しません');
        this.parentNode.replaceChild(newChild, this);
    }

    closest(selector) {
        let cur = this;
        while (cur) {
            if (matchesSelector(cur, selector)) {
                return cur;
            }
            cur = cur.parentNode;
        }
        return null;
    }

    querySelector(selector) {
        return this.querySelectorAll(selector)[0] || null;
    }

    querySelectorAll(selector) {
        const out = [];
        const walk = (node) => {
            for (const c of node.children) {
                if (matchesSelector(c, selector)) {
                    out.push(c);
                }
                walk(c);
            }
        };
        walk(this);
        return out;
    }

    addEventListener(type, fn) {
        if (!this.listeners.has(type)) {
            this.listeners.set(type, []);
        }
        this.listeners.get(type).push(fn);
    }

    dispatchEvent(type, eventObj = {}) {
        const ev = {
            target: this,
            propagationStopped: false,
            stopPropagation() {
                this.propagationStopped = true;
            },
            ...eventObj,
        };
        const fns = this.listeners.get(type) || [];
        for (const fn of fns) {
            fn(ev);
        }
        if (type === 'click' && !ev.propagationStopped && this.parentNode) {
            this.parentNode.dispatchEvent(type, ev);
        }
        return ev;
    }
}

function matchesSelector(el, selector) {
    if (selector === 'svg') return el.tagName === 'svg';
    if (selector === 'pre') return el.tagName === 'pre';
    if (selector === 'a') return el.tagName === 'a';
    if (selector === 'button.fm-mermaid-zoom-btn' || selector === '.fm-mermaid-zoom-btn') {
        return el.hasClass('fm-mermaid-zoom-btn');
    }
    if (selector === 'code.language-mermaid') {
        return el.tagName === 'code' && el.hasClass('language-mermaid');
    }
    return false;
}

function createHarness(themeAttr = 'default') {
    const warnings = [];
    const initCalls = [];
    const bridgeCalls = [];
    const fullscreenCalls = [];
    let renderHandler = async (id) => ({
        svg: `<svg id="${id}" width="100%" viewBox="0 0 100 100"></svg>`,
    });

    const scriptEl = new MockElement('script', { 'data-mermaid-theme': themeAttr });
    const rootDoc = new MockElement('document');
    rootDoc.readyState = 'loading';
    rootDoc.currentScript = scriptEl;
    rootDoc.createElement = (tag) => new MockElement(tag);

    const sandbox = {
        console: {
            warn: (...args) => warnings.push(args.join(' ')),
        },
        document: rootDoc,
        window: {},
        Date,
        Math,
        setTimeout,
        clearTimeout,
    };
    sandbox.window = sandbox;
    sandbox.globalThis = sandbox;
    sandbox.mermaid = {
        initialize: (cfg) => initCalls.push(cfg),
        render: (id, source) => renderHandler(id, source),
    };
    sandbox.TtrssMermaidBridge = {
        setHorizontalScrollLocked: (locked) => bridgeCalls.push(locked),
        openFullscreen: (svg) => fullscreenCalls.push(svg),
    };

    vm.runInNewContext(rendererJsSource, sandbox, { filename: 'mermaid-renderer.js' });

    return {
        api: sandbox.__ttrssMermaidTest,
        sandbox,
        rootDoc,
        warnings,
        initCalls,
        bridgeCalls,
        fullscreenCalls,
        setRenderHandler: (fn) => { renderHandler = fn; },
    };
}

function appendMermaidBlock(parent, source) {
    const pre = new MockElement('pre');
    const code = new MockElement('code', { class: 'language-mermaid' });
    code.textContent = source;
    pre.appendChild(code);
    parent.appendChild(pre);
    return { pre, code };
}

async function flushPromises() {
    for (let i = 0; i < 6; i++) {
        await Promise.resolve();
    }
}

// 2. viewBox による記事内フィット全体表示・mermaid.initialize の 1 回のみ実行・テーマ反映
{
    const h = createHarness('dark');
    assert.equal(h.api.resolveTheme(), 'dark');

    const row = new MockElement('div');
    appendMermaidBlock(row, 'flowchart LR\nA-->B');
    const rawSvg = '<svg id="fm-1" width="100%" viewBox="0 0 1080 420.5" style="max-width: 1080px;"><rect /></svg>';
    h.setRenderHandler(async () => ({ svg: rawSvg }));

    h.api.renderMermaidBlocks(row, h.api.resolveTheme());
    await flushPromises();

    assert.equal(h.initCalls.length, 1);
    assert.equal(h.initCalls[0].theme, 'dark');
    assert.equal(h.initCalls[0].securityLevel, 'strict');
    assert.equal(h.initCalls[0].startOnLoad, false);

    const container = row.children[0];
    const svg = container.querySelector('svg');
    assert.equal(container.className, 'fm-mermaid');
    assert.equal(svg.getAttribute('width'), '1080');
    assert.equal(svg.getAttribute('height'), '420.5');
    assert.equal(svg.style.width, '100%');
    assert.equal(svg.style.maxWidth, '1080px');
    assert.equal(svg.style.height, 'auto');

    // 拡大ボタンの生成とクリック、コンテナクリックで生の SVG が渡されること（1 回ずつ発火）
    const zoomBtn = container.querySelector('.fm-mermaid-zoom-btn');
    assert.ok(zoomBtn, '拡大ボタンが生成されるべき');
    zoomBtn.dispatchEvent('click');
    container.dispatchEvent('click', { target: svg });
    assert.deepEqual(h.fullscreenCalls, [rawSvg, rawSvg]);

    // 図内リンクのクリックでは全画面を起動しないこと
    const linkEl = new MockElement('a');
    svg.appendChild(linkEl);
    linkEl.dispatchEvent('click');
    assert.equal(h.fullscreenCalls.length, 2);
}

// 3. viewBox なし + style.max-width フォールバックで他スタイルが保持されること
{
    const h = createHarness('light');
    assert.equal(h.api.resolveTheme(), 'default');

    const row = new MockElement('div');
    appendMermaidBlock(row, 'sequenceDiagram\nA->>B: hi');
    h.setRenderHandler(async (id) => ({
        svg: `<svg id="${id}" width="100%" style="max-width: 960px; background-color: rgb(255, 255, 255);"></svg>`,
    }));

    h.api.renderMermaidBlocks(row, h.api.resolveTheme());
    await flushPromises();

    assert.equal(h.initCalls[0].theme, 'default');
    const svg = row.children[0].querySelector('svg');
    assert.equal(svg.getAttribute('width'), '960');
    assert.equal(svg.style.width, '100%');
    assert.equal(svg.style.maxWidth, '960px');
    assert.equal(svg.style.height, 'auto');
    assert.equal(svg.style.backgroundColor, 'rgb(255, 255, 255)');
}

// 4. 不正 viewBox でもフォールバックおよび例外回避が行われること
{
    const h = createHarness('default');
    const badSvgs = [
        '<svg width="100%" viewBox="0 0 0 100"></svg>',
        '<svg width="100%" viewBox="0 0 -10 100"></svg>',
        '<svg width="100%" viewBox="invalid"></svg>',
        '<div>plain</div>',
    ];
    for (const badSvg of badSvgs) {
        const row = new MockElement('div');
        appendMermaidBlock(row, 'graph TD; A-->B;');
        h.setRenderHandler(async () => ({ svg: badSvg }));

        h.api.renderMermaidBlocks(row, 'default');
        await flushPromises();

        const container = row.children[0];
        assert.equal(container.className, 'fm-mermaid');
        const svg = container.querySelector('svg');
        if (svg) {
            assert.equal(svg.getAttribute('width'), '100%');
            assert.equal(svg.style.width, undefined);
        }
    }
}

// 5. 同一記事内の複数コードブロック処理とエラー時の元コードブロック維持
{
    const h = createHarness('default');
    const row = new MockElement('div');
    appendMermaidBlock(row, 'ok-diagram-1');
    appendMermaidBlock(row, 'broken-diagram');
    appendMermaidBlock(row, 'ok-diagram-2');

    h.setRenderHandler(async (id, source) => {
        if (source === 'broken-diagram') {
            throw new Error('syntax error');
        }
        return { svg: `<svg id="${id}" width="100%" viewBox="0 0 640 320"></svg>` };
    });

    const warnBefore = h.warnings.length;
    h.api.renderMermaidBlocks(row, 'default');
    await flushPromises();

    // 2 回目呼び出しで二重実行されないこと
    h.api.renderMermaidBlocks(row, 'default');
    await flushPromises();

    assert.equal(h.initCalls.length, 1);
    assert.equal(row.children.length, 3);
    assert.equal(row.children[0].className, 'fm-mermaid');
    assert.equal(row.children[0].querySelector('svg').getAttribute('width'), '640');
    assert.equal(row.children[1].tagName, 'pre', '描画失敗時は元の <pre><code> が残るべき');
    assert.equal(row.children[2].className, 'fm-mermaid');
    assert.equal(row.children[2].querySelector('svg').getAttribute('width'), '640');
    assert.ok(h.warnings.length > warnBefore);
}

// 6. 横スクロール可能な図表上でのタッチ競合防止ブリッジ呼び出し確認
{
    const h = createHarness('default');
    const wideContainer = new MockElement('div', { class: 'fm-mermaid' });
    wideContainer.scrollWidth = 1080;
    wideContainer.clientWidth = 360;
    h.api.attachHorizontalScrollGuard(wideContainer);

    wideContainer.dispatchEvent('touchstart');
    wideContainer.dispatchEvent('touchend');
    wideContainer.dispatchEvent('touchcancel');

    assert.deepEqual(h.bridgeCalls, [true, false, false]);

    // 横スクロール不要（収まっている図）の場合は touchstart でロックしない
    const narrowContainer = new MockElement('div', { class: 'fm-mermaid' });
    narrowContainer.scrollWidth = 320;
    narrowContainer.clientWidth = 360;
    h.api.attachHorizontalScrollGuard(narrowContainer);

    narrowContainer.dispatchEvent('touchstart');
    assert.deepEqual(h.bridgeCalls, [true, false, false]);
}

console.log('OK: mermaid_renderer_test');
