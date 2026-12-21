/**
 * Android WebView 向けの Yahoo!ニュース（news.yahoo.co.jp）動画プレイヤー変換スクリプト。
 * 記事本文内の空プレースホルダ（div.yvpub-player[data-contentid][data-shannonid]）を
 * 公式プレイヤー iframe（.fm-yahoo-video）へ置換する。
 * 自動再生は抑止し（autostart=0 固定）、ユーザーが再生ボタンを押したときのみ開始する。
 */
(function () {
	"use strict";

	var PLAYER_BASE_URL = "https://s.yimg.jp/images/yvpub/player/vamos/ply/bar/pc/player.html";
	var ARTICLE_BASE_URL = "https://news.yahoo.co.jp/articles/";
	var PLAYER_SELECTOR = "div.yvpub-player[data-contentid][data-shannonid]";
	var CONTENT_ID_PATTERN = /^[0-9]{1,20}$/;
	var SHANNON_ID_PATTERN = /^[0-9A-Za-z_-]{1,128}$/;
	var DIMENSION_PATTERN = /^[0-9]{1,4}$/;
	var HTTP_URL_PATTERN = /^https?:\/\//i;
	var OPTIONAL_PARAMS = [
		["propertyname", /^[0-9A-Za-z_-]{1,64}$/],
		["recommend", /^[01]$/],
		["repeat", /^[01]$/],
		["mute", /^[01]$/],
		["ds", /^[0-9_]{1,64}$/],
		["servicekey", /^[0-9A-Za-z_-]{1,64}$/],
		["screenname", /^[0-9A-Za-z_-]{1,64}$/],
		["afc", /^[01]$/]
	];

	var SHA256_K = [
		0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
		0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
		0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
		0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
		0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
		0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
		0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
		0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2
	];

	var playerSeq = 0;

	/**
	 * 文字列を UTF-8 バイト配列へ変換する（サロゲートペア対応）。
	 *
	 * @param {string} str 変換対象文字列
	 * @returns {number[]} UTF-8 バイト列
	 */
	function utf8Bytes(str) {
		var out = [];
		for (var i = 0; i < str.length; i++) {
			var code = str.charCodeAt(i);
			if (code >= 0xd800 && code <= 0xdbff && i + 1 < str.length) {
				var next = str.charCodeAt(i + 1);
				if (next >= 0xdc00 && next <= 0xdfff) {
					code = 0x10000 + ((code - 0xd800) << 10) + (next - 0xdc00);
					i++;
				}
			}
			if (code < 0x80) {
				out.push(code);
			} else if (code < 0x800) {
				out.push(0xc0 | (code >> 6), 0x80 | (code & 0x3f));
			} else if (code < 0x10000) {
				out.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 0x3f), 0x80 | (code & 0x3f));
			} else {
				out.push(
					0xf0 | (code >> 18),
					0x80 | ((code >> 12) & 0x3f),
					0x80 | ((code >> 6) & 0x3f),
					0x80 | (code & 0x3f)
				);
			}
		}
		return out;
	}

	/**
	 * 文字列の SHA-256 ダイジェストを小文字 64 桁の 16 進文字列で返す。
	 *
	 * @param {string} str 入力文字列
	 * @returns {string} SHA-256（hex）
	 */
	function sha256Hex(str) {
		var bytes = utf8Bytes(String(str));
		var bitLen = bytes.length * 8;
		var hi = Math.floor(bitLen / 0x100000000);
		var lo = bitLen >>> 0;
		bytes.push(0x80);
		while ((bytes.length % 64) !== 56) {
			bytes.push(0);
		}
		bytes.push((hi >>> 24) & 0xff, (hi >>> 16) & 0xff, (hi >>> 8) & 0xff, hi & 0xff);
		bytes.push((lo >>> 24) & 0xff, (lo >>> 16) & 0xff, (lo >>> 8) & 0xff, lo & 0xff);

		var H = [
			0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
			0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19
		];
		var w = new Array(64);

		for (var offset = 0; offset < bytes.length; offset += 64) {
			for (var i = 0; i < 16; i++) {
				var p = offset + i * 4;
				w[i] = ((bytes[p] << 24) | (bytes[p + 1] << 16) | (bytes[p + 2] << 8) | bytes[p + 3]) | 0;
			}
			for (i = 16; i < 64; i++) {
				var x = w[i - 15];
				var y = w[i - 2];
				var s0 = ((x >>> 7) | (x << 25)) ^ ((x >>> 18) | (x << 14)) ^ (x >>> 3);
				var s1 = ((y >>> 17) | (y << 15)) ^ ((y >>> 19) | (y << 13)) ^ (y >>> 10);
				w[i] = (w[i - 16] + s0 + w[i - 7] + s1) | 0;
			}

			var a = H[0], b = H[1], c = H[2], d = H[3];
			var e = H[4], f = H[5], g = H[6], h = H[7];

			for (i = 0; i < 64; i++) {
				var S1 = ((e >>> 6) | (e << 26)) ^ ((e >>> 11) | (e << 21)) ^ ((e >>> 25) | (e << 7));
				var ch = (e & f) ^ (~e & g);
				var t1 = (h + S1 + ch + SHA256_K[i] + w[i]) | 0;
				var S0 = ((a >>> 2) | (a << 30)) ^ ((a >>> 13) | (a << 19)) ^ ((a >>> 22) | (a << 10));
				var maj = (a & b) ^ (a & c) ^ (b & c);
				var t2 = (S0 + maj) | 0;
				h = g;
				g = f;
				f = e;
				e = (d + t1) | 0;
				d = c;
				c = b;
				b = a;
				a = (t1 + t2) | 0;
			}

			H[0] = (H[0] + a) | 0;
			H[1] = (H[1] + b) | 0;
			H[2] = (H[2] + c) | 0;
			H[3] = (H[3] + d) | 0;
			H[4] = (H[4] + e) | 0;
			H[5] = (H[5] + f) | 0;
			H[6] = (H[6] + g) | 0;
			H[7] = (H[7] + h) | 0;
		}

		var out = "";
		for (i = 0; i < 8; i++) {
			out += ("00000000" + (H[i] >>> 0).toString(16)).slice(-8);
		}
		return out;
	}

	/**
	 * RFC 4122 互換の UUID v4 文字列を生成する。
	 *
	 * @returns {string} UUID v4 文字列
	 */
	function randomUuid() {
		var c = (typeof window !== "undefined" && window && window.crypto) ? window.crypto : null;
		if (c && typeof c.randomUUID === "function") {
			try {
				return String(c.randomUUID());
			} catch (e) {
				// 次のフォールバックへ進む
			}
		}

		var bytes = [];
		if (c && typeof c.getRandomValues === "function") {
			try {
				var arr = new Uint8Array(16);
				c.getRandomValues(arr);
				for (var i = 0; i < 16; i++) {
					bytes.push(arr[i]);
				}
			} catch (e2) {
				bytes = [];
			}
		}

		if (bytes.length !== 16) {
			bytes = [];
			for (var j = 0; j < 16; j++) {
				bytes.push(Math.floor(Math.random() * 256));
			}
		}

		bytes[6] = (bytes[6] & 0x0f) | 0x40;
		bytes[8] = (bytes[8] & 0x3f) | 0x80;

		var hex = "";
		for (var k = 0; k < 16; k++) {
			hex += (bytes[k] < 16 ? "0" : "") + bytes[k].toString(16);
			if (k === 3 || k === 5 || k === 7 || k === 9) {
				hex += "-";
			}
		}
		return hex;
	}

	/**
	 * 要素属性を取得し、正規表現に完全一致する場合のみ返す。
	 *
	 * @param {Element} el 対象要素
	 * @param {string} name 属性名
	 * @param {RegExp} pattern 許可パターン
	 * @returns {string} 検証済み属性値（不正・未指定時は空文字）
	 */
	function readValidatedAttr(el, name, pattern) {
		var value = el && el.getAttribute ? el.getAttribute(name) : null;
		if (value === null || typeof value === "undefined") {
			return "";
		}
		value = String(value);
		return pattern.test(value) ? value : "";
	}

	/**
	 * 現在の location.href が http(s) の場合のみ parentfullurl として採用し、
	 * about:blank や空文字など非 HTTP(S) の場合は記事 URL へフォールバックする。
	 *
	 * @param {string} articleUrl フォールバック先の記事 URL
	 * @returns {string} parentfullurl に使用する URL
	 */
	function resolveParentFullUrl(articleUrl) {
		if (typeof window !== "undefined" && window && window.location && typeof window.location.href === "string") {
			var href = window.location.href;
			if (HTTP_URL_PATTERN.test(href)) {
				return href;
			}
		}
		return articleUrl;
	}

	/**
	 * プレースホルダ要素の data-* 属性を検証し、公式プレイヤー iframe の URL とサイズ情報を生成する。
	 * 必須属性が不正な場合は null を返す（fail-closed）。
	 *
	 * @param {Element} el div.yvpub-player 要素
	 * @returns {{src: string, width: number, height: number}|null}
	 */
	function buildYahooPlayerUrl(el) {
		var contentid = readValidatedAttr(el, "data-contentid", CONTENT_ID_PATTERN);
		var shannonid = readValidatedAttr(el, "data-shannonid", SHANNON_ID_PATTERN);
		if (!contentid || !shannonid) {
			return null;
		}

		var width = readValidatedAttr(el, "data-width", DIMENSION_PATTERN);
		var height = readValidatedAttr(el, "data-height", DIMENSION_PATTERN);
		var widthNum = parseInt(width, 10);
		var heightNum = parseInt(height, 10);
		if (!isFinite(widthNum) || widthNum <= 0 || widthNum > 2000) {
			width = "640";
			widthNum = 640;
		}
		if (!isFinite(heightNum) || heightNum <= 0 || heightNum > 2000) {
			height = "360";
			heightNum = 360;
		}

		var articleUrl = ARTICLE_BASE_URL + encodeURIComponent(shannonid);
		var parentFullUrl = resolveParentFullUrl(articleUrl);
		var nowMs = (typeof Date !== "undefined" && Date && typeof Date.now === "function")
			? Date.now()
			: new Date().getTime();
		var veh = sha256Hex(parentFullUrl + String(Math.floor(nowMs / 60000)));

		var pairs = [
			["contentid", contentid],
			["shannonid", shannonid],
			["height", height],
			["width", width],
			// 自動再生を抑止し、ユーザーが再生ボタンを押すまで開始しない
			["autostart", "0"]
		];

		for (var i = 0; i < OPTIONAL_PARAMS.length; i++) {
			var optValue = readValidatedAttr(el, "data-" + OPTIONAL_PARAMS[i][0], OPTIONAL_PARAMS[i][1]);
			if (optValue !== "") {
				pairs.push([OPTIONAL_PARAMS[i][0], optValue]);
			}
		}

		playerSeq += 1;
		pairs.push(["id", "yvpubplayer" + playerSeq]);
		pairs.push(["domain", "news.yahoo.co.jp"]);
		pairs.push(["parenturl", articleUrl]);
		pairs.push(["parentfullurl", parentFullUrl]);
		pairs.push(["_playersession", randomUuid()]);
		pairs.push(["usepsml", "1"]);
		pairs.push(["veh", veh]);

		var query = [];
		for (var j = 0; j < pairs.length; j++) {
			query.push(encodeURIComponent(pairs[j][0]) + "=" + encodeURIComponent(pairs[j][1]));
		}

		return {
			src: PLAYER_BASE_URL + "?" + query.join("&"),
			width: widthNum,
			height: heightNum
		};
	}

	/**
	 * 指定ルート配下の div.yvpub-player を公式プレイヤー iframe.fm-yahoo-video へ置換する。
	 *
	 * @param {Document|Element} root 走査対象ルート
	 */
	function attachYahooVideos(root) {
		var targetRoot = root || (typeof document !== "undefined" ? document : null);
		if (!targetRoot || !targetRoot.querySelectorAll || typeof document === "undefined" || !document.createElement) {
			return;
		}

		var nodes = targetRoot.querySelectorAll(PLAYER_SELECTOR);
		var targets = [];
		for (var i = 0; i < nodes.length; i++) {
			targets.push(nodes[i]);
		}

		for (var j = 0; j < targets.length; j++) {
			var placeholder = targets[j];
			if (!placeholder.parentNode) {
				continue;
			}
			var info = buildYahooPlayerUrl(placeholder);
			if (!info) {
				continue;
			}

			var iframe = document.createElement("iframe");
			iframe.className = "fm-yahoo-video";
			iframe.setAttribute("src", info.src);
			iframe.setAttribute("width", String(info.width));
			iframe.setAttribute("height", String(info.height));
			iframe.setAttribute("title", "Yahoo!ビデオパブリッシャー");
			iframe.setAttribute("frameborder", "0");
			iframe.setAttribute("allowfullscreen", "true");
			iframe.setAttribute("allow", "autoplay; fullscreen; attribution-reporting");
			// 同一記事に <video> が混在して same-origin が適用されても Referer 送信を維持する
			iframe.setAttribute("referrerpolicy", "strict-origin-when-cross-origin");
			iframe.style.width = "100%";
			iframe.style.maxWidth = info.width + "px";
			iframe.style.aspectRatio = info.width + " / " + info.height;
			iframe.style.height = "auto";
			iframe.style.border = "0";
			iframe.style.display = "block";

			placeholder.parentNode.replaceChild(iframe, placeholder);
		}
	}

	// 単体テスト向けのフックを公開する
	var testHost = typeof globalThis !== "undefined" ? globalThis : (typeof window !== "undefined" ? window : null);
	if (testHost) {
		testHost.__ttrssYahooVideoTest = {
			sha256Hex: sha256Hex,
			randomUuid: randomUuid,
			resolveParentFullUrl: resolveParentFullUrl,
			buildYahooPlayerUrl: buildYahooPlayerUrl,
			attachYahooVideos: attachYahooVideos,
			resetSeqForTest: function () {
				playerSeq = 0;
			}
		};
	}

	// DOM 構築完了後に自動実行する
	if (typeof document !== "undefined") {
		if (document.readyState === "loading" && typeof document.addEventListener === "function") {
			document.addEventListener("DOMContentLoaded", function () {
				attachYahooVideos(document);
			});
		} else {
			attachYahooVideos(document);
		}
	}
})();
