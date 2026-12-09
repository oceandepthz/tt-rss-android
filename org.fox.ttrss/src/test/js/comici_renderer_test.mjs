import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/comici/comici-renderer.js');
const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');

// 1. 静的セキュリティ要件の確認（HTML 埋め込み安全性の保証）
assert.equal(/<\/script/i.test(rendererJsSource), false, 'comici-renderer.js に生の </script> を含めてはならない');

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
        this._textContent = '';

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
        return '';
    }

    set innerHTML(val) {
        if (val === '') {
            this.children = [];
            this._textContent = '';
        }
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

    removeAttribute(name) {
        const lower = name.toLowerCase();
        this.attrs.delete(lower);
        if (lower.startsWith('data-')) {
            const camel = lower.slice(5).replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
            delete this.dataset[camel];
        }
    }

    appendChild(child) {
        child.parentNode = this;
        this.children.push(child);
        return child;
    }

    addEventListener(type, fn) {
        if (!this.listeners.has(type)) {
            this.listeners.set(type, []);
        }
        this.listeners.get(type).push(fn);
    }

    dispatchEvent(type) {
        const list = this.listeners.get(type) || [];
        for (const fn of list) {
            fn({ type, target: this });
        }
    }

    click() {
        this.dispatchEvent('click');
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
}

function matchesSelector(el, selector) {
    if (selector === 'script[data-comici-session]') {
        return el.tagName === 'script' && el.getAttribute('data-comici-session') !== null;
    }
    if (selector === '.fm-comici-viewer[data-fm-comici-vid][data-fm-comici-api]') {
        const classes = (el.className || '').split(/\s+/);
        return classes.includes('fm-comici-viewer')
            && el.getAttribute('data-fm-comici-vid') !== null
            && el.getAttribute('data-fm-comici-api') !== null;
    }
    return false;
}

function createHarness({
    readyState = 'complete',
    sessionToken = '0123456789abcdef0123456789abcdef',
    fetchImpl = null,
    useIntersectionObserver = false,
    nullContext = false,
    throwOnDrawImage = false,
    naturalWidth = 840,
    naturalHeight = 1200,
    failImageLoadOnceForUrl = null,
} = {}) {
    const warnings = [];
    const createdObjUrls = [];
    const revokedObjUrls = [];
    let objSeq = 0;
    let observerInstance = null;
    let failedOnceDone = false;

    const rootDoc = new MockElement('document');
    rootDoc.readyState = readyState;
    const scriptEl = new MockElement('script', sessionToken ? { 'data-comici-session': sessionToken } : {});
    rootDoc.currentScript = scriptEl;

    rootDoc.createElement = (tag) => {
        const el = new MockElement(tag);
        if (tag === 'canvas') {
            el.nullContext = nullContext;
            el.throwOnDrawImage = throwOnDrawImage;
        }
        return el;
    };

    class MockImage {
        constructor() {
            this._src = '';
            this.naturalWidth = naturalWidth;
            this.naturalHeight = naturalHeight;
            this.onload = null;
            this.onerror = null;
        }

        get src() {
            return this._src;
        }

        set src(val) {
            this._src = val;
            queueMicrotask(() => {
                if (failImageLoadOnceForUrl && !failedOnceDone && val === failImageLoadOnceForUrl) {
                    failedOnceDone = true;
                    if (this.onerror) {
                        this.onerror();
                    }
                    return;
                }
                if (this.onload) {
                    this.onload();
                }
            });
        }
    }

    const UrlApi = {
        createObjectURL(blob) {
            const url = `blob:comici/${++objSeq}`;
            createdObjUrls.push({ url, blob });
            return url;
        },
        revokeObjectURL(url) {
            revokedObjUrls.push(url);
        },
    };

    const sandbox = {
        console: {
            warn: (...args) => warnings.push(args.join(' ')),
        },
        document: rootDoc,
        window: {},
        Math,
        Error,
        Object,
        Array,
        URL: UrlApi,
        Image: MockImage,
        fetch: fetchImpl || undefined,
    };

    if (useIntersectionObserver) {
        class MockIntersectionObserver {
            constructor(cb, options) {
                this.cb = cb;
                this.options = options;
                this.observed = [];
                this.unobserved = [];
                observerInstance = this;
            }

            observe(target) {
                this.observed.push(target);
            }

            unobserve(target) {
                this.unobserved.push(target);
            }

            triggerIntersect(target) {
                this.cb([{ target, isIntersecting: true }]);
            }
        }
        sandbox.IntersectionObserver = MockIntersectionObserver;
    }

    sandbox.window = sandbox;
    sandbox.globalThis = sandbox;

    vm.runInNewContext(rendererJsSource, sandbox, { filename: 'comici-renderer.js' });

    return {
        api: sandbox.__ttrssComiciTest,
        rootDoc,
        scriptEl,
        warnings,
        createdObjUrls,
        revokedObjUrls,
        getObserver: () => observerInstance,
    };
}

function flushMicrotasks() {
    return new Promise((resolve) => {
        setTimeout(resolve, 15);
    });
}

// 2. parseComiciScramble の検証
{
    const h = createHarness();
    const valid = [15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 0];
    assert.deepEqual(Array.from(h.api.parseComiciScramble(valid)), valid);
    assert.deepEqual(Array.from(h.api.parseComiciScramble(JSON.stringify(valid))), valid);
    assert.equal(h.api.parseComiciScramble([0, 1, 2]), null);
    assert.equal(h.api.parseComiciScramble([0, 0, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15]), null);
    assert.equal(h.api.parseComiciScramble([0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 16]), null);
    assert.equal(h.api.parseComiciScramble(['0', 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15]), null);
    assert.equal(h.api.parseComiciScramble('{invalid'), null);
}

// 3. セッション属性の抽出・自動削除と危険な permalink 拒否
{
    const h = createHarness({ sessionToken: 'deadbeef00112233445566778899aabb' });
    assert.equal(h.scriptEl.getAttribute('data-comici-session'), null);
    assert.equal(h.api.createPermalinkNode('javascript:alert(1)'), null);
    const okLink = h.api.createPermalinkNode('https://comic.example.com/episodes/1');
    assert.equal(okLink.className, 'fm-comici-fallback-link');
    assert.equal(okLink.children[0].tagName, 'a');
    assert.equal(okLink.children[0].getAttribute('href'), 'https://comic.example.com/episodes/1');
}

// 4. unscrambleComici4x4 の 4x4 列優先座標変換・端数幅・極小 3x3・例外フォールバック検証
{
    const h = createHarness();
    const perm = [15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 0];

    // 840x1200 (tileW = 210, tileH = 300)
    const img1 = new MockElement('img', { alt: 'ページ 1' });
    img1.naturalWidth = 840;
    img1.naturalHeight = 1200;
    const canvas1 = h.api.unscrambleComici4x4(img1, perm);
    assert.equal(canvas1.tagName, 'canvas');
    assert.equal(canvas1.className, 'fm-comici-canvas');
    assert.equal(canvas1.getAttribute('role'), 'img');
    assert.equal(canvas1.getAttribute('aria-label'), 'ページ 1');
    assert.equal(canvas1.lastContext.imageSmoothingEnabled, false);
    assert.equal(canvas1.lastContext.draws.length, 17);
    assert.deepEqual(canvas1.lastContext.draws[0], [img1, 0, 0, 840, 1200, 0, 0, 840, 1200]);

    // col=0, row=0 -> u=0, k=perm[0]=15 -> srcCol=3, srcRow=3
    assert.deepEqual(canvas1.lastContext.draws[1], [img1, 630, 900, 210, 300, 0, 0, 210, 300]);
    // col=0, row=1 -> u=1, k=perm[1]=14 -> srcCol=3, srcRow=2
    assert.deepEqual(canvas1.lastContext.draws[2], [img1, 630, 600, 210, 300, 0, 300, 210, 300]);
    // col=3, row=3 -> u=15, k=perm[15]=0 -> srcCol=0, srcRow=0
    assert.deepEqual(canvas1.lastContext.draws[16], [img1, 0, 0, 210, 300, 630, 900, 210, 300]);

    // 端数幅 850x1200 (tileW = 212, tileH = 300)
    const img2 = new MockElement('img');
    img2.naturalWidth = 850;
    img2.naturalHeight = 1200;
    const canvas2 = h.api.unscrambleComici4x4(img2, perm, 'ページ 2');
    assert.equal(canvas2.lastContext.draws.length, 17);
    assert.deepEqual(canvas2.lastContext.draws[0], [img2, 0, 0, 850, 1200, 0, 0, 850, 1200]);
    assert.deepEqual(canvas2.lastContext.draws[1], [img2, 636, 900, 212, 300, 0, 0, 212, 300]);

    // 極小 3x3 (tileW=0, tileH=0) -> 全体描画 1 回のみ
    const imgTiny = new MockElement('img');
    imgTiny.naturalWidth = 3;
    imgTiny.naturalHeight = 3;
    const canvasTiny = h.api.unscrambleComici4x4(imgTiny, perm);
    assert.equal(canvasTiny.lastContext.draws.length, 1);

    // getContext('2d') === null や drawImage 例外
    const hNull = createHarness({ nullContext: true });
    assert.equal(hNull.api.unscrambleComici4x4(img1, perm), null);
    const hThrow = createHarness({ throwOnDrawImage: true });
    assert.throws(() => hThrow.api.unscrambleComici4x4(img1, perm));
}

// 5. IntersectionObserver 遅延読込・並列上限 3・ObjectURL 解放・二重アタッチ防止
await (async () => {
    const fetchCalls = [];
    const deferredImages = new Map();
    const perm = [15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 0];

    const h = createHarness({
        useIntersectionObserver: true,
        fetchImpl(url) {
            fetchCalls.push(url);
            if (url.startsWith('https://appassets.androidplatform.net/comici/contents')) {
                return Promise.resolve({
                    ok: true,
                    json: () => Promise.resolve({
                        ok: true,
                        totalPages: 5,
                        pages: [0, 1, 2, 3, 4].map((i) => ({
                            index: i,
                            width: 840,
                            height: 1200,
                            scramble: perm,
                            token: `tok_${i}`,
                        })),
                    }),
                });
            }
            if (url.startsWith('https://appassets.androidplatform.net/comici/image')) {
                return new Promise((resolve) => {
                    deferredImages.set(url, () => resolve({
                        ok: true,
                        blob: () => Promise.resolve({ size: 128 }),
                    }));
                });
            }
            return Promise.reject(new Error('unexpected url'));
        },
    });

    const row = new MockElement('div', { class: 'fm-comici-episode' });
    const viewer = new MockElement('div', {
        class: 'fm-comici-viewer',
        'data-fm-comici-vid': 'vid_12345678',
        'data-fm-comici-api': 'https://comic.example.com',
        'data-fm-comici-cid': 'cid_1',
        'data-fm-comici-permalink': 'https://comic.example.com/episodes/1',
        // af_feedmod の既存属性が残っていても Android 側で発火すること
        'data-fm-comici-attached': '1',
    });
    row.appendChild(viewer);

    h.api.renderComiciViewers(row);
    // 再呼び出ししても二重起動しない
    h.api.renderComiciViewers(row);
    assert.equal(fetchCalls.length, 1);
    assert.ok(fetchCalls[0].includes('session=0123456789abcdef0123456789abcdef'));
    assert.ok(fetchCalls[0].includes('vid=vid_12345678'));

    await flushMicrotasks();

    const observer = h.getObserver();
    assert.equal(observer.observed.length, 5);
    assert.equal(observer.observed[0].style.aspectRatio, '840 / 1200');

    // 4 ページ同時交差しても MAX_CONCURRENCY = 3 までしか同時フェッチしない
    for (let i = 0; i < 4; i++) {
        observer.triggerIntersect(observer.observed[i]);
    }
    assert.equal(deferredImages.size, 3);

    // 1 つ目を完了すると 4 つ目が開始される
    const firstImgUrl = Array.from(deferredImages.keys())[0];
    deferredImages.get(firstImgUrl)();
    await flushMicrotasks();
    assert.equal(deferredImages.size, 4);
    assert.equal(h.revokedObjUrls.length, 1);

    // 残りすべて完了
    for (const [u, resolveFn] of deferredImages.entries()) {
        if (u !== firstImgUrl) {
            resolveFn();
        }
    }
    await flushMicrotasks();

    const figures = viewer.children[0].children;
    for (let i = 0; i < 4; i++) {
        assert.equal(figures[i].children[0].tagName, 'canvas');
        assert.equal(figures[i].style.aspectRatio, '');
    }
    // 5 ページ目はまだ交差していないため待機中のまま
    assert.equal(figures[4].children[0].className, 'fm-comici-status');
    assert.equal(h.revokedObjUrls.length, 4);
})();

// 6. 取得失敗時のメッセージ・再読み込みボタンによる復旧確認（contents 失敗 + ページ失敗 + drawImage 例外）
await (async () => {
    let contentsFailOnce = true;
    let pageFailOnce = true;
    const perm = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15];

    const h = createHarness({
        fetchImpl(url) {
            if (url.includes('/comici/contents')) {
                if (contentsFailOnce) {
                    contentsFailOnce = false;
                    return Promise.resolve({ ok: false });
                }
                return Promise.resolve({
                    ok: true,
                    json: () => Promise.resolve({
                        ok: true,
                        totalPages: 1,
                        pages: [{ index: 0, width: 840, height: 1200, scramble: perm, token: 'tok_retry' }],
                    }),
                });
            }
            if (url.includes('/comici/image')) {
                if (pageFailOnce) {
                    pageFailOnce = false;
                    return Promise.resolve({ ok: false });
                }
                return Promise.resolve({
                    ok: true,
                    blob: () => Promise.resolve({ size: 64 }),
                });
            }
            return Promise.reject(new Error('unexpected'));
        },
    });

    const viewer = new MockElement('div', {
        class: 'fm-comici-viewer',
        'data-fm-comici-vid': 'vid_retry_test',
        'data-fm-comici-api': 'https://comic.example.com',
        'data-fm-comici-permalink': 'https://comic.example.com/episodes/retry',
    });

    h.api.mountComiciViewer(viewer);
    await flushMicrotasks();

    // 初回 contents 失敗 -> .fm-comici-notice + .fm-comici-retry + .fm-comici-fallback-link
    assert.equal(viewer.children[0].className, 'fm-comici-notice');
    assert.equal(viewer.children[1].className, 'fm-comici-retry');
    assert.equal(viewer.children[2].className, 'fm-comici-fallback-link');

    // 再読み込みクリック -> contents 成功、続いてページ 1 失敗 -> ページ単位再読み込みボタン
    viewer.children[1].click();
    await flushMicrotasks();

    const figure = viewer.children[0].children[0];
    assert.equal(figure.children[0].className, 'fm-comici-notice');
    assert.equal(figure.children[1].className, 'fm-comici-retry');

    // ページ単位再読み込みクリック -> 成功して canvas になる
    figure.children[1].click();
    await flushMicrotasks();
    assert.equal(figure.children[0].tagName, 'canvas');

    // drawImage 例外時もエラーフォールバックになり、URL が解放される
    const hErr = createHarness({
        throwOnDrawImage: true,
        fetchImpl(url) {
            if (url.includes('/comici/contents')) {
                return Promise.resolve({
                    ok: true,
                    json: () => Promise.resolve({
                        ok: true,
                        totalPages: 1,
                        pages: [{ index: 0, width: 840, height: 1200, scramble: perm, token: 'tok_err' }],
                    }),
                });
            }
            return Promise.resolve({
                ok: true,
                blob: () => Promise.resolve({ size: 64 }),
            });
        },
    });
    const viewerErr = new MockElement('div', {
        class: 'fm-comici-viewer',
        'data-fm-comici-vid': 'vid_draw_err',
        'data-fm-comici-api': 'https://comic.example.com',
    });
    hErr.api.mountComiciViewer(viewerErr);
    await flushMicrotasks();
    const errFig = viewerErr.children[0].children[0];
    assert.equal(errFig.children[0].className, 'fm-comici-notice');
    assert.equal(errFig.children[1].className, 'fm-comici-retry');
    assert.equal(hErr.revokedObjUrls.length, 1);
    assert.equal(hErr.warnings.length, 1);
})();

console.log('OK: comici_renderer_test');
