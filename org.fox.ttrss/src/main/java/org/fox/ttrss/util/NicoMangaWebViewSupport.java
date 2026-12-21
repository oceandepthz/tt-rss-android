package org.fox.ttrss.util;

import android.content.Context;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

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

import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 記事表示用 WebView に対してニコニコ漫画（manga.nicovideo.jp / seiga.nicovideo.jp,
 * .fm-nicomanga-viewer）の検出・アセット配信・公開 JSON API オンデマンド解決・
 * 8 バイト周期 XOR 復号画像中継・ライト/ダーク対応 CSS・スクリプトタグを提供する補助クラス。
 */
public final class NicoMangaWebViewSupport {
	private static final String TAG = NicoMangaWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/nicomanga/nicomanga-renderer.js";
	public static final String VIEWER_ENDPOINT_PATH = "/nicomanga/viewer";
	public static final String IMAGE_ENDPOINT_PATH = "/nicomanga/image";
	public static final String VIEWER_ENDPOINT_URL =
			"https://" + ASSET_HOST + VIEWER_ENDPOINT_PATH;
	public static final String IMAGE_ENDPOINT_URL =
			"https://" + ASSET_HOST + IMAGE_ENDPOINT_PATH;

	public static final String API_HOST = "api.nicomanga.jp";
	public static final String API_BASE_URL = "https://" + API_HOST + "/api/v1/app/manga";
	public static final String DRM_IMAGE_HOST = "drm.cdn.nicomanga.jp";
	public static final String DELIVER_IMAGE_HOST = "deliver.cdn.nicomanga.jp";

	public static final int MAX_PAGES = 500;
	public static final long IMAGE_TOKEN_TTL_MILLIS = 1500_000L;
	public static final int MAX_API_BYTES = 4 * 1024 * 1024;
	public static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
	public static final int HTTP_TIMEOUT_SECONDS = 15;

	private static final int MAX_STORED_TOKENS = 2000;
	private static final int MAX_IMAGE_URL_LENGTH = 1024;
	private static final String ASSET_RENDERER_JS = "nicomanga/nicomanga-renderer.js";
	private static final String DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern CONTROL_OR_BACKSLASH_SPACE_PATTERN =
			Pattern.compile("[\\x00-\\x1f\\x7f\\\\\\s]");
	private static final Pattern POSITIVE_EPISODE_ID_PATTERN = Pattern.compile("^[1-9][0-9]{0,9}$");
	private static final Pattern NON_NEGATIVE_INT_PATTERN = Pattern.compile("^(?:0|[1-9][0-9]{0,9})$");
	private static final Pattern DRM_HASH_PREFIX_PATTERN = Pattern.compile("^[0-9a-fA-F]{16}.*");
	private static final Pattern SESSION_TOKEN_PATTERN = Pattern.compile("^[0-9a-f]{32}$");

	private static final Set<Integer> UNAVAILABLE_HTTP_STATUSES = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(401, 403, 404, 410)));
	private static final Set<String> ALLOWED_IMAGE_HOSTS = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(DRM_IMAGE_HOST, DELIVER_IMAGE_HOST)));
	private static final Set<String> ALLOWED_HTTP_HOSTS = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(API_HOST, DRM_IMAGE_HOST, DELIVER_IMAGE_HOST)));

	private static final Gson GSON = new Gson();
	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	/**
	 * 記事 HTML 内のニコニコ漫画要素検出結果を保持する不変クラス。
	 */
	public static final class Detection {
		public static final Detection NONE = new Detection(false, false, Collections.<Integer>emptyList());

		private final boolean episodeMarkup;
		private final boolean viewerPlaceholder;
		private final List<Integer> episodeIds;

		public Detection(boolean episodeMarkup, boolean viewerPlaceholder, List<Integer> episodeIds) {
			this.episodeMarkup = episodeMarkup;
			this.viewerPlaceholder = viewerPlaceholder;
			this.episodeIds = episodeIds == null
					? Collections.<Integer>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(episodeIds));
		}

		/**
		 * ニコニコ漫画エピソード用マークアップ（無料または案内カード）が存在するかを返す。
		 */
		public boolean hasEpisodeMarkup() {
			return episodeMarkup;
		}

		/**
		 * 有効な {@code data-fm-nicomanga-eid} 属性を備えたオンデマンドビューアープレースホルダが存在するかを返す。
		 */
		public boolean hasViewerPlaceholder() {
			return viewerPlaceholder;
		}

		/**
		 * 記事内で許可されたエピソード ID の一覧（出現順・重複排除）を返す。
		 */
		public List<Integer> getEpisodeIds() {
			return episodeIds;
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
	 * {@code /episodes/<eid>} API レスポンスから抽出した閲覧可否判定結果。
	 */
	public static final class EpisodeAvailability {
		private final boolean validJson;
		private final boolean freePlayable;
		private final String errorCode;
		private final int price;

		private EpisodeAvailability(
				boolean validJson,
				boolean freePlayable,
				String errorCode,
				int price) {
			this.validJson = validJson;
			this.freePlayable = freePlayable;
			this.errorCode = errorCode == null ? "" : errorCode;
			this.price = price;
		}

		public boolean isValidJson() {
			return validJson;
		}

		public boolean isFreePlayable() {
			return freePlayable;
		}

		public String getErrorCode() {
			return errorCode;
		}

		public int getPrice() {
			return price;
		}
	}

	/**
	 * {@code /episodes/<eid>/frames} API レスポンスから抽出した単一フレーム情報。
	 */
	public static final class ViewerPage {
		private final String url;
		private final String drmHash;
		private final int width;
		private final int height;
		private final String alt;

		public ViewerPage(String url, String drmHash, int width, int height, String alt) {
			this.url = url;
			this.drmHash = drmHash == null ? "" : drmHash;
			this.width = width;
			this.height = height;
			this.alt = alt == null ? "" : alt;
		}

		public String getUrl() {
			return url;
		}

		public String getDrmHash() {
			return drmHash;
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
	 * {@code /episodes/<eid>/frames} API の JSON 解析結果。
	 */
	public static final class ParsedFramesResponse {
		private final boolean ok;
		private final String error;
		private final List<ViewerPage> pages;

		private ParsedFramesResponse(boolean ok, String error, List<ViewerPage> pages) {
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
	 * ニコニコ漫画 API・画像 CDN への HTTP 通信抽象（自動リダイレクト禁止）。
	 */
	public interface HttpTransport {
		HttpResult request(String method, String url, Map<String, String> headers, int maxBytes)
				throws IOException;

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
		final String drmHash;
		final long expiresAtMillis;

		ImageTokenEntry(String imageUrl, String drmHash, long expiresAtMillis) {
			this.imageUrl = imageUrl;
			this.drmHash = drmHash;
			this.expiresAtMillis = expiresAtMillis;
		}
	}

	/**
	 * 許可ホスト（api.nicomanga.jp / drm.cdn.nicomanga.jp / deliver.cdn.nicomanga.jp）と
	 * 公開 IP のみへ接続し、自動リダイレクトを完全に禁止する OkHttp ベースの HTTP 実装。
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
			if (!"GET".equals(upperMethod)) {
				return new HttpResult(0, "", null, "invalid_method");
			}

			Request.Builder reqBuilder = new Request.Builder()
					.url(trimAsciiSpaces(url))
					.header("User-Agent", DEFAULT_USER_AGENT)
					.get();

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
	 * 記事インスタンスごとにニコニコ漫画の認可・短期画像トークン・HTTP 通信ライフサイクルを管理するセッション。
	 */
	public static final class Session {
		private final String sessionToken;
		private final Set<Integer> allowedEpisodeIds;
		private final HttpTransport transport;
		private final LongSupplier clockMillis;
		private final ConcurrentHashMap<String, ImageTokenEntry> imageTokens = new ConcurrentHashMap<>();
		private final AtomicBoolean closed = new AtomicBoolean(false);

		private Session(
				String sessionToken,
				Set<Integer> allowedEpisodeIds,
				HttpTransport transport,
				LongSupplier clockMillis) {
			this.sessionToken = sessionToken;
			this.allowedEpisodeIds = Collections.unmodifiableSet(new HashSet<>(allowedEpisodeIds));
			this.transport = transport;
			this.clockMillis = clockMillis;
		}

		/**
		 * 記事検出結果から本番用のニコニコ漫画セッションを生成する。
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
			Set<Integer> eidSet = new LinkedHashSet<>();
			if (detection != null) {
				eidSet.addAll(detection.getEpisodeIds());
			}
			return new Session(generateRandomHexToken(), eidSet, transport, clockMillis);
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
		 * {@code /nicomanga/viewer} リクエストを処理し、無料・閲覧可能状態の検証後に
		 * フレーム一覧とインメモリ短期画像トークンを返す。{@code source_url}・{@code drm_hash} は一切露出しない。
		 */
		public EndpointResponse handleViewerRequest(String sessionParam, String eidParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}
			if (eidParam == null || CONTROL_CHAR_PATTERN.matcher(eidParam).find()) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			Integer episodeId = parsePositiveIntString(trimAsciiSpaces(eidParam));
			if (episodeId == null || !allowedEpisodeIds.contains(episodeId)) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			Map<String, String> apiHeaders = new LinkedHashMap<>();
			apiHeaders.put("Accept", "application/json");

			// Step 1: /episodes/<eid> で最新の無料・閲覧可能状態を検証する
			String episodeUrl = API_BASE_URL + "/episodes/" + episodeId.intValue();
			HttpResult episodeRes;
			try {
				episodeRes = transport.request("GET", episodeUrl, apiHeaders, MAX_API_BYTES);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "api_fetch_failed");
			}

			EndpointResponse episodeHttpErr = checkApiHttpResponse(episodeRes);
			if (episodeHttpErr != null) {
				return episodeHttpErr;
			}

			EpisodeAvailability availability = parseEpisodeAvailability(episodeRes.getBody());
			if (!availability.isValidJson()) {
				return jsonError(502, "Bad Gateway", "invalid_json");
			}
			if (!availability.isFreePlayable()) {
				return jsonUnavailableError(200, availability.getErrorCode(), availability.getPrice());
			}

			// Step 2: /episodes/<eid>/frames で各フレーム情報を取得する
			String framesUrl = episodeUrl + "/frames";
			HttpResult framesRes;
			try {
				framesRes = transport.request("GET", framesUrl, apiHeaders, MAX_API_BYTES);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "api_fetch_failed");
			}

			EndpointResponse framesHttpErr = checkApiHttpResponse(framesRes);
			if (framesHttpErr != null) {
				return framesHttpErr;
			}

			ParsedFramesResponse parsed = parseFramesResponse(framesRes.getBody());
			if (!parsed.isOk()) {
				return jsonError(502, "Bad Gateway", parsed.getError());
			}
			List<ViewerPage> pages = parsed.getPages();
			if (pages.isEmpty()) {
				return jsonUnavailableError(200, "EMPTY_FRAMES", 0);
			}

			long expiresAt = clockMillis.getAsLong() + IMAGE_TOKEN_TTL_MILLIS;
			cleanupTokensIfNeeded();

			JsonArray pagesJson = new JsonArray();
			for (int idx = 0; idx < pages.size(); idx++) {
				ViewerPage page = pages.get(idx);
				String imageToken = generateRandomHexToken();
				imageTokens.put(
						imageToken,
						new ImageTokenEntry(page.getUrl(), page.getDrmHash(), expiresAt));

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
			root.addProperty("episodeId", episodeId.intValue());
			root.addProperty("totalPages", pagesJson.size());
			root.add("pages", pagesJson);
			return jsonResponse(200, "OK", root);
		}

		/**
		 * {@code /nicomanga/image} リクエストを処理し、トークン検証の上で許可 CDN から画像を取得する。
		 * DRM フレーム（{@code drm_hash} あり）は 8 バイト周期 XOR 復号を行い、
		 * 非 DRM フレーム（{@code drm_hash} 空）はそのまま透過させ、マジックバイト検証後に返却する。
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
					|| !isValidHostHashPair(entry.imageUrl, entry.drmHash)) {
				return jsonError(502, "Bad Gateway", "invalid_params");
			}

			Map<String, String> headers = new LinkedHashMap<>();
			headers.put("Accept", "image/avif,image/webp,image/png,image/jpeg,*/*");

			HttpResult res;
			try {
				res = transport.request("GET", entry.imageUrl, headers, MAX_IMAGE_BYTES);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "network_error");
			}

			if ("response_too_large".equals(res.getError())) {
				return jsonError(502, "Bad Gateway", "image_too_large");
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
			if (!entry.drmHash.isEmpty()) {
				plain = xorDecrypt(plain, entry.drmHash);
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

		private static EndpointResponse checkApiHttpResponse(HttpResult res) {
			int status = res.getStatusCode();
			if (UNAVAILABLE_HTTP_STATUSES.contains(Integer.valueOf(status))) {
				String errorCode = extractApiErrorCode(res.getBody());
				return jsonUnavailableError(status, errorCode, 0);
			}
			if (status >= 300 && status < 400) {
				return jsonError(502, "Bad Gateway", "redirect_forbidden");
			}
			if (status != 200 || res.getBody().length == 0) {
				String err = status > 0
						? ("http_" + status)
						: (!res.getError().isEmpty() ? res.getError() : "api_fetch_failed");
				return jsonError(502, "Bad Gateway", err);
			}
			return null;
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

	private NicoMangaWebViewSupport() {
	}

	/**
	 * 記事 HTML を走査し、ニコニコ漫画マークアップおよびオンデマンドビューアー要素の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.NONE;
		}

		// ニコニコ漫画関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-nicomanga-") && !lower.contains("data-fm-nicomanga-")) {
			return Detection.NONE;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasEpisode = !body.select(
				".fm-nicomanga-episode, .fm-nicomanga-header, .fm-nicomanga-title, .fm-nicomanga-meta, "
						+ ".fm-nicomanga-thumbnail, .fm-nicomanga-thumb-img, .fm-nicomanga-description, "
						+ ".fm-nicomanga-viewer, .fm-nicomanga-unavailable, .fm-nicomanga-status, "
						+ ".fm-nicomanga-notice, .fm-nicomanga-fallback-link")
				.isEmpty();

		Set<Integer> episodeIds = new LinkedHashSet<>();
		for (Element viewer : body.select(".fm-nicomanga-viewer[data-fm-nicomanga-eid]")) {
			String rawEid = viewer.attr("data-fm-nicomanga-eid");
			if (CONTROL_CHAR_PATTERN.matcher(rawEid).find()) {
				continue;
			}
			Integer eid = parsePositiveIntString(trimAsciiSpaces(rawEid));
			if (eid != null) {
				episodeIds.add(eid);
			}
		}

		boolean hasViewer = !episodeIds.isEmpty();
		if (!hasEpisode && !hasViewer) {
			return Detection.NONE;
		}
		return new Detection(hasEpisode, hasViewer, new ArrayList<>(episodeIds));
	}

	/**
	 * API のエラーレスポンス JSON から {@code meta.error_code} を安全に抽出する。
	 */
	public static String extractApiErrorCode(byte[] jsonBytes) {
		JsonObject root = parseJsonObject(jsonBytes);
		if (root == null) {
			return "";
		}
		JsonObject meta = getJsonObject(root, "meta");
		if (meta == null) {
			return "";
		}
		return trimAsciiSpaces(getJsonString(meta, "error_code"));
	}

	/**
	 * {@code GET /api/v1/app/manga/episodes/<eid>} の JSON レスポンスを解析し、
	 * 無料閲覧可否・エラー理由コード・コイン価格を返す。
	 */
	public static EpisodeAvailability parseEpisodeAvailability(byte[] jsonBytes) {
		JsonObject root = parseJsonObject(jsonBytes);
		if (root == null) {
			return new EpisodeAvailability(false, false, "", 0);
		}
		JsonObject data = getJsonObject(root, "data");
		JsonObject result = data == null ? null : getJsonObject(data, "result");
		if (result == null) {
			return new EpisodeAvailability(false, false, "", 0);
		}

		JsonObject epMeta = getJsonObject(result, "meta");
		JsonObject ownStatus = getJsonObject(result, "own_status");

		String sellStatus = ownStatus == null ? "" : trimAsciiSpaces(getJsonString(ownStatus, "sell_status"));
		boolean isPlayable = epMeta != null && getJsonBoolean(epMeta, "is_playable");
		boolean isPubFinished = ownStatus != null && getJsonBoolean(ownStatus, "is_publication_finished");

		JsonObject plan = epMeta == null ? null : getJsonObject(epMeta, "plan");
		boolean isPreSales = plan != null && getJsonBoolean(plan, "is_pre_sales");
		int price = 0;
		if (plan != null) {
			int planPrice = getJsonPositiveInt(plan, "price");
			if (planPrice > 0) {
				price = planPrice;
			}
		}
		if (price == 0 && epMeta != null) {
			int metaPrice = getJsonPositiveInt(epMeta, "price");
			if (metaPrice > 0) {
				price = metaPrice;
			}
		}

		boolean freePlayable = "free".equals(sellStatus) && isPlayable && !isPubFinished;
		if (freePlayable) {
			return new EpisodeAvailability(true, true, "", 0);
		}

		String errorCode;
		if (isPubFinished || "publication_finished".equals(sellStatus)) {
			errorCode = "PUBLICATION_FINISHED";
		} else if ("pre_selling".equals(sellStatus) || isPreSales) {
			errorCode = "PRE_SELLING";
		} else if ("selling".equals(sellStatus)) {
			errorCode = "NOT_PURCHASED";
		} else {
			errorCode = "";
		}
		return new EpisodeAvailability(true, false, errorCode, price);
	}

	/**
	 * {@code GET /api/v1/app/manga/episodes/<eid>/frames} の JSON レスポンスを解析し、
	 * 検証済みフレーム一覧を返す（最大 {@link #MAX_PAGES} 件）。
	 */
	public static ParsedFramesResponse parseFramesResponse(byte[] jsonBytes) {
		JsonObject root = parseJsonObject(jsonBytes);
		if (root == null) {
			return new ParsedFramesResponse(false, "invalid_json", null);
		}
		JsonObject data = getJsonObject(root, "data");
		JsonArray frames = data == null ? null : getJsonArray(data, "result");
		if (frames == null) {
			return new ParsedFramesResponse(false, "invalid_json", null);
		}

		List<ViewerPage> pages = new ArrayList<>();
		int pageNum = 0;
		for (int i = 0; i < frames.size() && pageNum < MAX_PAGES; i++) {
			JsonElement item = frames.get(i);
			if (item == null || !item.isJsonObject()) {
				continue;
			}
			JsonObject meta = getJsonObject(item.getAsJsonObject(), "meta");
			if (meta == null) {
				continue;
			}

			String sourceUrl = trimAsciiSpaces(getJsonString(meta, "source_url"));
			if (!isAllowedImageUrl(sourceUrl)) {
				continue;
			}

			String drmHash = extractNullableDrmHash(meta);
			if (drmHash == null || !isValidHostHashPair(sourceUrl, drmHash)) {
				continue;
			}

			int width = getJsonNonNegativeInt(meta, "width");
			int height = getJsonNonNegativeInt(meta, "height");
			pageNum++;
			pages.add(new ViewerPage(sourceUrl, drmHash, width, height, "ページ " + pageNum));
		}

		return new ParsedFramesResponse(true, "", pages);
	}

	/**
	 * 画像 URL が許可済み CDN（{@code drm.cdn.nicomanga.jp} / {@code deliver.cdn.nicomanga.jp}、
	 * HTTPS 限定・SSRF 安全）か検証する。
	 */
	public static boolean isAllowedImageUrl(String url) {
		if (url == null || url.isEmpty() || url.length() > MAX_IMAGE_URL_LENGTH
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
		if (!ALLOWED_IMAGE_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
			return false;
		}
		String path = uri.getRawPath();
		return path != null && !path.isEmpty() && !"/".equals(path) && !path.contains("..");
	}

	/**
	 * {@code drm_hash} 文字列が安全な形式（長さ 16〜128 文字、先頭 16 文字が hex）か検証する。
	 */
	public static boolean isValidDrmHash(String drmHash) {
		if (drmHash == null) {
			return false;
		}
		int len = drmHash.length();
		if (len < 16 || len > 128) {
			return false;
		}
		if (CONTROL_OR_BACKSLASH_SPACE_PATTERN.matcher(drmHash).find()) {
			return false;
		}
		return DRM_HASH_PREFIX_PATTERN.matcher(drmHash).matches();
	}

	/**
	 * 画像 CDN ホストと {@code drm_hash} の組み合わせが妥当か検証する。
	 * {@code drm.cdn.nicomanga.jp} は非空かつ妥当な {@code drm_hash} 必須、
	 * {@code deliver.cdn.nicomanga.jp} は空文字（非 DRM 透過）または妥当な {@code drm_hash} を許可する。
	 */
	public static boolean isValidHostHashPair(String imageUrl, String drmHash) {
		if (imageUrl == null || drmHash == null) {
			return false;
		}
		URI uri;
		try {
			uri = new URI(imageUrl);
		} catch (URISyntaxException e) {
			return false;
		}
		String host = uri.getHost();
		if (host == null) {
			return false;
		}
		String lowerHost = host.toLowerCase(Locale.ROOT);
		if (DRM_IMAGE_HOST.equals(lowerHost) && drmHash.isEmpty()) {
			return false;
		}
		if (!drmHash.isEmpty() && !isValidDrmHash(drmHash)) {
			return false;
		}
		return true;
	}

	/**
	 * {@code drm_hash} 先頭 16 hex 文字（8 バイト鍵）で画像バイナリを周期 XOR 復号する。
	 * 入力バイト配列は変更せず、新しいバイト配列を返す。不正入力時は {@code null}。
	 */
	public static byte[] xorDecrypt(byte[] binary, String drmHash) {
		if (binary == null || binary.length == 0 || !isValidDrmHash(drmHash)) {
			return null;
		}
		byte[] key = decodeHex(drmHash.substring(0, 16).toLowerCase(Locale.ROOT));
		if (key == null || key.length != 8) {
			return null;
		}
		byte[] out = new byte[binary.length];
		for (int i = 0; i < binary.length; i++) {
			out[i] = (byte) (binary[i] ^ key[i & 7]);
		}
		return out;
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
	 * 仮想ホスト上のニコニコ漫画動的エンドポイント（{@code /nicomanga/viewer}, {@code /nicomanga/image}）を解析する。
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
	 * WebView からのリクエストをインターセプトし、ニコニコ漫画同梱スクリプトまたは動的 API/復号画像レスポンスを返す。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param session 現在の記事用ニコニコ漫画セッション（未設定時は {@code null}）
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
				Log.w(TAG, "Failed to load NicoManga asset: " + assetPath, e);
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
			return session.handleViewerRequest(sessionParam, params.get("eid")).toWebResourceResponse();
		}
		return session.handleImageRequest(sessionParam, params.get("token")).toWebResourceResponse();
	}

	/**
	 * ニコニコ漫画（無料公開・案内カード両対応）の CSS スタイルを返す（ライト/ダーク両テーマ対応）。
	 * Android WebView の汎用 img 幅制限（{@code ArticleImageWebViewSupport}）と共存するため、
	 * サムネイルはコンテナ側（{@code .fm-nicomanga-thumbnail}）で最大幅を制限する。
	 *
	 * @param isDarkMode ダークモード表示の場合 {@code true}
	 * @return ニコニコ漫画ビューアー向け CSS ルール文字列
	 */
	public static String getNicoMangaCss(boolean isDarkMode) {
		String mutedColor = isDarkMode ? "#9ca3af" : "#555555";
		String descColor = isDarkMode ? "#d1d5db" : "#444444";
		String statusBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d0d7de";
		String statusBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#f6f8fa";
		String statusColor = isDarkMode ? "#9ca3af" : "#555555";
		String noticeColor = isDarkMode ? "#d1d5db" : "#444444";
		String retryBorder = isDarkMode ? "#58a6ff" : "#0969da";
		String retryBg = isDarkMode ? "rgba(255, 255, 255, 0.12)" : "#ffffff";
		String retryColor = isDarkMode ? "#58a6ff" : "#0969da";

		return ".fm-nicomanga-episode { max-width: 900px; margin: 0 auto; text-align: initial; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-header { margin: 0 0 1rem; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-title { margin: 0 0 0.35rem; font-size: 1.15em; line-height: 1.4; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-meta { margin: 0; color: " + mutedColor + "; font-size: 0.9em; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-thumbnail { margin: 0 0 12px; "
				+ "max-width: 240px !important; max-width: min(240px, 100%) !important; } "
				+ ".fm-nicomanga-episode img.fm-nicomanga-thumb-img { display: block !important; "
				+ "max-width: 240px; width: 100%; height: auto; border-radius: 4px; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-description { margin: 0 0 1rem; color: " + descColor + "; "
				+ "font-size: 0.92em; line-height: 1.6; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-pages { display: block; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-page { margin: 0 0 12px; text-align: center; } "
				+ ".fm-nicomanga-episode img.fm-nicomanga-img { display: block !important; "
				+ "max-width: 100%; height: auto; margin: 0 auto; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-status { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid " + statusBorder + "; border-radius: 4px; "
				+ "background: " + statusBg + "; color: " + statusColor + "; font-size: 0.9em; text-align: center; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-unavailable { margin: 12px 0; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-notice { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid " + statusBorder + "; border-radius: 4px; "
				+ "background: " + statusBg + "; color: " + noticeColor + "; font-size: 0.9em; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-retry { display: inline-block; margin: 6px 0 10px; "
				+ "padding: 6px 14px; border: 1px solid " + retryBorder + "; border-radius: 4px; "
				+ "background: " + retryBg + "; color: " + retryColor + "; font-size: 0.9em; cursor: pointer; } "
				+ ".fm-nicomanga-episode .fm-nicomanga-fallback-link { margin: 6px 0 12px; "
				+ "font-size: 0.9em; text-align: center; }";
	}

	/**
	 * ニコニコ漫画ビューアーレンダラーを読み込む script タグを返す。
	 *
	 * @param sessionToken セッション識別トークン
	 * @return defer 属性付き script タグ文字列（トークン不正時は空文字列）
	 */
	public static String buildScriptTag(String sessionToken) {
		if (sessionToken == null || !SESSION_TOKEN_PATTERN.matcher(sessionToken).matches()) {
			return "";
		}
		return "<script src=\"" + RENDERER_JS_URL
				+ "\" data-nicomanga-session=\"" + sessionToken + "\" defer></script>";
	}

	private static JsonObject parseJsonObject(byte[] jsonBytes) {
		if (jsonBytes == null || jsonBytes.length == 0) {
			return null;
		}
		try {
			JsonElement element = JsonParser.parseString(new String(jsonBytes, StandardCharsets.UTF_8));
			return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
		} catch (JsonParseException e) {
			return null;
		}
	}

	private static JsonObject getJsonObject(JsonObject obj, String key) {
		JsonElement el = obj.get(key);
		return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
	}

	private static JsonArray getJsonArray(JsonObject obj, String key) {
		JsonElement el = obj.get(key);
		return el != null && el.isJsonArray() ? el.getAsJsonArray() : null;
	}

	private static String getJsonString(JsonObject obj, String key) {
		JsonElement el = obj.get(key);
		if (el == null || !el.isJsonPrimitive()) {
			return "";
		}
		JsonPrimitive prim = el.getAsJsonPrimitive();
		return prim.isString() ? prim.getAsString() : "";
	}

	private static boolean getJsonBoolean(JsonObject obj, String key) {
		JsonElement el = obj.get(key);
		if (el == null || !el.isJsonPrimitive()) {
			return false;
		}
		JsonPrimitive prim = el.getAsJsonPrimitive();
		return prim.isBoolean() && prim.getAsBoolean();
	}

	private static int getJsonPositiveInt(JsonObject obj, String key) {
		int val = getJsonNonNegativeInt(obj, key);
		return val > 0 ? val : 0;
	}

	private static int getJsonNonNegativeInt(JsonObject obj, String key) {
		JsonElement el = obj.get(key);
		if (el == null || !el.isJsonPrimitive()) {
			return 0;
		}
		JsonPrimitive prim = el.getAsJsonPrimitive();
		if (!prim.isNumber()) {
			return 0;
		}
		String raw = prim.getAsString();
		if (!NON_NEGATIVE_INT_PATTERN.matcher(raw).matches()) {
			return 0;
		}
		try {
			long val = Long.parseLong(raw);
			return val > Integer.MAX_VALUE ? 0 : (int) val;
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	/**
	 * {@code meta.drm_hash} を安全に取り出す。欠損・null は空文字、非文字列は {@code null}（呼び出し側でスキップ）。
	 */
	private static String extractNullableDrmHash(JsonObject meta) {
		if (!meta.has("drm_hash")) {
			return "";
		}
		JsonElement el = meta.get("drm_hash");
		if (el == null || el.isJsonNull()) {
			return "";
		}
		if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
			return null;
		}
		return trimAsciiSpaces(el.getAsString());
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

	private static Integer parsePositiveIntString(String raw) {
		if (raw == null || raw.isEmpty() || !POSITIVE_EPISODE_ID_PATTERN.matcher(raw).matches()) {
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

	private static EndpointResponse jsonUnavailableError(int httpStatus, String errorCode, int price) {
		JsonObject obj = new JsonObject();
		obj.addProperty("ok", false);
		obj.addProperty("error", "episode_unavailable");
		obj.addProperty("httpStatus", httpStatus);
		obj.addProperty("errorCode", errorCode == null ? "" : errorCode);
		obj.addProperty("price", Math.max(0, price));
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
