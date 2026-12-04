import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/gigaviewer/gigaviewer-renderer.js');
const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');

// 1. 静的セキュリティ要件の確認（HTML 埋め込み安全性の保証）
assert.equal(/<\/script/i.test(rendererJsSource), false, 'gigaviewer-renderer.js に生の </script> を含めてはならない');

class MockElement {
    constructor(tagName, attrs = {}) {
        this.tagName = tagName.toLowerCase();
        this.attrs = new Map();
        this.children = [];
        this.parentNode = null;
        this.dataset = {};
        this.style = {};
        this.listeners = new Map();
        this.complete = false;
        this.naturalWidth = 0;
        this.naturalHeight = 0;
        this.width = 0;
        this.height = 0;
        this.lastContext = null;
        this.nullContext = false;
        this.throwOnDrawImage = false;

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

    setAttribute(name, value) {
        const lower = name.toLowerCase();
        this.attrs.set(lower, String(value));
        if (lower.startsWith('data-')) {
            const camel = lower.slice(5).replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
            this.dataset[camel] = String(value);
        }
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

    replaceChild(newChild, oldChild) {
        const idx = this.children.indexOf(oldChild);
        assert.notEqual(idx, -1, 'replaceChild 対象が子要素に存在しません');
        oldChild.parentNode = null;
        newChild.parentNode = this;
        this.children[idx] = newChild;
        return oldChild;
    }

    addEventListener(type, fn, opts) {
        if (!this.listeners.has(type)) {
            this.listeners.set(type, []);
        }
        this.listeners.get(type).push({ fn, once: !!(opts && opts.once) });
    }

    dispatchEvent(type) {
        const list = this.listeners.get(type) || [];
        this.listeners.set(type, list.filter((item) => !item.once));
        for (const item of list) {
            item.fn({ type, target: this });
        }
    }

    getContext(kind) {
        if (kind !== '2d' || this.nullContext) {
            return null;
        }
        const draws = [];
        const throwFlag = this.throwOnDrawImage;
        const ctx = {
            imageSmoothingEnabled: true,
            draws,
            drawImage(...args) {
                if (throwFlag) {
                    throw new Error('SecurityError: tainted canvas');
                }
                draws.push(args);
            },
        };
        this.lastContext = ctx;
        return ctx;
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
}

function matchesSelector(el, selector) {
    if (selector === 'img[data-fm-gv-scramble]') {
        return el.tagName === 'img' && el.getAttribute('data-fm-gv-scramble') !== null;
    }
    if (selector === 'img[data-fm-gv-scramble="baku"]') {
        return el.tagName === 'img' && el.getAttribute('data-fm-gv-scramble') === 'baku';
    }
    return false;
}

function createHarness({ readyState = 'complete', nullContext = false, throwOnDrawImage = false } = {}) {
    const warnings = [];
    const rootDoc = new MockElement('document');
    rootDoc.readyState = readyState;
    rootDoc.createElement = (tag) => {
        const el = new MockElement(tag);
        if (tag === 'canvas') {
            el.nullContext = nullContext;
            el.throwOnDrawImage = throwOnDrawImage;
        }
        return el;
    };

    const sandbox = {
        console: {
            warn: (...args) => warnings.push(args.join(' ')),
        },
        document: rootDoc,
        window: {},
        Math,
        Error,
    };
    sandbox.window = sandbox;
    sandbox.globalThis = sandbox;

    vm.runInNewContext(rendererJsSource, sandbox, { filename: 'gigaviewer-renderer.js' });

    return {
        api: sandbox.__ttrssGigaViewerTest,
        rootDoc,
        warnings,
    };
}

// 2. 読み込み済み baku 画像（1125x1600 / 1351x1920）の canvas 置換と 4x4 転置座標検証
{
    const h = createHarness();
    const row = new MockElement('div', { class: 'fm-gigaviewer-episode' });

    // Issue #5 と同じ 1125x1600（端数あり: 1125 % 32 = 5, cellW = 35*8 = 280, cellH = 50*8 = 400）
    const fig1 = new MockElement('figure', { class: 'fm-gigaviewer-page' });
    const img1 = new MockElement('img', {
        class: 'fm-gigaviewer-img',
        src: 'https://cdn-img.comic-days.com/public/page/1',
        alt: 'ページ 1',
        'data-fm-gv-scramble': 'baku',
    });
    img1.complete = true;
    img1.naturalWidth = 1125;
    img1.naturalHeight = 1600;
    fig1.appendChild(img1);
    row.appendChild(fig1);

    // PC 版から data-fm-gv-attached="1" が残存しているケース（1351x1920、空白/大文字混在）
    const fig2 = new MockElement('figure', { class: 'fm-gigaviewer-page' });
    const img2 = new MockElement('img', {
        class: 'fm-gigaviewer-img',
        src: 'https://cdn-img.comic-days.com/public/page/4',
        alt: 'ページ 4',
        'data-fm-gv-scramble': ' BAKU ',
        'data-fm-gv-attached': '1',
    });
    img2.complete = true;
    img2.naturalWidth = 1351;
    img2.naturalHeight = 1920;
    fig2.appendChild(img2);
    row.appendChild(fig2);

    // 非スクランブル画像および他方式は置換されないこと
    const figPlain = new MockElement('figure', { class: 'fm-gigaviewer-page' });
    const imgPlain = new MockElement('img', {
        class: 'fm-gigaviewer-img',
        src: 'https://cdn.example.test/plain.jpg',
        alt: 'ページ 5',
    });
    imgPlain.complete = true;
    imgPlain.naturalWidth = 1000;
    imgPlain.naturalHeight = 1400;
    figPlain.appendChild(imgPlain);
    row.appendChild(figPlain);

    const figOther = new MockElement('figure', { class: 'fm-gigaviewer-page' });
    const imgOther = new MockElement('img', {
        class: 'fm-gigaviewer-img',
        src: 'https://cdn.example.test/other.jpg',
        'data-fm-gv-scramble': 'other',
    });
    imgOther.complete = true;
    imgOther.naturalWidth = 1000;
    imgOther.naturalHeight = 1400;
    figOther.appendChild(imgOther);
    row.appendChild(figOther);

    h.api.renderGigaViewerImages(row);

    // fig1: 1125x1600 検証
    const canvas1 = fig1.children[0];
    assert.equal(canvas1.tagName, 'canvas');
    assert.equal(canvas1.className, 'fm-gigaviewer-canvas');
    assert.equal(canvas1.getAttribute('role'), 'img');
    assert.equal(canvas1.getAttribute('aria-label'), 'ページ 1');
    assert.equal(canvas1.width, 1125);
    assert.equal(canvas1.height, 1600);
    assert.equal(canvas1.lastContext.imageSmoothingEnabled, false);

    // 全体描画 1 回 + 4x4 転置 16 回 = 17 回
    // cellW = floor(1125/32)*8 = 280, cellH = floor(1600/32)*8 = 400
    const draws1 = canvas1.lastContext.draws;
    assert.equal(draws1.length, 17);
    assert.deepEqual(draws1[0], [img1, 0, 0, 1125, 1600, 0, 0, 1125, 1600]);
    // i = 1 (src col=1, row=0 -> dst idx=4: col=0, row=1)
    assert.deepEqual(draws1[2], [img1, 280, 0, 280, 400, 0, 400, 280, 400]);
    // i = 4 (src col=0, row=1 -> dst idx=1: col=1, row=0)
    assert.deepEqual(draws1[5], [img1, 0, 400, 280, 400, 280, 0, 280, 400]);

    // fig2: data-fm-gv-attached="1" が残っていても Android 側で処理され 1351x1920 が正しく転置されること
    const canvas2 = fig2.children[0];
    assert.equal(canvas2.tagName, 'canvas');
    assert.equal(canvas2.width, 1351);
    assert.equal(canvas2.height, 1920);
    const draws2 = canvas2.lastContext.draws;
    assert.equal(draws2.length, 17);
    // cellW = floor(1351/32)*8 = 336, cellH = floor(1920/32)*8 = 480
    assert.deepEqual(draws2[2], [img2, 336, 0, 336, 480, 0, 480, 336, 480]);

    // 非スクランブル画像はそのまま残る
    assert.equal(figPlain.children[0], imgPlain);
    assert.equal(figOther.children[0], imgOther);
}

// 3. 未ロード画像（loading="lazy" 等）: load 発火で置換、error 発火でフォールバック、事前失敗済み画像もフォールバック
{
    const h = createHarness({ readyState: 'loading' });
    const row = new MockElement('div', { class: 'fm-gigaviewer-episode' });

    const figLazyLoad = new MockElement('figure');
    const imgLazyLoad = new MockElement('img', {
        src: 'https://cdn.example.test/lazy1.jpg',
        alt: 'ページ 10',
        'data-fm-gv-scramble': 'baku',
    });
    figLazyLoad.appendChild(imgLazyLoad);
    row.appendChild(figLazyLoad);

    const figLazyErr = new MockElement('figure');
    const imgLazyErr = new MockElement('img', {
        src: 'https://cdn.example.test/lazy_err.jpg',
        'data-fm-gv-scramble': 'baku',
    });
    figLazyErr.appendChild(imgLazyErr);
    row.appendChild(figLazyErr);

    const figAlreadyFailed = new MockElement('figure');
    const imgAlreadyFailed = new MockElement('img', {
        src: 'https://cdn.example.test/broken_early.jpg',
        'data-fm-gv-scramble': 'baku',
    });
    imgAlreadyFailed.complete = true;
    imgAlreadyFailed.naturalWidth = 0;
    imgAlreadyFailed.naturalHeight = 0;
    figAlreadyFailed.appendChild(imgAlreadyFailed);
    row.appendChild(figAlreadyFailed);

    h.api.renderGigaViewerImages(row);
    // 再呼び出ししてもリスナー二重登録されないこと
    h.api.renderGigaViewerImages(row);
    assert.equal(imgLazyLoad.listeners.get('load').length, 1);

    // 既に読み込み失敗済み画像は即座に visibility=visible で表示フォールバックされること
    assert.equal(figAlreadyFailed.children[0], imgAlreadyFailed);
    assert.equal(imgAlreadyFailed.style.visibility, 'visible');

    // lazy 画像の load 完了で canvas に置換
    imgLazyLoad.complete = true;
    imgLazyLoad.naturalWidth = 1080;
    imgLazyLoad.naturalHeight = 1536;
    imgLazyLoad.dispatchEvent('load');
    assert.equal(figLazyLoad.children[0].tagName, 'canvas');
    assert.equal(figLazyLoad.children[0].getAttribute('aria-label'), 'ページ 10');

    // lazy 画像の error で visibility=visible フォールバック
    imgLazyErr.dispatchEvent('error');
    assert.equal(figLazyErr.children[0], imgLazyErr);
    assert.equal(imgLazyErr.style.visibility, 'visible');
}

// 4. DOMContentLoaded での自動実行確認
{
    const h = createHarness({ readyState: 'loading' });
    const fig = new MockElement('figure');
    const img = new MockElement('img', {
        src: 'https://cdn.example.test/auto.jpg',
        'data-fm-gv-scramble': 'baku',
    });
    img.complete = true;
    img.naturalWidth = 640;
    img.naturalHeight = 960;
    fig.appendChild(img);
    h.rootDoc.appendChild(fig);

    // loading 中はまだ置換されていない
    assert.equal(fig.children[0], img);
    h.rootDoc.dispatchEvent('DOMContentLoaded');
    assert.equal(fig.children[0].tagName, 'canvas');
}

// 5. getContext('2d') === null および drawImage 例外時のフォールバック表示確認
{
    const hNull = createHarness({ nullContext: true });
    const rowNull = new MockElement('div');
    const figNull = new MockElement('figure');
    const imgNull = new MockElement('img', {
        src: 'https://cdn.example.test/nullctx.jpg',
        'data-fm-gv-scramble': 'baku',
    });
    imgNull.complete = true;
    imgNull.naturalWidth = 1080;
    imgNull.naturalHeight = 1536;
    figNull.appendChild(imgNull);
    rowNull.appendChild(figNull);

    hNull.api.renderGigaViewerImages(rowNull);
    assert.equal(figNull.children[0], imgNull);
    assert.equal(imgNull.style.visibility, 'visible');

    const hErr = createHarness({ throwOnDrawImage: true });
    const rowErr = new MockElement('div');
    const figErr = new MockElement('figure');
    const imgErr = new MockElement('img', {
        src: 'https://cdn.example.test/tainted.jpg',
        'data-fm-gv-scramble': 'baku',
    });
    imgErr.complete = true;
    imgErr.naturalWidth = 1080;
    imgErr.naturalHeight = 1536;
    figErr.appendChild(imgErr);
    rowErr.appendChild(figErr);

    hErr.api.renderGigaViewerImages(rowErr);
    assert.equal(figErr.children[0], imgErr);
    assert.equal(imgErr.style.visibility, 'visible');
    assert.equal(hErr.warnings.length, 1);
}

console.log('OK: gigaviewer_renderer_test');
