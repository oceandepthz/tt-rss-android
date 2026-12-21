/**
 * Android WebView 向けのニコニコ漫画（manga.nicovideo.jp / seiga.nicovideo.jp）ビューアーレンダラー。
 * 仮想エンドポイント経由でオンデマンド JSON API 解決・8 バイト周期 XOR 復号済み画像取得を行う。
 */
(function () {
	'use strict';

	var VIEWER_ENDPOINT_URL = 'https://appassets.androidplatform.net/nicomanga/viewer';
	var IMAGE_ENDPOINT_URL = 'https://appassets.androidplatform.net/nicomanga/image';
	var MAX_CONCURRENCY = 3;
	var POSITIVE_EID_PATTERN = /^[1-9][0-9]{0,9}$/;

	var TRACKED_VIEWERS = [];
	var pagehideBound = false;

	function extractInitialSessionToken() {
		if (typeof document === 'undefined') {
			return '';
		}
		var scriptEl = document.currentScript;
		if (!scriptEl && typeof document.querySelector === 'function') {
			scriptEl = document.querySelector('script[data-nicomanga-session]');
		}
		if (!scriptEl || typeof scriptEl.getAttribute !== 'function') {
			return '';
		}
		var token = scriptEl.getAttribute('data-nicomanga-session') || '';
		if (typeof scriptEl.removeAttribute === 'function') {
			scriptEl.removeAttribute('data-nicomanga-session');
		}
		return token;
	}

	var INITIAL_SESSION_TOKEN = extractInitialSessionToken();

	function getUrlApi() {
		if (typeof URL !== 'undefined') {
			return URL;
		}
		if (typeof window !== 'undefined' && window && window.URL) {
			return window.URL;
		}
		return null;
	}

	function getImageCtor() {
		if (typeof Image !== 'undefined') {
			return Image;
		}
		if (typeof window !== 'undefined' && window && window.Image) {
			return window.Image;
		}
		return null;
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

	function createPermalinkNode(permalink) {
		if (!permalink || !/^https?:\/\//i.test(permalink)) {
			return null;
		}
		var p = document.createElement('p');
		p.className = 'fm-nicomanga-fallback-link';
		var a = document.createElement('a');
		a.setAttribute('href', permalink);
		a.setAttribute('target', '_blank');
		a.setAttribute('rel', 'noopener noreferrer');
		a.textContent = 'ニコニコ漫画で読む';
		p.appendChild(a);
		return p;
	}

	function unavailableMessageFor(httpStatus, errorCode, price) {
		var priceText = (typeof price === 'number' && price > 0) ? ('（' + price + 'コイン）') : '';
		if (errorCode === 'PUBLICATION_FINISHED') {
			return 'このエピソードはニコニコ漫画での公開が終了しています。';
		}
		if (errorCode === 'NOT_FOUND' || httpStatus === 404 || httpStatus === 410) {
			return 'このエピソードは削除されたか、存在しません。';
		}
		if (errorCode === 'PRE_SELLING') {
			return 'このエピソードは先読み有料配信中' + priceText + 'のため、未ログイン状態では閲覧できません。';
		}
		if (errorCode === 'NOT_PURCHASED') {
			return 'このエピソードは有料・アプリ限定配信' + priceText + 'のため、未ログイン状態では閲覧できません。';
		}
		if (httpStatus === 401) {
			return 'このエピソードの閲覧にはニコニコ漫画へのログインが必要です。';
		}
		return 'このエピソードは現在未ログイン状態では閲覧できません。';
	}

	function renderNicoMangaNotice(container, messageText, onRetry, permalink) {
		container.innerHTML = '';
		if (container.style) {
			container.style.aspectRatio = '';
		}
		var msg = document.createElement('p');
		msg.className = 'fm-nicomanga-notice';
		msg.textContent = messageText;
		container.appendChild(msg);

		if (typeof onRetry === 'function') {
			var btn = document.createElement('button');
			btn.setAttribute('type', 'button');
			btn.className = 'fm-nicomanga-retry';
			btn.textContent = '再読み込み';
			btn.addEventListener('click', onRetry);
			container.appendChild(btn);
		}

		var linkNode = createPermalinkNode(permalink);
		if (linkNode) {
			container.appendChild(linkNode);
		}
	}

	function revokeViewerUrls(viewer) {
		if (!viewer || !Array.isArray(viewer._fmNicoMangaUrls)) {
			return;
		}
		var UrlApi = getUrlApi();
		if (UrlApi && typeof UrlApi.revokeObjectURL === 'function') {
			for (var i = 0; i < viewer._fmNicoMangaUrls.length; i++) {
				try {
					UrlApi.revokeObjectURL(viewer._fmNicoMangaUrls[i]);
				} catch (e) {
					// 解放済み URL の例外は無視する
				}
			}
		}
		viewer._fmNicoMangaUrls = [];
	}

	function revokeSingleUrl(viewer, objUrl) {
		if (!objUrl) {
			return;
		}
		var UrlApi = getUrlApi();
		if (UrlApi && typeof UrlApi.revokeObjectURL === 'function') {
			try {
				UrlApi.revokeObjectURL(objUrl);
			} catch (e) {
				// 無視
			}
		}
		if (viewer && Array.isArray(viewer._fmNicoMangaUrls)) {
			var idx = viewer._fmNicoMangaUrls.indexOf(objUrl);
			if (idx !== -1) {
				viewer._fmNicoMangaUrls.splice(idx, 1);
			}
		}
	}

	function ensurePagehideListener() {
		if (pagehideBound) {
			return;
		}
		if (typeof window === 'undefined' || !window || typeof window.addEventListener !== 'function') {
			return;
		}
		pagehideBound = true;
		window.addEventListener('pagehide', function () {
			for (var i = 0; i < TRACKED_VIEWERS.length; i++) {
				revokeViewerUrls(TRACKED_VIEWERS[i]);
			}
		});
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

	function mountNicoMangaViewer(viewer, sessionToken) {
		if (!viewer || !viewer.getAttribute) {
			return;
		}
		var eid = viewer.getAttribute('data-fm-nicomanga-eid') || '';
		var permalink = viewer.getAttribute('data-fm-nicomanga-permalink') || '';
		if (!POSITIVE_EID_PATTERN.test(eid)) {
			return;
		}

		// 再マウント時は前回の blob URL を確実に解放する
		revokeViewerUrls(viewer);
		viewer._fmNicoMangaUrls = [];
		if (TRACKED_VIEWERS.indexOf(viewer) === -1) {
			TRACKED_VIEWERS.push(viewer);
		}
		ensurePagehideListener();

		var mountGeneration = (viewer._fmNicoMangaGen || 0) + 1;
		viewer._fmNicoMangaGen = mountGeneration;

		var activeToken = sessionToken || INITIAL_SESSION_TOKEN;
		var fetchFn = getFetchFn();
		if (!activeToken || !fetchFn) {
			renderNicoMangaNotice(viewer, 'ニコニコ漫画のページ読み込みに失敗しました。', null, permalink);
			return;
		}

		viewer.innerHTML = '';
		var status = document.createElement('p');
		status.className = 'fm-nicomanga-status';
		status.textContent = 'ニコニコ漫画ビューアーを読み込んでいます…';
		viewer.appendChild(status);
		var initialLink = createPermalinkNode(permalink);
		if (initialLink) {
			viewer.appendChild(initialLink);
		}

		var viewerUrl = VIEWER_ENDPOINT_URL + '?' + buildQueryString({
			session: activeToken,
			eid: eid
		});

		fetchFn(viewerUrl, { method: 'GET' }).then(function (res) {
			if (!res || typeof res.json !== 'function') {
				throw new Error('viewer_http_error');
			}
			return res.json().then(function (json) {
				return { ok: !!res.ok, data: json };
			});
		}).then(function (result) {
			if (viewer._fmNicoMangaGen !== mountGeneration) {
				return;
			}
			var data = result && result.data ? result.data : null;
			if (!data || !data.ok || !Array.isArray(data.pages) || data.pages.length === 0) {
				var errCode = data && data.error ? String(data.error) : 'viewer_invalid';
				if (errCode === 'episode_unavailable') {
					var httpStatus = (data && typeof data.httpStatus === 'number') ? data.httpStatus : 0;
					var apiErrorCode = (data && typeof data.errorCode === 'string') ? data.errorCode : '';
					var price = (data && typeof data.price === 'number') ? data.price : 0;
					renderNicoMangaNotice(
						viewer,
						unavailableMessageFor(httpStatus, apiErrorCode, price),
						null,
						permalink
					);
					return;
				}
				throw new Error(errCode);
			}

			viewer.innerHTML = '';
			var pagesWrap = document.createElement('div');
			pagesWrap.className = 'fm-nicomanga-pages';
			viewer.appendChild(pagesWrap);

			var queue = [];
			var activeCount = 0;
			var UrlApi = getUrlApi();
			var ImageCtor = getImageCtor();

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
				if (figure.dataset && figure.dataset.fmNicoMangaQueued === '1') {
					return;
				}
				if (figure.dataset) {
					figure.dataset.fmNicoMangaQueued = '1';
				}

				var runJob = function (done) {
					if (viewer._fmNicoMangaGen !== mountGeneration) {
						done();
						return;
					}

					figure.innerHTML = '';
					var loading = document.createElement('p');
					loading.className = 'fm-nicomanga-status';
					loading.textContent = 'ページ ' + pageNum + ' を読み込み中…';
					figure.appendChild(loading);

					var onPageFail = function (tokenExpired) {
						if (figure.dataset) {
							delete figure.dataset.fmNicoMangaQueued;
						}
						renderNicoMangaNotice(
							figure,
							tokenExpired
								? 'ページ ' + pageNum + ' の有効期限が切れました。'
								: 'ページ ' + pageNum + ' の読み込みに失敗しました。',
							function () {
								if (tokenExpired) {
									mountNicoMangaViewer(viewer, activeToken);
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
						if (viewer._fmNicoMangaGen !== mountGeneration) {
							done();
							return;
						}

						var objUrl = UrlApi.createObjectURL(blob);
						viewer._fmNicoMangaUrls.push(objUrl);

						var img = new ImageCtor();
						img.className = 'fm-nicomanga-img';
						img.alt = (page.alt && typeof page.alt === 'string')
								? page.alt
								: ('ページ ' + pageNum);
						img.setAttribute('loading', 'lazy');
						img.setAttribute('decoding', 'async');
						if (typeof page.width === 'number' && page.width > 0) {
							img.setAttribute('width', String(page.width));
						}
						if (typeof page.height === 'number' && page.height > 0) {
							img.setAttribute('height', String(page.height));
						}

						var finished = false;
						img.onload = function () {
							if (finished) {
								return;
							}
							finished = true;
							if (viewer._fmNicoMangaGen !== mountGeneration) {
								revokeSingleUrl(viewer, objUrl);
								done();
								return;
							}
							figure.innerHTML = '';
							if (figure.style) {
								figure.style.aspectRatio = '';
							}
							figure.appendChild(img);
							done();
						};

						img.onerror = function () {
							if (finished) {
								return;
							}
							finished = true;
							revokeSingleUrl(viewer, objUrl);
							if (viewer._fmNicoMangaGen === mountGeneration) {
								onPageFail(false);
							}
							done();
						};

						img.src = objUrl;
					}).catch(function (err) {
						if (viewer._fmNicoMangaGen === mountGeneration) {
							onPageFail(!!(err && err.status === 403));
						}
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
						var key = target.getAttribute ? target.getAttribute('data-fm-nicomanga-page') : '';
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
					figure.className = 'fm-nicomanga-page';
					figure.setAttribute('data-fm-nicomanga-page', String(pageNum));
					if (page && page.width > 0 && page.height > 0 && figure.style) {
						figure.style.aspectRatio = String(page.width) + ' / ' + String(page.height);
					}
					var placeholder = document.createElement('p');
					placeholder.className = 'fm-nicomanga-status';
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
			if (viewer._fmNicoMangaGen !== mountGeneration) {
				return;
			}
			renderNicoMangaNotice(
				viewer,
				'ニコニコ漫画のページ読み込みに失敗しました。',
				function () {
					mountNicoMangaViewer(viewer, activeToken);
				},
				permalink
			);
		});
	}

	function renderNicoMangaViewers(root, explicitSessionToken) {
		var container = root || (typeof document !== 'undefined' ? document : null);
		if (!container || typeof container.querySelectorAll !== 'function') {
			return;
		}
		var viewers = container.querySelectorAll(
			'.fm-nicomanga-viewer[data-fm-nicomanga-eid]'
		);
		var token = explicitSessionToken || INITIAL_SESSION_TOKEN;
		for (var i = 0; i < viewers.length; i++) {
			var viewer = viewers[i];
			if (viewer.dataset && viewer.dataset.fmNicoMangaAndroidAttached) {
				continue;
			}
			if (viewer.dataset) {
				viewer.dataset.fmNicoMangaAndroidAttached = '1';
			}
			mountNicoMangaViewer(viewer, token);
		}
	}

	var testHost = typeof globalThis !== 'undefined'
			? globalThis
			: (typeof window !== 'undefined' ? window : null);
	if (testHost) {
		testHost.__ttrssNicoMangaTest = {
			createPermalinkNode: createPermalinkNode,
			unavailableMessageFor: unavailableMessageFor,
			renderNicoMangaNotice: renderNicoMangaNotice,
			revokeViewerUrls: revokeViewerUrls,
			mountNicoMangaViewer: mountNicoMangaViewer,
			renderNicoMangaViewers: renderNicoMangaViewers
		};
	}

	if (typeof document !== 'undefined' && document) {
		if (document.readyState === 'loading' && typeof document.addEventListener === 'function') {
			document.addEventListener('DOMContentLoaded', function () {
				renderNicoMangaViewers(document);
			});
		} else {
			renderNicoMangaViewers(document);
		}
	}
})();
