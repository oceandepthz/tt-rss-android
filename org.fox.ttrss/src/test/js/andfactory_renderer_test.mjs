import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/andfactory/andfactory-renderer.js');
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
		this.complete = false;
		this.naturalWidth = 0;
		this.naturalHeight = 0;
		this.width = 0;
		this.height = 0;
		this.lastContext = null;
		this.nullContext = false;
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
			for (const c of this.children) {
				copy.appendChild(c.cloneNode(true));
			}
		}
		return copy;
	}

	addEventListener(type, fn, opts) {
		if (!this.listeners.has(type)) {
			this.listeners.set(type, []);
		}
		this.listeners.get(type).push({ fn, once: !!(opts && opts.once) });
	}

	click() {
		const list = this.listeners.get('click') || [];
		this.listeners.set('click', list.filter((item) => !item.once));
		for (const item of list) {
			item.fn({ type: 'click', target: this });
		}
	}

	getContext(kind) {
		if (kind !== '2d' || this.nullContext) {
			return null;
		}
		const ops = [];
		const ctx = {
			imageSmoothingEnabled: true,
			ops,
			clearRect(...args) {
				ops.push(['clearRect', ...args]);
			},
			drawImage(...args) {
				ops.push(['drawImage', ...args.slice(1)]);
			}
		};
		this.lastContext = ctx;
		return ctx;
	}

	querySelector(selector) {
		return this.querySelectorAll(selector)[0] || null;
	}

	querySelectorAll(selector) {
		const results = [];
		const walk = (node) => {
			for (const child of node.children) {
				if (matchesSelector(child, selector)) {
					results.push(child);
				}
				walk(child);
			}
		};
		walk(this);
		return results;
	}
}

function matchesSelector(el, selector) {
	if (selector === '.fm-andfactory-thumbnail') {
		return el.className.split(/\s+/).includes('fm-andfactory-thumbnail');
	}
	if (selector === '.fm-andfactory-viewer[data-fm-andfactory-site][data-fm-andfactory-eid]') {
		return el.className.split(/\s+/).includes('fm-andfactory-viewer')
				&& el.getAttribute('data-fm-andfactory-site') !== null
				&& el.getAttribute('data-fm-andfactory-eid') !== null;
	}
	if (selector === 'script[data-andfactory-session]') {
		return el.tagName === 'script' && el.getAttribute('data-andfactory-session') !== null;
	}
	return false;
}

function loadHarness(options = {}) {
	const fetchCalls = [];
	const loadedImages = [];

	class MockImage extends MockElement {
		constructor() {
			super('img');
			this._src = '';
			this.referrerPolicy = '';
			loadedImages.push(this);
		}

		get src() {
			return this._src;
		}

		set src(val) {
			this._src = String(val);
			if (typeof options.onImageSrc === 'function') {
				queueMicrotask(() => options.onImageSrc(this, this._src));
			}
		}
	}

	const currentScript = options.sessionToken !== undefined
		? new MockElement('script', { 'data-andfactory-session': options.sessionToken })
		: null;

	const body = new MockElement('body');
	const documentObj = {
		readyState: 'complete',
		currentScript,
		body,
		createElement(tag) {
			return new MockElement(tag);
		},
		querySelector(selector) {
			if (selector === 'script[data-andfactory-session]' && currentScript && currentScript.getAttribute('data-andfactory-session') !== null) {
				return currentScript;
			}
			return body.querySelector(selector);
		},
		querySelectorAll(selector) {
			return body.querySelectorAll(selector);
		}
	};

	const fetchImpl = async (url, init) => {
		fetchCalls.push({ url, init });
		return options.fetchImpl(url, init);
	};

	const windowObj = {
		fetch: fetchImpl,
		Image: MockImage
	};
	if (options.IntersectionObserver) {
		windowObj.IntersectionObserver = options.IntersectionObserver;
	}

	const sandbox = {
		console,
		Date: options.DateClass || Date,
		Math,
		Promise,
		Object,
		Array,
		Number,
		String,
		Boolean,
		Error,
		encodeURIComponent,
		decodeURIComponent,
		setTimeout,
		clearTimeout,
		document: documentObj,
		window: windowObj,
		fetch: fetchImpl,
		Image: MockImage
	};
	sandbox.globalThis = sandbox;

	vm.createContext(sandbox);
	vm.runInContext(rendererJsSource, sandbox);

	return {
		api: sandbox.__ttrssAndFactoryTest,
		document: documentObj,
		currentScript,
		fetchCalls,
		loadedImages,
		MockImage
	};
}

function flushMicrotasks() {
	return new Promise((resolve) => setTimeout(resolve, 20));
}

function toPlain(v) {
	return JSON.parse(JSON.stringify(v));
}

test('HTML 埋め込み安全性と script[data-andfactory-session] の読み取り即削除', () => {
	assert.equal(/<\/script/i.test(rendererJsSource), false, '生の </script> を含めてはならない');

	const h = loadHarness({
		sessionToken: '0123456789abcdef0123456789abcdef',
		fetchImpl: async () => ({ ok: true, json: async () => ({}) })
	});
	assert.equal(h.currentScript.getAttribute('data-andfactory-session'), null, '読み込み後に属性が削除されること');
});

test('calcTileSize と unscrambleAndFactory が ksPjxirr.wasm 実測ベクタと st/nt 分岐に一致する', () => {
	const h = loadHarness({ fetchImpl: async () => ({ ok: true, json: async () => ({}) }) });

	assert.deepEqual(toPlain(h.api.calcTileSize(968, 1370, 4, 1)), { width: 242, height: 342 });
	assert.deepEqual(toPlain(h.api.calcTileSize(968, 1370, 4, 0)), { width: 240, height: 336 });
	assert.equal(h.api.calcTileSize(24, 100, 4, 0), null);
	assert.equal(h.api.calcTileSize(3, 100, 4, 1), null);

	// title_id=2798, episode_id=446977 -> seed=95485880, 960x1378
	const img = new h.MockImage();
	img.naturalWidth = 960;
	img.naturalHeight = 1378;
	const canvas = h.api.unscrambleAndFactory(img, 95485880, 0, 4, 'ページ 1');
	assert.equal(canvas.width, 960);
	assert.equal(canvas.height, 1378);
	assert.equal(canvas.className, 'fm-andfactory-canvas');
	assert.equal(canvas.getAttribute('aria-label'), 'ページ 1');

	const ops = canvas.lastContext.ops;
	assert.equal(ops.length, 18); // drawImage(0,0) + clearRect + 16 tiles
	assert.deepEqual(toPlain(ops[1]), ['clearRect', 0, 0, 960, 1376]);
	assert.deepEqual(toPlain(ops[2]), ['drawImage', 720, 688, 240, 344, 0, 0, 240, 344]);
	assert.deepEqual(toPlain(ops[3]), ['drawImage', 240, 344, 240, 344, 240, 0, 240, 344]);

	// seed=0 / null は原画 drawImage(0, 0) のみ
	const plain = h.api.unscrambleAndFactory(img, null, 0, 4, '無加工');
	assert.equal(plain.lastContext.ops.length, 1);
	const zeroSeed = h.api.unscrambleAndFactory(img, 0, 1, 4, 'シード0');
	assert.equal(zeroSeed.lastContext.ops.length, 1);
});

test('IntersectionObserver 遅延読込・並列上限 3・referrerPolicy="no-referrer"・重複アタッチ防止', async () => {
	const observerCallbacks = [];
	const observedTargets = [];
	class MockIntersectionObserver {
		constructor(cb, opts) {
			this.cb = cb;
			this.opts = opts;
			observerCallbacks.push(this);
		}
		observe(el) {
			observedTargets.push(el);
		}
		unobserve() {}
	}

	let activeLoads = 0;
	let maxObservedConcurrency = 0;
	const pendingImages = [];

	const h = loadHarness({
		sessionToken: 'abcdef0123456789abcdef0123456789',
		IntersectionObserver: MockIntersectionObserver,
		fetchImpl: async () => ({
			ok: true,
			json: async () => ({
				ok: true,
				site: 'pocket',
				titleId: 2798,
				episodeId: 446977,
				scrambleSeed: 95485880,
				scrambleVer: 0,
				divNum: 4,
				expiresAt: Math.floor(Date.now() / 1000) + 1800,
				pages: [
					{ index: 0, url: 'https://mgpk-cdn.magazinepocket.com/p1.jpg' },
					{ index: 1, url: 'https://mgpk-cdn.magazinepocket.com/p2.jpg' },
					{ index: 2, url: 'https://mgpk-cdn.magazinepocket.com/p3.jpg' },
					{ index: 3, url: 'https://mgpk-cdn.magazinepocket.com/p4.jpg' },
					{ index: 4, url: 'https://mgpk-cdn.magazinepocket.com/p5.jpg' }
				]
			})
		}),
		onImageSrc: (img) => {
			assert.equal(img.referrerPolicy, 'no-referrer');
			activeLoads++;
			maxObservedConcurrency = Math.max(maxObservedConcurrency, activeLoads);
			pendingImages.push(img);
		}
	});

	const viewer = new MockElement('div', {
		class: 'fm-andfactory-viewer',
		'data-fm-andfactory-site': 'pocket',
		'data-fm-andfactory-eid': '446977',
		'data-fm-andfactory-permalink': 'https://pocket.shonenmagazine.com/title/2798/episode/446977'
	});
	h.document.body.appendChild(viewer);

	h.api.renderAndFactoryViewers(h.document);
	h.api.renderAndFactoryViewers(h.document); // 2 回目は dataset フラグでスキップ
	await flushMicrotasks();

	assert.equal(h.fetchCalls.length, 1);
	assert.match(h.fetchCalls[0].url, /^https:\/\/appassets\.androidplatform\.net\/andfactory\/viewer\?/);
	assert.match(h.fetchCalls[0].url, /session=abcdef0123456789abcdef0123456789/);
	assert.match(h.fetchCalls[0].url, /site=pocket/);
	assert.match(h.fetchCalls[0].url, /eid=446977/);
	assert.equal(observedTargets.length, 5);
	assert.equal(pendingImages.length, 0, '可視化前は画像読み込みが開始されないこと');

	// 全ページを交差させても同時読込数は 3 を超えない
	observerCallbacks[0].cb(observedTargets.map((t) => ({ isIntersecting: true, target: t })));
	await flushMicrotasks();
	assert.equal(maxObservedConcurrency, 3);
	assert.equal(pendingImages.length, 3);

	// 順次完了させて残り 2 ページも描画する
	while (pendingImages.length > 0) {
		const nextImg = pendingImages.shift();
		activeLoads--;
		nextImg.naturalWidth = 960;
		nextImg.naturalHeight = 1378;
		nextImg.onload();
		await flushMicrotasks();
	}

	const canvases = viewer.children[0].children.map((fig) => fig.children[0]);
	assert.equal(canvases.length, 5);
	for (const canvas of canvases) {
		assert.equal(canvas.tagName, 'canvas');
		assert.equal(canvas.lastContext.ops.length, 18);
	}
});

test('TTL 逼迫時に 1 回だけ自動再取得して新 URL で描画する', async () => {
	let viewerCalls = 0;
	class FakeDate extends Date {
		static now() {
			return 1_700_000_000_000;
		}
	}

	const h = loadHarness({
		sessionToken: '0123456789abcdef0123456789abcdef',
		DateClass: FakeDate,
		fetchImpl: async () => {
			viewerCalls++;
			if (viewerCalls === 1) {
				return {
					ok: true,
					json: async () => ({
						ok: true,
						site: 'ciao',
						titleId: 45,
						episodeId: 4415,
						scrambleSeed: 3922537462,
						scrambleVer: 1,
						divNum: 4,
						expiresAt: 1_700_000_010, // 残り 10 秒 -> 自動再取得を発火
						pages: [
							{ index: 0, url: 'https://cdn.ciao.shogakukan.co.jp/old1.jpg' },
							{ index: 1, url: 'https://cdn.ciao.shogakukan.co.jp/old2.jpg' }
						]
					})
				};
			}
			return {
				ok: true,
				json: async () => ({
					ok: true,
					site: 'ciao',
					titleId: 45,
					episodeId: 4415,
					scrambleSeed: 3922537462,
					scrambleVer: 1,
					divNum: 4,
					expiresAt: 1_700_000_600,
					pages: [
						{ index: 0, url: 'https://cdn.ciao.shogakukan.co.jp/fresh1.jpg' },
						{ index: 1, url: 'https://cdn.ciao.shogakukan.co.jp/fresh2.jpg' }
					]
				})
			};
		},
		onImageSrc: (img, src) => {
			assert.match(src, /\/fresh[12]\.jpg$/);
			img.naturalWidth = 968;
			img.naturalHeight = 1378;
			img.onload();
		}
	});

	const viewer = new MockElement('div', {
		class: 'fm-andfactory-viewer',
		'data-fm-andfactory-site': 'ciao',
		'data-fm-andfactory-eid': '4415',
		'data-fm-andfactory-permalink': 'https://ciao.shogakukan.co.jp/comics/title/45/episode/4415'
	});
	h.document.body.appendChild(viewer);
	h.api.renderAndFactoryViewers(h.document);
	await flushMicrotasks();

	assert.equal(viewerCalls, 2, '2 ページ並列でも再取得は 1 回に統合されること');
	assert.equal(viewer.children[0].children[0].children[0].tagName, 'canvas');
	assert.equal(viewer.children[0].children[1].children[0].tagName, 'canvas');
});

test('画像読込失敗時の自動再取得リトライと再失敗時の再読み込みボタン手動復旧', async () => {
	let viewerCalls = 0;
	let phase = 'fail_all';

	const h = loadHarness({
		sessionToken: '0123456789abcdef0123456789abcdef',
		fetchImpl: async () => {
			viewerCalls++;
			return {
				ok: true,
				json: async () => ({
					ok: true,
					site: 'pocket',
					titleId: 2798,
					episodeId: 446977,
					scrambleSeed: 95485880,
					scrambleVer: 0,
					divNum: 4,
					expiresAt: Math.floor(Date.now() / 1000) + 1800,
					pages: [{ index: 0, url: `https://mgpk-cdn.magazinepocket.com/p1_v${viewerCalls}.jpg` }]
				})
			};
		},
		onImageSrc: (img) => {
			if (phase === 'fail_all') {
				img.onerror();
				return;
			}
			img.naturalWidth = 960;
			img.naturalHeight = 1378;
			img.onload();
		}
	});

	const viewer = new MockElement('div', {
		class: 'fm-andfactory-viewer',
		'data-fm-andfactory-site': 'pocket',
		'data-fm-andfactory-eid': '446977',
		'data-fm-andfactory-permalink': 'https://pocket.shonenmagazine.com/title/2798/episode/446977'
	});
	h.document.body.appendChild(viewer);
	h.api.renderAndFactoryViewers(h.document);
	await flushMicrotasks();

	assert.equal(viewerCalls, 2, '初回エラー時に 1 回自動再取得されること');
	const figure = viewer.children[0].children[0];
	assert.equal(figure.children[0].className, 'fm-andfactory-notice');
	assert.equal(figure.children[1].className, 'fm-andfactory-retry');
	assert.equal(figure.children[2].className, 'fm-andfactory-fallback-link');

	// 手動で再読み込みボタンを押すと再度取得・描画に成功する
	phase = 'succeed';
	figure.children[1].click();
	await flushMicrotasks();
	assert.equal(figure.children[0].tagName, 'canvas');
});

test('episode_unavailable と unsupported_scramble_seed で再読み込みボタンなし案内表示となる', async () => {
	const cases = [
		{
			payload: { ok: false, error: 'episode_unavailable', point: 40, ticketRentalEnabled: false },
			pattern: /無料公開されていません/
		},
		{
			payload: { ok: false, error: 'unsupported_scramble_seed' },
			pattern: /スクランブル形式の変更により画像を復元できません/
		}
	];

	for (const tc of cases) {
		const h = loadHarness({
			sessionToken: '0123456789abcdef0123456789abcdef',
			fetchImpl: async () => ({
				ok: false,
				json: async () => tc.payload
			})
		});
		const viewer = new MockElement('div', {
			class: 'fm-andfactory-viewer',
			'data-fm-andfactory-site': 'ciao',
			'data-fm-andfactory-eid': '4418',
			'data-fm-andfactory-permalink': 'https://ciao.shogakukan.co.jp/comics/title/45/episode/4418'
		});
		h.document.body.appendChild(viewer);
		h.api.renderAndFactoryViewers(h.document);
		await flushMicrotasks();

		assert.equal(h.fetchCalls.length, 1);
		assert.equal(viewer.children.length, 2, 'notice と fallback-link のみで retry ボタンが無いこと');
		assert.equal(viewer.children[0].className, 'fm-andfactory-notice');
		assert.match(viewer.children[0].textContent, tc.pattern);
		assert.equal(viewer.children[1].className, 'fm-andfactory-fallback-link');
	}
});
