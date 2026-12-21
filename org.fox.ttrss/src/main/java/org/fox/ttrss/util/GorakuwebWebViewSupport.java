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
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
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
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 記事表示用 WebView に対してゴラクWeb（gorakuweb.com, .fm-gorakuweb-viewer）の
 * 検出・アセット配信・Next.js RSC（Flight）オンデマンド解析・AES-128-CBC 復号画像中継・
 * ライト/ダーク対応 CSS・スクリプトタグを提供する補助クラス。
 */
public final class GorakuwebWebViewSupport {
	private static final String TAG = GorakuwebWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/gorakuweb/gorakuweb-renderer.js";
	public static final String VIEWER_ENDPOINT_PATH = "/gorakuweb/viewer";
	public static final String IMAGE_ENDPOINT_PATH = "/gorakuweb/image";
	public static final String VIEWER_ENDPOINT_URL =
			"https://" + ASSET_HOST + VIEWER_ENDPOINT_PATH;
	public static final String IMAGE_ENDPOINT_URL =
			"https://" + ASSET_HOST + IMAGE_ENDPOINT_PATH;

	public static final String SITE_HOST = "gorakuweb.com";
	public static final String ALLOWED_CDN_HOST = "gorakuweb-content.akamaized.net";

	public static final int MAX_PAGES = 500;
	public static final int MAX_HTML_BYTES = 4 * 1024 * 1024;
	public static final int MAX_RSC_BYTES = 4 * 1024 * 1024;
	public static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
	public static final int MAX_HTML_REDIRECTS = 2;
	public static final int HTTP_TIMEOUT_SECONDS = 15;
	public static final long IMAGE_TOKEN_TTL_MILLIS = 1500_000L;

	private static final int MAX_STORED_TOKENS = 2000;
	private static final int MAX_TREE_DEPTH = 32;
	private static final int MAX_CDN_URL_LENGTH = 2048;
	private static final int MAX_ACCESS_KEY_LENGTH = 1024;
	private static final String ASSET_RENDERER_JS = "gorakuweb/gorakuweb-renderer.js";
	private static final String FLIGHT_MARKER = "self.__next_f.push(";
	private static final String DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern CONTROL_OR_BACKSLASH_SPACE_PATTERN =
			Pattern.compile("[\\x00-\\x1f\\x7f\\\\\\s]");
	private static final Pattern ACCESS_KEY_INVALID_PATTERN =
			Pattern.compile("[\\x00-\\x1f\\x7f\\s#]");
	private static final Pattern ENTITY_ID_PATTERN = Pattern.compile("^[1-9][0-9]{0,24}$");
	private static final Pattern HEX_ID_PATTERN = Pattern.compile("^[0-9a-fA-F]+$");
	private static final Pattern HEX_32_PATTERN = Pattern.compile("^[0-9a-fA-F]{32}$");
	private static final Pattern SESSION_TOKEN_PATTERN = Pattern.compile("^[0-9a-f]{32}$");
	private static final Pattern SAFE_FILENAME_PATTERN = Pattern.compile("^[A-Za-z0-9._-]+$");
	private static final Pattern FLIGHT_REF_PATTERN = Pattern.compile("^\\$[0-9a-fA-F]+$");

	private static final Set<String> ALLOWED_HTTP_HOSTS = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(SITE_HOST, ALLOWED_CDN_HOST)));
	private static final Set<Integer> REDIRECT_HTTP_STATUSES = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(301, 302, 303, 307, 308)));
	private static final Set<Integer> UNAVAILABLE_HTTP_STATUSES = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(404, 410)));

	private static final Gson GSON = new Gson();
	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	/**
	 * 記事内の許可されたゴラクWeb ビューアー対象（titleId + episodeId）を保持する不変クラス。
	 * 64bit を超過しうる 19〜25 桁 ID に対応するため文字列のまま保持する。
	 */
	public static final class ViewerTarget {
		private final String titleId;
		private final String episodeId;

		public ViewerTarget(String titleId, String episodeId) {
			this.titleId = titleId;
			this.episodeId = episodeId;
		}

		public String getTitleId() {
			return titleId;
		}

		public String getEpisodeId() {
			return episodeId;
		}

		public String toKey() {
			return titleId + "\n" + episodeId;
		}
	}

	/**
	 * 記事 HTML 内のゴラクWeb 要素検出結果を保持する不変クラス。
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
		 * ゴラクWeb エピソード用マークアップ（無料または有料案内カード）が存在するかを返す。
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
	 * Next.js RSC ペイロードから抽出した単一ページ情報。
	 */
	public static final class ViewerPage {
		private final int page;
		private final String url;
		private final int width;
		private final int height;
		private final String alt;

		public ViewerPage(int page, String url, int width, int height, String alt) {
			this.page = page;
			this.url = url;
			this.width = width;
			this.height = height;
			this.alt = alt == null ? "" : alt;
		}

		public int getPage() {
			return page;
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
	 * Next.js RSC からの閲覧可能ページおよび AES-128-CBC 鍵・IV の解析結果。
	 */
	public static final class ParsedViewerResponse {
		private final boolean ok;
		private final String error;
		private final List<ViewerPage> pages;
		private final String aesKeyHex;
		private final String aesIvHex;

		private ParsedViewerResponse(
				boolean ok,
				String error,
				List<ViewerPage> pages,
				String aesKeyHex,
				String aesIvHex) {
			this.ok = ok;
			this.error = error == null ? "" : error;
			this.pages = pages == null
					? Collections.<ViewerPage>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(pages));
			this.aesKeyHex = aesKeyHex == null ? "" : aesKeyHex;
			this.aesIvHex = aesIvHex == null ? "" : aesIvHex;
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
	}

	/**
	 * HTTP クライアントからのレスポンス結果（テスト差し替え可能な不変オブジェクト）。
	 */
	public static final class HttpResult {
		private final int statusCode;
		private final String contentType;
		private final String location;
		private final byte[] body;
		private final String error;

		public HttpResult(
				int statusCode,
				String contentType,
				String location,
				byte[] body,
				String error) {
			this.statusCode = statusCode;
			this.contentType = contentType == null ? "" : contentType;
			this.location = location == null ? "" : location;
			this.body = body == null ? new byte[0] : body;
			this.error = error == null ? "" : error;
		}

		public int getStatusCode() {
			return statusCode;
		}

		public String getContentType() {
			return contentType;
		}

		public String getLocation() {
			return location;
		}

		public byte[] getBody() {
			return body;
		}

		public String getError() {
			return error;
		}
	}

	/**
	 * ゴラクWeb・画像 CDN への HTTP 通信抽象（自動リダイレクト禁止）。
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

	private static final class FlightRecord {
		final String id;
		final boolean text;
		final String payload;

		FlightRecord(String id, boolean text, String payload) {
			this.id = id;
			this.text = text;
			this.payload = payload;
		}
	}

	private static final class IndexedPage {
		final int order;
		final int page;
		final String url;
		final int width;
		final int height;

		IndexedPage(int order, int page, String url, int width, int height) {
			this.order = order;
			this.page = page;
			this.url = url;
			this.width = width;
			this.height = height;
		}
	}

	private static final class ImageTokenEntry {
		final String imageUrl;
		final String aesKeyHex;
		final String aesIvHex;
		final long expiresAtMillis;

		ImageTokenEntry(
				String imageUrl,
				String aesKeyHex,
				String aesIvHex,
				long expiresAtMillis) {
			this.imageUrl = imageUrl;
			this.aesKeyHex = aesKeyHex;
			this.aesIvHex = aesIvHex;
			this.expiresAtMillis = expiresAtMillis;
		}
	}

	/**
	 * 許可ホスト（gorakuweb.com / gorakuweb-content.akamaized.net）と公開 IP のみへ接続し、
	 * 自動リダイレクトを完全に禁止する OkHttp ベースの HTTP 実装。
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
				return new HttpResult(0, "", "", null, "invalid_url");
			}

			String upperMethod = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
			if (!"GET".equals(upperMethod)) {
				return new HttpResult(0, "", "", null, "invalid_method");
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
				String location = response.header("Location", "");
				ResponseBody body = response.body();
				if (body == null) {
					return new HttpResult(code, contentType, location, new byte[0], "");
				}
				byte[] bytes = readLimitedBytes(body.byteStream(), maxBytes);
				if (bytes == null) {
					return new HttpResult(0, contentType, location, null, "response_too_large");
				}
				return new HttpResult(code, contentType, location, bytes, "");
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
	 * 記事インスタンスごとにゴラクWeb の認可・短期画像トークン・HTTP 通信ライフサイクルを管理するセッション。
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
		 * 記事検出結果から本番用のゴラクWeb セッションを生成する。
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
		 * {@code /gorakuweb/viewer} リクエストを処理し、ページ一覧とインメモリ短期画像トークンを返す。
		 * AES-128-CBC 鍵・IV・accessKey・base・実画像 URL は一切返却しない。
		 */
		public EndpointResponse handleViewerRequest(
				String sessionParam,
				String tidParam,
				String eidParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}
			if (tidParam == null || eidParam == null
					|| CONTROL_CHAR_PATTERN.matcher(tidParam).find()
					|| CONTROL_CHAR_PATTERN.matcher(eidParam).find()) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			String titleId = trimAsciiSpaces(tidParam);
			String episodeId = trimAsciiSpaces(eidParam);
			String episodeUrl = buildEpisodeUrl(titleId, episodeId);
			if (episodeUrl == null) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			ViewerTarget lookup = new ViewerTarget(titleId, episodeId);
			if (!allowedViewers.containsKey(lookup.toKey())) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			Map<String, String> htmlHeaders = new LinkedHashMap<>();
			htmlHeaders.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");

			String currentUrl = episodeUrl;
			HttpResult htmlRes = null;
			for (int hop = 0; hop <= MAX_HTML_REDIRECTS; hop++) {
				try {
					htmlRes = transport.request("GET", currentUrl, htmlHeaders, MAX_HTML_BYTES);
				} catch (IOException e) {
					return jsonError(502, "Bad Gateway", "fetch_failed");
				}

				int status = htmlRes.getStatusCode();
				if (!REDIRECT_HTTP_STATUSES.contains(Integer.valueOf(status))) {
					break;
				}
				if (hop >= MAX_HTML_REDIRECTS) {
					return jsonError(502, "Bad Gateway", "too_many_redirects");
				}
				String nextUrl = resolveAllowedEpisodeRedirectUrl(currentUrl, htmlRes.getLocation());
				if (nextUrl == null) {
					return jsonError(502, "Bad Gateway", "invalid_redirect_host");
				}
				currentUrl = nextUrl;
			}

			if (htmlRes == null) {
				return jsonError(502, "Bad Gateway", "fetch_failed");
			}

			int status = htmlRes.getStatusCode();
			if (UNAVAILABLE_HTTP_STATUSES.contains(Integer.valueOf(status))) {
				return jsonError(200, "OK", "episode_unavailable");
			}
			if (status >= 300 && status < 400) {
				return jsonError(502, "Bad Gateway", "invalid_redirect_host");
			}
			if (status != 200 || htmlRes.getBody().length == 0) {
				String err = status > 0
						? ("http_" + status)
						: (!htmlRes.getError().isEmpty() ? htmlRes.getError() : "fetch_failed");
				return jsonError(502, "Bad Gateway", err);
			}

			String html = new String(htmlRes.getBody(), StandardCharsets.UTF_8);
			JsonObject props = extractEpisodePropsFromHtml(html);
			if (props == null) {
				return jsonError(502, "Bad Gateway", "parse_failed");
			}

			ParsedViewerResponse parsed = parseReadablePages(props);
			if (parsed == null || !parsed.isOk() || parsed.getPages().isEmpty()) {
				return jsonError(200, "OK", "episode_unavailable");
			}

			long expiresAt = clockMillis.getAsLong() + IMAGE_TOKEN_TTL_MILLIS;
			cleanupTokensIfNeeded();

			List<ViewerPage> pages = parsed.getPages();
			JsonArray pagesJson = new JsonArray();
			for (int idx = 0; idx < pages.size(); idx++) {
				ViewerPage page = pages.get(idx);
				String imageToken = generateRandomHexToken();
				imageTokens.put(
						imageToken,
						new ImageTokenEntry(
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
			root.addProperty("titleId", titleId);
			root.addProperty("episodeId", episodeId);
			root.addProperty("totalPages", pagesJson.size());
			root.add("pages", pagesJson);
			return jsonResponse(200, "OK", root);
		}

		/**
		 * {@code /gorakuweb/image} リクエストを処理し、トークン検証の上で
		 * AES-128-CBC 復号およびマジックバイト検証済み画像を返却する（リダイレクト禁止）。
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

			if (!isAllowedCdnUrl(entry.imageUrl)
					|| !isValidHex16(entry.aesKeyHex)
					|| !isValidHex16(entry.aesIvHex)) {
				return jsonError(502, "Bad Gateway", "invalid_params");
			}

			Map<String, String> headers = new LinkedHashMap<>();
			headers.put("Accept", "*/*");
			headers.put("Origin", "https://" + SITE_HOST);
			headers.put("Referer", "https://" + SITE_HOST + "/");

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
						? ("image_http_" + status)
						: (!res.getError().isEmpty() ? res.getError() : "image_fetch_failed");
				return jsonError(502, "Bad Gateway", err);
			}

			byte[] plain = decryptAes128Cbc(res.getBody(), entry.aesKeyHex, entry.aesIvHex);
			if (plain == null || plain.length == 0) {
				return jsonError(502, "Bad Gateway", "decrypt_failed");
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

	private GorakuwebWebViewSupport() {
	}

	/**
	 * 作品・エピソード ID が安全な正の整数文字列（最大 25 桁・先頭 0 禁止）か検証する。
	 */
	public static boolean isValidEntityId(String raw) {
		if (raw == null || raw.isEmpty() || CONTROL_CHAR_PATTERN.matcher(raw).find()) {
			return false;
		}
		return ENTITY_ID_PATTERN.matcher(raw).matches();
	}

	/**
	 * 作品 ID とエピソード ID から正規エピソード URL を組み立てる。不正時は {@code null}。
	 */
	public static String buildEpisodeUrl(String titleId, String episodeId) {
		if (!isValidEntityId(titleId) || !isValidEntityId(episodeId)) {
			return null;
		}
		return "https://" + SITE_HOST + "/episode/" + titleId + "/" + episodeId;
	}

	/**
	 * 画像・ベース URL が許可済み CDN ホスト（gorakuweb-content.akamaized.net）かつ安全な HTTPS URL か検証する。
	 */
	public static boolean isAllowedCdnUrl(String url) {
		if (url == null || url.isEmpty() || url.length() > MAX_CDN_URL_LENGTH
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
		if (!ALLOWED_CDN_HOST.equals(host.toLowerCase(Locale.ROOT))) {
			return false;
		}
		String path = uri.getRawPath();
		return path != null && !path.isEmpty() && !"/".equals(path) && !path.contains("..");
	}

	/**
	 * エピソード HTML 取得時のリダイレクト先 URL を解決し、同一ホスト（https://gorakuweb.com）のみ許可する。
	 */
	public static String resolveAllowedEpisodeRedirectUrl(String currentUrl, String location) {
		if (currentUrl == null || currentUrl.isEmpty() || location == null || location.isEmpty()) {
			return null;
		}
		if (CONTROL_CHAR_PATTERN.matcher(location).find() || location.indexOf('\\') >= 0) {
			return null;
		}
		String trimmedLocation = trimAsciiSpaces(location);
		if (trimmedLocation.isEmpty() || CONTROL_OR_BACKSLASH_SPACE_PATTERN.matcher(trimmedLocation).find()) {
			return null;
		}

		URI resolved;
		try {
			resolved = URI.create(currentUrl).resolve(trimmedLocation);
		} catch (IllegalArgumentException e) {
			return null;
		}

		String scheme = resolved.getScheme();
		String host = resolved.getHost();
		if (scheme == null || !"https".equalsIgnoreCase(scheme) || host == null) {
			return null;
		}
		if (resolved.getRawUserInfo() != null || resolved.getPort() != -1) {
			return null;
		}
		if (!SITE_HOST.equals(host.toLowerCase(Locale.ROOT))) {
			return null;
		}
		String resolvedStr = resolved.toString();
		if (CONTROL_OR_BACKSLASH_SPACE_PATTERN.matcher(resolvedStr).find()) {
			return null;
		}
		return resolvedStr;
	}

	/**
	 * 16 バイト（32 文字 hex）の AES-128 鍵または IV 文字列か検証する。
	 */
	public static boolean isValidHex16(String hex) {
		return hex != null && HEX_32_PATTERN.matcher(hex).matches();
	}

	/**
	 * 記事 HTML を走査し、ゴラクWeb マークアップおよびオンデマンドビューアー要素の有無を判定する。
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.NONE;
		}

		// ゴラクWeb 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-gorakuweb-") && !lower.contains("data-fm-gorakuweb-")) {
			return Detection.NONE;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasEpisode = !body.select(
				".fm-gorakuweb-episode, .fm-gorakuweb-header, .fm-gorakuweb-title, .fm-gorakuweb-meta, "
						+ ".fm-gorakuweb-viewer, .fm-gorakuweb-thumbnail, .fm-gorakuweb-intro, "
						+ ".fm-gorakuweb-status, .fm-gorakuweb-notice, .fm-gorakuweb-fallback-link")
				.isEmpty();

		Map<String, ViewerTarget> viewersMap = new LinkedHashMap<>();
		for (Element viewer : body.select(
				".fm-gorakuweb-viewer[data-fm-gorakuweb-tid][data-fm-gorakuweb-eid]")) {
			String rawTid = viewer.attr("data-fm-gorakuweb-tid");
			String rawEid = viewer.attr("data-fm-gorakuweb-eid");
			if (CONTROL_CHAR_PATTERN.matcher(rawTid).find()
					|| CONTROL_CHAR_PATTERN.matcher(rawEid).find()) {
				continue;
			}

			String tid = trimAsciiSpaces(rawTid);
			String eid = trimAsciiSpaces(rawEid);
			if (!isValidEntityId(tid) || !isValidEntityId(eid)) {
				continue;
			}

			ViewerTarget target = new ViewerTarget(tid, eid);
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
	 * HTML 内に Next.js Flight ストリームの手がかりがあるか高速に事前判定する。
	 */
	public static boolean hasNextFlight(String html) {
		return html != null && html.contains("__next_f");
	}

	/**
	 * HTML 内の {@code self.__next_f.push([1,"..."])} チャンクを線形走査で抽出し連結する。
	 * 巨大 HTML に対する正規表現バックトラックを避けるため文字列走査のみで切り出す。
	 */
	public static String extractFlightStream(String html) {
		if (!hasNextFlight(html)) {
			return "";
		}

		int markerLen = FLIGHT_MARKER.length();
		int len = html.length();
		int offset = 0;
		ByteArrayOutputStream out = new ByteArrayOutputStream();

		while (offset < len) {
			int pos = html.indexOf(FLIGHT_MARKER, offset);
			if (pos < 0) {
				break;
			}

			int cursor = skipAsciiWhitespace(html, pos + markerLen);
			if (cursor >= len || html.charAt(cursor) != '[') {
				offset = pos + markerLen;
				continue;
			}
			cursor = skipAsciiWhitespace(html, cursor + 1);
			if (cursor >= len || html.charAt(cursor) != '1') {
				offset = cursor;
				continue;
			}
			cursor = skipAsciiWhitespace(html, cursor + 1);
			if (cursor >= len || html.charAt(cursor) != ',') {
				offset = cursor;
				continue;
			}
			cursor = skipAsciiWhitespace(html, cursor + 1);
			if (cursor >= len || html.charAt(cursor) != '"') {
				offset = cursor;
				continue;
			}

			int strStart = cursor;
			cursor++;
			boolean escaped = false;
			boolean closed = false;
			while (cursor < len) {
				char ch = html.charAt(cursor);
				if (escaped) {
					escaped = false;
					cursor++;
					continue;
				}
				if (ch == '\\') {
					escaped = true;
					cursor++;
					continue;
				}
				if (ch == '"') {
					closed = true;
					break;
				}
				cursor++;
			}

			if (!closed) {
				break;
			}

			String literal = html.substring(strStart, cursor + 1);
			String decoded = decodeJsonStringLiteral(literal);
			if (decoded != null) {
				byte[] chunkBytes = decoded.getBytes(StandardCharsets.UTF_8);
				int remaining = MAX_RSC_BYTES - out.size();
				if (remaining <= 0) {
					break;
				}
				if (chunkBytes.length > remaining) {
					out.write(chunkBytes, 0, remaining);
					break;
				}
				out.write(chunkBytes, 0, chunkBytes.length);
			}

			offset = cursor + 1;
		}

		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}

	/**
	 * HTML から {@code Episode} コンポーネントの RSC 引数オブジェクトを抽出する。見つからない場合は {@code null}。
	 */
	public static JsonObject extractEpisodePropsFromHtml(String html) {
		String stream = extractFlightStream(html);
		if (stream.isEmpty()) {
			return null;
		}

		List<FlightRecord> records = parseFlightRecords(stream);
		if (records.isEmpty()) {
			return null;
		}

		Set<String> episodeRefs = new HashSet<>();
		Map<String, String> textMap = new HashMap<>();
		List<JsonElement> jsonPayloads = new ArrayList<>();

		for (FlightRecord rec : records) {
			if (rec.text) {
				textMap.put("$" + rec.id, rec.payload);
				continue;
			}

			String payload = rec.payload;
			if (payload.startsWith("I[")) {
				JsonElement mod = parseJsonSafe(payload.substring(1));
				if (mod != null && mod.isJsonArray() && isEpisodeModuleInfo(mod.getAsJsonArray())) {
					episodeRefs.add("$L" + rec.id);
				}
				continue;
			}

			if (!payload.isEmpty() && (payload.charAt(0) == '[' || payload.charAt(0) == '{')) {
				JsonElement decoded = parseJsonSafe(payload);
				if (decoded != null && (decoded.isJsonArray() || decoded.isJsonObject())) {
					jsonPayloads.add(decoded);
				}
			}
		}

		JsonObject props = null;
		if (!episodeRefs.isEmpty()) {
			for (JsonElement tree : jsonPayloads) {
				props = findEpisodePropsByRef(tree, episodeRefs, 0);
				if (props != null) {
					break;
				}
			}
		}

		if (props == null) {
			for (JsonElement tree : jsonPayloads) {
				props = findEpisodePropsFallback(tree, 0);
				if (props != null) {
					break;
				}
			}
		}

		if (props == null) {
			return null;
		}

		return normalizeFlightProps(props, textMap);
	}

	/**
	 * {@code Episode} props から閲覧可能な暗号化ページ一覧と AES-128-CBC 鍵・IV を検証付きで抽出する。
	 * 有料・閲覧制限・パラメータ欠落時は {@code null} を返す。
	 */
	public static ParsedViewerResponse parseReadablePages(JsonObject props) {
		if (props == null) {
			return null;
		}

		String base = cleanString(props.get("base"));
		String accessKey = cleanString(props.get("accessKey"));
		String keyHex = cleanString(props.get("keyBytes")).toLowerCase(Locale.ROOT);
		String ivHex = cleanString(props.get("ivBytes")).toLowerCase(Locale.ROOT);

		if (base.isEmpty() || accessKey.isEmpty() || !isValidHex16(keyHex) || !isValidHex16(ivHex)) {
			return null;
		}

		String baseTrimmed = stripTrailingSlashes(base);
		if (baseTrimmed.isEmpty()
				|| baseTrimmed.indexOf('?') >= 0
				|| baseTrimmed.indexOf('#') >= 0
				|| !isAllowedCdnUrl(baseTrimmed + "/1")) {
			return null;
		}
		if (accessKey.length() > MAX_ACCESS_KEY_LENGTH
				|| ACCESS_KEY_INVALID_PATTERN.matcher(accessKey).find()) {
			return null;
		}

		JsonElement metadataEl = props.get("metadata");
		if (metadataEl == null || !metadataEl.isJsonObject()) {
			return null;
		}
		JsonElement rawPagesEl = metadataEl.getAsJsonObject().get("pages");
		if (rawPagesEl == null || !rawPagesEl.isJsonArray()) {
			return null;
		}
		JsonArray rawPages = rawPagesEl.getAsJsonArray();
		if (rawPages.size() == 0 || rawPages.size() > MAX_PAGES) {
			return null;
		}

		List<IndexedPage> indexed = new ArrayList<>(rawPages.size());
		for (int idx = 0; idx < rawPages.size(); idx++) {
			JsonElement entryEl = rawPages.get(idx);
			if (entryEl == null || !entryEl.isJsonObject()) {
				return null;
			}
			JsonObject entry = entryEl.getAsJsonObject();
			String filename = cleanString(entry.get("filename"));
			if (filename.isEmpty()
					|| ".".equals(filename)
					|| "..".equals(filename)
					|| !SAFE_FILENAME_PATTERN.matcher(filename).matches()) {
				return null;
			}

			String imageUrl = baseTrimmed + "/" + filename + "?__token__=" + accessKey;
			if (!isAllowedCdnUrl(imageUrl)) {
				return null;
			}

			int rawPageNum = parsePositiveIntElement(entry.get("page"));
			int pageNum = rawPageNum > 0 ? rawPageNum : (idx + 1);
			int width = parseNonNegativeIntElement(entry.get("width"));
			int height = parseNonNegativeIntElement(entry.get("height"));

			indexed.add(new IndexedPage(idx, pageNum, imageUrl, width, height));
		}

		Collections.sort(indexed, new Comparator<IndexedPage>() {
			@Override
			public int compare(IndexedPage a, IndexedPage b) {
				if (a.page != b.page) {
					return Integer.compare(a.page, b.page);
				}
				return Integer.compare(a.order, b.order);
			}
		});

		List<ViewerPage> pages = new ArrayList<>(indexed.size());
		for (int i = 0; i < indexed.size(); i++) {
			IndexedPage item = indexed.get(i);
			pages.add(new ViewerPage(item.page, item.url, item.width, item.height, "ページ " + (i + 1)));
		}

		return new ParsedViewerResponse(true, "", pages, keyHex, ivHex);
	}

	/**
	 * AES-128-CBC（PKCS#7/PKCS#5 パディング）で暗号化画像バイト列を復号する。失敗時は {@code null}。
	 */
	public static byte[] decryptAes128Cbc(byte[] ciphertext, String aesKeyHex, String aesIvHex) {
		if (ciphertext == null || ciphertext.length == 0 || (ciphertext.length % 16) != 0) {
			return null;
		}
		if (!isValidHex16(aesKeyHex) || !isValidHex16(aesIvHex)) {
			return null;
		}
		byte[] keyBytes = decodeHex(aesKeyHex.toLowerCase(Locale.ROOT));
		byte[] ivBytes = decodeHex(aesIvHex.toLowerCase(Locale.ROOT));
		if (keyBytes == null || ivBytes == null || keyBytes.length != 16 || ivBytes.length != 16) {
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
	 * 復号済み画像バイナリ先頭のマジックバイトから許可 MIME タイプ（WebP / JPEG / PNG）を判定する。
	 * 非画像なら {@code null}。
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
	 * 仮想ホスト上のゴラクWeb 動的エンドポイント（{@code /gorakuweb/viewer}, {@code /gorakuweb/image}）を解析する。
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
	 * WebView からのリクエストをインターセプトし、ゴラクWeb 同梱スクリプトまたは動的 API/復号画像レスポンスを返す。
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
				Log.w(TAG, "Failed to load Gorakuweb asset: " + assetPath, e);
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
					params.get("tid"),
					params.get("eid")).toWebResourceResponse();
		}
		return session.handleImageRequest(sessionParam, params.get("token")).toWebResourceResponse();
	}

	/**
	 * ゴラクWeb（無料公開・有料案内カード両対応）の CSS スタイルを返す（ライト/ダーク両テーマ対応）。
	 * Android WebView の汎用 img 幅制限（{@code ArticleImageWebViewSupport}）と共存するため、
	 * サムネイルはコンテナ側（{@code .fm-gorakuweb-thumbnail}）で最大幅を制限する。
	 */
	public static String getGorakuwebCss(boolean isDarkMode) {
		String mutedColor = isDarkMode ? "#9ca3af" : "#555555";
		String borderColor = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d0d7de";
		String surfaceBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#f6f8fa";
		String noticeColor = isDarkMode ? "#d1d5db" : "#444444";
		String retryBorder = isDarkMode ? "rgba(110, 168, 254, 0.65)" : "#0969da";
		String retryBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#ffffff";
		String retryColor = isDarkMode ? "#8cb4ff" : "#0969da";

		return ".fm-gorakuweb-episode { max-width: 900px; margin: 0 auto; text-align: initial; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-header { margin: 0 0 1rem; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-title { margin: 0; font-size: 1.1em; line-height: 1.4; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-meta { margin: 0.25rem 0 0; color: " + mutedColor + "; font-size: 0.9em; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-pages { display: block; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-page { margin: 0 0 12px; padding: 0; text-align: center; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-img { display: block !important; max-width: 100%; height: auto; margin: 0 auto; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-status { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid " + borderColor + "; border-radius: 4px; "
				+ "background: " + surfaceBg + "; color: " + mutedColor + "; font-size: 0.9em; text-align: center; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-thumbnail { margin: 0.5rem auto; text-align: center; "
				+ "max-width: 240px !important; max-width: min(240px, 100%) !important; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-thumbnail img { display: block !important; "
				+ "max-width: 240px; width: 100%; height: auto; margin: 0 auto; border-radius: 4px; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-intro { margin: 10px 0; line-height: 1.6; white-space: pre-line; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-notice { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid " + borderColor + "; border-radius: 4px; "
				+ "background: " + surfaceBg + "; color: " + noticeColor + "; font-size: 0.9em; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-retry { display: inline-block; margin: 6px 0 10px; "
				+ "padding: 6px 14px; border: 1px solid " + retryBorder + "; border-radius: 4px; "
				+ "background: " + retryBg + "; color: " + retryColor + "; font-size: 0.9em; cursor: pointer; } "
				+ ".fm-gorakuweb-episode .fm-gorakuweb-fallback-link { margin: 6px 0 12px; font-size: 0.9em; text-align: center; }";
	}

	/**
	 * ゴラクWeb ビューアーレンダラーを読み込む script タグを返す。
	 */
	public static String buildScriptTag(String sessionToken) {
		if (sessionToken == null || !SESSION_TOKEN_PATTERN.matcher(sessionToken).matches()) {
			return "";
		}
		return "<script src=\"" + RENDERER_JS_URL
				+ "\" data-gorakuweb-session=\"" + sessionToken + "\" defer></script>";
	}

	/**
	 * Flight ストリームを {@code <id>:<payload>} レコード列（UTF-8 バイト長指定の T チャンクを含む）へ分解する。
	 */
	private static List<FlightRecord> parseFlightRecords(String stream) {
		List<FlightRecord> records = new ArrayList<>();
		byte[] bytes = stream.getBytes(StandardCharsets.UTF_8);
		int len = bytes.length;
		int pos = 0;

		while (pos < len) {
			if (bytes[pos] == '\n' || bytes[pos] == '\r') {
				pos++;
				continue;
			}

			int colonPos = indexOfByte(bytes, (byte) ':', pos);
			if (colonPos < 0) {
				break;
			}

			String id = new String(bytes, pos, colonPos - pos, StandardCharsets.UTF_8);
			if (id.isEmpty() || !HEX_ID_PATTERN.matcher(id).matches()) {
				int nl = indexOfByte(bytes, (byte) '\n', pos);
				if (nl < 0) {
					break;
				}
				pos = nl + 1;
				continue;
			}

			int valStart = colonPos + 1;
			if (valStart < len && bytes[valStart] == 'T') {
				int commaPos = indexOfByte(bytes, (byte) ',', valStart + 1);
				if (commaPos >= 0) {
					String hexLen = new String(bytes, valStart + 1, commaPos - (valStart + 1), StandardCharsets.UTF_8);
					if (!hexLen.isEmpty() && HEX_ID_PATTERN.matcher(hexLen).matches()) {
						long parsedLen = parseHexLengthSafe(hexLen);
						int textStart = commaPos + 1;
						if (parsedLen >= 0L && parsedLen <= (long) (len - textStart)) {
							int byteLen = (int) parsedLen;
							String textPayload = new String(bytes, textStart, byteLen, StandardCharsets.UTF_8);
							records.add(new FlightRecord(id.toLowerCase(Locale.ROOT), true, textPayload));
							pos = textStart + byteLen;
							continue;
						}
					}
				}
			}

			int nl = indexOfByte(bytes, (byte) '\n', valStart);
			int lineEnd;
			if (nl < 0) {
				lineEnd = len;
				pos = len;
			} else {
				lineEnd = nl;
				pos = nl + 1;
			}
			while (lineEnd > valStart && bytes[lineEnd - 1] == '\r') {
				lineEnd--;
			}
			String linePayload = new String(bytes, valStart, lineEnd - valStart, StandardCharsets.UTF_8);
			records.add(new FlightRecord(id.toLowerCase(Locale.ROOT), false, linePayload));
		}

		return records;
	}

	private static int indexOfByte(byte[] data, byte target, int fromIndex) {
		for (int i = fromIndex; i < data.length; i++) {
			if (data[i] == target) {
				return i;
			}
		}
		return -1;
	}

	private static long parseHexLengthSafe(String hex) {
		try {
			return Long.parseLong(hex, 16);
		} catch (NumberFormatException e) {
			return -1L;
		}
	}

	private static boolean isEpisodeModuleInfo(JsonArray mod) {
		if (mod.size() > 2 && isJsonStringEqual(mod.get(2), "Episode")) {
			return true;
		}
		for (int i = 0; i < mod.size(); i++) {
			if (isJsonStringEqual(mod.get(i), "Episode")) {
				return true;
			}
		}
		return false;
	}

	private static JsonObject findEpisodePropsByRef(JsonElement node, Set<String> episodeRefs, int depth) {
		if (node == null || depth > MAX_TREE_DEPTH) {
			return null;
		}
		if (node.isJsonArray()) {
			JsonArray arr = node.getAsJsonArray();
			if (arr.size() >= 4
					&& isJsonStringEqual(arr.get(0), "$")
					&& isJsonString(arr.get(1))
					&& episodeRefs.contains(normalizeChunkRef(arr.get(1).getAsString()))
					&& arr.get(3).isJsonObject()) {
				JsonObject candidate = arr.get(3).getAsJsonObject();
				if (hasEpisodeIdentity(candidate)) {
					return candidate;
				}
			}
			for (int i = 0; i < arr.size(); i++) {
				JsonObject found = findEpisodePropsByRef(arr.get(i), episodeRefs, depth + 1);
				if (found != null) {
					return found;
				}
			}
		} else if (node.isJsonObject()) {
			JsonObject obj = node.getAsJsonObject();
			for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
				JsonObject found = findEpisodePropsByRef(entry.getValue(), episodeRefs, depth + 1);
				if (found != null) {
					return found;
				}
			}
		}
		return null;
	}

	private static JsonObject findEpisodePropsFallback(JsonElement node, int depth) {
		if (node == null || depth > MAX_TREE_DEPTH) {
			return null;
		}
		if (node.isJsonObject()) {
			JsonObject obj = node.getAsJsonObject();
			if (hasEpisodeIdentity(obj)
					&& (obj.has("seriesTitle") || obj.has("base") || obj.has("metadata"))) {
				return obj;
			}
			for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
				JsonObject found = findEpisodePropsFallback(entry.getValue(), depth + 1);
				if (found != null) {
					return found;
				}
			}
		} else if (node.isJsonArray()) {
			JsonArray arr = node.getAsJsonArray();
			for (int i = 0; i < arr.size(); i++) {
				JsonObject found = findEpisodePropsFallback(arr.get(i), depth + 1);
				if (found != null) {
					return found;
				}
			}
		}
		return null;
	}

	private static boolean hasEpisodeIdentity(JsonObject obj) {
		JsonElement tidEl = obj.get("titleId");
		JsonElement eidEl = obj.get("episodeId");
		if (!isJsonString(tidEl) || !isJsonString(eidEl)) {
			return false;
		}
		return isValidEntityId(tidEl.getAsString()) && isValidEntityId(eidEl.getAsString());
	}

	private static String normalizeChunkRef(String ref) {
		if (ref.startsWith("$L")) {
			return "$L" + ref.substring(2).toLowerCase(Locale.ROOT);
		}
		return ref;
	}

	private static JsonObject normalizeFlightProps(JsonObject props, Map<String, String> textMap) {
		JsonObject normalized = new JsonObject();
		for (Map.Entry<String, JsonElement> entry : props.entrySet()) {
			String key = entry.getKey();
			JsonElement value = entry.getValue();
			if (isJsonString(value)) {
				String s = value.getAsString();
				if (s.startsWith("$")) {
					String refKey = "$" + s.substring(1).toLowerCase(Locale.ROOT);
					if (textMap.containsKey(refKey)) {
						normalized.addProperty(key, textMap.get(refKey));
						continue;
					}
					if (isFlightSentinel(s)) {
						normalized.addProperty(key, "");
						continue;
					}
				}
			}
			normalized.add(key, value);
		}
		return normalized;
	}

	private static boolean isFlightSentinel(String value) {
		return "$undefined".equals(value)
				|| "$NaN".equals(value)
				|| "$Infinity".equals(value)
				|| "$-Infinity".equals(value)
				|| FLIGHT_REF_PATTERN.matcher(value).matches();
	}

	private static String cleanString(JsonElement el) {
		if (!isJsonString(el)) {
			return "";
		}
		String s = el.getAsString();
		if (isFlightSentinel(s)) {
			return "";
		}
		return s.trim();
	}

	private static boolean isJsonString(JsonElement el) {
		return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString();
	}

	private static boolean isJsonStringEqual(JsonElement el, String expected) {
		return isJsonString(el) && expected.equals(el.getAsString());
	}

	private static String decodeJsonStringLiteral(String literal) {
		JsonElement el = parseJsonSafe(literal);
		if (isJsonString(el)) {
			return el.getAsString();
		}
		return null;
	}

	private static JsonElement parseJsonSafe(String raw) {
		try {
			return JsonParser.parseString(raw);
		} catch (JsonParseException | IllegalStateException e) {
			return null;
		}
	}

	private static int parsePositiveIntElement(JsonElement el) {
		long val = parseLongElement(el);
		if (val <= 0L) {
			return 0;
		}
		return val > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) val;
	}

	private static int parseNonNegativeIntElement(JsonElement el) {
		long val = parseLongElement(el);
		if (val <= 0L) {
			return 0;
		}
		return val > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) val;
	}

	private static long parseLongElement(JsonElement el) {
		if (el == null || !el.isJsonPrimitive()) {
			return 0L;
		}
		JsonPrimitive prim = el.getAsJsonPrimitive();
		if (prim.isNumber()) {
			return prim.getAsLong();
		}
		if (prim.isString()) {
			String s = prim.getAsString().trim();
			if (s.isEmpty()) {
				return 0L;
			}
			try {
				return Long.parseLong(s);
			} catch (NumberFormatException e) {
				try {
					return (long) Double.parseDouble(s);
				} catch (NumberFormatException ignored) {
					return 0L;
				}
			}
		}
		return 0L;
	}

	private static String stripTrailingSlashes(String value) {
		int end = value.length();
		while (end > 0 && value.charAt(end - 1) == '/') {
			end--;
		}
		return value.substring(0, end);
	}

	private static int skipAsciiWhitespace(String s, int index) {
		int len = s.length();
		int i = index;
		while (i < len) {
			char ch = s.charAt(i);
			if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\f') {
				i++;
			} else {
				break;
			}
		}
		return i;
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
