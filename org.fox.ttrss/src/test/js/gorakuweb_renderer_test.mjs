import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/gorakuweb/gorakuweb-renderer.js');
const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');

class MockElement {
	constructor(tagName, attrs = {}) {
		this.tagName = tagName.toLowerCase();
		this.attrs = new Map();
		this.children = [];
		this.parentNode = null;
		this.dataset = {};
		this.style = {};
		this.listeners = new Map();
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

	get alt() {
		return this.getAttribute('alt') || '';
	}

	set alt(val) {
		this.setAttribute('alt', val);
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
			for (const c of this.children) {
				c.parentNode = null;
			}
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

	cloneNode(deep = false) {
		const copy = new MockElement(this.tagName);
		for (const [k, v] of this.attrs.entries()) {
			copy.attrs.set(k, v);
		}
		copy._textContent = this._textContent;
		if (deep) {
			for (const child of this.children) {
				copy.appendChild(child.cloneNode(true));
			}
		}
		return copy;
	}

	addEventListener(type, fn) {
		if (!this.listeners.has(type)) {
			this.listeners.set(type, []);
		}
		this.listeners.get(type).push(fn);
	}

	click() {
		const list = this.listeners.get('click') || [];
		for (const fn of list) {
			fn();
		}
	}

	findAll(predicate, acc = []) {
		if (predicate(this)) {
			acc.push(this);
		}
		for (const c of this.children) {
			if (c instanceof MockElement) {
				c.findAll(predicate, acc);
			}
		}
		return acc;
	}

	hasClass(cls) {
		return this.className.split(/\s+/).includes(cls);
	}

	querySelector(selector) {
		if (selector === '.fm-gorakuweb-thumbnail') {
			return this.findAll((el) => el.hasClass('fm-gorakuweb-thumbnail'))[0] || null;
		}
		if (selector === '.fm-gorakuweb-intro') {
			return this.findAll((el) => el.hasClass('fm-gorakuweb-intro'))[0] || null;
		}
		return null;
	}
}

function flushMicrotasks() {
	return new Promise((resolve) => setTimeout(resolve, 0));
}

function createHarness(fetchImpl, options = {}) {
	const createdUrls = [];
	const revokedUrls = [];
	const observers = [];
	const windowListeners = new Map();
	const images = [];
	let urlSeq = 0;

	const scriptEl = new MockElement('script', {
		'data-gorakuweb-session': options.initialSession || '0123456789abcdef0123456789abcdef'
	});

	const viewers = options.viewers || [];

	class MockImage extends MockElement {
		constructor() {
			super('img');
			this._src = '';
			this.onload = null;
			this.onerror = null;
			images.push(this);
		}

		get loading() {
			return this.getAttribute('loading') || 'auto';
		}

		set loading(val) {
			this.setAttribute('loading', val);
		}

		get src() {
			return this._src;
		}

		set src(val) {
			this._src = val;
			// 実ブラウザ（Chromium / Android WebView）仕様:
			// DOM 未接続かつ loading="lazy" の <img> はロード開始せず onload / onerror が発火しない
			if (!this.parentNode && String(this.getAttribute('loading') || '').toLowerCase() === 'lazy') {
				return;
			}
			if (!options.manualImageLoad) {
				queueMicrotask(() => {
					if (typeof this.onload === 'function') {
						this.onload();
					}
				});
			}
		}
	}

	class MockIntersectionObserver {
		constructor(callback, opts) {
			this.callback = callback;
			this.options = opts;
			this.observed = [];
			this.unobserved = [];
			observers.push(this);
		}

		observe(target) {
			this.observed.push(target);
		}

		unobserve(target) {
			this.unobserved.push(target);
		}

		trigger(targets) {
			this.callback(targets.map((target) => ({ isIntersecting: true, target })));
		}
	}

	const documentMock = {
		readyState: 'complete',
		currentScript: scriptEl,
		createElement(tag) {
			return new MockElement(tag);
		},
		querySelector(selector) {
			if (selector === 'script[data-gorakuweb-session]') {
				return scriptEl.getAttribute('data-gorakuweb-session') ? scriptEl : null;
			}
			return null;
		},
		querySelectorAll(selector) {
			if (selector === '.fm-gorakuweb-viewer[data-fm-gorakuweb-tid][data-fm-gorakuweb-eid]') {
				return viewers;
			}
			return [];
		},
		addEventListener() {}
	};

	const urlApi = {
		createObjectURL(blob) {
			urlSeq += 1;
			const u = `blob:gorakuweb/${urlSeq}/${blob && blob.size ? blob.size : 0}`;
			createdUrls.push(u);
			return u;
		},
		revokeObjectURL(url) {
			revokedUrls.push(url);
		}
	};

	const windowMock = {
		URL: urlApi,
		Image: MockImage,
		fetch: fetchImpl,
		IntersectionObserver: options.disableObserver ? undefined : MockIntersectionObserver,
		addEventListener(type, fn) {
			if (!windowListeners.has(type)) {
				windowListeners.set(type, []);
			}
			windowListeners.get(type).push(fn);
		},
		dispatchEvent(type) {
			for (const fn of windowListeners.get(type) || []) {
				fn();
			}
		}
	};

	const sandbox = {
		document: documentMock,
		window: windowMock,
		URL: urlApi,
		Image: MockImage,
		fetch: fetchImpl,
		console,
		encodeURIComponent
	};
	sandbox.globalThis = sandbox;

	vm.runInNewContext(rendererJsSource, sandbox, { filename: 'gorakuweb-renderer.js' });

	return {
		api: sandbox.__ttrssGorakuwebTest,
		scriptEl,
		documentMock,
		observers,
		createdUrls,
		revokedUrls,
		images,
		windowMock
	};
}

test('正常描画: IntersectionObserver・同時上限3・サムネイル/イントロ維持・Blob URL解放', async () => {
	const viewer = new MockElement('div', {
		class: 'fm-gorakuweb-viewer',
		'data-fm-gorakuweb-tid': '1778636663673823603',
		'data-fm-gorakuweb-eid': '3245449538020182016',
		'data-fm-gorakuweb-permalink': 'https://gorakuweb.com/episode/1778636663673823603/3245449538020182016'
	});
	const thumbWrap = new MockElement('figure', { class: 'fm-gorakuweb-thumbnail' });
	const introWrap = new MockElement('p', { class: 'fm-gorakuweb-intro' });
	introWrap.textContent = '作品イントロ';
	viewer.appendChild(thumbWrap);
	viewer.appendChild(introWrap);

	const requests = [];
	const pendingImageResolvers = [];
	let maxActiveImages = 0;
	let currentActiveImages = 0;

	const pagesPayload = Array.from({ length: 5 }, (_, idx) => ({
		index: idx,
		width: 844,
		height: 1200,
		alt: idx === 0 ? '表紙ページ' : '',
		token: `tok_${idx}`.padEnd(32, 'a')
	}));

	const h = createHarness((url) => {
		requests.push(url);
		if (url.startsWith('https://appassets.androidplatform.net/gorakuweb/viewer?')) {
			return Promise.resolve({
				ok: true,
				status: 200,
				json: () => Promise.resolve({
					ok: true,
					titleId: '1778636663673823603',
					episodeId: '3245449538020182016',
					totalPages: 5,
					pages: pagesPayload
				})
			});
		}
		if (url.startsWith('https://appassets.androidplatform.net/gorakuweb/image?')) {
			currentActiveImages += 1;
			maxActiveImages = Math.max(maxActiveImages, currentActiveImages);
			return new Promise((resolve) => {
				pendingImageResolvers.push(() => {
					currentActiveImages -= 1;
					resolve({
						ok: true,
						status: 200,
						blob: () => Promise.resolve({ size: 128 })
					});
				});
			});
		}
		throw new Error(`unexpected url: ${url}`);
	}, { viewers: [viewer] });

	// 初回スクリプト属性が削除されていること
	assert.equal(h.scriptEl.getAttribute('data-gorakuweb-session'), null);
	// 読込中はサムネイル・イントロが維持されること
	assert.equal(viewer.findAll((el) => el.hasClass('fm-gorakuweb-thumbnail')).length, 1);
	assert.equal(viewer.findAll((el) => el.hasClass('fm-gorakuweb-intro')).length, 1);
	assert.equal(requests.length, 1);
	assert.ok(requests[0].includes('tid=1778636663673823603&eid=3245449538020182016'));

	await flushMicrotasks();

	const figures = viewer.findAll((el) => el.hasClass('fm-gorakuweb-page'));
	assert.equal(figures.length, 5);
	assert.equal(figures[0].style.aspectRatio, '844 / 1200');
	assert.equal(h.observers.length, 1);
	assert.equal(h.observers[0].options.rootMargin, '600px 0px');

	// 全 5 ページを可視化しても同時接続上限は 3
	h.observers[0].trigger(figures);
	assert.equal(maxActiveImages, 3);
	assert.equal(pendingImageResolvers.length, 3);

	while (pendingImageResolvers.length > 0) {
		const resolveNext = pendingImageResolvers.shift();
		resolveNext();
		await flushMicrotasks();
	}
	await flushMicrotasks();

	const renderedImgs = viewer.findAll((el) => el.hasClass('fm-gorakuweb-img'));
	assert.equal(renderedImgs.length, 5);
	assert.equal(renderedImgs[0].alt, '表紙ページ');
	assert.equal(renderedImgs[1].alt, 'ページ 2');
	assert.equal(renderedImgs[0].getAttribute('width'), '844');
	assert.equal(renderedImgs[0].getAttribute('height'), '1200');
	for (const img of renderedImgs) {
		assert.notEqual(img.getAttribute('loading'), 'lazy');
	}
	assert.equal(h.createdUrls.length, 5);
	assert.equal(h.revokedUrls.length, 0);

	// 二重マウント防止
	h.api.renderGorakuwebViewers(h.documentMock);
	assert.equal(requests.filter((u) => u.includes('/gorakuweb/viewer?')).length, 1);

	// pagehide で全 Blob URL が解放されること
	h.windowMock.dispatchEvent('pagehide');
	assert.deepEqual(h.revokedUrls, h.createdUrls);
});

test('episode_unavailable 案内表示（リトライなし・元ページリンクあり）', async () => {
	const viewer = new MockElement('div', {
		class: 'fm-gorakuweb-viewer',
		'data-fm-gorakuweb-tid': '1778636663673823603',
		'data-fm-gorakuweb-eid': '6546353979100357012',
		'data-fm-gorakuweb-permalink': 'https://gorakuweb.com/episode/1778636663673823603/6546353979100357012'
	});

	createHarness(() => Promise.resolve({
		ok: true,
		status: 200,
		json: () => Promise.resolve({ ok: false, error: 'episode_unavailable' })
	}), { viewers: [viewer] });

	await flushMicrotasks();

	const notices = viewer.findAll((el) => el.hasClass('fm-gorakuweb-notice'));
	const retries = viewer.findAll((el) => el.hasClass('fm-gorakuweb-retry'));
	const links = viewer.findAll((el) => el.hasClass('fm-gorakuweb-fallback-link'));
	assert.equal(notices.length, 1);
	assert.ok(notices[0].textContent.includes('ゴラクうぇぶ!上で有料・閲覧制限または公開終了'));
	assert.equal(retries.length, 0);
	assert.equal(links.length, 1);
});

test('失敗時リトライ: ビューアー失敗(全体)・ページ502(個別)・ページ403(全体再解決+解放)', async () => {
	const viewer = new MockElement('div', {
		class: 'fm-gorakuweb-viewer',
		'data-fm-gorakuweb-tid': '1778636663673823603',
		'data-fm-gorakuweb-eid': '3245449538020182016',
		'data-fm-gorakuweb-permalink': 'https://gorakuweb.com/episode/1778636663673823603/3245449538020182016'
	});

	let viewerCallCount = 0;
	let imageCallCount = 0;
	const token1 = '11111111111111111111111111111111';
	const token2 = '22222222222222222222222222222222';
	const token3 = '33333333333333333333333333333333';

	const h = createHarness((url) => {
		if (url.startsWith('https://appassets.androidplatform.net/gorakuweb/viewer?')) {
			viewerCallCount += 1;
			if (viewerCallCount === 1) {
				return Promise.resolve({
					ok: false,
					status: 502,
					json: () => Promise.resolve({ ok: false, error: 'http_500' })
				});
			}
			const tok = viewerCallCount === 2 ? token1 : token2;
			return Promise.resolve({
				ok: true,
				status: 200,
				json: () => Promise.resolve({
					ok: true,
					totalPages: 2,
					pages: [
						{ index: 0, width: 844, height: 1200, alt: 'P1', token: token3 },
						{ index: 1, width: 844, height: 1200, alt: 'P2', token: tok }
					]
				})
			});
		}
		if (url.startsWith('https://appassets.androidplatform.net/gorakuweb/image?')) {
			imageCallCount += 1;
			if (url.includes(token3)) {
				return Promise.resolve({
					ok: true,
					status: 200,
					blob: () => Promise.resolve({ size: 200 })
				});
			}
			if (url.includes(token1)) {
				// 1 回目: 502 一時エラー / 2 回目: 403 期限切れ
				const status = imageCallCount <= 2 ? 502 : 403;
				return Promise.resolve({ ok: false, status });
			}
			return Promise.resolve({
				ok: true,
				status: 200,
				blob: () => Promise.resolve({ size: 256 })
			});
		}
		throw new Error(`unexpected url: ${url}`);
	}, { viewers: [viewer], disableObserver: true });

	// 1. ビューアー失敗 -> 全体再読み込み
	await flushMicrotasks();
	let retryBtns = viewer.findAll((el) => el.hasClass('fm-gorakuweb-retry'));
	assert.equal(retryBtns.length, 1);
	retryBtns[0].click();
	await flushMicrotasks();
	await flushMicrotasks();
	assert.equal(viewerCallCount, 2);
	assert.equal(h.createdUrls.length, 1);

	// 2. ページ 502 失敗 -> 個別再読み込み（viewerCallCount 増えない）
	retryBtns = viewer.findAll((el) => el.hasClass('fm-gorakuweb-retry'));
	assert.equal(retryBtns.length, 1);
	retryBtns[0].click();
	await flushMicrotasks();
	assert.equal(viewerCallCount, 2);

	// 3. ページ 403（期限切れ） -> 全体再解決で旧 Blob URL 解放＋全ページ成功
	const notices = viewer.findAll((el) => el.hasClass('fm-gorakuweb-notice'));
	assert.ok(notices[0].textContent.includes('有効期限が切れました'));
	const prevCreated = [...h.createdUrls];
	retryBtns = viewer.findAll((el) => el.hasClass('fm-gorakuweb-retry'));
	retryBtns[0].click();
	await flushMicrotasks();
	await flushMicrotasks();
	assert.equal(viewerCallCount, 3);
	assert.deepEqual(h.revokedUrls, prevCreated);
	assert.equal(viewer.findAll((el) => el.hasClass('fm-gorakuweb-img')).length, 2);
});

test('img.onerror 時は Blob URL を即解放して個別リトライ表示する', async () => {
	const viewer = new MockElement('div', {
		class: 'fm-gorakuweb-viewer',
		'data-fm-gorakuweb-tid': '10',
		'data-fm-gorakuweb-eid': '20'
	});

	const h = createHarness((url) => {
		if (url.startsWith('https://appassets.androidplatform.net/gorakuweb/viewer?')) {
			return Promise.resolve({
				ok: true,
				status: 200,
				json: () => Promise.resolve({
					ok: true,
					pages: [{ index: 0, width: 844, height: 1200, alt: '', token: 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa' }]
				})
			});
		}
		return Promise.resolve({
			ok: true,
			status: 200,
			blob: () => Promise.resolve({ size: 50 })
		});
	}, { viewers: [viewer], disableObserver: true, manualImageLoad: true });

	await flushMicrotasks();
	assert.equal(h.images.length, 1);
	assert.equal(h.createdUrls.length, 1);

	h.images[0].onerror();
	assert.deepEqual(h.revokedUrls, [h.createdUrls[0]]);
	assert.equal(viewer.findAll((el) => el.hasClass('fm-gorakuweb-retry')).length, 1);
});
