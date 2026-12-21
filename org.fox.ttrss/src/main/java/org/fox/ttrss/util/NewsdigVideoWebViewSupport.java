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
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 記事表示用 WebView に対して TBS NEWS DIG（newsdig.tbs.co.jp, .fm-newsdig-video および
 * 既存公式 embed iframe）の検出・事前置換・同梱アセット配信・オンデマンドメタデータ／
 * Streaks Playback API 解決・16:9 専用 CSS・スクリプトタグを提供する補助クラス。
 */
public final class NewsdigVideoWebViewSupport {
	private static final String TAG = NewsdigVideoWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String HLS_JS_URL =
			"https://" + ASSET_HOST + "/assets/newsdig/hls.min.js";
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/newsdig/newsdig-video-renderer.js";
	public static final String EMBED_ENDPOINT_PATH = "/newsdig/embed";
	public static final String PLAYBACK_ENDPOINT_PATH = "/newsdig/playback";
	public static final String EMBED_ENDPOINT_URL =
			"https://" + ASSET_HOST + EMBED_ENDPOINT_PATH;
	public static final String PLAYBACK_ENDPOINT_URL =
			"https://" + ASSET_HOST + PLAYBACK_ENDPOINT_PATH;

	public static final String EMBED_HOST = "newsdig.tbs.co.jp";
	public static final String EMBED_BASE_URL = "https://" + EMBED_HOST + "/articles/embed/";
	public static final String STREAKS_HOST = "playback.api.streaks.jp";
	public static final String STREAKS_PROJECT = "tbsnews-prod";
	public static final String STREAKS_API_BASE_URL =
			"https://" + STREAKS_HOST + "/v1/projects/" + STREAKS_PROJECT + "/medias/";
	public static final String STREAKS_API_KEY = "7d7cc1dc87b84e1b8f7b00487ae33ded";

	public static final int HTTP_TIMEOUT_SECONDS = 15;
	public static final int MAX_EMBED_HTML_BYTES = 512 * 1024;
	public static final int MAX_PLAYBACK_JSON_BYTES = 1024 * 1024;
	public static final int MAX_RESOLVED_MEDIA_IDS = 100;

	private static final String ASSET_HLS_JS = "newsdig/hls.min.js";
	private static final String ASSET_RENDERER_JS = "newsdig/newsdig-video-renderer.js";
	private static final String DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

	private static final Pattern MEDIA_ID_PATTERN = Pattern.compile("^[0-9A-Za-z_-]{8,128}$");
	private static final Pattern ARTICLE_ID_PATTERN = Pattern.compile("^\\d{1,12}$");
	private static final Pattern EMBED_IFRAME_SRC_PATTERN =
			Pattern.compile("^https://newsdig\\.tbs\\.co\\.jp/articles/embed/(\\d{1,12})(?:[?#].*)?$");
	private static final Pattern SESSION_TOKEN_PATTERN = Pattern.compile("^[0-9a-f]{32}$");
	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern CONTROL_SPACE_OR_BACKSLASH_PATTERN =
			Pattern.compile("[\\x00-\\x20\\x7f\\\\]");

	private static final Set<String> ALLOWED_HTTP_HOSTS = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(EMBED_HOST, STREAKS_HOST)));

	private static final Gson GSON = new Gson();
	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	/**
	 * 記事 HTML 内の TBS NEWS DIG 動画要素検出結果を保持する不変クラス。
	 */
	public static final class Detection {
		public static final Detection NONE = new Detection(
				false,
				false,
				Collections.<String>emptyList(),
				Collections.<String>emptyList());

		private final boolean videoMarkup;
		private final boolean activePlayer;
		private final List<String> mediaIds;
		private final List<String> articleIds;

		public Detection(
				boolean videoMarkup,
				boolean activePlayer,
				List<String> mediaIds,
				List<String> articleIds) {
			this.videoMarkup = videoMarkup;
			this.activePlayer = activePlayer;
			this.mediaIds = mediaIds == null
					? Collections.<String>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(mediaIds));
			this.articleIds = articleIds == null
					? Collections.<String>emptyList()
					: Collections.unmodifiableList(new ArrayList<>(articleIds));
		}

		/**
		 * TBS NEWS DIG 動画マークアップ（.fm-newsdig-video 等）が存在するかを返す。
		 */
		public boolean hasVideoMarkup() {
			return videoMarkup;
		}

		/**
		 * 有効な media_id または article_id を持つオンデマンド動画プレイヤーが存在するかを返す。
		 */
		public boolean hasActivePlayer() {
			return activePlayer;
		}

		/**
		 * 記事内で検出・許可された Streaks メディア ID 一覧を返す。
		 */
		public List<String> getMediaIds() {
			return mediaIds;
		}

		/**
		 * 記事内で検出・許可された TBS NEWS DIG 記事 ID 一覧を返す。
		 */
		public List<String> getArticleIds() {
			return articleIds;
		}
	}

	/**
	 * {@link #process(String)} の前処理結果（置換済み HTML と検出結果）を保持する不変クラス。
	 */
	public static final class ProcessResult {
		private final String html;
		private final Detection detection;

		public ProcessResult(String html, Detection detection) {
			this.html = html == null ? "" : html;
			this.detection = detection == null ? Detection.NONE : detection;
		}

		public String getHtml() {
			return html;
		}

		public Detection getDetection() {
			return detection;
		}
	}

	/**
	 * 公式 embed HTML（/articles/embed/{id}）から抽出した動画メタデータ。
	 */
	public static final class EmbedMeta {
		private final String mediaId;
		private final String poster;

		public EmbedMeta(String mediaId, String poster) {
			this.mediaId = mediaId;
			this.poster = poster == null ? "" : poster;
		}

		public String getMediaId() {
			return mediaId;
		}

		public String getPoster() {
			return poster;
		}
	}

	/**
	 * 仮想エンドポイント種別。
	 */
	public enum EndpointKind {
		EMBED,
		PLAYBACK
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
	 * TBS NEWS DIG embed および Streaks Playback API への HTTP 通信抽象（自動リダイレクト禁止）。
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

	/**
	 * 許可ホスト（newsdig.tbs.co.jp / playback.api.streaks.jp）と公開 IP のみへ接続し、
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
				return new HttpResult(0, "", null, "invalid_url");
			}
			String upperMethod = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
			if (!"GET".equals(upperMethod)) {
				return new HttpResult(0, "", null, "invalid_method");
			}

			Request.Builder reqBuilder = new Request.Builder()
					.url(url)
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
			if (url == null || url.isEmpty() || CONTROL_SPACE_OR_BACKSLASH_PATTERN.matcher(url).find()) {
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
	 * 記事インスタンスごとに TBS NEWS DIG 動画の認可・許可 ID リスト・通信ライフサイクルを管理するセッション。
	 */
	public static final class Session {
		private final String sessionToken;
		private final Set<String> allowedArticleIds;
		private final Set<String> allowedMediaIds;
		private final Set<String> resolvedMediaIds =
				Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
		private final HttpTransport transport;
		private final AtomicBoolean closed = new AtomicBoolean(false);

		private Session(
				String sessionToken,
				Set<String> allowedArticleIds,
				Set<String> allowedMediaIds,
				HttpTransport transport) {
			this.sessionToken = sessionToken;
			this.allowedArticleIds = Collections.unmodifiableSet(new HashSet<>(allowedArticleIds));
			this.allowedMediaIds = Collections.unmodifiableSet(new HashSet<>(allowedMediaIds));
			this.transport = transport;
		}

		/**
		 * 記事検出結果から本番用セッションを生成する。
		 */
		public static Session create(Detection detection) {
			return createWithDeps(detection, new OkHttpTransport());
		}

		/**
		 * 単体テスト用にトランスポートを差し替えてセッションを生成する。
		 */
		public static Session createForTest(Detection detection, HttpTransport transport) {
			return createWithDeps(detection, transport);
		}

		private static Session createWithDeps(Detection detection, HttpTransport transport) {
			Set<String> articleIds = new LinkedHashSet<>();
			Set<String> mediaIds = new LinkedHashSet<>();
			if (detection != null) {
				articleIds.addAll(detection.getArticleIds());
				mediaIds.addAll(detection.getMediaIds());
			}
			return new Session(generateRandomHexToken(), articleIds, mediaIds, transport);
		}

		public String getSessionToken() {
			return sessionToken;
		}

		public boolean isClosed() {
			return closed.get();
		}

		/**
		 * ビュー破棄時にセッションを無効化し、解決済み ID キャッシュ破棄と進行中通信の全キャンセルを行う。
		 */
		public void close() {
			if (closed.compareAndSet(false, true)) {
				resolvedMediaIds.clear();
				transport.cancelAll();
			}
		}

		/**
		 * {@code /newsdig/embed} リクエストを処理し、既存保存記事の {@code article_id} から
		 * {@code media_id} および {@code poster} を解決して返す。
		 */
		public EndpointResponse handleEmbedRequest(String sessionParam, String articleIdParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}
			if (articleIdParam == null || CONTROL_CHAR_PATTERN.matcher(articleIdParam).find()) {
				return jsonError(400, "Bad Request", "invalid_params");
			}
			String articleId = articleIdParam.trim();
			if (!isValidArticleId(articleId) || !allowedArticleIds.contains(articleId)) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			// SSRF 防止のため検証済み articleId を用いた固定 URL プレフィックスのみへアクセスする
			String embedUrl = EMBED_BASE_URL + articleId;
			Map<String, String> headers = new HashMap<>();
			headers.put("Accept", "text/html,application/xhtml+xml");

			HttpResult res;
			try {
				res = transport.request("GET", embedUrl, headers, MAX_EMBED_HTML_BYTES);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "fetch_failed");
			}

			EndpointResponse httpErr = checkUpstreamResponse(res);
			if (httpErr != null) {
				return httpErr;
			}

			String html = new String(res.getBody(), StandardCharsets.UTF_8);
			EmbedMeta meta = extractEmbedMeta(html);
			if (meta == null) {
				return jsonError(502, "Bad Gateway", "media_not_found");
			}

			if (!closed.get() && resolvedMediaIds.size() < MAX_RESOLVED_MEDIA_IDS) {
				resolvedMediaIds.add(meta.getMediaId());
			}

			JsonObject obj = new JsonObject();
			obj.addProperty("ok", true);
			obj.addProperty("mediaId", meta.getMediaId());
			obj.addProperty("poster", meta.getPoster());
			return jsonResponse(200, "OK", obj);
		}

		/**
		 * {@code /newsdig/playback} リクエストを処理し、Streaks Playback API から
		 * {@code https://} 限定の HLS マニフェスト URL を解決して返す。
		 */
		public EndpointResponse handlePlaybackRequest(String sessionParam, String mediaIdParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}
			if (mediaIdParam == null || CONTROL_CHAR_PATTERN.matcher(mediaIdParam).find()) {
				return jsonError(400, "Bad Request", "invalid_params");
			}
			String mediaId = mediaIdParam.trim();
			if (!isValidMediaId(mediaId)
					|| (!allowedMediaIds.contains(mediaId) && !resolvedMediaIds.contains(mediaId))) {
				return jsonError(400, "Bad Request", "invalid_params");
			}

			String apiUrl = STREAKS_API_BASE_URL + mediaId;
			Map<String, String> headers = new HashMap<>();
			headers.put("Accept", "application/json");
			headers.put("X-Streaks-Api-Key", STREAKS_API_KEY);

			HttpResult res;
			try {
				res = transport.request("GET", apiUrl, headers, MAX_PLAYBACK_JSON_BYTES);
			} catch (IOException e) {
				return jsonError(502, "Bad Gateway", "fetch_failed");
			}

			EndpointResponse httpErr = checkUpstreamResponse(res);
			if (httpErr != null) {
				return httpErr;
			}

			if (parseJsonObject(res.getBody()) == null) {
				return jsonError(502, "Bad Gateway", "invalid_json");
			}
			String hlsUrl = extractHlsUrl(res.getBody());
			if (hlsUrl == null) {
				return jsonError(502, "Bad Gateway", "hls_source_missing");
			}

			JsonObject obj = new JsonObject();
			obj.addProperty("ok", true);
			obj.addProperty("hlsUrl", hlsUrl);
			return jsonResponse(200, "OK", obj);
		}

		private static EndpointResponse checkUpstreamResponse(HttpResult res) {
			if ("response_too_large".equals(res.getError())) {
				return jsonError(502, "Bad Gateway", "response_too_large");
			}
			int status = res.getStatusCode();
			if (status >= 300 && status < 400) {
				return jsonError(502, "Bad Gateway", "redirect_forbidden");
			}
			if (status == 404) {
				return jsonError(502, "Bad Gateway", "not_found");
			}
			if (status != 200 || res.getBody().length == 0) {
				return jsonError(502, "Bad Gateway", "fetch_failed");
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
	}

	private NewsdigVideoWebViewSupport() {
	}

	/**
	 * Streaks メディア ID（{@code data-mw-play-id} / {@code data-fm-newsdig-media-id}）の形式を検証する。
	 */
	public static boolean isValidMediaId(String id) {
		return id != null && MEDIA_ID_PATTERN.matcher(id).matches();
	}

	/**
	 * TBS NEWS DIG 記事 ID の形式を検証する。
	 */
	public static boolean isValidArticleId(String id) {
		return id != null && ARTICLE_ID_PATTERN.matcher(id).matches();
	}

	/**
	 * 公式 embed iframe の {@code src} URL から記事 ID を抽出する。対象外または不正な場合は {@code null}。
	 */
	public static String extractEmbedArticleId(String rawSrc) {
		if (rawSrc == null || CONTROL_CHAR_PATTERN.matcher(rawSrc).find()) {
			return null;
		}
		String trimmed = rawSrc.trim();
		Matcher m = EMBED_IFRAME_SRC_PATTERN.matcher(trimmed);
		if (!m.matches()) {
			return null;
		}
		String articleId = m.group(1);
		return isValidArticleId(articleId) ? articleId : null;
	}

	/**
	 * poster URL を検証・正規化する（相対パスは {@code https://newsdig.tbs.co.jp} 基準で絶対化し、危険スキームは拒否する）。
	 */
	public static String normalizePosterUrl(String raw) {
		if (raw == null) {
			return "";
		}
		String url = raw.trim();
		if (url.isEmpty() || CONTROL_SPACE_OR_BACKSLASH_PATTERN.matcher(url).find()) {
			return "";
		}
		String candidate;
		String lower = url.toLowerCase(Locale.ROOT);
		if (lower.startsWith("https://") || lower.startsWith("http://")) {
			candidate = url;
		} else if (url.startsWith("/") && !url.startsWith("//")) {
			candidate = "https://" + EMBED_HOST + url;
		} else {
			return "";
		}
		URI uri;
		try {
			uri = new URI(candidate);
		} catch (URISyntaxException e) {
			return "";
		}
		String scheme = uri.getScheme();
		String host = uri.getHost();
		if (scheme == null || host == null || uri.getRawUserInfo() != null) {
			return "";
		}
		if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
			return "";
		}
		return candidate;
	}

	/**
	 * 公式 embed HTML（{@code /articles/embed/{id}}）から {@code media_id} と {@code poster} URL を抽出する。
	 */
	public static EmbedMeta extractEmbedMeta(String html) {
		if (html == null || html.trim().isEmpty()) {
			return null;
		}
		Document doc = Jsoup.parse(html);
		Elements divs = doc.select("div.article-header-video[data-mw-play-id]");
		for (Element div : divs) {
			String mediaId = div.attr("data-mw-play-id").trim();
			if (!isValidMediaId(mediaId)) {
				continue;
			}
			String poster = extractPosterFromVideoDiv(div);
			return new EmbedMeta(mediaId, poster);
		}
		return null;
	}

	/**
	 * Streaks Playback API のレスポンス JSON から {@code https://} 限定の HLS マニフェスト URL を抽出する。
	 */
	public static String extractHlsUrl(byte[] jsonBytes) {
		JsonObject root = parseJsonObject(jsonBytes);
		if (root == null) {
			return null;
		}
		JsonElement sourcesEl = root.get("sources");
		if (sourcesEl == null || !sourcesEl.isJsonArray()) {
			return null;
		}
		JsonArray sources = sourcesEl.getAsJsonArray();
		for (JsonElement item : sources) {
			if (item == null || !item.isJsonObject()) {
				continue;
			}
			JsonObject source = item.getAsJsonObject();
			String src = getJsonString(source, "src").trim();
			if (!isValidHttpsMediaUrl(src)) {
				continue;
			}
			String type = getJsonString(source, "type").trim();
			if ("application/x-mpegurl".equalsIgnoreCase(type)
					|| src.toLowerCase(Locale.ROOT).contains(".m3u8")) {
				return src;
			}
		}
		return null;
	}

	/**
	 * 記事 HTML を走査し、TBS NEWS DIG 動画プレースホルダおよび既存 embed iframe を検出する。
	 */
	public static Detection detect(String articleHtml) {
		return inspectOrProcess(articleHtml, false).getDetection();
	}

	/**
	 * 記事 HTML を走査し、既存公式 embed {@code iframe}（単一子要素の {@code div.embed-responsive}
	 * ラッパー含む）を {@code .fm-newsdig-video} プレースホルダへ事前置換して描画時外部通信を防ぐ。
	 */
	public static ProcessResult process(String articleHtml) {
		return inspectOrProcess(articleHtml, true);
	}

	private static ProcessResult inspectOrProcess(String articleHtml, boolean rewriteLegacyIframes) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return new ProcessResult(articleHtml == null ? "" : articleHtml, Detection.NONE);
		}
		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-newsdig-") && !lower.contains("newsdig.tbs.co.jp/articles/embed/")) {
			return new ProcessResult(articleHtml, Detection.NONE);
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		if (rewriteLegacyIframes) {
			// <pre><code> 内の改行・インデントが自動整形で壊れるのを防ぐ
			doc.outputSettings().prettyPrint(false);
		}
		Element body = doc.body();

		Set<String> mediaIds = new LinkedHashSet<>();
		Set<String> articleIds = new LinkedHashSet<>();
		boolean hasMarkup = !body.select(
				".fm-newsdig-video, .fm-newsdig-poster, .fm-newsdig-play-badge")
				.isEmpty();

		for (Element container : body.select("div.fm-newsdig-video")) {
			hasMarkup = true;
			String mediaId = container.attr("data-fm-newsdig-media-id").trim();
			if (isValidMediaId(mediaId)) {
				mediaIds.add(mediaId);
			}
			String articleId = container.attr("data-fm-newsdig-article-id").trim();
			if (isValidArticleId(articleId)) {
				articleIds.add(articleId);
			}
		}

		boolean modified = false;
		Elements iframes = new Elements(body.select("iframe"));
		for (Element iframe : iframes) {
			String articleId = extractEmbedArticleId(iframe.attr("src"));
			if (articleId == null) {
				continue;
			}
			hasMarkup = true;
			articleIds.add(articleId);
			if (rewriteLegacyIframes && iframe.parent() != null) {
				Element target = findOuterEmbedTarget(iframe);
				if (target.parent() != null) {
					Element wrapper = doc.createElement("div");
					wrapper.addClass("fm-newsdig-video");
					wrapper.addClass("fm-newsdig-video--legacy");
					wrapper.attr("data-fm-newsdig-article-id", articleId);
					target.replaceWith(wrapper);
					modified = true;
				}
			}
		}

		boolean active = !mediaIds.isEmpty() || !articleIds.isEmpty();
		if (!hasMarkup && !active) {
			return new ProcessResult(articleHtml, Detection.NONE);
		}
		Detection detection = new Detection(
				hasMarkup,
				active,
				new ArrayList<>(mediaIds),
				new ArrayList<>(articleIds));
		return new ProcessResult(modified ? body.html() : articleHtml, detection);
	}

	private static Element findOuterEmbedTarget(Element iframe) {
		Element parent = iframe.parent();
		while (parent != null) {
			if ("div".equalsIgnoreCase(parent.tagName()) && parent.hasClass("embed-responsive")) {
				return isSingleElementContainer(parent) ? parent : iframe;
			}
			parent = parent.parent();
		}
		return iframe;
	}

	private static boolean isSingleElementContainer(Element container) {
		int elementCount = 0;
		for (Node child : container.childNodes()) {
			if (child instanceof Element) {
				elementCount++;
				if (elementCount > 1) {
					return false;
				}
			} else if (child instanceof TextNode) {
				if (!((TextNode) child).isBlank()) {
					return false;
				}
			}
		}
		return elementCount <= 1;
	}

	private static String extractPosterFromVideoDiv(Element div) {
		for (Element video : div.select("video[poster]")) {
			String poster = normalizePosterUrl(video.attr("poster"));
			if (!poster.isEmpty()) {
				return poster;
			}
		}
		return "";
	}

	private static boolean isValidHttpsMediaUrl(String url) {
		if (url == null || url.isEmpty() || CONTROL_SPACE_OR_BACKSLASH_PATTERN.matcher(url).find()) {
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
		return scheme != null
				&& "https".equalsIgnoreCase(scheme)
				&& host != null
				&& uri.getRawUserInfo() == null;
	}

	/**
	 * 許可された仮想アセット URL と完全一致する場合のみ APK 内アセットパスを返す。
	 */
	public static String resolveAssetPath(String url) {
		if (HLS_JS_URL.equals(url)) {
			return ASSET_HLS_JS;
		}
		if (RENDERER_JS_URL.equals(url)) {
			return ASSET_RENDERER_JS;
		}
		return null;
	}

	/**
	 * 仮想ホスト上の TBS NEWS DIG 動的エンドポイント（{@code /newsdig/embed}, {@code /newsdig/playback}）を解析する。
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
		if (EMBED_ENDPOINT_PATH.equals(path)) {
			kind = EndpointKind.EMBED;
		} else if (PLAYBACK_ENDPOINT_PATH.equals(path)) {
			kind = EndpointKind.PLAYBACK;
		} else {
			return null;
		}

		return new ParsedEndpointRequest(kind, parseRawQuery(uri.getRawQuery()));
	}

	/**
	 * WebView からのリクエストをインターセプトし、同梱スクリプト（hls.min.js / renderer）または
	 * 動的エンドポイントレスポンスを返す。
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
				Log.w(TAG, "Failed to load Newsdig asset: " + assetPath, e);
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
		if (endpoint.getKind() == EndpointKind.EMBED) {
			return session.handleEmbedRequest(sessionParam, params.get("article_id")).toWebResourceResponse();
		}
		return session.handlePlaybackRequest(sessionParam, params.get("media_id")).toWebResourceResponse();
	}

	/**
	 * TBS NEWS DIG 16:9 オンデマンド動画プレイヤー用の CSS スタイルを返す。
	 * 記事共通の img / video / リンク色スタイルとの競合を確実に上書きする。
	 */
	public static String getNewsdigCss() {
		return ".fm-newsdig-video { position: relative; width: 100%; max-width: 640px; "
				+ "max-width: min(100%, 640px); aspect-ratio: 16 / 9; margin: 0 0 12px; "
				+ "background: #000000; overflow: hidden; border-radius: 4px; "
				+ "box-sizing: border-box; text-align: initial; } "
				+ ".fm-newsdig-video img.fm-newsdig-poster { display: block !important; "
				+ "width: 100% !important; height: 100% !important; max-width: 100% !important; "
				+ "object-fit: cover !important; margin: 0 !important; } "
				+ ".fm-newsdig-video video.fm-newsdig-player { display: block !important; "
				+ "width: 100% !important; height: 100% !important; max-width: 100% !important; "
				+ "object-fit: contain !important; margin: 0 !important; background: #000000; } "
				+ ".fm-newsdig-video .fm-newsdig-play-trigger { position: absolute; inset: 0; "
				+ "width: 100%; height: 100%; display: flex; flex-direction: column; "
				+ "align-items: center; justify-content: center; gap: 10px; border: 0; padding: 0; "
				+ "background: rgba(0, 0, 0, 0.25); color: #ffffff; cursor: pointer; } "
				+ ".fm-newsdig-video .fm-newsdig-play-icon, .fm-newsdig-video .fm-newsdig-play-badge { "
				+ "position: relative; display: inline-flex; align-items: center; justify-content: center; "
				+ "width: 64px; height: 64px; border: 2px solid #ffffff; border-radius: 50%; "
				+ "background: rgba(0, 0, 0, 0.55); box-sizing: border-box; } "
				+ ".fm-newsdig-video .fm-newsdig-play-badge { position: absolute; top: 50%; left: 50%; "
				+ "transform: translate(-50%, -50%); pointer-events: none; } "
				+ ".fm-newsdig-video .fm-newsdig-play-icon::after, "
				+ ".fm-newsdig-video .fm-newsdig-play-badge::after { content: \"\"; display: block; "
				+ "width: 0; height: 0; margin-left: 5px; border-style: solid; "
				+ "border-width: 12px 0 12px 22px; "
				+ "border-color: transparent transparent transparent #ffffff; } "
				+ ".fm-newsdig-video .fm-newsdig-play-label { font-size: 13px; font-weight: 700; "
				+ "color: #ffffff; text-shadow: 0 1px 2px rgba(0, 0, 0, 0.7); } "
				+ ".fm-newsdig-video .fm-newsdig-status { position: absolute; inset: 0; margin: 0; "
				+ "display: flex; align-items: center; justify-content: center; padding: 16px; "
				+ "color: #ffffff; font-size: 14px; text-align: center; } "
				+ ".fm-newsdig-video .fm-newsdig-error { position: absolute; inset: 0; "
				+ "display: flex; flex-direction: column; align-items: center; justify-content: center; "
				+ "gap: 10px; padding: 16px; color: #ffffff; background: rgba(0, 0, 0, 0.85); "
				+ "text-align: center; box-sizing: border-box; } "
				+ ".fm-newsdig-video .fm-newsdig-error-message { margin: 0; font-size: 14px; color: #ffffff; } "
				+ ".fm-newsdig-video .fm-newsdig-retry { display: inline-block; padding: 6px 14px; "
				+ "border: 1px solid #ffffff; border-radius: 4px; background: transparent; "
				+ "color: #ffffff; font-size: 13px; cursor: pointer; } "
				+ ".fm-newsdig-video a.fm-newsdig-fallback-link, "
				+ ".fm-newsdig-video a.fm-newsdig-fallback-link:link, "
				+ ".fm-newsdig-video a.fm-newsdig-fallback-link:visited { font-size: 13px; "
				+ "color: #9ecbff; text-decoration: underline; }";
	}

	/**
	 * TBS NEWS DIG 動画レンダラーを読み込む script タグを返す。
	 *
	 * @param sessionToken セッション識別トークン
	 * @return defer 属性付き script タグ文字列（トークン不正時は空文字列）
	 */
	public static String buildScriptTag(String sessionToken) {
		if (sessionToken == null || !SESSION_TOKEN_PATTERN.matcher(sessionToken).matches()) {
			return "";
		}
		return "<script src=\"" + RENDERER_JS_URL
				+ "\" data-newsdig-session=\"" + sessionToken + "\" defer></script>";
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

	private static String getJsonString(JsonObject obj, String key) {
		JsonElement el = obj.get(key);
		if (el == null || !el.isJsonPrimitive()) {
			return "";
		}
		JsonPrimitive prim = el.getAsJsonPrimitive();
		return prim.isString() ? prim.getAsString() : "";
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
