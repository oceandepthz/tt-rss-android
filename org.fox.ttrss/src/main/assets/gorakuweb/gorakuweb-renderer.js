/**
 * Android WebView 向けのゴラクWeb（gorakuweb.com）ビューアーレンダラー。
 * 仮想エンドポイント経由でオンデマンド Next.js RSC 解決・AES-128-CBC 復号済み画像取得を行う。
 */
(function () {
	'use strict';

	var VIEWER_ENDPOINT_URL = 'https://appassets.androidplatform.net/gorakuweb/viewer';
	var IMAGE_ENDPOINT_URL = 'https://appassets.androidplatform.net/gorakuweb/image';
	var MAX_CONCURRENCY = 3;

	var TRACKED_VIEWERS = [];
	var pagehideBound = false;

	function extractInitialSessionToken() {
		if (typeof document === 'undefined') {
			return '';
		}
		var scriptEl = document.currentScript;
		if (!scriptEl && typeof document.querySelector === 'function') {
			scriptEl = document.querySelector('script[data-gorakuweb-session]');
		}
		if (!scriptEl || typeof scriptEl.getAttribute !== 'function') {
			return '';
		}
		var token = scriptEl.getAttribute('data-gorakuweb-session') || '';
		if (typeof scriptEl.removeAttribute === 'function') {
			scriptEl.removeAttribute('data-gorakuweb-session');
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
		p.className = 'fm-gorakuweb-fallback-link';
		var a = document.createElement('a');
		a.setAttribute('href', permalink);
		a.setAttribute('target', '_blank');
		a.setAttribute('rel', 'noopener noreferrer');
		a.textContent = '元ページで読む';
		p.appendChild(a);
		return p;
	}

	function renderGorakuwebNotice(container, messageText, onRetry, permalink) {
		container.innerHTML = '';
		if (container.style) {
			container.style.aspectRatio = '';
		}
		var msg = document.createElement('p');
		msg.className = 'fm-gorakuweb-notice';
		msg.textContent = messageText;
		container.appendChild(msg);

		if (typeof onRetry === 'function') {
			var btn = document.createElement('button');
			btn.setAttribute('type', 'button');
			btn.className = 'fm-gorakuweb-retry';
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
		if (!viewer || !Array.isArray(viewer._fmGorakuwebUrls)) {
			return;
		}
		var UrlApi = getUrlApi();
		if (UrlApi && typeof UrlApi.revokeObjectURL === 'function') {
			for (var i = 0; i < viewer._fmGorakuwebUrls.length; i++) {
				try {
					UrlApi.revokeObjectURL(viewer._fmGorakuwebUrls[i]);
				} catch (e) {
					// 解放済み URL の例外は無視する
				}
			}
		}
		viewer._fmGorakuwebUrls = [];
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
		if (viewer && Array.isArray(viewer._fmGorakuwebUrls)) {
			var idx = viewer._fmGorakuwebUrls.indexOf(objUrl);
			if (idx !== -1) {
				viewer._fmGorakuwebUrls.splice(idx, 1);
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

	function mountGorakuwebViewer(viewer, sessionToken) {
		if (!viewer || !viewer.getAttribute) {
			return;
		}
		var tid = viewer.getAttribute('data-fm-gorakuweb-tid') || '';
		var eid = viewer.getAttribute('data-fm-gorakuweb-eid') || '';
		var permalink = viewer.getAttribute('data-fm-gorakuweb-permalink') || '';
		if (!tid || !eid) {
			return;
		}

		// 再マウント時は前回の blob URL を確実に解放する
		revokeViewerUrls(viewer);
		viewer._fmGorakuwebUrls = [];
		if (TRACKED_VIEWERS.indexOf(viewer) === -1) {
			TRACKED_VIEWERS.push(viewer);
		}
		ensurePagehideListener();

		var mountGeneration = (viewer._fmGorakuwebGen || 0) + 1;
		viewer._fmGorakuwebGen = mountGeneration;

		var activeToken = sessionToken || INITIAL_SESSION_TOKEN;
		var fetchFn = getFetchFn();
		if (!activeToken || !fetchFn) {
			renderGorakuwebNotice(viewer, '漫画ページの読み込みに失敗しました。', null, permalink);
			return;
		}

		if (viewer._fmGorakuwebThumbClone === undefined) {
			var existingThumb = viewer.querySelector ? viewer.querySelector('.fm-gorakuweb-thumbnail') : null;
			viewer._fmGorakuwebThumbClone =
					(existingThumb && typeof existingThumb.cloneNode === 'function')
							? existingThumb.cloneNode(true)
							: null;
		}
		if (viewer._fmGorakuwebIntroClone === undefined) {
			var existingIntro = viewer.querySelector ? viewer.querySelector('.fm-gorakuweb-intro') : null;
			viewer._fmGorakuwebIntroClone =
					(existingIntro && typeof existingIntro.cloneNode === 'function')
							? existingIntro.cloneNode(true)
							: null;
		}

		var showStatus = function (text) {
			viewer.innerHTML = '';
			if (viewer._fmGorakuwebThumbClone) {
				viewer.appendChild(viewer._fmGorakuwebThumbClone.cloneNode(true));
			}
			if (viewer._fmGorakuwebIntroClone) {
				viewer.appendChild(viewer._fmGorakuwebIntroClone.cloneNode(true));
			}
			var status = document.createElement('p');
			status.className = 'fm-gorakuweb-status';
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
			tid: tid,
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
			if (viewer._fmGorakuwebGen !== mountGeneration) {
				return;
			}
			var data = result && result.data ? result.data : null;
			if (!data || !data.ok || !Array.isArray(data.pages) || data.pages.length === 0) {
				var errCode = data && data.error ? String(data.error) : 'viewer_invalid';
				if (errCode === 'episode_unavailable') {
					renderGorakuwebNotice(
						viewer,
						'このエピソードはゴラクうぇぶ!上で有料・閲覧制限または公開終了のため、無料ページを取得できませんでした。元ページでご確認ください。',
						null,
						permalink
					);
					return;
				}
				throw new Error(errCode);
			}

			viewer.innerHTML = '';
			var pagesWrap = document.createElement('div');
			pagesWrap.className = 'fm-gorakuweb-pages';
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
				if (figure.dataset && figure.dataset.fmGorakuwebQueued === '1') {
					return;
				}
				if (figure.dataset) {
					figure.dataset.fmGorakuwebQueued = '1';
				}

				var runJob = function (done) {
					if (viewer._fmGorakuwebGen !== mountGeneration) {
						done();
						return;
					}

					figure.innerHTML = '';
					var loading = document.createElement('p');
					loading.className = 'fm-gorakuweb-status';
					loading.textContent = 'ページ ' + pageNum + ' を読み込み中…';
					figure.appendChild(loading);

					var onPageFail = function (tokenExpired) {
						if (figure.dataset) {
							delete figure.dataset.fmGorakuwebQueued;
						}
						renderGorakuwebNotice(
							figure,
							tokenExpired
								? 'ページ ' + pageNum + ' の有効期限が切れました。'
								: 'ページ ' + pageNum + ' の読み込みに失敗しました。',
							function () {
								if (tokenExpired) {
									mountGorakuwebViewer(viewer, activeToken);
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
						if (viewer._fmGorakuwebGen !== mountGeneration) {
							done();
							return;
						}

						var objUrl = UrlApi.createObjectURL(blob);
						viewer._fmGorakuwebUrls.push(objUrl);

						var img = new ImageCtor();
						img.className = 'fm-gorakuweb-img';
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
							if (viewer._fmGorakuwebGen !== mountGeneration) {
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
							if (viewer._fmGorakuwebGen === mountGeneration) {
								onPageFail(false);
							}
							done();
						};

						img.src = objUrl;
					}).catch(function (err) {
						if (viewer._fmGorakuwebGen === mountGeneration) {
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
						var key = target.getAttribute ? target.getAttribute('data-fm-gorakuweb-page') : '';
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
					figure.className = 'fm-gorakuweb-page';
					figure.setAttribute('data-fm-gorakuweb-page', String(pageNum));
					if (page && page.width > 0 && page.height > 0 && figure.style) {
						figure.style.aspectRatio = String(page.width) + ' / ' + String(page.height);
					}
					var placeholder = document.createElement('p');
					placeholder.className = 'fm-gorakuweb-status';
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
			if (viewer._fmGorakuwebGen !== mountGeneration) {
				return;
			}
			renderGorakuwebNotice(
				viewer,
				'漫画ページの読み込みに失敗しました。',
				function () {
					mountGorakuwebViewer(viewer, activeToken);
				},
				permalink
			);
		});
	}

	function renderGorakuwebViewers(root, explicitSessionToken) {
		var container = root || (typeof document !== 'undefined' ? document : null);
		if (!container || typeof container.querySelectorAll !== 'function') {
			return;
		}
		var viewers = container.querySelectorAll(
			'.fm-gorakuweb-viewer[data-fm-gorakuweb-tid][data-fm-gorakuweb-eid]'
		);
		var token = explicitSessionToken || INITIAL_SESSION_TOKEN;
		for (var i = 0; i < viewers.length; i++) {
			var viewer = viewers[i];
			if (viewer.dataset && viewer.dataset.fmGorakuwebAndroidAttached) {
				continue;
			}
			if (viewer.dataset) {
				viewer.dataset.fmGorakuwebAndroidAttached = '1';
			}
			mountGorakuwebViewer(viewer, token);
		}
	}

	var testHost = typeof globalThis !== 'undefined'
			? globalThis
			: (typeof window !== 'undefined' ? window : null);
	if (testHost) {
		testHost.__ttrssGorakuwebTest = {
			createPermalinkNode: createPermalinkNode,
			renderGorakuwebNotice: renderGorakuwebNotice,
			revokeViewerUrls: revokeViewerUrls,
			mountGorakuwebViewer: mountGorakuwebViewer,
			renderGorakuwebViewers: renderGorakuwebViewers
		};
	}

	if (typeof document !== 'undefined' && document) {
		if (document.readyState === 'loading' && typeof document.addEventListener === 'function') {
			document.addEventListener('DOMContentLoaded', function () {
				renderGorakuwebViewers(document);
			});
		} else {
			renderGorakuwebViewers(document);
		}
	}
})();
