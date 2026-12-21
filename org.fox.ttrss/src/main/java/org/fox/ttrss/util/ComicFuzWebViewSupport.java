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
import java.util.LinkedHashSet;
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
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 記事表示用 WebView に対して COMIC FUZ（comic-fuz.com, .fm-comicfuz-viewer）の
 * 検出・アセット配信・オンデマンド Protobuf API 解決・fuz_image_token Cookie 連携・
 * AES-256-CBC 復号画像中継・ライト/ダーク対応 CSS・スクリプトタグを提供する補助クラス。
 */
public final class ComicFuzWebViewSupport {
	private static final String TAG = ComicFuzWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/comicfuz/comicfuz-renderer.js";
	public static final String VIEWER_ENDPOINT_PATH = "/comicfuz/viewer";
	public static final String IMAGE_ENDPOINT_PATH = "/comicfuz/image";
	public static final String VIEWER_ENDPOINT_URL =
			"https://" + ASSET_HOST + VIEWER_ENDPOINT_PATH;
	public static final String IMAGE_ENDPOINT_URL =
			"https://" + ASSET_HOST + IMAGE_ENDPOINT_PATH;

	public static final String API_HOST = "api.comic-fuz.com";
	public static final String IMAGE_HOST = "img.comic-fuz.com";
	public static final String API_VIEWER_URL = "https://" + API_HOST + "/v1/web_manga_viewer_2";
	public static final String ORIGIN_URL = "https://comic-fuz.com";
	public static final String REFERER_URL = "https://comic-fuz.com/";

	public static final int MAX_PAGES = 500;
	public static final long IMAGE_TOKEN_TTL_MILLIS = 1500_000L;
	public static final int MAX_API_BYTES = 4 * 1024 * 1024;
	public static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
	public static final int HTTP_TIMEOUT_SECONDS = 15;

	private static final int MAX_STORED_TOKENS = 2000;
	private static final int MAX_PROTOBUF_FIELDS = 20000;
	private static final String ASSET_RENDERER_JS = "comicfuz/comicfuz-renderer.js";
	private static final String DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

	private static final MediaType PROTOBUF_MEDIA_TYPE = MediaType.parse("application/x-protobuf");

	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern CONTROL_OR_BACKSLASH_SPACE_PATTERN =
			Pattern.compile("[\\x00-\\x1f\\x7f\\\\\\s]");
	private static final Pattern POSITIVE_CHAPTER_ID_PATTERN = Pattern.compile("^[1-9][0-9]{0,9}$");
	private static final Pattern HEX_64_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
	private static final Pattern HEX_32_PATTERN = Pattern.compile("^[0-9a-f]{32}$");
	private static final Pattern SESSION_TOKEN_PATTERN = Pattern.compile("^[0-9a-f]{32}$");
	private static final Pattern FUZ_IMAGE_TOKEN_PATTERN = Pattern.compile("^[A-Za-z0-9._~+/=-]{8,256}$");

	private static final Set<Integer> UNAVAILABLE_HTTP_STATUSES = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(401, 402, 403, 404, 410)));
	private static final Set<String> ALLOWED_HTTP_HOSTS = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(API_HOST, IMAGE_HOST)));

	private static final Gson GSON = new Gson();
	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	/**
	 * 記事 HTML 内の COMIC FUZ 要素検出結果を保持する不変クラス。
	 */
	public static final class Detection {
		public static final Detection NONE = new Detection(false, false, Collections.<Integer>emptyList());

		private final boolean episodeMarkup;
		private final boolean viewerPlaceholder;
		private final List<Integer> chapterIds;

		public Detection(boolean episodeMarkup, boolean viewerPlaceholder, List<Integer> chapterIds) {
			this.episodeMarkup = episodeMarkup;
			this.viewerPlaceholder = viewerPlaceholder;
			this.chapterIds = chapterIds == null
					? Collections.<Integer>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(chapterIds));
		}

		/**
		 * COMIC FUZ エピソード用マークアップ（無料または有料案内カード）が存在するかを返す。
		 */
		public boolean hasEpisodeMarkup() {
			return episodeMarkup;
		}

		/**
		 * 有効な {@code data-fm-comicfuz-cid} 属性を備えたオンデマンドビューアープレースホルダが存在するかを返す。
		 */
		public boolean hasViewerPlaceholder() {
			return viewerPlaceholder;
		}

		/**
		 * 記事内で許可されたチャプター ID の一覧（出現順・重複排除）を返す。
		 */
		public List<Integer> getChapterIds() {
			return chapterIds;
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
		private final String aesKeyHex;
		private final String aesIvHex;
		private final int width;
		private final int height;
		private final String alt;

		public ViewerPage(
				String url,
				String aesKeyHex,
				String aesIvHex,
				int width,
				int height,
				String alt) {
			this.url = url;
			this.aesKeyHex = aesKeyHex == null ? "" : aesKeyHex;
			this.aesIvHex = aesIvHex == null ? "" : aesIvHex;
			this.width = width;
			this.height = height;
			this.alt = alt == null ? "" : alt;
		}

		public String getUrl() {
			return url;
		}

		public String getAesKeyHex() {
			return aesKeyHex;
		}

		public String getAesIvHex() {
			return aesIvHex;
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

		private ParsedViewerResponse(boolean ok, String error, List<ViewerPage> pages) {
			this.ok = ok;
			this.error = error == null ? "" : error;
			this.pages = pages == null
					? Collections.<ViewerPage>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(pages));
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
	}

	/**
	 * HTTP クライアントからのレスポンス結果（テスト差し替え可能な不変オブジェクト）。
	 */
	public static final class HttpResult {
		private final int statusCode;
		private final String contentType;
		private final byte[] body;
		private final List<String> setCookieHeaders;
		private final String error;

		public HttpResult(
				int statusCode,
				String contentType,
				byte[] body,
				List<String> setCookieHeaders,
				String error) {
			this.statusCode = statusCode;
			this.contentType = contentType == null ? "" : contentType;
			this.body = body == null ? new byte[0] : body;
			this.setCookieHeaders = setCookieHeaders == null
					? Collections.<String>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(setCookieHeaders));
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

		public List<String> getSetCookieHeaders() {
			return setCookieHeaders;
		}

		public String getError() {
			return error;
		}
	}

	/**
	 * COMIC FUZ API・画像 CDN への HTTP 通信抽象（リダイレクト禁止）。
	 */
	public interface HttpTransport {
		HttpResult request(
				String method,
				String url,
				Map<String, String> headers,
				byte[] requestBody,
				int maxBytes) throws IOException;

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
		final String imageUrl;
		final String aesKeyHex;
		final String aesIvHex;
		final String fuzImageToken;
		final long expiresAtMillis;

		ImageTokenEntry(
				String imageUrl,
				String aesKeyHex,
				String aesIvHex,
				String fuzImageToken,
				long expiresAtMillis) {
			this.imageUrl = imageUrl;
			this.aesKeyHex = aesKeyHex;
			this.aesIvHex = aesIvHex;
			this.fuzImageToken = fuzImageToken;
			this.expiresAtMillis = expiresAtMillis;
		}
	}

	/**
	 * 許可ホスト（api.comic-fuz.com / img.comic-fuz.com）と公開 IP のみへ接続し、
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
		public HttpResult request(
				String method,
				String url,
				Map<String, String> headers,
				byte[] requestBody,
				int maxBytes) throws IOException {
			if (!isAllowedOutboundUrl(url)) {
				return new HttpResult(0, "", null, Collections.<String>emptyList(), "invalid_url");
			}

			String upperMethod = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
			Request.Builder reqBuilder = new Request.Builder()
					.url(trimAsciiSpaces(url))
					.header("User-Agent", DEFAULT_USER_AGENT);

			if ("GET".equals(upperMethod)) {
				reqBuilder.get();
			} else if ("POST".equals(upperMethod)) {
				byte[] payload = requestBody == null ? new byte[0] : requestBody;
				reqBuilder.post(RequestBody.create(payload, PROTOBUF_MEDIA_TYPE));
			} else {
				return new HttpResult(0, "", null, Collections.<String>emptyList(), "invalid_method");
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
				List<String> setCookies = response.headers("Set-Cookie");
				ResponseBody body = response.body();
				if (body == null) {
					return new HttpResult(code, contentType, new byte[0], setCookies, "");
				}
				byte[] bytes = readLimitedBytes(body.byteStream(), maxBytes);
				if (bytes == null) {
					return new HttpResult(0, contentType, null, setCookies, "response_too_large");
				}
				return new HttpResult(code, contentType, bytes, setCookies, "");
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
	 * 記事インスタンスごとに COMIC FUZ の認可・短期画像トークン・HTTP 通信ライフサイクルを管理するセッション。
	 */
	public static final class Session {
		private final String sessionToken;
		private final Set<Integer> allowedChapterIds;
		private final HttpTransport transport;
		private final LongSupplier clockMillis;
		private final ConcurrentHashMap<String, ImageTokenEntry> imageTokens = new ConcurrentHashMap<>();
		private final AtomicBoolean closed = new AtomicBoolean(false);

		private Session(
				String sessionToken,
				Set<Integer> allowedChapterIds,
				HttpTransport transport,
				LongSupplier clockMillis) {
			this.sessionToken = sessionToken;
			this.allowedChapterIds = Collections.unmodifiableSet(new HashSet<>(allowedChapterIds));
			this.transport = transport;
			this.clockMillis = clockMillis;
		}

		/**
		 * 記事検出結果から本番用の COMIC FUZ セッションを生成する。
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
			Set<Integer> cidSet = new LinkedHashSet<>();
			if (detection != null) {
				cidSet.addAll(detection.getChapterIds());
			}
			return new Session(generateRandomHexToken(), cidSet, transport, clockMillis);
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
		 * {@code /comicfuz/viewer} リクエストを処理し、ページ一覧とインメモリ短期画像トークンを返す。
		 * {@code fuz_image_token}・AES-256-CBC 鍵・IV・実画像 URL は一切返却しない。
		 */
		public EndpointResponse handleViewerRequest(String sessionParam, String cidParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}
			if (cidParam == null || CONTROL_CHAR_PATTERN.matcher(cidParam).find()) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			Integer chapterId = parsePositiveIntString(trimAsciiSpaces(cidParam));
			if (chapterId == null || !allowedChapterIds.contains(chapterId)) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			byte[] reqBody = buildViewerRequest(chapterId.intValue());
			Map<String, String> apiHeaders = new LinkedHashMap<>();
			apiHeaders.put("Accept", "application/protobuf, application/octet-stream, */*");
			apiHeaders.put("Origin", ORIGIN_URL);
			apiHeaders.put("Referer", REFERER_URL);

			HttpResult apiRes;
			try {
				apiRes = transport.request("POST", API_VIEWER_URL, apiHeaders, reqBody, MAX_API_BYTES);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "api_fetch_failed");
			}

			int status = apiRes.getStatusCode();
			if (UNAVAILABLE_HTTP_STATUSES.contains(Integer.valueOf(status))) {
				return jsonUnavailableError(status);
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

			ParsedViewerResponse parsed = parseViewerResponse(apiRes.getBody());
			if (!parsed.isOk()) {
				return jsonError(502, "Bad Gateway", parsed.getError());
			}
			List<ViewerPage> pages = parsed.getPages();
			if (pages.isEmpty()) {
				return jsonUnavailableError(200);
			}

			String fuzToken = extractFuzImageToken(apiRes.getSetCookieHeaders());
			if (fuzToken == null) {
				return jsonError(502, "Bad Gateway", "missing_image_token");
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
								page.getUrl(),
								page.getAesKeyHex(),
								page.getAesIvHex(),
								fuzToken,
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
			root.addProperty("chapterId", chapterId.intValue());
			root.addProperty("totalPages", pagesJson.size());
			root.add("pages", pagesJson);
			return jsonResponse(200, "OK", root);
		}

		/**
		 * {@code /comicfuz/image} リクエストを処理し、トークン検証の上で
		 * {@code fuz_image_token} Cookie 付き取得・AES-256-CBC 復号・マジックバイト検証済み画像を返却する。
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

			if (!isAllowedImageUrl(entry.imageUrl)
					|| !isValidCryptoPair(entry.aesKeyHex, entry.aesIvHex)
					|| !isValidFuzImageToken(entry.fuzImageToken)) {
				return jsonError(502, "Bad Gateway", "invalid_params");
			}

			Map<String, String> headers = new LinkedHashMap<>();
			headers.put("Accept", "image/avif,image/webp,image/png,image/jpeg,*/*;q=0.8");
			headers.put("Origin", ORIGIN_URL);
			headers.put("Referer", REFERER_URL);
			headers.put("Cookie", "fuz_image_token=" + entry.fuzImageToken);

			HttpResult res;
			try {
				res = transport.request("GET", entry.imageUrl, headers, null, MAX_IMAGE_BYTES);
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

	private ComicFuzWebViewSupport() {
	}

	/**
	 * 記事 HTML を走査し、COMIC FUZ マークアップおよびオンデマンドビューアー要素の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.NONE;
		}

		// COMIC FUZ 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-comicfuz-") && !lower.contains("data-fm-comicfuz-")) {
			return Detection.NONE;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasEpisode = !body.select(
				".fm-comicfuz-episode, .fm-comicfuz-header, .fm-comicfuz-title, .fm-comicfuz-meta, "
						+ ".fm-comicfuz-viewer, .fm-comicfuz-thumbnail, .fm-comicfuz-status, "
						+ ".fm-comicfuz-notice, .fm-comicfuz-fallback-link")
				.isEmpty();

		Set<Integer> chapterIds = new LinkedHashSet<>();
		for (Element viewer : body.select(".fm-comicfuz-viewer[data-fm-comicfuz-cid]")) {
			String rawCid = viewer.attr("data-fm-comicfuz-cid");
			if (CONTROL_CHAR_PATTERN.matcher(rawCid).find()) {
				continue;
			}
			Integer cid = parsePositiveIntString(trimAsciiSpaces(rawCid));
			if (cid != null) {
				chapterIds.add(cid);
			}
		}

		boolean hasViewer = !chapterIds.isEmpty();
		if (!hasEpisode && !hasViewer) {
			return Detection.NONE;
		}
		return new Detection(hasEpisode, hasViewer, new ArrayList<>(chapterIds));
	}

	/**
	 * {@code WebMangaViewer2Request} の Protobuf バイナリを構築する。
	 *
	 * @param chapterId 正整数のチャプター ID
	 * @return シリアライズ済み Protobuf バイト列
	 * @throws IllegalArgumentException {@code chapterId <= 0} の場合
	 */
	public static byte[] buildViewerRequest(int chapterId) {
		if (chapterId <= 0) {
			throw new IllegalArgumentException("chapterId は正整数を指定してください");
		}
		// DeviceInfo: field 3 = deviceType (BROWSER = 2)
		byte[] deviceInfo = ProtobufWire.encodeVarintField(3, 2L);
		// WebMangaViewer2Request: field 1 = deviceInfo, field 2 = useTicket(false), field 4 = chapterId
		byte[] f1 = ProtobufWire.encodeBytesField(1, deviceInfo);
		byte[] f2 = ProtobufWire.encodeVarintField(2, 0L);
		byte[] f4 = ProtobufWire.encodeVarintField(4, chapterId);
		byte[] out = new byte[f1.length + f2.length + f4.length];
		System.arraycopy(f1, 0, out, 0, f1.length);
		System.arraycopy(f2, 0, out, f1.length, f2.length);
		System.arraycopy(f4, 0, out, f1.length + f2.length, f4.length);
		return out;
	}

	/**
	 * {@code WebMangaViewer2Response} の Protobuf バイナリを解析し、本編ページ一覧を返す。
	 * 広告・末尾案内（{@code webview} / {@code lastPage} / {@code googleAds} および {@code isExtraPage != 0}）は除外する。
	 */
	public static ParsedViewerResponse parseViewerResponse(byte[] binary) {
		if (binary == null || binary.length == 0) {
			return new ParsedViewerResponse(false, "empty_protobuf", null);
		}

		List<ProtobufWire.Field> topFields =
				ProtobufWire.decodeSafe(binary, MAX_PROTOBUF_FIELDS, MAX_API_BYTES);
		if (topFields == null) {
			return new ParsedViewerResponse(false, "invalid_protobuf", null);
		}

		// field 2: ViewerData
		List<ProtobufWire.Field> viewerDataMsg = ProtobufWire.firstMessage(topFields, 2, 0);
		if (viewerDataMsg == null) {
			return new ParsedViewerResponse(true, "", Collections.<ViewerPage>emptyList());
		}

		List<ViewerPage> pages = new ArrayList<>();
		int pageNum = 0;
		for (List<ProtobufWire.Field> viewerPageMsg : ProtobufWire.allMessages(viewerDataMsg, 2, 1)) {
			// ViewerPage.image (field 1) のみ採用し、webview / lastPage / googleAds は除外する
			List<ProtobufWire.Field> imageMsg = ProtobufWire.firstMessage(viewerPageMsg, 1, 2);
			if (imageMsg == null) {
				continue;
			}

			// isExtraPage (field 7) は広告・アプリ誘導バナーのため除外する
			Long isExtraPage = ProtobufWire.firstVarint(imageMsg, 7);
			if (isExtraPage != null && isExtraPage.longValue() != 0L) {
				continue;
			}

			String rawImageUrl = trimAsciiSpaces(ProtobufWire.firstString(imageMsg, 1));
			String imageUrl = normalizeAssetUrl(rawImageUrl);
			if (imageUrl == null) {
				continue;
			}

			// 注意: COMIC FUZ の Image メッセージは field 3 が iv、field 4 が encryptionKey
			String ivHex = trimAsciiSpaces(ProtobufWire.firstString(imageMsg, 3)).toLowerCase(Locale.ROOT);
			String keyHex = trimAsciiSpaces(ProtobufWire.firstString(imageMsg, 4)).toLowerCase(Locale.ROOT);
			if (!isValidCryptoPair(keyHex, ivHex)) {
				return new ParsedViewerResponse(false, "invalid_crypto_params", null);
			}

			int width = clampNonNegativeInt(ProtobufWire.firstVarint(imageMsg, 5));
			int height = clampNonNegativeInt(ProtobufWire.firstVarint(imageMsg, 6));

			pageNum++;
			if (pageNum > MAX_PAGES) {
				return new ParsedViewerResponse(false, "too_many_pages", null);
			}

			pages.add(new ViewerPage(imageUrl, keyHex, ivHex, width, height, "ページ " + pageNum));
		}

		return new ParsedViewerResponse(true, "", pages);
	}

	/**
	 * 画像・サムネイルパス（相対パスまたは HTTPS URL）を {@code https://img.comic-fuz.com/...} へ正規化する。
	 */
	public static String normalizeAssetUrl(String raw) {
		if (raw == null || raw.isEmpty() || raw.length() > 1024
				|| CONTROL_OR_BACKSLASH_SPACE_PATTERN.matcher(raw).find()) {
			return null;
		}
		if (raw.startsWith("//")) {
			return null;
		}
		String candidate = raw.startsWith("/") ? ("https://" + IMAGE_HOST + raw) : raw;
		return isAllowedImageUrl(candidate) ? candidate : null;
	}

	/**
	 * URL が許可済み画像 CDN（{@code https://img.comic-fuz.com/...}）かつ SSRF 安全か検証する。
	 */
	public static boolean isAllowedImageUrl(String url) {
		if (url == null || url.isEmpty() || url.length() > 1024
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
		if (!IMAGE_HOST.equalsIgnoreCase(host)) {
			return false;
		}
		String path = uri.getRawPath();
		return path != null && !path.isEmpty() && !"/".equals(path) && !path.contains("..");
	}

	/**
	 * AES-256-CBC 鍵・IV ペアが妥当（両方空の非暗号化、または 64 桁 hex 鍵 + 32 桁 hex IV）か検証する。
	 */
	public static boolean isValidCryptoPair(String keyHex, String ivHex) {
		if (keyHex == null || ivHex == null) {
			return false;
		}
		if (keyHex.isEmpty() && ivHex.isEmpty()) {
			return true;
		}
		String normKey = keyHex.toLowerCase(Locale.ROOT);
		String normIv = ivHex.toLowerCase(Locale.ROOT);
		return HEX_64_PATTERN.matcher(normKey).matches() && HEX_32_PATTERN.matcher(normIv).matches();
	}

	/**
	 * {@code fuz_image_token} Cookie 値が安全な文字種・長さか検証する。
	 */
	public static boolean isValidFuzImageToken(String token) {
		return token != null && FUZ_IMAGE_TOKEN_PATTERN.matcher(token).matches();
	}

	/**
	 * レスポンスの {@code Set-Cookie} ヘッダ一覧から {@code fuz_image_token} 値を安全に抽出する（後勝ち）。
	 * {@code Set-Cookie:} プレフィックス付きの行および値のみの行の両方を受け付ける。
	 */
	public static String extractFuzImageToken(List<String> setCookieHeaders) {
		if (setCookieHeaders == null || setCookieHeaders.isEmpty()) {
			return null;
		}
		String found = null;
		for (String line : setCookieHeaders) {
			if (line == null) {
				continue;
			}
			String trimmed = trimAsciiSpaces(line);
			if (trimmed.length() >= 11
					&& trimmed.regionMatches(true, 0, "set-cookie:", 0, 11)) {
				trimmed = trimAsciiSpaces(trimmed.substring(11));
			}
			int semi = trimmed.indexOf(';');
			String firstPair = semi >= 0 ? trimmed.substring(0, semi) : trimmed;
			int eq = firstPair.indexOf('=');
			if (eq < 0) {
				continue;
			}
			String cookieName = trimAsciiSpaces(firstPair.substring(0, eq));
			if (!"fuz_image_token".equalsIgnoreCase(cookieName)) {
				continue;
			}
			String cookieVal = trimAsciiSpaces(firstPair.substring(eq + 1));
			if (isValidFuzImageToken(cookieVal)) {
				found = cookieVal;
			}
		}
		return found;
	}

	/**
	 * AES-256-CBC（PKCS#7/PKCS#5 パディング）で暗号化画像バイト列を復号する。失敗時は {@code null}。
	 */
	public static byte[] decryptAes256Cbc(byte[] ciphertext, String aesKeyHex, String aesIvHex) {
		if (ciphertext == null || ciphertext.length < 16 || (ciphertext.length % 16) != 0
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
	 * 画像バイナリ先頭のマジックバイトから MIME タイプを判定する（JPEG / PNG / WebP / GIF）。非画像なら {@code null}。
	 */
	public static String detectImageMimeFromMagicBytes(byte[] body) {
		if (body == null) {
			return null;
		}
		int len = body.length;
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
		if (len >= 12
				&& body[0] == 'R' && body[1] == 'I' && body[2] == 'F' && body[3] == 'F'
				&& body[8] == 'W' && body[9] == 'E' && body[10] == 'B' && body[11] == 'P') {
			return "image/webp";
		}
		if (len >= 6
				&& body[0] == 'G' && body[1] == 'I' && body[2] == 'F'
				&& body[3] == '8' && (body[4] == '7' || body[4] == '9') && body[5] == 'a') {
			return "image/gif";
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
	 * 仮想ホスト上の COMIC FUZ 動的エンドポイント（{@code /comicfuz/viewer}, {@code /comicfuz/image}）を解析する。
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
	 * WebView からのリクエストをインターセプトし、COMIC FUZ 同梱スクリプトまたは動的 API/復号画像レスポンスを返す。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param session 現在の記事用 COMIC FUZ セッション（未設定時は {@code null}）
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
				Log.w(TAG, "Failed to load COMIC FUZ asset: " + assetPath, e);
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
					params.get("cid")).toWebResourceResponse();
		}
		return session.handleImageRequest(sessionParam, params.get("token")).toWebResourceResponse();
	}

	/**
	 * COMIC FUZ（無料公開・有料案内カード両対応）の CSS スタイルを返す（ライト/ダーク両テーマ対応）。
	 * Android WebView の汎用 img 幅制限（{@code ArticleImageWebViewSupport}）と共存するため、
	 * サムネイルはコンテナ側（{@code .fm-comicfuz-thumbnail}）で最大幅を制限する。
	 *
	 * @param isDarkMode ダークモード表示の場合 {@code true}
	 * @return COMIC FUZ ビューアー向け CSS ルール文字列
	 */
	public static String getComicFuzCss(boolean isDarkMode) {
		String mutedColor = isDarkMode ? "#9ca3af" : "#666666";
		String noticeBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d0d7de";
		String noticeBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#f6f8fa";
		String noticeColor = isDarkMode ? "#d1d5db" : "#444444";
		String retryBorder = isDarkMode ? "rgba(255, 255, 255, 0.35)" : "#888888";
		String retryBg = isDarkMode ? "rgba(255, 255, 255, 0.12)" : "transparent";

		return ".fm-comicfuz-episode { max-width: 900px; margin: 0 auto; text-align: initial; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-header { margin: 0 0 0.75rem; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-title { margin: 0 0 0.25rem; font-size: 1.1em; line-height: 1.4; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-meta { margin: 0; color: " + mutedColor + "; font-size: 0.85em; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-thumbnail { margin: 0.5rem auto; text-align: center; "
				+ "max-width: 240px !important; max-width: min(240px, 100%) !important; } "
				+ ".fm-comicfuz-episode img.fm-comicfuz-thumbnail-img { display: block !important; "
				+ "max-width: 240px; width: 100%; height: auto; margin: 0 auto; border-radius: 4px; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-pages { display: flex; flex-direction: column; "
				+ "gap: 0.75rem; margin: 0.5rem 0; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-page { margin: 0; padding: 0; text-align: center; } "
				+ ".fm-comicfuz-episode img.fm-comicfuz-img { display: block !important; "
				+ "max-width: 100%; height: auto; margin: 0 auto; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-status { margin: 0.75rem 0; color: " + mutedColor + "; "
				+ "font-size: 0.9em; text-align: center; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-notice { margin: 0.75rem 0; padding: 0.75rem 1rem; "
				+ "border: 1px solid " + noticeBorder + "; border-radius: 6px; "
				+ "background: " + noticeBg + "; color: " + noticeColor + "; font-size: 0.9em; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-retry { display: inline-block; margin: 0.25rem 0 0.75rem; "
				+ "padding: 0.35rem 0.9rem; border: 1px solid " + retryBorder + "; border-radius: 4px; "
				+ "background: " + retryBg + "; color: inherit; font-size: 0.9em; cursor: pointer; } "
				+ ".fm-comicfuz-episode .fm-comicfuz-fallback-link { margin: 0.5rem 0 0; font-size: 0.85em; text-align: center; }";
	}

	/**
	 * COMIC FUZ ビューアーレンダラーを読み込む script タグを返す。
	 *
	 * @param sessionToken セッション識別トークン
	 * @return defer 属性付き script タグ文字列（トークン不正時は空文字列）
	 */
	public static String buildScriptTag(String sessionToken) {
		if (sessionToken == null || !SESSION_TOKEN_PATTERN.matcher(sessionToken).matches()) {
			return "";
		}
		return "<script src=\"" + RENDERER_JS_URL
				+ "\" data-comicfuz-session=\"" + sessionToken + "\" defer></script>";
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
		if (raw == null || raw.isEmpty() || !POSITIVE_CHAPTER_ID_PATTERN.matcher(raw).matches()) {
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

	private static EndpointResponse jsonUnavailableError(int httpStatus) {
		JsonObject obj = new JsonObject();
		obj.addProperty("ok", false);
		obj.addProperty("error", "episode_unavailable");
		obj.addProperty("httpStatus", httpStatus);
		return jsonResponse(200, "OK", obj);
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
