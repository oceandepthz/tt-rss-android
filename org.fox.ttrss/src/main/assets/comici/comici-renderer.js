(function () {
	'use strict';

	var CONTENTS_ENDPOINT_URL = 'https://appassets.androidplatform.net/comici/contents';
	var IMAGE_ENDPOINT_URL = 'https://appassets.androidplatform.net/comici/image';
	var MAX_CONCURRENCY = 3;

	function extractInitialSessionToken() {
		if (typeof document === 'undefined') {
			return '';
		}
		var scriptEl = document.currentScript;
		if (!scriptEl && typeof document.querySelector === 'function') {
			scriptEl = document.querySelector('script[data-comici-session]');
		}
		if (!scriptEl || typeof scriptEl.getAttribute !== 'function') {
			return '';
		}
		var token = scriptEl.getAttribute('data-comici-session') || '';
		if (typeof scriptEl.removeAttribute === 'function') {
			scriptEl.removeAttribute('data-comici-session');
		}
		return token;
	}

	var INITIAL_SESSION_TOKEN = extractInitialSessionToken();

	/**
	 * Comici ビューアーの 4x4 スクランブル順列（長さ 16・0〜15 重複なし）を検証して返す。
	 */
	function parseComiciScramble(raw) {
		var arr = raw;
		if (typeof raw === 'string') {
			try {
				arr = JSON.parse(raw);
			} catch (e) {
				return null;
			}
		}
		if (!Array.isArray(arr) || arr.length !== 16) {
			return null;
		}
		var seen = {};
		var out = [];
		for (var i = 0; i < 16; i++) {
			var v = arr[i];
			if (typeof v !== 'number' || !isFinite(v) || Math.floor(v) !== v || v < 0 || v > 15) {
				return null;
			}
			if (Object.prototype.hasOwnProperty.call(seen, String(v))) {
				return null;
			}
			seen[String(v)] = true;
			out.push(v);
		}
		return out;
	}

	/**
	 * Comici 4x4 スクランブル画像（列優先: u = col * 4 + row）を canvas へ復元描画する。
	 */
	function unscrambleComici4x4(img, scramble, altText) {
		var perm = parseComiciScramble(scramble);
		if (!perm) {
			return null;
		}

		var w = img && img.naturalWidth ? img.naturalWidth : 0;
		var h = img && img.naturalHeight ? img.naturalHeight : 0;
		if (w <= 0 || h <= 0) {
			return null;
		}

		var tileW = Math.floor(w / 4);
		var tileH = Math.floor(h / 4);
		var canvas = document.createElement('canvas');
		canvas.width = w;
		canvas.height = h;
		canvas.className = 'fm-comici-canvas';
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
		// 右端・下端の端数ピクセルを保持するため全体を描画してから 4x4 タイルを復元コピーする
		ctx.drawImage(img, 0, 0, w, h, 0, 0, w, h);
		if (tileW > 0 && tileH > 0) {
			for (var col = 0; col < 4; col++) {
				for (var row = 0; row < 4; row++) {
					var u = col * 4 + row;
					var k = perm[u];
					var srcCol = Math.floor(k / 4);
					var srcRow = k % 4;
					ctx.drawImage(
						img,
						tileW * srcCol, tileH * srcRow, tileW, tileH,
						tileW * col, tileH * row, tileW, tileH
					);
				}
			}
		}
		return canvas;
	}

	function createPermalinkNode(permalink) {
		if (!permalink || !/^https?:\/\//i.test(permalink)) {
			return null;
		}
		var p = document.createElement('p');
		p.className = 'fm-comici-fallback-link';
		var a = document.createElement('a');
		a.setAttribute('href', permalink);
		a.setAttribute('target', '_blank');
		a.setAttribute('rel', 'noopener noreferrer');
		a.textContent = '元ページで読む';
		p.appendChild(a);
		return p;
	}

	function renderComiciMessage(container, messageText, onRetry, permalink) {
		container.innerHTML = '';
		if (container.style) {
			container.style.aspectRatio = '';
		}
		var msg = document.createElement('p');
		msg.className = 'fm-comici-notice';
		msg.textContent = messageText;
		container.appendChild(msg);

		if (typeof onRetry === 'function') {
			var btn = document.createElement('button');
			btn.setAttribute('type', 'button');
			btn.className = 'fm-comici-retry';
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

	function mountComiciViewer(viewer, sessionToken) {
		if (!viewer || !viewer.getAttribute) {
			return;
		}
		var vid = viewer.getAttribute('data-fm-comici-vid') || '';
		var api = viewer.getAttribute('data-fm-comici-api') || '';
		var cid = viewer.getAttribute('data-fm-comici-cid') || '';
		var permalink = viewer.getAttribute('data-fm-comici-permalink') || '';
		if (!vid || !api) {
			return;
		}

		var activeToken = sessionToken || INITIAL_SESSION_TOKEN;
		var fetchFn = getFetchFn();
		if (!activeToken || !fetchFn) {
			renderComiciMessage(viewer, '漫画ページの取得に失敗しました。', null, permalink);
			return;
		}

		var showStatus = function (text) {
			viewer.innerHTML = '';
			var status = document.createElement('p');
			status.className = 'fm-comici-status';
			status.textContent = text;
			viewer.appendChild(status);
			var linkNode = createPermalinkNode(permalink);
			if (linkNode) {
				viewer.appendChild(linkNode);
			}
		};

		showStatus('漫画ページを読み込んでいます…');

		var contentsUrl = CONTENTS_ENDPOINT_URL + '?' + buildQueryString({
			session: activeToken,
			api: api,
			vid: vid,
			cid: cid
		});

		fetchFn(contentsUrl, { method: 'GET' }).then(function (res) {
			if (!res || !res.ok || typeof res.json !== 'function') {
				throw new Error('contents_http_error');
			}
			return res.json();
		}).then(function (data) {
			if (!data || !data.ok || !Array.isArray(data.pages) || data.pages.length === 0) {
				throw new Error('contents_invalid');
			}

			viewer.innerHTML = '';
			var pagesWrap = document.createElement('div');
			pagesWrap.className = 'fm-comici-pages';
			viewer.appendChild(pagesWrap);

			var queue = [];
			var activeCount = 0;
			var UrlApi = typeof URL !== 'undefined' ? URL : (typeof window !== 'undefined' && window && window.URL ? window.URL : null);
			var ImageCtor = typeof Image !== 'undefined' ? Image : (typeof window !== 'undefined' && window && window.Image ? window.Image : null);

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
				if (figure.dataset && figure.dataset.fmComiciQueued === '1') {
					return;
				}
				if (figure.dataset) {
					figure.dataset.fmComiciQueued = '1';
				}

				var runJob = function (done) {
					figure.innerHTML = '';
					var loading = document.createElement('p');
					loading.className = 'fm-comici-status';
					loading.textContent = 'ページ ' + pageNum + ' を読み込み中…';
					figure.appendChild(loading);

					var onPageFail = function () {
						if (figure.dataset) {
							delete figure.dataset.fmComiciQueued;
						}
						renderComiciMessage(
							figure,
							'ページ ' + pageNum + ' の読み込みに失敗しました。',
							function () {
								enqueuePage(figure, page, pageNum);
							},
							permalink
						);
					};

					if (!page || !page.token || !UrlApi || typeof UrlApi.createObjectURL !== 'function' || !ImageCtor) {
						onPageFail();
						done();
						return;
					}

					var imageUrl = IMAGE_ENDPOINT_URL + '?' + buildQueryString({
						session: activeToken,
						token: page.token
					});

					fetchFn(imageUrl, { method: 'GET' }).then(function (imgRes) {
						if (!imgRes || !imgRes.ok || typeof imgRes.blob !== 'function') {
							throw new Error('image_http_error');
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
								var canvas = unscrambleComici4x4(img, page.scramble, 'ページ ' + pageNum);
								if (canvas) {
									figure.innerHTML = '';
									if (figure.style) {
										figure.style.aspectRatio = '';
									}
									figure.appendChild(canvas);
								} else {
									onPageFail();
								}
							} catch (e) {
								if (typeof console !== 'undefined' && console && typeof console.warn === 'function') {
									console.warn('ttrss comici: failed to unscramble image', e);
								}
								onPageFail();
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
							onPageFail();
							done();
						};

						img.src = objUrl;
					}).catch(function () {
						onPageFail();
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
						var key = target.getAttribute ? target.getAttribute('data-fm-comici-page') : '';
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
					figure.className = 'fm-comici-page';
					figure.setAttribute('data-fm-comici-page', String(pageNum));
					if (page && page.width > 0 && page.height > 0 && figure.style) {
						figure.style.aspectRatio = String(page.width) + ' / ' + String(page.height);
					}
					var placeholder = document.createElement('p');
					placeholder.className = 'fm-comici-status';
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
		}).catch(function () {
			renderComiciMessage(
				viewer,
				'漫画ページの取得に失敗しました。',
				function () {
					mountComiciViewer(viewer, activeToken);
				},
				permalink
			);
		});
	}

	function renderComiciViewers(root, explicitSessionToken) {
		var container = root || (typeof document !== 'undefined' ? document : null);
		if (!container || typeof container.querySelectorAll !== 'function') {
			return;
		}
		var viewers = container.querySelectorAll('.fm-comici-viewer[data-fm-comici-vid][data-fm-comici-api]');
		var token = explicitSessionToken || INITIAL_SESSION_TOKEN;
		for (var i = 0; i < viewers.length; i++) {
			var viewer = viewers[i];
			if (viewer.dataset && viewer.dataset.fmComiciAndroidAttached) {
				continue;
			}
			if (viewer.dataset) {
				viewer.dataset.fmComiciAndroidAttached = '1';
			}
			mountComiciViewer(viewer, token);
		}
	}

	if (typeof window !== 'undefined' && window) {
		window.__ttrssComiciTest = {
			parseComiciScramble: parseComiciScramble,
			unscrambleComici4x4: unscrambleComici4x4,
			createPermalinkNode: createPermalinkNode,
			renderComiciMessage: renderComiciMessage,
			mountComiciViewer: mountComiciViewer,
			renderComiciViewers: renderComiciViewers
		};
	}

	if (typeof document !== 'undefined' && document) {
		if (document.readyState === 'loading' && typeof document.addEventListener === 'function') {
			document.addEventListener('DOMContentLoaded', function () {
				renderComiciViewers(document);
			});
		} else {
			renderComiciViewers(document);
		}
	}
})();
