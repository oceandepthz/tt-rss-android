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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 記事表示用 WebView に対してヤンマガWeb（yanmaga.jp, .fm-yanmaga-viewer）の検出・
 * アセット配信・オンデマンド SpeedBinb 解決・CloudFront 署名 Cookie 付き画像中継・CSS・
 * スクリプトタグを提供する補助クラス。
 */
public final class YanmagaWebViewSupport {
	private static final String TAG = YanmagaWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/yanmaga/yanmaga-renderer.js";
	public static final String VIEWER_ENDPOINT_PATH = "/yanmaga/viewer";
	public static final String IMAGE_ENDPOINT_PATH = "/yanmaga/image";
	public static final String VIEWER_ENDPOINT_URL =
			"https://" + ASSET_HOST + VIEWER_ENDPOINT_PATH;
	public static final String IMAGE_ENDPOINT_URL =
			"https://" + ASSET_HOST + IMAGE_ENDPOINT_PATH;

	public static final String VIEWER_HOST = "yanmaga.jp";
	public static final String ALLOWED_IMAGE_HOST = "sbc.yanmaga.jp";

	public static final int MAX_PAGES = 500;
	public static final long IMAGE_TOKEN_TTL_MILLIS = 1500_000L;
	public static final int MAX_HTML_BYTES = 4 * 1024 * 1024;
	public static final int MAX_JSON_BYTES = 2 * 1024 * 1024;
	public static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
	public static final int MAX_HTML_REDIRECTS = 3;
	public static final int HTTP_TIMEOUT_SECONDS = 15;

	private static final int MAX_STORED_TOKENS = 2000;
	private static final String ASSET_RENDERER_JS = "yanmaga/yanmaga-renderer.js";
	private static final String DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
	private static final String KEY_CHARSET =
			"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

	private static final List<String> REQUIRED_CF_COOKIES = Collections.unmodifiableList(
			Arrays.asList(
					"CloudFront-Policy",
					"CloudFront-Signature",
					"CloudFront-Key-Pair-Id"));
	private static final Set<String> REQUIRED_CF_COOKIE_SET = Collections.unmodifiableSet(
			new HashSet<>(REQUIRED_CF_COOKIES));
	private static final Set<String> ALLOWED_HTTP_HOSTS = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(VIEWER_HOST, ALLOWED_IMAGE_HOST)));

	private static final Gson GSON = new Gson();
	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern CONTROL_OR_BACKSLASH_SPACE_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f\\\\\\s]");
	private static final Pattern SLUG_FORBIDDEN_RAW_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f\\\\/?#\\s]");
	private static final Pattern SLUG_FORBIDDEN_DECODED_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f\\\\/]");
	private static final Pattern RID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{8,128}$");
	private static final Pattern CID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{4,64}$");
	private static final Pattern CONTENT_DATE_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,32}$");
	private static final Pattern ALLOWED_CDN_PATH_PATTERN = Pattern.compile("^/[A-Za-z0-9._/%-]+$");
	private static final Pattern CF_COOKIE_VAL_PATTERN = Pattern.compile("^[A-Za-z0-9._~%+/=-]+$");
	private static final Pattern DATA_PTBINB_PATTERN =
			Pattern.compile("^/viewer/bibGetCntntInfo(?:\\?[A-Za-z0-9_=&%.-]+)?$");
	private static final Pattern TTX_IMG_TAG_PATTERN =
			Pattern.compile("<(?:t-img|img)\\s+([^>]+)>", Pattern.CASE_INSENSITIVE);
	private static final Pattern TTX_PAGE_SRC_PATTERN = Pattern.compile("^[A-Za-z0-9._/-]+$");
	private static final Pattern TTX_NOCASE_PORTRAIT_PATTERN =
			Pattern.compile("<t-nocase\\s+[^>]*screen\\.portrait[^>]*>.*?</t-nocase>",
					Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
	private static final Pattern TTX_CASE_PORTRAIT_PATTERN =
			Pattern.compile("<t-case\\s+[^>]*screen\\.portrait[^>]*>.*?</t-case>",
					Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
	private static final Pattern JSONP_WRAPPER_PATTERN =
			Pattern.compile("^[A-Za-z0-9_-]+\\((.*)\\)$", Pattern.DOTALL);
	private static final Pattern SCRAMBLE_F_CTBL_PATTERN =
			Pattern.compile("^=([0-9]+)-([0-9]+)\\+([0-9]+)-([-_0-9A-Za-z]+)$");
	private static final Pattern SCRAMBLE_F_PTBL_PATTERN =
			Pattern.compile("^=([0-9]+)-([0-9]+)-([0-9]+)-([-_0-9A-Za-z]+)$");
	private static final Pattern SCRAMBLE_A_PATTERN =
			Pattern.compile("^([1-9][0-9]*)-([1-9][0-9]*)-([A-Za-z]+)$");
	private static final Pattern DIGITS_ONLY_PATTERN = Pattern.compile("^[0-9]+$");
	private static final Pattern SESSION_TOKEN_PATTERN = Pattern.compile("^[0-9a-f]{32}$");

	/**
	 * 記事内の許可されたヤンマガWeb ビューアー対象（slug + rid + cid）を保持する不変クラス。
	 */
	public static final class ViewerTarget {
		private final String slug;
		private final String rid;
		private final String cid;

		public ViewerTarget(String slug, String rid, String cid) {
			this.slug = slug;
			this.rid = rid;
			this.cid = cid;
		}

		public String getSlug() {
			return slug;
		}

		public String getRid() {
			return rid;
		}

		public String getCid() {
			return cid;
		}

		public String toKey() {
			return slug + "\n" + rid + "\n" + cid;
		}
	}

	/**
	 * 記事 HTML 内のヤンマガWeb 要素検出結果を保持する不変クラス。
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
		 * ヤンマガWeb エピソード用マークアップが存在するかを返す。
		 */
		public boolean hasEpisodeMarkup() {
			return episodeMarkup;
		}

		/**
		 * 有効な属性を備えたオンデマンドヤンマガWeb ビューアープレースホルダが存在するかを返す。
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
	 * ページごとの SpeedBinb スクランブルテーブル組（ptbl / ctbl）。
	 */
	public static final class ScramblePair {
		private final String ptbl;
		private final String ctbl;

		public ScramblePair(String ptbl, String ctbl) {
			this.ptbl = ptbl;
			this.ctbl = ctbl;
		}

		public String getPtbl() {
			return ptbl;
		}

		public String getCtbl() {
			return ctbl;
		}
	}

	/**
	 * TTX XML から抽出したページ情報。
	 */
	public static final class TtxPage {
		private final String src;
		private final int width;
		private final int height;

		public TtxPage(String src, int width, int height) {
			this.src = src;
			this.width = width;
			this.height = height;
		}

		public String getSrc() {
			return src;
		}

		public int getWidth() {
			return width;
		}

		public int getHeight() {
			return height;
		}
	}

	/**
	 * HTTP クライアントからのレスポンス結果（テスト差し替え可能な不変オブジェクト）。
	 */
	public static final class HttpResult {
		private final int statusCode;
		private final String contentType;
		private final byte[] body;
		private final List<String> setCookies;
		private final String effectiveUrl;
		private final String error;

		public HttpResult(
				int statusCode,
				String contentType,
				byte[] body,
				List<String> setCookies,
				String effectiveUrl,
				String error) {
			this.statusCode = statusCode;
			this.contentType = contentType == null ? "" : contentType;
			this.body = body == null ? new byte[0] : body;
			this.setCookies = setCookies == null
					? Collections.<String>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(setCookies));
			this.effectiveUrl = effectiveUrl == null ? "" : effectiveUrl;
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

		public List<String> getSetCookies() {
			return setCookies;
		}

		public String getEffectiveUrl() {
			return effectiveUrl;
		}

		public String getError() {
			return error;
		}
	}

	/**
	 * ヤンマガWeb サイト・画像 CDN への HTTP GET 通信抽象。
	 */
	public interface HttpTransport {
		HttpResult get(String url, Map<String, String> headers, int maxBytes, int maxRedirects) throws IOException;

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
		final String cookieHeader;
		final long expiresAtMillis;

		ImageTokenEntry(String imageUrl, String cookieHeader, long expiresAtMillis) {
			this.imageUrl = imageUrl;
			this.cookieHeader = cookieHeader;
			this.expiresAtMillis = expiresAtMillis;
		}
	}

	/**
	 * 許可ホスト（yanmaga.jp / sbc.yanmaga.jp）と公開 IP のみへ接続し、
	 * 厳格なリダイレクト検証を行う OkHttp ベースの HTTP 実装。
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
		public HttpResult get(String url, Map<String, String> headers, int maxBytes, int maxRedirects)
				throws IOException {
			if (!isAllowedOutboundUrl(url)) {
				return new HttpResult(0, "", null, Collections.<String>emptyList(), "", "invalid_url");
			}

			String currentUrl = trimAsciiSpaces(url);
			List<String> accumulatedSetCookies = new ArrayList<>();
			int redirectLimit = Math.max(0, maxRedirects);

			for (int redirectCount = 0; redirectCount <= redirectLimit; redirectCount++) {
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
					accumulatedSetCookies.addAll(response.headers("Set-Cookie"));
					int code = response.code();

					if (isRedirectStatus(code) && redirectLimit > 0) {
						if (redirectCount >= redirectLimit) {
							return new HttpResult(
									0, "", null, accumulatedSetCookies, currentUrl, "too_many_redirects");
						}
						String location = response.header("Location");
						String nextUrl = resolveAllowedViewerRedirectUrl(currentUrl, location);
						if (nextUrl == null) {
							return new HttpResult(
									0, "", null, accumulatedSetCookies, currentUrl, "invalid_redirect");
						}
						currentUrl = nextUrl;
						continue;
					}

					String contentType = response.header("Content-Type", "");
					ResponseBody body = response.body();
					if (body == null) {
						return new HttpResult(
								code, contentType, new byte[0], accumulatedSetCookies, currentUrl, "");
					}
					byte[] bytes = readLimitedBytes(body.byteStream(), maxBytes);
					if (bytes == null) {
						return new HttpResult(
								0, contentType, null, accumulatedSetCookies, currentUrl, "response_too_large");
					}
					return new HttpResult(code, contentType, bytes, accumulatedSetCookies, currentUrl, "");
				} finally {
					activeCalls.remove(call);
				}
			}

			return new HttpResult(0, "", null, accumulatedSetCookies, currentUrl, "too_many_redirects");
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

		private static boolean isRedirectStatus(int code) {
			return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
		}

		private static String resolveAllowedViewerRedirectUrl(String currentUrl, String location) {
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
				String scheme = resolved.getScheme();
				String host = resolved.getHost();
				if (scheme == null || !"https".equalsIgnoreCase(scheme)
						|| host == null || !VIEWER_HOST.equalsIgnoreCase(host)) {
					return null;
				}
				if (resolved.getRawUserInfo() != null || resolved.getPort() != -1) {
					return null;
				}
				String resolvedStr = resolved.toASCIIString();
				return CONTROL_OR_BACKSLASH_SPACE_PATTERN.matcher(resolvedStr).find() ? null : resolvedStr;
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
	 * 記事インスタンスごとにヤンマガWeb の認可・短期画像トークン・HTTP 通信ライフサイクルを管理するセッション。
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
		 * 記事検出結果から本番用のヤンマガWeb セッションを生成する。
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
		 * {@code /yanmaga/viewer} リクエストを処理し、ページ一覧・スクランブルパラメータ・
		 * インメモリ短期画像トークンを返す。実画像 URL や CloudFront Cookie は一切返却しない。
		 */
		public EndpointResponse handleViewerRequest(
				String sessionParam,
				String slugParam,
				String ridParam,
				String cidParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}

			if (slugParam == null || ridParam == null || cidParam == null
					|| CONTROL_CHAR_PATTERN.matcher(slugParam).find()
					|| CONTROL_CHAR_PATTERN.matcher(ridParam).find()
					|| CONTROL_CHAR_PATTERN.matcher(cidParam).find()) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			String slug = trimAsciiSpaces(slugParam);
			String rid = trimAsciiSpaces(ridParam);
			String cid = trimAsciiSpaces(cidParam);
			String viewerUrl = buildViewerUrl(slug, rid, cid);
			if (viewerUrl == null) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			ViewerTarget lookup = new ViewerTarget(slug, rid, cid);
			if (!allowedViewers.containsKey(lookup.toKey())) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			// Step 1: ビューアー HTML を取得し _app_session と data-ptbinb を抽出
			HttpResult htmlRes;
			try {
				Map<String, String> htmlHeaders = new LinkedHashMap<>();
				htmlHeaders.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
				htmlRes = transport.get(viewerUrl, htmlHeaders, MAX_HTML_BYTES, MAX_HTML_REDIRECTS);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "html_fetch_failed");
			}

			int htmlStatus = htmlRes.getStatusCode();
			String effectiveUrl = htmlRes.getEffectiveUrl();
			if (htmlStatus == 404 || effectiveUrl.contains("/viewer_unavailable")) {
				return jsonError(502, "Bad Gateway", "viewer_unavailable");
			}
			if (htmlStatus != 200 || htmlRes.getBody().length == 0) {
				String err = htmlStatus > 0
						? ("http_" + htmlStatus)
						: (!htmlRes.getError().isEmpty() ? htmlRes.getError() : "html_fetch_failed");
				return jsonError(502, "Bad Gateway", err);
			}

			String html = new String(htmlRes.getBody(), StandardCharsets.UTF_8);
			String ptbinb = extractDataPtbinb(html);
			if (ptbinb == null) {
				return jsonError(200, "OK", "episode_unavailable");
			}

			// Step 2: _app_session Cookie 付きで bibGetCntntInfo API を呼び出す
			Map<String, String> sessionCookies = extractCookiesFromSetCookieValues(htmlRes.getSetCookies());
			Map<String, String> bibHeaders = new LinkedHashMap<>();
			bibHeaders.put("Accept", "application/json, text/javascript, */*; q=0.01");
			bibHeaders.put("Referer", viewerUrl);
			String appSession = sessionCookies.get("_app_session");
			if (appSession != null && !appSession.isEmpty()
					&& !CONTROL_CHAR_PATTERN.matcher(appSession).find()) {
				bibHeaders.put("Cookie", "_app_session=" + appSession);
			}

			String k = generateRequestKey(cid);
			String dmytime = String.valueOf(clockMillis.getAsLong());
			String bibUrl = buildBibInfoUrl(ptbinb, cid, k, dmytime);
			if (bibUrl.isEmpty()) {
				return jsonError(502, "Bad Gateway", "invalid_bib_url");
			}

			HttpResult bibRes;
			try {
				bibRes = transport.get(bibUrl, bibHeaders, MAX_JSON_BYTES, 0);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "bib_fetch_failed");
			}

			int bibStatus = bibRes.getStatusCode();
			if (bibStatus != 200 || bibRes.getBody().length == 0) {
				String err = bibStatus > 0
						? ("bib_http_" + bibStatus)
						: (!bibRes.getError().isEmpty() ? bibRes.getError() : "bib_fetch_failed");
				return jsonError(502, "Bad Gateway", err);
			}

			JsonObject bibJson = parseJsonObject(bibRes.getBody());
			if (bibJson == null) {
				return jsonError(502, "Bad Gateway", "invalid_bib_json");
			}

			JsonObject item = extractFirstBibItem(bibJson);
			int resultCode = parseIntOrDefault(bibJson.get("result"), 0);
			int viewMode = item != null ? parseIntOrDefault(item.get("ViewMode"), -1) : -1;
			String contentsServer = item != null ? trimAsciiSpaces(getAsStringOrNull(item.get("ContentsServer"))) : "";

			if (resultCode != 1 || item == null || viewMode == -1 || contentsServer.isEmpty()) {
				return jsonError(200, "OK", "episode_unavailable");
			}

			int serverType = parseIntOrDefault(item.get("ServerType"), -1);
			if (serverType != 2) {
				return jsonError(502, "Bad Gateway", "unsupported_server_type");
			}

			if (!isAllowedContentsServer(contentsServer)) {
				return jsonError(200, "OK", "episode_unavailable");
			}

			Map<String, String> bibCookies = extractCookiesFromSetCookieValues(bibRes.getSetCookies());
			String cfCookie = buildCloudFrontCookieHeader(bibCookies);
			if (cfCookie == null) {
				return jsonError(200, "OK", "episode_unavailable");
			}

			String rawPtbl = getAsStringOrNull(item.get("ptbl"));
			String rawCtbl = getAsStringOrNull(item.get("ctbl"));
			List<String> ptbl = decodeScrambleTable(cid, k, rawPtbl == null ? "" : rawPtbl);
			List<String> ctbl = decodeScrambleTable(cid, k, rawCtbl == null ? "" : rawCtbl);
			if (ptbl == null || ctbl == null) {
				return jsonError(502, "Bad Gateway", "invalid_scramble_table");
			}

			String contentDate = "";
			String rawContentDate = getAsStringOrNull(item.get("ContentDate"));
			if (rawContentDate != null) {
				String trimmedDate = trimAsciiSpaces(rawContentDate);
				if (CONTENT_DATE_PATTERN.matcher(trimmedDate).matches()) {
					contentDate = trimmedDate;
				}
			}

			// Step 3: 署名 Cookie 付きで ${ContentsServer}/content（TTX）を取得
			String csBase = trimTrailingSlashes(contentsServer);
			String contentUrl = csBase + "/content"
					+ (contentDate.isEmpty() ? "" : ("?dmytime=" + urlEncodeUtf8(contentDate)));
			Map<String, String> cdnHeaders = new LinkedHashMap<>();
			cdnHeaders.put("Accept", "application/json, text/javascript, */*; q=0.01");
			cdnHeaders.put("Cookie", cfCookie);
			cdnHeaders.put("Referer", "https://" + VIEWER_HOST + "/");

			HttpResult contentRes;
			try {
				contentRes = transport.get(contentUrl, cdnHeaders, MAX_JSON_BYTES, 0);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "content_fetch_failed");
			}

			int contentStatus = contentRes.getStatusCode();
			if (contentStatus != 200 || contentRes.getBody().length == 0) {
				String err = contentStatus > 0
						? ("content_http_" + contentStatus)
						: (!contentRes.getError().isEmpty() ? contentRes.getError() : "content_fetch_failed");
				return jsonError(502, "Bad Gateway", err);
			}

			String rawContentBody = new String(contentRes.getBody(), StandardCharsets.UTF_8).trim();
			Matcher jsonpMatcher = JSONP_WRAPPER_PATTERN.matcher(rawContentBody);
			String jsonBody = jsonpMatcher.matches() ? jsonpMatcher.group(1) : rawContentBody;
			JsonObject contentJson = parseJsonObjectString(jsonBody);
			if (contentJson == null || parseIntOrDefault(contentJson.get("result"), 0) != 1) {
				return jsonError(502, "Bad Gateway", "invalid_content_json");
			}
			String ttx = getAsStringOrNull(contentJson.get("ttx"));
			if (ttx == null) {
				return jsonError(502, "Bad Gateway", "invalid_content_json");
			}

			List<TtxPage> ttxPages = parseTtxPages(ttx);
			if (ttxPages.isEmpty()) {
				return jsonError(502, "Bad Gateway", "empty_pages");
			}

			long expiresAt = clockMillis.getAsLong() + IMAGE_TOKEN_TTL_MILLIS;
			cleanupTokensIfNeeded();

			JsonArray pagesJson = new JsonArray();
			for (int idx = 0; idx < ttxPages.size(); idx++) {
				TtxPage page = ttxPages.get(idx);
				ScramblePair pair = selectScramblePair(page.getSrc(), ptbl, ctbl);
				if (pair == null) {
					return jsonError(502, "Bad Gateway", "invalid_scramble_table");
				}

				String imgUrl = csBase + "/img/" + trimLeadingSlashes(page.getSrc())
						+ (contentDate.isEmpty() ? "" : ("?dmytime=" + urlEncodeUtf8(contentDate)));
				if (!isAllowedImageUrl(imgUrl)) {
					return jsonError(502, "Bad Gateway", "invalid_image_url");
				}

				String imageToken = generateRandomHexToken();
				imageTokens.put(imageToken, new ImageTokenEntry(imgUrl, cfCookie, expiresAt));

				JsonObject pageObj = new JsonObject();
				pageObj.addProperty("index", idx);
				pageObj.addProperty("width", page.getWidth());
				pageObj.addProperty("height", page.getHeight());
				pageObj.addProperty("ptbl", pair.getPtbl());
				pageObj.addProperty("ctbl", pair.getCtbl());
				pageObj.addProperty("token", imageToken);
				pagesJson.add(pageObj);
			}

			JsonObject root = new JsonObject();
			root.addProperty("ok", true);
			root.addProperty("totalPages", pagesJson.size());
			root.add("pages", pagesJson);
			return jsonResponse(200, "OK", root);
		}

		/**
		 * {@code /yanmaga/image} リクエストを処理し、トークン検証の上で
		 * CloudFront 署名 Cookie 付き画像バイナリを中継返却する（リダイレクト禁止）。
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

			if (!isAllowedImageUrl(entry.imageUrl) || !isValidCloudFrontCookieHeader(entry.cookieHeader)) {
				return jsonError(502, "Bad Gateway", "invalid_params");
			}

			Map<String, String> headers = new LinkedHashMap<>();
			headers.put("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8");
			headers.put("Cookie", entry.cookieHeader);
			headers.put("Referer", "https://" + VIEWER_HOST + "/");

			HttpResult res;
			try {
				res = transport.get(entry.imageUrl, headers, MAX_IMAGE_BYTES, 0);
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

			String mime = detectImageMimeFromMagicBytes(res.getBody());
			if (mime == null) {
				return jsonError(502, "Bad Gateway", "invalid_image_magic");
			}

			Map<String, String> respHeaders = new HashMap<>();
			respHeaders.put("Access-Control-Allow-Origin", "*");
			respHeaders.put("Cache-Control", "no-store");
			respHeaders.put("X-Content-Type-Options", "nosniff");
			return new EndpointResponse(200, "OK", mime, null, respHeaders, res.getBody());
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

	private YanmagaWebViewSupport() {
	}

	/**
	 * 記事 HTML を走査し、ヤンマガWeb マークアップおよびオンデマンドビューアー要素の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.NONE;
		}

		// ヤンマガWeb 関連キーワードが含まれない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-yanmaga-") && !lower.contains("data-fm-yanmaga-")) {
			return Detection.NONE;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasEpisode = !body.select(
				".fm-yanmaga-episode, .fm-yanmaga-header, .fm-yanmaga-title, .fm-yanmaga-meta, "
						+ ".fm-yanmaga-viewer, .fm-yanmaga-thumbnail, .fm-yanmaga-intro, "
						+ ".fm-yanmaga-status, .fm-yanmaga-notice, .fm-yanmaga-fallback-link")
				.isEmpty();

		Map<String, ViewerTarget> viewersMap = new LinkedHashMap<>();
		for (Element viewer : body.select(
				".fm-yanmaga-viewer[data-fm-yanmaga-slug][data-fm-yanmaga-rid][data-fm-yanmaga-cid]")) {
			String rawSlug = viewer.attr("data-fm-yanmaga-slug");
			String rawRid = viewer.attr("data-fm-yanmaga-rid");
			String rawCid = viewer.attr("data-fm-yanmaga-cid");
			if (CONTROL_CHAR_PATTERN.matcher(rawSlug).find()
					|| CONTROL_CHAR_PATTERN.matcher(rawRid).find()
					|| CONTROL_CHAR_PATTERN.matcher(rawCid).find()) {
				continue;
			}
			String slug = trimAsciiSpaces(rawSlug);
			String rid = trimAsciiSpaces(rawRid);
			String cid = trimAsciiSpaces(rawCid);
			if (!isValidSlug(slug) || !isValidRid(rid) || !isValidCid(cid)) {
				continue;
			}
			ViewerTarget target = new ViewerTarget(slug, rid, cid);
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
	 * 検証済みの構成要素から固定オリジンのヤンマガWeb ビューアー URL を組み立てる。
	 */
	public static String buildViewerUrl(String slug, String rid, String cid) {
		if (!isValidSlug(slug) || !isValidRid(rid) || !isValidCid(cid)) {
			return null;
		}
		return "https://" + VIEWER_HOST + "/viewer/comics/" + slug + "/" + rid + "?cid=" + cid;
	}

	/**
	 * 作品スラッグ（URL パス第 3 セグメント）が安全な文字列か検証する。
	 */
	public static boolean isValidSlug(String slug) {
		if (slug == null || slug.isEmpty() || slug.length() > 512) {
			return false;
		}
		if (SLUG_FORBIDDEN_RAW_PATTERN.matcher(slug).find()) {
			return false;
		}
		if (".".equals(slug) || "..".equals(slug) || slug.contains("..")) {
			return false;
		}
		String decoded = rawUrlDecodeUtf8(slug);
		if (decoded == null || decoded.isEmpty()
				|| SLUG_FORBIDDEN_DECODED_PATTERN.matcher(decoded).find()
				|| decoded.contains("..")) {
			return false;
		}
		return true;
	}

	/**
	 * random_identification が安全な文字列か検証する。
	 */
	public static boolean isValidRid(String rid) {
		if (rid == null || CONTROL_CHAR_PATTERN.matcher(rid).find()) {
			return false;
		}
		return RID_PATTERN.matcher(rid).matches();
	}

	/**
	 * コンテンツ ID（cid）が安全な文字列か検証する。
	 */
	public static boolean isValidCid(String cid) {
		if (cid == null || CONTROL_CHAR_PATTERN.matcher(cid).find()) {
			return false;
		}
		return CID_PATTERN.matcher(cid).matches();
	}

	/**
	 * ContentsServer が許可ホスト（{@code https://sbc.yanmaga.jp/...}）か検証する。
	 */
	public static boolean isAllowedContentsServer(String url) {
		if (url == null || url.isEmpty() || url.length() > 512
				|| CONTROL_OR_BACKSLASH_SPACE_PATTERN.matcher(url).find()) {
			return false;
		}
		URI uri;
		try {
			uri = new URI(url);
		} catch (URISyntaxException e) {
			return false;
		}
		if (!"https".equalsIgnoreCase(uri.getScheme())
				|| uri.getRawUserInfo() != null
				|| uri.getPort() != -1
				|| uri.getRawQuery() != null
				|| uri.getRawFragment() != null) {
			return false;
		}
		String host = uri.getHost();
		if (host == null || !ALLOWED_IMAGE_HOST.equalsIgnoreCase(host)) {
			return false;
		}
		String path = uri.getRawPath();
		if (path == null || path.isEmpty() || path.contains("..") || path.contains("//")) {
			return false;
		}
		return ALLOWED_CDN_PATH_PATTERN.matcher(path).matches();
	}

	/**
	 * 中継対象の画像 URL が {@code https://sbc.yanmaga.jp/} 配下の安全な URL か検証する。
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
		if (!"https".equalsIgnoreCase(uri.getScheme())
				|| uri.getRawUserInfo() != null
				|| uri.getPort() != -1
				|| uri.getRawFragment() != null) {
			return false;
		}
		String host = uri.getHost();
		if (host == null || !ALLOWED_IMAGE_HOST.equalsIgnoreCase(host)) {
			return false;
		}
		String path = uri.getRawPath();
		if (path == null || path.isEmpty() || path.contains("..") || path.contains("//")) {
			return false;
		}
		return ALLOWED_CDN_PATH_PATTERN.matcher(path).matches();
	}

	/**
	 * raw HTTP ヘッダ行リストから全 {@code Set-Cookie} の {@code name=value} マップを抽出する。
	 */
	public static Map<String, String> extractCookiesFromRawHeaders(List<String> rawHeaders) {
		Map<String, String> cookies = new LinkedHashMap<>();
		if (rawHeaders == null) {
			return cookies;
		}
		for (String line : rawHeaders) {
			if (line == null || line.length() < 11) {
				continue;
			}
			if (!"set-cookie:".equalsIgnoreCase(line.substring(0, 11))) {
				continue;
			}
			addSetCookiePair(line.substring(11), cookies);
		}
		return cookies;
	}

	/**
	 * OkHttp の {@code Set-Cookie} 値リストから {@code name=value} マップを抽出する。
	 */
	public static Map<String, String> extractCookiesFromSetCookieValues(List<String> setCookieValues) {
		Map<String, String> cookies = new LinkedHashMap<>();
		if (setCookieValues == null) {
			return cookies;
		}
		for (String valuePart : setCookieValues) {
			if (valuePart != null) {
				addSetCookiePair(valuePart, cookies);
			}
		}
		return cookies;
	}

	private static void addSetCookiePair(String valuePart, Map<String, String> out) {
		String trimmedPart = trimAsciiSpaces(valuePart);
		int semiPos = trimmedPart.indexOf(';');
		String pair = semiPos < 0 ? trimmedPart : trimmedPart.substring(0, semiPos);
		int eqPos = pair.indexOf('=');
		if (eqPos <= 0) {
			return;
		}
		String name = trimAsciiSpaces(pair.substring(0, eqPos));
		String val = trimAsciiSpaces(pair.substring(eqPos + 1));
		if (!name.isEmpty() && !val.isEmpty()) {
			out.put(name, val);
		}
	}

	/**
	 * 抽出済み Cookie マップから CloudFront 署名 Cookie 3 種のヘッダ文字列を組む。不足時は null。
	 */
	public static String buildCloudFrontCookieHeader(Map<String, String> cookies) {
		if (cookies == null) {
			return null;
		}
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < REQUIRED_CF_COOKIES.size(); i++) {
			String name = REQUIRED_CF_COOKIES.get(i);
			String val = cookies.get(name);
			if (val == null || val.isEmpty()) {
				return null;
			}
			if (i > 0) {
				sb.append("; ");
			}
			sb.append(name).append('=').append(val);
		}
		String header = sb.toString();
		return isValidCloudFrontCookieHeader(header) ? header : null;
	}

	/**
	 * Cookie ヘッダ文字列が CloudFront 署名 Cookie 3 種のみで構成され安全か検証する。
	 */
	public static boolean isValidCloudFrontCookieHeader(String cookie) {
		if (cookie == null || cookie.isEmpty() || cookie.length() > 4096
				|| CONTROL_CHAR_PATTERN.matcher(cookie).find()) {
			return false;
		}
		Map<String, String> found = new HashMap<>();
		String[] segments = cookie.split(";", -1);
		for (String segment : segments) {
			String trimmed = trimAsciiSpaces(segment);
			if (trimmed.isEmpty()) {
				continue;
			}
			int eqPos = trimmed.indexOf('=');
			if (eqPos <= 0) {
				return false;
			}
			String name = trimAsciiSpaces(trimmed.substring(0, eqPos));
			String val = trimAsciiSpaces(trimmed.substring(eqPos + 1));
			if (val.isEmpty() || !REQUIRED_CF_COOKIE_SET.contains(name)) {
				return false;
			}
			if (!CF_COOKIE_VAL_PATTERN.matcher(val).matches()) {
				return false;
			}
			found.put(name, val);
		}
		if (found.size() != REQUIRED_CF_COOKIES.size()) {
			return false;
		}
		for (String reqName : REQUIRED_CF_COOKIES) {
			if (!found.containsKey(reqName)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * SpeedBinb のリクエストキー {@code k}（32 文字）を生成する（speedbinb.js の w.H 互換）。
	 */
	public static String generateRequestKey(String cid, String random16) {
		if (cid == null || cid.isEmpty()) {
			return "";
		}
		String n;
		if (random16 != null && random16.length() == 16) {
			n = random16;
		} else {
			StringBuilder randSb = new StringBuilder(16);
			for (int i = 0; i < 16; i++) {
				randSb.append(KEY_CHARSET.charAt(SECURE_RANDOM.nextInt(64)));
			}
			n = randSb.toString();
		}

		int cidLen = cid.length();
		int repeatCount = (16 + cidLen - 1) / cidLen + 1;
		StringBuilder repSb = new StringBuilder(cidLen * repeatCount);
		for (int i = 0; i < repeatCount; i++) {
			repSb.append(cid);
		}
		String rep = repSb.toString();
		String r = rep.substring(0, 16);
		String e = rep.substring(rep.length() - 16);

		int s = 0;
		int h = 0;
		int u = 0;
		StringBuilder out = new StringBuilder(32);
		for (int i = 0; i < 16; i++) {
			char nChar = n.charAt(i);
			s ^= nChar;
			h ^= r.charAt(i);
			u ^= e.charAt(i);
			out.append(nChar).append(KEY_CHARSET.charAt((s + h + u) & 63));
		}
		return out.toString();
	}

	/**
	 * 暗号論的乱数を用いて SpeedBinb リクエストキー {@code k}（32 文字）を生成する。
	 */
	public static String generateRequestKey(String cid) {
		return generateRequestKey(cid, null);
	}

	/**
	 * {@code bibGetCntntInfo} 応答の {@code ptbl/ctbl}（難読化文字列）を
	 * 長さ 8 の文字列リストへ復号する（speedbinb.js の w.jt 互換）。不正時は null。
	 */
	public static List<String> decodeScrambleTable(String cid, String k, String encoded) {
		if (cid == null || cid.isEmpty() || k == null || k.isEmpty()
				|| encoded == null || encoded.isEmpty()) {
			return null;
		}

		String seedStr = cid + ":" + k;
		byte[] seedBytes = seedStr.getBytes(StandardCharsets.UTF_8);
		long e = 0L;
		for (int i = 0; i < seedBytes.length; i++) {
			e += ((long) (seedBytes[i] & 0xFF)) << (i % 16);
		}
		e &= 2147483647L;
		if (e == 0L) {
			e = 305419896L;
		}

		long u = e;
		int encLen = encoded.length();
		StringBuilder decoded = new StringBuilder(encLen);
		for (int i = 0; i < encLen; i++) {
			// 32-bit LFSR（JavaScript の >>> 1 と一致させるため long 上で符号なし右シフト）
			u = ((u & 0xFFFFFFFFL) >>> 1) ^ ((u & 1L) != 0L ? 1210056708L : 0L);
			long shifted = ((long) encoded.charAt(i) - 32L) + u;
			int ch = (int) (((shifted % 94L) + 94L) % 94L) + 32;
			decoded.append((char) ch);
		}

		JsonElement parsed;
		try {
			parsed = JsonParser.parseString(decoded.toString());
		} catch (JsonSyntaxException ex) {
			return null;
		}
		if (parsed == null || !parsed.isJsonArray()) {
			return null;
		}
		JsonArray arr = parsed.getAsJsonArray();
		if (arr.size() != 8) {
			return null;
		}
		List<String> out = new ArrayList<>(8);
		for (int i = 0; i < 8; i++) {
			String entry = getAsStringOrNull(arr.get(i));
			if (entry == null) {
				return null;
			}
			out.add(entry);
		}
		return Collections.unmodifiableList(out);
	}

	/**
	 * 画像パス {@code src} から使用する {@code ptbl[i], ctbl[j]} の組を選択し形式を検証して返す
	 * （speedbinb.js の mt 互換）。
	 */
	public static ScramblePair selectScramblePair(String src, List<String> ptbl, List<String> ctbl) {
		if (ptbl == null || ctbl == null || ptbl.size() != 8 || ctbl.size() != 8) {
			return null;
		}

		int i0 = 0;
		int i1 = 0;
		if (src != null && !src.isEmpty()) {
			int lastSlash = src.lastIndexOf('/');
			int start = lastSlash < 0 ? 0 : (lastSlash + 1);
			int len = src.length() - start;
			for (int e = 0; e < len; e++) {
				int code = src.charAt(start + e);
				if ((e % 2) == 0) {
					i0 += code;
				} else {
					i1 += code;
				}
			}
		}

		String p = ptbl.get(i0 % 8);
		String c = ctbl.get(i1 % 8);
		if (p == null || c == null || !isValidScramblePair(p, c)) {
			return null;
		}
		return new ScramblePair(p, c);
	}

	/**
	 * {@code ptbl / ctbl} の 1 組が SpeedBinb の f / a / u のいずれかの有効形式か検証する。
	 */
	public static boolean isValidScramblePair(String ptblEntry, String ctblEntry) {
		if (ptblEntry == null || ctblEntry == null) {
			return false;
		}
		if (ptblEntry.isEmpty() && ctblEntry.isEmpty()) {
			return true;
		}

		if (ctblEntry.startsWith("=") && ptblEntry.startsWith("=")) {
			Matcher mc = SCRAMBLE_F_CTBL_PATTERN.matcher(ctblEntry);
			Matcher mp = SCRAMBLE_F_PTBL_PATTERN.matcher(ptblEntry);
			if (!mc.matches() || !mp.matches()) {
				return false;
			}
			if (!mc.group(1).equals(mp.group(1))
					|| !mc.group(2).equals(mp.group(2))
					|| !mc.group(3).equals(mp.group(3))) {
				return false;
			}
			int t;
			int j;
			try {
				t = Integer.parseInt(mc.group(1));
				j = Integer.parseInt(mc.group(2));
			} catch (NumberFormatException e) {
				return false;
			}
			if (t < 1 || t > 8 || j < 1 || j > 8 || (t * j) > 64) {
				return false;
			}
			int expectedLen = t + j + (t * j);
			return mc.group(4).length() == expectedLen && mp.group(4).length() == expectedLen;
		}

		Matcher mc = SCRAMBLE_A_PATTERN.matcher(ctblEntry);
		Matcher mp = SCRAMBLE_A_PATTERN.matcher(ptblEntry);
		if (mc.matches() && mp.matches()) {
			if (!mc.group(1).equals(mp.group(1)) || !mc.group(2).equals(mp.group(2))) {
				return false;
			}
			long ndx;
			long ndy;
			try {
				ndx = Long.parseLong(mc.group(1));
				ndy = Long.parseLong(mc.group(2));
			} catch (NumberFormatException e) {
				return false;
			}
			if (ndx < 1L || ndy < 1L || ndx > 64L || ndy > 64L) {
				return false;
			}
			long expectedLen = ndx * ndy * 2L;
			return mc.group(3).length() == expectedLen && mp.group(3).length() == expectedLen;
		}

		return false;
	}

	/**
	 * TTX XML 文字列から縦向き表示用のページ定義一覧（重複除去済み）を抽出する。
	 * SpeedBinb の timgsPortrait と同じく {@code <t-nocase screen.portrait>} を先に除去して
	 * 見開き用定義との 2 重カウントを防ぐ。
	 */
	public static List<TtxPage> parseTtxPages(String ttx) {
		if (ttx == null || ttx.isEmpty()) {
			return Collections.emptyList();
		}

		String portraitOnly = TTX_NOCASE_PORTRAIT_PATTERN.matcher(ttx).replaceAll("");
		List<TtxPage> pages = extractTtxImageTags(portraitOnly);
		if (!pages.isEmpty()) {
			return pages;
		}

		String landscapeOnly = TTX_CASE_PORTRAIT_PATTERN.matcher(ttx).replaceAll("");
		pages = extractTtxImageTags(landscapeOnly);
		if (!pages.isEmpty()) {
			return pages;
		}

		return extractTtxImageTags(ttx);
	}

	private static List<TtxPage> extractTtxImageTags(String fragment) {
		if (fragment == null || fragment.isEmpty()) {
			return Collections.emptyList();
		}
		List<TtxPage> pages = new ArrayList<>();
		Set<String> seenSrc = new HashSet<>();
		Matcher m = TTX_IMG_TAG_PATTERN.matcher(fragment);

		while (m.find()) {
			String attrSegment = m.group(1);
			// 閉じタグなし <t-img> が多数連続しても DOM ネストを深めないよう、1 タグずつ <img> として属性解析する
			Document singleDoc = Jsoup.parseBodyFragment("<img " + attrSegment + ">");
			Element imgEl = singleDoc.body().selectFirst("img");
			if (imgEl == null) {
				continue;
			}
			String src = trimAsciiSpaces(imgEl.attr("src"));
			if (!isValidTtxPageSrc(src)) {
				continue;
			}
			Integer width = parsePositiveIntString(imgEl.attr("orgwidth"));
			Integer height = parsePositiveIntString(imgEl.attr("orgheight"));
			if (width == null || height == null) {
				continue;
			}
			if (!seenSrc.add(src)) {
				continue;
			}
			pages.add(new TtxPage(src, width, height));
			if (pages.size() >= MAX_PAGES) {
				break;
			}
		}
		return Collections.unmodifiableList(pages);
	}

	private static boolean isValidTtxPageSrc(String src) {
		if (src == null || src.isEmpty() || src.length() > 256
				|| src.startsWith("/") || src.contains("..") || src.contains("//")) {
			return false;
		}
		return TTX_PAGE_SRC_PATTERN.matcher(src).matches();
	}

	/**
	 * HTML の {@code <div ... data-ptbinb="...">} 属性から安全な
	 * {@code /viewer/bibGetCntntInfo} 相対パスを抽出する。
	 */
	public static String extractDataPtbinb(String html) {
		if (html == null || html.isEmpty() || !html.toLowerCase(Locale.ROOT).contains("data-ptbinb")) {
			return null;
		}
		Document doc = Jsoup.parse(html);
		for (Element div : doc.select("div[data-ptbinb]")) {
			String raw = div.attr("data-ptbinb");
			String trimmed = trimAsciiSpaces(raw);
			if (CONTROL_OR_BACKSLASH_SPACE_PATTERN.matcher(trimmed).find() || trimmed.startsWith("//")) {
				return null;
			}
			if (DATA_PTBINB_PATTERN.matcher(trimmed).matches()) {
				return trimmed;
			}
			return null;
		}
		return null;
	}

	/**
	 * {@code data-ptbinb} 相対パスとパラメータからキー昇順の {@code bibGetCntntInfo} URL を構築する。
	 */
	public static String buildBibInfoUrl(String ptbinbPath, String cid, String k, String dmytime) {
		if (ptbinbPath == null || ptbinbPath.isEmpty()
				|| cid == null || k == null || dmytime == null) {
			return "";
		}
		URI uri;
		try {
			uri = new URI(ptbinbPath);
		} catch (URISyntaxException e) {
			return "";
		}
		String path = uri.getRawPath();
		if (path == null || !path.startsWith("/viewer/bibGetCntntInfo")) {
			return "";
		}

		TreeMap<String, String> query = new TreeMap<>();
		String rawQuery = uri.getRawQuery();
		if (rawQuery != null && !rawQuery.isEmpty()) {
			query.putAll(parseRawQuery(rawQuery));
		}
		query.put("cid", cid);
		query.put("k", k);
		query.put("dmytime", dmytime);

		return "https://" + VIEWER_HOST + path + "?" + buildQueryStringRfc3986(query);
	}

	/**
	 * 画像バイナリ先頭のマジックバイトから MIME タイプを判定する。非画像なら null。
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
	 * 仮想ホスト上のヤンマガWeb 動的エンドポイント（{@code /yanmaga/viewer}, {@code /yanmaga/image}）を解析する。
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
	 * WebView からのリクエストをインターセプトし、ヤンマガWeb 同梱スクリプトまたは動的 API/画像中継レスポンスを返す。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param session 現在の記事用ヤンマガWeb セッション（未設定時は null）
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
				Log.w(TAG, "Failed to load Yanmaga asset: " + assetPath, e);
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
					params.get("slug"),
					params.get("rid"),
					params.get("cid")).toWebResourceResponse();
		}
		return session.handleImageRequest(sessionParam, params.get("token")).toWebResourceResponse();
	}

	/**
	 * ヤンマガWeb 漫画ビューアー（無料公開・有料フォールバック両対応）の CSS スタイルを返す。
	 * Android WebView のライト/ダーク両テーマに馴染む配色とサムネイル幅制限を使用する。
	 */
	public static String getYanmagaCss() {
		return ".fm-yanmaga-episode { max-width: 900px; margin: 0 auto; text-align: initial; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-header { margin: 0 0 1em; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-title { margin: 0 0 0.25em; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-meta { margin: 0.25em 0 0; opacity: 0.75; font-size: 0.9em; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-pages { display: block; margin: 0; padding: 0; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-page { margin: 0 0 12px; padding: 0; text-align: center; } "
				+ ".fm-yanmaga-episode canvas.fm-yanmaga-canvas, "
				+ ".fm-yanmaga-episode canvas.fm-yanmaga-canvas:empty { "
				+ "display: block !important; max-width: 100%; height: auto; margin: 0 auto; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-status { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid rgba(128,128,128,0.35); border-radius: 4px; "
				+ "background: rgba(128,128,128,0.12); color: inherit; font-size: 0.9em; text-align: center; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-thumbnail { margin: 0 0 12px; padding: 0; "
				+ "max-width: 240px !important; max-width: min(240px, 100%) !important; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-thumbnail img { display: block; max-width: 240px; height: auto; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-intro { margin: 10px 0; line-height: 1.6; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-notice { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid rgba(128,128,128,0.35); border-radius: 4px; "
				+ "background: rgba(128,128,128,0.12); color: inherit; font-size: 0.9em; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-retry { display: inline-block; margin: 6px 0 10px; padding: 6px 14px; "
				+ "border: 1px solid currentColor; border-radius: 4px; background: rgba(128,128,128,0.15); "
				+ "color: inherit; font-size: 0.9em; cursor: pointer; } "
				+ ".fm-yanmaga-episode .fm-yanmaga-fallback-link { margin: 6px 0 12px; font-size: 0.9em; text-align: center; }";
	}

	/**
	 * ヤンマガWeb ビューアーレンダラーを読み込む script タグを返す。
	 *
	 * @param sessionToken セッション識別トークン
	 * @return defer 属性付き script タグ文字列（トークン不正時は空文字列）
	 */
	public static String buildScriptTag(String sessionToken) {
		if (sessionToken == null || !SESSION_TOKEN_PATTERN.matcher(sessionToken).matches()) {
			return "";
		}
		return "<script src=\"" + RENDERER_JS_URL
				+ "\" data-yanmaga-session=\"" + sessionToken + "\" defer></script>";
	}

	private static JsonObject extractFirstBibItem(JsonObject bibJson) {
		JsonElement itemsElem = bibJson.get("items");
		if (itemsElem == null || !itemsElem.isJsonArray()) {
			return null;
		}
		JsonArray items = itemsElem.getAsJsonArray();
		if (items.size() == 0) {
			return null;
		}
		JsonElement first = items.get(0);
		return (first != null && first.isJsonObject()) ? first.getAsJsonObject() : null;
	}

	private static JsonObject parseJsonObject(byte[] bytes) {
		if (bytes == null || bytes.length == 0) {
			return null;
		}
		return parseJsonObjectString(new String(bytes, StandardCharsets.UTF_8));
	}

	private static JsonObject parseJsonObjectString(String text) {
		if (text == null || text.isEmpty()) {
			return null;
		}
		try {
			JsonElement parsed = JsonParser.parseString(text);
			return (parsed != null && parsed.isJsonObject()) ? parsed.getAsJsonObject() : null;
		} catch (JsonSyntaxException e) {
			return null;
		}
	}

	private static String getAsStringOrNull(JsonElement elem) {
		if (elem == null || !elem.isJsonPrimitive()) {
			return null;
		}
		JsonPrimitive prim = elem.getAsJsonPrimitive();
		return prim.isString() ? prim.getAsString() : null;
	}

	private static Integer parsePositiveIntString(String raw) {
		if (raw == null || raw.isEmpty()) {
			return null;
		}
		String trimmed = trimAsciiSpaces(raw);
		if (!DIGITS_ONLY_PATTERN.matcher(trimmed).matches()) {
			return null;
		}
		try {
			long val = Long.parseLong(trimmed);
			if (val <= 0L || val > Integer.MAX_VALUE) {
				return null;
			}
			return Integer.valueOf((int) val);
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static int parseIntOrDefault(JsonElement elem, int defaultValue) {
		if (elem == null || !elem.isJsonPrimitive()) {
			return defaultValue;
		}
		JsonPrimitive prim = elem.getAsJsonPrimitive();
		if (prim.isBoolean()) {
			return defaultValue;
		}
		String raw;
		if (prim.isNumber()) {
			raw = prim.getAsNumber().toString();
		} else if (prim.isString()) {
			raw = trimAsciiSpaces(prim.getAsString());
			if (raw.isEmpty()) {
				return defaultValue;
			}
		} else {
			return defaultValue;
		}
		try {
			long val = Long.parseLong(raw);
			if (val < Integer.MIN_VALUE || val > Integer.MAX_VALUE) {
				return defaultValue;
			}
			return (int) val;
		} catch (NumberFormatException e) {
			return defaultValue;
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

	private static String buildQueryStringRfc3986(Map<String, String> params) {
		if (params.isEmpty()) {
			return "";
		}
		StringBuilder sb = new StringBuilder();
		boolean first = true;
		for (Map.Entry<String, String> entry : params.entrySet()) {
			if (!first) {
				sb.append('&');
			}
			first = false;
			sb.append(urlEncodeUtf8(entry.getKey()))
					.append('=')
					.append(urlEncodeUtf8(entry.getValue()));
		}
		return sb.toString();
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
		return decodePercentUtf8(value, true);
	}

	private static String rawUrlDecodeUtf8(String value) {
		return decodePercentUtf8(value, false);
	}

	private static String decodePercentUtf8(String value, boolean plusAsSpace) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(value.length());
		int len = value.length();
		int i = 0;
		while (i < len) {
			char ch = value.charAt(i);
			if (plusAsSpace && ch == '+') {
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

	private static String trimLeadingSlashes(String s) {
		int start = 0;
		int len = s.length();
		while (start < len && s.charAt(start) == '/') {
			start++;
		}
		return s.substring(start);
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
