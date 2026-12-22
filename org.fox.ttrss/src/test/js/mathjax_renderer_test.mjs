import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const mathjaxDir = path.resolve(__dirname, '../../main/assets/mathjax');
const rendererJsPath = path.join(mathjaxDir, 'mathjax-renderer.js');
const texSvgFullPath = path.join(mathjaxDir, 'tex-svg-full.js');
const safeJsPath = path.join(mathjaxDir, 'ui/safe.js');

const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');

// 1. 静的セキュリティ要件および同梱アセットの存在・非空確認
assert.equal(/<\/script/i.test(rendererJsSource), false, 'mathjax-renderer.js に生の </script> を含めてはならない');
assert.ok(fs.statSync(texSvgFullPath).size > 1_000_000, 'tex-svg-full.js が同梱されているべき');
assert.ok(fs.statSync(safeJsPath).size > 1_000, 'ui/safe.js が同梱されているべき');

class MockElement {
    constructor(tagName, attrs = {}) {
        this.nodeType = 1;
        this.tagName = tagName.toLowerCase();
        this.attrs = new Map();
        this.childNodes = [];
        this.parentNode = null;
        this.dataset = {};
        this.style = {};
        this.listeners = new Map();
        this.scrollWidth = 0;
        this.clientWidth = 0;
        this._textContent = null;

        for (const [k, v] of Object.entries(attrs)) {
            this.setAttribute(k, v);
        }
    }

    get children() {
        return this.childNodes.filter((n) => n.nodeType === 1);
    }

    get firstChild() {
        return this.childNodes[0] || null;
    }

    get className() {
        return this.getAttribute('class') || '';
    }

    set className(val) {
        this.setAttribute('class', val);
    }

    get textContent() {
        if (this.childNodes.length === 0) {
            return this._textContent || '';
        }
        return this.childNodes.map((c) => c.textContent).join('');
    }

    set textContent(val) {
        this.childNodes = [];
        this._textContent = String(val);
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
            child.parentNode.removeChild(child);
        }
        child.parentNode = this;
        this.childNodes.push(child);
        return child;
    }

    removeChild(child) {
        const idx = this.childNodes.indexOf(child);
        assert.notEqual(idx, -1, 'removeChild 対象が子ノードに見つかりません');
        this.childNodes.splice(idx, 1);
        child.parentNode = null;
        return child;
    }

    replaceChild(newChild, oldChild) {
        const idx = this.childNodes.indexOf(oldChild);
        assert.notEqual(idx, -1, 'replaceChild 対象が子ノードに見つかりません');
        oldChild.parentNode = null;
        if (newChild.parentNode) {
            newChild.parentNode.removeChild(newChild);
        }
        newChild.parentNode = this;
        this.childNodes[idx] = newChild;
        return oldChild;
    }

    replaceWith(newChild) {
        assert.ok(this.parentNode, 'replaceWith 対象の parentNode が存在しません');
        this.parentNode.replaceChild(newChild, this);
    }

    querySelector(selector) {
        return this.querySelectorAll(selector)[0] || null;
    }

    querySelectorAll(selector) {
        const parts = selector.split(',').map((s) => s.trim()).filter(Boolean);
        const out = [];
        const walk = (node) => {
            for (const c of node.childNodes) {
                if (c.nodeType !== 1) continue;
                if (parts.some((p) => matchesSelector(c, p))) {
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
        const ev = { target: this, ...eventObj };
        const fns = this.listeners.get(type) || [];
        for (const fn of fns) {
            fn(ev);
        }
        return ev;
    }
}

function matchesSelector(el, selector) {
    if (selector === 'svg') return el.tagName === 'svg';
    if (selector === 'pre') return el.tagName === 'pre';
    if (selector === 'mjx-container') return el.tagName === 'mjx-container';
    if (selector === 'code.language-math') return el.tagName === 'code' && el.hasClass('language-math');
    if (selector === 'code.language-math-inline') return el.tagName === 'code' && el.hasClass('language-math-inline');
    return false;
}

const flushPromises = async () => {
    for (let i = 0; i < 8; i++) {
        await new Promise((resolve) => setTimeout(resolve, 0));
    }
};

function createHarness() {
    const head = new MockElement('head');
    const body = new MockElement('body');
    const warnings = [];
    const loadedScripts = [];
    const renderCalls = [];
    const bridgeCalls = [];
    let capturedConfig = null;
    let styleSheetCalls = 0;
    let scriptShouldFail = false;
    let startupShouldReject = false;
    let tex2svgHandler = async (source, opts) => {
        const container = new MockElement('mjx-container', {
            jax: 'SVG',
            display: opts && opts.display ? 'true' : 'false',
        });
        container.appendChild(new MockElement('svg', {
            'data-source': source,
            height: opts && opts.display ? '4.5ex' : '2.1ex',
        }));
        return container;
    };

    const document = {
        readyState: 'loading',
        head,
        body,
        createElement: (tag) => new MockElement(tag),
        getElementById: (id) => head.childNodes.find((c) => c.getAttribute('id') === id) || null,
        querySelectorAll: () => [],
        addEventListener: () => {},
    };

    const sandbox = {
        console: {
            warn: (...args) => warnings.push(args.map(String).join(' ')),
        },
        document,
        window: {},
        Promise,
        Object,
        Array,
        String,
        Map,
        setTimeout,
    };
    sandbox.window = sandbox;
    sandbox.globalThis = sandbox;
    sandbox.TtrssMermaidBridge = {
        setHorizontalScrollLocked: (locked) => bridgeCalls.push(locked),
    };

    head.appendChild = function (child) {
        MockElement.prototype.appendChild.call(this, child);
        if (child.tagName === 'script' && String(child.src || '').includes('mathjax/tex-svg-full.js')) {
            loadedScripts.push(child.src);
            if (scriptShouldFail) {
                if (typeof child.onerror === 'function') {
                    child.onerror(new Error('load failed'));
                }
                return child;
            }
            capturedConfig = sandbox.MathJax;
            const startupPromise = startupShouldReject
                ? Promise.reject(new Error('startup failed'))
                : Promise.resolve();
            sandbox.MathJax = {
                ...capturedConfig,
                startup: {
                    ...capturedConfig.startup,
                    promise: startupPromise,
                    document: {
                        safe: {
                            filterAttributes: new Map(),
                            filterMethods: {},
                        },
                    },
                    defaultReady() {},
                },
                svgStylesheet() {
                    styleSheetCalls++;
                    return new MockElement('style', { id: 'MJX-SVG-styles' });
                },
                getMetricsFor(_el, display) {
                    return { em: 16, ex: 8, containerWidth: 360, display };
                },
                tex2svgPromise(source, opts) {
                    renderCalls.push({ source, opts });
                    return tex2svgHandler(source, opts);
                },
            };
            if (typeof capturedConfig.startup.ready === 'function') {
                capturedConfig.startup.ready();
            }
            if (typeof child.onload === 'function') {
                child.onload();
            }
        }
        return child;
    };

    vm.runInNewContext(rendererJsSource, sandbox, { filename: 'mathjax-renderer.js' });

    return {
        api: sandbox.__ttrssMathJaxTest,
        sandbox,
        head,
        warnings,
        loadedScripts,
        renderCalls,
        bridgeCalls,
        getCapturedConfig: () => capturedConfig,
        getStyleSheetCalls: () => styleSheetCalls,
        setScriptShouldFail: (v) => { scriptShouldFail = v; },
        setStartupShouldReject: (v) => { startupShouldReject = v; },
        setTex2svgHandler: (fn) => { tex2svgHandler = fn; },
    };
}

// 2. 対象数式なし・空白のみでは tex-svg-full.js をロードしないこと
{
    const h = createHarness();
    const row = new MockElement('div');
    const emptyCode = new MockElement('code', { class: 'language-math' });
    emptyCode.textContent = '   \n  ';
    row.appendChild(emptyCode);

    h.api.renderMathBlocks(row);
    await flushPromises();

    assert.equal(h.loadedScripts.length, 0, '空白のみの code では MathJax をロードしてはならない');
    assert.equal(h.renderCalls.length, 0);
}

// 3. セキュリティ設定・オフライン設定・filterFamily・SVG 描画・height 転記・横スクロールロック・二重実行防止
{
    const h = createHarness();
    const row = new MockElement('div');

    // (a) 正規化済みブロック数式
    const dispWrap = new MockElement('span', { class: 'fm-math fm-math-display' });
    const dispCode = new MockElement('code', { class: 'language-math' });
    dispCode.textContent = '\\frac{a}{b}';
    dispWrap.appendChild(dispCode);
    row.appendChild(dispWrap);

    // (b) 正規化済みインライン数式
    const inWrap = new MockElement('span', { class: 'fm-math fm-math-inline' });
    const inCode = new MockElement('code', { class: 'language-math-inline' });
    inCode.textContent = 'x^2';
    inWrap.appendChild(inCode);
    row.appendChild(inWrap);

    // (c) .fm-math ラッパーなしの <pre><code class="language-math">
    const barePre = new MockElement('pre');
    const bareCode = new MockElement('code', { class: 'language-math' });
    bareCode.textContent = '\\sum_{i=1}^n i';
    barePre.appendChild(bareCode);
    row.appendChild(barePre);

    h.api.renderMathBlocks(row);
    await flushPromises();

    assert.equal(h.loadedScripts.length, 1);
    assert.equal(
        h.loadedScripts[0],
        'https://appassets.androidplatform.net/assets/mathjax/tex-svg-full.js'
    );

    const cfg = h.getCapturedConfig();
    assert.ok(cfg, 'window.MathJax が事前設定されるべき');
    assert.equal(cfg.loader.paths.mathjax, 'https://appassets.androidplatform.net/assets/mathjax');
    assert.deepEqual(Array.from(cfg.loader.load), ['ui/safe']);
    assert.equal(cfg.startup.typeset, false);
    assert.ok(cfg.tex.packages['[-]'].includes('html'), 'html パッケージは無効化されるべき');
    assert.ok(cfg.tex.packages['[-]'].includes('color'), 'color パッケージは無効化されるべき');
    assert.ok(cfg.tex.packages['[+]'].includes('colorv2'), 'colorv2 パッケージは有効化されるべき');
    assert.equal(cfg.tex.processEscapes, true);
    assert.equal(cfg.tex.processEnvironments, false);
    assert.equal(cfg.tex.processRefs, false);
    assert.equal(cfg.svg.fontCache, 'local');
    assert.equal(cfg.svg.mtextInheritFont, true);
    assert.equal(cfg.svg.merrorInheritFont, true);
    assert.equal(cfg.options.enableMenu, false);
    assert.equal(cfg.options.enableAssistiveMml, false);

    // safe.filterMethods.filterFamily の登録・動作確認
    const safe = h.sandbox.MathJax.startup.document.safe;
    assert.equal(safe.filterAttributes.get('fontfamily'), 'filterFamily');
    assert.equal(safe.filterMethods.filterFamily(null, 'Noto Sans JP; color: red'), 'Noto Sans JP');

    // スタイルシートが 1 回だけ挿入されること
    assert.equal(h.getStyleSheetCalls(), 1);
    assert.ok(h.head.childNodes.find((c) => c.getAttribute('id') === 'MJX-SVG-styles'));

    // 3 件すべて描画され、svg.style.height が転記されていること
    assert.equal(h.renderCalls.length, 3);
    assert.ok(dispWrap.hasClass('fm-mathjax'));
    assert.equal(dispWrap.querySelector('svg').style.height, '4.5ex');
    assert.ok(inWrap.hasClass('fm-mathjax'));
    assert.equal(inWrap.querySelector('svg').style.height, '2.1ex');

    const replacedDiv = row.children[2];
    assert.equal(replacedDiv.tagName, 'div');
    assert.ok(replacedDiv.hasClass('fm-math'));
    assert.ok(replacedDiv.hasClass('fm-math-display'));
    assert.ok(replacedDiv.hasClass('fm-mathjax'));
    assert.equal(replacedDiv.querySelector('svg').style.height, '4.5ex');

    // 横スクロールロック連携（横長のみ true、収まっている場合は非ロック）
    dispWrap.scrollWidth = 720;
    dispWrap.clientWidth = 360;
    dispWrap.dispatchEvent('touchstart');
    dispWrap.dispatchEvent('touchend');
    dispWrap.dispatchEvent('touchcancel');
    assert.deepEqual(h.bridgeCalls, [true, false, false]);

    replacedDiv.scrollWidth = 240;
    replacedDiv.clientWidth = 360;
    replacedDiv.dispatchEvent('touchstart');
    assert.deepEqual(h.bridgeCalls, [true, false, false]);

    // 再実行しても二重処理・スタイル重複挿入されないこと
    h.api.renderMathBlocks(row);
    await flushPromises();
    assert.equal(h.renderCalls.length, 3);
    assert.equal(h.getStyleSheetCalls(), 1);
}

// 4. tex2svgPromise 失敗時は元の code 要素を残し、console.warn を出力すること
{
    const h = createHarness();
    h.setTex2svgHandler(async (source, opts) => {
        if (source === 'broken') {
            throw new Error('syntax error');
        }
        const c = new MockElement('mjx-container', { display: opts.display ? 'true' : 'false' });
        c.appendChild(new MockElement('svg', { height: '2ex' }));
        return c;
    });

    const row = new MockElement('div');
    const badWrap = new MockElement('span', { class: 'fm-math fm-math-display' });
    const badCode = new MockElement('code', { class: 'language-math' });
    badCode.textContent = 'broken';
    badWrap.appendChild(badCode);
    row.appendChild(badWrap);

    const okWrap = new MockElement('span', { class: 'fm-math fm-math-inline' });
    const okCode = new MockElement('code', { class: 'language-math-inline' });
    okCode.textContent = 'y=x';
    okWrap.appendChild(okCode);
    row.appendChild(okWrap);

    const warnBefore = h.warnings.length;
    h.api.renderMathBlocks(row);
    await flushPromises();

    assert.equal(badWrap.hasClass('fm-mathjax'), false);
    assert.equal(badWrap.querySelector('code.language-math').textContent, 'broken');
    assert.ok(okWrap.hasClass('fm-mathjax'));
    assert.ok(h.warnings.length > warnBefore);
}

// 5. tex-svg-full.js 読み込み失敗（onerror）時は元の code を保持すること
{
    const h = createHarness();
    h.setScriptShouldFail(true);

    const row = new MockElement('div');
    const wrap = new MockElement('span', { class: 'fm-math fm-math-display' });
    const code = new MockElement('code', { class: 'language-math' });
    code.textContent = 'a+b';
    wrap.appendChild(code);
    row.appendChild(wrap);

    h.api.renderMathBlocks(row);
    await flushPromises();

    assert.equal(wrap.hasClass('fm-mathjax'), false);
    assert.equal(wrap.querySelector('code.language-math').textContent, 'a+b');
    assert.ok(h.warnings.length > 0);
}

// 6. startup.promise reject 時も元の code を保持し、console.warn を出力すること
{
    const h = createHarness();
    h.setStartupShouldReject(true);

    const row = new MockElement('div');
    const wrap = new MockElement('span', { class: 'fm-math fm-math-display' });
    const code = new MockElement('code', { class: 'language-math' });
    code.textContent = 'c+d';
    wrap.appendChild(code);
    row.appendChild(wrap);

    h.api.renderMathBlocks(row);
    await flushPromises();

    assert.equal(wrap.hasClass('fm-mathjax'), false);
    assert.equal(wrap.querySelector('code.language-math').textContent, 'c+d');
    assert.ok(h.warnings.length > 0);
}

console.log('OK: mathjax_renderer_test');
