/**
 * Android WebView 向けの COMIC FUZ（comic-fuz.com）ビューアーレンダラー。
 * 仮想エンドポイント経由でオンデマンド Protobuf API 解決・fuz_image_token Cookie 連携・
 * AES-256-CBC 復号済み画像取得を行う。
 */
(function () {
	'use strict';

	var VIEWER_ENDPOINT_URL = 'https://appassets.androidplatform.net/comicfuz/viewer';
	var IMAGE_ENDPOINT_URL = 'https://appassets.androidplatform.net/comicfuz/image';
	var MAX_CONCURRENCY = 3;
	var POSITIVE_CID_PATTERN = /^[1-9][0-9]{0,9}$/;

	var TRACKED_VIEWERS = [];
	var pagehideBound = false;

	function extractInitialSessionToken() {
		if (typeof document === 'undefined') {
			return '';
		}
		var scriptEl = document.currentScript;
		if (!scriptEl && typeof document.querySelector === 'function') {
			scriptEl = document.querySelector('script[data-comicfuz-session]');
		}
		if (!scriptEl || typeof scriptEl.getAttribute !== 'function') {
			return '';
		}
		var token = scriptEl.getAttribute('data-comicfuz-session') || '';
		if (typeof scriptEl.removeAttribute === 'function') {
			scriptEl.removeAttribute('data-comicfuz-session');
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
		p.className = 'fm-comicfuz-fallback-link';
		var a = document.createElement('a');
		a.setAttribute('href', permalink);
		a.setAttribute('target', '_blank');
		a.setAttribute('rel', 'noopener noreferrer');
		a.textContent = '元ページで読む';
		p.appendChild(a);
		return p;
	}

	function unavailableMessageForStatus(httpStatus) {
		if (httpStatus === 401) {
			return 'このエピソードの閲覧には COMIC FUZ へのログインが必要です。元ページでご確認ください。';
		}
		if (httpStatus === 402) {
			return 'このエピソードは COMIC FUZ 上で有料・ポイント／チケットが必要なため表示できません。元ページでご確認ください。';
		}
		if (httpStatus === 403) {
			return 'このエピソードは現在アクセスが制限されているため表示できません。元ページでご確認ください。';
		}
		if (httpStatus === 404 || httpStatus === 410) {
			return 'このエピソードは公開終了または見つかりませんでした。';
		}
		return 'このエピソードは現在 COMIC FUZ 上で無料閲覧できないため表示できません。元ページでご確認ください。';
	}

	function renderComicFuzNotice(container, messageText, onRetry, permalink) {
		container.innerHTML = '';
		if (container.style) {
			container.style.aspectRatio = '';
		}
		var msg = document.createElement('p');
		msg.className = 'fm-comicfuz-notice';
		msg.textContent = messageText;
		container.appendChild(msg);

		if (typeof onRetry === 'function') {
			var btn = document.createElement('button');
			btn.setAttribute('type', 'button');
			btn.className = 'fm-comicfuz-retry';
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
		if (!viewer || !Array.isArray(viewer._fmComicFuzUrls)) {
			return;
		}
		var UrlApi = getUrlApi();
		if (UrlApi && typeof UrlApi.revokeObjectURL === 'function') {
			for (var i = 0; i < viewer._fmComicFuzUrls.length; i++) {
				try {
					UrlApi.revokeObjectURL(viewer._fmComicFuzUrls[i]);
				} catch (e) {
					// 解放済み URL の例外は無視する
				}
			}
		}
		viewer._fmComicFuzUrls = [];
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
		if (viewer && Array.isArray(viewer._fmComicFuzUrls)) {
			var idx = viewer._fmComicFuzUrls.indexOf(objUrl);
			if (idx !== -1) {
				viewer._fmComicFuzUrls.splice(idx, 1);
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

	function mountComicFuzViewer(viewer, sessionToken) {
		if (!viewer || !viewer.getAttribute) {
			return;
		}
		var cid = viewer.getAttribute('data-fm-comicfuz-cid') || '';
		var permalink = viewer.getAttribute('data-fm-comicfuz-permalink') || '';
		if (!POSITIVE_CID_PATTERN.test(cid)) {
			return;
		}

		// 再マウント時は前回の blob URL を確実に解放する
		revokeViewerUrls(viewer);
		viewer._fmComicFuzUrls = [];
		if (TRACKED_VIEWERS.indexOf(viewer) === -1) {
			TRACKED_VIEWERS.push(viewer);
		}
		ensurePagehideListener();

		var mountGeneration = (viewer._fmComicFuzGen || 0) + 1;
		viewer._fmComicFuzGen = mountGeneration;

		var activeToken = sessionToken || INITIAL_SESSION_TOKEN;
		var fetchFn = getFetchFn();
		if (!activeToken || !fetchFn) {
			renderComicFuzNotice(viewer, 'COMIC FUZ 漫画ページの読み込みに失敗しました。', null, permalink);
			return;
		}

		if (viewer._fmComicFuzThumbClone === undefined) {
			var existingThumb = viewer.querySelector ? viewer.querySelector('.fm-comicfuz-thumbnail') : null;
			viewer._fmComicFuzThumbClone =
					(existingThumb && typeof existingThumb.cloneNode === 'function')
							? existingThumb.cloneNode(true)
							: null;
		}

		var showStatus = function (text) {
			viewer.innerHTML = '';
			if (viewer._fmComicFuzThumbClone) {
				viewer.appendChild(viewer._fmComicFuzThumbClone.cloneNode(true));
			}
			var status = document.createElement('p');
			status.className = 'fm-comicfuz-status';
			status.textContent = text;
			viewer.appendChild(status);
			var linkNode = createPermalinkNode(permalink);
			if (linkNode) {
				viewer.appendChild(linkNode);
			}
		};

		showStatus('COMIC FUZ 漫画ページを読み込んでいます…');

		var viewerUrl = VIEWER_ENDPOINT_URL + '?' + buildQueryString({
			session: activeToken,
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
			if (viewer._fmComicFuzGen !== mountGeneration) {
				return;
			}
			var data = result && result.data ? result.data : null;
			if (!data || !data.ok || !Array.isArray(data.pages) || data.pages.length === 0) {
				var errCode = data && data.error ? String(data.error) : 'viewer_invalid';
				if (errCode === 'episode_unavailable') {
					var httpStatus = (data && typeof data.httpStatus === 'number') ? data.httpStatus : 0;
					renderComicFuzNotice(
						viewer,
						unavailableMessageForStatus(httpStatus),
						null,
						permalink
					);
					return;
				}
				throw new Error(errCode);
			}

			viewer.innerHTML = '';
			var pagesWrap = document.createElement('div');
			pagesWrap.className = 'fm-comicfuz-pages';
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
				if (figure.dataset && figure.dataset.fmComicFuzQueued === '1') {
					return;
				}
				if (figure.dataset) {
					figure.dataset.fmComicFuzQueued = '1';
				}

				var runJob = function (done) {
					if (viewer._fmComicFuzGen !== mountGeneration) {
						done();
						return;
					}

					figure.innerHTML = '';
					var loading = document.createElement('p');
					loading.className = 'fm-comicfuz-status';
					loading.textContent = 'ページ ' + pageNum + ' を読み込み中…';
					figure.appendChild(loading);

					var onPageFail = function (tokenExpired) {
						if (figure.dataset) {
							delete figure.dataset.fmComicFuzQueued;
						}
						renderComicFuzNotice(
							figure,
							tokenExpired
								? 'ページ ' + pageNum + ' の有効期限が切れました。'
								: 'ページ ' + pageNum + ' の読み込みに失敗しました。',
							function () {
								if (tokenExpired) {
									mountComicFuzViewer(viewer, activeToken);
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
						if (viewer._fmComicFuzGen !== mountGeneration) {
							done();
							return;
						}

						var objUrl = UrlApi.createObjectURL(blob);
						viewer._fmComicFuzUrls.push(objUrl);

						var img = new ImageCtor();
						img.className = 'fm-comicfuz-img';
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
							if (viewer._fmComicFuzGen !== mountGeneration) {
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
							if (viewer._fmComicFuzGen === mountGeneration) {
								onPageFail(false);
							}
							done();
						};

						img.src = objUrl;
					}).catch(function (err) {
						if (viewer._fmComicFuzGen === mountGeneration) {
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
						var key = target.getAttribute ? target.getAttribute('data-fm-comicfuz-page') : '';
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
					figure.className = 'fm-comicfuz-page';
					figure.setAttribute('data-fm-comicfuz-page', String(pageNum));
					if (page && page.width > 0 && page.height > 0 && figure.style) {
						figure.style.aspectRatio = String(page.width) + ' / ' + String(page.height);
					}
					var placeholder = document.createElement('p');
					placeholder.className = 'fm-comicfuz-status';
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
			if (viewer._fmComicFuzGen !== mountGeneration) {
				return;
			}
			renderComicFuzNotice(
				viewer,
				'COMIC FUZ 漫画ページの読み込みに失敗しました。',
				function () {
					mountComicFuzViewer(viewer, activeToken);
				},
				permalink
			);
		});
	}

	function renderComicFuzViewers(root, explicitSessionToken) {
		var container = root || (typeof document !== 'undefined' ? document : null);
		if (!container || typeof container.querySelectorAll !== 'function') {
			return;
		}
		var viewers = container.querySelectorAll(
			'.fm-comicfuz-viewer[data-fm-comicfuz-cid]'
		);
		var token = explicitSessionToken || INITIAL_SESSION_TOKEN;
		for (var i = 0; i < viewers.length; i++) {
			var viewer = viewers[i];
			if (viewer.dataset && viewer.dataset.fmComicFuzAndroidAttached) {
				continue;
			}
			if (viewer.dataset) {
				viewer.dataset.fmComicFuzAndroidAttached = '1';
			}
			mountComicFuzViewer(viewer, token);
		}
	}

	var testHost = typeof globalThis !== 'undefined'
			? globalThis
			: (typeof window !== 'undefined' ? window : null);
	if (testHost) {
		testHost.__ttrssComicFuzTest = {
			createPermalinkNode: createPermalinkNode,
			unavailableMessageForStatus: unavailableMessageForStatus,
			renderComicFuzNotice: renderComicFuzNotice,
			revokeViewerUrls: revokeViewerUrls,
			mountComicFuzViewer: mountComicFuzViewer,
			renderComicFuzViewers: renderComicFuzViewers
		};
	}

	if (typeof document !== 'undefined' && document) {
		if (document.readyState === 'loading' && typeof document.addEventListener === 'function') {
			document.addEventListener('DOMContentLoaded', function () {
				renderComicFuzViewers(document);
			});
		} else {
			renderComicFuzViewers(document);
		}
	}
})();
