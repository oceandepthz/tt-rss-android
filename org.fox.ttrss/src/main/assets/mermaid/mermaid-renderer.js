/**
 * Android WebView 向けの Mermaid 図表描画スクリプト。
 * 記事本文内ではデフォルトで全体表示（画面幅フィット）し、タップ／拡大ボタンで全画面ビューアを開く。
 */
(function () {
	"use strict";

	var seq = 0;

	/**
	 * 記事本文内の Mermaid SVG を画面幅に収まる全体表示サイズへ調整する。
	 * 画面幅より小さい図は原寸を超えないよう maxWidth を設定し、大きい図は比率を保って縮小表示する。
	 *
	 * @param {Element} container 図を格納した div.fm-mermaid 要素
	 */
	function applyMermaidFitSize(container) {
		var svg = container && container.querySelector ? container.querySelector("svg") : null;
		if (!svg) {
			return;
		}

		var vb = svg.getAttribute ? svg.getAttribute("viewBox") : null;
		if (vb) {
			var parts = String(vb).replace(/^\s+|\s+$/g, "").split(/[\s,]+/);
			if (parts.length === 4) {
				var numRe = /^[+-]?(?:\d+\.?\d*|\.\d+)(?:e[+-]?\d+)?$/i;
				if (numRe.test(parts[2]) && numRe.test(parts[3])) {
					var vbW = parseFloat(parts[2]);
					var vbH = parseFloat(parts[3]);
					if (isFinite(vbW) && vbW > 0 && isFinite(vbH) && vbH > 0) {
						svg.setAttribute("width", String(vbW));
						svg.setAttribute("height", String(vbH));
						if (svg.style) {
							svg.style.width = "100%";
							svg.style.maxWidth = vbW + "px";
							svg.style.height = "auto";
						}
						return;
					}
				}
			}
		}

		// viewBox が無い・不正な場合は style.maxWidth（px 指定）へフォールバックする
		var maxWText = (svg.style && svg.style.maxWidth) ? String(svg.style.maxWidth) : "";
		if (!maxWText && svg.getAttribute) {
			var styleAttr = svg.getAttribute("style") || "";
			var attrMatch = styleAttr.match(/max-width\s*:\s*([0-9]+(?:\.[0-9]+)?\s*px)/i);
			if (attrMatch) {
				maxWText = attrMatch[1];
			}
		}
		var pxMatch = maxWText.replace(/^\s+|\s+$/g, "").match(/^([0-9]+(?:\.[0-9]+)?)\s*px$/i);
		if (pxMatch) {
			var maxW = parseFloat(pxMatch[1]);
			if (isFinite(maxW) && maxW > 0) {
				svg.setAttribute("width", String(maxW));
				if (svg.style) {
					svg.style.width = "100%";
					svg.style.maxWidth = maxW + "px";
					svg.style.height = "auto";
				}
			}
		}
	}

	/**
	 * スクリプトタグの data-mermaid-theme 属性から Mermaid テーマ名を解決する。
	 *
	 * @returns {string} "dark" または "default"
	 */
	function resolveTheme() {
		var script = document.currentScript ||
			(document.querySelector ? document.querySelector('script[data-mermaid-theme]') : null);
		var attr = script && script.getAttribute ? script.getAttribute("data-mermaid-theme") : "";
		return attr === "dark" ? "dark" : "default";
	}

	/**
	 * 横スクロール可能な図表上でのタッチ操作時に、親 ViewPager2 による記事切り替えスワイプを抑止する。
	 *
	 * @param {Element} container div.fm-mermaid コンテナ要素
	 */
	function attachHorizontalScrollGuard(container) {
		var bridge = typeof window !== "undefined" ? window.TtrssMermaidBridge : null;
		if (!bridge || typeof bridge.setHorizontalScrollLocked !== "function") {
			return;
		}
		if (!container || typeof container.addEventListener !== "function") {
			return;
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
	 * 図のタップおよび右上拡大ボタンから、全画面ピンチズームダイアログを起動できるようにする。
	 *
	 * @param {Element} container div.fm-mermaid コンテナ要素
	 * @param {string} rawSvg mermaid.render() が返した元の SVG 文字列
	 */
	function attachFullscreenTrigger(container, rawSvg) {
		var bridge = typeof window !== "undefined" ? window.TtrssMermaidBridge : null;
		if (!bridge || typeof bridge.openFullscreen !== "function") {
			return;
		}
		if (!container || !rawSvg) {
			return;
		}

		if (typeof document !== "undefined" && typeof document.createElement === "function") {
			var btn = document.createElement("button");
			btn.setAttribute("type", "button");
			btn.className = "fm-mermaid-zoom-btn";
			btn.setAttribute("aria-label", "拡大表示");
			btn.textContent = "⤢";
			if (typeof btn.addEventListener === "function") {
				btn.addEventListener("click", function (e) {
					if (e && typeof e.stopPropagation === "function") {
						e.stopPropagation();
					}
					bridge.openFullscreen(rawSvg);
				});
			}
			if (typeof container.appendChild === "function") {
				container.appendChild(btn);
			}
		}

		if (typeof container.addEventListener === "function") {
			container.addEventListener("click", function (e) {
				var target = e && e.target ? e.target : null;
				var link = target && typeof target.closest === "function" ? target.closest("a") : null;
				if (link) {
					return;
				}
				bridge.openFullscreen(rawSvg);
			});
		}
	}

	/**
	 * 指定ルート配下の code.language-mermaid 要素を Mermaid SVG へ変換する。
	 *
	 * @param {Document|Element} root 走査対象ルート
	 * @param {string} theme Mermaid テーマ名 ("dark" | "default")
	 */
	function renderMermaidBlocks(root, theme) {
		var targetRoot = root || document;
		if (!targetRoot || !targetRoot.querySelectorAll) {
			return;
		}
		if (typeof window === "undefined" || !window.mermaid || typeof window.mermaid.render !== "function") {
			return;
		}

		var codes = targetRoot.querySelectorAll("code.language-mermaid");
		var resolvedTheme = theme === "dark" ? "dark" : "default";

		for (var i = 0; i < codes.length; i++) {
			(function (code) {
				if (code.dataset && code.dataset.fmMermaidAttached) {
					return;
				}
				if (code.dataset) {
					code.dataset.fmMermaidAttached = "1";
				}

				if (!window.__fmMermaidInitialized) {
					window.__fmMermaidInitialized = true;
					window.mermaid.initialize({
						startOnLoad: false,
						securityLevel: "strict",
						theme: resolvedTheme
					});
				}

				var source = code.textContent || "";
				var id = "fm-mermaid-" + Date.now() + "-" + (++seq);

				window.mermaid.render(id, source).then(function (res) {
					// 描画成功時のみ元の <pre><code> を div.fm-mermaid に置き換える
					var pre = code.closest ? code.closest("pre") : code.parentNode;
					var replaceTarget = pre || code.parentNode;
					if (!replaceTarget) {
						return;
					}

					var rawSvg = res && res.svg ? String(res.svg) : "";
					var container = document.createElement("div");
					container.className = "fm-mermaid";
					container.innerHTML = rawSvg;
					applyMermaidFitSize(container);
					attachHorizontalScrollGuard(container);
					attachFullscreenTrigger(container, rawSvg);

					if (typeof replaceTarget.replaceWith === "function") {
						replaceTarget.replaceWith(container);
					} else if (replaceTarget.parentNode && typeof replaceTarget.parentNode.replaceChild === "function") {
						replaceTarget.parentNode.replaceChild(container, replaceTarget);
					}
				}).catch(function (err) {
					// 構文エラー等の失敗時は元のコードブロックをそのまま残す
					console.warn("ttrss-android: mermaid render failed, keeping code block", err);
				});
			})(codes[i]);
		}
	}

	// 単体テスト向けのフックを公開する
	var testHost = typeof globalThis !== "undefined" ? globalThis : (typeof window !== "undefined" ? window : null);
	if (testHost) {
		testHost.__ttrssMermaidTest = {
			applyMermaidFitSize: applyMermaidFitSize,
			attachFullscreenTrigger: attachFullscreenTrigger,
			renderMermaidBlocks: renderMermaidBlocks,
			resolveTheme: resolveTheme,
			attachHorizontalScrollGuard: attachHorizontalScrollGuard
		};
	}

	// DOM 構築完了後に自動実行する
	if (typeof document !== "undefined") {
		if (document.readyState === "loading" && typeof document.addEventListener === "function") {
			document.addEventListener("DOMContentLoaded", function () {
				renderMermaidBlocks(document, resolveTheme());
			});
		} else {
			renderMermaidBlocks(document, resolveTheme());
		}
	}
})();
