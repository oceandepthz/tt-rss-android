/**
 * Android WebView 向けのヤンジャン＋（ynjn.jp / grid4x4 方式）画像復元スクリプト。
 * 4x4 ブロック転置された画像を原寸キャンバスへ復元描画して置き換える。
 */
(function () {
	"use strict";

	/**
	 * ヤンジャン＋ grid4x4 方式（単純 4 分割による 4x4 ブロック転置）のスクランブル画像を canvas へ復元描画する。
	 *
	 * @param {HTMLImageElement} img 復元対象の画像要素
	 * @returns {HTMLCanvasElement|null} 復元済みキャンバス。描画不可の場合は null
	 */
	function unscrambleYnjn4x4(img) {
		var w = img && img.naturalWidth ? img.naturalWidth : 0;
		var h = img && img.naturalHeight ? img.naturalHeight : 0;
		if (w <= 0 || h <= 0) {
			return null;
		}

		// GigaViewer（Math.floor(w / 32) * 8）と異なり単純 4 分割（Math.floor(w / 4)）で分割する
		var cellW = Math.floor(w / 4);
		var cellH = Math.floor(h / 4);
		var canvas = document.createElement("canvas");
		canvas.width = w;
		canvas.height = h;
		canvas.className = "fm-ynjn-canvas";
		canvas.setAttribute("role", "img");

		var alt = img.getAttribute ? img.getAttribute("alt") : "";
		if (alt) {
			canvas.setAttribute("aria-label", alt);
		}

		var ctx = canvas.getContext ? canvas.getContext("2d") : null;
		if (!ctx) {
			return null;
		}

		ctx.imageSmoothingEnabled = false;
		// 右端・下端の端数ピクセルを保持するため全体を描画してから 4x4 ブロックを転置コピーする
		ctx.drawImage(img, 0, 0, w, h, 0, 0, w, h);
		if (cellW > 0 && cellH > 0) {
			for (var i = 0; i < 16; i++) {
				var srcX = (i % 4) * cellW;
				var srcY = Math.floor(i / 4) * cellH;
				var dstIdx = 4 * (i % 4) + Math.floor(i / 4);
				var dstX = (dstIdx % 4) * cellW;
				var dstY = Math.floor(dstIdx / 4) * cellH;
				ctx.drawImage(img, srcX, srcY, cellW, cellH, dstX, dstY, cellW, cellH);
			}
		}

		return canvas;
	}

	/**
	 * 指定ルート配下の grid4x4 スクランブル画像を走査し、読み込み完了後にキャンバスへ置換する。
	 *
	 * @param {Document|Element} root 走査対象ルート
	 */
	function renderYnjnImages(root) {
		var targetRoot = root || (typeof document !== "undefined" ? document : null);
		if (!targetRoot || !targetRoot.querySelectorAll) {
			return;
		}

		var imgs = targetRoot.querySelectorAll("img[data-fm-ynjn-scramble]");
		for (var i = 0; i < imgs.length; i++) {
			(function (img) {
				var scramble = img.getAttribute ? img.getAttribute("data-fm-ynjn-scramble") : "";
				if (!scramble || String(scramble).replace(/^\s+|\s+$/g, "").toLowerCase() !== "grid4x4") {
					return;
				}
				// PC 版 HTML に data-fm-ynjn-attached="1" が残存していても Android 側で処理できるよう独自フラグを使う
				if (img.dataset && img.dataset.fmYnjnAndroidAttached) {
					return;
				}
				if (img.dataset) {
					img.dataset.fmYnjnAndroidAttached = "1";
				}

				var showFallback = function () {
					if (img.style) {
						img.style.visibility = "visible";
					}
				};

				var render = function () {
					try {
						var canvas = unscrambleYnjn4x4(img);
						if (canvas && img.parentNode && typeof img.parentNode.replaceChild === "function") {
							img.parentNode.replaceChild(canvas, img);
							return;
						}
					} catch (e) {
						console.warn("ttrss-android: failed to unscramble Ynjn image", e);
					}
					showFallback();
				};

				if (img.complete) {
					if (img.naturalWidth > 0) {
						render();
					} else {
						// スクリプト起動前に読み込み失敗済みだった場合は非表示固定を防ぐためそのまま表示する
						showFallback();
					}
				} else if (typeof img.addEventListener === "function") {
					img.addEventListener("load", render, { once: true });
					img.addEventListener("error", showFallback, { once: true });
				} else {
					showFallback();
				}
			})(imgs[i]);
		}
	}

	// 単体テスト向けのフックを公開する
	var testHost = typeof globalThis !== "undefined" ? globalThis : (typeof window !== "undefined" ? window : null);
	if (testHost) {
		testHost.__ttrssYnjnTest = {
			unscrambleYnjn4x4: unscrambleYnjn4x4,
			renderYnjnImages: renderYnjnImages
		};
	}

	// DOM 構築完了後に自動実行する
	if (typeof document !== "undefined") {
		if (document.readyState === "loading" && typeof document.addEventListener === "function") {
			document.addEventListener("DOMContentLoaded", function () {
				renderYnjnImages(document);
			});
		} else {
			renderYnjnImages(document);
		}
	}
})();
