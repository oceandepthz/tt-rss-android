import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/newsdig/newsdig-video-renderer.js');
const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');

class MockElement {
	constructor(tagName, attrs = {}) {
		this.tagName = tagName.toLowerCase();
		this.nodeType = 1;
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

	get firstChild() {
		return this.children.length > 0 ? this.children[0] : null;
	}

	get childNodes() {
		return this.children;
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

	hasClass(cls) {
		return this.className.split(/\s+/).filter(Boolean).includes(cls);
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

	removeChild(child) {
		const idx = this.children.indexOf(child);
		if (idx !== -1) {
			this.children.splice(idx, 1);
			child.parentNode = null;
		}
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

	addEventListener(type, fn) {
		const list = this.listeners.get(type) || [];
		list.push(fn);
		this.listeners.set(type, list);
	}

	dispatch(type, event = {}) {
		const list = this.listeners.get(type) || [];
		for (const fn of list) {
			fn({ target: this, currentTarget: this, ...event });
		}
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
	if (selector === 'iframe') {
		return el.tagName === 'iframe';
	}
	if (selector === 'div.fm-newsdig-video') {
		return el.tagName === 'div' && el.hasClass('fm-newsdig-video');
	}
	if (selector === 'div.embed-responsive') {
		return el.tagName === 'div' && el.hasClass('embed-responsive');
	}
	if (selector === 'img.fm-newsdig-poster') {
		return el.tagName === 'img' && el.hasClass('fm-newsdig-poster');
	}
	if (selector === '.fm-newsdig-play-badge') {
		return el.hasClass('fm-newsdig-play-badge');
	}
	if (selector === 'button.fm-newsdig-play-trigger') {
		return el.tagName === 'button' && el.hasClass('fm-newsdig-play-trigger');
	}
	if (selector === 'span.fm-newsdig-play-label') {
		return el.tagName === 'span' && el.hasClass('fm-newsdig-play-label');
	}
	if (selector === 'video.fm-newsdig-player') {
		return el.tagName === 'video' && el.hasClass('fm-newsdig-player');
	}
	if (selector === '.fm-newsdig-error') {
		return el.hasClass('fm-newsdig-error');
	}
	if (selector === '.fm-newsdig-retry') {
		return el.hasClass('fm-newsdig-retry');
	}
	if (selector === '.fm-newsdig-fallback-link') {
		return el.hasClass('fm-newsdig-fallback-link');
	}
	return false;
}

const flushPromises = () => new Promise((resolve) => setTimeout(resolve, 0));

function createHarness({
	sessionToken = '0123456789abcdef0123456789abcdef',
	nativeHls = false,
	hlsSupported = true,
	triggerFatalHlsError = false,
	failScriptLoad = false,
	fetchImpl = async () => { throw new Error('unexpected fetch'); }
} = {}) {
	const fetchCalls = [];
	const headChildren = [];
	const hlsInstances = [];
	const windowListeners = new Map();

	class MockHls {
		constructor(config) {
			this.config = config;
			this.events = new Map();
			this.loadedSource = null;
			this.attachedMedia = null;
			this.destroyed = false;
			hlsInstances.push(this);
		}
		static isSupported() {
			return hlsSupported;
		}
		on(name, cb) {
			this.events.set(name, cb);
		}
		loadSource(url) {
			this.loadedSource = url;
		}
		attachMedia(video) {
			this.attachedMedia = video;
			if (triggerFatalHlsError) {
				const errCb = this.events.get('hlsError');
				if (errCb) {
					errCb('hlsError', { fatal: true });
				}
				return;
			}
			const parsedCb = this.events.get('hlsManifestParsed');
			if (parsedCb) {
				parsedCb();
			}
		}
		destroy() {
			this.destroyed = true;
		}
	}
	MockHls.Events = {
		MANIFEST_PARSED: 'hlsManifestParsed',
		ERROR: 'hlsError'
	};

	const scriptEl = new MockElement('script', { 'data-newsdig-session': sessionToken });
	const mockDocument = {
		readyState: 'complete',
		currentScript: scriptEl,
		head: {
			appendChild(s) {
				headChildren.push(s);
				if (failScriptLoad) {
					if (typeof s.onerror === 'function') {
						s.onerror();
					}
					return s;
				}
				sandbox.window.Hls = MockHls;
				if (typeof s.onload === 'function') {
					s.onload();
				}
				return s;
			}
		},
		querySelector(sel) {
			if (sel === 'script[data-newsdig-session]' && scriptEl.getAttribute('data-newsdig-session')) {
				return scriptEl;
			}
			return null;
		},
		querySelectorAll() {
			return [];
		},
		createElement(tag) {
			const el = new MockElement(tag);
			if (tag.toLowerCase() === 'video') {
				el.playCalls = 0;
				el.canPlayType = (mime) => (nativeHls && mime === 'application/vnd.apple.mpegurl' ? 'maybe' : '');
				el.play = () => {
					el.playCalls += 1;
					return Promise.resolve();
				};
			}
			return el;
		}
	};

	const sandbox = {
		window: {
			addEventListener(type, fn) {
				const list = windowListeners.get(type) || [];
				list.push(fn);
				windowListeners.set(type, list);
			},
			dispatch(type) {
				const list = windowListeners.get(type) || [];
				for (const fn of list) {
					fn();
				}
			},
			fetch(url, init) {
				fetchCalls.push({ url, init });
				return fetchImpl(url, init);
			}
		},
		document: mockDocument,
		console,
		Object,
		Array,
		String,
		RegExp,
		Promise,
		encodeURIComponent
	};
	sandbox.fetch = sandbox.window.fetch;
	sandbox.globalThis = sandbox;

	vm.runInNewContext(rendererJsSource, sandbox, { filename: 'newsdig-video-renderer.js' });

	return {
		api: sandbox.__ttrssNewsdigVideoTest,
		scriptEl,
		fetchCalls,
		headChildren,
		hlsInstances,
		window: sandbox.window
	};
}

test('静的セキュリティチェック: 生の </script> を含まない', () => {
	assert.equal(/<\/script/i.test(rendererJsSource), false);
});

test('新規プレースホルダ: 描画時通信ゼロ・冪等・二重タップ抑止・enableWorker: false で再生', async () => {
	let resolvePlayback;
	const h = createHarness({
		nativeHls: true,
		fetchImpl(url) {
			assert.ok(url.startsWith('https://appassets.androidplatform.net/newsdig/playback?'));
			assert.ok(url.includes('session=0123456789abcdef0123456789abcdef'));
			assert.ok(url.includes('media_id=bc5f7521561741a0a583898d37541dc6'));
			return new Promise((res) => {
				resolvePlayback = () => res({
					ok: true,
					status: 200,
					json: async () => ({
						ok: true,
						hlsUrl: 'https://manifest.streaks.jp/v6/test/manifest.m3u8'
					})
				});
			});
		}
	});

	// セッション属性は初期化直後に削除されていること
	assert.equal(h.scriptEl.getAttribute('data-newsdig-session'), null);

	const root = new MockElement('div');
	const container = new MockElement('div', {
		class: 'fm-newsdig-video',
		'data-fm-newsdig-media-id': 'bc5f7521561741a0a583898d37541dc6',
		'data-fm-newsdig-article-id': '3156557'
	});
	container.appendChild(new MockElement('img', {
		class: 'fm-newsdig-poster',
		src: 'https://newsdig.ismcdn.jp/poster.jpg'
	}));
	container.appendChild(new MockElement('span', { class: 'fm-newsdig-play-badge' }));
	root.appendChild(container);

	h.api.renderNewsdigVideos(root);
	assert.equal(h.fetchCalls.length, 0);
	assert.equal(h.headChildren.length, 0);
	assert.equal(container.querySelectorAll('.fm-newsdig-play-badge').length, 0);
	assert.equal(container.querySelectorAll('span.fm-newsdig-play-label').length, 0);

	// 冪等性
	h.api.renderNewsdigVideos(root);
	const triggers = container.querySelectorAll('button.fm-newsdig-play-trigger');
	assert.equal(triggers.length, 1);

	// 二重タップ抑止
	triggers[0].dispatch('click');
	triggers[0].dispatch('click');
	await Promise.resolve();
	assert.equal(h.fetchCalls.length, 1);

	resolvePlayback();
	await flushPromises();

	assert.equal(h.headChildren.length, 1);
	assert.equal(h.headChildren[0].src, 'https://appassets.androidplatform.net/assets/newsdig/hls.min.js');
	assert.equal(h.hlsInstances.length, 1);
	assert.equal(h.hlsInstances[0].config.enableWorker, false);
	assert.deepEqual(Object.keys(h.hlsInstances[0].config), ['enableWorker']);
	assert.equal(h.hlsInstances[0].loadedSource, 'https://manifest.streaks.jp/v6/test/manifest.m3u8');

	const videos = container.querySelectorAll('video.fm-newsdig-player');
	assert.equal(videos.length, 1);
	assert.equal(videos[0].getAttribute('poster'), 'https://newsdig.ismcdn.jp/poster.jpg');
	assert.equal(videos[0].getAttribute('controls'), '');
	assert.equal(videos[0].getAttribute('playsinline'), '');
	assert.equal(videos[0].playCalls, 1);

	// pagehide で destroy されること
	h.window.dispatch('pagehide');
	assert.equal(h.hlsInstances[0].destroyed, true);
});

test('Hls.isSupported() === false / スクリプト読込失敗時のネイティブ HLS フォールバックとエラー UI', async () => {
	// Case 1: Hls 非対応 + ネイティブ HLS 対応
	const h1 = createHarness({
		nativeHls: true,
		hlsSupported: false,
		fetchImpl: async () => ({
			ok: true,
			status: 200,
			json: async () => ({ ok: true, hlsUrl: 'https://manifest.streaks.jp/native.m3u8' })
		})
	});
	const r1 = new MockElement('div');
	const c1 = new MockElement('div', {
		class: 'fm-newsdig-video',
		'data-fm-newsdig-media-id': '392f033256364b3190b44f2dafcc5ecc'
	});
	r1.appendChild(c1);
	h1.api.renderNewsdigVideos(r1);
	assert.equal(c1.querySelectorAll('span.fm-newsdig-play-label').length, 1);
	c1.querySelectorAll('button.fm-newsdig-play-trigger')[0].dispatch('click');
	await flushPromises();
	const v1 = c1.querySelectorAll('video.fm-newsdig-player')[0];
	assert.equal(v1.getAttribute('src'), 'https://manifest.streaks.jp/native.m3u8');
	assert.equal(v1.playCalls, 1);

	// ネイティブ video エラーでエラー UI へ遷移（articleId 省略時は元記事リンクなし）
	v1.dispatch('error');
	assert.equal(c1.querySelectorAll('.fm-newsdig-error').length, 1);
	assert.equal(c1.querySelectorAll('.fm-newsdig-fallback-link').length, 0);

	// Case 2: スクリプト読込失敗 + ネイティブ HLS 対応
	const h2 = createHarness({
		nativeHls: true,
		failScriptLoad: true,
		fetchImpl: async () => ({
			ok: true,
			status: 200,
			json: async () => ({ ok: true, hlsUrl: 'https://manifest.streaks.jp/native2.m3u8' })
		})
	});
	const r2 = new MockElement('div');
	const c2 = new MockElement('div', {
		class: 'fm-newsdig-video',
		'data-fm-newsdig-media-id': '392f033256364b3190b44f2dafcc5ecc'
	});
	r2.appendChild(c2);
	h2.api.renderNewsdigVideos(r2);
	c2.querySelectorAll('button.fm-newsdig-play-trigger')[0].dispatch('click');
	await flushPromises();
	assert.equal(c2.querySelectorAll('video.fm-newsdig-player')[0].getAttribute('src'), 'https://manifest.streaks.jp/native2.m3u8');

	// Case 3: スクリプト読込失敗 + ネイティブ HLS 非対応 → エラー UI
	const h3 = createHarness({
		nativeHls: false,
		failScriptLoad: true,
		fetchImpl: async () => ({
			ok: true,
			status: 200,
			json: async () => ({ ok: true, hlsUrl: 'https://manifest.streaks.jp/none.m3u8' })
		})
	});
	const r3 = new MockElement('div');
	const c3 = new MockElement('div', {
		class: 'fm-newsdig-video',
		'data-fm-newsdig-media-id': '392f033256364b3190b44f2dafcc5ecc',
		'data-fm-newsdig-article-id': '3156557'
	});
	r3.appendChild(c3);
	h3.api.renderNewsdigVideos(r3);
	c3.querySelectorAll('button.fm-newsdig-play-trigger')[0].dispatch('click');
	await flushPromises();
	assert.equal(c3.querySelectorAll('.fm-newsdig-error').length, 1);
});

test('既存 embed iframe を置換し、タップ時に embed → playback を 2 段階解決する', async () => {
	const h = createHarness({
		fetchImpl: async (url) => {
			if (url.startsWith('https://appassets.androidplatform.net/newsdig/embed?')) {
				assert.ok(url.includes('article_id=3156557'));
				return {
					ok: true,
					status: 200,
					json: async () => ({
						ok: true,
						mediaId: 'bc5f7521561741a0a583898d37541dc6',
						poster: 'https://newsdig.tbs.co.jp/mwimgs/legacy.jpg'
					})
				};
			}
			if (url.startsWith('https://appassets.androidplatform.net/newsdig/playback?')) {
				assert.ok(url.includes('media_id=bc5f7521561741a0a583898d37541dc6'));
				return {
					ok: true,
					status: 200,
					json: async () => ({
						ok: true,
						hlsUrl: 'https://manifest.streaks.jp/v6/legacy/manifest.m3u8'
					})
				};
			}
			throw new Error('unexpected fetch: ' + url);
		}
	});

	const root = new MockElement('div');
	const resp = new MockElement('div', { class: 'embed-responsive' });
	resp.appendChild(new MockElement('iframe', {
		src: 'https://newsdig.tbs.co.jp/articles/embed/3156557'
	}));
	const otherIframe = new MockElement('iframe', {
		src: 'https://www.youtube-nocookie.com/embed/abcdefghijk'
	});
	root.appendChild(resp);
	root.appendChild(otherIframe);

	h.api.renderNewsdigVideos(root);
	assert.equal(h.fetchCalls.length, 0);
	assert.equal(root.querySelectorAll('div.embed-responsive').length, 0);
	assert.equal(root.querySelectorAll('iframe').length, 1);
	assert.equal(root.querySelectorAll('iframe')[0], otherIframe);

	const wrappers = root.querySelectorAll('div.fm-newsdig-video');
	assert.equal(wrappers.length, 1);
	assert.equal(wrappers[0].getAttribute('data-fm-newsdig-article-id'), '3156557');

	wrappers[0].querySelectorAll('button.fm-newsdig-play-trigger')[0].dispatch('click');
	await flushPromises();

	assert.equal(h.fetchCalls.length, 2);
	const video = wrappers[0].querySelectorAll('video.fm-newsdig-player')[0];
	assert.equal(video.getAttribute('poster'), 'https://newsdig.tbs.co.jp/mwimgs/legacy.jpg');
	assert.equal(h.hlsInstances[0].loadedSource, 'https://manifest.streaks.jp/v6/legacy/manifest.m3u8');
});

test('API エラー時のエラー表示・元記事リンク・再試行および HLS 致命的エラー時の destroy', async () => {
	let failFirst = true;
	const h = createHarness({
		fetchImpl: async () => {
			if (failFirst) {
				return { ok: false, status: 502, json: async () => ({ ok: false }) };
			}
			return {
				ok: true,
				status: 200,
				json: async () => ({
					ok: true,
					hlsUrl: 'https://manifest.streaks.jp/v6/retry/manifest.m3u8'
				})
			};
		}
	});

	const root = new MockElement('div');
	const container = new MockElement('div', {
		class: 'fm-newsdig-video',
		'data-fm-newsdig-media-id': 'bc5f7521561741a0a583898d37541dc6',
		'data-fm-newsdig-article-id': '3156557'
	});
	root.appendChild(container);
	h.api.renderNewsdigVideos(root);

	container.querySelectorAll('button.fm-newsdig-play-trigger')[0].dispatch('click');
	await flushPromises();

	assert.equal(container.querySelectorAll('.fm-newsdig-error').length, 1);
	const links = container.querySelectorAll('.fm-newsdig-fallback-link');
	assert.equal(links.length, 1);
	assert.equal(links[0].getAttribute('href'), 'https://newsdig.tbs.co.jp/articles/-/3156557');

	failFirst = false;
	container.querySelectorAll('.fm-newsdig-retry')[0].dispatch('click');
	await flushPromises();
	assert.equal(container.querySelectorAll('video.fm-newsdig-player').length, 1);

	// HLS 致命的エラー時に destroy() してエラー UI を表示する
	const hFatal = createHarness({
		triggerFatalHlsError: true,
		fetchImpl: async () => ({
			ok: true,
			status: 200,
			json: async () => ({
				ok: true,
				hlsUrl: 'https://manifest.streaks.jp/v6/fatal/manifest.m3u8'
			})
		})
	});
	const rF = new MockElement('div');
	const cF = new MockElement('div', {
		class: 'fm-newsdig-video',
		'data-fm-newsdig-media-id': 'bc5f7521561741a0a583898d37541dc6',
		'data-fm-newsdig-article-id': '3156557'
	});
	rF.appendChild(cF);
	hFatal.api.renderNewsdigVideos(rF);
	cF.querySelectorAll('button.fm-newsdig-play-trigger')[0].dispatch('click');
	await flushPromises();
	assert.equal(hFatal.hlsInstances[0].destroyed, true);
	assert.equal(cF.querySelectorAll('.fm-newsdig-error').length, 1);
});
