import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/yanmaga/yanmaga-renderer.js');
const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');

const REAL_PTBL0 = '=8-8-4-HHHHHHFGHEDDDAAEGi1zZ203KTrqXDoesQWvEFLtkcmnJgxRYywflbCAHNapSd4VPuhIMjU-7658_9OB';
const REAL_CTBL0 = '=8-8+4-GGGGGGAFAAAAFAFADsiSfHVQ8O_cCbUlX2NLMpkITE9qdWFAKeJR65uorh-jnm347ZaPtBgYwxzy0Gv1';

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
		const ctx = {
			imageSmoothingEnabled: true,
			draws,
			drawImage(...args) {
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
	if (selector === 'script[data-yanmaga-session]') {
		return el.tagName === 'script' && el.getAttribute('data-yanmaga-session') !== null;
	}
	if (selector === '.fm-yanmaga-viewer[data-fm-yanmaga-slug][data-fm-yanmaga-rid][data-fm-yanmaga-cid]') {
		const classes = (el.className || '').split(/\s+/);
		return classes.includes('fm-yanmaga-viewer')
				&& el.getAttribute('data-fm-yanmaga-slug') !== null
				&& el.getAttribute('data-fm-yanmaga-rid') !== null
				&& el.getAttribute('data-fm-yanmaga-cid') !== null;
	}
	if (selector.startsWith('.')) {
		const target = selector.slice(1);
		return (el.className || '').split(/\s+/).includes(target);
	}
	return el.tagName === selector;
}

function createHarness({
	readyState = 'complete',
	sessionToken = '0123456789abcdef0123456789abcdef',
	fetchImpl = null,
	useIntersectionObserver = false,
	naturalWidth = 1189,
	naturalHeight = 1664,
} = {}) {
	const warnings = [];
	const createdUrls = [];
	const revokedUrls = [];
	const observers = [];

	const rootDoc = new MockElement('document');
	rootDoc.readyState = readyState;
	const scriptEl = new MockElement('script', sessionToken ? { 'data-yanmaga-session': sessionToken } : {});
	rootDoc.currentScript = scriptEl;
	rootDoc.createElement = (tag) => new MockElement(tag);

	class MockImage {
		constructor() {
			this._src = '';
			this.naturalWidth = naturalWidth;
			this.naturalHeight = naturalHeight;
			this.onload = null;
			this.onerror = null;
			this.attrs = new Map();
		}

		getAttribute(name) {
			return this.attrs.get(name.toLowerCase()) ?? null;
		}

		get src() {
			return this._src;
		}

		set src(val) {
			this._src = String(val);
			queueMicrotask(() => {
				if (this._src.includes('fail-img')) {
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
			const url = `blob:yanmaga-test/${createdUrls.length + 1}:${blob.marker || ''}`;
			createdUrls.push(url);
			return url;
		},
		revokeObjectURL(url) {
			revokedUrls.push(url);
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
		String,
		RegExp,
		JSON,
		Promise,
		parseInt,
		isFinite,
		encodeURIComponent,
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
				observers.push(this);
			}

			observe(target) {
				this.observed.push(target);
			}

			unobserve(target) {
				this.unobserved.push(target);
			}

			triggerIntersectAll() {
				this.cb(this.observed.map((target) => ({ target, isIntersecting: true })));
			}

			triggerIntersect(target) {
				this.cb([{ target, isIntersecting: true }]);
			}
		}
		sandbox.IntersectionObserver = MockIntersectionObserver;
	}

	sandbox.window = sandbox;
	sandbox.globalThis = sandbox;

	vm.runInNewContext(rendererJsSource, sandbox, { filename: 'yanmaga-renderer.js' });

	return {
		api: sandbox.__ttrssYanmagaTest,
		rootDoc,
		scriptEl,
		warnings,
		createdUrls,
		revokedUrls,
		observers,
	};
}

async function flushMicrotasks(ticks = 24) {
	for (let i = 0; i < ticks; i++) {
		await Promise.resolve();
	}
}

test('HTML 埋め込み安全性と script[data-yanmaga-session] の読み取り即削除', () => {
	assert.equal(/<\/script/i.test(rendererJsSource), false, 'yanmaga-renderer.js に生の </script> を含めてはならない');
	const h = createHarness({ sessionToken: 'abcdef0123456789abcdef0123456789' });
	assert.equal(h.scriptEl.getAttribute('data-yanmaga-session'), null);
	assert.equal(typeof h.api.speedBinbCalcDescramble, 'function');
});

test('speedBinbCalcDescramble が方式 f / a / u としきい値未満無変換を正しく計算する', () => {
	const { api } = createHarness();

	// 方式 f: 実測 1189x1664 -> 1125x1600 完全タイル被覆検証
	const planF = api.speedBinbCalcDescramble(REAL_PTBL0, REAL_CTBL0, 1189, 1664);
	assert.ok(planF);
	assert.equal(planF.width, 1125);
	assert.equal(planF.height, 1600);
	assert.equal(planF.coords.length, 64);

	let destArea = 0;
	for (let i = 0; i < planF.coords.length; i++) {
		const c = planF.coords[i];
		assert.ok(c.xsrc >= 0 && c.xsrc + c.width <= 1189);
		assert.ok(c.ysrc >= 0 && c.ysrc + c.height <= 1664);
		assert.ok(c.xdest >= 0 && c.xdest + c.width <= 1125);
		assert.ok(c.ydest >= 0 && c.ydest + c.height <= 1600);
		assert.ok(c.width > 0 && c.height > 0);
		destArea += c.width * c.height;
		for (let j = i + 1; j < planF.coords.length; j++) {
			const d = planF.coords[j];
			const overlapDestX = Math.max(0, Math.min(c.xdest + c.width, d.xdest + d.width) - Math.max(c.xdest, d.xdest));
			const overlapDestY = Math.max(0, Math.min(c.ydest + c.height, d.ydest + d.height) - Math.max(c.ydest, d.ydest));
			assert.equal(overlapDestX * overlapDestY, 0, `宛先タイル (${i}, ${j}) が重複しています`);
			const overlapSrcX = Math.max(0, Math.min(c.xsrc + c.width, d.xsrc + d.width) - Math.max(c.xsrc, d.xsrc));
			const overlapSrcY = Math.max(0, Math.min(c.ysrc + c.height, d.ysrc + d.height) - Math.max(c.ysrc, d.ysrc));
			assert.equal(overlapSrcX * overlapSrcY, 0, `転送元タイル (${i}, ${j}) が重複しています`);
		}
	}
	assert.equal(destArea, 1125 * 1600, '宛先キャンバス全面を隙間・重複なく覆うこと');

	// 方式 f のしきい値未満（200x200）は無変換
	const smallF = JSON.parse(JSON.stringify(api.speedBinbCalcDescramble(REAL_PTBL0, REAL_CTBL0, 200, 200)));
	assert.deepEqual(smallF, {
		width: 200,
		height: 200,
		coords: [{ xsrc: 0, ysrc: 0, width: 200, height: 200, xdest: 0, ydest: 0 }],
	});

	// 方式 u（空ペア）は無変換
	const planU = JSON.parse(JSON.stringify(api.speedBinbCalcDescramble('', '', 800, 1200)));
	assert.deepEqual(planU, {
		width: 800,
		height: 1200,
		coords: [{ xsrc: 0, ysrc: 0, width: 800, height: 1200, xdest: 0, ydest: 0 }],
	});

	// 方式 a（2-2-...）: 640x800 が全体覆われること・しきい値未満無変換
	const planA = api.speedBinbCalcDescramble('2-2-aabaabaa', '2-2-aabaabaa', 640, 800);
	assert.ok(planA);
	assert.equal(planA.width, 640);
	assert.equal(planA.height, 800);
	let areaA = 0;
	for (const c of planA.coords) {
		areaA += c.width * c.height;
	}
	assert.equal(areaA, 640 * 800);

	const smallA = JSON.parse(JSON.stringify(api.speedBinbCalcDescramble('2-2-aabaabaa', '2-2-aabaabaa', 200, 200)));
	assert.deepEqual(smallA, {
		width: 200,
		height: 200,
		coords: [{ xsrc: 0, ysrc: 0, width: 200, height: 200, xdest: 0, ydest: 0 }],
	});

	// 不正入力は null
	assert.equal(api.speedBinbCalcDescramble('invalid', 'invalid', 800, 1200), null);
	assert.equal(api.speedBinbCalcDescramble(REAL_PTBL0, REAL_CTBL0, 0, 1200), null);
});

test('オンデマンド解決・IntersectionObserver・同時3並列・URL解放・二重アタッチ防止', async () => {
	let viewerCalls = 0;
	let activeImages = 0;
	let maxConcurrent = 0;
	const resolvers = [];

	const fetchImpl = (url) => {
		const parsed = new URL(url);
		assert.equal(parsed.searchParams.get('session'), '0123456789abcdef0123456789abcdef');
		if (parsed.pathname === '/yanmaga/viewer') {
			viewerCalls++;
			assert.equal(parsed.searchParams.get('slug'), 'udachi');
			assert.equal(parsed.searchParams.get('rid'), '5d521ea6e455f12d990bb5a7dfd2a81e');
			assert.equal(parsed.searchParams.get('cid'), '06Z1100000001028FREE');
			const pages = [];
			for (let i = 0; i < 4; i++) {
				pages.push({
					index: i,
					width: 1125,
					height: 1600,
					ptbl: REAL_PTBL0,
					ctbl: REAL_CTBL0,
					token: `0000000000000000000000000000000${i}`,
				});
			}
			return Promise.resolve({
				ok: true,
				status: 200,
				json: () => Promise.resolve({ ok: true, totalPages: 4, pages }),
			});
		}
		if (parsed.pathname === '/yanmaga/image') {
			const tok = parsed.searchParams.get('token');
			activeImages++;
			maxConcurrent = Math.max(maxConcurrent, activeImages);
			assert.ok(activeImages <= 3, `同時並列上限 3 を超過: ${activeImages}`);
			return new Promise((resolve) => {
				resolvers.push(() => {
					activeImages--;
					resolve({
						ok: true,
						status: 200,
						blob: () => Promise.resolve({ marker: tok }),
					});
				});
			});
		}
		throw new Error(`unexpected URL: ${url}`);
	};

	const h = createHarness({
		fetchImpl,
		useIntersectionObserver: true,
	});

	const episode = new MockElement('div', { class: 'fm-yanmaga-episode' });
	const viewer = new MockElement('div', {
		class: 'fm-yanmaga-viewer',
		'data-fm-yanmaga-slug': 'udachi',
		'data-fm-yanmaga-rid': '5d521ea6e455f12d990bb5a7dfd2a81e',
		'data-fm-yanmaga-cid': '06Z1100000001028FREE',
		'data-fm-yanmaga-permalink': 'https://yanmaga.jp/viewer/comics/udachi/5d521ea6e455f12d990bb5a7dfd2a81e?cid=06Z1100000001028FREE',
	});
	episode.appendChild(viewer);
	h.rootDoc.appendChild(episode);

	h.api.renderYanmagaViewers(h.rootDoc);
	h.api.renderYanmagaViewers(h.rootDoc);
	await flushMicrotasks();

	assert.equal(viewerCalls, 1, '二重アタッチで複数回呼ばれないこと');
	assert.equal(h.observers.length, 1);
	assert.equal(h.observers[0].observed.length, 4, '全 4 ページが IntersectionObserver に登録されること');
	assert.equal(resolvers.length, 0, '可視化前は画像取得を開始しないこと');

	h.observers[0].triggerIntersectAll();
	await flushMicrotasks();

	assert.equal(h.observers[0].unobserved.length, 4);
	assert.equal(resolvers.length, 3, '最初のキューでは最大 3 件のみ起動すること');

	while (resolvers.length > 0) {
		const batch = resolvers.splice(0, resolvers.length);
		for (const fn of batch) {
			fn();
		}
		await flushMicrotasks(24);
	}

	assert.equal(maxConcurrent, 3);
	assert.equal(h.createdUrls.length, 4);
	assert.deepEqual(h.revokedUrls, h.createdUrls);

	const canvases = viewer.querySelectorAll('.fm-yanmaga-canvas');
	assert.equal(canvases.length, 4);
	for (const cv of canvases) {
		assert.equal(cv.width, 1125);
		assert.equal(cv.height, 1600);
		assert.equal(cv.getAttribute('role'), 'img');
		assert.match(cv.getAttribute('aria-label'), /^ページ [1-4]$/);
		assert.equal(cv.lastContext.imageSmoothingEnabled, false);
		assert.equal(cv.lastContext.draws.length, 64);
	}
	assert.ok(viewer.querySelector('.fm-yanmaga-fallback-link'), 'ビューアー末尾に元ページリンクが表示されること');
});

test('エラー系（502個別リトライ・403期限切れ全体再解決・viewer失敗全体リトライ・episode_unavailable）', async () => {
	let failImage502 = true;
	let expireImage403 = true;
	let failViewerOnce = true;

	const fetchImpl = (url) => {
		const parsed = new URL(url);
		const cid = parsed.searchParams.get('cid');
		if (parsed.pathname === '/yanmaga/viewer') {
			if (cid === 'PAID0001') {
				return Promise.resolve({
					ok: true,
					status: 200,
					json: () => Promise.resolve({ ok: false, error: 'episode_unavailable' }),
				});
			}
			if (cid === 'VFAIL001' && failViewerOnce) {
				failViewerOnce = false;
				return Promise.resolve({
					ok: false,
					status: 502,
					json: () => Promise.resolve({ ok: false, error: 'html_fetch_failed' }),
				});
			}
			const tok = cid === 'EXP40301'
					? (expireImage403 ? '11111111111111111111111111111111' : '22222222222222222222222222222222')
					: '00000000000000000000000000000000';
			return Promise.resolve({
				ok: true,
				status: 200,
				json: () => Promise.resolve({
					ok: true,
					totalPages: 1,
					pages: [{ index: 0, width: 1125, height: 1600, ptbl: REAL_PTBL0, ctbl: REAL_CTBL0, token: tok }],
				}),
			});
		}
		if (parsed.pathname === '/yanmaga/image') {
			const tok = parsed.searchParams.get('token');
			if (tok === '11111111111111111111111111111111') {
				expireImage403 = false;
				return Promise.resolve({ ok: false, status: 403 });
			}
			if (tok === '00000000000000000000000000000000' && failImage502) {
				failImage502 = false;
				return Promise.resolve({ ok: false, status: 502 });
			}
			return Promise.resolve({
				ok: true,
				status: 200,
				blob: () => Promise.resolve({ marker: `ok:${tok}` }),
			});
		}
		throw new Error(`unexpected URL: ${url}`);
	};

	const h = createHarness({
		fetchImpl,
		useIntersectionObserver: true,
	});

	// 1. 502 画像失敗 → 個別再読み込みボタンで復旧
	const viewer502 = new MockElement('div', {
		class: 'fm-yanmaga-viewer',
		'data-fm-yanmaga-slug': 'udachi',
		'data-fm-yanmaga-rid': '5d521ea6e455f12d990bb5a7dfd2a81e',
		'data-fm-yanmaga-cid': 'RETRY001',
		'data-fm-yanmaga-permalink': 'https://yanmaga.jp/viewer/comics/udachi/5d521ea6e455f12d990bb5a7dfd2a81e?cid=RETRY001',
	});
	h.rootDoc.appendChild(viewer502);
	h.api.renderYanmagaViewers(h.rootDoc);
	await flushMicrotasks();

	const obs502 = h.observers[0];
	const fig502 = viewer502.querySelector('.fm-yanmaga-page');
	obs502.triggerIntersect(fig502);
	await flushMicrotasks();

	const retryBtn502 = fig502.querySelector('.fm-yanmaga-retry');
	assert.ok(retryBtn502, '画像失敗時に再読み込みボタンが表示されること');
	retryBtn502.click();
	await flushMicrotasks();
	assert.ok(fig502.querySelector('.fm-yanmaga-canvas'), '再読み込み後に canvas が描画されること');

	// 2. 403 トークン期限切れ → 再読み込みボタンでビューアー全体再解決し復旧
	const viewer403 = new MockElement('div', {
		class: 'fm-yanmaga-viewer',
		'data-fm-yanmaga-slug': 'udachi',
		'data-fm-yanmaga-rid': '5d521ea6e455f12d990bb5a7dfd2a81e',
		'data-fm-yanmaga-cid': 'EXP40301',
		'data-fm-yanmaga-permalink': 'https://yanmaga.jp/viewer/comics/udachi/5d521ea6e455f12d990bb5a7dfd2a81e?cid=EXP40301',
	});
	h.rootDoc.appendChild(viewer403);
	h.api.renderYanmagaViewers(h.rootDoc);
	await flushMicrotasks();

	const obs403 = h.observers[1];
	const fig403 = viewer403.querySelector('.fm-yanmaga-page');
	obs403.triggerIntersect(fig403);
	await flushMicrotasks();

	const retryBtn403 = fig403.querySelector('.fm-yanmaga-retry');
	assert.ok(retryBtn403, '403 期限切れ時も再読み込みボタンが表示されること');
	retryBtn403.click();
	await flushMicrotasks();

	const obs403Refreshed = h.observers[2];
	assert.ok(obs403Refreshed, '403 再読み込みでビューアー全体が再マウントされること');
	obs403Refreshed.triggerIntersectAll();
	await flushMicrotasks();
	assert.ok(viewer403.querySelector('.fm-yanmaga-canvas'), '新トークンで canvas が描画されること');

	// 3. /yanmaga/viewer 失敗 → 全体再読み込みボタンで復旧
	const viewerFail = new MockElement('div', {
		class: 'fm-yanmaga-viewer',
		'data-fm-yanmaga-slug': 'udachi',
		'data-fm-yanmaga-rid': '5d521ea6e455f12d990bb5a7dfd2a81e',
		'data-fm-yanmaga-cid': 'VFAIL001',
		'data-fm-yanmaga-permalink': 'https://yanmaga.jp/viewer/comics/udachi/5d521ea6e455f12d990bb5a7dfd2a81e?cid=VFAIL001',
	});
	h.rootDoc.appendChild(viewerFail);
	h.api.renderYanmagaViewers(h.rootDoc);
	await flushMicrotasks();

	const retryAllBtn = viewerFail.querySelector('.fm-yanmaga-retry');
	assert.ok(retryAllBtn);
	retryAllBtn.click();
	await flushMicrotasks();
	const obsRecovered = h.observers[3];
	assert.ok(obsRecovered);
	obsRecovered.triggerIntersectAll();
	await flushMicrotasks();
	assert.ok(viewerFail.querySelector('.fm-yanmaga-canvas'));

	// 4. episode_unavailable → 案内メッセージのみ（リトライボタンなし）＋元ページリンク
	const viewerPaid = new MockElement('div', {
		class: 'fm-yanmaga-viewer',
		'data-fm-yanmaga-slug': 'udachi',
		'data-fm-yanmaga-rid': '5d521ea6e455f12d990bb5a7dfd2a81e',
		'data-fm-yanmaga-cid': 'PAID0001',
		'data-fm-yanmaga-permalink': 'https://yanmaga.jp/viewer/comics/udachi/5d521ea6e455f12d990bb5a7dfd2a81e?cid=PAID0001',
	});
	h.rootDoc.appendChild(viewerPaid);
	h.api.renderYanmagaViewers(h.rootDoc);
	await flushMicrotasks();

	const notice = viewerPaid.querySelector('.fm-yanmaga-notice');
	assert.ok(notice);
	assert.match(notice.textContent, /有料・ログイン限定または公開終了/);
	assert.equal(viewerPaid.querySelector('.fm-yanmaga-retry'), null);
	assert.ok(viewerPaid.querySelector('.fm-yanmaga-fallback-link'));
});
