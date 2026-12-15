/**
 * Android WebView 向けの小学館 Web マンガ基盤（マンガワン / 週刊コロコロコミック）ビューアーレンダラー。
 * 仮想エンドポイント経由でオンデマンド Protobuf API 解決・AES-256-CBC 復号済み画像取得を行う。
 */
(function () {
	'use strict';

	var VIEWER_ENDPOINT_URL = 'https://appassets.androidplatform.net/shogakukan/viewer';
	var IMAGE_ENDPOINT_URL = 'https://appassets.androidplatform.net/shogakukan/image';
	var MAX_CONCURRENCY = 3;

	var TRACKED_VIEWERS = [];
	var pagehideBound = false;

	function extractInitialSessionToken() {
		if (typeof document === 'undefined') {
			return '';
		}
		var scriptEl = document.currentScript;
		if (!scriptEl && typeof document.querySelector === 'function') {
			scriptEl = document.querySelector('script[data-shogakukan-session]');
		}
		if (!scriptEl || typeof scriptEl.getAttribute !== 'function') {
			return '';
		}
		var token = scriptEl.getAttribute('data-shogakukan-session') || '';
		if (typeof scriptEl.removeAttribute === 'function') {
			scriptEl.removeAttribute('data-shogakukan-session');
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
		p.className = 'fm-shogakukan-fallback-link';
		var a = document.createElement('a');
		a.setAttribute('href', permalink);
		a.setAttribute('target', '_blank');
		a.setAttribute('rel', 'noopener noreferrer');
		a.textContent = '元ページで読む';
		p.appendChild(a);
		return p;
	}

	function renderShogakukanNotice(container, messageText, onRetry, permalink) {
		container.innerHTML = '';
		if (container.style) {
			container.style.aspectRatio = '';
		}
		var msg = document.createElement('p');
		msg.className = 'fm-shogakukan-notice';
		msg.textContent = messageText;
		container.appendChild(msg);

		if (typeof onRetry === 'function') {
			var btn = document.createElement('button');
			btn.setAttribute('type', 'button');
			btn.className = 'fm-shogakukan-retry';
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
		if (!viewer || !Array.isArray(viewer._fmShogakukanUrls)) {
			return;
		}
		var UrlApi = getUrlApi();
		if (UrlApi && typeof UrlApi.revokeObjectURL === 'function') {
			for (var i = 0; i < viewer._fmShogakukanUrls.length; i++) {
				try {
					UrlApi.revokeObjectURL(viewer._fmShogakukanUrls[i]);
				} catch (e) {
					// 解放済み URL の例外は無視する
				}
			}
		}
		viewer._fmShogakukanUrls = [];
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
		if (viewer && Array.isArray(viewer._fmShogakukanUrls)) {
			var idx = viewer._fmShogakukanUrls.indexOf(objUrl);
			if (idx !== -1) {
				viewer._fmShogakukanUrls.splice(idx, 1);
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

	function mountShogakukanViewer(viewer, sessionToken) {
		if (!viewer || !viewer.getAttribute) {
			return;
		}
		var site = viewer.getAttribute('data-fm-shogakukan-site') || '';
		var tid = viewer.getAttribute('data-fm-shogakukan-tid') || '0';
		var cid = viewer.getAttribute('data-fm-shogakukan-cid') || '';
		var permalink = viewer.getAttribute('data-fm-shogakukan-permalink') || '';
		if (!site || !cid) {
			return;
		}

		// 再マウント時は前回の blob URL を確実に解放する
		revokeViewerUrls(viewer);
		viewer._fmShogakukanUrls = [];
		if (TRACKED_VIEWERS.indexOf(viewer) === -1) {
			TRACKED_VIEWERS.push(viewer);
		}
		ensurePagehideListener();

		var mountGeneration = (viewer._fmShogakukanGen || 0) + 1;
		viewer._fmShogakukanGen = mountGeneration;

		var activeToken = sessionToken || INITIAL_SESSION_TOKEN;
		var fetchFn = getFetchFn();
		if (!activeToken || !fetchFn) {
			renderShogakukanNotice(viewer, '漫画ページの読み込みに失敗しました。', null, permalink);
			return;
		}

		if (viewer._fmShogakukanThumbClone === undefined) {
			var existingThumb = viewer.querySelector ? viewer.querySelector('.fm-shogakukan-thumbnail') : null;
			viewer._fmShogakukanThumbClone =
					(existingThumb && typeof existingThumb.cloneNode === 'function')
							? existingThumb.cloneNode(true)
							: null;
		}
		if (viewer._fmShogakukanIntroClone === undefined) {
			var existingIntro = viewer.querySelector ? viewer.querySelector('.fm-shogakukan-intro') : null;
			viewer._fmShogakukanIntroClone =
					(existingIntro && typeof existingIntro.cloneNode === 'function')
							? existingIntro.cloneNode(true)
							: null;
		}

		var showStatus = function (text) {
			viewer.innerHTML = '';
			if (viewer._fmShogakukanThumbClone) {
				viewer.appendChild(viewer._fmShogakukanThumbClone.cloneNode(true));
			}
			if (viewer._fmShogakukanIntroClone) {
				viewer.appendChild(viewer._fmShogakukanIntroClone.cloneNode(true));
			}
			var status = document.createElement('p');
			status.className = 'fm-shogakukan-status';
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
			site: site,
			tid: tid,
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
			if (viewer._fmShogakukanGen !== mountGeneration) {
				return;
			}
			var data = result && result.data ? result.data : null;
			if (!data || !data.ok || !Array.isArray(data.pages) || data.pages.length === 0) {
				var errCode = data && data.error ? String(data.error) : 'viewer_invalid';
				if (errCode === 'episode_unavailable') {
					renderShogakukanNotice(
						viewer,
						'無料公開が終了したか、閲覧にログイン・ポイントが必要です。',
						null,
						permalink
					);
					return;
				}
				throw new Error(errCode);
			}

			viewer.innerHTML = '';
			var pagesWrap = document.createElement('div');
			pagesWrap.className = 'fm-shogakukan-pages';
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
				if (figure.dataset && figure.dataset.fmShogakukanQueued === '1') {
					return;
				}
				if (figure.dataset) {
					figure.dataset.fmShogakukanQueued = '1';
				}

				var runJob = function (done) {
					if (viewer._fmShogakukanGen !== mountGeneration) {
						done();
						return;
					}

					figure.innerHTML = '';
					var loading = document.createElement('p');
					loading.className = 'fm-shogakukan-status';
					loading.textContent = 'ページ ' + pageNum + ' を読み込み中…';
					figure.appendChild(loading);

					var onPageFail = function (tokenExpired) {
						if (figure.dataset) {
							delete figure.dataset.fmShogakukanQueued;
						}
						renderShogakukanNotice(
							figure,
							tokenExpired
								? 'ページ ' + pageNum + ' の有効期限が切れました。'
								: 'ページ ' + pageNum + ' の読み込みに失敗しました。',
							function () {
								if (tokenExpired) {
									mountShogakukanViewer(viewer, activeToken);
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
						if (viewer._fmShogakukanGen !== mountGeneration) {
							done();
							return;
						}

						var objUrl = UrlApi.createObjectURL(blob);
						viewer._fmShogakukanUrls.push(objUrl);

						var img = new ImageCtor();
						img.className = 'fm-shogakukan-img';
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
							if (viewer._fmShogakukanGen !== mountGeneration) {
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
							if (viewer._fmShogakukanGen === mountGeneration) {
								onPageFail(false);
							}
							done();
						};

						img.src = objUrl;
					}).catch(function (err) {
						if (viewer._fmShogakukanGen === mountGeneration) {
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
						var key = target.getAttribute ? target.getAttribute('data-fm-shogakukan-page') : '';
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
					figure.className = 'fm-shogakukan-page';
					figure.setAttribute('data-fm-shogakukan-page', String(pageNum));
					if (page && page.width > 0 && page.height > 0 && figure.style) {
						figure.style.aspectRatio = String(page.width) + ' / ' + String(page.height);
					}
					var placeholder = document.createElement('p');
					placeholder.className = 'fm-shogakukan-status';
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
			if (viewer._fmShogakukanGen !== mountGeneration) {
				return;
			}
			renderShogakukanNotice(
				viewer,
				'漫画ページの読み込みに失敗しました。',
				function () {
					mountShogakukanViewer(viewer, activeToken);
				},
				permalink
			);
		});
	}

	function renderShogakukanViewers(root, explicitSessionToken) {
		var container = root || (typeof document !== 'undefined' ? document : null);
		if (!container || typeof container.querySelectorAll !== 'function') {
			return;
		}
		var viewers = container.querySelectorAll(
			'.fm-shogakukan-viewer[data-fm-shogakukan-site][data-fm-shogakukan-cid]'
		);
		var token = explicitSessionToken || INITIAL_SESSION_TOKEN;
		for (var i = 0; i < viewers.length; i++) {
			var viewer = viewers[i];
			if (viewer.dataset && viewer.dataset.fmShogakukanAndroidAttached) {
				continue;
			}
			if (viewer.dataset) {
				viewer.dataset.fmShogakukanAndroidAttached = '1';
			}
			mountShogakukanViewer(viewer, token);
		}
	}

	var testHost = typeof globalThis !== 'undefined'
			? globalThis
			: (typeof window !== 'undefined' ? window : null);
	if (testHost) {
		testHost.__ttrssShogakukanTest = {
			createPermalinkNode: createPermalinkNode,
			renderShogakukanNotice: renderShogakukanNotice,
			revokeViewerUrls: revokeViewerUrls,
			mountShogakukanViewer: mountShogakukanViewer,
			renderShogakukanViewers: renderShogakukanViewers
		};
	}

	if (typeof document !== 'undefined' && document) {
		if (document.readyState === 'loading' && typeof document.addEventListener === 'function') {
			document.addEventListener('DOMContentLoaded', function () {
				renderShogakukanViewers(document);
			});
		} else {
			renderShogakukanViewers(document);
		}
	}
})();
