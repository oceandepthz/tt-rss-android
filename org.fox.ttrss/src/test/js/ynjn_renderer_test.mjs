import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/ynjn/ynjn-renderer.js');
const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');

// 1. 静的セキュリティ要件の確認（HTML 埋め込み安全性の保証）
assert.equal(/<\/script/i.test(rendererJsSource), false, 'ynjn-renderer.js に生の </script> を含めてはならない');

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
    if (selector === 'img[data-fm-ynjn-scramble]') {
        return el.tagName === 'img' && el.getAttribute('data-fm-ynjn-scramble') !== null;
    }
    if (selector === 'img[data-fm-ynjn-scramble="grid4x4"]') {
        return el.tagName === 'img' && el.getAttribute('data-fm-ynjn-scramble') === 'grid4x4';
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

    vm.runInNewContext(rendererJsSource, sandbox, { filename: 'ynjn-renderer.js' });

    return {
        api: sandbox.__ttrssYnjnTest,
        rootDoc,
        warnings,
    };
}

// 2. 読み込み済み grid4x4 画像（840x1200 / 端数幅 850x1200 / 極小 3x3）の canvas 置換と 4x4 転置座標検証
{
    const h = createHarness();
    const row = new MockElement('div', { class: 'fm-ynjn-episode' });

    // 4 で割り切れる 840x1200: 単純 4 分割 cellW = floor(840/4) = 210, cellH = floor(1200/4) = 300
    // （GigaViewer 方式 floor(840/32)*8 = 208 ではないことを確認）
    const fig1 = new MockElement('figure', { class: 'fm-ynjn-page' });
    const img1 = new MockElement('img', {
        class: 'fm-ynjn-img',
        src: 'https://public.ynjn.jp/web_page/1.webp',
        alt: 'ページ 1',
        'data-fm-ynjn-scramble': 'grid4x4',
    });
    img1.complete = true;
    img1.naturalWidth = 840;
    img1.naturalHeight = 1200;
    fig1.appendChild(img1);
    row.appendChild(fig1);

    // 端数幅 850x1200（850 % 4 = 2, cellW = 212, cellH = 300）＋ data-fm-ynjn-attached="1" 残存・空白/大文字混在
    const fig2 = new MockElement('figure', { class: 'fm-ynjn-page' });
    const img2 = new MockElement('img', {
        class: 'fm-ynjn-img',
        src: 'https://public.ynjn.jp/web_page/2.webp',
        alt: 'ページ 2',
        'data-fm-ynjn-scramble': ' GRID4X4 ',
        'data-fm-ynjn-attached': '1',
    });
    img2.complete = true;
    img2.naturalWidth = 850;
    img2.naturalHeight = 1200;
    fig2.appendChild(img2);
    row.appendChild(fig2);

    // 極小サイズ 3x3（cellW = 0, cellH = 0）でも例外にならず全体描画のみ 1 回実行
    const figTiny = new MockElement('figure', { class: 'fm-ynjn-page' });
    const imgTiny = new MockElement('img', {
        class: 'fm-ynjn-img',
        src: 'https://public.ynjn.jp/web_page/tiny.webp',
        'data-fm-ynjn-scramble': 'grid4x4',
    });
    imgTiny.complete = true;
    imgTiny.naturalWidth = 3;
    imgTiny.naturalHeight = 3;
    figTiny.appendChild(imgTiny);
    row.appendChild(figTiny);

    // 非スクランブル画像・サムネイル・GigaViewer 画像・未知方式は置換されないこと
    const figPlain = new MockElement('figure', { class: 'fm-ynjn-page' });
    const imgPlain = new MockElement('img', {
        class: 'fm-ynjn-img',
        src: 'https://public.ynjn.jp/web_page/plain.webp',
        alt: 'ページ 3',
    });
    imgPlain.complete = true;
    imgPlain.naturalWidth = 840;
    imgPlain.naturalHeight = 1200;
    figPlain.appendChild(imgPlain);
    row.appendChild(figPlain);

    const figThumb = new MockElement('figure', { class: 'fm-ynjn-thumbnail' });
    const imgThumb = new MockElement('img', {
        class: 'fm-ynjn-thumb-img',
        src: 'https://public.ynjn.jp/thumb.webp',
        alt: 'サムネイル',
    });
    imgThumb.complete = true;
    imgThumb.naturalWidth = 240;
    imgThumb.naturalHeight = 340;
    figThumb.appendChild(imgThumb);
    row.appendChild(figThumb);

    const figGv = new MockElement('figure', { class: 'fm-gigaviewer-page' });
    const imgGv = new MockElement('img', {
        class: 'fm-gigaviewer-img',
        src: 'https://cdn-img.comic-days.com/public/page/1',
        'data-fm-gv-scramble': 'baku',
    });
    imgGv.complete = true;
    imgGv.naturalWidth = 1125;
    imgGv.naturalHeight = 1600;
    figGv.appendChild(imgGv);
    row.appendChild(figGv);

    const figOther = new MockElement('figure', { class: 'fm-ynjn-page' });
    const imgOther = new MockElement('img', {
        class: 'fm-ynjn-img',
        src: 'https://public.ynjn.jp/web_page/other.webp',
        'data-fm-ynjn-scramble': 'other',
    });
    imgOther.complete = true;
    imgOther.naturalWidth = 840;
    imgOther.naturalHeight = 1200;
    figOther.appendChild(imgOther);
    row.appendChild(figOther);

    h.api.renderYnjnImages(row);

    // fig1: 840x1200 検証
    const canvas1 = fig1.children[0];
    assert.equal(canvas1.tagName, 'canvas');
    assert.equal(canvas1.className, 'fm-ynjn-canvas');
    assert.equal(canvas1.getAttribute('role'), 'img');
    assert.equal(canvas1.getAttribute('aria-label'), 'ページ 1');
    assert.equal(canvas1.width, 840);
    assert.equal(canvas1.height, 1200);
    assert.equal(canvas1.lastContext.imageSmoothingEnabled, false);

    // 全体描画 1 回 + 4x4 転置 16 回 = 17 回
    const draws1 = canvas1.lastContext.draws;
    assert.equal(draws1.length, 17);
    assert.deepEqual(draws1[0], [img1, 0, 0, 840, 1200, 0, 0, 840, 1200]);
    for (let i = 0; i < 16; i++) {
        const srcX = (i % 4) * 210;
        const srcY = Math.floor(i / 4) * 300;
        const dstIdx = 4 * (i % 4) + Math.floor(i / 4);
        const dstX = (dstIdx % 4) * 210;
        const dstY = Math.floor(dstIdx / 4) * 300;
        assert.deepEqual(draws1[i + 1], [img1, srcX, srcY, 210, 300, dstX, dstY, 210, 300]);
    }
    // i = 1 -> dstIdx = 4, i = 4 -> dstIdx = 1, i = 15 -> dstIdx = 15 の座標を明示確認
    assert.deepEqual(draws1[2], [img1, 210, 0, 210, 300, 0, 300, 210, 300]);
    assert.deepEqual(draws1[5], [img1, 0, 300, 210, 300, 210, 0, 210, 300]);
    assert.deepEqual(draws1[16], [img1, 630, 900, 210, 300, 630, 900, 210, 300]);

    // fig2: 端数幅 850x1200・data-fm-ynjn-attached="1" 残存検証
    const canvas2 = fig2.children[0];
    assert.equal(canvas2.tagName, 'canvas');
    assert.equal(canvas2.width, 850);
    assert.equal(canvas2.height, 1200);
    const draws2 = canvas2.lastContext.draws;
    assert.equal(draws2.length, 17);
    assert.deepEqual(draws2[0], [img2, 0, 0, 850, 1200, 0, 0, 850, 1200]);
    // cellW = 212, cellH = 300
    assert.deepEqual(draws2[2], [img2, 212, 0, 212, 300, 0, 300, 212, 300]);

    // figTiny: 3x3（cellW=0, cellH=0）は全体描画 1 回のみ
    const canvasTiny = figTiny.children[0];
    assert.equal(canvasTiny.tagName, 'canvas');
    assert.equal(canvasTiny.width, 3);
    assert.equal(canvasTiny.height, 3);
    assert.equal(canvasTiny.lastContext.draws.length, 1);
    assert.deepEqual(canvasTiny.lastContext.draws[0], [imgTiny, 0, 0, 3, 3, 0, 0, 3, 3]);

    // 非対象画像はそのまま残る
    assert.equal(figPlain.children[0], imgPlain);
    assert.equal(figThumb.children[0], imgThumb);
    assert.equal(figGv.children[0], imgGv);
    assert.equal(figOther.children[0], imgOther);
}

// 3. 未ロード画像（loading="lazy" 等）: load 発火で置換、error 発火でフォールバック、事前失敗済み画像もフォールバック
{
    const h = createHarness({ readyState: 'loading' });
    const row = new MockElement('div', { class: 'fm-ynjn-episode' });

    const figLazyLoad = new MockElement('figure');
    const imgLazyLoad = new MockElement('img', {
        src: 'https://public.ynjn.jp/web_page/lazy1.webp',
        alt: 'ページ 10',
        'data-fm-ynjn-scramble': 'grid4x4',
    });
    figLazyLoad.appendChild(imgLazyLoad);
    row.appendChild(figLazyLoad);

    const figLazyErr = new MockElement('figure');
    const imgLazyErr = new MockElement('img', {
        src: 'https://public.ynjn.jp/web_page/lazy_err.webp',
        'data-fm-ynjn-scramble': 'grid4x4',
    });
    figLazyErr.appendChild(imgLazyErr);
    row.appendChild(figLazyErr);

    const figAlreadyFailed = new MockElement('figure');
    const imgAlreadyFailed = new MockElement('img', {
        src: 'https://public.ynjn.jp/web_page/broken_early.webp',
        'data-fm-ynjn-scramble': 'grid4x4',
    });
    imgAlreadyFailed.complete = true;
    imgAlreadyFailed.naturalWidth = 0;
    imgAlreadyFailed.naturalHeight = 0;
    figAlreadyFailed.appendChild(imgAlreadyFailed);
    row.appendChild(figAlreadyFailed);

    h.api.renderYnjnImages(row);
    // 再呼び出ししてもリスナー二重登録されないこと
    h.api.renderYnjnImages(row);
    assert.equal(imgLazyLoad.listeners.get('load').length, 1);

    // 既に読み込み失敗済み画像は即座に visibility=visible で表示フォールバックされること
    assert.equal(figAlreadyFailed.children[0], imgAlreadyFailed);
    assert.equal(imgAlreadyFailed.style.visibility, 'visible');

    // lazy 画像の load 完了で canvas に置換
    imgLazyLoad.complete = true;
    imgLazyLoad.naturalWidth = 840;
    imgLazyLoad.naturalHeight = 1200;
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
        src: 'https://public.ynjn.jp/web_page/auto.webp',
        'data-fm-ynjn-scramble': 'grid4x4',
    });
    img.complete = true;
    img.naturalWidth = 840;
    img.naturalHeight = 1200;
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
        src: 'https://public.ynjn.jp/web_page/nullctx.webp',
        'data-fm-ynjn-scramble': 'grid4x4',
    });
    imgNull.complete = true;
    imgNull.naturalWidth = 840;
    imgNull.naturalHeight = 1200;
    figNull.appendChild(imgNull);
    rowNull.appendChild(figNull);

    hNull.api.renderYnjnImages(rowNull);
    assert.equal(figNull.children[0], imgNull);
    assert.equal(imgNull.style.visibility, 'visible');

    const hErr = createHarness({ throwOnDrawImage: true });
    const rowErr = new MockElement('div');
    const figErr = new MockElement('figure');
    const imgErr = new MockElement('img', {
        src: 'https://public.ynjn.jp/web_page/tainted.webp',
        'data-fm-ynjn-scramble': 'grid4x4',
    });
    imgErr.complete = true;
    imgErr.naturalWidth = 840;
    imgErr.naturalHeight = 1200;
    figErr.appendChild(imgErr);
    rowErr.appendChild(figErr);

    hErr.api.renderYnjnImages(rowErr);
    assert.equal(figErr.children[0], imgErr);
    assert.equal(imgErr.style.visibility, 'visible');
    assert.equal(hErr.warnings.length, 1);
}

console.log('OK: ynjn_renderer_test');
