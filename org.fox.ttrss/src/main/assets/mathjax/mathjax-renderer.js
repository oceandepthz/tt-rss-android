/**
 * Android WebView 向けの MathJax 3.2.2 遅延ロードおよび SVG 数式描画スクリプト。
 * 外部 CDN を一切使わず、仮想ホスト経由の APK 同梱アセットのみを読み込む。
 */
(function () {
	"use strict";

	var MATHJAX_BASE_URL = "https://appassets.androidplatform.net/assets/mathjax";
	var MATHJAX_JS_URL = MATHJAX_BASE_URL + "/tex-svg-full.js";
	var state = { loading: false, ready: false, failed: false, waiters: [] };

	/**
	 * 要素の class 属性文字列を安全に取得する。
	 *
	 * @param {Element} el 対象要素
	 * @returns {string} class 文字列
	 */
	function getClassString(el) {
		if (!el) {
			return "";
		}
		if (typeof el.getAttribute === "function") {
			var attr = el.getAttribute("class");
			if (attr !== null && typeof attr !== "undefined") {
				return String(attr);
			}
		}
		return el.className ? String(el.className) : "";
	}

	/**
	 * 要素が指定 CSS クラスを保持するか判定する。
	 *
	 * @param {Element} el 対象要素
	 * @param {string} className 判定するクラス名
	 * @returns {boolean} 保持していれば true
	 */
	function hasClass(el, className) {
		var cls = getClassString(el);
		if (!cls) {
			return false;
		}
		var parts = cls.split(/\s+/);
		for (var i = 0; i < parts.length; i++) {
			if (parts[i] === className) {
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
		if (!el || hasClass(el, className)) {
			return;
		}
		var cur = getClassString(el).replace(/^\s+|\s+$/g, "");
		var next = cur ? (cur + " " + className) : className;
		if (typeof el.setAttribute === "function") {
			el.setAttribute("class", next);
		} else {
			el.className = next;
		}
	}

	/**
	 * 要素のタグ名を小文字で返す。
	 *
	 * @param {Element} el 対象要素
	 * @returns {string} 小文字のタグ名
	 */
	function tagName(el) {
		return (el && el.tagName) ? String(el.tagName).toLowerCase() : "";
	}

	/**
	 * 3 階層以内の祖先要素から .fm-math コンテナを探す。
	 *
	 * @param {Element} code 起点となる code 要素
	 * @returns {Element|null} 見つかったコンテナ要素
	 */
	function findMathContainer(code) {
		var cur = code ? code.parentNode : null;
		var depth = 0;
		while (cur && depth < 3) {
			if (hasClass(cur, "fm-math")) {
				return cur;
			}
			cur = cur.parentNode;
			depth++;
		}
		return null;
	}

	/**
	 * セキュリティ・オフライン・描画設定済みの window.MathJax 設定オブジェクトを生成する。
	 *
	 * @returns {Object} MathJax 設定オブジェクト
	 */
	function buildMathJaxConfig() {
		return {
			loader: {
				paths: { mathjax: MATHJAX_BASE_URL },
				load: ["ui/safe"]
			},
			startup: {
				typeset: false,
				ready: function () {
					if (window.MathJax && window.MathJax.startup && typeof window.MathJax.startup.defaultReady === "function") {
						window.MathJax.startup.defaultReady();
					}
					if (window.MathJax && window.MathJax.startup && window.MathJax.startup.document && window.MathJax.startup.document.safe) {
						var safe = window.MathJax.startup.document.safe;
						if (safe.filterAttributes && typeof safe.filterAttributes.set === "function") {
							safe.filterAttributes.set("fontfamily", "filterFamily");
						}
						if (safe.filterMethods) {
							safe.filterMethods.filterFamily = function (_safe, family) {
								return String(family).split(/;/)[0];
							};
						}
					}
				}
			},
			tex: {
				packages: { "[-]": ["html", "color"], "[+]": ["colorv2"] },
				processEscapes: true,
				processEnvironments: false,
				processRefs: false
			},
			svg: {
				fontCache: "local",
				mtextInheritFont: true,
				merrorInheritFont: true
			},
			options: {
				enableMenu: false,
				enableAssistiveMml: false
			}
		};
	}

	/**
	 * MathJax SVG 用スタイルシート（#MJX-SVG-styles）を初回 1 回のみ document.head へ挿入する。
	 */
	function ensureMathJaxStylesheet() {
		if (typeof document === "undefined") {
			return;
		}
		if (document.getElementById && document.getElementById("MJX-SVG-styles")) {
			return;
		}
		if (!window.MathJax || typeof window.MathJax.svgStylesheet !== "function") {
			return;
		}
		var sheet = window.MathJax.svgStylesheet();
		if (sheet && document.head && typeof document.head.appendChild === "function") {
			document.head.appendChild(sheet);
		}
	}

	/**
	 * tex-svg-full.js を遅延ロードし、startup.promise 完了後に待機中コールバックを実行する。
	 *
	 * @param {Function} done 初期化完了時に呼ばれるコールバック
	 */
	function loadMathJax(done) {
		if (state.ready && window.MathJax && typeof window.MathJax.tex2svgPromise === "function") {
			ensureMathJaxStylesheet();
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
		if (!window.MathJax || typeof window.MathJax.tex2svgPromise !== "function") {
			window.MathJax = buildMathJaxConfig();
		}

		var s = document.createElement("script");
		s.src = MATHJAX_JS_URL;
		s.onload = function () {
			var startupPromise = (window.MathJax && window.MathJax.startup && window.MathJax.startup.promise)
				? window.MathJax.startup.promise
				: Promise.resolve();
			startupPromise.then(function () {
				state.loading = false;
				state.ready = true;
				ensureMathJaxStylesheet();
				state.waiters.splice(0).forEach(function (w) {
					w();
				});
			}).catch(function (err) {
				state.loading = false;
				state.failed = true;
				state.waiters.splice(0);
				console.warn("ttrss-android: failed to initialize MathJax", err);
			});
		};
		s.onerror = function () {
			state.loading = false;
			state.failed = true;
			state.waiters.splice(0);
			console.warn("ttrss-android: failed to load MathJax from " + MATHJAX_JS_URL);
		};
		document.head.appendChild(s);
	}

	/**
	 * ArticleImageWebViewSupport の svg { height: auto; } との干渉を防ぐため、
	 * MathJax が生成した <svg> の height 属性値を style.height へ明示転記する。
	 *
	 * @param {Element} mjxNode MathJax が返却した mjx-container ノード
	 */
	function preserveSvgHeight(mjxNode) {
		if (!mjxNode || typeof mjxNode.querySelector !== "function") {
			return;
		}
		var svg = mjxNode.querySelector("svg");
		if (!svg || typeof svg.getAttribute !== "function") {
			return;
		}
		var heightAttr = svg.getAttribute("height");
		if (!heightAttr || String(heightAttr).replace(/^\s+|\s+$/g, "") === "") {
			return;
		}
		if (!svg.style) {
			svg.style = {};
		}
		if (!svg.style.height) {
			svg.style.height = String(heightAttr);
		}
	}

	/**
	 * 横スクロール可能なブロック数式上でのタッチ操作時に、親 ViewPager2 による記事切り替えスワイプを抑止する。
	 *
	 * @param {Element} container .fm-math-display コンテナ要素
	 */
	function attachHorizontalScrollGuard(container) {
		var bridge = typeof window !== "undefined" ? window.TtrssMermaidBridge : null;
		if (!bridge || typeof bridge.setHorizontalScrollLocked !== "function") {
			return;
		}
		if (!container || typeof container.addEventListener !== "function") {
			return;
		}
		if (container.dataset && container.dataset.fmMathScrollAttached) {
			return;
		}
		if (container.dataset) {
			container.dataset.fmMathScrollAttached = "1";
		}

		container.addEventListener("touchstart", function () {
			if (container.scrollWidth > container.clientWidth + 1) {
				bridge.setHorizontalScrollLocked(true);
			}
		}, { passive: true });

		var unlock = function () {
			bridge.setHorizontalScrollLocked(false);
		};
		container.addEventListener("touchend", unlock, { passive: true });
		container.addEventListener("touchcancel", unlock, { passive: true });
	}

	/**
	 * 指定ルート配下の code.language-math / code.language-math-inline を MathJax SVG へ変換する。
	 *
	 * @param {Document|Element} root 走査対象ルート
	 */
	function renderMathBlocks(root) {
		var targetRoot = root || (typeof document !== "undefined" ? document : null);
		if (!targetRoot || typeof targetRoot.querySelectorAll !== "function") {
			return;
		}

		var codes = targetRoot.querySelectorAll("code.language-math, code.language-math-inline") || [];
		if (codes.length === 0) {
			return;
		}

		var codeList = [];
		for (var i = 0; i < codes.length; i++) {
			codeList.push(codes[i]);
		}

		for (var j = 0; j < codeList.length; j++) {
			(function (code) {
				if (!code.dataset) {
					code.dataset = {};
				}
				if (code.dataset.fmMathAttached) {
					return;
				}
				code.dataset.fmMathAttached = "1";
				var source = String(code.textContent || "").replace(/^\s+|\s+$/g, "");
				if (source === "") {
					return;
				}
				var isDisplay = hasClass(code, "language-math") && !hasClass(code, "language-math-inline");

				loadMathJax(function () {
					if (!window.MathJax || typeof window.MathJax.tex2svgPromise !== "function") {
						return;
					}
					var opts = { display: isDisplay };
					if (typeof window.MathJax.getMetricsFor === "function") {
						try {
							var metrics = window.MathJax.getMetricsFor(code.parentNode || targetRoot, isDisplay);
							if (metrics && typeof metrics === "object") {
								for (var key in metrics) {
									if (Object.prototype.hasOwnProperty.call(metrics, key)) {
										opts[key] = metrics[key];
									}
								}
							}
						} catch (e) {
							// メトリクス取得失敗時は display 指定のみで描画を続行する
						}
					}
					opts.display = isDisplay;

					window.MathJax.tex2svgPromise(source, opts).then(function (mjxNode) {
						if (!mjxNode) {
							return;
						}
						preserveSvgHeight(mjxNode);

						var fmContainer = findMathContainer(code);
						if (fmContainer) {
							if (typeof fmContainer.removeChild === "function") {
								while (fmContainer.firstChild) {
									fmContainer.removeChild(fmContainer.firstChild);
								}
							} else if (Array.isArray(fmContainer.children)) {
								fmContainer.children.length = 0;
							}
							fmContainer.appendChild(mjxNode);
							addClass(fmContainer, "fm-mathjax");
							if (isDisplay || hasClass(fmContainer, "fm-math-display")) {
								attachHorizontalScrollGuard(fmContainer);
							}
							return;
						}

						var wrapper = document.createElement(isDisplay ? "div" : "span");
						wrapper.className = isDisplay
							? "fm-math fm-math-display fm-mathjax"
							: "fm-math fm-math-inline fm-mathjax";
						wrapper.appendChild(mjxNode);

						var target = (isDisplay && code.parentNode && tagName(code.parentNode) === "pre")
							? code.parentNode
							: code;
						if (typeof target.replaceWith === "function") {
							target.replaceWith(wrapper);
						} else if (target.parentNode && typeof target.parentNode.replaceChild === "function") {
							target.parentNode.replaceChild(wrapper, target);
						}
						if (isDisplay) {
							attachHorizontalScrollGuard(wrapper);
						}
					}).catch(function (err) {
						// 描画失敗時は元の <code> 要素（LaTeX ソース）をそのまま残す
						console.warn("ttrss-android: mathjax render failed, keeping code block", err);
					});
				});
			})(codeList[j]);
		}
	}

	// 単体テスト向けのフックを公開する
	var testHost = typeof globalThis !== "undefined" ? globalThis : (typeof window !== "undefined" ? window : null);
	if (testHost) {
		testHost.__ttrssMathJaxTest = {
			MATHJAX_BASE_URL: MATHJAX_BASE_URL,
			MATHJAX_JS_URL: MATHJAX_JS_URL,
			buildMathJaxConfig: buildMathJaxConfig,
			ensureMathJaxStylesheet: ensureMathJaxStylesheet,
			loadMathJax: loadMathJax,
			preserveSvgHeight: preserveSvgHeight,
			attachHorizontalScrollGuard: attachHorizontalScrollGuard,
			renderMathBlocks: renderMathBlocks
		};
	}

	// DOM 構築完了後に自動実行する
	if (typeof document !== "undefined") {
		if (document.readyState === "loading" && typeof document.addEventListener === "function") {
			document.addEventListener("DOMContentLoaded", function () {
				renderMathBlocks(document);
			});
		} else {
			renderMathBlocks(document);
		}
	}
})();
