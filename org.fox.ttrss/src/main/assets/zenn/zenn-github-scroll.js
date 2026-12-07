/**
 * Android WebView 向けの Zenn GitHub コード埋め込み横スクロール競合抑止スクリプト。
 * コードブロック（.fm-zenn-github-pre）が横スクロール可能な場合、タッチ操作中に
 * 親 ViewPager2 による記事切り替えスワイプを抑止する。
 */
(function () {
	"use strict";

	/**
	 * 横スクロール可能なコードブロック上のタッチ操作時に、親 ViewPager2 による記事切り替えスワイプを抑止する。
	 *
	 * @param {Element} pre .fm-zenn-github-pre 要素
	 */
	function attachHorizontalScrollGuard(pre) {
		var bridge = typeof window !== "undefined" ? window.TtrssMermaidBridge : null;
		if (!bridge || typeof bridge.setHorizontalScrollLocked !== "function") {
			return;
		}
		if (!pre || typeof pre.addEventListener !== "function") {
			return;
		}
		if (pre.dataset && pre.dataset.fmZennGithubScrollAttached) {
			return;
		}
		if (pre.dataset) {
			pre.dataset.fmZennGithubScrollAttached = "1";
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

	/**
	 * 指定ルート配下の .fm-zenn-github-pre 要素に横スクロール競合抑止リスナーを登録する。
	 *
	 * @param {Document|Element} root 走査対象ルート
	 */
	function attachZennGitHubScrollGuards(root) {
		var targetRoot = root || (typeof document !== "undefined" ? document : null);
		if (!targetRoot || !targetRoot.querySelectorAll) {
			return;
		}

		var pres = targetRoot.querySelectorAll(".fm-zenn-github-pre");
		for (var i = 0; i < pres.length; i++) {
			attachHorizontalScrollGuard(pres[i]);
		}
	}

	// 単体テスト向けのフックを公開する
	var testHost = typeof globalThis !== "undefined" ? globalThis : (typeof window !== "undefined" ? window : null);
	if (testHost) {
		testHost.__ttrssZennGitHubScrollTest = {
			attachHorizontalScrollGuard: attachHorizontalScrollGuard,
			attachZennGitHubScrollGuards: attachZennGitHubScrollGuards
		};
	}

	// DOM 構築完了後に自動実行する
	if (typeof document !== "undefined") {
		if (document.readyState === "loading" && typeof document.addEventListener === "function") {
			document.addEventListener("DOMContentLoaded", function () {
				attachZennGitHubScrollGuards(document);
			});
		} else {
			attachZennGitHubScrollGuards(document);
		}
	}
})();
