package org.fox.ttrss.util;

import android.content.Context;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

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
import java.security.GeneralSecurityException;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 記事表示用 WebView に対して小学館 Web マンガ基盤（manga-one.com / www.corocoro.jp,
 * .fm-shogakukan-viewer）の検出・アセット配信・オンデマンド Protobuf API 解決・
 * AES-256-CBC 復号画像中継・ライト/ダーク対応 CSS・スクリプトタグを提供する補助クラス。
 */
public final class ShogakukanWebViewSupport {
	private static final String TAG = ShogakukanWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/shogakukan/shogakukan-renderer.js";
	public static final String VIEWER_ENDPOINT_PATH = "/shogakukan/viewer";
	public static final String IMAGE_ENDPOINT_PATH = "/shogakukan/image";
	public static final String VIEWER_ENDPOINT_URL =
			"https://" + ASSET_HOST + VIEWER_ENDPOINT_PATH;
	public static final String IMAGE_ENDPOINT_URL =
			"https://" + ASSET_HOST + IMAGE_ENDPOINT_PATH;

	public static final String SITE_MANGAONE = "mangaone";
	public static final String SITE_COROCORO = "corocoro";

	public static final int MAX_PAGES = 500;
	public static final long IMAGE_TOKEN_TTL_MILLIS = 1500_000L;
	public static final int MAX_API_BYTES = 4 * 1024 * 1024;
	public static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
	public static final int HTTP_TIMEOUT_SECONDS = 15;

	private static final int MAX_STORED_TOKENS = 2000;
	private static final int MAX_PROTOBUF_FIELDS = 20000;
	private static final String ASSET_RENDERER_JS = "shogakukan/shogakukan-renderer.js";
	private static final String DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern CONTROL_OR_BACKSLASH_SPACE_PATTERN =
			Pattern.compile("[\\x00-\\x1f\\x7f\\\\\\s]");
	private static final Pattern DIGITS_ONLY_PATTERN = Pattern.compile("^[0-9]{1,10}$");
	private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
	private static final Pattern HEX_32_PATTERN = Pattern.compile("^[0-9a-f]{32}$");
	private static final Pattern SESSION_TOKEN_PATTERN = Pattern.compile("^[0-9a-f]{32}$");

	private static final Set<Integer> UNAVAILABLE_HTTP_STATUSES = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(307, 401, 403, 404, 410)));

	private static final class SiteConfig {
		final String host;
		final String apiMethod;
		final String origin;
		final String referer;
		final Set<String> cdnHosts;
		final boolean needsTitleId;

		SiteConfig(
				String host,
				String apiMethod,
				String origin,
				String referer,
				List<String> cdnHosts,
				boolean needsTitleId) {
			this.host = host;
			this.apiMethod = apiMethod;
			this.origin = origin;
			this.referer = referer;
			this.cdnHosts = Collections.unmodifiableSet(new HashSet<>(cdnHosts));
			this.needsTitleId = needsTitleId;
		}
	}

	private static final Map<String, SiteConfig> SITES;
	private static final Set<String> ALLOWED_HTTP_HOSTS;

	static {
		Map<String, SiteConfig> siteMap = new LinkedHashMap<>();
		siteMap.put(SITE_MANGAONE, new SiteConfig(
				"manga-one.com",
				"POST",
				"https://manga-one.com",
				"https://manga-one.com/",
				Collections.singletonList("app.manga-one.com"),
				true));
		siteMap.put(SITE_COROCORO, new SiteConfig(
				"www.corocoro.jp",
				"PUT",
				"https://www.corocoro.jp",
				"https://www.corocoro.jp/",
				Collections.singletonList("img.www.corocoro.jp"),
				false));
		SITES = Collections.unmodifiableMap(siteMap);

		Set<String> hostSet = new HashSet<>();
		for (SiteConfig cfg : SITES.values()) {
			hostSet.add(cfg.host);
			hostSet.addAll(cfg.cdnHosts);
		}
		ALLOWED_HTTP_HOSTS = Collections.unmodifiableSet(hostSet);
	}

	private static final Gson GSON = new Gson();
	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	/**
	 * 記事内の許可された小学館 Web マンガ基盤ビューアー対象（site + titleId + chapterId）を保持する不変クラス。
	 */
	public static final class ViewerTarget {
		private final String site;
		private final int titleId;
		private final int chapterId;

		public ViewerTarget(String site, int titleId, int chapterId) {
			this.site = site;
			this.titleId = titleId;
			this.chapterId = chapterId;
		}

		public String getSite() {
			return site;
		}

		public int getTitleId() {
			return titleId;
		}

		public int getChapterId() {
			return chapterId;
		}

		public String toKey() {
			return site + "\n" + titleId + "\n" + chapterId;
		}
	}

	/**
	 * 記事 HTML 内の小学館 Web マンガ基盤要素検出結果を保持する不変クラス。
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
		 * 小学館 Web マンガ基盤エピソード用マークアップ（無料または有料案内カード）が存在するかを返す。
		 */
		public boolean hasEpisodeMarkup() {
			return episodeMarkup;
		}

		/**
		 * 有効な属性を備えたオンデマンドビューアープレースホルダが存在するかを返す。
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
		VIEWER,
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
	 * Protobuf API レスポンスから抽出した単一ページ情報。
	 */
	public static final class ViewerPage {
		private final String url;
		private final int width;
		private final int height;
		private final String alt;

		public ViewerPage(String url, int width, int height, String alt) {
			this.url = url;
			this.width = width;
			this.height = height;
			this.alt = alt == null ? "" : alt;
		}

		public String getUrl() {
			return url;
		}

		public int getWidth() {
			return width;
		}

		public int getHeight() {
			return height;
		}

		public String getAlt() {
			return alt;
		}
	}

	/**
	 * ビューアー API の Protobuf バイナリ解析結果。
	 */
	public static final class ParsedViewerResponse {
		private final boolean ok;
		private final String error;
		private final List<ViewerPage> pages;
		private final String aesKeyHex;
		private final String aesIvHex;
		private final boolean encrypted;

		private ParsedViewerResponse(
				boolean ok,
				String error,
				List<ViewerPage> pages,
				String aesKeyHex,
				String aesIvHex,
				boolean encrypted) {
			this.ok = ok;
			this.error = error == null ? "" : error;
			this.pages = pages == null
					? Collections.<ViewerPage>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(pages));
			this.aesKeyHex = aesKeyHex == null ? "" : aesKeyHex;
			this.aesIvHex = aesIvHex == null ? "" : aesIvHex;
			this.encrypted = encrypted;
		}

		public boolean isOk() {
			return ok;
		}

		public String getError() {
			return error;
		}

		public List<ViewerPage> getPages() {
			return pages;
		}

		public String getAesKeyHex() {
			return aesKeyHex;
		}

		public String getAesIvHex() {
			return aesIvHex;
		}

		public boolean isEncrypted() {
			return encrypted;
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

		public HttpResult(
				int statusCode,
				String contentType,
				byte[] body,
				String error) {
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
	 * 小学館 API・画像 CDN への HTTP 通信抽象（リダイレクト禁止）。
	 */
	public interface HttpTransport {
		HttpResult request(String method, String url, Map<String, String> headers, int maxBytes) throws IOException;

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

	private static final class ImageTokenEntry {
		final String site;
		final String imageUrl;
		final String aesKeyHex;
		final String aesIvHex;
		final long expiresAtMillis;

		ImageTokenEntry(
				String site,
				String imageUrl,
				String aesKeyHex,
				String aesIvHex,
				long expiresAtMillis) {
			this.site = site;
			this.imageUrl = imageUrl;
			this.aesKeyHex = aesKeyHex;
			this.aesIvHex = aesIvHex;
			this.expiresAtMillis = expiresAtMillis;
		}
	}

	/**
	 * 許可ホスト（manga-one.com / www.corocoro.jp / 許可 CDN）と公開 IP のみへ接続し、
	 * リダイレクトを完全に禁止する OkHttp ベースの HTTP 実装。
	 */
	private static final class OkHttpTransport implements HttpTransport {
		private static final Dns SAFE_PUBLIC_DNS = new Dns() {
			@Override
			public List<InetAddress> lookup(String hostname) throws UnknownHostException {
				String lower = hostname == null ? "" : hostname.toLowerCase(Locale.ROOT);
				if (!ALLOWED_HTTP_HOSTS.contains(lower)) {
					throw new UnknownHostException("Blocked non-allowlisted host: " + hostname);
				}
				List<InetAddress> addresses = Dns.SYSTEM.lookup(hostname);
				if (addresses.isEmpty()) {
					throw new UnknownHostException("Empty DNS result for: " + hostname);
				}
				for (InetAddress address : addresses) {
					if (!ComiciWebViewSupport.isPublicIpAddress(address)) {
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
		public HttpResult request(String method, String url, Map<String, String> headers, int maxBytes)
				throws IOException {
			if (!isAllowedOutboundUrl(url)) {
				return new HttpResult(0, "", null, "invalid_url");
			}

			String upperMethod = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
			Request.Builder reqBuilder = new Request.Builder()
					.url(trimAsciiSpaces(url))
					.header("User-Agent", DEFAULT_USER_AGENT);

			if ("GET".equals(upperMethod)) {
				reqBuilder.get();
			} else if ("POST".equals(upperMethod)) {
				reqBuilder.post(RequestBody.create(new byte[0], null));
			} else if ("PUT".equals(upperMethod)) {
				reqBuilder.put(RequestBody.create(new byte[0], null));
			} else {
				return new HttpResult(0, "", null, "invalid_method");
			}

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

		@Override
		public void cancelAll() {
			for (Call call : new ArrayList<>(activeCalls)) {
				call.cancel();
			}
			activeCalls.clear();
		}

		private static boolean isAllowedOutboundUrl(String url) {
			if (url == null || url.isEmpty() || CONTROL_OR_BACKSLASH_SPACE_PATTERN.matcher(url).find()) {
				return false;
			}
			URI uri;
			try {
				uri = new URI(url);
			} catch (URISyntaxException e) {
				return false;
			}
			String scheme = uri.getScheme();
			String host = uri.getHost();
			if (scheme == null || !"https".equalsIgnoreCase(scheme) || host == null) {
				return false;
			}
			if (uri.getRawUserInfo() != null || uri.getPort() != -1) {
				return false;
			}
			return ALLOWED_HTTP_HOSTS.contains(host.toLowerCase(Locale.ROOT));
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
	 * 記事インスタンスごとに小学館 Web マンガ基盤の認可・短期画像トークン・HTTP 通信ライフサイクルを管理するセッション。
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
		 * 記事検出結果から本番用の小学館セッションを生成する。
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
		 * ビュー破棄時にセッションを無効化し、インメモリトークン破棄および進行中 HTTP 通信を全キャンセルする。
		 */
		public void close() {
			if (closed.compareAndSet(false, true)) {
				imageTokens.clear();
				transport.cancelAll();
			}
		}

		/**
		 * {@code /shogakukan/viewer} リクエストを処理し、ページ一覧とインメモリ短期画像トークンを返す。
		 * AES-256-CBC 鍵・IV や実画像 URL は一切返却しない。
		 */
		public EndpointResponse handleViewerRequest(
				String sessionParam,
				String siteParam,
				String tidParam,
				String cidParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}

			String effectiveTidRaw = (tidParam == null || tidParam.isEmpty()) ? "0" : tidParam;
			if (siteParam == null || cidParam == null
					|| CONTROL_CHAR_PATTERN.matcher(siteParam).find()
					|| CONTROL_CHAR_PATTERN.matcher(effectiveTidRaw).find()
					|| CONTROL_CHAR_PATTERN.matcher(cidParam).find()) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			String site = trimAsciiSpaces(siteParam);
			Integer titleId = parseNonNegativeIntString(trimAsciiSpaces(effectiveTidRaw));
			Integer chapterId = parsePositiveIntString(trimAsciiSpaces(cidParam));
			if (titleId == null || chapterId == null
					|| buildEpisodeUrl(site, titleId.intValue(), chapterId.intValue()) == null) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			ViewerTarget lookup = new ViewerTarget(site, titleId.intValue(), chapterId.intValue());
			if (!allowedViewers.containsKey(lookup.toKey())) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			SiteConfig cfg = SITES.get(site);
			String apiUrl = buildApiUrl(site, titleId.intValue(), chapterId.intValue());
			if (cfg == null || apiUrl == null) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			Map<String, String> apiHeaders = new LinkedHashMap<>();
			apiHeaders.put("Accept", "*/*");
			apiHeaders.put("Origin", cfg.origin);
			apiHeaders.put("Referer", cfg.referer);

			HttpResult apiRes;
			try {
				apiRes = transport.request(cfg.apiMethod, apiUrl, apiHeaders, MAX_API_BYTES);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "api_fetch_failed");
			}

			int status = apiRes.getStatusCode();
			if (UNAVAILABLE_HTTP_STATUSES.contains(Integer.valueOf(status))) {
				return jsonError(200, "OK", "episode_unavailable");
			}
			if (status >= 300 && status < 400) {
				return jsonError(502, "Bad Gateway", "redirect_forbidden");
			}
			if (status != 200 || apiRes.getBody().length == 0) {
				String err = status > 0
						? ("http_" + status)
						: (!apiRes.getError().isEmpty() ? apiRes.getError() : "api_fetch_failed");
				return jsonError(502, "Bad Gateway", err);
			}

			ParsedViewerResponse parsed = parseViewerResponse(site, apiRes.getBody());
			if (!parsed.isOk()) {
				return jsonError(502, "Bad Gateway", parsed.getError());
			}
			List<ViewerPage> pages = parsed.getPages();
			if (pages.isEmpty()) {
				return jsonError(200, "OK", "episode_unavailable");
			}

			long expiresAt = clockMillis.getAsLong() + IMAGE_TOKEN_TTL_MILLIS;
			cleanupTokensIfNeeded();

			JsonArray pagesJson = new JsonArray();
			for (int idx = 0; idx < pages.size(); idx++) {
				ViewerPage page = pages.get(idx);
				String imageToken = generateRandomHexToken();
				imageTokens.put(
						imageToken,
						new ImageTokenEntry(
								site,
								page.getUrl(),
								parsed.getAesKeyHex(),
								parsed.getAesIvHex(),
								expiresAt));

				JsonObject pageObj = new JsonObject();
				pageObj.addProperty("index", idx);
				pageObj.addProperty("width", page.getWidth());
				pageObj.addProperty("height", page.getHeight());
				pageObj.addProperty("alt", page.getAlt());
				pageObj.addProperty("token", imageToken);
				pagesJson.add(pageObj);
			}

			JsonObject root = new JsonObject();
			root.addProperty("ok", true);
			root.addProperty("site", site);
			root.addProperty("titleId", titleId.intValue());
			root.addProperty("chapterId", chapterId.intValue());
			root.addProperty("totalPages", pagesJson.size());
			root.add("pages", pagesJson);
			return jsonResponse(200, "OK", root);
		}

		/**
		 * {@code /shogakukan/image} リクエストを処理し、トークン検証の上で
		 * 必要に応じた AES-256-CBC 復号およびマジックバイト検証済み画像を返却する（リダイレクト禁止）。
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

			SiteConfig cfg = SITES.get(entry.site);
			if (cfg == null
					|| !isAllowedCdnUrl(entry.site, entry.imageUrl)
					|| !isValidCryptoPairOrEmpty(entry.aesKeyHex, entry.aesIvHex, entry.imageUrl)) {
				return jsonError(502, "Bad Gateway", "invalid_params");
			}

			Map<String, String> headers = new LinkedHashMap<>();
			headers.put("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
			headers.put("Origin", cfg.origin);
			headers.put("Referer", cfg.referer);

			HttpResult res;
			try {
				res = transport.request("GET", entry.imageUrl, headers, MAX_IMAGE_BYTES);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "network_error");
			}

			int status = res.getStatusCode();
			if (status >= 300 && status < 400) {
				return jsonError(502, "Bad Gateway", "redirect_forbidden");
			}
			if (status != 200 || res.getBody().length == 0) {
				String err = status > 0
						? ("http_" + status)
						: (!res.getError().isEmpty() ? res.getError() : "image_fetch_failed");
				return jsonError(502, "Bad Gateway", err);
			}

			byte[] plain = res.getBody();
			if (!entry.aesKeyHex.isEmpty() && !entry.aesIvHex.isEmpty()) {
				plain = decryptAes256Cbc(plain, entry.aesKeyHex, entry.aesIvHex);
				if (plain == null || plain.length == 0) {
					return jsonError(502, "Bad Gateway", "decrypt_failed");
				}
			}

			String mime = detectImageMimeFromMagicBytes(plain);
			if (mime == null) {
				return jsonError(502, "Bad Gateway", "invalid_image_magic");
			}

			Map<String, String> respHeaders = new HashMap<>();
			respHeaders.put("Access-Control-Allow-Origin", "*");
			respHeaders.put("Cache-Control", "no-store");
			respHeaders.put("X-Content-Type-Options", "nosniff");
			return new EndpointResponse(200, "OK", mime, null, respHeaders, plain);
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
	}

	private ShogakukanWebViewSupport() {
	}

	/**
	 * 対応サイト識別子一覧を返す。
	 */
	public static List<String> supportedSites() {
		return Collections.unmodifiableList(new ArrayList<>(SITES.keySet()));
	}

	/**
	 * 記事 HTML を走査し、小学館 Web マンガ基盤マークアップおよびオンデマンドビューアー要素の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.NONE;
		}

		// 小学館関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-shogakukan-") && !lower.contains("data-fm-shogakukan-")) {
			return Detection.NONE;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasEpisode = !body.select(
				".fm-shogakukan-episode, .fm-shogakukan-header, .fm-shogakukan-title, .fm-shogakukan-meta, "
						+ ".fm-shogakukan-viewer, .fm-shogakukan-thumbnail, .fm-shogakukan-intro, "
						+ ".fm-shogakukan-status, .fm-shogakukan-notice, .fm-shogakukan-fallback-link")
				.isEmpty();

		Map<String, ViewerTarget> viewersMap = new LinkedHashMap<>();
		for (Element viewer : body.select(
				".fm-shogakukan-viewer[data-fm-shogakukan-site][data-fm-shogakukan-cid]")) {
			String rawSite = viewer.attr("data-fm-shogakukan-site");
			String rawTid = viewer.attr("data-fm-shogakukan-tid");
			String rawCid = viewer.attr("data-fm-shogakukan-cid");
			String effectiveTid = rawTid.isEmpty() ? "0" : rawTid;

			if (CONTROL_CHAR_PATTERN.matcher(rawSite).find()
					|| CONTROL_CHAR_PATTERN.matcher(effectiveTid).find()
					|| CONTROL_CHAR_PATTERN.matcher(rawCid).find()) {
				continue;
			}

			String site = trimAsciiSpaces(rawSite);
			Integer tid = parseNonNegativeIntString(trimAsciiSpaces(effectiveTid));
			Integer cid = parsePositiveIntString(trimAsciiSpaces(rawCid));
			if (tid == null || cid == null
					|| buildEpisodeUrl(site, tid.intValue(), cid.intValue()) == null) {
				continue;
			}

			ViewerTarget target = new ViewerTarget(site, tid.intValue(), cid.intValue());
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
	 * サイト識別子と ID から正規エピソード URL を組み立てる。不正時は {@code null}。
	 */
	public static String buildEpisodeUrl(String site, int titleId, int chapterId) {
		SiteConfig cfg = site == null ? null : SITES.get(site);
		if (cfg == null || chapterId <= 0) {
			return null;
		}
		if (cfg.needsTitleId) {
			if (titleId <= 0) {
				return null;
			}
			return "https://" + cfg.host + "/manga/" + titleId + "/chapter/" + chapterId;
		}
		if (titleId < 0) {
			return null;
		}
		return "https://" + cfg.host + "/chapter/" + chapterId + "/viewer";
	}

	/**
	 * サイト別の Protobuf API エンドポイント URL を組み立てる。不正時は {@code null}。
	 */
	public static String buildApiUrl(String site, int titleId, int chapterId) {
		if (buildEpisodeUrl(site, titleId, chapterId) == null) {
			return null;
		}
		if (SITE_MANGAONE.equals(site)) {
			return "https://manga-one.com/api/client?rq=viewer_v2"
					+ "&title_id=" + titleId
					+ "&chapter_id=" + chapterId
					+ "&free_point=0&event_point=0&paid_point=0";
		}
		if (SITE_COROCORO.equals(site)) {
			return "https://www.corocoro.jp/api/csr?rq=chapter/viewer"
					+ "&chapter_id=" + chapterId
					+ "&use_ticket=0&event_point=0&paid_point=0";
		}
		return null;
	}

	/**
	 * 画像 URL が指定サイトの許可済み CDN ホストかつ安全な HTTPS URL か検証する。
	 */
	public static boolean isAllowedCdnUrl(String site, String url) {
		SiteConfig cfg = site == null ? null : SITES.get(site);
		if (cfg == null || url == null || url.isEmpty() || url.length() > 1024
				|| CONTROL_OR_BACKSLASH_SPACE_PATTERN.matcher(url).find()) {
			return false;
		}

		URI uri;
		try {
			uri = new URI(url);
		} catch (URISyntaxException e) {
			return false;
		}
		String scheme = uri.getScheme();
		String host = uri.getHost();
		if (scheme == null || !"https".equalsIgnoreCase(scheme) || host == null) {
			return false;
		}
		if (uri.getRawUserInfo() != null || uri.getPort() != -1 || uri.getRawFragment() != null) {
			return false;
		}
		if (!cfg.cdnHosts.contains(host.toLowerCase(Locale.ROOT))) {
			return false;
		}
		String path = uri.getRawPath();
		return path != null && !path.isEmpty() && !"/".equals(path) && !path.contains("..");
	}

	/**
	 * ビューアー API の Protobuf バイナリを解析し、本編ページ一覧および AES-256-CBC 鍵・IV を返す。
	 */
	public static ParsedViewerResponse parseViewerResponse(String site, byte[] binary) {
		if (site == null || !SITES.containsKey(site)) {
			return new ParsedViewerResponse(false, "invalid_site", null, "", "", false);
		}
		if (binary == null || binary.length == 0) {
			return new ParsedViewerResponse(false, "empty_protobuf", null, "", "", false);
		}

		List<ProtobufWire.Field> fields =
				ProtobufWire.decodeSafe(binary, MAX_PROTOBUF_FIELDS, MAX_API_BYTES);
		if (fields == null) {
			return new ParsedViewerResponse(false, "invalid_protobuf", null, "", "", false);
		}

		List<ViewerPage> pages = new ArrayList<>();
		String aesKey;
		String aesIv;

		if (SITE_MANGAONE.equals(site)) {
			for (List<ProtobufWire.Field> viewerPage : ProtobufWire.allMessages(fields, 1, 0)) {
				// 本編ページ (#1: image) のみ採用し、#2 (imageWithAction 告知等) は除外する
				List<ProtobufWire.Field> img = ProtobufWire.firstMessage(viewerPage, 1, 1);
				if (img == null) {
					continue;
				}
				String imgUrl = trimAsciiSpaces(ProtobufWire.firstString(img, 1));
				if (!isAllowedCdnUrl(SITE_MANGAONE, imgUrl)) {
					return new ParsedViewerResponse(false, "invalid_image_url", null, "", "", false);
				}
				int w = clampNonNegativeInt(ProtobufWire.firstVarint(img, 2));
				int h = clampNonNegativeInt(ProtobufWire.firstVarint(img, 3));
				pages.add(new ViewerPage(imgUrl, w, h, ""));
			}
			aesKey = trimAsciiSpaces(ProtobufWire.firstString(fields, 3));
			aesIv = trimAsciiSpaces(ProtobufWire.firstString(fields, 4));
		} else {
			// 本編 (#2: pages) のみ採用し、#3 (beforeBanners) / #4 (afterBanners) は除外する
			// 注意: コロコロは #2 が height、#3 が width として格納されている
			for (List<ProtobufWire.Field> pageMsg : ProtobufWire.allMessages(fields, 2, 0)) {
				String imgUrl = trimAsciiSpaces(ProtobufWire.firstString(pageMsg, 1));
				if (!isAllowedCdnUrl(SITE_COROCORO, imgUrl)) {
					return new ParsedViewerResponse(false, "invalid_image_url", null, "", "", false);
				}
				int h = clampNonNegativeInt(ProtobufWire.firstVarint(pageMsg, 2));
				int w = clampNonNegativeInt(ProtobufWire.firstVarint(pageMsg, 3));
				String alt = trimAsciiSpaces(ProtobufWire.firstString(pageMsg, 4));
				pages.add(new ViewerPage(imgUrl, w, h, alt));
			}
			aesKey = trimAsciiSpaces(ProtobufWire.firstString(fields, 19));
			aesIv = trimAsciiSpaces(ProtobufWire.firstString(fields, 20));
		}

		if (pages.size() > MAX_PAGES) {
			return new ParsedViewerResponse(false, "too_many_pages", null, "", "", false);
		}

		String normKey = aesKey.toLowerCase(Locale.ROOT);
		String normIv = aesIv.toLowerCase(Locale.ROOT);
		boolean encrypted = false;

		if (!pages.isEmpty()) {
			String cryptoError = validatePageCryptoParams(pages, normKey, normIv);
			if (!cryptoError.isEmpty()) {
				return new ParsedViewerResponse(false, cryptoError, null, "", "", false);
			}
			encrypted = !normKey.isEmpty() && !normIv.isEmpty();
			if (!encrypted) {
				normKey = "";
				normIv = "";
			}
		}

		return new ParsedViewerResponse(true, "", pages, normKey, normIv, encrypted);
	}

	/**
	 * AES-256-CBC（PKCS#7/PKCS#5 パディング）で暗号化画像バイト列を復号する。失敗時は {@code null}。
	 */
	public static byte[] decryptAes256Cbc(byte[] ciphertext, String aesKeyHex, String aesIvHex) {
		if (ciphertext == null || ciphertext.length == 0
				|| aesKeyHex == null || aesIvHex == null) {
			return null;
		}
		String normKey = aesKeyHex.toLowerCase(Locale.ROOT);
		String normIv = aesIvHex.toLowerCase(Locale.ROOT);
		if (!HEX_64_PATTERN.matcher(normKey).matches() || !HEX_32_PATTERN.matcher(normIv).matches()) {
			return null;
		}
		byte[] keyBytes = decodeHex(normKey);
		byte[] ivBytes = decodeHex(normIv);
		if (keyBytes == null || ivBytes == null || keyBytes.length != 32 || ivBytes.length != 16) {
			return null;
		}
		try {
			Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
			cipher.init(
					Cipher.DECRYPT_MODE,
					new SecretKeySpec(keyBytes, "AES"),
					new IvParameterSpec(ivBytes));
			byte[] plain = cipher.doFinal(ciphertext);
			return (plain == null || plain.length == 0) ? null : plain;
		} catch (GeneralSecurityException e) {
			return null;
		}
	}

	/**
	 * 画像バイナリ先頭のマジックバイトから MIME タイプを判定する。非画像なら {@code null}。
	 */
	public static String detectImageMimeFromMagicBytes(byte[] body) {
		if (body == null) {
			return null;
		}
		int len = body.length;
		if (len >= 12
				&& body[0] == 'R' && body[1] == 'I' && body[2] == 'F' && body[3] == 'F'
				&& body[8] == 'W' && body[9] == 'E' && body[10] == 'B' && body[11] == 'P') {
			return "image/webp";
		}
		if (len >= 3
				&& (body[0] & 0xFF) == 0xFF
				&& (body[1] & 0xFF) == 0xD8
				&& (body[2] & 0xFF) == 0xFF) {
			return "image/jpeg";
		}
		if (len >= 8
				&& (body[0] & 0xFF) == 0x89
				&& body[1] == 'P' && body[2] == 'N' && body[3] == 'G'
				&& body[4] == '\r' && body[5] == '\n'
				&& body[6] == 0x1A && body[7] == '\n') {
			return "image/png";
		}
		if (len >= 6
				&& body[0] == 'G' && body[1] == 'I' && body[2] == 'F'
				&& body[3] == '8' && (body[4] == '7' || body[4] == '9') && body[5] == 'a') {
			return "image/gif";
		}
		if (len >= 12
				&& body[4] == 'f' && body[5] == 't' && body[6] == 'y' && body[7] == 'p'
				&& body[8] == 'a' && body[9] == 'v' && body[10] == 'i'
				&& (body[11] == 'f' || body[11] == 's')) {
			return "image/avif";
		}
		return null;
	}

	/**
	 * 許可された仮想アセット URL と完全一致する場合のみ APK 内アセットパスを返す。
	 */
	public static String resolveAssetPath(String url) {
		if (RENDERER_JS_URL.equals(url)) {
			return ASSET_RENDERER_JS;
		}
		return null;
	}

	/**
	 * 仮想ホスト上の小学館動的エンドポイント（{@code /shogakukan/viewer}, {@code /shogakukan/image}）を解析する。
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
		if (VIEWER_ENDPOINT_PATH.equals(path)) {
			kind = EndpointKind.VIEWER;
		} else if (IMAGE_ENDPOINT_PATH.equals(path)) {
			kind = EndpointKind.IMAGE;
		} else {
			return null;
		}

		return new ParsedEndpointRequest(kind, parseRawQuery(uri.getRawQuery()));
	}

	/**
	 * WebView からのリクエストをインターセプトし、小学館同梱スクリプトまたは動的 API/復号画像レスポンスを返す。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param session 現在の記事用小学館セッション（未設定時は {@code null}）
	 * @param request WebView リクエスト
	 * @return レスポンス。対象外の場合は {@code null}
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
				Log.w(TAG, "Failed to load Shogakukan asset: " + assetPath, e);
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
		if (endpoint.getKind() == EndpointKind.VIEWER) {
			return session.handleViewerRequest(
					sessionParam,
					params.get("site"),
					params.get("tid"),
					params.get("cid")).toWebResourceResponse();
		}
		return session.handleImageRequest(sessionParam, params.get("token")).toWebResourceResponse();
	}

	/**
	 * 小学館 Web マンガ基盤（無料公開・有料案内カード両対応）の CSS スタイルを返す（ライト/ダーク両テーマ対応）。
	 * Android WebView の汎用 img 幅制限（{@code ArticleImageWebViewSupport}）と共存するため、
	 * サムネイルはコンテナ側（{@code .fm-shogakukan-thumbnail}）で最大幅を制限する。
	 *
	 * @param isDarkMode ダークモード表示の場合 {@code true}
	 * @return 小学館ビューアー向け CSS ルール文字列
	 */
	public static String getShogakukanCss(boolean isDarkMode) {
		String mutedColor = isDarkMode ? "#9ca3af" : "#666666";
		String noticeBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d0d7de";
		String noticeBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#f6f8fa";
		String noticeColor = isDarkMode ? "#d1d5db" : "#444444";
		String retryBorder = isDarkMode ? "rgba(255, 255, 255, 0.35)" : "#888888";
		String retryBg = isDarkMode ? "rgba(255, 255, 255, 0.12)" : "transparent";

		return ".fm-shogakukan-episode { max-width: 900px; margin: 0 auto; text-align: initial; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-header { margin: 0 0 0.75rem; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-title { margin: 0 0 0.25rem; font-size: 1.1em; line-height: 1.4; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-meta { margin: 0; color: " + mutedColor + "; font-size: 0.85em; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-thumbnail { margin: 0.5rem auto; text-align: center; "
				+ "max-width: 240px !important; max-width: min(240px, 100%) !important; } "
				+ ".fm-shogakukan-episode img.fm-shogakukan-thumbnail-img { display: block !important; "
				+ "max-width: 240px; width: 100%; height: auto; margin: 0 auto; border-radius: 4px; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-intro { margin: 0.5rem 0; font-size: 0.92em; "
				+ "line-height: 1.55; white-space: pre-wrap; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-pages { display: flex; flex-direction: column; "
				+ "gap: 0.75rem; margin: 0.5rem 0; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-page { margin: 0; padding: 0; text-align: center; } "
				+ ".fm-shogakukan-episode img.fm-shogakukan-img { display: block !important; "
				+ "max-width: 100%; height: auto; margin: 0 auto; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-status { margin: 0.75rem 0; color: " + mutedColor + "; "
				+ "font-size: 0.9em; text-align: center; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-notice { margin: 0.75rem 0; padding: 0.75rem 1rem; "
				+ "border: 1px solid " + noticeBorder + "; border-radius: 6px; "
				+ "background: " + noticeBg + "; color: " + noticeColor + "; font-size: 0.9em; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-retry { display: inline-block; margin: 0.25rem 0 0.75rem; "
				+ "padding: 0.35rem 0.9rem; border: 1px solid " + retryBorder + "; border-radius: 4px; "
				+ "background: " + retryBg + "; color: inherit; font-size: 0.9em; cursor: pointer; } "
				+ ".fm-shogakukan-episode .fm-shogakukan-fallback-link { margin: 0.5rem 0 0; font-size: 0.85em; text-align: center; }";
	}

	/**
	 * 小学館ビューアーレンダラーを読み込む script タグを返す。
	 *
	 * @param sessionToken セッション識別トークン
	 * @return defer 属性付き script タグ文字列（トークン不正時は空文字列）
	 */
	public static String buildScriptTag(String sessionToken) {
		if (sessionToken == null || !SESSION_TOKEN_PATTERN.matcher(sessionToken).matches()) {
			return "";
		}
		return "<script src=\"" + RENDERER_JS_URL
				+ "\" data-shogakukan-session=\"" + sessionToken + "\" defer></script>";
	}

	private static String validatePageCryptoParams(List<ViewerPage> pages, String normKey, String normIv) {
		if (normKey.isEmpty() && normIv.isEmpty()) {
			for (ViewerPage page : pages) {
				if (isEncryptedImagePath(page.getUrl())) {
					return "missing_crypto_params";
				}
			}
			return "";
		}
		if (normKey.isEmpty() || normIv.isEmpty()) {
			return "invalid_crypto_params";
		}
		if (!HEX_64_PATTERN.matcher(normKey).matches() || !HEX_32_PATTERN.matcher(normIv).matches()) {
			return "invalid_crypto_params";
		}
		return "";
	}

	private static boolean isValidCryptoPairOrEmpty(String normKey, String normIv, String imageUrl) {
		if (normKey == null || normIv == null) {
			return false;
		}
		if (normKey.isEmpty() && normIv.isEmpty()) {
			return !isEncryptedImagePath(imageUrl);
		}
		return HEX_64_PATTERN.matcher(normKey).matches() && HEX_32_PATTERN.matcher(normIv).matches();
	}

	private static boolean isEncryptedImagePath(String url) {
		if (url == null || url.isEmpty()) {
			return false;
		}
		try {
			String path = new URI(url).getRawPath();
			return path != null && path.toLowerCase(Locale.ROOT).endsWith(".enc");
		} catch (URISyntaxException e) {
			return false;
		}
	}

	private static byte[] decodeHex(String hex) {
		int len = hex.length();
		if ((len & 1) != 0) {
			return null;
		}
		byte[] out = new byte[len / 2];
		for (int i = 0; i < len; i += 2) {
			int hi = Character.digit(hex.charAt(i), 16);
			int lo = Character.digit(hex.charAt(i + 1), 16);
			if (hi < 0 || lo < 0) {
				return null;
			}
			out[i / 2] = (byte) ((hi << 4) | lo);
		}
		return out;
	}

	private static int clampNonNegativeInt(Long val) {
		if (val == null || val.longValue() <= 0L) {
			return 0;
		}
		long v = val.longValue();
		return v > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) v;
	}

	private static Integer parsePositiveIntString(String raw) {
		if (raw == null || raw.isEmpty() || !DIGITS_ONLY_PATTERN.matcher(raw).matches()) {
			return null;
		}
		try {
			long val = Long.parseLong(raw);
			if (val < 1L || val > Integer.MAX_VALUE) {
				return null;
			}
			return Integer.valueOf((int) val);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static Integer parseNonNegativeIntString(String raw) {
		if (raw == null || raw.isEmpty() || !DIGITS_ONLY_PATTERN.matcher(raw).matches()) {
			return null;
		}
		try {
			long val = Long.parseLong(raw);
			if (val < 0L || val > Integer.MAX_VALUE) {
				return null;
			}
			return Integer.valueOf((int) val);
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
