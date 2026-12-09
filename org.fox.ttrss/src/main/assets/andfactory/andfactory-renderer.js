/**
 * Android WebView 向けの AND FACTORY マンガ Web 基盤（マガポケ / ちゃおプラス）ビューアーレンダラー。
 * 仮想エンドポイント経由でオンデマンド API を解決し、xorshift32 4x4 スクランブル画像を復元描画する。
 */
(function () {
	'use strict';

	var VIEWER_ENDPOINT_URL = 'https://appassets.androidplatform.net/andfactory/viewer';
	var MAX_CONCURRENCY = 3;

	function extractInitialSessionToken() {
		if (typeof document === 'undefined') {
			return '';
		}
		var scriptEl = document.currentScript;
		if (!scriptEl && typeof document.querySelector === 'function') {
			scriptEl = document.querySelector('script[data-andfactory-session]');
		}
		if (!scriptEl || typeof scriptEl.getAttribute !== 'function') {
			return '';
		}
		var token = scriptEl.getAttribute('data-andfactory-session') || '';
		if (typeof scriptEl.removeAttribute === 'function') {
			scriptEl.removeAttribute('data-andfactory-session');
		}
		return token;
	}

	var INITIAL_SESSION_TOKEN = extractInitialSessionToken();

	function gcd(a, b) {
		while (b !== 0) {
			var t = b;
			b = a % b;
			a = t;
		}
		return a;
	}

	/**
	 * scrambleVer に応じたタイルサイズ（st / nt）を算出する。
	 */
	function calcTileSize(width, height, divNum, scrambleVer) {
		var BLOCK = 8;
		if (!width || !height || !divNum || divNum <= 0) {
			return null;
		}
		if (scrambleVer === 1) {
			if (width < divNum || height < divNum) {
				return null;
			}
			var lcm = (divNum * BLOCK) / gcd(divNum, BLOCK);
			var w = width;
			var h = height;
			if (w > lcm && h > lcm) {
				w = Math.floor(w / lcm) * lcm;
				h = Math.floor(h / lcm) * lcm;
			}
			return {
				width: Math.floor(w / divNum),
				height: Math.floor(h / divNum)
			};
		}
		if (width < divNum * BLOCK || height < divNum * BLOCK) {
			return null;
		}
		var tw = Math.floor(Math.floor(width / BLOCK) / divNum) * BLOCK;
		var th = Math.floor(Math.floor(height / BLOCK) / divNum) * BLOCK;
		return {
			width: tw,
			height: th
		};
	}

	/**
	 * xorshift32 PRNG を用いて divNum x divNum 用のタイル置換配列を構築する。
	 */
	function buildOrder(divNum, seed) {
		var count = divNum * divNum;
		var pairs = [];
		var s = seed >>> 0;
		for (var i = 0; i < count; i++) {
			s = (s ^ (s << 13)) >>> 0;
			s = (s ^ (s >>> 17)) >>> 0;
			s = (s ^ (s << 5)) >>> 0;
			pairs.push([s, i]);
		}
		pairs.sort(function (a, b) {
			if (a[0] > b[0]) {
				return 1;
			}
			if (a[0] < b[0]) {
				return -1;
			}
			return 0;
		});
		var out = [];
		for (var j = 0; j < pairs.length; j++) {
			out.push(pairs[j][1]);
		}
		return out;
	}

	/**
	 * AND FACTORY スクランブル画像を原寸キャンバスへ復元描画する。
	 */
	function unscrambleAndFactory(img, seed, scrambleVer, divNum, altText) {
		var w = img && img.naturalWidth ? img.naturalWidth : 0;
		var h = img && img.naturalHeight ? img.naturalHeight : 0;
		if (w <= 0 || h <= 0) {
			return null;
		}

		var canvas = document.createElement('canvas');
		canvas.width = w;
		canvas.height = h;
		canvas.className = 'fm-andfactory-canvas';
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
		// 右端・下端の端数ピクセルを保持するため全体を描画してからタイル領域を復元する
		ctx.drawImage(img, 0, 0);

		var div = (typeof divNum === 'number' && divNum > 0) ? Math.floor(divNum) : 4;
		var hasValidSeed = typeof seed === 'number' && isFinite(seed) && Math.floor(seed) === seed
				&& seed >= 1 && seed <= 4294967295;
		if (!hasValidSeed) {
			return canvas;
		}

		var tile = calcTileSize(w, h, div, scrambleVer);
		if (!tile || tile.width <= 0 || tile.height <= 0) {
			return canvas;
		}

		ctx.clearRect(0, 0, tile.width * div, tile.height * div);
		var order = buildOrder(div, seed);
		for (var dst = 0; dst < order.length; dst++) {
			var src = order[dst];
			var sx = (src % div) * tile.width;
			var sy = Math.floor(src / div) * tile.height;
			var dx = (dst % div) * tile.width;
			var dy = Math.floor(dst / div) * tile.height;
			ctx.drawImage(
				img,
				sx, sy, tile.width, tile.height,
				dx, dy, tile.width, tile.height
			);
		}
		return canvas;
	}

	function createPermalinkNode(permalink) {
		if (!permalink || !/^https?:\/\//i.test(permalink)) {
			return null;
		}
		var p = document.createElement('p');
		p.className = 'fm-andfactory-fallback-link';
		var a = document.createElement('a');
		a.setAttribute('href', permalink);
		a.setAttribute('target', '_blank');
		a.setAttribute('rel', 'noopener noreferrer');
		a.textContent = '元ページで読む';
		p.appendChild(a);
		return p;
	}

	function renderAndFactoryMessage(container, messageText, onRetry, permalink) {
		container.innerHTML = '';
		var msg = document.createElement('p');
		msg.className = 'fm-andfactory-notice';
		msg.textContent = messageText;
		container.appendChild(msg);

		if (typeof onRetry === 'function') {
			var btn = document.createElement('button');
			btn.setAttribute('type', 'button');
			btn.className = 'fm-andfactory-retry';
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

	function mountAndFactoryViewer(viewer, sessionToken) {
		if (!viewer || !viewer.getAttribute) {
			return;
		}
		var site = viewer.getAttribute('data-fm-andfactory-site') || '';
		var eid = viewer.getAttribute('data-fm-andfactory-eid') || '';
		var permalink = viewer.getAttribute('data-fm-andfactory-permalink') || '';
		if (!site || !eid) {
			return;
		}

		var activeToken = sessionToken || INITIAL_SESSION_TOKEN;
		var fetchFn = getFetchFn();
		if (!activeToken || !fetchFn) {
			renderAndFactoryMessage(viewer, '漫画ページの取得に失敗しました。', null, permalink);
			return;
		}

		var existingThumb = viewer.querySelector ? viewer.querySelector('.fm-andfactory-thumbnail') : null;
		var thumbClone = (existingThumb && typeof existingThumb.cloneNode === 'function')
				? existingThumb.cloneNode(true)
				: null;

		var showStatus = function (text) {
			viewer.innerHTML = '';
			if (thumbClone) {
				viewer.appendChild(thumbClone.cloneNode(true));
			}
			var status = document.createElement('p');
			status.className = 'fm-andfactory-status';
			status.textContent = text;
			viewer.appendChild(status);
			var linkNode = createPermalinkNode(permalink);
			if (linkNode) {
				viewer.appendChild(linkNode);
			}
		};

		showStatus('漫画ページを読み込んでいます…');

		var fetchViewerJson = function () {
			var viewerUrl = VIEWER_ENDPOINT_URL + '?' + buildQueryString({
				session: activeToken,
				site: site,
				eid: eid
			});
			return fetchFn(viewerUrl, { method: 'GET' }).then(function (res) {
				if (!res || typeof res.json !== 'function') {
					throw new Error('viewer_http_error');
				}
				return res.json().then(function (json) {
					return { ok: !!res.ok, data: json };
				});
			});
		};

		fetchViewerJson().then(function (result) {
			var data = result && result.data ? result.data : null;
			if (!data || !data.ok || !Array.isArray(data.pages) || data.pages.length === 0) {
				var errCode = data && data.error ? String(data.error) : 'viewer_failed';
				if (errCode === 'episode_unavailable') {
					renderAndFactoryMessage(
						viewer,
						'現在このエピソードは無料公開されていません（有料または会員限定）。',
						null,
						permalink
					);
					return;
				}
				if (errCode === 'unsupported_scramble_seed') {
					renderAndFactoryMessage(
						viewer,
						'スクランブル形式の変更により画像を復元できません。',
						null,
						permalink
					);
					return;
				}
				throw new Error(errCode);
			}

			viewer.innerHTML = '';
			var pagesWrap = document.createElement('div');
			pagesWrap.className = 'fm-andfactory-pages';
			viewer.appendChild(pagesWrap);

			var state = {
				scrambleSeed: data.scrambleSeed,
				scrambleVer: data.scrambleVer || 0,
				divNum: data.divNum || 4,
				expiresAt: data.expiresAt || 0,
				pages: data.pages,
				refreshed: false,
				refreshPromise: null
			};

			var ensureFreshViewerData = function (forceRefresh) {
				var nowSec = Math.floor(Date.now() / 1000);
				var nearExpiry = state.expiresAt > 0 && nowSec >= (state.expiresAt - 30);
				if (!forceRefresh && !nearExpiry) {
					return Promise.resolve(true);
				}
				if (state.refreshed) {
					return Promise.resolve(!forceRefresh);
				}
				if (!state.refreshPromise) {
					state.refreshPromise = fetchViewerJson().then(function (nextRes) {
						state.refreshed = true;
						state.refreshPromise = null;
						var nd = nextRes && nextRes.data ? nextRes.data : null;
						if (!nd || !nd.ok || !Array.isArray(nd.pages) || nd.pages.length === 0) {
							return false;
						}
						state.scrambleSeed = nd.scrambleSeed;
						state.scrambleVer = nd.scrambleVer || 0;
						state.divNum = nd.divNum || 4;
						state.expiresAt = nd.expiresAt || 0;
						state.pages = nd.pages;
						return true;
					}).catch(function () {
						state.refreshed = true;
						state.refreshPromise = null;
						return false;
					});
				}
				return state.refreshPromise;
			};

			var queue = [];
			var activeCount = 0;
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

			var loadImageUrl = function (url, altText, onSuccess, onError) {
				if (!url || !ImageCtor) {
					onError();
					return;
				}
				var img = new ImageCtor();
				var finished = false;
				try {
					img.referrerPolicy = 'no-referrer';
				} catch (e) {
					// テスト用モック等で読み取り専用の場合がある
				}
				img.onload = function () {
					if (finished) {
						return;
					}
					finished = true;
					try {
						var canvas = unscrambleAndFactory(img, state.scrambleSeed, state.scrambleVer, state.divNum, altText);
						if (canvas) {
							onSuccess(canvas);
						} else {
							onError();
						}
					} catch (e) {
						if (typeof console !== 'undefined' && console && typeof console.warn === 'function') {
							console.warn('ttrss andfactory: failed to unscramble image', e);
						}
						onError();
					}
				};
				img.onerror = function () {
					if (finished) {
						return;
					}
					finished = true;
					onError();
				};
				img.src = url;
			};

			var enqueuePage = function (figure, pageIdx, pageNum) {
				if (figure.dataset && figure.dataset.fmAndfactoryQueued === '1') {
					return;
				}
				if (figure.dataset) {
					figure.dataset.fmAndfactoryQueued = '1';
				}

				var runJob = function (done) {
					figure.innerHTML = '';
					var loading = document.createElement('p');
					loading.className = 'fm-andfactory-status';
					loading.textContent = 'ページ ' + pageNum + ' を読み込み中…';
					figure.appendChild(loading);

					var onPageFail = function () {
						if (figure.dataset) {
							delete figure.dataset.fmAndfactoryQueued;
						}
						renderAndFactoryMessage(
							figure,
							'ページ ' + pageNum + ' の読み込みに失敗しました。',
							function () {
								state.refreshed = false;
								enqueuePage(figure, pageIdx, pageNum);
							},
							permalink
						);
					};

					ensureFreshViewerData(false).then(function (ok) {
						var entry = state.pages[pageIdx];
						var imgUrl = entry && entry.url ? entry.url : '';
						if (!ok || !imgUrl) {
							onPageFail();
							done();
							return;
						}

						loadImageUrl(
							imgUrl,
							'ページ ' + pageNum,
							function (canvas) {
								figure.innerHTML = '';
								figure.appendChild(canvas);
								done();
							},
							function () {
								var latestEntry = state.pages[pageIdx];
								var latestUrl = latestEntry && latestEntry.url ? latestEntry.url : '';
								if (state.refreshed && (!latestUrl || latestUrl === imgUrl)) {
									onPageFail();
									done();
									return;
								}
								ensureFreshViewerData(!state.refreshed).then(function (refreshedOk) {
									var nextEntry = state.pages[pageIdx];
									var retryUrl = nextEntry && nextEntry.url ? nextEntry.url : '';
									if (!refreshedOk || !retryUrl) {
										onPageFail();
										done();
										return;
									}
									loadImageUrl(
										retryUrl,
										'ページ ' + pageNum,
										function (canvas) {
											figure.innerHTML = '';
											figure.appendChild(canvas);
											done();
										},
										function () {
											onPageFail();
											done();
										}
									);
								});
							}
						);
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
						var key = target.getAttribute ? target.getAttribute('data-fm-andfactory-page') : '';
						var meta = key ? figureByIndex[key] : null;
						if (meta) {
							enqueuePage(meta.figure, meta.pageIdx, meta.pageNum);
						}
					}
				}, { rootMargin: '600px 0px' });
			}

			for (var i = 0; i < state.pages.length; i++) {
				(function (pageIdx) {
					var pageNum = pageIdx + 1;
					var figure = document.createElement('figure');
					figure.className = 'fm-andfactory-page';
					figure.setAttribute('data-fm-andfactory-page', String(pageNum));
					var placeholder = document.createElement('p');
					placeholder.className = 'fm-andfactory-status';
					placeholder.textContent = 'ページ ' + pageNum + ' を待機中…';
					figure.appendChild(placeholder);
					pagesWrap.appendChild(figure);

					figureByIndex[String(pageNum)] = {
						figure: figure,
						pageIdx: pageIdx,
						pageNum: pageNum
					};
					if (observer && typeof observer.observe === 'function') {
						observer.observe(figure);
					} else {
						enqueuePage(figure, pageIdx, pageNum);
					}
				})(i);
			}
		}).catch(function () {
			renderAndFactoryMessage(
				viewer,
				'漫画ページの取得に失敗しました。',
				function () {
					mountAndFactoryViewer(viewer, activeToken);
				},
				permalink
			);
		});
	}

	function renderAndFactoryViewers(root, explicitSessionToken) {
		var container = root || (typeof document !== 'undefined' ? document : null);
		if (!container || typeof container.querySelectorAll !== 'function') {
			return;
		}
		var viewers = container.querySelectorAll('.fm-andfactory-viewer[data-fm-andfactory-site][data-fm-andfactory-eid]');
		var token = explicitSessionToken || INITIAL_SESSION_TOKEN;
		for (var i = 0; i < viewers.length; i++) {
			var viewer = viewers[i];
			if (viewer.dataset && viewer.dataset.fmAndfactoryAndroidAttached) {
				continue;
			}
			if (viewer.dataset) {
				viewer.dataset.fmAndfactoryAndroidAttached = '1';
			}
			mountAndFactoryViewer(viewer, token);
		}
	}

	var testHost = typeof globalThis !== 'undefined'
			? globalThis
			: (typeof window !== 'undefined' ? window : null);
	if (testHost) {
		testHost.__ttrssAndFactoryTest = {
			gcd: gcd,
			calcTileSize: calcTileSize,
			buildOrder: buildOrder,
			unscrambleAndFactory: unscrambleAndFactory,
			createPermalinkNode: createPermalinkNode,
			renderAndFactoryMessage: renderAndFactoryMessage,
			mountAndFactoryViewer: mountAndFactoryViewer,
			renderAndFactoryViewers: renderAndFactoryViewers
		};
	}

	if (typeof document !== 'undefined' && document) {
		if (document.readyState === 'loading' && typeof document.addEventListener === 'function') {
			document.addEventListener('DOMContentLoaded', function () {
				renderAndFactoryViewers(document);
			});
		} else {
			renderAndFactoryViewers(document);
		}
	}
})();
