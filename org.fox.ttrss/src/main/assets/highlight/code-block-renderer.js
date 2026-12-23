/**
 * Android WebView 向けのコードブロック統一デザイン整形および highlight.js 遅延ハイライトスクリプト。
 * 外部 CDN を一切使わず、仮想ホスト経由の APK 同梱アセットのみを読み込む。
 */
(function () {
	"use strict";

	var HIGHLIGHT_BASE_URL = "https://appassets.androidplatform.net/assets/highlight";
	var HIGHLIGHT_JS_URL = HIGHLIGHT_BASE_URL + "/highlight.min.js";
	var MAX_HIGHLIGHT_BYTES = 100000;
	var MAX_HIGHLIGHT_LINES = 2000;
	var state = { loading: false, failed: false, waiters: [] };

	var LANG_ALIASES = {
		js: "javascript",
		jsx: "javascript",
		mjs: "javascript",
		cjs: "javascript",
		ts: "typescript",
		tsx: "typescript",
		py: "python",
		python3: "python",
		rb: "ruby",
		sh: "bash",
		zsh: "bash",
		shell: "bash",
		console: "bash",
		shellsession: "bash",
		terminal: "bash",
		yml: "yaml",
		html: "xml",
		htm: "xml",
		svg: "xml",
		xhtml: "xml",
		"html-basic": "xml",
		cs: "csharp",
		"c#": "csharp",
		"c++": "cpp",
		cc: "cpp",
		hpp: "cpp",
		hxx: "cpp",
		md: "markdown",
		rs: "rust",
		kt: "kotlin",
		kts: "kotlin",
		ps1: "powershell",
		pwsh: "powershell",
		dockerfile: "dockerfile",
		docker: "dockerfile",
		toml: "ini",
		conf: "ini",
		txt: "plaintext",
		text: "plaintext",
		plain: "plaintext",
		plaintext: "plaintext",
		none: "plaintext",
		raw: "plaintext",
		nohighlight: "plaintext",
		patch: "diff",
		golang: "go",
		objc: "objectivec",
		"objective-c": "objectivec"
	};

	var LANG_LABELS = {
		javascript: "JavaScript",
		typescript: "TypeScript",
		python: "Python",
		php: "PHP",
		css: "CSS",
		scss: "SCSS",
		less: "Less",
		xml: "HTML / XML",
		json: "JSON",
		yaml: "YAML",
		bash: "Bash",
		sql: "SQL",
		c: "C",
		cpp: "C++",
		csharp: "C#",
		go: "Go",
		rust: "Rust",
		ruby: "Ruby",
		java: "Java",
		kotlin: "Kotlin",
		swift: "Swift",
		diff: "Diff",
		markdown: "Markdown",
		ini: "INI / TOML",
		makefile: "Makefile",
		dockerfile: "Dockerfile",
		powershell: "PowerShell",
		graphql: "GraphQL",
		lua: "Lua",
		perl: "Perl",
		r: "R",
		plaintext: "Text",
		objectivec: "Objective-C",
		wasm: "WebAssembly"
	};

	var EXT_LANG_MAP = {
		ts: "typescript",
		tsx: "typescript",
		js: "javascript",
		jsx: "javascript",
		mjs: "javascript",
		cjs: "javascript",
		py: "python",
		php: "php",
		rb: "ruby",
		go: "go",
		rs: "rust",
		java: "java",
		kt: "kotlin",
		kts: "kotlin",
		swift: "swift",
		c: "c",
		h: "c",
		cpp: "cpp",
		cc: "cpp",
		cxx: "cpp",
		hpp: "cpp",
		hxx: "cpp",
		cs: "csharp",
		sh: "bash",
		bash: "bash",
		zsh: "bash",
		ps1: "powershell",
		sql: "sql",
		json: "json",
		yml: "yaml",
		yaml: "yaml",
		toml: "ini",
		ini: "ini",
		conf: "ini",
		html: "xml",
		htm: "xml",
		xml: "xml",
		svg: "xml",
		css: "css",
		scss: "scss",
		less: "less",
		md: "markdown",
		markdown: "markdown",
		diff: "diff",
		patch: "diff",
		lua: "lua",
		pl: "perl",
		r: "r",
		graphql: "graphql",
		gql: "graphql"
	};

	var HLJS_CLASS_RE = /^(?:hljs-[a-z0-9_-]+(?:\s+hljs-[a-z0-9_-]+)*|subst)$/i;

	/**
	 * 要素が持つ CSS クラス名一覧を配列で返す。
	 *
	 * @param {Element} el 対象要素
	 * @returns {string[]} クラス名配列
	 */
	function getClasses(el) {
		if (!el || typeof el.getAttribute !== "function") {
			return [];
		}
		var cls = el.getAttribute("class") || "";
		return String(cls).split(/\s+/).filter(Boolean);
	}

	/**
	 * 要素が指定 CSS クラスを保持するか判定する。
	 *
	 * @param {Element} el 対象要素
	 * @param {string} className 判定するクラス名
	 * @returns {boolean} 保持していれば true
	 */
	function hasClass(el, className) {
		var classes = getClasses(el);
		for (var i = 0; i < classes.length; i++) {
			if (classes[i] === className) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 要素に未付与の CSS クラスを追加する。
	 *
	 * @param {Element} el 対象要素
	 * @param {string} className 追加するクラス名
	 */
	function addClass(el, className) {
		if (!el || typeof el.setAttribute !== "function" || !className) {
			return;
		}
		var classes = getClasses(el);
		for (var i = 0; i < classes.length; i++) {
			if (classes[i] === className) {
				return;
			}
		}
		classes.push(className);
		el.setAttribute("class", classes.join(" "));
	}

	/**
	 * 要素から指定 CSS クラスを除去する。
	 *
	 * @param {Element} el 対象要素
	 * @param {string} className 除去するクラス名
	 */
	function removeClass(el, className) {
		if (!el || typeof el.setAttribute !== "function" || !className) {
			return;
		}
		var classes = getClasses(el);
		var next = [];
		for (var i = 0; i < classes.length; i++) {
			if (classes[i] !== className) {
				next.push(classes[i]);
			}
		}
		el.setAttribute("class", next.join(" "));
	}

	/**
	 * 要素のタグ名を小文字で返す。
	 *
	 * @param {Element} el 対象要素
	 * @returns {string} 小文字のタグ名
	 */
	function tagName(el) {
		if (!el || !el.tagName) {
			return "";
		}
		return String(el.tagName).toLowerCase();
	}

	/**
	 * 祖先要素を最大 maxDepth 階層まで遡り、条件を満たす最初の要素を返す。
	 *
	 * @param {Node} node 起点ノード
	 * @param {Function} predicate 判定関数
	 * @param {number} [maxDepth=64] 最大探索階層
	 * @returns {Node|null} 一致した祖先ノード
	 */
	function findAncestor(node, predicate, maxDepth) {
		var cur = node ? node.parentNode : null;
		var depth = 0;
		var limit = typeof maxDepth === "number" ? maxDepth : 64;
		while (cur && depth < limit) {
			if (predicate(cur)) {
				return cur;
			}
			cur = cur.parentNode;
			depth++;
		}
		return null;
	}

	/**
	 * スクリプトタグの data-code-theme 属性から表示テーマ（"dark" | "light"）を解決する。
	 *
	 * @returns {string} "dark" または "light"
	 */
	function resolveTheme() {
		if (typeof document === "undefined") {
			return "light";
		}
		var script = document.currentScript ||
			(typeof document.querySelector === "function" ? document.querySelector("script[data-code-theme]") : null);
		var attr = script && typeof script.getAttribute === "function" ? script.getAttribute("data-code-theme") : "";
		return attr === "dark" ? "dark" : "light";
	}

	/**
	 * 遅延ローダーの内部状態を初期化する（単体テスト用）。
	 */
	function resetLoaderState() {
		state.loading = false;
		state.failed = false;
		state.waiters.length = 0;
	}

	/**
	 * highlight.min.js を仮想ホストから初回 1 回だけ遅延ロードし、完了後にコールバックを実行する。
	 *
	 * @param {Function} done 読み込み完了時に呼ばれるコールバック
	 */
	function loadHighlightJs(done) {
		if (typeof window !== "undefined" && window.hljs && typeof window.hljs.highlight === "function") {
			done();
			return;
		}
		if (state.failed) {
			return;
		}
		state.waiters.push(done);
		if (state.loading) {
			return;
		}

		state.loading = true;
		var s = document.createElement("script");
		s.src = HIGHLIGHT_JS_URL;
		s.onload = function () {
			state.loading = false;
			state.waiters.splice(0).forEach(function (w) {
				w();
			});
		};
		s.onerror = function () {
			state.loading = false;
			state.failed = true;
			state.waiters.splice(0);
			if (typeof console !== "undefined" && typeof console.warn === "function") {
				console.warn("ttrss-android: failed to load highlight.js from " + HIGHLIGHT_JS_URL);
			}
		};
		if (document.head && typeof document.head.appendChild === "function") {
			document.head.appendChild(s);
		}
	}

	/**
	 * 言語指定文字列を highlight.js の言語名へ正規化する。
	 *
	 * @param {string} raw 生の言語文字列
	 * @returns {string} 正規化後の言語名
	 */
	function normalizeCodeLang(raw) {
		if (!raw) {
			return "";
		}
		var s = String(raw).replace(/^\s+|\s+$/g, "").toLowerCase();
		if (!s) {
			return "";
		}

		// lang:filename 形式は言語部のみを取り出す
		var colonIdx = s.indexOf(":");
		if (colonIdx !== -1 && s.indexOf("brush:") !== 0) {
			s = s.slice(0, colonIdx).replace(/^\s+|\s+$/g, "");
		}

		s = s
			.replace(/^brush:\s*/, "")
			.replace(/^language-/, "")
			.replace(/^lang-/, "")
			.replace(/^highlight-source-/, "")
			.replace(/^highlight-text-/, "");

		// Zenn 等の diff-ts 形式は diff として正規化する
		if (s.indexOf("diff-") === 0 && s.length > 5) {
			return "diff";
		}

		if (Object.prototype.hasOwnProperty.call(LANG_ALIASES, s)) {
			return LANG_ALIASES[s];
		}
		if (/^[a-z0-9_+#.-]{1,32}$/.test(s)) {
			return s;
		}
		return "";
	}

	/**
	 * ファイル名やタイトル文字列の拡張子から言語名を推定する。
	 *
	 * @param {string} filename ファイル名文字列
	 * @returns {string} 推定された言語名
	 */
	function inferLangFromFilename(filename) {
		if (!filename) {
			return "";
		}
		var cleaned = String(filename).replace(/^\s+|\s+$/g, "");
		if (!cleaned) {
			return "";
		}

		// GitHub リンクタイトルの "owner/repo - path/to/file.ts" や行番号表記を除去
		var dashIdx = cleaned.lastIndexOf(" - ");
		if (dashIdx !== -1) {
			cleaned = cleaned.slice(dashIdx + 3);
		}
		cleaned = cleaned.replace(/[?#].*$/, "").replace(/\s+\(L\d+.*$/, "");

		var slashIdx = Math.max(cleaned.lastIndexOf("/"), cleaned.lastIndexOf("\\"));
		var base = slashIdx !== -1 ? cleaned.slice(slashIdx + 1) : cleaned;
		var lowerBase = base.toLowerCase();

		if (lowerBase === "makefile" || lowerBase === "gnumakefile") {
			return "makefile";
		}
		if (lowerBase === "dockerfile" || lowerBase.indexOf("dockerfile.") === 0) {
			return "dockerfile";
		}

		var dotIdx = lowerBase.lastIndexOf(".");
		if (dotIdx <= 0 || dotIdx === lowerBase.length - 1) {
			return "";
		}
		var ext = lowerBase.slice(dotIdx + 1);
		if (Object.prototype.hasOwnProperty.call(EXT_LANG_MAP, ext)) {
			return EXT_LANG_MAP[ext];
		}
		return "";
	}

	/**
	 * 正規化済み言語名をヘッダー表示用ラベル文字列へ変換する。
	 *
	 * @param {string} lang 正規化済み言語名
	 * @returns {string} 表示用ラベル
	 */
	function formatCodeLangLabel(lang) {
		if (!lang) {
			return "";
		}
		var key = String(lang).toLowerCase();
		if (Object.prototype.hasOwnProperty.call(LANG_LABELS, key)) {
			return LANG_LABELS[key];
		}
		return key.charAt(0).toUpperCase() + key.slice(1);
	}

	/**
	 * 要素の class 属性から言語ヒントを抽出する。
	 *
	 * @param {Element} el 対象要素
	 * @returns {string} 抽出された言語名
	 */
	function extractLangFromClassList(el) {
		var classes = getClasses(el);
		for (var i = 0; i < classes.length; i++) {
			var c = classes[i].toLowerCase();
			if (c.indexOf("language-") === 0 && c.length > 9) {
				return normalizeCodeLang(c);
			}
			if (c.indexOf("lang-") === 0 && c.length > 5) {
				return normalizeCodeLang(c);
			}
			if (c.indexOf("highlight-source-") === 0 && c.length > 17) {
				return normalizeCodeLang(c);
			}
			if (c.indexOf("highlight-text-") === 0 && c.length > 15) {
				return normalizeCodeLang(c);
			}
		}
		return "";
	}

	function isExcludedClass(el) {
		return hasClass(el, "fm-code-block")
			|| hasClass(el, "fm-mermaid")
			|| hasClass(el, "fm-math")
			|| hasClass(el, "fm-math-display")
			|| hasClass(el, "fm-math-inline")
			|| hasClass(el, "fm-mathjax")
			|| hasClass(el, "fm-zenn-github");
	}

	function isSpecialLanguageEl(el) {
		return hasClass(el, "language-mermaid")
			|| hasClass(el, "language-math")
			|| hasClass(el, "language-math-inline");
	}

	function findDirectCodeElement(pre) {
		var codes = pre && typeof pre.querySelectorAll === "function" ? pre.querySelectorAll("code") : [];
		if (codes.length === 1) {
			return codes[0];
		}
		return null;
	}

	function isExcludedDataLang(dataLang) {
		var dl = String(dataLang || "").replace(/^\s+|\s+$/g, "").toLowerCase();
		return dl === "math" || dl.indexOf("math:") === 0 || dl === "mermaid" || dl.indexOf("mermaid:") === 0;
	}

	/**
	 * 該当 pre 要素を統一整形の対象外とするべきか判定する。
	 *
	 * @param {Element} pre 判定対象 pre 要素
	 * @returns {boolean} 除外対象なら true
	 */
	function shouldSkipPre(pre) {
		if (!pre || !pre.parentNode) {
			return true;
		}
		if (pre.dataset && pre.dataset.fmCodeAttached === "1") {
			return true;
		}

		if (findAncestor(pre, function (anc) {
			if (isExcludedClass(anc)) {
				return true;
			}
			if (hasClass(anc, "code-frame") && typeof anc.getAttribute === "function") {
				if (isExcludedDataLang(anc.getAttribute("data-lang"))) {
					return true;
				}
			}
			return false;
		})) {
			return true;
		}

		if (isSpecialLanguageEl(pre)) {
			return true;
		}
		var codes = typeof pre.querySelectorAll === "function" ? pre.querySelectorAll("code") : [];
		for (var i = 0; i < codes.length; i++) {
			if (isSpecialLanguageEl(codes[i])) {
				return true;
			}
		}
		return false;
	}

	/**
	 * button 要素（Shiki 等の埋め込みコピーボタン）を除外し、br を改行として生コードテキストを抽出する。
	 *
	 * @param {Node} node 抽出起点ノード
	 * @returns {string} 抽出された生テキスト
	 */
	function extractRawTextExcludingButtons(node) {
		if (!node) {
			return "";
		}
		if (node.nodeType === 3) {
			return String(node.nodeValue || "");
		}
		if (node.nodeType === 1 && tagName(node) === "button") {
			return "";
		}
		if (node.nodeType === 1 && tagName(node) === "br") {
			return "\n";
		}
		if (node.childNodes && node.childNodes.length > 0) {
			var buf = "";
			for (var i = 0; i < node.childNodes.length; i++) {
				buf += extractRawTextExcludingButtons(node.childNodes[i]);
			}
			return buf;
		}
		if (typeof node.children !== "undefined" && node.children.length > 0) {
			var hasButton = false;
			for (var j = 0; j < node.children.length; j++) {
				if (tagName(node.children[j]) === "button") {
					hasButton = true;
					break;
				}
			}
			if (hasButton) {
				var childBuf = "";
				for (var k = 0; k < node.children.length; k++) {
					if (tagName(node.children[k]) === "button") {
						continue;
					}
					childBuf += extractRawTextExcludingButtons(node.children[k]);
				}
				return childBuf;
			}
		}
		return String(node.textContent || "");
	}

	function normalizeCodeNewlines(raw) {
		var s = String(raw || "").replace(/\r\n/g, "\n").replace(/\r/g, "\n");
		if (s.length > 0 && s.charAt(s.length - 1) === "\n") {
			s = s.slice(0, -1);
		}
		return s;
	}

	function hasSinglePre(container) {
		if (!container || typeof container.querySelectorAll !== "function") {
			return false;
		}
		var pres = container.querySelectorAll("pre");
		return pres.length === 1;
	}

	function parseQiitaDataLang(raw) {
		var result = { lang: "", filename: "" };
		if (!raw) {
			return result;
		}
		var s = String(raw).replace(/^\s+|\s+$/g, "");
		if (!s) {
			return result;
		}
		var colonIdx = s.indexOf(":");
		if (colonIdx !== -1) {
			result.lang = normalizeCodeLang(s.slice(0, colonIdx));
			result.filename = s.slice(colonIdx + 1).replace(/^\s+|\s+$/g, "");
		} else {
			result.lang = normalizeCodeLang(s);
		}
		return result;
	}

	/**
	 * pre 要素および周辺コンテナからコード本文・ファイル名・言語ヒント・置換対象要素を抽出する。
	 *
	 * @param {Element} pre 対象 pre 要素
	 * @returns {Object|null} コードブロック情報。空白のみの場合は null
	 */
	function extractCodeBlockInfo(pre) {
		var codeEl = findDirectCodeElement(pre);
		var rawSource = codeEl ? codeEl : pre;
		var rawText = normalizeCodeNewlines(extractRawTextExcludingButtons(rawSource));
		if (!rawText || !/\S/.test(rawText)) {
			return null;
		}

		var filename = "";
		var langHint = "";
		var replaceTarget = pre;

		// 1. 要素クラスからの言語ヒント抽出
		if (codeEl) {
			langHint = extractLangFromClassList(codeEl);
		}
		if (!langHint) {
			langHint = extractLangFromClassList(pre);
		}

		// 2. Qiita の div.code-frame 検出
		var codeFrame = findAncestor(pre, function (anc) {
			return tagName(anc) === "div" && hasClass(anc, "code-frame");
		}, 3);
		if (codeFrame && hasSinglePre(codeFrame)) {
			replaceTarget = codeFrame;
			var dataLang = typeof codeFrame.getAttribute === "function" ? codeFrame.getAttribute("data-lang") : "";
			if (dataLang) {
				var parsed = parseQiitaDataLang(dataLang);
				if (!langHint && parsed.lang) {
					langHint = parsed.lang;
				}
				if (!filename && parsed.filename) {
					filename = parsed.filename;
				}
			}
			var codeLangEl = typeof codeFrame.querySelector === "function" ? codeFrame.querySelector(".code-lang") : null;
			if (codeLangEl) {
				var codeLangText = String(codeLangEl.textContent || "").replace(/^\s+|\s+$/g, "");
				if (codeLangText) {
					var normLabel = normalizeCodeLang(codeLangText);
					var looksLikeFile = codeLangText.indexOf(".") !== -1 || codeLangText.indexOf("/") !== -1;
					if (looksLikeFile || !normLabel) {
						if (!filename) {
							filename = codeLangText;
						}
					} else if (!langHint) {
						langHint = normLabel;
					}
				}
			}
		}

		// 3. Zenn / Shiki の div.code-block-container 検出
		var zennContainer = findAncestor(pre, function (anc) {
			return tagName(anc) === "div" && hasClass(anc, "code-block-container");
		}, 3);
		if (zennContainer && hasSinglePre(zennContainer)) {
			replaceTarget = zennContainer;
			var fnEl = typeof zennContainer.querySelector === "function" ? zennContainer.querySelector(".code-block-filename") : null;
			if (fnEl) {
				var fnText = String(fnEl.textContent || "").replace(/^\s+|\s+$/g, "");
				if (fnText && !filename) {
					filename = fnText;
				}
			}
		}

		// 4. GitHub README の div.highlight 検出
		var ghHighlight = findAncestor(pre, function (anc) {
			return tagName(anc) === "div" && hasClass(anc, "highlight");
		}, 2);
		if (ghHighlight) {
			var ghLang = extractLangFromClassList(ghHighlight);
			if (!langHint && ghLang) {
				langHint = ghLang;
			}
			if (replaceTarget === pre && ghLang && hasSinglePre(ghHighlight)) {
				replaceTarget = ghHighlight;
			}
		}

		// 5. ファイル名拡張子からの言語補完
		if (!langHint && filename) {
			langHint = inferLangFromFilename(filename);
		}

		return {
			pre: pre,
			codeEl: codeEl,
			replaceTarget: replaceTarget,
			rawText: rawText,
			filename: filename,
			langHint: langHint
		};
	}

	function createSvgElement(tag, attrs) {
		var el = typeof document.createElementNS === "function"
			? document.createElementNS("http://www.w3.org/2000/svg", tag)
			: document.createElement(tag);
		if (attrs) {
			var keys = Object.keys(attrs);
			for (var i = 0; i < keys.length; i++) {
				el.setAttribute(keys[i], attrs[keys[i]]);
			}
		}
		return el;
	}

	function createCopyIconSvg() {
		var svg = createSvgElement("svg", {
			viewBox: "0 0 16 16",
			width: "14",
			height: "14",
			fill: "none",
			stroke: "currentColor",
			"stroke-width": "1.5",
			"stroke-linecap": "round",
			"stroke-linejoin": "round",
			"aria-hidden": "true"
		});
		svg.appendChild(createSvgElement("rect", {
			x: "5",
			y: "5",
			width: "8",
			height: "8",
			rx: "1.5"
		}));
		svg.appendChild(createSvgElement("path", {
			d: "M11 5V3.5A1.5 1.5 0 0 0 9.5 2h-6A1.5 1.5 0 0 0 2 3.5v6A1.5 1.5 0 0 0 3.5 11H5"
		}));
		return svg;
	}

	function copyTextFallback(text) {
		try {
			if (typeof document === "undefined" || !document.body
				|| typeof document.createElement !== "function"
				|| typeof document.execCommand !== "function") {
				return false;
			}
			var ta = document.createElement("textarea");
			ta.value = text;
			if (ta.style) {
				ta.style.position = "fixed";
				ta.style.opacity = "0";
				ta.style.top = "-9999px";
				ta.style.left = "-9999px";
			}
			if (typeof ta.setAttribute === "function") {
				ta.setAttribute("readonly", "readonly");
			}
			document.body.appendChild(ta);
			if (typeof ta.select === "function") {
				ta.select();
			}
			var ok = document.execCommand("copy");
			if (ta.parentNode && typeof ta.parentNode.removeChild === "function") {
				ta.parentNode.removeChild(ta);
			}
			return !!ok;
		} catch (e) {
			return false;
		}
	}

	/**
	 * Android ブリッジ → Clipboard API → execCommand の順でテキストをクリップボードへコピーする。
	 *
	 * @param {string} text コピー対象テキスト
	 * @returns {Promise<boolean>} 成功時 true
	 */
	function copyTextToClipboard(text) {
		var bridge = typeof window !== "undefined" ? window.TtrssMermaidBridge : null;
		if (bridge && typeof bridge.copyCodeText === "function") {
			try {
				if (bridge.copyCodeText(text) === true) {
					return Promise.resolve(true);
				}
			} catch (e) {
				// ブリッジ呼び出し失敗時は標準 API へフォールバックする
			}
		}

		if (typeof navigator !== "undefined" && navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
			try {
				return navigator.clipboard.writeText(text).then(function () {
					return true;
				}, function () {
					return copyTextFallback(text);
				});
			} catch (e) {
				return Promise.resolve(copyTextFallback(text));
			}
		}
		return Promise.resolve(copyTextFallback(text));
	}

	/**
	 * 横スクロール可能なコードブロック上のタッチ操作時に、親 ViewPager2 による記事切り替えスワイプを抑止する。
	 *
	 * @param {Element} pre .fm-code-pre 要素
	 */
	function attachHorizontalScrollGuard(pre) {
		var bridge = typeof window !== "undefined" ? window.TtrssMermaidBridge : null;
		if (!bridge || typeof bridge.setHorizontalScrollLocked !== "function") {
			return;
		}
		if (!pre || typeof pre.addEventListener !== "function") {
			return;
		}
		if (pre.dataset && pre.dataset.fmCodeScrollAttached === "1") {
			return;
		}
		if (pre.dataset) {
			pre.dataset.fmCodeScrollAttached = "1";
		}

		pre.addEventListener("touchstart", function () {
			if (pre.scrollWidth > pre.clientWidth + 1) {
				bridge.setHorizontalScrollLocked(true);
			}
		}, { passive: true });

		var unlock = function () {
			bridge.setHorizontalScrollLocked(false);
		};
		pre.addEventListener("touchend", unlock, { passive: true });
		pre.addEventListener("touchcancel", unlock, { passive: true });
	}

	function buildCodeBlockElement(info, theme) {
		var wrapper = document.createElement("div");
		wrapper.className = "fm-code-block fm-code-theme-" + theme;
		if (!wrapper.dataset) {
			wrapper.dataset = {};
		}
		wrapper.dataset.fmCodeAttached = "1";

		var header = document.createElement("div");
		header.className = "fm-code-header";

		var meta = document.createElement("div");
		meta.className = "fm-code-meta";

		if (info.filename) {
			var fnSpan = document.createElement("span");
			fnSpan.className = "fm-code-filename";
			fnSpan.textContent = info.filename;
			meta.appendChild(fnSpan);
		}

		var langSpan = document.createElement("span");
		langSpan.className = "fm-code-lang";
		langSpan.textContent = info.langHint ? formatCodeLangLabel(info.langHint) : "";
		meta.appendChild(langSpan);
		header.appendChild(meta);

		var copyBtn = document.createElement("button");
		copyBtn.setAttribute("type", "button");
		copyBtn.className = "fm-code-copy";
		copyBtn.setAttribute("aria-label", "コードをコピー");

		var copyIcon = document.createElement("span");
		copyIcon.className = "fm-code-copy-icon";
		copyIcon.setAttribute("aria-hidden", "true");
		copyIcon.appendChild(createCopyIconSvg());
		copyBtn.appendChild(copyIcon);

		var copyLabel = document.createElement("span");
		copyLabel.className = "fm-code-copy-label";
		copyLabel.textContent = "Copy";
		copyBtn.appendChild(copyLabel);

		var resetTimer = null;
		if (typeof copyBtn.addEventListener === "function") {
			copyBtn.addEventListener("click", function () {
				copyTextToClipboard(info.rawText).then(function (ok) {
					if (resetTimer) {
						clearTimeout(resetTimer);
						resetTimer = null;
					}
					if (ok) {
						addClass(copyBtn, "fm-code-copy--copied");
						removeClass(copyBtn, "fm-code-copy--failed");
						copyLabel.textContent = "Copied!";
					} else {
						removeClass(copyBtn, "fm-code-copy--copied");
						addClass(copyBtn, "fm-code-copy--failed");
						copyLabel.textContent = "Failed";
					}
					resetTimer = setTimeout(function () {
						removeClass(copyBtn, "fm-code-copy--copied");
						removeClass(copyBtn, "fm-code-copy--failed");
						copyLabel.textContent = "Copy";
						resetTimer = null;
					}, 1800);
				});
			});
		}

		header.appendChild(copyBtn);
		wrapper.appendChild(header);

		var body = document.createElement("div");
		body.className = "fm-code-body";

		var pre = document.createElement("pre");
		pre.className = "fm-code-pre";
		if (!pre.dataset) {
			pre.dataset = {};
		}
		pre.dataset.fmCodeAttached = "1";
		attachHorizontalScrollGuard(pre);

		var linesDiv = document.createElement("div");
		linesDiv.className = "fm-code-lines";
		linesDiv.setAttribute("aria-hidden", "true");
		var lines = info.rawText.split("\n");
		for (var i = 0; i < lines.length; i++) {
			var lineSpan = document.createElement("span");
			lineSpan.textContent = String(i + 1);
			linesDiv.appendChild(lineSpan);
		}
		pre.appendChild(linesDiv);

		var code = document.createElement("code");
		code.className = "fm-code-code hljs" + (info.langHint ? " language-" + info.langHint : "");
		if (!code.dataset) {
			code.dataset = {};
		}
		code.dataset.fmCodeAttached = "1";
		code.textContent = info.rawText;
		pre.appendChild(code);

		body.appendChild(pre);
		wrapper.appendChild(body);

		return {
			wrapper: wrapper,
			codeEl: code,
			langLabelEl: langSpan
		};
	}

	function decodeHtmlEntities(text) {
		return String(text || "")
			.replace(/&lt;/g, "<")
			.replace(/&gt;/g, ">")
			.replace(/&quot;/g, "\"")
			.replace(/&#x27;|&#0*39;/gi, "'")
			.replace(/&#x([0-9a-f]+);/gi, function (_, hex) {
				var cp = parseInt(hex, 16);
				return (isFinite(cp) && cp >= 0 && cp <= 0x10ffff) ? String.fromCodePoint(cp) : "";
			})
			.replace(/&#(\d+);/g, function (_, dec) {
				var cp = parseInt(dec, 10);
				return (isFinite(cp) && cp >= 0 && cp <= 0x10ffff) ? String.fromCodePoint(cp) : "";
			})
			.replace(/&amp;/g, "&");
	}

	function clearElementChildren(el) {
		if (!el) {
			return;
		}
		if (el.childNodes && typeof el.removeChild === "function") {
			while (el.childNodes.length > 0) {
				el.removeChild(el.childNodes[el.childNodes.length - 1]);
			}
		}
		el.textContent = "";
	}

	function appendTextNode(parent, value) {
		if (!value) {
			return;
		}
		if (typeof document !== "undefined" && typeof document.createTextNode === "function") {
			parent.appendChild(document.createTextNode(value));
		} else {
			parent.textContent = String(parent.textContent || "") + value;
		}
	}

	function renderHljsHtmlWithDomParser(codeEl, htmlText) {
		var parser = new DOMParser();
		var parsed = parser.parseFromString("<div>" + htmlText + "</div>", "text/html");
		var root = parsed && parsed.body ? parsed.body.firstChild : null;
		if (!root) {
			return false;
		}

		clearElementChildren(codeEl);

		function copySafe(srcNode, dstParent) {
			if (!srcNode || !srcNode.childNodes) {
				return;
			}
			for (var i = 0; i < srcNode.childNodes.length; i++) {
				var child = srcNode.childNodes[i];
				if (child.nodeType === 3) {
					appendTextNode(dstParent, String(child.nodeValue || ""));
				} else if (child.nodeType === 1) {
					var tag = tagName(child);
					if (tag === "span") {
						var cls = String(child.getAttribute("class") || "").replace(/^\s+|\s+$/g, "");
						if (cls && HLJS_CLASS_RE.test(cls)) {
							var span = document.createElement("span");
							span.setAttribute("class", cls);
							copySafe(child, span);
							dstParent.appendChild(span);
						} else {
							copySafe(child, dstParent);
						}
					} else if (tag === "script" || tag === "style") {
						// 危険要素は中身ごと破棄する
					} else {
						copySafe(child, dstParent);
					}
				}
			}
		}

		copySafe(root, codeEl);
		return true;
	}

	/**
	 * DOMParser 非対応環境向けのトークナイザベース二重防御サニタイズ。
	 *
	 * @param {Element} codeEl 描画先の code 要素
	 * @param {string} htmlText highlight.js 出力 HTML
	 * @returns {boolean} 成功時 true
	 */
	function renderHljsHtmlWithTokenizer(codeEl, htmlText) {
		var sanitized = String(htmlText || "")
			.replace(/<\s*(script|style)\b[\s\S]*?<\s*\/\s*\1\s*>/gi, "");

		clearElementChildren(codeEl);
		var stack = [codeEl];
		var tokenRe = /<(\/?)([a-zA-Z0-9-]+)([^>]*)>|([^<]+)/g;
		var match;
		while ((match = tokenRe.exec(sanitized)) !== null) {
			if (match[4] !== undefined) {
				appendTextNode(stack[stack.length - 1], decodeHtmlEntities(match[4]));
				continue;
			}
			var isClose = match[1] === "/";
			var tag = String(match[2] || "").toLowerCase();
			var attrText = String(match[3] || "");

			if (tag !== "span") {
				continue;
			}
			if (isClose) {
				if (stack.length > 1) {
					stack.pop();
				}
				continue;
			}
			var clsMatch = attrText.match(/\bclass\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))/i);
			var cls = clsMatch ? String(clsMatch[1] || clsMatch[2] || clsMatch[3] || "").replace(/^\s+|\s+$/g, "") : "";
			if (cls && HLJS_CLASS_RE.test(cls)) {
				var span = document.createElement("span");
				span.setAttribute("class", cls);
				stack[stack.length - 1].appendChild(span);
				stack.push(span);
			}
		}
		return true;
	}

	/**
	 * highlight.js 出力 HTML をテキストノードと許可された span クラスのみへ安全に DOM 再構築する。
	 *
	 * @param {Element} codeEl 描画先の code 要素
	 * @param {string} htmlText highlight.js 出力 HTML
	 * @returns {boolean} 成功時 true
	 */
	function renderHljsHtmlSafely(codeEl, htmlText) {
		if (typeof DOMParser === "function") {
			try {
				if (renderHljsHtmlWithDomParser(codeEl, htmlText)) {
					return true;
				}
			} catch (e) {
				// トークナイザフォールバックへ移行する
			}
		}
		return renderHljsHtmlWithTokenizer(codeEl, htmlText);
	}

	function isCodeTooLargeToHighlight(rawText) {
		if (rawText.length > MAX_HIGHLIGHT_BYTES) {
			return true;
		}
		var lines = rawText.split("\n");
		return lines.length > MAX_HIGHLIGHT_LINES;
	}

	function applyHljsToCodeElement(codeEl, rawText, langHint, langLabelEl) {
		if (!codeEl || typeof window === "undefined" || !window.hljs) {
			return;
		}
		if (isCodeTooLargeToHighlight(rawText)) {
			return;
		}
		if (langHint === "plaintext") {
			if (langLabelEl && !langLabelEl.textContent) {
				langLabelEl.textContent = "Text";
			}
			return;
		}

		try {
			var result = null;
			if (langHint && typeof window.hljs.getLanguage === "function" && window.hljs.getLanguage(langHint)) {
				result = window.hljs.highlight(rawText, { language: langHint, ignoreIllegals: true });
				if (langLabelEl) {
					langLabelEl.textContent = formatCodeLangLabel(langHint);
				}
			} else if (typeof window.hljs.highlightAuto === "function") {
				result = window.hljs.highlightAuto(rawText);
				if (result && result.language && typeof result.relevance === "number" && result.relevance >= 2) {
					addClass(codeEl, "language-" + result.language);
					if (langLabelEl && !langLabelEl.textContent) {
						langLabelEl.textContent = formatCodeLangLabel(result.language);
					}
				} else if (langLabelEl && !langLabelEl.textContent) {
					langLabelEl.textContent = "Text";
				}
			}
			if (result && typeof result.value === "string") {
				renderHljsHtmlSafely(codeEl, result.value);
			}
		} catch (err) {
			if (typeof console !== "undefined" && typeof console.warn === "function") {
				console.warn("ttrss-android: highlight.js failed, keeping plain code block", err);
			}
		}
	}

	function attachZennGithubHighlight(root, theme, pendingJobs) {
		var containers = root && typeof root.querySelectorAll === "function"
			? root.querySelectorAll(".fm-zenn-github")
			: [];
		for (var i = 0; i < containers.length; i++) {
			var container = containers[i];
			removeClass(container, "fm-code-theme-light");
			removeClass(container, "fm-code-theme-dark");
			addClass(container, "fm-code-theme-" + theme);

			var codeEl = typeof container.querySelector === "function"
				? container.querySelector(".fm-zenn-github-code")
				: null;
			if (!codeEl) {
				continue;
			}
			if (!codeEl.dataset) {
				codeEl.dataset = {};
			}
			if (codeEl.dataset.fmCodeAttached === "1") {
				continue;
			}
			codeEl.dataset.fmCodeAttached = "1";

			var rawText = normalizeCodeNewlines(codeEl.textContent || "");
			if (!rawText || !/\S/.test(rawText) || isCodeTooLargeToHighlight(rawText)) {
				continue;
			}
			var titleEl = typeof container.querySelector === "function"
				? container.querySelector(".fm-zenn-github-title")
				: null;
			var titleText = titleEl ? String(titleEl.textContent || "") : "";
			var langHint = inferLangFromFilename(titleText);

			addClass(codeEl, "hljs");
			pendingJobs.push({
				codeEl: codeEl,
				rawText: rawText,
				langHint: langHint,
				langLabelEl: null
			});
		}
	}

	function attachInlineCode(root, theme) {
		var codes = root && typeof root.querySelectorAll === "function"
			? root.querySelectorAll("code")
			: [];
		for (var i = 0; i < codes.length; i++) {
			var code = codes[i];
			if (hasClass(code, "fm-inline-code")
				|| hasClass(code, "fm-code-code")
				|| hasClass(code, "fm-zenn-github-code")
				|| isSpecialLanguageEl(code)) {
				continue;
			}
			var inExcluded = findAncestor(code, function (anc) {
				return tagName(anc) === "pre" || isExcludedClass(anc);
			});
			if (inExcluded) {
				continue;
			}

			addClass(code, "fm-inline-code");
			removeClass(code, "fm-code-theme-light");
			removeClass(code, "fm-code-theme-dark");
			addClass(code, "fm-code-theme-" + theme);
		}
	}

	/**
	 * 指定ルート配下のコードブロック・Zenn GitHub 埋め込み・インラインコードを統一整形および遅延ハイライトする。
	 *
	 * @param {Document|Element} root 走査対象ルート
	 * @param {string} [theme] 表示テーマ ("dark" | "light")。省略時は script 属性から解決
	 */
	function renderCodeBlocks(root, theme) {
		var targetRoot = root || (typeof document !== "undefined" ? document : null);
		if (!targetRoot || typeof targetRoot.querySelectorAll !== "function") {
			return;
		}

		var resolvedTheme = (theme === "dark" || theme === "light") ? theme : resolveTheme();
		var pendingJobs = [];

		// 1. 既存の Zenn GitHub コード埋め込み（DOM 構造を維持したまま色付け）
		attachZennGithubHighlight(targetRoot, resolvedTheme, pendingJobs);

		// 2. 通常コードブロックの検出（置換でリストが変化しないよう事前スナップショット）
		var presNodeList = targetRoot.querySelectorAll("pre") || [];
		var pres = [];
		for (var i = 0; i < presNodeList.length; i++) {
			pres.push(presNodeList[i]);
		}

		var replacedTargets = [];
		for (var j = 0; j < pres.length; j++) {
			var pre = pres[j];
			if (shouldSkipPre(pre)) {
				continue;
			}

			var info = extractCodeBlockInfo(pre);
			if (!info || !info.replaceTarget || !info.replaceTarget.parentNode) {
				continue;
			}

			var alreadyReplaced = false;
			for (var r = 0; r < replacedTargets.length; r++) {
				if (replacedTargets[r] === info.replaceTarget) {
					alreadyReplaced = true;
					break;
				}
			}
			if (alreadyReplaced) {
				continue;
			}
			replacedTargets.push(info.replaceTarget);

			var built = buildCodeBlockElement(info, resolvedTheme);
			info.replaceTarget.parentNode.replaceChild(built.wrapper, info.replaceTarget);

			if (info.langHint !== "plaintext" && !isCodeTooLargeToHighlight(info.rawText)) {
				pendingJobs.push({
					codeEl: built.codeEl,
					rawText: info.rawText,
					langHint: info.langHint,
					langLabelEl: built.langLabelEl
				});
			} else if (info.langHint === "plaintext" && built.langLabelEl) {
				built.langLabelEl.textContent = "Text";
			}
		}

		// 3. インラインコード装飾
		attachInlineCode(targetRoot, resolvedTheme);

		// 4. 必要な場合のみ highlight.min.js を遅延ロードしてハイライト適用
		if (pendingJobs.length > 0) {
			loadHighlightJs(function () {
				for (var k = 0; k < pendingJobs.length; k++) {
					var job = pendingJobs[k];
					applyHljsToCodeElement(job.codeEl, job.rawText, job.langHint, job.langLabelEl);
				}
			});
		}
	}

	// 単体テスト向けのフックを公開する
	var testHost = typeof globalThis !== "undefined" ? globalThis : (typeof window !== "undefined" ? window : null);
	if (testHost) {
		testHost.__ttrssCodeBlockTest = {
			HIGHLIGHT_BASE_URL: HIGHLIGHT_BASE_URL,
			HIGHLIGHT_JS_URL: HIGHLIGHT_JS_URL,
			MAX_HIGHLIGHT_BYTES: MAX_HIGHLIGHT_BYTES,
			MAX_HIGHLIGHT_LINES: MAX_HIGHLIGHT_LINES,
			resolveTheme: resolveTheme,
			resetLoaderState: resetLoaderState,
			normalizeCodeLang: normalizeCodeLang,
			inferLangFromFilename: inferLangFromFilename,
			formatCodeLangLabel: formatCodeLangLabel,
			renderHljsHtmlSafely: renderHljsHtmlSafely,
			renderHljsHtmlWithTokenizer: renderHljsHtmlWithTokenizer,
			copyTextToClipboard: copyTextToClipboard,
			attachHorizontalScrollGuard: attachHorizontalScrollGuard,
			renderCodeBlocks: renderCodeBlocks
		};
	}

	// DOM 構築完了後に自動実行する
	if (typeof document !== "undefined") {
		if (document.readyState === "loading" && typeof document.addEventListener === "function") {
			document.addEventListener("DOMContentLoaded", function () {
				renderCodeBlocks(document, resolveTheme());
			});
		} else {
			renderCodeBlocks(document, resolveTheme());
		}
	}
})();
