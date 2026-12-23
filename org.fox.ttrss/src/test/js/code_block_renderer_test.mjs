import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const highlightDir = path.resolve(__dirname, '../../main/assets/highlight');
const rendererJsPath = path.join(highlightDir, 'code-block-renderer.js');
const hljsPath = path.join(highlightDir, 'highlight.min.js');

const rendererJsSource = fs.readFileSync(rendererJsPath, 'utf8');
const hljsSource = fs.readFileSync(hljsPath, 'utf8');

class MockTextNode {
	constructor(value) {
		this.nodeType = 3;
		this.nodeValue = String(value);
		this.parentNode = null;
	}

	get textContent() {
		return this.nodeValue;
	}
}

function matchesSimpleSelector(el, sel) {
	if (!el || el.nodeType !== 1) return false;
	let rest = sel;
	const tagMatch = rest.match(/^[a-zA-Z0-9-]+/);
	if (tagMatch) {
		if (el.tagName !== tagMatch[0].toLowerCase()) return false;
		rest = rest.slice(tagMatch[0].length);
	}
	const attrRe = /\[([a-zA-Z0-9_-]+)(?:="([^"]*)")?\]/g;
	let attrMatch;
	while ((attrMatch = attrRe.exec(rest)) !== null) {
		const actual = el.getAttribute(attrMatch[1]);
		if (actual === null) return false;
		if (attrMatch[2] !== undefined && actual !== attrMatch[2]) return false;
	}
	rest = rest.replace(attrRe, '');
	const classRe = /\.([a-zA-Z0-9_-]+)/g;
	let clsMatch;
	while ((clsMatch = classRe.exec(rest)) !== null) {
		if (!el.hasClass(clsMatch[1])) return false;
	}
	return true;
}

function matchesSelector(el, selector) {
	const tokens = selector.trim().split(/\s+/).filter(Boolean);
	if (tokens.length === 0) return false;
	if (!matchesSimpleSelector(el, tokens[tokens.length - 1])) return false;
	let cur = el.parentNode;
	for (let i = tokens.length - 2; i >= 0; i--) {
		let found = false;
		while (cur && cur.nodeType === 1) {
			if (matchesSimpleSelector(cur, tokens[i])) {
				found = true;
				cur = cur.parentNode;
				break;
			}
			cur = cur.parentNode;
		}
		if (!found) return false;
	}
	return true;
}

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
		this._textContent = '';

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
			return this._textContent;
		}
		return this.childNodes.map((n) => n.textContent).join('');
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
		return this.className.split(/\s+/).filter(Boolean).includes(cls);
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
		if (idx !== -1) {
			this.childNodes.splice(idx, 1);
			child.parentNode = null;
		}
		return child;
	}

	replaceChild(newChild, oldChild) {
		const idx = this.childNodes.indexOf(oldChild);
		assert.notEqual(idx, -1, 'replaceChild 対象が見つかりません');
		oldChild.parentNode = null;
		if (newChild.parentNode) {
			newChild.parentNode.removeChild(newChild);
		}
		newChild.parentNode = this;
		this.childNodes[idx] = newChild;
		return oldChild;
	}

	querySelector(selector) {
		return this.querySelectorAll(selector)[0] || null;
	}

	querySelectorAll(selector) {
		const groups = selector.split(',').map((s) => s.trim()).filter(Boolean);
		const out = [];
		const walk = (node) => {
			for (const c of node.childNodes) {
				if (c.nodeType !== 1) continue;
				if (groups.some((g) => matchesSelector(c, g))) {
					out.push(c);
				}
				walk(c);
			}
		};
		walk(this);
		return out;
	}

	addEventListener(type, fn, opts) {
		if (!this.listeners.has(type)) {
			this.listeners.set(type, []);
		}
		this.listeners.get(type).push({ fn, passive: !!(opts && opts.passive) });
	}

	dispatchEvent(type, ev = {}) {
		const list = this.listeners.get(type) || [];
		for (const item of list) {
			item.fn({ type, target: this, ...ev });
		}
	}
}

function createFakeDomParser() {
	return class FakeDOMParser {
		parseFromString(html) {
			const root = new MockElement('body');
			const stack = [root];
			const tokenRe = /<(\/?)([a-zA-Z0-9-]+)([^>]*)>|([^<]+)/g;
			let m;
			while ((m = tokenRe.exec(html)) !== null) {
				if (m[4] !== undefined) {
					const decoded = m[4]
						.replace(/&lt;/g, '<')
						.replace(/&gt;/g, '>')
						.replace(/&quot;/g, '"')
						.replace(/&#x27;|&#0*39;/gi, "'")
						.replace(/&amp;/g, '&');
					stack[stack.length - 1].appendChild(new MockTextNode(decoded));
					continue;
				}
				const isClose = m[1] === '/';
				const tag = m[2].toLowerCase();
				const attrText = m[3] || '';
				if (isClose) {
					if (stack.length > 1) stack.pop();
					continue;
				}
				const el = new MockElement(tag);
				const attrRe = /([a-zA-Z0-9_-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))/g;
				let am;
				while ((am = attrRe.exec(attrText)) !== null) {
					el.setAttribute(am[1], am[2] ?? am[3] ?? am[4] ?? '');
				}
				stack[stack.length - 1].appendChild(el);
				if (!/\/\s*$/.test(attrText) && tag !== 'img' && tag !== 'br') {
					stack.push(el);
				}
			}
			return { body: root };
		}
	};
}

function createHarness(options = {}) {
	const {
		themeAttr = 'light',
		withDomParser = true,
		withBridge = true,
		bridgeCopyReturn = true,
		clipboardWriteImpl = null,
		execCommandImpl = null,
		readyState = 'complete',
		hljsMock = null,
		loadMode = 'mock',
		autoLoad = false
	} = options;

	const appendedScripts = [];
	const lockCalls = [];
	const bridgeCopyCalls = [];
	const execCommands = [];
	const warnings = [];
	const timers = [];

	const doc = new MockElement('document');
	const head = new MockElement('head');
	const body = new MockElement('body');
	doc.appendChild(head);
	doc.appendChild(body);
	doc.head = head;
	doc.body = body;
	doc.readyState = readyState;

	if (themeAttr !== null) {
		const scriptTag = new MockElement('script', {
			src: 'https://appassets.androidplatform.net/assets/highlight/code-block-renderer.js',
			'data-code-theme': themeAttr
		});
		head.appendChild(scriptTag);
	}

	doc.createElement = (tag) => new MockElement(tag);
	doc.createElementNS = (_ns, tag) => new MockElement(tag);
	doc.createTextNode = (value) => new MockTextNode(value);
	if (execCommandImpl) {
		doc.execCommand = (cmd) => {
			execCommands.push(cmd);
			return execCommandImpl(cmd);
		};
	}

	const origHeadAppend = head.appendChild.bind(head);
	head.appendChild = (child) => {
		const result = origHeadAppend(child);
		if (child.tagName === 'script' && child.src) {
			appendedScripts.push(child);
			if (autoLoad) {
				if (loadMode === 'fail') {
					if (typeof child.onerror === 'function') child.onerror();
				} else if (loadMode === 'real') {
					vm.runInContext(hljsSource, context, { filename: 'highlight.min.js' });
					sandbox.window.hljs = sandbox.hljs;
					if (typeof child.onload === 'function') child.onload();
				} else if (hljsMock) {
					sandbox.window.hljs = hljsMock;
					if (typeof child.onload === 'function') child.onload();
				}
			}
		}
		return result;
	};

	const sandbox = {
		document: doc,
		window: null,
		globalThis: null,
		console: {
			warn: (...args) => warnings.push(args.join(' '))
		},
		navigator: clipboardWriteImpl ? { clipboard: { writeText: clipboardWriteImpl } } : {},
		setTimeout: (fn) => {
			timers.push(fn);
			return timers.length;
		},
		clearTimeout: () => {}
	};

	if (withDomParser) {
		sandbox.DOMParser = createFakeDomParser();
	}
	if (withBridge) {
		sandbox.TtrssMermaidBridge = {
			setHorizontalScrollLocked(locked) {
				lockCalls.push(locked);
			},
			copyCodeText(text) {
				bridgeCopyCalls.push(text);
				if (typeof bridgeCopyReturn === 'function') {
					return bridgeCopyReturn(text);
				}
				return bridgeCopyReturn;
			}
		};
	}
	sandbox.window = sandbox;
	sandbox.globalThis = sandbox;

	const context = vm.createContext(sandbox);
	vm.runInContext(rendererJsSource, context, { filename: 'code-block-renderer.js' });

	return {
		api: sandbox.__ttrssCodeBlockTest,
		doc,
		body,
		sandbox,
		appendedScripts,
		lockCalls,
		bridgeCopyCalls,
		execCommands,
		warnings,
		timers
	};
}

function createDefaultHljsMock(calls = []) {
	return {
		getLanguage(lang) {
			return ['php', 'javascript', 'typescript', 'bash', 'python', 'java'].includes(lang) ? {} : undefined;
		},
		highlight(code, opts) {
			calls.push({ mode: 'highlight', code, lang: opts.language });
			return { value: `<span class="hljs-keyword">HL_${opts.language}</span> ${code.replace(/</g, '&lt;')}` };
		},
		highlightAuto(code) {
			calls.push({ mode: 'auto', code });
			return {
				language: 'python',
				relevance: 5,
				value: `<span class="hljs-keyword">def</span> ${code.replace(/</g, '&lt;')}`
			};
		}
	};
}

test('1. 静的セキュリティ要件と同梱 highlight.min.js の存在・サイズ確認', () => {
	assert.equal(/<\/script/i.test(rendererJsSource), false, 'code-block-renderer.js に生の </script> を含めてはならない');
	assert.equal(/<\/script/i.test(hljsSource), false, 'highlight.min.js に生の </script> を含めてはならない');
	assert.ok(fs.statSync(hljsPath).size > 100_000, 'highlight.min.js のサイズが妥当であること');
});

test('2. data-code-theme 属性からテーマを解決できること', () => {
	assert.equal(createHarness({ themeAttr: 'dark' }).api.resolveTheme(), 'dark');
	assert.equal(createHarness({ themeAttr: 'light' }).api.resolveTheme(), 'light');
	assert.equal(createHarness({ themeAttr: null }).api.resolveTheme(), 'light');
});

test('3. コードブロックなし（インラインコードのみ含む）記事では highlight.min.js を遅延ロードしないこと', () => {
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock() });
	const p = new MockElement('p');
	const code = new MockElement('code');
	code.textContent = 'npm test';
	p.appendChild(code);
	h.body.appendChild(p);

	h.api.renderCodeBlocks(h.body, 'light');
	assert.equal(h.appendedScripts.length, 0);
	assert.ok(code.hasClass('fm-inline-code'));
	assert.ok(code.hasClass('fm-code-theme-light'));
});

test('4. Qiita div.code-frame（data-lang / .code-lang / Rouge span）が .fm-code-block へ統一整形されること', () => {
	const calls = [];
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock(calls) });
	const frame = new MockElement('div', { class: 'code-frame', 'data-lang': 'php:App.php' });
	const label = new MockElement('div', { class: 'code-lang' });
	label.textContent = 'App.php';
	const hl = new MockElement('div', { class: 'highlight' });
	const pre = new MockElement('pre');
	const span = new MockElement('span', { class: 'k' });
	span.textContent = 'echo 1;';
	pre.appendChild(span);
	hl.appendChild(pre);
	frame.appendChild(label);
	frame.appendChild(hl);
	h.body.appendChild(frame);

	h.api.renderCodeBlocks(h.body, 'light');

	const block = h.body.querySelector('.fm-code-block');
	assert.ok(block);
	assert.equal(h.body.querySelector('.code-frame'), null);
	assert.equal(block.querySelector('.fm-code-filename').textContent, 'App.php');
	assert.equal(block.querySelector('.fm-code-lang').textContent, 'PHP');
	assert.equal(block.querySelectorAll('.fm-code-lines span').length, 1);
	assert.equal(calls.length, 1);
	assert.equal(calls[0].lang, 'php');
	assert.equal(h.appendedScripts[0].src, 'https://appassets.androidplatform.net/assets/highlight/highlight.min.js');
});

test('5. Zenn / Shiki（.code-block-container + button ノイズ + インライン style）が整形されること', () => {
	const calls = [];
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock(calls) });
	const container = new MockElement('div', { class: 'code-block-container' });
	const fnBox = new MockElement('div', { class: 'code-block-filename-container' });
	const fn = new MockElement('span', { class: 'code-block-filename' });
	fn.textContent = 'src/app.ts';
	fnBox.appendChild(fn);
	const pre = new MockElement('pre', { style: 'background-color:#24292e;color:#fff' });
	const copyNoise = new MockElement('button');
	copyNoise.textContent = 'Copy';
	const code = new MockElement('code', { class: 'language-ts' });
	code.textContent = 'const x = 1;\nconst y = 2;\n';
	pre.appendChild(copyNoise);
	pre.appendChild(code);
	container.appendChild(fnBox);
	container.appendChild(pre);
	h.body.appendChild(container);

	h.api.renderCodeBlocks(h.body, 'dark');

	const block = h.body.querySelector('.fm-code-block');
	assert.ok(block);
	assert.ok(block.hasClass('fm-code-theme-dark'));
	assert.equal(block.querySelector('.fm-code-filename').textContent, 'src/app.ts');
	assert.equal(block.querySelector('.fm-code-lang').textContent, 'TypeScript');
	assert.equal(block.querySelectorAll('.fm-code-lines span').length, 2);
	assert.equal(calls[0].code, 'const x = 1;\nconst y = 2;');
	assert.equal(block.querySelector('.fm-code-pre').getAttribute('style'), null);
});

test('6. GitHub README（div.highlight.highlight-source-shell > pre）が整形されること', () => {
	const calls = [];
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock(calls) });
	const gh = new MockElement('div', { class: 'highlight highlight-source-shell' });
	const pre = new MockElement('pre');
	pre.textContent = 'echo hello';
	gh.appendChild(pre);
	h.body.appendChild(gh);

	h.api.renderCodeBlocks(h.body, 'light');

	const block = h.body.querySelector('.fm-code-block');
	assert.ok(block);
	assert.equal(h.body.querySelector('.highlight'), null);
	assert.equal(block.querySelector('.fm-code-lang').textContent, 'Bash');
	assert.equal(calls[0].lang, 'bash');
});

test('7. 一般 <pre><code> の highlightAuto ラベル更新および plaintext スキップが動作すること', () => {
	const calls = [];
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock(calls) });

	const preAuto = new MockElement('pre');
	const codeAuto = new MockElement('code');
	codeAuto.textContent = 'def f():\n  return 1';
	preAuto.appendChild(codeAuto);
	h.body.appendChild(preAuto);

	const prePlain = new MockElement('pre');
	const codePlain = new MockElement('code', { class: 'language-plaintext' });
	codePlain.textContent = 'raw text';
	prePlain.appendChild(codePlain);
	h.body.appendChild(prePlain);

	h.api.renderCodeBlocks(h.body, 'light');

	const blocks = h.body.querySelectorAll('.fm-code-block');
	assert.equal(blocks.length, 2);
	assert.equal(blocks[0].querySelector('.fm-code-lang').textContent, 'Python');
	assert.equal(blocks[1].querySelector('.fm-code-lang').textContent, 'Text');
	assert.equal(calls.length, 1);
	assert.equal(calls[0].mode, 'auto');
});

test('8. .fm-zenn-github は既存 DOM 構造を維持しテーマクラス付与とハイライトのみ行うこと', () => {
	const calls = [];
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock(calls) });
	const box = new MockElement('div', { class: 'fm-zenn-github' });
	const header = new MockElement('div', { class: 'fm-zenn-github-header' });
	const title = new MockElement('div', { class: 'fm-zenn-github-title' });
	title.textContent = 'owner/repo/src/Main.java';
	header.appendChild(title);
	const pre = new MockElement('pre', { class: 'fm-zenn-github-pre' });
	const lines = new MockElement('span', { class: 'fm-zenn-github-lines' });
	const code = new MockElement('code', { class: 'fm-zenn-github-code' });
	code.textContent = 'class Main {}';
	pre.appendChild(lines);
	pre.appendChild(code);
	box.appendChild(header);
	box.appendChild(pre);
	h.body.appendChild(box);

	h.api.renderCodeBlocks(h.body, 'dark');

	assert.equal(h.body.querySelector('.fm-code-block'), null);
	assert.ok(box.hasClass('fm-code-theme-dark'));
	assert.ok(code.hasClass('hljs'));
	assert.equal(calls.length, 1);
	assert.equal(calls[0].lang, 'java');
	assert.equal(box.querySelector('.fm-zenn-github-lines'), lines);
});

test('9. インライン code のみへ .fm-inline-code とテーマクラスを付与すること', () => {
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock() });
	const p = new MockElement('p');
	const inlineCode = new MockElement('code');
	inlineCode.textContent = 'const a = 1';
	p.appendChild(inlineCode);

	const mathWrap = new MockElement('span', { class: 'fm-math fm-math-inline' });
	const mathCode = new MockElement('code', { class: 'language-math-inline' });
	mathCode.textContent = 'x + 1';
	mathWrap.appendChild(mathCode);

	const pre = new MockElement('pre');
	const blockCode = new MockElement('code', { class: 'language-js' });
	blockCode.textContent = 'let b = 2;';
	pre.appendChild(blockCode);

	h.body.appendChild(p);
	h.body.appendChild(mathWrap);
	h.body.appendChild(pre);

	h.api.renderCodeBlocks(h.body, 'dark');

	assert.ok(inlineCode.hasClass('fm-inline-code'));
	assert.ok(inlineCode.hasClass('fm-code-theme-dark'));
	assert.equal(mathCode.hasClass('fm-inline-code'), false);
	assert.equal(h.body.querySelector('.fm-code-code').hasClass('fm-inline-code'), false);
});

test('10. Mermaid / MathJax / data-lang="math" には一切触れないこと', () => {
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock() });

	const mPre = new MockElement('pre');
	const mCode = new MockElement('code', { class: 'language-mermaid' });
	mCode.textContent = 'graph TD; A-->B;';
	mPre.appendChild(mCode);

	const mathFrame = new MockElement('div', { class: 'code-frame', 'data-lang': 'math' });
	const mathPre = new MockElement('pre');
	mathPre.textContent = '\\sum x';
	mathFrame.appendChild(mathPre);

	const mathDisplay = new MockElement('div', { class: 'fm-math fm-math-display' });
	const mathDisplayPre = new MockElement('pre');
	const mathDisplayCode = new MockElement('code', { class: 'language-math' });
	mathDisplayCode.textContent = 'E=mc^2';
	mathDisplayPre.appendChild(mathDisplayCode);
	mathDisplay.appendChild(mathDisplayPre);

	h.body.appendChild(mPre);
	h.body.appendChild(mathFrame);
	h.body.appendChild(mathDisplay);

	h.api.renderCodeBlocks(h.body, 'light');

	assert.equal(h.body.querySelector('.fm-code-block'), null);
	assert.equal(h.appendedScripts.length, 0);
	assert.equal(h.body.querySelector('code.language-mermaid'), mCode);
	assert.equal(h.body.querySelector('.code-frame'), mathFrame);
});

test('11. 二重防御サニタイズ: DOMParser 経路・トークナイザ経路の両方で危険タグ・属性を除去すること', () => {
	const malicious = '<span class="hljs-keyword">let</span> '
		+ '<script>alert(1)</script>'
		+ '<style>body{display:none}</style>'
		+ '<img src="x" onerror="alert(2)">'
		+ '<span class="evil-class" onclick="alert(3)">safe</span> '
		+ '<span class="hljs-string">&lt;tag&gt;</span> '
		+ '<span class="subst">sub</span>';

	// DOMParser 経路
	const h1 = createHarness({ withDomParser: true });
	const target1 = new MockElement('code');
	h1.api.renderHljsHtmlSafely(target1, malicious);
	assert.equal(target1.querySelector('script'), null);
	assert.equal(target1.querySelector('style'), null);
	assert.equal(target1.querySelector('img'), null);
	assert.equal(target1.querySelector('.evil-class'), null);
	assert.equal(target1.querySelector('.hljs-keyword').textContent, 'let');
	assert.equal(target1.querySelector('.hljs-string').textContent, '<tag>');
	assert.equal(target1.querySelector('.subst').textContent, 'sub');
	assert.equal(target1.textContent.includes('alert(1)'), false);
	assert.equal(target1.textContent.includes('safe'), true);

	// トークナイザフォールバック経路
	const h2 = createHarness({ withDomParser: false });
	const target2 = new MockElement('code');
	h2.api.renderHljsHtmlSafely(target2, malicious);
	assert.equal(target2.querySelector('script'), null);
	assert.equal(target2.querySelector('style'), null);
	assert.equal(target2.querySelector('img'), null);
	assert.equal(target2.querySelector('.evil-class'), null);
	assert.equal(target2.querySelector('.hljs-keyword').textContent, 'let');
	assert.equal(target2.querySelector('.hljs-string').textContent, '<tag>');
	assert.equal(target2.querySelector('.subst').textContent, 'sub');
	assert.equal(target2.textContent.includes('alert(1)'), false);
	assert.equal(target2.textContent.includes('safe'), true);
});

test('12. 巨大コードブロック上限および highlight.min.js ロード失敗時も UI と生コードが維持されること', () => {
	// 100 KB 超・2000 行超
	const hBig = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock() });
	const preBytes = new MockElement('pre');
	const codeBytes = new MockElement('code', { class: 'language-js' });
	codeBytes.textContent = 'a'.repeat(100_005);
	preBytes.appendChild(codeBytes);

	const preLines = new MockElement('pre');
	const codeLines = new MockElement('code', { class: 'language-js' });
	codeLines.textContent = Array.from({ length: 2005 }, (_, i) => `const v${i} = ${i};`).join('\n');
	preLines.appendChild(codeLines);

	hBig.body.appendChild(preBytes);
	hBig.body.appendChild(preLines);
	hBig.api.renderCodeBlocks(hBig.body, 'light');

	assert.equal(hBig.body.querySelectorAll('.fm-code-block').length, 2);
	assert.equal(hBig.appendedScripts.length, 0);

	// ロード失敗
	const hFail = createHarness({ autoLoad: true, loadMode: 'fail' });
	const pre = new MockElement('pre');
	const code = new MockElement('code', { class: 'language-js' });
	code.textContent = 'const ok = true;';
	pre.appendChild(code);
	hFail.body.appendChild(pre);
	hFail.api.renderCodeBlocks(hFail.body, 'light');

	assert.ok(hFail.body.querySelector('.fm-code-block'));
	assert.equal(hFail.body.querySelector('.fm-code-code').textContent, 'const ok = true;');
	assert.ok(hFail.warnings.length > 0);
});

test('13. 横スクロール可能な .fm-code-pre タッチ時にスクロールロック制御が動作すること', () => {
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock() });
	const pre = new MockElement('pre');
	const code = new MockElement('code', { class: 'language-js' });
	code.textContent = 'const veryLongLine = "' + 'x'.repeat(200) + '";';
	pre.appendChild(code);
	h.body.appendChild(pre);

	h.api.renderCodeBlocks(h.body, 'light');

	const builtPre = h.body.querySelector('.fm-code-pre');
	assert.ok(builtPre);
	assert.equal(builtPre.listeners.get('touchstart').length, 1);
	assert.equal(builtPre.listeners.get('touchstart')[0].passive, true);

	// スクロール可能な場合はロック・解除
	builtPre.scrollWidth = 900;
	builtPre.clientWidth = 360;
	builtPre.dispatchEvent('touchstart');
	builtPre.dispatchEvent('touchend');
	builtPre.dispatchEvent('touchstart');
	builtPre.dispatchEvent('touchcancel');
	assert.deepEqual(h.lockCalls, [true, false, true, false]);

	// スクロール不要な場合は touchstart でロックしない
	h.lockCalls.length = 0;
	builtPre.scrollWidth = 360;
	builtPre.clientWidth = 360;
	builtPre.dispatchEvent('touchstart');
	assert.deepEqual(h.lockCalls, []);
});

test('14. コピーボタンがブリッジ優先・Clipboard API・execCommand フォールバックで行番号非混入コピーを行うこと', async () => {
	// 1. Android ブリッジ優先
	const hBridge = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock(), bridgeCopyReturn: true });
	const pre1 = new MockElement('pre');
	const code1 = new MockElement('code', { class: 'language-js' });
	code1.textContent = 'line1\nline2';
	pre1.appendChild(code1);
	hBridge.body.appendChild(pre1);
	hBridge.api.renderCodeBlocks(hBridge.body, 'light');

	const btn1 = hBridge.body.querySelector('.fm-code-copy');
	const label1 = btn1.querySelector('.fm-code-copy-label');
	btn1.dispatchEvent('click');
	await new Promise((r) => setImmediate(r));
	assert.deepEqual(hBridge.bridgeCopyCalls, ['line1\nline2']);
	assert.equal(label1.textContent, 'Copied!');
	assert.ok(btn1.hasClass('fm-code-copy--copied'));
	// タイマー発火で Copy に戻る
	hBridge.timers[0]();
	assert.equal(label1.textContent, 'Copy');
	assert.equal(btn1.hasClass('fm-code-copy--copied'), false);

	// 2. ブリッジ失敗 → Clipboard API
	const clipboardCalls = [];
	const hClip = createHarness({
		bridgeCopyReturn: false,
		clipboardWriteImpl: (text) => {
			clipboardCalls.push(text);
			return Promise.resolve();
		}
	});
	const okClip = await hClip.api.copyTextToClipboard('abc');
	assert.equal(okClip, true);
	assert.deepEqual(hClip.bridgeCopyCalls, ['abc']);
	assert.deepEqual(clipboardCalls, ['abc']);

	// 3. Clipboard API reject → execCommand フォールバック
	const hExec = createHarness({
		withBridge: false,
		clipboardWriteImpl: () => Promise.reject(new Error('denied')),
		execCommandImpl: () => true
	});
	const okExec = await hExec.api.copyTextToClipboard('def');
	assert.equal(okExec, true);
	assert.deepEqual(hExec.execCommands, ['copy']);

	// 4. すべて失敗時は Failed フィードバック
	const hFail = createHarness({
		withBridge: false,
		execCommandImpl: () => false
	});
	const preFail = new MockElement('pre');
	preFail.textContent = 'oops';
	hFail.body.appendChild(preFail);
	hFail.api.renderCodeBlocks(hFail.body, 'light');
	const btnFail = hFail.body.querySelector('.fm-code-copy');
	const labelFail = btnFail.querySelector('.fm-code-copy-label');
	btnFail.dispatchEvent('click');
	await new Promise((r) => setImmediate(r));
	assert.equal(labelFail.textContent, 'Failed');
	assert.ok(btnFail.hasClass('fm-code-copy--failed'));
});

test('15. 同梱した実 highlight.min.js を遅延ロードして結合ハイライトが動作すること', () => {
	const h = createHarness({ autoLoad: true, loadMode: 'real' });
	const pre = new MockElement('pre');
	const code = new MockElement('code', { class: 'language-javascript' });
	code.textContent = 'const answer = 42;\nconsole.log(answer);';
	pre.appendChild(code);
	h.body.appendChild(pre);

	h.api.renderCodeBlocks(h.body, 'dark');

	const builtCode = h.body.querySelector('.fm-code-code');
	assert.ok(builtCode);
	assert.ok(builtCode.querySelector('.hljs-keyword'));
	assert.ok(builtCode.querySelector('.hljs-number'));
	assert.equal(builtCode.textContent, 'const answer = 42;\nconsole.log(answer);');
	assert.equal(h.body.querySelector('.fm-code-lang').textContent, 'JavaScript');
});

test('16. 同じルートへ複数回実行しても冪等で二重ラップされないこと', () => {
	const h = createHarness({ autoLoad: true, hljsMock: createDefaultHljsMock() });
	const pre = new MockElement('pre');
	const code = new MockElement('code', { class: 'language-js' });
	code.textContent = 'let x = 1;';
	pre.appendChild(code);
	h.body.appendChild(pre);

	h.api.renderCodeBlocks(h.body, 'light');
	h.api.renderCodeBlocks(h.body, 'light');

	assert.equal(h.body.querySelectorAll('.fm-code-block').length, 1);
	assert.equal(h.appendedScripts.length, 1);
});
