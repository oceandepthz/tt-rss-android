/**
 * Android WebView 向けの TBS NEWS DIG（newsdig.tbs.co.jp, .fm-newsdig-video）
 * オンデマンド HLS 動画プレイヤーレンダラー。
 * 記事描画時は外部通信・自動再生を行わず、再生ボタンタップ時のみ仮想エンドポイント経由で
 * 既存記事の media_id 解決および Streaks Playback API の .m3u8 URL 取得を行い、
 * APK 同梱 hls.min.js（enableWorker: false）優先＋ネイティブ HLS フォールバックで再生する。
 */
(function () {
	'use strict';

	var EMBED_ENDPOINT_URL = 'https://appassets.androidplatform.net/newsdig/embed';
	var PLAYBACK_ENDPOINT_URL = 'https://appassets.androidplatform.net/newsdig/playback';
	var HLS_JS_URL = 'https://appassets.androidplatform.net/assets/newsdig/hls.min.js';
	var EMBED_IFRAME_RE = /^https:\/\/newsdig\.tbs\.co\.jp\/articles\/embed\/(\d{1,12})(?:[?#].*)?$/;
	var MEDIA_ID_RE = /^[0-9A-Za-z_-]{8,128}$/;
	var ARTICLE_ID_RE = /^\d{1,12}$/;

	var hlsLoaderState = { loading: false, failed: false, waiters: [] };
	var TRACKED_CONTAINERS = [];
	var pagehideBound = false;

	function extractInitialSessionToken() {
		if (typeof document === 'undefined' || !document) {
			return '';
		}
		var scriptEl = document.currentScript;
		if (!scriptEl && typeof document.querySelector === 'function') {
			scriptEl = document.querySelector('script[data-newsdig-session]');
		}
		if (!scriptEl || typeof scriptEl.getAttribute !== 'function') {
			return '';
		}
		var token = scriptEl.getAttribute('data-newsdig-session') || '';
		if (typeof scriptEl.removeAttribute === 'function') {
			scriptEl.removeAttribute('data-newsdig-session');
		}
		return token;
	}

	var INITIAL_SESSION_TOKEN = extractInitialSessionToken();

	function getFetchFn() {
		if (typeof fetch === 'function') {
			return fetch;
		}
		if (typeof window !== 'undefined' && window && typeof window.fetch === 'function') {
			return window.fetch;
		}
		return null;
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

	function clearContainer(container) {
		if (!container) {
			return;
		}
		if (container.childNodes && typeof container.removeChild === 'function') {
			while (container.firstChild) {
				container.removeChild(container.firstChild);
			}
		}
		if (container.children && container.children.length > 0 && !container.firstChild) {
			container.innerHTML = '';
		}
	}

	function destroyContainerHls(container) {
		if (!container || !container._fmNewsdigHls) {
			return;
		}
		var hls = container._fmNewsdigHls;
		container._fmNewsdigHls = null;
		try {
			if (typeof hls.destroy === 'function') {
				hls.destroy();
			}
		} catch (e) {
			// 破棄済みインスタンスの例外は無視する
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
			for (var i = 0; i < TRACKED_CONTAINERS.length; i++) {
				destroyContainerHls(TRACKED_CONTAINERS[i]);
			}
		});
	}

	function resetHlsLoaderState() {
		hlsLoaderState.loading = false;
		hlsLoaderState.failed = false;
		hlsLoaderState.waiters = [];
	}

	function loadHlsScript(done, onError) {
		var win = typeof window !== 'undefined' ? window : null;
		if (win && win.Hls) {
			done();
			return;
		}
		if (hlsLoaderState.failed) {
			if (typeof onError === 'function') {
				onError();
			}
			return;
		}
		hlsLoaderState.waiters.push({ done: done, onError: onError });
		if (hlsLoaderState.loading) {
			return;
		}
		if (typeof document === 'undefined' || !document || !document.head || typeof document.createElement !== 'function') {
			hlsLoaderState.failed = true;
			var missingWaiters = hlsLoaderState.waiters.splice(0);
			for (var m = 0; m < missingWaiters.length; m++) {
				if (typeof missingWaiters[m].onError === 'function') {
					missingWaiters[m].onError();
				}
			}
			return;
		}

		hlsLoaderState.loading = true;
		var s = document.createElement('script');
		s.src = HLS_JS_URL;
		s.onload = function () {
			hlsLoaderState.loading = false;
			var waiters = hlsLoaderState.waiters.splice(0);
			for (var i = 0; i < waiters.length; i++) {
				waiters[i].done();
			}
		};
		s.onerror = function () {
			hlsLoaderState.loading = false;
			hlsLoaderState.failed = true;
			var waiters = hlsLoaderState.waiters.splice(0);
			for (var i = 0; i < waiters.length; i++) {
				if (typeof waiters[i].onError === 'function') {
					waiters[i].onError();
				}
			}
		};
		document.head.appendChild(s);
	}

	function findOuterEmbedTarget(iframe) {
		var resp = (iframe && typeof iframe.closest === 'function')
			? iframe.closest('div.embed-responsive')
			: null;
		if (!resp || !resp.parentNode) {
			return iframe;
		}
		var elemCount = 0;
		var children = resp.children || resp.childNodes || [];
		for (var i = 0; i < children.length; i++) {
			var c = children[i];
			if (!c) {
				continue;
			}
			if (typeof c.nodeType === 'undefined' || c.nodeType === 1) {
				elemCount += 1;
			} else if (c.nodeType === 3 && typeof c.nodeValue === 'string' && /\S/.test(c.nodeValue)) {
				return iframe;
			}
		}
		return elemCount <= 1 ? resp : iframe;
	}

	function replaceLegacyEmbedIframes(root) {
		if (!root || typeof root.querySelectorAll !== 'function' || typeof document === 'undefined') {
			return;
		}
		var iframes = root.querySelectorAll('iframe');
		var targets = [];
		for (var i = 0; i < iframes.length; i++) {
			targets.push(iframes[i]);
		}
		for (var j = 0; j < targets.length; j++) {
			var iframe = targets[j];
			if (!iframe || typeof iframe.getAttribute !== 'function') {
				continue;
			}
			var src = (iframe.getAttribute('src') || '').trim();
			var match = EMBED_IFRAME_RE.exec(src);
			if (!match) {
				continue;
			}
			var target = findOuterEmbedTarget(iframe);
			if (!target || !target.parentNode || typeof target.parentNode.replaceChild !== 'function') {
				continue;
			}
			var wrapper = document.createElement('div');
			wrapper.className = 'fm-newsdig-video fm-newsdig-video--legacy';
			wrapper.setAttribute('data-fm-newsdig-article-id', match[1]);
			target.parentNode.replaceChild(wrapper, target);
		}
	}

	function getPosterUrl(container) {
		if (!container || typeof container.getAttribute !== 'function') {
			return '';
		}
		var cached = container.getAttribute('data-fm-newsdig-poster') || '';
		if (/^https?:\/\//i.test(cached)) {
			return cached;
		}
		var imgs = typeof container.querySelectorAll === 'function'
			? container.querySelectorAll('img.fm-newsdig-poster')
			: [];
		for (var i = 0; i < imgs.length; i++) {
			var src = imgs[i] && typeof imgs[i].getAttribute === 'function'
				? (imgs[i].getAttribute('src') || '')
				: '';
			if (/^https?:\/\//i.test(src)) {
				if (typeof container.setAttribute === 'function') {
					container.setAttribute('data-fm-newsdig-poster', src);
				}
				return src;
			}
		}
		return '';
	}

	function renderError(container, message, onRetry, articleId) {
		destroyContainerHls(container);
		clearContainer(container);
		var box = document.createElement('div');
		box.className = 'fm-newsdig-error';

		var p = document.createElement('p');
		p.className = 'fm-newsdig-error-message';
		p.textContent = message;
		box.appendChild(p);

		if (typeof onRetry === 'function') {
			var retryBtn = document.createElement('button');
			retryBtn.setAttribute('type', 'button');
			retryBtn.className = 'fm-newsdig-retry';
			retryBtn.textContent = '再試行';
			retryBtn.addEventListener('click', function () {
				onRetry();
			});
			box.appendChild(retryBtn);
		}

		if (articleId && ARTICLE_ID_RE.test(articleId)) {
			var link = document.createElement('a');
			link.className = 'fm-newsdig-fallback-link';
			link.setAttribute('href', 'https://newsdig.tbs.co.jp/articles/-/' + articleId);
			link.setAttribute('target', '_blank');
			link.setAttribute('rel', 'noopener noreferrer');
			link.textContent = 'TBS NEWS DIG で開く';
			box.appendChild(link);
		}

		container.appendChild(box);
	}

	function tryPlayVideo(video) {
		if (!video || typeof video.play !== 'function') {
			return;
		}
		try {
			var p = video.play();
			if (p && typeof p.catch === 'function') {
				p.catch(function () {
					// 自動再生拒否などはネイティブ操作へ委ねる
				});
			}
		} catch (e) {
			// 例外は無視する
		}
	}

	function mountPlayer(container, hlsUrl, posterUrl, articleId, onRetry, generation) {
		clearContainer(container);
		var video = document.createElement('video');
		video.className = 'fm-newsdig-player';
		video.setAttribute('controls', '');
		video.setAttribute('playsinline', '');
		if (posterUrl && /^https?:\/\//i.test(posterUrl)) {
			video.setAttribute('poster', posterUrl);
		}
		container.appendChild(video);

		var tryNativeFallback = function () {
			if (typeof video.canPlayType === 'function' && video.canPlayType('application/vnd.apple.mpegurl') !== '') {
				if (typeof video.addEventListener === 'function') {
					video.addEventListener('error', function () {
						if (container._fmNewsdigGen !== generation) {
							return;
						}
						renderError(container, '動画の再生に失敗しました。', onRetry, articleId);
					});
				}
				video.setAttribute('src', hlsUrl);
				tryPlayVideo(video);
				return true;
			}
			return false;
		};

		// Android WebView では canPlayType が "maybe" でも MSE（hls.js）優先の方が再生が安定する
		loadHlsScript(function () {
			if (container._fmNewsdigGen !== generation) {
				return;
			}
			var win = typeof window !== 'undefined' ? window : null;
			if (!win || !win.Hls || typeof win.Hls.isSupported !== 'function' || !win.Hls.isSupported()) {
				if (!tryNativeFallback()) {
					renderError(container, 'このブラウザでは動画を再生できません。', onRetry, articleId);
				}
				return;
			}

			// 厳格 CSP（script-src のみ許可）下で blob: Worker 違反を避けるため enableWorker: false を明示する
			var hls = new win.Hls({ enableWorker: false });
			container._fmNewsdigHls = hls;
			if (win.Hls.Events && win.Hls.Events.MANIFEST_PARSED) {
				hls.on(win.Hls.Events.MANIFEST_PARSED, function () {
					if (container._fmNewsdigGen !== generation) {
						return;
					}
					tryPlayVideo(video);
				});
			}
			if (win.Hls.Events && win.Hls.Events.ERROR) {
				hls.on(win.Hls.Events.ERROR, function (_ev, data) {
					if (container._fmNewsdigGen !== generation) {
						return;
					}
					if (data && data.fatal) {
						destroyContainerHls(container);
						renderError(container, '動画の再生に失敗しました。', onRetry, articleId);
					}
				});
			}
			hls.loadSource(hlsUrl);
			hls.attachMedia(video);
		}, function () {
			if (container._fmNewsdigGen !== generation) {
				return;
			}
			if (!tryNativeFallback()) {
				renderError(container, '動画プレイヤーの読み込みに失敗しました。', onRetry, articleId);
			}
		});
	}

	function resolveEmbedMeta(sessionToken, articleId) {
		var fetchFn = getFetchFn();
		if (!fetchFn || !sessionToken) {
			return Promise.reject(new Error('fetch_unavailable'));
		}
		var url = EMBED_ENDPOINT_URL + '?' + buildQueryString({
			session: sessionToken,
			article_id: articleId
		});
		return fetchFn(url, { method: 'GET' }).then(function (res) {
			if (!res || !res.ok || typeof res.json !== 'function') {
				throw new Error('embed_http_error');
			}
			return res.json();
		}).then(function (json) {
			if (!json || !json.ok || typeof json.mediaId !== 'string' || !MEDIA_ID_RE.test(json.mediaId)) {
				throw new Error((json && json.error) ? String(json.error) : 'media_not_found');
			}
			var poster = (typeof json.poster === 'string' && /^https?:\/\//i.test(json.poster))
				? json.poster
				: '';
			return { mediaId: json.mediaId, poster: poster };
		});
	}

	function resolvePlaybackUrl(sessionToken, mediaId) {
		var fetchFn = getFetchFn();
		if (!fetchFn || !sessionToken) {
			return Promise.reject(new Error('fetch_unavailable'));
		}
		var url = PLAYBACK_ENDPOINT_URL + '?' + buildQueryString({
			session: sessionToken,
			media_id: mediaId
		});
		return fetchFn(url, { method: 'GET' }).then(function (res) {
			if (!res || !res.ok || typeof res.json !== 'function') {
				throw new Error('playback_http_error');
			}
			return res.json();
		}).then(function (json) {
			if (!json || !json.ok || typeof json.hlsUrl !== 'string' || !/^https:\/\//i.test(json.hlsUrl)) {
				throw new Error((json && json.error) ? String(json.error) : 'hls_source_missing');
			}
			return json.hlsUrl;
		});
	}

	function startPlayback(container, sessionToken) {
		if (!container) {
			return;
		}
		if (!container.dataset) {
			container.dataset = {};
		}
		if (container.dataset.fmNewsdigLoading === '1') {
			return;
		}
		container.dataset.fmNewsdigLoading = '1';

		var activeToken = sessionToken || INITIAL_SESSION_TOKEN;
		var generation = (container._fmNewsdigGen || 0) + 1;
		container._fmNewsdigGen = generation;
		destroyContainerHls(container);

		if (TRACKED_CONTAINERS.indexOf(container) === -1) {
			TRACKED_CONTAINERS.push(container);
		}
		ensurePagehideListener();

		var posterUrl = getPosterUrl(container);
		var mediaId = (container.getAttribute('data-fm-newsdig-media-id') || '').trim();
		var articleId = (container.getAttribute('data-fm-newsdig-article-id') || '').trim();

		clearContainer(container);
		var status = document.createElement('p');
		status.className = 'fm-newsdig-status';
		status.textContent = '動画を読み込んでいます…';
		container.appendChild(status);

		var onRetry = function () {
			startPlayback(container, activeToken);
		};

		var metaPromise;
		if (MEDIA_ID_RE.test(mediaId)) {
			metaPromise = Promise.resolve({ mediaId: mediaId, poster: posterUrl });
		} else if (ARTICLE_ID_RE.test(articleId)) {
			metaPromise = resolveEmbedMeta(activeToken, articleId).then(function (meta) {
				container.setAttribute('data-fm-newsdig-media-id', meta.mediaId);
				if (meta.poster) {
					container.setAttribute('data-fm-newsdig-poster', meta.poster);
					posterUrl = meta.poster;
				}
				return { mediaId: meta.mediaId, poster: posterUrl };
			});
		} else {
			metaPromise = Promise.reject(new Error('missing_id'));
		}

		metaPromise.then(function (meta) {
			if (container._fmNewsdigGen !== generation) {
				return;
			}
			return resolvePlaybackUrl(activeToken, meta.mediaId).then(function (hlsUrl) {
				if (container._fmNewsdigGen !== generation) {
					return;
				}
				container.dataset.fmNewsdigLoading = '0';
				mountPlayer(container, hlsUrl, meta.poster, articleId, onRetry, generation);
			});
		}).catch(function () {
			if (container._fmNewsdigGen !== generation) {
				return;
			}
			container.dataset.fmNewsdigLoading = '0';
			renderError(container, '動画の読み込みに失敗しました。', onRetry, articleId);
		});
	}

	function attachPlaceholder(container, sessionToken) {
		if (!container) {
			return;
		}
		if (!container.dataset) {
			container.dataset = {};
		}
		if (container.dataset.fmNewsdigAttached === '1') {
			return;
		}
		container.dataset.fmNewsdigAttached = '1';

		var hasPoster = getPosterUrl(container) !== '';
		var badges = typeof container.querySelectorAll === 'function'
			? container.querySelectorAll('.fm-newsdig-play-badge')
			: [];
		for (var b = 0; b < badges.length; b++) {
			if (badges[b].parentNode && typeof badges[b].parentNode.removeChild === 'function') {
				badges[b].parentNode.removeChild(badges[b]);
			}
		}

		var btn = document.createElement('button');
		btn.setAttribute('type', 'button');
		btn.className = 'fm-newsdig-play-trigger';
		btn.setAttribute('aria-label', 'TBS NEWS DIG 動画を再生');

		var icon = document.createElement('span');
		icon.className = 'fm-newsdig-play-icon';
		icon.setAttribute('aria-hidden', 'true');
		btn.appendChild(icon);

		if (!hasPoster) {
			var label = document.createElement('span');
			label.className = 'fm-newsdig-play-label';
			label.textContent = 'TBS NEWS DIG 動画を再生';
			btn.appendChild(label);
		}

		var activeToken = sessionToken || INITIAL_SESSION_TOKEN;
		btn.addEventListener('click', function () {
			startPlayback(container, activeToken);
		});
		container.appendChild(btn);
	}

	function renderNewsdigVideos(root, explicitSessionToken) {
		var scope = root || (typeof document !== 'undefined' ? document : null);
		if (!scope || typeof scope.querySelectorAll !== 'function') {
			return;
		}
		replaceLegacyEmbedIframes(scope);
		var containers = scope.querySelectorAll('div.fm-newsdig-video');
		var token = explicitSessionToken || INITIAL_SESSION_TOKEN;
		for (var i = 0; i < containers.length; i++) {
			attachPlaceholder(containers[i], token);
		}
	}

	var testHost = typeof globalThis !== 'undefined'
		? globalThis
		: (typeof window !== 'undefined' ? window : null);
	if (testHost) {
		testHost.__ttrssNewsdigVideoTest = {
			replaceLegacyEmbedIframes: replaceLegacyEmbedIframes,
			attachPlaceholder: attachPlaceholder,
			startPlayback: startPlayback,
			renderNewsdigVideos: renderNewsdigVideos,
			resetHlsLoaderState: resetHlsLoaderState,
			loadHlsScript: loadHlsScript
		};
	}

	if (typeof document !== 'undefined' && document) {
		if (document.readyState === 'loading' && typeof document.addEventListener === 'function') {
			document.addEventListener('DOMContentLoaded', function () {
				renderNewsdigVideos(document);
			});
		} else {
			renderNewsdigVideos(document);
		}
	}
})();
