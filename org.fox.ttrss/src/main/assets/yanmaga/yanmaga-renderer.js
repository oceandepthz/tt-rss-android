/**
 * Android WebView 向けのヤンマガWeb（yanmaga.jp）SpeedBinb ビューアーレンダラー。
 * 仮想エンドポイント経由でオンデマンド解決・画像取得を行い、SpeedBinb タイル復元描画する。
 */
(function () {
	'use strict';

	var VIEWER_ENDPOINT_URL = 'https://appassets.androidplatform.net/yanmaga/viewer';
	var IMAGE_ENDPOINT_URL = 'https://appassets.androidplatform.net/yanmaga/image';
	var MAX_CONCURRENCY = 3;

	function extractInitialSessionToken() {
		if (typeof document === 'undefined') {
			return '';
		}
		var scriptEl = document.currentScript;
		if (!scriptEl && typeof document.querySelector === 'function') {
			scriptEl = document.querySelector('script[data-yanmaga-session]');
		}
		if (!scriptEl || typeof scriptEl.getAttribute !== 'function') {
			return '';
		}
		var token = scriptEl.getAttribute('data-yanmaga-session') || '';
		if (typeof scriptEl.removeAttribute === 'function') {
			scriptEl.removeAttribute('data-yanmaga-session');
		}
		return token;
	}

	var INITIAL_SESSION_TOKEN = extractInitialSessionToken();

	var SPEEDBINB_B64_LUT = (function () {
		var lut = [];
		for (var i = 0; i < 128; i++) {
			lut.push(-1);
		}
		var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';
		for (var j = 0; j < chars.length; j++) {
			lut[chars.charCodeAt(j)] = j;
		}
		return lut;
	})();

	function speedBinbParseF(data, t, j) {
		if (typeof data !== 'string' || data.length !== (t + j + t * j)) {
			return null;
		}
		var colMap = [];
		var rowMap = [];
		var perm = [];
		var idx = 0;
		var i;
		for (i = 0; i < t; i++, idx++) {
			var cv = data.charCodeAt(idx) < 128 ? SPEEDBINB_B64_LUT[data.charCodeAt(idx)] : -1;
			if (cv < 0) {
				return null;
			}
			colMap.push(cv);
		}
		for (i = 0; i < j; i++, idx++) {
			var rv = data.charCodeAt(idx) < 128 ? SPEEDBINB_B64_LUT[data.charCodeAt(idx)] : -1;
			if (rv < 0) {
				return null;
			}
			rowMap.push(rv);
		}
		var maxTile = t * j;
		for (i = 0; i < maxTile; i++, idx++) {
			var pv = data.charCodeAt(idx) < 128 ? SPEEDBINB_B64_LUT[data.charCodeAt(idx)] : -1;
			if (pv < 0 || pv >= maxTile) {
				return null;
			}
			perm.push(pv);
		}
		return { t: colMap, n: rowMap, p: perm };
	}

	function speedBinbDecodeAlphaCoord(ch) {
		var up = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ'.indexOf(ch);
		if (up >= 0) {
			return 1 + 2 * up;
		}
		var lo = 'abcdefghijklmnopqrstuvwxyz'.indexOf(ch);
		if (lo >= 0) {
			return 2 * lo;
		}
		return -1;
	}

	function speedBinbParseA(str) {
		if (typeof str !== 'string') {
			return null;
		}
		var m = str.match(/^([1-9][0-9]*)-([1-9][0-9]*)-([A-Za-z]+)$/);
		if (!m) {
			return null;
		}
		var ndx = parseInt(m[1], 10);
		var ndy = parseInt(m[2], 10);
		var payload = m[3];
		if (payload.length !== ndx * ndy * 2) {
			return null;
		}
		var a = (ndx - 1) * (ndy - 1) - 1;
		var f = (ndx - 1) + a;
		var c = (ndy - 1) + f;
		var l = 1 + c;
		var pieces = [];
		for (var d = 0; d < ndx * ndy; d++) {
			var x = speedBinbDecodeAlphaCoord(payload.charAt(2 * d));
			var y = speedBinbDecodeAlphaCoord(payload.charAt(2 * d + 1));
			if (x < 0 || y < 0) {
				return null;
			}
			var w = 0;
			var h = 0;
			if (d <= a) {
				w = 2;
				h = 2;
			} else if (d <= f) {
				w = 2;
				h = 1;
			} else if (d <= c) {
				w = 1;
				h = 2;
			} else if (d <= l) {
				w = 1;
				h = 1;
			}
			pieces.push({ x: x, y: y, w: w, h: h });
		}
		return { ndx: ndx, ndy: ndy, piece: pieces };
	}

	/**
	 * SpeedBinb 方式 f / a / u に対応したタイル復元座標計画を算出する。
	 */
	function speedBinbCalcDescramble(ptblStr, ctblStr, width, height) {
		if (typeof ptblStr !== 'string' || typeof ctblStr !== 'string') {
			return null;
		}
		if (!width || !height || width <= 0 || height <= 0) {
			return null;
		}

		// 方式 u（無変換）
		if (ptblStr === '' && ctblStr === '') {
			return {
				width: width,
				height: height,
				coords: [{ xsrc: 0, ysrc: 0, width: width, height: height, xdest: 0, ydest: 0 }]
			};
		}

		// 方式 f（=T-J+Dt-... / =T-J-Dt-...）
		if (ctblStr.charAt(0) === '=' && ptblStr.charAt(0) === '=') {
			var mc = ctblStr.match(/^=([0-9]+)-([0-9]+)\+([0-9]+)-([-_0-9A-Za-z]+)$/);
			var mp = ptblStr.match(/^=([0-9]+)-([0-9]+)-([0-9]+)-([-_0-9A-Za-z]+)$/);
			if (!mc || !mp || mc[1] !== mp[1] || mc[2] !== mp[2] || mc[3] !== mp[3]) {
				return null;
			}
			var T = parseInt(mc[1], 10);
			var J = parseInt(mc[2], 10);
			var Dt = parseInt(mc[3], 10);
			if (T < 1 || T > 8 || J < 1 || J > 8 || (T * J) > 64) {
				return null;
			}
			var s = speedBinbParseF(mc[4], T, J);
			var h = speedBinbParseF(mp[4], T, J);
			if (!s || !h) {
				return null;
			}

			var kt = [];
			for (var idx = 0; idx < T * J; idx++) {
				kt.push(s.p[h.p[idx]]);
			}
			var padX = 2 * T * Dt;
			var padY = 2 * J * Dt;
			var isScrambled = width >= (64 + padX) && height >= (64 + padY)
					&& (width * height) >= ((320 + padX) * (320 + padY));
			if (!isScrambled) {
				return {
					width: width,
					height: height,
					coords: [{ xsrc: 0, ysrc: 0, width: width, height: height, xdest: 0, ydest: 0 }]
				};
			}

			var outW = width - padX;
			var outH = height - padY;
			var r = Math.floor((outW + T - 1) / T);
			var e = outW - (T - 1) * r;
			var sh = Math.floor((outH + J - 1) / J);
			var hRem = outH - (J - 1) * sh;
			var coordsF = [];
			for (var o = 0; o < T * J; o++) {
				var a = o % T;
				var fRow = Math.floor(o / T);
				var xsrc = Dt + a * (r + 2 * Dt) + (h.n[fRow] < a ? (e - r) : 0);
				var ysrc = Dt + fRow * (sh + 2 * Dt) + (h.t[a] < fRow ? (hRem - sh) : 0);
				var v = kt[o] % T;
				var d = Math.floor(kt[o] / T);
				var xdest = v * r + (s.n[d] < v ? (e - r) : 0);
				var ydest = d * sh + (s.t[v] < d ? (hRem - sh) : 0);
				var pw = (h.n[fRow] === a) ? e : r;
				var ph = (h.t[a] === fRow) ? hRem : sh;
				coordsF.push({
					xsrc: xsrc,
					ysrc: ysrc,
					width: pw,
					height: ph,
					xdest: xdest,
					ydest: ydest
				});
			}
			return { width: outW, height: outH, coords: coordsF };
		}

		// 方式 a（ndx-ndy-...）
		var ca = speedBinbParseA(ctblStr);
		var pa = speedBinbParseA(ptblStr);
		if (ca && pa && ca.ndx === pa.ndx && ca.ndy === pa.ndy) {
			if (width < 64 || height < 64 || (width * height) < 102400) {
				return {
					width: width,
					height: height,
					coords: [{ xsrc: 0, ysrc: 0, width: width, height: height, xdest: 0, ydest: 0 }]
				};
			}
			var nA = width - (width % 8);
			var rA = Math.floor((nA - 1) / 7) - (Math.floor((nA - 1) / 7) % 8);
			var eA = nA - 7 * rA;
			var sA = height - (height % 8);
			var hA = Math.floor((sA - 1) / 7) - (Math.floor((sA - 1) / 7) % 8);
			var uA = sA - 7 * hA;
			var coordsA = [];
			for (var k = 0; k < ca.piece.length; k++) {
				var fP = ca.piece[k];
				var cP = pa.piece[k];
				coordsA.push({
					xsrc: Math.floor(fP.x / 2) * rA + (fP.x % 2) * eA,
					ysrc: Math.floor(fP.y / 2) * hA + (fP.y % 2) * uA,
					width: Math.floor(fP.w / 2) * rA + (fP.w % 2) * eA,
					height: Math.floor(fP.h / 2) * hA + (fP.h % 2) * uA,
					xdest: Math.floor(cP.x / 2) * rA + (cP.x % 2) * eA,
					ydest: Math.floor(cP.y / 2) * hA + (cP.y % 2) * uA
				});
			}
			var tailX = rA * (ca.ndx - 1) + eA;
			var tailY = hA * (ca.ndy - 1) + uA;
			if (tailX < width) {
				coordsA.push({
					xsrc: tailX,
					ysrc: 0,
					width: width - tailX,
					height: tailY,
					xdest: tailX,
					ydest: 0
				});
			}
			if (tailY < height) {
				coordsA.push({
					xsrc: 0,
					ysrc: tailY,
					width: width,
					height: height - tailY,
					xdest: 0,
					ydest: tailY
				});
			}
			return { width: width, height: height, coords: coordsA };
		}

		return null;
	}

	/**
	 * SpeedBinb スクランブル画像を計算済み座標に従って canvas へ復元描画する。
	 */
	function unscrambleYanmaga(img, ptblStr, ctblStr, altText) {
		var w = img && img.naturalWidth ? img.naturalWidth : 0;
		var h = img && img.naturalHeight ? img.naturalHeight : 0;
		var plan = speedBinbCalcDescramble(ptblStr, ctblStr, w, h);
		if (!plan) {
			return null;
		}

		var canvas = document.createElement('canvas');
		canvas.width = plan.width;
		canvas.height = plan.height;
		canvas.className = 'fm-yanmaga-canvas';
		canvas.setAttribute('role', 'img');
		var alt = altText || (img.getAttribute ? img.getAttribute('alt') : '');
		if (alt) {
			canvas.setAttribute('aria-label', alt);
		}

		var ctx = canvas.getContext ? canvas.getContext('2d') : null;
		if (!ctx) {
			return null;
		}

		ctx.imageSmoothingEnabled = false;
		for (var i = 0; i < plan.coords.length; i++) {
			var c = plan.coords[i];
			if (c.width > 0 && c.height > 0) {
				ctx.drawImage(
					img,
					c.xsrc, c.ysrc, c.width, c.height,
					c.xdest, c.ydest, c.width, c.height
				);
			}
		}
		return canvas;
	}

	function createPermalinkNode(permalink) {
		if (!permalink || !/^https?:\/\//i.test(permalink)) {
			return null;
		}
		var p = document.createElement('p');
		p.className = 'fm-yanmaga-fallback-link';
		var a = document.createElement('a');
		a.setAttribute('href', permalink);
		a.setAttribute('target', '_blank');
		a.setAttribute('rel', 'noopener noreferrer');
		a.textContent = '元ページで読む';
		p.appendChild(a);
		return p;
	}

	function renderYanmagaNotice(container, messageText, onRetry, permalink) {
		container.innerHTML = '';
		if (container.style) {
			container.style.aspectRatio = '';
		}
		var msg = document.createElement('p');
		msg.className = 'fm-yanmaga-notice';
		msg.textContent = messageText;
		container.appendChild(msg);

		if (typeof onRetry === 'function') {
			var btn = document.createElement('button');
			btn.setAttribute('type', 'button');
			btn.className = 'fm-yanmaga-retry';
			btn.textContent = '再読み込み';
			btn.addEventListener('click', onRetry);
			container.appendChild(btn);
		}

		var linkNode = createPermalinkNode(permalink);
		if (linkNode) {
			container.appendChild(linkNode);
		}
	}

	function buildQueryString(params) {
		var keys = Object.keys(params);
		var parts = [];
		for (var i = 0; i < keys.length; i++) {
			var k = keys[i];
			var v = params[k];
			if (v === undefined || v === null) {
				continue;
			}
			parts.push(encodeURIComponent(k) + '=' + encodeURIComponent(String(v)));
		}
		return parts.join('&');
	}

	function getFetchFn() {
		if (typeof fetch === 'function') {
			return fetch;
		}
		if (typeof window !== 'undefined' && window && typeof window.fetch === 'function') {
			return window.fetch;
		}
		return null;
	}

	function mountYanmagaViewer(viewer, sessionToken) {
		if (!viewer || !viewer.getAttribute) {
			return;
		}
		var slug = viewer.getAttribute('data-fm-yanmaga-slug') || '';
		var rid = viewer.getAttribute('data-fm-yanmaga-rid') || '';
		var cid = viewer.getAttribute('data-fm-yanmaga-cid') || '';
		var permalink = viewer.getAttribute('data-fm-yanmaga-permalink') || '';
		if (!slug || !rid || !cid) {
			return;
		}

		var activeToken = sessionToken || INITIAL_SESSION_TOKEN;
		var fetchFn = getFetchFn();
		if (!activeToken || !fetchFn) {
			renderYanmagaNotice(viewer, '漫画ページの取得に失敗しました。', null, permalink);
			return;
		}

		var existingThumb = viewer.querySelector ? viewer.querySelector('.fm-yanmaga-thumbnail') : null;
		var thumbClone = (existingThumb && typeof existingThumb.cloneNode === 'function')
				? existingThumb.cloneNode(true)
				: null;
		var existingIntro = viewer.querySelector ? viewer.querySelector('.fm-yanmaga-intro') : null;
		var introClone = (existingIntro && typeof existingIntro.cloneNode === 'function')
				? existingIntro.cloneNode(true)
				: null;

		var showStatus = function (text) {
			viewer.innerHTML = '';
			if (thumbClone) {
				viewer.appendChild(thumbClone.cloneNode(true));
			}
			if (introClone) {
				viewer.appendChild(introClone.cloneNode(true));
			}
			var status = document.createElement('p');
			status.className = 'fm-yanmaga-status';
			status.textContent = text;
			viewer.appendChild(status);
			var linkNode = createPermalinkNode(permalink);
			if (linkNode) {
				viewer.appendChild(linkNode);
			}
		};

		showStatus('漫画ページを読み込んでいます…');

		var viewerUrl = VIEWER_ENDPOINT_URL + '?' + buildQueryString({
			session: activeToken,
			slug: slug,
			rid: rid,
			cid: cid
		});

		fetchFn(viewerUrl, { method: 'GET' }).then(function (res) {
			if (!res || typeof res.json !== 'function') {
				throw new Error('viewer_http_error');
			}
			return res.json().then(function (json) {
				return { ok: !!res.ok, data: json };
			});
		}).then(function (result) {
			var data = result && result.data ? result.data : null;
			if (!data || !data.ok || !Array.isArray(data.pages) || data.pages.length === 0) {
				var errCode = data && data.error ? String(data.error) : 'viewer_invalid';
				if (errCode === 'episode_unavailable') {
					renderYanmagaNotice(
						viewer,
						'現在このエピソードはヤンマガWebで有料・ログイン限定または公開終了のため、無料ページを取得できません。',
						null,
						permalink
					);
					return;
				}
				throw new Error(errCode);
			}

			viewer.innerHTML = '';
			var pagesWrap = document.createElement('div');
			pagesWrap.className = 'fm-yanmaga-pages';
			viewer.appendChild(pagesWrap);

			var queue = [];
			var activeCount = 0;
			var UrlApi = typeof URL !== 'undefined'
					? URL
					: (typeof window !== 'undefined' && window && window.URL ? window.URL : null);
			var ImageCtor = typeof Image !== 'undefined'
					? Image
					: (typeof window !== 'undefined' && window && window.Image ? window.Image : null);

			var pumpQueue = function () {
				while (activeCount < MAX_CONCURRENCY && queue.length > 0) {
					var job = queue.shift();
					activeCount++;
					job(function () {
						activeCount--;
						pumpQueue();
					});
				}
			};

			var enqueuePage = function (figure, page, pageNum) {
				if (figure.dataset && figure.dataset.fmYanmagaQueued === '1') {
					return;
				}
				if (figure.dataset) {
					figure.dataset.fmYanmagaQueued = '1';
				}

				var runJob = function (done) {
					figure.innerHTML = '';
					var loading = document.createElement('p');
					loading.className = 'fm-yanmaga-status';
					loading.textContent = 'ページ ' + pageNum + ' を読み込み中…';
					figure.appendChild(loading);

					var onPageFail = function (tokenExpired) {
						if (figure.dataset) {
							delete figure.dataset.fmYanmagaQueued;
						}
						renderYanmagaNotice(
							figure,
							tokenExpired
								? 'ページ ' + pageNum + ' の有効期限が切れました。'
								: 'ページ ' + pageNum + ' の読み込みに失敗しました。',
							function () {
								if (tokenExpired) {
									mountYanmagaViewer(viewer, activeToken);
								} else {
									enqueuePage(figure, page, pageNum);
								}
							},
							permalink
						);
					};

					if (!page || !page.token || !UrlApi || typeof UrlApi.createObjectURL !== 'function' || !ImageCtor) {
						onPageFail(false);
						done();
						return;
					}

					var imageUrl = IMAGE_ENDPOINT_URL + '?' + buildQueryString({
						session: activeToken,
						token: page.token
					});

					fetchFn(imageUrl, { method: 'GET' }).then(function (imgRes) {
						if (!imgRes || !imgRes.ok || typeof imgRes.blob !== 'function') {
							var err = new Error('image_http_error');
							err.status = imgRes ? imgRes.status : 0;
							throw err;
						}
						return imgRes.blob();
					}).then(function (blob) {
						var objUrl = UrlApi.createObjectURL(blob);
						var img = new ImageCtor();
						var finished = false;
						var cleanupUrl = function () {
							if (typeof UrlApi.revokeObjectURL === 'function') {
								UrlApi.revokeObjectURL(objUrl);
							}
						};

						img.onload = function () {
							if (finished) {
								return;
							}
							finished = true;
							try {
								var canvas = unscrambleYanmaga(img, page.ptbl, page.ctbl, 'ページ ' + pageNum);
								if (canvas) {
									figure.innerHTML = '';
									if (figure.style) {
										figure.style.aspectRatio = '';
									}
									figure.appendChild(canvas);
								} else {
									onPageFail(false);
								}
							} catch (e) {
								if (typeof console !== 'undefined' && console && typeof console.warn === 'function') {
									console.warn('ttrss yanmaga: failed to unscramble image', e);
								}
								onPageFail(false);
							} finally {
								cleanupUrl();
								done();
							}
						};

						img.onerror = function () {
							if (finished) {
								return;
							}
							finished = true;
							cleanupUrl();
							onPageFail(false);
							done();
						};

						img.src = objUrl;
					}).catch(function (err) {
						onPageFail(!!(err && err.status === 403));
						done();
					});
				};

				queue.push(runJob);
				pumpQueue();
			};

			var observer = null;
			var figureByIndex = {};
			if (typeof window !== 'undefined' && window && typeof window.IntersectionObserver === 'function') {
				observer = new window.IntersectionObserver(function (entries) {
					for (var idx = 0; idx < entries.length; idx++) {
						var entry = entries[idx];
						if (!entry || !entry.isIntersecting) {
							continue;
						}
						var target = entry.target;
						if (observer && typeof observer.unobserve === 'function') {
							observer.unobserve(target);
						}
						var key = target.getAttribute ? target.getAttribute('data-fm-yanmaga-page') : '';
						var meta = key ? figureByIndex[key] : null;
						if (meta) {
							enqueuePage(meta.figure, meta.page, meta.pageNum);
						}
					}
				}, { rootMargin: '600px 0px' });
			}

			for (var i = 0; i < data.pages.length; i++) {
				(function (page, idx) {
					var pageNum = idx + 1;
					var figure = document.createElement('figure');
					figure.className = 'fm-yanmaga-page';
					figure.setAttribute('data-fm-yanmaga-page', String(pageNum));
					if (page && page.width > 0 && page.height > 0 && figure.style) {
						figure.style.aspectRatio = String(page.width) + ' / ' + String(page.height);
					}
					var placeholder = document.createElement('p');
					placeholder.className = 'fm-yanmaga-status';
					placeholder.textContent = 'ページ ' + pageNum + ' を待機中…';
					figure.appendChild(placeholder);
					pagesWrap.appendChild(figure);

					figureByIndex[String(pageNum)] = {
						figure: figure,
						page: page,
						pageNum: pageNum
					};
					if (observer && typeof observer.observe === 'function') {
						observer.observe(figure);
					} else {
						enqueuePage(figure, page, pageNum);
					}
				})(data.pages[i], i);
			}

			var footerLink = createPermalinkNode(permalink);
			if (footerLink) {
				viewer.appendChild(footerLink);
			}
		}).catch(function () {
			renderYanmagaNotice(
				viewer,
				'漫画ページの取得に失敗しました。',
				function () {
					mountYanmagaViewer(viewer, activeToken);
				},
				permalink
			);
		});
	}

	function renderYanmagaViewers(root, explicitSessionToken) {
		var container = root || (typeof document !== 'undefined' ? document : null);
		if (!container || typeof container.querySelectorAll !== 'function') {
			return;
		}
		var viewers = container.querySelectorAll(
			'.fm-yanmaga-viewer[data-fm-yanmaga-slug][data-fm-yanmaga-rid][data-fm-yanmaga-cid]'
		);
		var token = explicitSessionToken || INITIAL_SESSION_TOKEN;
		for (var i = 0; i < viewers.length; i++) {
			var viewer = viewers[i];
			if (viewer.dataset && viewer.dataset.fmYanmagaAndroidAttached) {
				continue;
			}
			if (viewer.dataset) {
				viewer.dataset.fmYanmagaAndroidAttached = '1';
			}
			mountYanmagaViewer(viewer, token);
		}
	}

	var testHost = typeof globalThis !== 'undefined'
			? globalThis
			: (typeof window !== 'undefined' ? window : null);
	if (testHost) {
		testHost.__ttrssYanmagaTest = {
			speedBinbParseF: speedBinbParseF,
			speedBinbDecodeAlphaCoord: speedBinbDecodeAlphaCoord,
			speedBinbParseA: speedBinbParseA,
			speedBinbCalcDescramble: speedBinbCalcDescramble,
			unscrambleYanmaga: unscrambleYanmaga,
			createPermalinkNode: createPermalinkNode,
			renderYanmagaNotice: renderYanmagaNotice,
			mountYanmagaViewer: mountYanmagaViewer,
			renderYanmagaViewers: renderYanmagaViewers
		};
	}

	if (typeof document !== 'undefined' && document) {
		if (document.readyState === 'loading' && typeof document.addEventListener === 'function') {
			document.addEventListener('DOMContentLoaded', function () {
				renderYanmagaViewers(document);
			});
		} else {
			renderYanmagaViewers(document);
		}
	}
})();
