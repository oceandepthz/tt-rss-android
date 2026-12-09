package org.fox.ttrss.util;

import android.content.Context;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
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
import java.security.NoSuchAlgorithmException;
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
 * 記事表示用 WebView に対して AND FACTORY マンガ Web 基盤（マガポケ / ちゃおプラス、.fm-andfactory-viewer）の
 * 検出・アセット配信・公開状態ゲート付きオンデマンド API 解決・CSS・スクリプトタグを提供する補助クラス。
 */
public final class AndFactoryWebViewSupport {
	private static final String TAG = AndFactoryWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/andfactory/andfactory-renderer.js";
	public static final String VIEWER_ENDPOINT_PATH = "/andfactory/viewer";
	public static final String VIEWER_ENDPOINT_URL =
			"https://" + ASSET_HOST + VIEWER_ENDPOINT_PATH;

	public static final int MAX_PAGES = 500;
	public static final int DIV_NUM = 4;
	public static final int MAX_JSON_BYTES = 2 * 1024 * 1024;
	public static final int HTTP_TIMEOUT_SECONDS = 15;

	private static final long MAX_UINT32 = 0xFFFFFFFFL;
	private static final String ASSET_RENDERER_JS = "andfactory/andfactory-renderer.js";
	private static final String DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

	private static final String[] POCKET_SEED_TABLES = {
			"svdk0m7acl",
			"q6jtf2xnog"
	};

	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	private static final Pattern CONTROL_OR_BACKSLASH_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f\\\\]");
	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern DIGITS_ONLY_PATTERN = Pattern.compile("^[0-9]+$");
	private static final Pattern UINT32_DIGITS_PATTERN = Pattern.compile("^[0-9]{1,10}$");
	private static final Pattern EXPIRES_DIGITS_PATTERN = Pattern.compile("^[0-9]{1,12}$");
	private static final Pattern SESSION_TOKEN_PATTERN = Pattern.compile("^[0-9a-f]{32}$");

	private static final Map<String, SiteConfig> SITES;
	private static final Set<String> ALLOWED_API_HOSTS;

	static {
		Map<String, SiteConfig> sites = new LinkedHashMap<>();

		sites.put("pocket", new SiteConfig(
				"pocket",
				"https://api.pocket.shonenmagazine.com",
				"https://se-api.pocket.shonenmagazine.com",
				"x-manga-hash",
				"x-manga-is-crawler",
				"x-manga-platform",
				"3",
				"x-manga-client-id",
				"0",
				true,
				Collections.<String, String>emptyMap(),
				"https://pocket.shonenmagazine.com",
				"https://pocket.shonenmagazine.com/",
				Collections.singleton("mgpk-cdn.magazinepocket.com"),
				true,
				1700L));

		Map<String, String> ciaoBaseQuery = new LinkedHashMap<>();
		ciaoBaseQuery.put("version", "6.0.0");
		ciaoBaseQuery.put("platform", "3");
		sites.put("ciao", new SiteConfig(
				"ciao",
				"https://api.ciao.shogakukan.co.jp",
				"https://api.ciao.shogakukan.co.jp",
				"x-bambi-hash",
				"x-bambi-is-crawler",
				"",
				"",
				"",
				"",
				false,
				Collections.unmodifiableMap(ciaoBaseQuery),
				"https://ciao.shogakukan.co.jp",
				"https://ciao.shogakukan.co.jp/",
				Collections.singleton("cdn.ciao.shogakukan.co.jp"),
				false,
				540L));

		SITES = Collections.unmodifiableMap(sites);
		ALLOWED_API_HOSTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
				"api.pocket.shonenmagazine.com",
				"se-api.pocket.shonenmagazine.com",
				"api.ciao.shogakukan.co.jp")));
	}

	/**
	 * 対応サイト（マガポケ / ちゃおプラス）ごとの固定 API・署名・CDN 定義。
	 */
	private static final class SiteConfig {
		final String site;
		final String apiBase;
		final String secureApiBase;
		final String hashHeader;
		final String crawlerHeader;
		final String platformHeader;
		final String platformValue;
		final String clientIdHeader;
		final String clientIdValue;
		final boolean pocketHashMode;
		final Map<String, String> baseQuery;
		final String origin;
		final String referer;
		final Set<String> cdnHosts;
		final boolean pocketObfScramble;
		final long defaultTtlSeconds;

		SiteConfig(
				String site,
				String apiBase,
				String secureApiBase,
				String hashHeader,
				String crawlerHeader,
				String platformHeader,
				String platformValue,
				String clientIdHeader,
				String clientIdValue,
				boolean pocketHashMode,
				Map<String, String> baseQuery,
				String origin,
				String referer,
				Set<String> cdnHosts,
				boolean pocketObfScramble,
				long defaultTtlSeconds) {
			this.site = site;
			this.apiBase = apiBase;
			this.secureApiBase = secureApiBase;
			this.hashHeader = hashHeader;
			this.crawlerHeader = crawlerHeader;
			this.platformHeader = platformHeader;
			this.platformValue = platformValue;
			this.clientIdHeader = clientIdHeader;
			this.clientIdValue = clientIdValue;
			this.pocketHashMode = pocketHashMode;
			this.baseQuery = baseQuery;
			this.origin = origin;
			this.referer = referer;
			this.cdnHosts = cdnHosts;
			this.pocketObfScramble = pocketObfScramble;
			this.defaultTtlSeconds = defaultTtlSeconds;
		}
	}

	/**
	 * 記事内の許可された AND FACTORY ビューアー対象（site + episodeId）を保持する不変クラス。
	 */
	public static final class ViewerTarget {
		private final String site;
		private final int episodeId;

		public ViewerTarget(String site, int episodeId) {
			this.site = site;
			this.episodeId = episodeId;
		}

		public String getSite() {
			return site;
		}

		public int getEpisodeId() {
			return episodeId;
		}

		public String toKey() {
			return site + ":" + episodeId;
		}
	}

	/**
	 * 記事 HTML 内の AND FACTORY 要素検出結果を保持する不変クラス。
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
		 * AND FACTORY エピソード用マークアップが存在するかを返す。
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
	 * API リクエスト用の URL とヘッダ群を保持する不変クラス。
	 */
	public static final class ApiRequest {
		private final String url;
		private final Map<String, String> headers;

		public ApiRequest(String url, Map<String, String> headers) {
			this.url = url == null ? "" : url;
			this.headers = headers == null
					? Collections.<String, String>emptyMap()
					: Collections.unmodifiableMap(new LinkedHashMap<>(headers));
		}

		public String getUrl() {
			return url;
		}

		public Map<String, String> getHeaders() {
			return headers;
		}
	}

	/**
	 * スクランブルシード解決結果を保持する不変クラス。
	 */
	public static final class ScrambleSeedResult {
		private final boolean ok;
		private final Long seed;
		private final String error;

		public ScrambleSeedResult(boolean ok, Long seed, String error) {
			this.ok = ok;
			this.seed = seed;
			this.error = error == null ? "" : error;
		}

		public boolean isOk() {
			return ok;
		}

		public Long getSeed() {
			return seed;
		}

		public String getError() {
			return error;
		}
	}

	/**
	 * 仮想エンドポイントリクエストの解析結果。
	 */
	public static final class ParsedEndpointRequest {
		private final Map<String, String> queryParams;

		public ParsedEndpointRequest(Map<String, String> queryParams) {
			this.queryParams = Collections.unmodifiableMap(new HashMap<>(queryParams));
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
	 * AND FACTORY API への HTTP GET 通信抽象。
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

	/**
	 * 固定サイト API ホストに対してのみ HTTPS GET 通信を行う OkHttp ベースの HTTP 実装。
	 */
	private static final class OkHttpTransport implements HttpTransport {
		private static final Dns SAFE_PUBLIC_DNS = new Dns() {
			@Override
			public List<InetAddress> lookup(String hostname) throws UnknownHostException {
				String lower = hostname == null ? "" : hostname.toLowerCase(Locale.ROOT);
				if (!ALLOWED_API_HOSTS.contains(lower)) {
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
		public HttpResult get(String url, Map<String, String> headers, int maxBytes) throws IOException {
			if (!isAllowedApiRequestUrl(url)) {
				return new HttpResult(0, "", null, "invalid_url");
			}

			Request.Builder reqBuilder = new Request.Builder()
					.url(url)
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

		private static boolean isAllowedApiRequestUrl(String url) {
			if (url == null || url.isEmpty() || CONTROL_OR_BACKSLASH_PATTERN.matcher(url).find()) {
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
			return ALLOWED_API_HOSTS.contains(host.toLowerCase(Locale.ROOT));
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
	 * 記事インスタンスごとに AND FACTORY ビューアーの認可・ホワイトリスト・HTTP 通信ライフサイクルを管理するセッション。
	 */
	public static final class Session {
		private final String sessionToken;
		private final Map<String, ViewerTarget> allowedViewers;
		private final HttpTransport transport;
		private final LongSupplier clockMillis;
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
		 * 記事検出結果から本番用の AND FACTORY セッションを生成する。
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
				transport.cancelAll();
			}
		}

		/**
		 * `/andfactory/viewer` リクエストを処理し、公開状態検証後にページ画像 URL と解決済みシードを返す。
		 */
		public EndpointResponse handleViewerRequest(
				String sessionParam,
				String siteParam,
				String episodeIdParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}

			String site = siteParam == null ? "" : trimAsciiSpaces(siteParam);
			SiteConfig cfg = SITES.get(site);
			Integer episodeIdObj = parsePositiveId(episodeIdParam);
			if (siteParam == null || cfg == null || CONTROL_CHAR_PATTERN.matcher(siteParam).find() || episodeIdObj == null) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			int episodeId = episodeIdObj;
			ViewerTarget registered = allowedViewers.get(new ViewerTarget(site, episodeId).toKey());
			if (registered == null) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			// ちゃおプラスでは有料話でも /web/episode/viewer が 200 を返す挙動があるため、
			// 必ず先に /web/episode で is_page_visible === 1 を検証する
			Map<String, String> epParams = Collections.singletonMap("episode_id", String.valueOf(episodeId));
			JsonFetchResult epRes = fetchApiJson(site, "/web/episode", epParams, false);
			if (!epRes.ok) {
				return jsonError(502, "Bad Gateway", "episode_fetch_failed");
			}
			JsonElement episodeElem = epRes.data.get("episode");
			if (episodeElem == null || !episodeElem.isJsonObject()) {
				return jsonError(502, "Bad Gateway", "episode_fetch_failed");
			}
			JsonObject episodeObj = episodeElem.getAsJsonObject();

			int isPageVisible = parseIntOrDefault(episodeObj.get("is_page_visible"), 0);
			if (isPageVisible != 1) {
				int point = Math.max(0, parseIntOrDefault(episodeObj.get("point"), 0));
				boolean ticketRentalEnabled = parseIntOrDefault(episodeObj.get("ticket_rental_enabled"), 0) == 1;
				JsonObject unavailableObj = new JsonObject();
				unavailableObj.addProperty("ok", false);
				unavailableObj.addProperty("error", "episode_unavailable");
				unavailableObj.addProperty("point", point);
				unavailableObj.addProperty("ticketRentalEnabled", ticketRentalEnabled);
				return jsonResponse(200, "OK", unavailableObj);
			}

			boolean useSecure = "pocket".equals(site);
			JsonFetchResult viewerRes = fetchApiJson(site, "/web/episode/viewer", epParams, useSecure);
			if (!viewerRes.ok) {
				return jsonError(502, "Bad Gateway", "viewer_fetch_failed");
			}

			JsonObject viewerObj = viewerRes.data;
			Integer titleIdObj = parsePositiveJsonInt(viewerObj.get("title_id"));
			if (titleIdObj == null) {
				titleIdObj = parsePositiveJsonInt(episodeObj.get("title_id"));
			}
			if (titleIdObj == null) {
				return jsonError(502, "Bad Gateway", "invalid_viewer_response");
			}
			int titleId = titleIdObj;

			JsonElement pageListElem = viewerObj.get("page_list");
			if (pageListElem == null || !pageListElem.isJsonArray()) {
				return jsonError(502, "Bad Gateway", "empty_pages");
			}

			JsonArray rawPages = pageListElem.getAsJsonArray();
			JsonArray pagesJson = new JsonArray();
			Long firstExpires = null;
			int pageIndex = 0;
			for (int i = 0; i < rawPages.size() && pageIndex < MAX_PAGES; i++) {
				String pageUrl = getAsStringOrNull(rawPages.get(i));
				if (pageUrl == null || !isAllowedCdnImageUrl(site, pageUrl)) {
					continue;
				}
				if (firstExpires == null) {
					firstExpires = extractUrlExpires(pageUrl);
				}
				JsonObject pageObj = new JsonObject();
				pageObj.addProperty("index", pageIndex);
				pageObj.addProperty("url", pageUrl);
				pagesJson.add(pageObj);
				pageIndex++;
			}

			if (pagesJson.size() == 0) {
				return jsonError(502, "Bad Gateway", "empty_pages");
			}

			ScrambleSeedResult seedResolved =
					resolveScrambleSeed(site, viewerObj.get("scramble_seed"), titleId, episodeId);
			if (!seedResolved.isOk()) {
				return jsonError(502, "Bad Gateway", seedResolved.getError());
			}

			int scrambleVer = 0;
			if ("ciao".equals(site)) {
				scrambleVer = Math.max(0, parseIntOrDefault(viewerObj.get("scramble_ver"), 0));
			}

			long nowSec = clockMillis.getAsLong() / 1000L;
			long expiresAt = (firstExpires != null && firstExpires > nowSec)
					? firstExpires
					: (nowSec + cfg.defaultTtlSeconds);

			JsonObject root = new JsonObject();
			root.addProperty("ok", true);
			root.addProperty("site", site);
			root.addProperty("titleId", titleId);
			root.addProperty("episodeId", episodeId);
			if (seedResolved.getSeed() == null) {
				root.add("scrambleSeed", JsonNull.INSTANCE);
			} else {
				root.addProperty("scrambleSeed", seedResolved.getSeed());
			}
			root.addProperty("scrambleVer", scrambleVer);
			root.addProperty("divNum", DIV_NUM);
			root.addProperty("expiresAt", expiresAt);
			root.add("pages", pagesJson);
			return jsonResponse(200, "OK", root);
		}

		private boolean isAuthorizedSession(String sessionParam) {
			if (closed.get() || sessionParam == null) {
				return false;
			}
			return MessageDigest.isEqual(
					sessionToken.getBytes(StandardCharsets.UTF_8),
					sessionParam.getBytes(StandardCharsets.UTF_8));
		}

		private JsonFetchResult fetchApiJson(
				String site,
				String path,
				Map<String, String> params,
				boolean useSecure) {
			ApiRequest req = buildApiRequest(site, path, params, useSecure);
			if (req.getUrl().isEmpty()) {
				return new JsonFetchResult(false, null);
			}
			try {
				HttpResult res = transport.get(req.getUrl(), req.getHeaders(), MAX_JSON_BYTES);
				if (res.getStatusCode() != 200 || res.getBody().length == 0) {
					return new JsonFetchResult(false, null);
				}
				String text = new String(res.getBody(), StandardCharsets.UTF_8);
				JsonElement parsed = JsonParser.parseString(text);
				if (!parsed.isJsonObject()) {
					return new JsonFetchResult(false, null);
				}
				JsonObject obj = parsed.getAsJsonObject();
				String apiStatus = getAsStringOrNull(obj.get("status"));
				int respCode = parseIntOrDefault(obj.get("response_code"), -1);
				if (!"success".equals(apiStatus) || respCode != 0) {
					return new JsonFetchResult(false, null);
				}
				return new JsonFetchResult(true, obj);
			} catch (JsonSyntaxException | IOException e) {
				return new JsonFetchResult(false, null);
			}
		}

		private static final class JsonFetchResult {
			final boolean ok;
			final JsonObject data;

			JsonFetchResult(boolean ok, JsonObject data) {
				this.ok = ok;
				this.data = data;
			}
		}
	}

	private AndFactoryWebViewSupport() {
	}

	/**
	 * 記事 HTML を走査し、AND FACTORY マークアップおよびオンデマンドビューアー要素の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.NONE;
		}

		// AND FACTORY 関連キーワードが含まれない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-andfactory-") && !lower.contains("data-fm-andfactory-")) {
			return Detection.NONE;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasEpisode = !body.select(
				".fm-andfactory-episode, .fm-andfactory-header, .fm-andfactory-viewer, "
						+ ".fm-andfactory-thumbnail, .fm-andfactory-notice, .fm-andfactory-intro, "
						+ ".fm-andfactory-status, .fm-andfactory-fallback-link, .fm-andfactory-permalink")
				.isEmpty();

		Map<String, ViewerTarget> viewersMap = new LinkedHashMap<>();
		for (Element viewer : body.select(".fm-andfactory-viewer[data-fm-andfactory-site][data-fm-andfactory-eid]")) {
			String rawSite = viewer.attr("data-fm-andfactory-site");
			String rawEid = viewer.attr("data-fm-andfactory-eid");
			if (CONTROL_CHAR_PATTERN.matcher(rawSite).find()) {
				continue;
			}
			String site = trimAsciiSpaces(rawSite);
			if (!SITES.containsKey(site)) {
				continue;
			}
			Integer episodeId = parsePositiveId(rawEid);
			if (episodeId == null) {
				continue;
			}
			ViewerTarget target = new ViewerTarget(site, episodeId);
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
	 * リクエストパラメータから {@code x-manga-hash} / {@code x-bambi-hash} 署名文字列を算出する。
	 *
	 * @param site サイト識別子（{@code pocket} / {@code ciao}）
	 * @param params クエリパラメータ群
	 * @return 署名ハッシュ（未知サイトの場合は空文字列）
	 */
	public static String computeHash(String site, Map<String, String> params) {
		SiteConfig cfg = site == null ? null : SITES.get(site);
		if (cfg == null) {
			return "";
		}

		TreeMap<String, String> sorted = new TreeMap<>();
		if (params != null) {
			for (Map.Entry<String, String> entry : params.entrySet()) {
				if (entry.getKey() != null && entry.getValue() != null) {
					sorted.put(entry.getKey(), entry.getValue());
				}
			}
		}

		StringBuilder joined = new StringBuilder();
		boolean first = true;
		for (Map.Entry<String, String> entry : sorted.entrySet()) {
			if (!first) {
				joined.append(',');
			}
			first = false;
			joined.append(hashHex("SHA-256", entry.getKey()))
					.append('_')
					.append(hashHex("SHA-512", entry.getValue()));
		}

		String joinedHash = hashHex("SHA-256", joined.toString());
		if (cfg.pocketHashMode) {
			String emptySalt = hashHex("SHA-256", "") + "_" + hashHex("SHA-512", "");
			return hashHex("SHA-512", joinedHash + emptySalt);
		}
		return hashHex("SHA-512", joinedHash);
	}

	/**
	 * API リクエストの完全 URL と必須ヘッダ群を組み立てる。
	 */
	public static ApiRequest buildApiRequest(
			String site,
			String path,
			Map<String, String> params,
			boolean useSecure) {
		SiteConfig cfg = site == null ? null : SITES.get(site);
		if (cfg == null) {
			return new ApiRequest("", Collections.<String, String>emptyMap());
		}

		Map<String, String> query = new LinkedHashMap<>(cfg.baseQuery);
		if (params != null) {
			for (Map.Entry<String, String> entry : params.entrySet()) {
				if (entry.getKey() != null && entry.getValue() != null) {
					query.put(entry.getKey(), entry.getValue());
				}
			}
		}

		String base = useSecure ? cfg.secureApiBase : cfg.apiBase;
		String cleanPath = path == null ? "" : path;
		String qs = buildQueryStringRfc3986(query);
		String url = trimTrailingSlashes(base) + cleanPath + (qs.isEmpty() ? "" : "?" + qs);

		Map<String, String> headers = new LinkedHashMap<>();
		headers.put(cfg.hashHeader, computeHash(site, query));
		headers.put(cfg.crawlerHeader, "false");
		headers.put("Origin", cfg.origin);
		headers.put("Referer", cfg.referer);
		headers.put("Accept", "application/json, text/plain, */*");
		if (!cfg.platformHeader.isEmpty()) {
			headers.put(cfg.platformHeader, cfg.platformValue);
		}
		if (!cfg.clientIdHeader.isEmpty()) {
			headers.put(cfg.clientIdHeader, cfg.clientIdValue);
		}
		return new ApiRequest(url, headers);
	}

	/**
	 * マガポケの文字換字式 {@code scramble_seed} を uint32（{@code 0..4294967295}）へ復号する。
	 * 不正・未知文字時は null を返す。
	 */
	public static Long decodePocketScrambleSeed(String rawSeed, int titleId, int episodeId) {
		if (rawSeed == null || rawSeed.isEmpty() || rawSeed.length() > 10 || titleId < 0 || episodeId < 0) {
			return null;
		}

		String table = POCKET_SEED_TABLES[titleId & 1];
		StringBuilder digits = new StringBuilder(rawSeed.length());
		for (int i = 0; i < rawSeed.length(); i++) {
			int idx = table.indexOf(rawSeed.charAt(i));
			if (idx < 0) {
				return null;
			}
			digits.append((char) ('0' + idx));
		}

		long parsed;
		try {
			parsed = Long.parseLong(digits.toString());
		} catch (NumberFormatException e) {
			return null;
		}
		if (parsed < 0L || parsed > MAX_UINT32) {
			return null;
		}

		long xorKey = ((long) titleId + (long) episodeId) & MAX_UINT32;
		return Long.valueOf((parsed ^ xorKey) & MAX_UINT32);
	}

	/**
	 * サイト別の生 {@code scramble_seed} をクライアント復元用の uint32 整数（不要時は null）へ解決する。
	 */
	public static ScrambleSeedResult resolveScrambleSeed(
			String site,
			JsonElement rawSeed,
			int titleId,
			int episodeId) {
		SiteConfig cfg = site == null ? null : SITES.get(site);
		if (cfg == null) {
			return new ScrambleSeedResult(false, null, "invalid_site");
		}

		if (rawSeed == null || rawSeed.isJsonNull()) {
			return new ScrambleSeedResult(true, null, "");
		}
		if (!rawSeed.isJsonPrimitive()) {
			return new ScrambleSeedResult(false, null, "unsupported_scramble_seed");
		}

		JsonPrimitive prim = rawSeed.getAsJsonPrimitive();
		if (prim.isBoolean()) {
			return new ScrambleSeedResult(false, null, "unsupported_scramble_seed");
		}
		if (prim.isString() && prim.getAsString().isEmpty()) {
			return new ScrambleSeedResult(true, null, "");
		}

		if (cfg.pocketObfScramble) {
			if (!prim.isString()) {
				return new ScrambleSeedResult(false, null, "unsupported_scramble_seed");
			}
			Long decoded = decodePocketScrambleSeed(prim.getAsString(), titleId, episodeId);
			if (decoded == null) {
				return new ScrambleSeedResult(false, null, "unsupported_scramble_seed");
			}
			return new ScrambleSeedResult(true, decoded == 0L ? null : decoded, "");
		}

		// ちゃおプラス等の数値シード（Java int を超える uint32 値を許容する）
		Long val = null;
		if (prim.isNumber()) {
			String numStr = prim.getAsNumber().toString();
			if (UINT32_DIGITS_PATTERN.matcher(numStr).matches()) {
				val = parseUint32Digits(numStr);
			}
		} else if (prim.isString()) {
			String s = prim.getAsString();
			if (UINT32_DIGITS_PATTERN.matcher(s).matches()) {
				val = parseUint32Digits(s);
			}
		}

		if (val == null || val < 0L || val > MAX_UINT32) {
			return new ScrambleSeedResult(false, null, "unsupported_scramble_seed");
		}
		return new ScrambleSeedResult(true, val == 0L ? null : val, "");
	}

	/**
	 * URL が許可 CDN ホスト上の安全な HTTPS 画像 URL か検証する。
	 */
	public static boolean isAllowedCdnImageUrl(String site, String url) {
		SiteConfig cfg = site == null ? null : SITES.get(site);
		if (cfg == null || url == null || url.isEmpty() || CONTROL_OR_BACKSLASH_PATTERN.matcher(url).find()) {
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
		if (scheme == null || !"https".equalsIgnoreCase(scheme) || host == null || host.isEmpty()) {
			return false;
		}
		if (uri.getRawUserInfo() != null || uri.getPort() != -1) {
			return false;
		}
		return cfg.cdnHosts.contains(host.toLowerCase(Locale.ROOT));
	}

	/**
	 * 署名付き画像 URL の {@code Expires} クエリ値を整数として抽出する。
	 */
	public static Long extractUrlExpires(String url) {
		if (url == null || url.isEmpty()) {
			return null;
		}
		URI uri;
		try {
			uri = new URI(url);
		} catch (URISyntaxException e) {
			return null;
		}
		String rawQuery = uri.getRawQuery();
		if (rawQuery == null || rawQuery.isEmpty()) {
			return null;
		}
		Map<String, String> params = parseRawQuery(rawQuery);
		String raw = params.get("Expires");
		if (raw == null || !EXPIRES_DIGITS_PATTERN.matcher(raw).matches()) {
			return null;
		}
		try {
			return Long.valueOf(Long.parseLong(raw));
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/**
	 * ゼロ埋め含む数値文字列を {@code 1..Integer.MAX_VALUE} の整数へ変換する（不正時は null）。
	 */
	public static Integer parsePositiveId(String raw) {
		if (raw == null || raw.isEmpty() || CONTROL_CHAR_PATTERN.matcher(raw).find()) {
			return null;
		}
		String trimmed = trimAsciiSpaces(raw);
		if (trimmed.isEmpty() || !DIGITS_ONLY_PATTERN.matcher(trimmed).matches()) {
			return null;
		}
		int idx = 0;
		while (idx < trimmed.length() && trimmed.charAt(idx) == '0') {
			idx++;
		}
		String noLeadingZeros = trimmed.substring(idx);
		if (noLeadingZeros.isEmpty() || noLeadingZeros.length() > 10) {
			return null;
		}
		try {
			long val = Long.parseLong(noLeadingZeros);
			if (val < 1L || val > Integer.MAX_VALUE) {
				return null;
			}
			return Integer.valueOf((int) val);
		} catch (NumberFormatException e) {
			return null;
		}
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
	 * 仮想ホスト上の AND FACTORY 動的エンドポイント（{@code /andfactory/viewer}）を解析する。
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
		if (!VIEWER_ENDPOINT_PATH.equals(uri.getPath())) {
			return null;
		}
		return new ParsedEndpointRequest(parseRawQuery(uri.getRawQuery()));
	}

	/**
	 * WebView からのリクエストをインターセプトし、AND FACTORY 同梱スクリプトまたはオンデマンド API レスポンスを返す。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param session 現在の記事用 AND FACTORY セッション（未設定時は null）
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
				Log.w(TAG, "Failed to load AND FACTORY asset: " + assetPath, e);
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
		return session.handleViewerRequest(
				params.get("session"),
				params.get("site"),
				params.get("eid")).toWebResourceResponse();
	}

	/**
	 * AND FACTORY 漫画ビューアー（無料公開・有料フォールバック両対応）の CSS スタイルを返す。
	 * Android WebView のライト/ダーク両テーマに馴染む配色とサムネイル幅制限を使用する。
	 */
	public static String getAndFactoryCss() {
		return ".fm-andfactory-episode { max-width: 900px; margin: 0 auto; text-align: initial; } "
				+ ".fm-andfactory-episode .fm-andfactory-header { margin: 0 0 1em; } "
				+ ".fm-andfactory-episode .fm-andfactory-meta { margin: 0.25em 0 0; opacity: 0.75; font-size: 0.9em; } "
				+ ".fm-andfactory-episode .fm-andfactory-pages { display: block; margin: 0; padding: 0; } "
				+ ".fm-andfactory-episode .fm-andfactory-page { margin: 0 0 12px; padding: 0; text-align: center; } "
				+ ".fm-andfactory-episode canvas.fm-andfactory-canvas { display: block !important; max-width: 100%; height: auto; margin: 0 auto; } "
				+ ".fm-andfactory-episode .fm-andfactory-status { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid rgba(128,128,128,0.35); border-radius: 4px; "
				+ "background: rgba(128,128,128,0.12); color: inherit; font-size: 0.9em; text-align: center; } "
				+ ".fm-andfactory-episode .fm-andfactory-thumbnail { margin: 0 0 12px; padding: 0; "
				+ "max-width: 240px !important; max-width: min(240px, 100%) !important; } "
				+ ".fm-andfactory-episode .fm-andfactory-thumbnail img { display: block; max-width: 240px; height: auto; } "
				+ ".fm-andfactory-episode .fm-andfactory-intro { margin: 10px 0; line-height: 1.6; } "
				+ ".fm-andfactory-episode .fm-andfactory-notice { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid rgba(128,128,128,0.35); border-radius: 4px; "
				+ "background: rgba(128,128,128,0.12); color: inherit; font-size: 0.9em; } "
				+ ".fm-andfactory-episode .fm-andfactory-retry { display: inline-block; margin: 6px 0 10px; padding: 6px 14px; "
				+ "border: 1px solid currentColor; border-radius: 4px; background: rgba(128,128,128,0.15); "
				+ "color: inherit; font-size: 0.9em; cursor: pointer; } "
				+ ".fm-andfactory-episode .fm-andfactory-fallback-link, "
				+ ".fm-andfactory-episode .fm-andfactory-permalink { margin: 6px 0 12px; font-size: 0.9em; text-align: center; }";
	}

	/**
	 * AND FACTORY ビューアーレンダラーを読み込む script タグを返す。
	 *
	 * @param sessionToken セッション識別トークン
	 * @return defer 属性付き script タグ文字列（トークン不正時は空文字列）
	 */
	public static String buildScriptTag(String sessionToken) {
		if (sessionToken == null || !SESSION_TOKEN_PATTERN.matcher(sessionToken).matches()) {
			return "";
		}
		return "<script src=\"" + RENDERER_JS_URL
				+ "\" data-andfactory-session=\"" + sessionToken + "\" defer></script>";
	}

	private static String getAsStringOrNull(JsonElement elem) {
		if (elem == null || !elem.isJsonPrimitive()) {
			return null;
		}
		JsonPrimitive prim = elem.getAsJsonPrimitive();
		return prim.isString() ? prim.getAsString() : null;
	}

	private static Integer parsePositiveJsonInt(JsonElement elem) {
		int val = parseIntOrDefault(elem, -1);
		return val > 0 ? Integer.valueOf(val) : null;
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
			if (!DIGITS_ONLY_PATTERN.matcher(raw).matches()) {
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

	private static Long parseUint32Digits(String digits) {
		try {
			long val = Long.parseLong(digits);
			if (val < 0L || val > MAX_UINT32) {
				return null;
			}
			return Long.valueOf(val);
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
		byte[] bytes = bodyObj.toString().getBytes(StandardCharsets.UTF_8);
		Map<String, String> headers = new HashMap<>();
		headers.put("Access-Control-Allow-Origin", "*");
		headers.put("Cache-Control", "no-store");
		headers.put("X-Content-Type-Options", "nosniff");
		return new EndpointResponse(statusCode, reason, "application/json", "UTF-8", headers, bytes);
	}

	private static String hashHex(String algorithm, String input) {
		try {
			MessageDigest md = MessageDigest.getInstance(algorithm);
			byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
			char[] hex = new char[digest.length * 2];
			final char[] digits = "0123456789abcdef".toCharArray();
			for (int i = 0; i < digest.length; i++) {
				int v = digest[i] & 0xFF;
				hex[i * 2] = digits[v >>> 4];
				hex[i * 2 + 1] = digits[v & 0x0F];
			}
			return new String(hex);
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("Missing digest algorithm: " + algorithm, e);
		}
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
