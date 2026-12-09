package org.fox.ttrss.util;

import android.content.Context;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 記事表示用 WebView に対して Comici ビューアー系（.fm-comici-viewer）の検出・アセット配信・
 * オンデマンド API 解決・Referer 付き画像取得・CSS・スクリプトタグを提供する補助クラス。
 */
public final class ComiciWebViewSupport {
	private static final String TAG = ComiciWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/comici/comici-renderer.js";
	public static final String CONTENTS_ENDPOINT_PATH = "/comici/contents";
	public static final String IMAGE_ENDPOINT_PATH = "/comici/image";
	public static final String CONTENTS_ENDPOINT_URL =
			"https://" + ASSET_HOST + CONTENTS_ENDPOINT_PATH;
	public static final String IMAGE_ENDPOINT_URL =
			"https://" + ASSET_HOST + IMAGE_ENDPOINT_PATH;

	public static final int MAX_PAGES = 500;
	public static final int CHUNK_SIZE = 60;
	public static final long IMAGE_TOKEN_TTL_MILLIS = 1500_000L;
	public static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
	public static final int MAX_JSON_BYTES = 2 * 1024 * 1024;
	public static final int MAX_REDIRECTS = 3;
	public static final int HTTP_TIMEOUT_SECONDS = 15;

	private static final int MAX_STORED_TOKENS = 2000;
	private static final String ASSET_RENDERER_JS = "comici/comici-renderer.js";
	private static final String DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

	private static final Gson GSON = new Gson();
	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern VIEWER_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{8,128}$");
	private static final Pattern CONTENT_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");
	private static final Pattern API_PATH_PATTERN = Pattern.compile("^(?:|(?:/[A-Za-z0-9_-]+)+)$");
	private static final Pattern PUBLIC_HOST_PATTERN = Pattern.compile(
			"^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$");
	private static final Pattern DIGITS_ONLY_PATTERN = Pattern.compile("^[0-9]+$");
	private static final Pattern SIGNED_INT_PATTERN = Pattern.compile("^-?[0-9]+$");
	private static final Pattern SESSION_TOKEN_PATTERN = Pattern.compile("^[0-9a-f]{32}$");

	private static final Set<String> ALLOWED_IMAGE_MIMES = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(
					"image/jpeg",
					"image/png",
					"image/webp",
					"image/gif")));

	/**
	 * 記事内の許可された Comici ビューアー対象（API ベース URL + viewerId + contentId）を保持する不変クラス。
	 */
	public static final class ViewerTarget {
		private final String apiBase;
		private final String viewerId;
		private final String contentId;

		public ViewerTarget(String apiBase, String viewerId, String contentId) {
			this.apiBase = apiBase;
			this.viewerId = viewerId;
			this.contentId = contentId == null ? "" : contentId;
		}

		public String getApiBase() {
			return apiBase;
		}

		public String getViewerId() {
			return viewerId;
		}

		public String getContentId() {
			return contentId;
		}

		public String toKey() {
			return apiBase + "\n" + viewerId + "\n" + contentId;
		}
	}

	/**
	 * 記事 HTML 内の Comici 要素検出結果を保持する不変クラス。
	 */
	public static final class Detection {
		public static final Detection NONE = new Detection(false, false, Collections.<ViewerTarget>emptyList());

		private final boolean episodeMarkup;
		private final boolean viewerPlaceholder;
		private final List<ViewerTarget> viewers;

		public Detection(boolean episodeMarkup, boolean viewerPlaceholder, List<ViewerTarget> viewers) {
			this.episodeMarkup = episodeMarkup;
			this.viewerPlaceholder = viewerPlaceholder;
			this.viewers = viewers == null
					? Collections.<ViewerTarget>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(viewers));
		}

		/**
		 * Comici エピソード用マークアップが存在するかを返す。
		 */
		public boolean hasEpisodeMarkup() {
			return episodeMarkup;
		}

		/**
		 * 有効な属性を備えたオンデマンド Comici ビューアープレースホルダが存在するかを返す。
		 */
		public boolean hasViewerPlaceholder() {
			return viewerPlaceholder;
		}

		/**
		 * 記事内で許可されたビューアー対象の一覧を返す。
		 */
		public List<ViewerTarget> getViewers() {
			return viewers;
		}
	}

	/**
	 * 仮想エンドポイント種別。
	 */
	public enum EndpointKind {
		CONTENTS,
		IMAGE
	}

	/**
	 * 仮想エンドポイントリクエストの解析結果。
	 */
	public static final class ParsedEndpointRequest {
		private final EndpointKind kind;
		private final Map<String, String> queryParams;

		public ParsedEndpointRequest(EndpointKind kind, Map<String, String> queryParams) {
			this.kind = kind;
			this.queryParams = Collections.unmodifiableMap(new HashMap<>(queryParams));
		}

		public EndpointKind getKind() {
			return kind;
		}

		public Map<String, String> getQueryParams() {
			return queryParams;
		}
	}

	/**
	 * HTTP クライアントからのレスポンス結果（テスト差し替え可能な不変オブジェクト）。
	 */
	public static final class HttpResult {
		private final int statusCode;
		private final String contentType;
		private final byte[] body;
		private final String error;

		public HttpResult(int statusCode, String contentType, byte[] body, String error) {
			this.statusCode = statusCode;
			this.contentType = contentType == null ? "" : contentType;
			this.body = body == null ? new byte[0] : body;
			this.error = error == null ? "" : error;
		}

		public int getStatusCode() {
			return statusCode;
		}

		public String getContentType() {
			return contentType;
		}

		public byte[] getBody() {
			return body;
		}

		public String getError() {
			return error;
		}
	}

	/**
	 * Comici API / 画像 CDN への HTTP GET 通信抽象。
	 */
	public interface HttpTransport {
		HttpResult get(String url, Map<String, String> headers, int maxBytes) throws IOException;

		void cancelAll();
	}

	/**
	 * 仮想エンドポイントが WebView へ返却するレスポンス表現（テスト検証を容易にする純粋データ）。
	 */
	public static final class EndpointResponse {
		private final int statusCode;
		private final String reasonPhrase;
		private final String mimeType;
		private final String encoding;
		private final Map<String, String> headers;
		private final byte[] body;

		public EndpointResponse(
				int statusCode,
				String reasonPhrase,
				String mimeType,
				String encoding,
				Map<String, String> headers,
				byte[] body) {
			this.statusCode = statusCode;
			this.reasonPhrase = reasonPhrase;
			this.mimeType = mimeType;
			this.encoding = encoding;
			this.headers = Collections.unmodifiableMap(new HashMap<>(headers));
			this.body = body == null ? new byte[0] : body;
		}

		public int getStatusCode() {
			return statusCode;
		}

		public String getReasonPhrase() {
			return reasonPhrase;
		}

		public String getMimeType() {
			return mimeType;
		}

		public String getEncoding() {
			return encoding;
		}

		public Map<String, String> getHeaders() {
			return headers;
		}

		public byte[] getBody() {
			return body;
		}

		public WebResourceResponse toWebResourceResponse() {
			return new WebResourceResponse(
					mimeType,
					encoding,
					statusCode,
					reasonPhrase,
					headers,
					new ByteArrayInputStream(body));
		}
	}

	private static final class PageRecord {
		final int index;
		final String imageUrl;
		final int width;
		final int height;
		final List<Integer> scramble;

		PageRecord(int index, String imageUrl, int width, int height, List<Integer> scramble) {
			this.index = index;
			this.imageUrl = imageUrl;
			this.width = width;
			this.height = height;
			this.scramble = scramble;
		}
	}

	private static final class ImageTokenEntry {
		final ViewerTarget viewerTarget;
		final int pageIndex;
		volatile String imageUrl;
		final String referer;
		volatile long expiresAtMillis;

		ImageTokenEntry(
				ViewerTarget viewerTarget,
				int pageIndex,
				String imageUrl,
				String referer,
				long expiresAtMillis) {
			this.viewerTarget = viewerTarget;
			this.pageIndex = pageIndex;
			this.imageUrl = imageUrl;
			this.referer = referer;
			this.expiresAtMillis = expiresAtMillis;
		}
	}

	/**
	 * 非公開 IP への接続と安全でないリダイレクトを遮断する OkHttp ベースの HTTP 実装。
	 */
	private static final class OkHttpTransport implements HttpTransport {
		private static final Dns SAFE_PUBLIC_DNS = new Dns() {
			@Override
			public List<InetAddress> lookup(String hostname) throws UnknownHostException {
				if (!isPublicHostname(hostname == null ? "" : hostname.toLowerCase(Locale.ROOT))) {
					throw new UnknownHostException("Blocked non-public host: " + hostname);
				}
				List<InetAddress> addresses = Dns.SYSTEM.lookup(hostname);
				if (addresses.isEmpty()) {
					throw new UnknownHostException("Empty DNS result for: " + hostname);
				}
				for (InetAddress address : addresses) {
					if (!isPublicIpAddress(address)) {
						throw new UnknownHostException("Blocked non-public IP address for: " + hostname);
					}
				}
				return addresses;
			}
		};

		private static final OkHttpClient SHARED_CLIENT = new OkHttpClient.Builder()
				.connectTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
				.writeTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
				.readTimeout(HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
				.followRedirects(false)
				.followSslRedirects(false)
				.dns(SAFE_PUBLIC_DNS)
				.build();

		private final Set<Call> activeCalls = Collections.newSetFromMap(new ConcurrentHashMap<Call, Boolean>());

		@Override
		public HttpResult get(String url, Map<String, String> headers, int maxBytes) throws IOException {
			if (!isAllowedImageUrl(url)) {
				return new HttpResult(0, "", null, "invalid_url");
			}

			String currentUrl = trimAsciiSpaces(url);
			for (int redirectCount = 0; redirectCount <= MAX_REDIRECTS; redirectCount++) {
				Request.Builder reqBuilder = new Request.Builder()
						.url(currentUrl)
						.get()
						.header("User-Agent", DEFAULT_USER_AGENT);
				if (headers != null) {
					for (Map.Entry<String, String> entry : headers.entrySet()) {
						if (entry.getKey() != null && entry.getValue() != null) {
							reqBuilder.header(entry.getKey(), entry.getValue());
						}
					}
				}

				Call call = SHARED_CLIENT.newCall(reqBuilder.build());
				activeCalls.add(call);
				try (Response response = call.execute()) {
					int code = response.code();
					if (isRedirectStatus(code)) {
						if (redirectCount >= MAX_REDIRECTS) {
							return new HttpResult(0, "", null, "too_many_redirects");
						}
						String location = response.header("Location");
						String nextUrl = resolveAllowedRedirectUrl(currentUrl, location);
						if (nextUrl == null) {
							return new HttpResult(0, "", null, "invalid_redirect");
						}
						currentUrl = nextUrl;
						continue;
					}

					String contentType = response.header("Content-Type", "");
					ResponseBody body = response.body();
					if (body == null) {
						return new HttpResult(code, contentType, new byte[0], "");
					}
					byte[] bytes = readLimitedBytes(body.byteStream(), maxBytes);
					if (bytes == null) {
						return new HttpResult(0, contentType, null, "response_too_large");
					}
					return new HttpResult(code, contentType, bytes, "");
				} finally {
					activeCalls.remove(call);
				}
			}

			return new HttpResult(0, "", null, "too_many_redirects");
		}

		@Override
		public void cancelAll() {
			for (Call call : new ArrayList<>(activeCalls)) {
				call.cancel();
			}
			activeCalls.clear();
		}

		private static boolean isRedirectStatus(int code) {
			return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
		}

		private static String resolveAllowedRedirectUrl(String currentUrl, String location) {
			if (location == null || CONTROL_CHAR_PATTERN.matcher(location).find()) {
				return null;
			}
			String trimmed = trimAsciiSpaces(location);
			if (trimmed.isEmpty()) {
				return null;
			}
			try {
				URI baseUri = new URI(currentUrl);
				URI resolved = baseUri.resolve(trimmed);
				String resolvedStr = resolved.toASCIIString();
				return isAllowedImageUrl(resolvedStr) ? resolvedStr : null;
			} catch (URISyntaxException | IllegalArgumentException e) {
				return null;
			}
		}

		private static byte[] readLimitedBytes(InputStream in, int maxBytes) throws IOException {
			if (in == null) {
				return new byte[0];
			}
			ByteArrayOutputStream out = new ByteArrayOutputStream();
			byte[] buffer = new byte[8192];
			int total = 0;
			int read;
			while ((read = in.read(buffer)) != -1) {
				total += read;
				if (total > maxBytes) {
					return null;
				}
				out.write(buffer, 0, read);
			}
			return out.toByteArray();
		}
	}

	/**
	 * 記事インスタンスごとに Comici の認証・トークン・HTTP 通信ライフサイクルを管理するセッション。
	 */
	public static final class Session {
		private final String sessionToken;
		private final Map<String, ViewerTarget> allowedViewers;
		private final HttpTransport transport;
		private final LongSupplier clockMillis;
		private final ConcurrentHashMap<String, ImageTokenEntry> imageTokens = new ConcurrentHashMap<>();
		private final AtomicBoolean closed = new AtomicBoolean(false);

		private Session(
				String sessionToken,
				Map<String, ViewerTarget> allowedViewers,
				HttpTransport transport,
				LongSupplier clockMillis) {
			this.sessionToken = sessionToken;
			this.allowedViewers = Collections.unmodifiableMap(new HashMap<>(allowedViewers));
			this.transport = transport;
			this.clockMillis = clockMillis;
		}

		/**
		 * 記事検出結果から本番用の Comici セッションを生成する。
		 */
		public static Session create(Detection detection) {
			return createWithDeps(detection, new OkHttpTransport(), System::currentTimeMillis);
		}

		/**
		 * 単体テスト用にトランスポートと時刻供給を差し替えてセッションを生成する。
		 */
		public static Session createForTest(
				Detection detection,
				HttpTransport transport,
				LongSupplier clockMillis) {
			return createWithDeps(
					detection,
					transport,
					clockMillis == null ? System::currentTimeMillis : clockMillis);
		}

		private static Session createWithDeps(
				Detection detection,
				HttpTransport transport,
				LongSupplier clockMillis) {
			Map<String, ViewerTarget> viewerMap = new LinkedHashMap<>();
			if (detection != null) {
				for (ViewerTarget target : detection.getViewers()) {
					viewerMap.put(target.toKey(), target);
				}
			}
			return new Session(generateRandomHexToken(), viewerMap, transport, clockMillis);
		}

		public String getSessionToken() {
			return sessionToken;
		}

		public boolean isClosed() {
			return closed.get();
		}

		/**
		 * ビュー破棄時にセッションを無効化し、進行中の HTTP 通信をすべてキャンセルする。
		 */
		public void close() {
			if (closed.compareAndSet(false, true)) {
				imageTokens.clear();
				transport.cancelAll();
			}
		}

		/**
		 * `/comici/contents` リクエストを処理し、ページ一覧と短期画像トークン JSON を返す。
		 */
		public EndpointResponse handleContentsRequest(
				String sessionParam,
				String apiParam,
				String vidParam,
				String cidParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}

			String normalizedApi = normalizeApiBase(apiParam);
			if (normalizedApi == null || !isValidViewerId(vidParam) || !isValidContentId(cidParam)) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			String vid = trimAsciiSpaces(vidParam);
			String cid = cidParam == null ? "" : trimAsciiSpaces(cidParam);
			ViewerTarget lookup = new ViewerTarget(normalizedApi, vid, cid);
			ViewerTarget registered = allowedViewers.get(lookup.toKey());
			if (registered == null) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			ContentsFetchResult fetched = fetchContentsInfo(registered);
			if (!fetched.ok) {
				return jsonError(502, "Bad Gateway", fetched.error);
			}

			long expiresAt = clockMillis.getAsLong() + IMAGE_TOKEN_TTL_MILLIS;
			cleanupTokensIfNeeded();

			JsonArray pagesJson = new JsonArray();
			for (PageRecord page : fetched.pages) {
				String imageToken = generateRandomHexToken();
				imageTokens.put(
						imageToken,
						new ImageTokenEntry(registered, page.index, page.imageUrl, fetched.referer, expiresAt));

				JsonObject pageObj = new JsonObject();
				pageObj.addProperty("index", page.index);
				pageObj.addProperty("width", page.width);
				pageObj.addProperty("height", page.height);
				JsonArray scrambleArr = new JsonArray();
				for (Integer v : page.scramble) {
					scrambleArr.add(v);
				}
				pageObj.add("scramble", scrambleArr);
				pageObj.addProperty("token", imageToken);
				pagesJson.add(pageObj);
			}

			JsonObject root = new JsonObject();
			root.addProperty("ok", true);
			root.addProperty("totalPages", fetched.totalPages);
			root.add("pages", pagesJson);
			return jsonResponse(200, "OK", root);
		}

		/**
		 * `/comici/image` リクエストを処理し、トークン検証の上で Referer 付き画像バイナリを返す。
		 * 署名付き URL が期限切れ（HTTP 401/403/410）だった場合は、対象 1 ページのみ再取得して 1 回自動リトライする。
		 */
		public EndpointResponse handleImageRequest(String sessionParam, String tokenParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}
			if (tokenParam == null || !SESSION_TOKEN_PATTERN.matcher(tokenParam).matches()) {
				return jsonError(403, "Forbidden", "invalid_token");
			}

			ImageTokenEntry entry = imageTokens.get(tokenParam);
			if (entry == null) {
				return jsonError(403, "Forbidden", "invalid_token");
			}
			if (clockMillis.getAsLong() > entry.expiresAtMillis) {
				imageTokens.remove(tokenParam, entry);
				return jsonError(403, "Forbidden", "invalid_token");
			}

			ImageFetchResult img = fetchSignedImage(entry.imageUrl, entry.referer);
			if (!img.ok && isExpiredSignedUrlStatus(img.httpStatus)) {
				String refreshedUrl = fetchSinglePageImageUrl(entry.viewerTarget, entry.pageIndex);
				if (refreshedUrl != null) {
					entry.imageUrl = refreshedUrl;
					entry.expiresAtMillis = clockMillis.getAsLong() + IMAGE_TOKEN_TTL_MILLIS;
					img = fetchSignedImage(refreshedUrl, entry.referer);
				}
			}

			if (!img.ok) {
				return jsonError(502, "Bad Gateway", img.error);
			}

			Map<String, String> headers = new HashMap<>();
			headers.put("Access-Control-Allow-Origin", "*");
			headers.put("Cache-Control", "no-store");
			headers.put("X-Content-Type-Options", "nosniff");
			return new EndpointResponse(200, "OK", img.contentType, null, headers, img.body);
		}

		private boolean isAuthorizedSession(String sessionParam) {
			if (closed.get() || sessionParam == null) {
				return false;
			}
			return MessageDigest.isEqual(
					sessionToken.getBytes(StandardCharsets.UTF_8),
					sessionParam.getBytes(StandardCharsets.UTF_8));
		}

		private void cleanupTokensIfNeeded() {
			if (imageTokens.size() < MAX_STORED_TOKENS) {
				return;
			}
			long now = clockMillis.getAsLong();
			for (Map.Entry<String, ImageTokenEntry> e : imageTokens.entrySet()) {
				if (now > e.getValue().expiresAtMillis) {
					imageTokens.remove(e.getKey(), e.getValue());
				}
			}
			if (imageTokens.size() >= MAX_STORED_TOKENS) {
				imageTokens.clear();
			}
		}

		private static final class ContentsFetchResult {
			final boolean ok;
			final int totalPages;
			final String referer;
			final List<PageRecord> pages;
			final String error;

			ContentsFetchResult(boolean ok, int totalPages, String referer, List<PageRecord> pages, String error) {
				this.ok = ok;
				this.totalPages = totalPages;
				this.referer = referer;
				this.pages = pages;
				this.error = error;
			}
		}

		private static final class JsonFetchResult {
			final boolean ok;
			final JsonObject data;
			final String error;

			JsonFetchResult(boolean ok, JsonObject data, String error) {
				this.ok = ok;
				this.data = data;
				this.error = error;
			}
		}

		private static final class ImageFetchResult {
			final boolean ok;
			final int httpStatus;
			final String contentType;
			final byte[] body;
			final String error;

			ImageFetchResult(boolean ok, int httpStatus, String contentType, byte[] body, String error) {
				this.ok = ok;
				this.httpStatus = httpStatus;
				this.contentType = contentType;
				this.body = body;
				this.error = error;
			}
		}

		private ContentsFetchResult fetchContentsInfo(ViewerTarget target) {
			String firstUrl = buildContentsInfoUrl(
					target.getApiBase(), target.getViewerId(), 0, 0, target.getContentId());
			if (firstUrl == null) {
				return new ContentsFetchResult(false, 0, "", Collections.<PageRecord>emptyList(), "invalid_params");
			}

			JsonFetchResult firstRes = fetchJson(firstUrl);
			if (!firstRes.ok) {
				return new ContentsFetchResult(false, 0, "", Collections.<PageRecord>emptyList(), firstRes.error);
			}

			Integer totalPagesObj = parsePositiveInt(firstRes.data.get("totalPages"));
			if (totalPagesObj == null) {
				return new ContentsFetchResult(false, 0, "", Collections.<PageRecord>emptyList(), "invalid_total_pages");
			}
			int totalPages = totalPagesObj;
			int targetPages = Math.min(totalPages, MAX_PAGES);

			TreeMap<Integer, PageRecord> collectedBySort = new TreeMap<>();
			collectValidatedPages(firstRes.data.get("result"), collectedBySort);

			if (targetPages > 1) {
				String bulkUrl = buildContentsInfoUrl(
						target.getApiBase(), target.getViewerId(), 0, targetPages - 1, target.getContentId());
				if (bulkUrl != null) {
					JsonFetchResult bulkRes = fetchJson(bulkUrl);
					if (bulkRes.ok) {
						collectValidatedPages(bulkRes.data.get("result"), collectedBySort);
					}
				}

				// 一括取得で一部または全件が返らないサーバ構成向けに CHUNK_SIZE 刻みで補完取得する
				int maxLoops = (int) Math.ceil((double) MAX_PAGES / CHUNK_SIZE) + 2;
				int cursor = 0;
				for (int iter = 0; iter < maxLoops && collectedBySort.size() < targetPages; iter++) {
					while (cursor < targetPages && collectedBySort.containsKey(cursor)) {
						cursor++;
					}
					if (cursor >= targetPages) {
						break;
					}
					int to = Math.min(cursor + CHUNK_SIZE - 1, targetPages - 1);
					String chunkUrl = buildContentsInfoUrl(
							target.getApiBase(), target.getViewerId(), cursor, to, target.getContentId());
					if (chunkUrl == null) {
						break;
					}
					JsonFetchResult chunkRes = fetchJson(chunkUrl);
					if (!chunkRes.ok) {
						return new ContentsFetchResult(false, 0, "", Collections.<PageRecord>emptyList(), chunkRes.error);
					}
					int before = collectedBySort.size();
					collectValidatedPages(chunkRes.data.get("result"), collectedBySort);
					if (collectedBySort.size() <= before) {
						break;
					}
					cursor = to + 1;
				}
			}

			if (collectedBySort.isEmpty() || collectedBySort.size() < targetPages) {
				return new ContentsFetchResult(false, 0, "", Collections.<PageRecord>emptyList(), "incomplete_pages");
			}

			String origin = extractHttpsOrigin(target.getApiBase());
			if (origin == null) {
				return new ContentsFetchResult(false, 0, "", Collections.<PageRecord>emptyList(), "invalid_params");
			}
			String referer = origin + "/";

			return new ContentsFetchResult(
					true,
					totalPages,
					referer,
					new ArrayList<>(collectedBySort.values()),
					"");
		}

		private String fetchSinglePageImageUrl(ViewerTarget target, int pageIndex) {
			if (pageIndex < 0 || pageIndex >= MAX_PAGES) {
				return null;
			}
			String pageUrl = buildContentsInfoUrl(
					target.getApiBase(), target.getViewerId(), pageIndex, pageIndex, target.getContentId());
			if (pageUrl == null) {
				return null;
			}
			JsonFetchResult res = fetchJson(pageUrl);
			if (!res.ok) {
				return null;
			}
			TreeMap<Integer, PageRecord> map = new TreeMap<>();
			collectValidatedPages(res.data.get("result"), map);
			PageRecord record = map.get(pageIndex);
			return record != null ? record.imageUrl : null;
		}

		private JsonFetchResult fetchJson(String url) {
			Map<String, String> headers = new HashMap<>();
			headers.put("Accept", "application/json");
			try {
				HttpResult res = transport.get(url, headers, MAX_JSON_BYTES);
				if (res.getStatusCode() != 200 || res.getBody().length == 0) {
					String err = res.getStatusCode() > 0 && res.getStatusCode() != 200
							? "http_" + res.getStatusCode()
							: (!res.getError().isEmpty() ? res.getError() : "http_" + res.getStatusCode());
					return new JsonFetchResult(false, null, err);
				}
				String text = new String(res.getBody(), StandardCharsets.UTF_8);
				JsonElement parsed = JsonParser.parseString(text);
				if (!parsed.isJsonObject()) {
					return new JsonFetchResult(false, null, "invalid_json");
				}
				return new JsonFetchResult(true, parsed.getAsJsonObject(), "");
			} catch (JsonSyntaxException e) {
				return new JsonFetchResult(false, null, "invalid_json");
			} catch (IOException e) {
				return new JsonFetchResult(false, null, "network_error");
			}
		}

		private ImageFetchResult fetchSignedImage(String imageUrl, String referer) {
			if (!isAllowedImageUrl(imageUrl) || !isValidRefererOrigin(referer)) {
				return new ImageFetchResult(false, 0, "", null, "invalid_params");
			}
			Map<String, String> headers = new HashMap<>();
			headers.put("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
			headers.put("Referer", trimAsciiSpaces(referer));
			try {
				HttpResult res = transport.get(trimAsciiSpaces(imageUrl), headers, MAX_IMAGE_BYTES);
				int status = res.getStatusCode();
				if (status != 200 || res.getBody().length == 0) {
					String err = status > 0 && status != 200
							? "http_" + status
							: (!res.getError().isEmpty() ? res.getError() : "http_" + status);
					return new ImageFetchResult(false, status, "", null, err);
				}

				String mime = extractMimeType(res.getContentType());
				if (!ALLOWED_IMAGE_MIMES.contains(mime)) {
					return new ImageFetchResult(false, status, mime, null, "invalid_mime");
				}
				return new ImageFetchResult(true, status, mime, res.getBody(), "");
			} catch (IOException e) {
				return new ImageFetchResult(false, 0, "", null, "network_error");
			}
		}

		private static boolean isExpiredSignedUrlStatus(int httpStatus) {
			return httpStatus == 401 || httpStatus == 403 || httpStatus == 410;
		}
	}

	private ComiciWebViewSupport() {
	}

	/**
	 * 記事 HTML を走査し、Comici マークアップおよびオンデマンドビューアー要素の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.NONE;
		}

		// Comici 関連キーワードが含まれない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-comici-") && !lower.contains("data-fm-comici-")) {
			return Detection.NONE;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasEpisode = !body.select(
				".fm-comici-episode, .fm-comici-viewer, .fm-comici-pages, .fm-comici-page, "
						+ ".fm-comici-status, .fm-comici-thumb-img, .fm-comici-notice, .fm-comici-fallback-link")
				.isEmpty();

		Map<String, ViewerTarget> viewersMap = new LinkedHashMap<>();
		for (Element viewer : body.select(".fm-comici-viewer[data-fm-comici-vid][data-fm-comici-api]")) {
			String rawApi = viewer.attr("data-fm-comici-api");
			String rawVid = viewer.attr("data-fm-comici-vid");
			String rawCid = viewer.attr("data-fm-comici-cid");

			String normalizedApi = normalizeApiBase(rawApi);
			if (normalizedApi == null || !isValidViewerId(rawVid) || !isValidContentId(rawCid)) {
				continue;
			}
			ViewerTarget target = new ViewerTarget(
					normalizedApi,
					trimAsciiSpaces(rawVid),
					trimAsciiSpaces(rawCid));
			if (!viewersMap.containsKey(target.toKey())) {
				viewersMap.put(target.toKey(), target);
			}
		}

		boolean hasViewer = !viewersMap.isEmpty();
		if (!hasEpisode && !hasViewer) {
			return Detection.NONE;
		}
		return new Detection(hasEpisode, hasViewer, new ArrayList<>(viewersMap.values()));
	}

	/**
	 * comici-viewer-id が安全な英数字・ハイフン・アンダースコア文字列（8〜128 文字）か検証する。
	 */
	public static boolean isValidViewerId(String raw) {
		if (raw == null || CONTROL_CHAR_PATTERN.matcher(raw).find()) {
			return false;
		}
		String trimmed = trimAsciiSpaces(raw);
		return VIEWER_ID_PATTERN.matcher(trimmed).matches();
	}

	/**
	 * contentId が空文字、または安全な英数字・ハイフン・アンダースコア文字列（1〜64 文字）か検証する。
	 */
	public static boolean isValidContentId(String raw) {
		if (raw == null) {
			return true;
		}
		if (CONTROL_CHAR_PATTERN.matcher(raw).find()) {
			return false;
		}
		String trimmed = trimAsciiSpaces(raw);
		if (trimmed.isEmpty()) {
			return true;
		}
		return CONTENT_ID_PATTERN.matcher(trimmed).matches();
	}

	/**
	 * data-fm-comici-api を安全な {@code https://<public-host><path>} 形式へ正規化する。
	 */
	public static String normalizeApiBase(String rawApiBase) {
		if (rawApiBase == null || CONTROL_CHAR_PATTERN.matcher(rawApiBase).find()) {
			return null;
		}
		String trimmed = trimAsciiSpaces(rawApiBase);
		if (trimmed.isEmpty() || trimmed.length() > 256) {
			return null;
		}

		URI uri;
		try {
			uri = new URI(trimmed);
		} catch (URISyntaxException e) {
			return null;
		}

		String scheme = uri.getScheme();
		if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
			return null;
		}
		if (uri.getRawUserInfo() != null || uri.getPort() != -1
				|| uri.getRawQuery() != null || uri.getRawFragment() != null) {
			return null;
		}

		String host = uri.getHost();
		if (host == null) {
			return null;
		}
		String lowerHost = host.toLowerCase(Locale.ROOT);
		if (!isPublicHostname(lowerHost)) {
			return null;
		}

		String rawPath = uri.getRawPath();
		String path = rawPath == null ? "" : trimTrailingSlashes(rawPath);
		if (!API_PATH_PATTERN.matcher(path).matches()) {
			return null;
		}

		String normalized = "https://" + lowerHost + path;
		return normalized.length() <= 256 ? normalized : null;
	}

	/**
	 * https URL からオリジン（{@code https://<public-host>}）を抽出する。不正時は null。
	 */
	public static String extractHttpsOrigin(String url) {
		if (url == null || CONTROL_CHAR_PATTERN.matcher(url).find()) {
			return null;
		}
		String trimmed = trimAsciiSpaces(url);
		if (trimmed.isEmpty()) {
			return null;
		}

		URI uri;
		try {
			uri = new URI(trimmed);
		} catch (URISyntaxException e) {
			return null;
		}

		String scheme = uri.getScheme();
		if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
			return null;
		}
		if (uri.getRawUserInfo() != null || uri.getPort() != -1) {
			return null;
		}

		String host = uri.getHost();
		if (host == null) {
			return null;
		}
		String lowerHost = host.toLowerCase(Locale.ROOT);
		if (!isPublicHostname(lowerHost)) {
			return null;
		}
		return "https://" + lowerHost;
	}

	/**
	 * 画像 URL が https の公開ホスト（制御文字・ポート・認証情報なし）か検証する。
	 */
	public static boolean isAllowedImageUrl(String url) {
		if (url == null || CONTROL_CHAR_PATTERN.matcher(url).find()) {
			return false;
		}
		String trimmed = trimAsciiSpaces(url);
		if (trimmed.isEmpty() || trimmed.length() > 4096) {
			return false;
		}

		URI uri;
		try {
			uri = new URI(trimmed);
		} catch (URISyntaxException e) {
			return false;
		}

		String scheme = uri.getScheme();
		if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
			return false;
		}
		if (uri.getRawUserInfo() != null || uri.getPort() != -1) {
			return false;
		}

		String host = uri.getHost();
		if (host == null) {
			return false;
		}
		return isPublicHostname(host.toLowerCase(Locale.ROOT));
	}

	/**
	 * Referer として許可するオリジン（{@code https://<public-host>/}）か検証する。
	 */
	public static boolean isValidRefererOrigin(String referer) {
		if (referer == null || CONTROL_CHAR_PATTERN.matcher(referer).find()) {
			return false;
		}
		String trimmed = trimAsciiSpaces(referer);
		String origin = extractHttpsOrigin(trimmed);
		return origin != null && trimmed.equals(origin + "/");
	}

	/**
	 * ホスト名が IP アドレス・ローカルホスト等でない公開ドメイン形式か検証する。
	 */
	public static boolean isPublicHostname(String host) {
		if (host == null || host.isEmpty() || host.length() > 253) {
			return false;
		}
		if ("localhost".equals(host)
				|| host.endsWith(".localhost")
				|| host.endsWith(".local")
				|| host.endsWith(".internal")) {
			return false;
		}
		if (!PUBLIC_HOST_PATTERN.matcher(host).matches()) {
			return false;
		}
		int lastDot = host.lastIndexOf('.');
		String tld = lastDot >= 0 ? host.substring(lastDot + 1) : host;
		// 127.0.0.1 等の IPv4 リテラルがドメインとして誤通過しないよう末尾ラベル全数字を拒否する
		return !DIGITS_ONLY_PATTERN.matcher(tld).matches();
	}

	/**
	 * DNS 解決先 IP アドレスがループバック・プライベート・リンクローカル等の予約済み空間でない公開 IP か検証する。
	 */
	public static boolean isPublicIpAddress(InetAddress address) {
		if (address == null) {
			return false;
		}
		if (address.isAnyLocalAddress()
				|| address.isLoopbackAddress()
				|| address.isLinkLocalAddress()
				|| address.isSiteLocalAddress()
				|| address.isMulticastAddress()) {
			return false;
		}

		byte[] bytes = address.getAddress();
		if (bytes.length == 4) {
			return isPublicIpv4Bytes(bytes, 0);
		}
		if (bytes.length == 16) {
			return isPublicIpv6Bytes(bytes);
		}
		return false;
	}

	private static boolean isPublicIpv4Bytes(byte[] b, int offset) {
		int b0 = b[offset] & 0xFF;
		int b1 = b[offset + 1] & 0xFF;
		int b2 = b[offset + 2] & 0xFF;

		// 0.0.0.0/8 (this network)
		if (b0 == 0) {
			return false;
		}
		// 10.0.0.0/8 (RFC 1918)
		if (b0 == 10) {
			return false;
		}
		// 100.64.0.0/10 (RFC 6598 CGNAT)
		if (b0 == 100 && (b1 >= 64 && b1 <= 127)) {
			return false;
		}
		// 127.0.0.0/8 (loopback)
		if (b0 == 127) {
			return false;
		}
		// 169.254.0.0/16 (link-local / cloud metadata)
		if (b0 == 169 && b1 == 254) {
			return false;
		}
		// 172.16.0.0/12 (RFC 1918)
		if (b0 == 172 && (b1 >= 16 && b1 <= 31)) {
			return false;
		}
		// 192.0.0.0/24 (IETF protocol assignments) & 192.0.2.0/24 (TEST-NET-1)
		if (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) {
			return false;
		}
		// 192.168.0.0/16 (RFC 1918)
		if (b0 == 192 && b1 == 168) {
			return false;
		}
		// 198.18.0.0/15 (benchmarking)
		if (b0 == 198 && (b1 == 18 || b1 == 19)) {
			return false;
		}
		// 198.51.100.0/24 (TEST-NET-2)
		if (b0 == 198 && b1 == 51 && b2 == 100) {
			return false;
		}
		// 203.0.113.0/24 (TEST-NET-3)
		if (b0 == 203 && b1 == 0 && b2 == 113) {
			return false;
		}
		// 224.0.0.0/4 (multicast) & 240.0.0.0/4 (reserved / broadcast)
		if (b0 >= 224) {
			return false;
		}
		return true;
	}

	private static boolean isPublicIpv6Bytes(byte[] b) {
		int b0 = b[0] & 0xFF;
		int b1 = b[1] & 0xFF;

		// ::/128 (unspecified) と ::1/128 (loopback)
		boolean first15Zero = true;
		for (int i = 0; i < 15; i++) {
			if (b[i] != 0) {
				first15Zero = false;
				break;
			}
		}
		if (first15Zero && ((b[15] & 0xFF) == 0 || (b[15] & 0xFF) == 1)) {
			return false;
		}

		// ::ffff:0:0/96 (IPv4-mapped IPv6)
		boolean first10Zero = true;
		for (int i = 0; i < 10; i++) {
			if (b[i] != 0) {
				first10Zero = false;
				break;
			}
		}
		if (first10Zero && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF) {
			return isPublicIpv4Bytes(b, 12);
		}
		// ::/96 (IPv4-compatible IPv6)
		if (first10Zero && b[10] == 0 && b[11] == 0) {
			return false;
		}

		// fc00::/7 (Unique Local Address)
		if ((b0 & 0xFE) == 0xFC) {
			return false;
		}
		// fe80::/10 (Link-Local) / fec0::/10 (Site-Local)
		if (b0 == 0xFE && ((b1 & 0xC0) == 0x80 || (b1 & 0xC0) == 0xC0)) {
			return false;
		}
		// ff00::/8 (Multicast)
		if (b0 == 0xFF) {
			return false;
		}
		// 2001:db8::/32 (Documentation)
		if (b0 == 0x20 && b1 == 0x01 && (b[2] & 0xFF) == 0x0D && (b[3] & 0xFF) == 0xB8) {
			return false;
		}
		return true;
	}

	/**
	 * スクランブル JsonElement（文字列 JSON または整数配列）から長さ 16・0〜15 重複なしの順列リストを検証して返す。
	 */
	public static List<Integer> parseScramble(JsonElement raw) {
		if (raw == null || raw.isJsonNull()) {
			return null;
		}

		JsonArray array = null;
		if (raw.isJsonPrimitive()) {
			JsonPrimitive prim = raw.getAsJsonPrimitive();
			if (prim.isString()) {
				String s = prim.getAsString();
				if (CONTROL_CHAR_PATTERN.matcher(s).find()) {
					return null;
				}
				try {
					JsonElement decoded = JsonParser.parseString(trimAsciiSpaces(s));
					if (decoded.isJsonArray()) {
						array = decoded.getAsJsonArray();
					}
				} catch (JsonSyntaxException e) {
					return null;
				}
			}
		} else if (raw.isJsonArray()) {
			array = raw.getAsJsonArray();
		}

		if (array == null || array.size() != 16) {
			return null;
		}

		boolean[] seen = new boolean[16];
		List<Integer> out = new ArrayList<>(16);
		for (int i = 0; i < 16; i++) {
			Integer val = parseStrictInt(array.get(i), 0, 15);
			if (val == null || seen[val]) {
				return null;
			}
			seen[val] = true;
			out.add(val);
		}
		return Collections.unmodifiableList(out);
	}

	/**
	 * 文字列表現のスクランブル JSON を検証して順列リストを返す。
	 */
	public static List<Integer> parseScrambleJson(String raw) {
		if (raw == null || CONTROL_CHAR_PATTERN.matcher(raw).find()) {
			return null;
		}
		try {
			return parseScramble(JsonParser.parseString(trimAsciiSpaces(raw)));
		} catch (JsonSyntaxException e) {
			return null;
		}
	}

	/**
	 * contentsInfo API のページ URL を安全に構築する。
	 */
	public static String buildContentsInfoUrl(
			String apiBase,
			String viewerId,
			int pageFrom,
			int pageTo,
			String contentId) {
		String normalizedApi = normalizeApiBase(apiBase);
		if (normalizedApi == null || !isValidViewerId(viewerId) || !isValidContentId(contentId)) {
			return null;
		}
		if (pageFrom < 0 || pageTo < pageFrom || pageTo >= MAX_PAGES) {
			return null;
		}

		String vid = trimAsciiSpaces(viewerId);
		String cid = contentId == null ? "" : trimAsciiSpaces(contentId);

		StringBuilder sb = new StringBuilder();
		sb.append(normalizedApi)
				.append("/book/contentsInfo?user-id=0&comici-viewer-id=")
				.append(urlEncodeUtf8(vid))
				.append("&page-from=").append(pageFrom)
				.append("&page-to=").append(pageTo);
		if (!cid.isEmpty()) {
			sb.append("&contentId=").append(urlEncodeUtf8(cid));
		}
		return sb.toString();
	}

	/**
	 * 許可された仮想アセット URL と完全一致する場合のみ APK 内アセットパスを返す。
	 *
	 * @param url リクエスト URL 文字列
	 * @return APK 内アセット相対パス。許可対象外の場合は null
	 */
	public static String resolveAssetPath(String url) {
		if (RENDERER_JS_URL.equals(url)) {
			return ASSET_RENDERER_JS;
		}
		return null;
	}

	/**
	 * 仮想ホスト上の Comici 動的エンドポイント（/comici/contents, /comici/image）を解析する。
	 */
	public static ParsedEndpointRequest parseEndpointRequest(String urlString) {
		if (urlString == null || CONTROL_CHAR_PATTERN.matcher(urlString).find()) {
			return null;
		}
		URI uri;
		try {
			uri = new URI(urlString);
		} catch (URISyntaxException e) {
			return null;
		}
		if (!"https".equalsIgnoreCase(uri.getScheme())) {
			return null;
		}
		if (uri.getRawUserInfo() != null || uri.getPort() != -1) {
			return null;
		}
		if (!ASSET_HOST.equalsIgnoreCase(uri.getHost())) {
			return null;
		}

		String path = uri.getPath();
		EndpointKind kind;
		if (CONTENTS_ENDPOINT_PATH.equals(path)) {
			kind = EndpointKind.CONTENTS;
		} else if (IMAGE_ENDPOINT_PATH.equals(path)) {
			kind = EndpointKind.IMAGE;
		} else {
			return null;
		}

		return new ParsedEndpointRequest(kind, parseRawQuery(uri.getRawQuery()));
	}

	/**
	 * WebView からのリクエストをインターセプトし、Comici 同梱スクリプトまたは動的 API/画像中継レスポンスを返す。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param session 現在の記事用 Comici セッション（未設定時は null）
	 * @param request WebView リクエスト
	 * @return レスポンス。対象外の場合は null
	 */
	public static WebResourceResponse interceptRequest(
			Context appContext,
			Session session,
			WebResourceRequest request) {
		if (request == null || request.getUrl() == null) {
			return null;
		}
		if (!"GET".equalsIgnoreCase(request.getMethod())) {
			return null;
		}

		String urlString = request.getUrl().toString();
		String assetPath = resolveAssetPath(urlString);
		if (assetPath != null) {
			if (appContext == null) {
				return null;
			}
			try {
				InputStream stream = appContext.getAssets().open(assetPath);
				Map<String, String> headers = new HashMap<>();
				headers.put("Access-Control-Allow-Origin", "*");
				headers.put("Cache-Control", "public, max-age=31536000, immutable");
				return new WebResourceResponse(
						"application/javascript",
						"UTF-8",
						200,
						"OK",
						headers,
						stream);
			} catch (IOException e) {
				Log.w(TAG, "Failed to load Comici asset: " + assetPath, e);
				return null;
			}
		}

		ParsedEndpointRequest endpoint = parseEndpointRequest(urlString);
		if (endpoint == null) {
			return null;
		}
		if (session == null) {
			return jsonError(403, "Forbidden", "unauthorized").toWebResourceResponse();
		}

		Map<String, String> params = endpoint.getQueryParams();
		String sessionParam = params.get("session");
		if (endpoint.getKind() == EndpointKind.CONTENTS) {
			return session.handleContentsRequest(
					sessionParam,
					params.get("api"),
					params.get("vid"),
					params.get("cid")).toWebResourceResponse();
		}
		return session.handleImageRequest(sessionParam, params.get("token")).toWebResourceResponse();
	}

	/**
	 * Comici 漫画ビューアー（無料公開・有料フォールバック両対応）の CSS スタイルを返す。
	 * Android WebView のライト/ダーク両テーマに馴染む配色を使用する。
	 */
	public static String getComiciCss() {
		return ".fm-comici-episode { max-width: 900px; margin: 0 auto; text-align: initial; } "
				+ ".fm-comici-episode .fm-comici-header { margin: 0 0 1em; } "
				+ ".fm-comici-episode .fm-comici-pages { display: block; margin: 0; padding: 0; } "
				+ ".fm-comici-episode .fm-comici-page { margin: 0 0 12px; padding: 0; text-align: center; } "
				+ ".fm-comici-episode canvas.fm-comici-canvas { display: block !important; max-width: 100%; height: auto; margin: 0 auto; } "
				+ ".fm-comici-episode .fm-comici-status { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid rgba(128,128,128,0.35); border-radius: 4px; "
				+ "background: rgba(128,128,128,0.12); color: inherit; font-size: 0.9em; text-align: center; } "
				+ ".fm-comici-episode .fm-comici-thumbnail { margin: 0 0 12px; padding: 0; } "
				+ ".fm-comici-episode .fm-comici-thumb-img { display: block; max-width: 240px; height: auto; } "
				+ ".fm-comici-episode .fm-comici-notice { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid rgba(128,128,128,0.35); border-radius: 4px; "
				+ "background: rgba(128,128,128,0.12); color: inherit; font-size: 0.9em; } "
				+ ".fm-comici-episode .fm-comici-retry { display: inline-block; margin: 6px 0 10px; padding: 6px 14px; "
				+ "border: 1px solid currentColor; border-radius: 4px; background: rgba(128,128,128,0.15); "
				+ "color: inherit; font-size: 0.9em; cursor: pointer; } "
				+ ".fm-comici-episode .fm-comici-fallback-link { margin: 6px 0 12px; font-size: 0.9em; text-align: center; }";
	}

	/**
	 * Comici ビューアーレンダラーを読み込む script タグを返す。
	 *
	 * @param sessionToken セッション識別トークン
	 * @return defer 属性付き script タグ文字列（トークン不正時は空文字列）
	 */
	public static String buildScriptTag(String sessionToken) {
		if (sessionToken == null || !SESSION_TOKEN_PATTERN.matcher(sessionToken).matches()) {
			return "";
		}
		return "<script src=\"" + RENDERER_JS_URL
				+ "\" data-comici-session=\"" + sessionToken + "\" defer></script>";
	}

	private static void collectValidatedPages(JsonElement resultElem, Map<Integer, PageRecord> out) {
		if (resultElem == null || !resultElem.isJsonArray()) {
			return;
		}
		JsonArray resultArr = resultElem.getAsJsonArray();
		for (int i = 0; i < resultArr.size(); i++) {
			JsonElement elem = resultArr.get(i);
			if (elem == null || !elem.isJsonObject()) {
				continue;
			}
			JsonObject item = elem.getAsJsonObject();

			String imageUrl = getAsStringOrNull(item.get("imageUrl"));
			List<Integer> scramble = parseScramble(item.get("scramble"));
			Integer width = parsePositiveInt(item.get("width"));
			Integer height = parsePositiveInt(item.get("height"));
			Integer sort = parseBoundedInt(item.get("sort"), 0, MAX_PAGES - 1);

			if (imageUrl == null || !isAllowedImageUrl(imageUrl)) {
				continue;
			}
			if (scramble == null || width == null || height == null || sort == null) {
				continue;
			}
			if (!out.containsKey(sort)) {
				out.put(sort, new PageRecord(sort, trimAsciiSpaces(imageUrl), width, height, scramble));
			}
		}
	}

	private static String getAsStringOrNull(JsonElement elem) {
		if (elem == null || !elem.isJsonPrimitive()) {
			return null;
		}
		JsonPrimitive prim = elem.getAsJsonPrimitive();
		return prim.isString() ? prim.getAsString() : null;
	}

	private static Integer parsePositiveInt(JsonElement elem) {
		return parseBoundedInt(elem, 1, Integer.MAX_VALUE);
	}

	private static Integer parseStrictInt(JsonElement elem, int min, int max) {
		if (elem == null || !elem.isJsonPrimitive()) {
			return null;
		}
		JsonPrimitive prim = elem.getAsJsonPrimitive();
		if (!prim.isNumber()) {
			return null;
		}
		return parseIntInRange(prim.getAsNumber().toString(), min, max);
	}

	private static Integer parseBoundedInt(JsonElement elem, int min, int max) {
		if (elem == null || !elem.isJsonPrimitive()) {
			return null;
		}
		JsonPrimitive prim = elem.getAsJsonPrimitive();
		if (prim.isBoolean()) {
			return null;
		}
		String raw;
		if (prim.isNumber()) {
			raw = prim.getAsNumber().toString();
		} else if (prim.isString()) {
			raw = trimAsciiSpaces(prim.getAsString());
			// PHP の ctype_digit 相当（非負整数の文字列表現のみ許可）
			if (!DIGITS_ONLY_PATTERN.matcher(raw).matches()) {
				return null;
			}
		} else {
			return null;
		}
		return parseIntInRange(raw, min, max);
	}

	private static Integer parseIntInRange(String raw, int min, int max) {
		if (!SIGNED_INT_PATTERN.matcher(raw).matches()) {
			return null;
		}
		try {
			long val = Long.parseLong(raw);
			if (val < min || val > max) {
				return null;
			}
			return (int) val;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static EndpointResponse jsonError(int statusCode, String reason, String errorCode) {
		JsonObject obj = new JsonObject();
		obj.addProperty("ok", false);
		obj.addProperty("error", errorCode);
		return jsonResponse(statusCode, reason, obj);
	}

	private static EndpointResponse jsonResponse(int statusCode, String reason, JsonObject bodyObj) {
		byte[] bytes = GSON.toJson(bodyObj).getBytes(StandardCharsets.UTF_8);
		Map<String, String> headers = new HashMap<>();
		headers.put("Access-Control-Allow-Origin", "*");
		headers.put("Cache-Control", "no-store");
		headers.put("X-Content-Type-Options", "nosniff");
		return new EndpointResponse(statusCode, reason, "application/json", "UTF-8", headers, bytes);
	}

	private static Map<String, String> parseRawQuery(String rawQuery) {
		Map<String, String> map = new HashMap<>();
		if (rawQuery == null || rawQuery.isEmpty()) {
			return map;
		}
		int start = 0;
		int len = rawQuery.length();
		while (start <= len) {
			int amp = rawQuery.indexOf('&', start);
			String pair = amp >= 0 ? rawQuery.substring(start, amp) : rawQuery.substring(start);
			if (!pair.isEmpty()) {
				int eq = pair.indexOf('=');
				String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
				String rawVal = eq >= 0 ? pair.substring(eq + 1) : "";
				String key = urlDecodeUtf8(rawKey);
				String val = urlDecodeUtf8(rawVal);
				if (key != null && !key.isEmpty() && val != null && !map.containsKey(key)) {
					map.put(key, val);
				}
			}
			if (amp < 0) {
				break;
			}
			start = amp + 1;
		}
		return map;
	}

	private static String extractMimeType(String rawContentType) {
		if (rawContentType == null) {
			return "";
		}
		int semi = rawContentType.indexOf(';');
		String base = semi >= 0 ? rawContentType.substring(0, semi) : rawContentType;
		return base.trim().toLowerCase(Locale.ROOT);
	}

	private static String urlEncodeUtf8(String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		StringBuilder sb = new StringBuilder(bytes.length);
		final char[] hexDigits = "0123456789ABCDEF".toCharArray();
		for (byte b : bytes) {
			int c = b & 0xFF;
			if ((c >= 'A' && c <= 'Z')
					|| (c >= 'a' && c <= 'z')
					|| (c >= '0' && c <= '9')
					|| c == '-' || c == '_' || c == '.' || c == '~') {
				sb.append((char) c);
			} else {
				sb.append('%')
						.append(hexDigits[c >>> 4])
						.append(hexDigits[c & 0x0F]);
			}
		}
		return sb.toString();
	}

	private static String urlDecodeUtf8(String value) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(value.length());
		int len = value.length();
		int i = 0;
		while (i < len) {
			char ch = value.charAt(i);
			if (ch == '+') {
				out.write(' ');
				i++;
			} else if (ch == '%') {
				if (i + 2 >= len) {
					return null;
				}
				int hi = Character.digit(value.charAt(i + 1), 16);
				int lo = Character.digit(value.charAt(i + 2), 16);
				if (hi < 0 || lo < 0) {
					return null;
				}
				out.write((hi << 4) | lo);
				i += 3;
			} else if (ch < 0x80) {
				out.write(ch);
				i++;
			} else {
				int cp = value.codePointAt(i);
				int charCount = Character.charCount(cp);
				byte[] utf8 = value.substring(i, i + charCount).getBytes(StandardCharsets.UTF_8);
				out.write(utf8, 0, utf8.length);
				i += charCount;
			}
		}
		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}

	private static String trimAsciiSpaces(String s) {
		if (s == null || s.isEmpty()) {
			return "";
		}
		int start = 0;
		int end = s.length();
		while (start < end && s.charAt(start) == ' ') {
			start++;
		}
		while (end > start && s.charAt(end - 1) == ' ') {
			end--;
		}
		return s.substring(start, end);
	}

	private static String trimTrailingSlashes(String s) {
		int end = s.length();
		while (end > 0 && s.charAt(end - 1) == '/') {
			end--;
		}
		return s.substring(0, end);
	}

	private static String generateRandomHexToken() {
		byte[] bytes = new byte[16];
		SECURE_RANDOM.nextBytes(bytes);
		char[] hex = new char[bytes.length * 2];
		final char[] digits = "0123456789abcdef".toCharArray();
		for (int i = 0; i < bytes.length; i++) {
			int v = bytes[i] & 0xFF;
			hex[i * 2] = digits[v >>> 4];
			hex[i * 2 + 1] = digits[v & 0x0F];
		}
		return new String(hex);
	}
}
