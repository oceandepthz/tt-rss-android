import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/nicomanga/nicomanga-renderer.js');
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

	querySelector(selector) {
		return this.querySelectorAll(selector)[0] || null;
	}

	querySelectorAll(selector) {
		const out = [];
		const matchClass = (el, cls) => el.className.split(/\s+/).includes(cls);
		const visit = (el) => {
			for (const child of el.children) {
				if (
					selector === '.fm-nicomanga-viewer[data-fm-nicomanga-eid]'
					&& matchClass(child, 'fm-nicomanga-viewer')
					&& child.getAttribute('data-fm-nicomanga-eid') !== null
				) {
					out.push(child);
				}
				visit(child);
			}
		};
		visit(this);
		return out;
	}
}

function findAllByClass(root, className) {
	const out = [];
	const visit = (el) => {
		if (el.className && el.className.split(/\s+/).includes(className)) {
			out.push(el);
		}
		for (const child of el.children) {
			visit(child);
		}
	};
	visit(root);
	return out;
}

function flushMicrotasks(turns = 8) {
	let p = Promise.resolve();
	for (let i = 0; i < turns; i++) {
		p = p.then(() => new Promise((resolve) => setImmediate(resolve)));
	}
	return p;
}

function createHarness(options = {}) {
	let nextUrlId = 1;
	const revokedUrls = [];
	const windowListeners = new Map();
	const observers = [];

	class MockImage extends MockElement {
		constructor() {
			super('img');
			this._src = '';
			this.onload = null;
			this.onerror = null;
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
			if (this.onload) {
				setImmediate(() => this.onload());
			}
		}
	}

	class MockIntersectionObserver {
		constructor(callback, opts) {
			this.callback = callback;
			this.opts = opts;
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
			this.callback(targets.map((target) => ({ target, isIntersecting: true })));
		}
	}

	const urlApi = {
		createObjectURL() {
			return `blob:mock-${nextUrlId++}`;
		},
		revokeObjectURL(u) {
			revokedUrls.push(u);
		}
	};

	const rootEl = new MockElement('div');
	const scriptEl = options.scriptSession
		? new MockElement('script', { 'data-nicomanga-session': options.scriptSession })
		: null;

	const documentObj = {
		readyState: 'complete',
		currentScript: scriptEl,
		createElement(tag) {
			return new MockElement(tag);
		},
		querySelector(selector) {
			if (selector === 'script[data-nicomanga-session]') {
				return scriptEl && scriptEl.getAttribute('data-nicomanga-session') !== null
					? scriptEl
					: null;
			}
			return rootEl.querySelector(selector);
		},
		querySelectorAll(selector) {
			return rootEl.querySelectorAll(selector);
		},
		addEventListener() {
			// complete のため未使用
		}
	};

	const windowObj = {
		URL: urlApi,
		Image: MockImage,
		IntersectionObserver: options.disableObserver ? undefined : MockIntersectionObserver,
		fetch: options.fetchFn,
		addEventListener(type, fn) {
			if (!windowListeners.has(type)) {
				windowListeners.set(type, []);
			}
			windowListeners.get(type).push(fn);
		},
		dispatchEvent(type) {
			const list = windowListeners.get(type) || [];
			for (const fn of list) {
				fn();
			}
		}
	};

	const sandbox = {
		console,
		document: documentObj,
		window: windowObj,
		URL: urlApi,
		Image: MockImage,
		fetch: options.fetchFn,
		encodeURIComponent,
		setImmediate,
		Promise
	};
	sandbox.globalThis = sandbox;
	vm.createContext(sandbox);
	vm.runInContext(rendererJsSource, sandbox);

	return {
		api: sandbox.__ttrssNicoMangaTest,
		rootEl,
		scriptEl,
		revokedUrls,
		observers,
		dispatchPagehide: () => windowObj.dispatchEvent('pagehide')
	};
}

test('初期セッショントークンを取得して DOM 属性を削除する', async () => {
	const requested = [];
	const h = createHarness({
		scriptSession: '0123456789abcdef0123456789abcdef',
		fetchFn: async (url) => {
			requested.push(url);
			return {
				ok: true,
				status: 200,
				json: async () => ({
					ok: false,
					error: 'episode_unavailable',
					httpStatus: 200,
					errorCode: 'NOT_PURCHASED',
					price: 80
				})
			};
		}
	});

	assert.equal(h.scriptEl.getAttribute('data-nicomanga-session'), null);

	const viewer = new MockElement('div', {
		class: 'fm-nicomanga-viewer',
		'data-fm-nicomanga-eid': '1177625',
		'data-fm-nicomanga-permalink': 'https://manga.nicovideo.jp/watch/mg1177625'
	});
	h.rootEl.appendChild(viewer);
	h.api.renderNicoMangaViewers(h.rootEl);
	await flushMicrotasks();

	assert.equal(requested.length, 1);
	assert.equal(
		requested[0],
		'https://appassets.androidplatform.net/nicomanga/viewer?session=0123456789abcdef0123456789abcdef&eid=1177625'
	);
});

test('IntersectionObserver 遅延読込・最大 3 並列制限・描画・pagehide 解放が動作する', async () => {
	let activeFetches = 0;
	let maxActiveFetches = 0;
	const pendingResolvers = [];

	const h = createHarness({
		fetchFn: (url) => {
			if (url.includes('/nicomanga/viewer?')) {
				return Promise.resolve({
					ok: true,
					status: 200,
					json: async () => ({
						ok: true,
						episodeId: 1177625,
						totalPages: 4,
						pages: [
							{ index: 0, width: 800, height: 1200, alt: 'ページ 1', token: 'tok1' },
							{ index: 1, width: 800, height: 1200, alt: 'ページ 2', token: 'tok2' },
							{ index: 2, width: 800, height: 1200, alt: 'ページ 3', token: 'tok3' },
							{ index: 3, width: 800, height: 1200, alt: 'ページ 4', token: 'tok4' }
						]
					})
				});
			}
			activeFetches++;
			if (activeFetches > maxActiveFetches) {
				maxActiveFetches = activeFetches;
			}
			return new Promise((resolve) => {
				pendingResolvers.push(() => {
					activeFetches--;
					resolve({
						ok: true,
						status: 200,
						blob: async () => ({ size: 10 })
					});
				});
			});
		}
	});

	const viewer = new MockElement('div', {
		class: 'fm-nicomanga-viewer',
		'data-fm-nicomanga-eid': '1177625',
		'data-fm-nicomanga-permalink': 'https://manga.nicovideo.jp/watch/mg1177625'
	});
	h.rootEl.appendChild(viewer);

	h.api.renderNicoMangaViewers(h.rootEl, 'sess1');
	await flushMicrotasks();

	assert.equal(h.observers.length, 1);
	assert.equal(h.observers[0].observed.length, 4);
	assert.equal(pendingResolvers.length, 0);

	h.observers[0].trigger(h.observers[0].observed);
	await flushMicrotasks(2);
	assert.equal(maxActiveFetches, 3);
	assert.equal(pendingResolvers.length, 3);

	pendingResolvers.shift()();
	await flushMicrotasks(6);
	assert.equal(maxActiveFetches, 3);
	assert.equal(pendingResolvers.length, 3);

	while (pendingResolvers.length > 0) {
		pendingResolvers.shift()();
		await flushMicrotasks(6);
	}

	const imgs = findAllByClass(viewer, 'fm-nicomanga-img');
	assert.equal(imgs.length, 4);
	assert.equal(imgs[0].alt, 'ページ 1');
	assert.equal(imgs[0].getAttribute('width'), '800');
	assert.equal(imgs[0].getAttribute('height'), '1200');
	for (const img of imgs) {
		assert.notEqual(img.getAttribute('loading'), 'lazy');
	}
	const links = findAllByClass(viewer, 'fm-nicomanga-fallback-link');
	assert.equal(links.length, 1);
	assert.equal(links[0].children[0].textContent, 'ニコニコ漫画で読む');

	h.dispatchPagehide();
	assert.equal(h.revokedUrls.length, 4);
});

test('episode_unavailable は各 errorCode / httpStatus / price に応じた案内を表示する', async () => {
	const cases = [
		[200, 'PUBLICATION_FINISHED', 0, '公開が終了しています'],
		[200, 'NOT_FOUND', 0, '削除されたか、存在しません'],
		[404, '', 0, '削除されたか、存在しません'],
		[410, '', 0, '削除されたか、存在しません'],
		[200, 'PRE_SELLING', 120, '先読み有料配信中（120コイン）'],
		[200, 'NOT_PURCHASED', 80, '有料・アプリ限定配信（80コイン）'],
		[401, '', 0, 'ログインが必要'],
		[200, '', 0, '現在未ログイン状態では閲覧できません']
	];

	for (const [httpStatus, errorCode, price, expectedPart] of cases) {
		const h = createHarness({
			fetchFn: async () => ({
				ok: true,
				status: 200,
				json: async () => ({
					ok: false,
					error: 'episode_unavailable',
					httpStatus,
					errorCode,
					price
				})
			})
		});
		const viewer = new MockElement('div', {
			class: 'fm-nicomanga-viewer',
			'data-fm-nicomanga-eid': '733228',
			'data-fm-nicomanga-permalink': 'https://manga.nicovideo.jp/watch/mg733228'
		});
		h.api.mountNicoMangaViewer(viewer, 'sess1');
		await flushMicrotasks();

		const notices = findAllByClass(viewer, 'fm-nicomanga-notice');
		assert.equal(notices.length, 1);
		assert.ok(
			notices[0].textContent.includes(expectedPart),
			`case(${httpStatus}, ${errorCode}, ${price}): expected "${expectedPart}", got "${notices[0].textContent}"`
		);
		assert.equal(findAllByClass(viewer, 'fm-nicomanga-retry').length, 0);
		assert.equal(findAllByClass(viewer, 'fm-nicomanga-fallback-link').length, 1);
	}
});

test('全体失敗・ページ 502 個別失敗・ページ 403 期限切れリトライが正しく動作する', async () => {
	let viewerAttempts = 0;
	let imgAttempt = 0;

	const h = createHarness({
		disableObserver: true,
		fetchFn: async (url) => {
			if (url.includes('/nicomanga/viewer?')) {
				viewerAttempts++;
				if (viewerAttempts === 1) {
					return { ok: false, status: 502, json: async () => ({ ok: false, error: 'http_502' }) };
				}
				return {
					ok: true,
					status: 200,
					json: async () => ({
						ok: true,
						episodeId: 1177625,
						totalPages: 1,
						pages: [{ index: 0, width: 600, height: 900, alt: 'ページ 1', token: `tok_${viewerAttempts}` }]
					})
				};
			}
			imgAttempt++;
			if (imgAttempt === 1) {
				return { ok: false, status: 502, blob: async () => null };
			}
			if (imgAttempt === 2) {
				return { ok: false, status: 403, blob: async () => null };
			}
			return { ok: true, status: 200, blob: async () => ({ size: 12 }) };
		}
	});

	const viewer = new MockElement('div', {
		class: 'fm-nicomanga-viewer',
		'data-fm-nicomanga-eid': '1177625',
		'data-fm-nicomanga-permalink': 'https://manga.nicovideo.jp/watch/mg1177625'
	});
	h.api.mountNicoMangaViewer(viewer, 'sess1');
	await flushMicrotasks();

	// 1 回目: viewer 502 → 全体リトライボタン
	assert.equal(findAllByClass(viewer, 'fm-nicomanga-retry').length, 1);
	findAllByClass(viewer, 'fm-nicomanga-retry')[0].click();
	await flushMicrotasks();

	// 2 回目: viewer 成功、画像 502 → ページ個別リトライ
	assert.equal(viewerAttempts, 2);
	assert.ok(findAllByClass(viewer, 'fm-nicomanga-notice')[0].textContent.includes('読み込みに失敗しました'));
	findAllByClass(viewer, 'fm-nicomanga-retry')[0].click();
	await flushMicrotasks();

	// 3 回目: 個別リトライ（viewerAttempts は増えない）、画像 403 → 有効期限切れ
	assert.equal(viewerAttempts, 2);
	assert.ok(findAllByClass(viewer, 'fm-nicomanga-notice')[0].textContent.includes('有効期限が切れました'));
	findAllByClass(viewer, 'fm-nicomanga-retry')[0].click();
	await flushMicrotasks();

	// 4 回目: 403 リトライで viewer 全体を再解決し、画像描画成功
	assert.equal(viewerAttempts, 3);
	assert.equal(findAllByClass(viewer, 'fm-nicomanga-img').length, 1);
});

test('再マウント時の世代競合・重複アタッチ防止・不正 eid スキップが動作する', async () => {
	let resolveFirst;
	let viewerCallCount = 0;

	const h = createHarness({
		disableObserver: true,
		fetchFn: (url) => {
			if (url.includes('/nicomanga/viewer?')) {
				viewerCallCount++;
				if (viewerCallCount === 1) {
					return new Promise((resolve) => {
						resolveFirst = resolve;
					});
				}
				return Promise.resolve({
					ok: true,
					status: 200,
					json: async () => ({
						ok: false,
						error: 'episode_unavailable',
						httpStatus: 200,
						errorCode: 'PUBLICATION_FINISHED',
						price: 0
					})
				});
			}
			return Promise.resolve({ ok: true, status: 200, blob: async () => ({ size: 1 }) });
		}
	});

	const invalidViewer = new MockElement('div', {
		class: 'fm-nicomanga-viewer',
		'data-fm-nicomanga-eid': '0'
	});
	h.api.mountNicoMangaViewer(invalidViewer, 'sess1');
	assert.equal(viewerCallCount, 0);

	const viewer = new MockElement('div', {
		class: 'fm-nicomanga-viewer',
		'data-fm-nicomanga-eid': '1177625'
	});
	h.rootEl.appendChild(viewer);

	h.api.renderNicoMangaViewers(h.rootEl, 'sess1');
	h.api.renderNicoMangaViewers(h.rootEl, 'sess1');
	assert.equal(viewerCallCount, 1);

	// 1 回目のレスポンス到着前に再マウント
	h.api.mountNicoMangaViewer(viewer, 'sess1');
	await flushMicrotasks();
	assert.equal(viewerCallCount, 2);
	assert.ok(findAllByClass(viewer, 'fm-nicomanga-notice')[0].textContent.includes('公開が終了しています'));

	// 遅れて到着した 1 回目の成功レスポンスは無視される
	resolveFirst({
		ok: true,
		status: 200,
		json: async () => ({
			ok: true,
			episodeId: 1177625,
			totalPages: 1,
			pages: [{ index: 0, width: 100, height: 100, alt: '旧', token: 'old' }]
		})
	});
	await flushMicrotasks();
	assert.equal(findAllByClass(viewer, 'fm-nicomanga-img').length, 0);
	assert.ok(findAllByClass(viewer, 'fm-nicomanga-notice')[0].textContent.includes('公開が終了しています'));
});
