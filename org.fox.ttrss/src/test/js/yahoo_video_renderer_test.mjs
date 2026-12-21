import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rendererJsPath = path.resolve(__dirname, '../../main/assets/yahoo/yahoo-video-renderer.js');
const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');

class MockElement {
	constructor(tagName, attrs = {}) {
		this.tagName = tagName.toLowerCase();
		this.attrs = new Map();
		this.children = [];
		this.parentNode = null;
		this.style = {};
		this.listeners = new Map();
		this.textContent = '';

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
		this.attrs.set(name.toLowerCase(), String(value));
	}

	getAttribute(name) {
		const v = this.attrs.get(name.toLowerCase());
		return v === undefined ? null : v;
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

	replaceChild(newChild, oldChild) {
		const idx = this.children.indexOf(oldChild);
		assert.notEqual(idx, -1, 'replaceChild 対象が子要素に見つかりません');
		oldChild.parentNode = null;
		newChild.parentNode = this;
		this.children[idx] = newChild;
		return oldChild;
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
	if (selector === 'div.yvpub-player[data-contentid][data-shannonid]') {
		return el.tagName === 'div'
			&& el.hasClass('yvpub-player')
			&& el.getAttribute('data-contentid') !== null
			&& el.getAttribute('data-shannonid') !== null;
	}
	if (selector === 'iframe') {
		return el.tagName === 'iframe';
	}
	return false;
}

const FIXED_NOW = 1792000000123;
const UUID_V4_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;

class FixedDate extends Date {
	constructor(...args) {
		super(...args);
	}

	static now() {
		return FIXED_NOW;
	}
}

function expectedVeh(parentUrl) {
	const minute = Math.floor(FIXED_NOW / 60000);
	return crypto.createHash('sha256').update(parentUrl + String(minute)).digest('hex');
}

function createHarness({ href = 'https://news.yahoo.co.jp/', readyState = 'complete', root = null } = {}) {
	const doc = root || new MockElement('document');
	doc.readyState = readyState;
	doc.createElement = (tag) => new MockElement(tag);

	const sandbox = {
		window: { location: { href } },
		document: doc,
		console,
		Date: FixedDate,
		Math,
		Object,
		Array,
		String,
		RegExp,
		Uint8Array,
		parseInt,
		isFinite,
		encodeURIComponent,
	};
	sandbox.globalThis = sandbox;

	vm.runInNewContext(rendererJsSource, sandbox, { filename: 'yahoo-video-renderer.js' });

	return {
		api: sandbox.__ttrssYahooVideoTest,
		doc,
		sandbox,
	};
}

function firstArticleAttrs() {
	return {
		class: 'yvpub-player',
		'data-contentid': '29173923',
		'data-shannonid': '9fa3c67ca9b8cd3d0086f0cee4c393af211df84b',
		'data-width': '640',
		'data-height': '360',
		'data-propertyname': 'jp_news',
		'data-recommend': '0',
		'data-autostart': '1',
		'data-repeat': '0',
		'data-mute': '1',
		'data-ds': '88946_529602',
		'data-servicekey': 'svc_key-1',
		'data-screenname': 'scr_name-1',
		'data-afc': '0',
	};
}

test('生の </script> 文字列を含まない', () => {
	assert.equal(/<\/script/i.test(rendererJsSource), false);
});

test('Pure JS SHA-256 実装が ASCII・UTF-8・サロゲートペアで node:crypto と一致する', () => {
	const { api } = createHarness();
	const samples = [
		'',
		'abc',
		'https://news.yahoo.co.jp/29866666',
		'日本語テスト_ニュース動画',
		'絵文字テスト🎬🚀Yahoo!',
		'a'.repeat(120),
	];
	for (const s of samples) {
		const expected = crypto.createHash('sha256').update(s, 'utf8').digest('hex');
		assert.equal(api.sha256Hex(s), expected, `mismatch for input: ${s}`);
	}
});

test('正常なプレースホルダを公式 iframe へ変換し、autostart=0 固定・URL 順序・スタイルを満たす', () => {
	const parentUrl = 'https://news.yahoo.co.jp/';
	const doc = new MockElement('document');
	const wrapper = doc.appendChild(new MockElement('div', { class: 'figure-wrapper' }));
	wrapper.appendChild(new MockElement('div', firstArticleAttrs()));

	const { api } = createHarness({ href: parentUrl, readyState: 'loading', root: doc });
	// loading 中はまだ変換されない
	assert.equal(wrapper.querySelectorAll('iframe').length, 0);

	doc.dispatchEvent('DOMContentLoaded');

	const iframes = wrapper.querySelectorAll('iframe');
	assert.equal(iframes.length, 1);
	const iframe = iframes[0];
	assert.equal(iframe.className, 'fm-yahoo-video');
	assert.equal(iframe.getAttribute('width'), '640');
	assert.equal(iframe.getAttribute('height'), '360');
	assert.equal(iframe.getAttribute('title'), 'Yahoo!ビデオパブリッシャー');
	assert.equal(iframe.getAttribute('frameborder'), '0');
	assert.equal(iframe.getAttribute('allowfullscreen'), 'true');
	assert.equal(iframe.getAttribute('allow'), 'autoplay; fullscreen; attribution-reporting');
	assert.equal(iframe.getAttribute('referrerpolicy'), 'strict-origin-when-cross-origin');
	assert.equal(iframe.style.width, '100%');
	assert.equal(iframe.style.maxWidth, '640px');
	assert.equal(iframe.style.aspectRatio, '640 / 360');
	assert.equal(iframe.style.height, 'auto');
	assert.equal(iframe.style.border, '0');
	assert.equal(iframe.style.display, 'block');

	const url = new URL(iframe.getAttribute('src'));
	assert.equal(url.origin + url.pathname, 'https://s.yimg.jp/images/yvpub/player/vamos/ply/bar/pc/player.html');
	assert.equal(url.searchParams.get('contentid'), '29173923');
	assert.equal(url.searchParams.get('shannonid'), '9fa3c67ca9b8cd3d0086f0cee4c393af211df84b');
	assert.equal(url.searchParams.get('height'), '360');
	assert.equal(url.searchParams.get('width'), '640');
	assert.equal(url.searchParams.get('autostart'), '0');
	assert.equal(url.searchParams.get('propertyname'), 'jp_news');
	assert.equal(url.searchParams.get('recommend'), '0');
	assert.equal(url.searchParams.get('repeat'), '0');
	assert.equal(url.searchParams.get('mute'), '1');
	assert.equal(url.searchParams.get('ds'), '88946_529602');
	assert.equal(url.searchParams.get('servicekey'), 'svc_key-1');
	assert.equal(url.searchParams.get('screenname'), 'scr_name-1');
	assert.equal(url.searchParams.get('afc'), '0');
	assert.equal(url.searchParams.get('id'), 'yvpubplayer1');
	assert.equal(url.searchParams.get('domain'), 'news.yahoo.co.jp');
	assert.equal(url.searchParams.get('parenturl'), 'https://news.yahoo.co.jp/articles/9fa3c67ca9b8cd3d0086f0cee4c393af211df84b');
	assert.equal(url.searchParams.get('parentfullurl'), parentUrl);
	assert.equal(url.searchParams.get('usepsml'), '1');
	assert.equal(url.searchParams.get('veh'), expectedVeh(parentUrl));
	assert.match(url.searchParams.get('_playersession'), UUID_V4_RE);
	assert.deepEqual(Array.from(url.searchParams.keys()), [
		'contentid', 'shannonid', 'height', 'width', 'autostart', 'propertyname',
		'recommend', 'repeat', 'mute', 'ds', 'servicekey', 'screenname', 'afc',
		'id', 'domain', 'parenturl', 'parentfullurl', '_playersession', 'usepsml', 'veh',
	]);

	// 再実行しても冪等
	api.attachYahooVideos(doc);
	assert.equal(wrapper.children.length, 1);
	assert.equal(wrapper.children[0], iframe);
});

test('location.href が非 HTTP(S)（about:blank / 空文字）の場合は articleUrl へフォールバックする', () => {
	const shannonId = '2957d2f63eb4b504a6d9bc0f1eb50a06a9ffc1ed';
	const articleUrl = `https://news.yahoo.co.jp/articles/${shannonId}`;

	for (const href of ['about:blank', '', 'data:text/html,<p>x</p>']) {
		const doc = new MockElement('document');
		doc.appendChild(new MockElement('div', {
			class: 'yvpub-player',
			'data-contentid': '29182503',
			'data-shannonid': shannonId,
		}));

		createHarness({ href, readyState: 'complete', root: doc });

		const iframe = doc.children[0];
		assert.equal(iframe.tagName, 'iframe');
		const url = new URL(iframe.getAttribute('src'));
		assert.equal(url.searchParams.get('parentfullurl'), articleUrl);
		assert.equal(url.searchParams.get('veh'), expectedVeh(articleUrl));
	}
});

test('複数プレースホルダで id が連番となり _playersession が一意になる', () => {
	const doc = new MockElement('document');
	doc.appendChild(new MockElement('div', {
		class: 'yvpub-player',
		'data-contentid': '29173923',
		'data-shannonid': '9fa3c67ca9b8cd3d0086f0cee4c393af211df84b',
	}));
	doc.appendChild(new MockElement('div', {
		class: 'yvpub-player',
		'data-contentid': '29182503',
		'data-shannonid': '2957d2f63eb4b504a6d9bc0f1eb50a06a9ffc1ed',
	}));

	createHarness({ readyState: 'complete', root: doc });

	const iframes = doc.querySelectorAll('iframe');
	assert.equal(iframes.length, 2);
	const u1 = new URL(iframes[0].getAttribute('src'));
	const u2 = new URL(iframes[1].getAttribute('src'));
	assert.equal(u1.searchParams.get('id'), 'yvpubplayer1');
	assert.equal(u2.searchParams.get('id'), 'yvpubplayer2');
	assert.match(u1.searchParams.get('_playersession'), UUID_V4_RE);
	assert.match(u2.searchParams.get('_playersession'), UUID_V4_RE);
	assert.notEqual(u1.searchParams.get('_playersession'), u2.searchParams.get('_playersession'));
	assert.equal(u1.searchParams.get('veh'), u2.searchParams.get('veh'));
});

test('不正な必須属性は fail-closed で変換せず元要素を維持する', () => {
	const invalidCases = [
		{ ...firstArticleAttrs(), 'data-contentid': '29173923"><script>alert(1)' },
		{ ...firstArticleAttrs(), 'data-shannonid': '../../etc/passwd' },
		{ ...firstArticleAttrs(), 'data-contentid': '' },
		{ ...firstArticleAttrs(), 'data-shannonid': ' 9fa3c67ca9b8cd3d0086f0cee4c393af211df84b' },
		{ ...firstArticleAttrs(), 'data-contentid': ' 29173923 ' },
		{ ...firstArticleAttrs(), 'data-shannonid': 'zzzz<svg>' },
	];

	for (const attrs of invalidCases) {
		const doc = new MockElement('document');
		const ph = doc.appendChild(new MockElement('div', attrs));
		createHarness({ readyState: 'complete', root: doc });
		assert.equal(doc.children.length, 1);
		assert.equal(doc.children[0], ph);
		assert.equal(doc.querySelectorAll('iframe').length, 0);
	}
});

test('任意属性の不正値・範囲外サイズはフォールバック／省略となり autostart=0 を維持する', () => {
	const doc = new MockElement('document');
	doc.appendChild(new MockElement('div', {
		class: 'yvpub-player',
		'data-contentid': '123456',
		'data-shannonid': 'abcdef0123456789abcdef0123456789abcdef01',
		'data-height': '2001',
		'data-width': '0',
		'data-propertyname': 'jp_news&evil=1',
		'data-recommend': '9',
		'data-autostart': 'x',
		'data-repeat': '2',
		'data-mute': 'yes',
		'data-ds': '88946_529602;alert(1)',
		'data-servicekey': 'bad key',
		'data-screenname': 'bad/name',
		'data-afc': '-1',
	}));

	createHarness({ readyState: 'complete', root: doc });

	const iframe = doc.children[0];
	assert.equal(iframe.tagName, 'iframe');
	assert.equal(iframe.getAttribute('width'), '640');
	assert.equal(iframe.getAttribute('height'), '360');
	assert.equal(iframe.style.maxWidth, '640px');
	assert.equal(iframe.style.aspectRatio, '640 / 360');

	const src = iframe.getAttribute('src');
	assert.equal(src.includes('alert'), false);
	assert.equal(src.includes('evil'), false);

	const url = new URL(src);
	assert.equal(url.searchParams.get('width'), '640');
	assert.equal(url.searchParams.get('height'), '360');
	assert.equal(url.searchParams.get('autostart'), '0');
	assert.equal(url.searchParams.get('propertyname'), null);
	assert.equal(url.searchParams.get('recommend'), null);
	assert.equal(url.searchParams.get('repeat'), null);
	assert.equal(url.searchParams.get('mute'), null);
	assert.equal(url.searchParams.get('ds'), null);
	assert.equal(url.searchParams.get('servicekey'), null);
	assert.equal(url.searchParams.get('screenname'), null);
	assert.equal(url.searchParams.get('afc'), null);
});

test('プレースホルダが無い記事は変更しない', () => {
	const doc = new MockElement('document');
	const plain = new MockElement('p');
	plain.textContent = '通常の記事本文';
	doc.appendChild(plain);

	createHarness({ readyState: 'complete', root: doc });

	assert.equal(doc.children.length, 1);
	assert.equal(doc.children[0], plain);
	assert.equal(doc.querySelectorAll('iframe').length, 0);
});
