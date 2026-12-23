package org.fox.ttrss.util;

import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import com.google.gson.Gson;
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
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 記事表示用 WebView に対して Referer 必須ホスト（例: {@code storage.mantan-web.jp}）の画像を
 * JavaScript 設定 OFF のまま安全に中継表示するための補助クラス。
 *
 * <p>HTML 前処理で対象画像 URL（新規マーク済み {@code data-fm-referer-proxy-src} および
 * 既存記事の {@code src} / カンマ入り {@code srcset}）を抽出し、記事ごとの短期トークン付き仮想ホスト URL へ置換する。
 * 実際の画像取得は {@code shouldInterceptRequest()} 経由で固定 {@code Referer} を付与した OkHttp 通信として行う。
 */
public final class RefererImageProxyWebViewSupport {

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String IMAGE_ENDPOINT_PATH = "/referer-proxy/image";
	public static final String IMAGE_ENDPOINT_URL =
			"https://" + ASSET_HOST + IMAGE_ENDPOINT_PATH;

	/** サーバー側で付与される Referer 必須画像 URL 保持属性名 */
	public static final String PROXY_SRC_ATTR = "data-fm-referer-proxy-src";

	/** 取り込み時に 403 先行リクエストを防ぐための透明 1x1 GIF プレースホルダー */
	public static final String PLACEHOLDER_DATA_URI =
			"data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7";

	public static final int MAX_URL_LENGTH = 2048;
	public static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
	public static final int HTTP_TIMEOUT_SECONDS = 15;
	public static final long IMAGE_TOKEN_TTL_MILLIS = 1500_000L;

	private static final int MAX_STORED_TOKENS = 2000;
	private static final String DEFAULT_USER_AGENT =
			"Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
	private static final String IMAGE_ACCEPT_HEADER =
			"image/avif,image/webp,image/apng,image/*,*/*;q=0.8";

	/** 許可ホスト完全一致と送信する固定 Referer の対応表 */
	public static final Map<String, String> REFERER_PROXY_RULES;

	/** 中継を許可する画像 MIME タイプ（XSS 対策として SVG は除外） */
	public static final Set<String> ALLOWED_IMAGE_MIMES = Collections.unmodifiableSet(
			new HashSet<>(Arrays.asList(
					"image/jpeg",
					"image/png",
					"image/webp",
					"image/gif",
					"image/avif")));

	static {
		Map<String, String> rules = new LinkedHashMap<>();
		rules.put("storage.mantan-web.jp", "https://mantan-web.jp/");
		REFERER_PROXY_RULES = Collections.unmodifiableMap(rules);
	}

	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern CONTROL_BACKSLASH_FRAGMENT_SPACE_PATTERN =
			Pattern.compile("[\\x00-\\x1f\\x7f\\\\#\\s]");
	private static final Pattern TOKEN_HEX_PATTERN = Pattern.compile("^[0-9a-f]{32}$");

	private static final Gson GSON = new Gson();
	private static final SecureRandom SECURE_RANDOM = new SecureRandom();

	/**
	 * HTML 前処理（{@link #process(String)}）の結果を保持する不変クラス。
	 */
	public static final class ProcessResult {
		private final String html;
		private final String sessionToken;
		private final Map<String, String> tokenToUrl;

		public ProcessResult(String html, String sessionToken, Map<String, String> tokenToUrl) {
			this.html = html == null ? "" : html;
			this.sessionToken = sessionToken == null ? "" : sessionToken;
			this.tokenToUrl = tokenToUrl == null
					? Collections.<String, String>emptyMap()
					: Collections.unmodifiableMap(new LinkedHashMap<>(tokenToUrl));
		}

		public String getHtml() {
			return html;
		}

		public boolean hasProxiedImages() {
			return !tokenToUrl.isEmpty() && !sessionToken.isEmpty();
		}

		public String getSessionToken() {
			return sessionToken;
		}

		public Map<String, String> getTokenToUrl() {
			return tokenToUrl;
		}
	}

	/**
	 * 仮想エンドポイントリクエストの解析結果。
	 */
	public static final class ParsedEndpointRequest {
		private final Map<String, String> queryParams;

		public ParsedEndpointRequest(Map<String, String> queryParams) {
			this.queryParams = queryParams == null
					? Collections.<String, String>emptyMap()
					: Collections.unmodifiableMap(new HashMap<>(queryParams));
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
	 * 許可ホストへの HTTP 通信抽象（自動リダイレクト禁止）。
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
			this.headers = headers == null
					? Collections.<String, String>emptyMap()
					: Collections.unmodifiableMap(new HashMap<>(headers));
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
		final long expiresAtMillis;

		ImageTokenEntry(String imageUrl, long expiresAtMillis) {
			this.imageUrl = imageUrl;
			this.expiresAtMillis = expiresAtMillis;
		}
	}

	/**
	 * 許可ホスト完全一致と公開 IP のみへ接続し、自動リダイレクトを完全に禁止する OkHttp 実装。
	 */
	private static final class OkHttpTransport implements HttpTransport {
		private static final Dns SAFE_PUBLIC_DNS = new Dns() {
			@Override
			public java.util.List<InetAddress> lookup(String hostname) throws UnknownHostException {
				String lower = hostname == null ? "" : hostname.toLowerCase(Locale.ROOT);
				if (!REFERER_PROXY_RULES.containsKey(lower)) {
					throw new UnknownHostException("Blocked non-allowlisted host: " + hostname);
				}
				java.util.List<InetAddress> addresses = Dns.SYSTEM.lookup(hostname);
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

		private final Set<Call> activeCalls =
				Collections.newSetFromMap(new ConcurrentHashMap<Call, Boolean>());

		@Override
		public HttpResult request(String method, String url, Map<String, String> headers, int maxBytes)
				throws IOException {
			String normalizedUrl = normalizeRefererProxyUrl(url);
			if (normalizedUrl == null) {
				return new HttpResult(0, "", null, "invalid_url");
			}
			String upperMethod = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
			if (!"GET".equals(upperMethod)) {
				return new HttpResult(0, "", null, "invalid_method");
			}

			Request.Builder reqBuilder = new Request.Builder()
					.url(normalizedUrl)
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
	 * 記事インスタンスごとに短期画像トークンと HTTP 通信ライフサイクルを管理するセッション。
	 */
	public static final class Session {
		private final String sessionToken;
		private final HttpTransport transport;
		private final LongSupplier clockMillis;
		private final ConcurrentHashMap<String, ImageTokenEntry> imageTokens = new ConcurrentHashMap<>();
		private final ConcurrentHashMap<String, String> urlToToken = new ConcurrentHashMap<>();
		private final AtomicBoolean closed = new AtomicBoolean(false);

		private Session(
				String sessionToken,
				Map<String, String> initialTokenToUrl,
				HttpTransport transport,
				LongSupplier clockMillis) {
			this.sessionToken = sessionToken;
			this.transport = transport;
			this.clockMillis = clockMillis;
			if (initialTokenToUrl != null && !initialTokenToUrl.isEmpty()) {
				long expiresAt = clockMillis.getAsLong() + IMAGE_TOKEN_TTL_MILLIS;
				for (Map.Entry<String, String> entry : initialTokenToUrl.entrySet()) {
					String token = entry.getKey();
					String normalized = normalizeRefererProxyUrl(entry.getValue());
					if (token != null && TOKEN_HEX_PATTERN.matcher(token).matches() && normalized != null) {
						if (imageTokens.size() >= MAX_STORED_TOKENS) {
							break;
						}
						imageTokens.put(token, new ImageTokenEntry(normalized, expiresAt));
						urlToToken.putIfAbsent(normalized, token);
					}
				}
			}
		}

		/**
		 * HTML 前処理結果から本番用セッションを生成する。
		 */
		public static Session create(ProcessResult result) {
			if (result == null || !result.hasProxiedImages()) {
				return createEmpty();
			}
			return new Session(
					result.getSessionToken(),
					result.getTokenToUrl(),
					new OkHttpTransport(),
					System::currentTimeMillis);
		}

		/**
		 * 添付画像（attachments）の追加登録向け空セッションを生成する。
		 */
		public static Session createEmpty() {
			return new Session(
					generateRandomHexToken(),
					Collections.<String, String>emptyMap(),
					new OkHttpTransport(),
					System::currentTimeMillis);
		}

		/**
		 * 単体テスト用にトランスポートと時刻供給を差し替えてセッションを生成する。
		 */
		public static Session createForTest(
				ProcessResult result,
				HttpTransport transport,
				LongSupplier clockMillis) {
			String token = (result != null && TOKEN_HEX_PATTERN.matcher(result.getSessionToken()).matches())
					? result.getSessionToken()
					: generateRandomHexToken();
			Map<String, String> initialMap = result == null
					? Collections.<String, String>emptyMap()
					: result.getTokenToUrl();
			return new Session(
					token,
					initialMap,
					transport,
					clockMillis == null ? System::currentTimeMillis : clockMillis);
		}

		public String getSessionToken() {
			return sessionToken;
		}

		public boolean isClosed() {
			return closed.get();
		}

		/**
		 * 許可対象 URL をセッションへ登録し、仮想ホスト URL を返す（同一 URL は既存トークンを再利用）。
		 * 登録不可（非許可 URL・クローズ済み・上限超過）の場合は {@code null} を返す。
		 */
		public String registerImageUrl(String url) {
			if (closed.get()) {
				return null;
			}
			String normalized = normalizeRefererProxyUrl(url);
			if (normalized == null) {
				return null;
			}

			String existingToken = urlToToken.get(normalized);
			if (existingToken != null) {
				ImageTokenEntry existingEntry = imageTokens.get(existingToken);
				if (existingEntry != null && clockMillis.getAsLong() <= existingEntry.expiresAtMillis) {
					return buildProxyImageUrl(sessionToken, existingToken);
				}
				urlToToken.remove(normalized, existingToken);
				imageTokens.remove(existingToken, existingEntry);
			}

			if (imageTokens.size() >= MAX_STORED_TOKENS) {
				return null;
			}

			String newToken = generateRandomHexToken();
			String racedToken = urlToToken.putIfAbsent(normalized, newToken);
			String chosenToken = racedToken != null ? racedToken : newToken;
			if (racedToken == null) {
				long expiresAt = clockMillis.getAsLong() + IMAGE_TOKEN_TTL_MILLIS;
				imageTokens.put(newToken, new ImageTokenEntry(normalized, expiresAt));
			}
			return buildProxyImageUrl(sessionToken, chosenToken);
		}

		/**
		 * セッション・トークンを検証し、有効な場合は元の正規化画像 URL を返す（長押しメニュー逆引き用）。
		 */
		public String resolveOriginalUrl(String sessionParam, String tokenParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return null;
			}
			if (tokenParam == null || !TOKEN_HEX_PATTERN.matcher(tokenParam).matches()) {
				return null;
			}
			ImageTokenEntry entry = imageTokens.get(tokenParam);
			if (entry == null) {
				return null;
			}
			if (clockMillis.getAsLong() > entry.expiresAtMillis) {
				imageTokens.remove(tokenParam, entry);
				urlToToken.remove(entry.imageUrl, tokenParam);
				return null;
			}
			return entry.imageUrl;
		}

		/**
		 * ビュー破棄時にセッションを無効化し、インメモリトークン破棄と進行中通信の全キャンセルを行う。
		 */
		public void close() {
			if (closed.compareAndSet(false, true)) {
				imageTokens.clear();
				urlToToken.clear();
				transport.cancelAll();
			}
		}

		/**
		 * {@code /referer-proxy/image} リクエストを処理し、固定 {@code Referer} を付与して画像を取得する。
		 */
		public EndpointResponse handleImageRequest(String sessionParam, String tokenParam) {
			if (!isAuthorizedSession(sessionParam)) {
				return jsonError(403, "Forbidden", "unauthorized");
			}
			if (tokenParam == null || !TOKEN_HEX_PATTERN.matcher(tokenParam).matches()) {
				return jsonError(403, "Forbidden", "invalid_token");
			}

			ImageTokenEntry entry = imageTokens.get(tokenParam);
			if (entry == null) {
				return jsonError(403, "Forbidden", "invalid_token");
			}
			if (clockMillis.getAsLong() > entry.expiresAtMillis) {
				imageTokens.remove(tokenParam, entry);
				urlToToken.remove(entry.imageUrl, tokenParam);
				return jsonError(403, "Forbidden", "invalid_token");
			}

			String normalizedUrl = normalizeRefererProxyUrl(entry.imageUrl);
			String referer = normalizedUrl != null ? getRefererForUrl(normalizedUrl) : null;
			if (normalizedUrl == null || referer == null) {
				return jsonError(502, "Bad Gateway", "invalid_url");
			}

			Map<String, String> headers = new LinkedHashMap<>();
			headers.put("Accept", IMAGE_ACCEPT_HEADER);
			headers.put("Referer", referer);

			HttpResult res;
			try {
				res = transport.request("GET", normalizedUrl, headers, MAX_IMAGE_BYTES);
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

			String contentTypeMime = normalizeContentTypeMime(res.getContentType());
			if (!ALLOWED_IMAGE_MIMES.contains(contentTypeMime)) {
				return jsonError(502, "Bad Gateway", "invalid_mime");
			}

			String detectedMime = detectImageMimeFromMagicBytes(res.getBody());
			if (detectedMime == null) {
				return jsonError(502, "Bad Gateway", "invalid_image_magic");
			}

			Map<String, String> respHeaders = new HashMap<>();
			respHeaders.put("Cache-Control", "no-store");
			respHeaders.put("X-Content-Type-Options", "nosniff");
			return new EndpointResponse(200, "OK", detectedMime, null, respHeaders, res.getBody());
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

	private RefererImageProxyWebViewSupport() {
	}

	/**
	 * Referer 付き中継の対象 URL を検証・正規化する。
	 * 不正な URL や非許可ホストの場合は {@code null} を返す。
	 */
	public static String normalizeRefererProxyUrl(String url) {
		if (url == null || url.isEmpty()) {
			return null;
		}
		String trimmed = trimAsciiSpaces(url);
		if (trimmed.isEmpty() || trimmed.length() > MAX_URL_LENGTH) {
			return null;
		}
		if (CONTROL_BACKSLASH_FRAGMENT_SPACE_PATTERN.matcher(trimmed).find()) {
			return null;
		}

		if (trimmed.startsWith("//")) {
			trimmed = "https:" + trimmed;
		} else if (trimmed.regionMatches(true, 0, "http://", 0, 7)) {
			trimmed = "https://" + trimmed.substring(7);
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
		if (uri.getRawUserInfo() != null || uri.getPort() != -1 || uri.getRawFragment() != null) {
			return null;
		}

		String host = uri.getHost();
		String rawAuthority = uri.getRawAuthority();
		if (host == null || host.isEmpty() || rawAuthority == null || !rawAuthority.equalsIgnoreCase(host)) {
			return null;
		}

		String lowerHost = host.toLowerCase(Locale.ROOT);
		if (!REFERER_PROXY_RULES.containsKey(lowerHost)) {
			return null;
		}

		String rawPath = uri.getRawPath();
		if (rawPath == null || rawPath.isEmpty() || !rawPath.startsWith("/")) {
			return null;
		}

		// 生セグメントと厳格デコード後セグメントの両方でパストラバーサル等を拒否する
		String[] segments = rawPath.split("/", -1);
		for (String seg : segments) {
			if ("..".equals(seg)) {
				return null;
			}
			String decoded = strictUrlDecodeUtf8(seg);
			if (decoded == null
					|| "..".equals(decoded)
					|| decoded.indexOf('/') >= 0
					|| decoded.indexOf('\\') >= 0
					|| CONTROL_CHAR_PATTERN.matcher(decoded).find()) {
				return null;
			}
		}

		String normalized = "https://" + lowerHost + rawPath;
		String rawQuery = uri.getRawQuery();
		if (rawQuery != null && !rawQuery.isEmpty()) {
			normalized += "?" + rawQuery;
		}
		return normalized;
	}

	/**
	 * 許可対象 URL に対する固定 {@code Referer} を返す。非許可 URL の場合は {@code null}。
	 */
	public static String getRefererForUrl(String url) {
		String normalized = normalizeRefererProxyUrl(url);
		if (normalized == null) {
			return null;
		}
		try {
			String host = new URI(normalized).getHost();
			if (host == null) {
				return null;
			}
			return REFERER_PROXY_RULES.get(host.toLowerCase(Locale.ROOT));
		} catch (URISyntaxException e) {
			return null;
		}
	}

	/**
	 * URL が Referer 付き中継の許可対象かを返す。
	 */
	public static boolean isAllowedRefererProxyUrl(String url) {
		return normalizeRefererProxyUrl(url) != null;
	}

	/**
	 * WHATWG の srcset 規則に沿って解析し、最初に許可対象となった画像 URL を返す。
	 * URL 内にカンマを含む形式（{@code w=680,f=webp:auto,q=90} 等）を壊さないため単純なカンマ分割は使わない。
	 */
	public static String extractFirstAllowedSrcsetUrl(String srcset) {
		if (srcset == null || srcset.isEmpty()) {
			return null;
		}
		int len = srcset.length();
		int i = 0;
		while (i < len) {
			// 候補間の空白と区切りカンマを読み飛ばす
			while (i < len && (isSrcsetWhitespace(srcset.charAt(i)) || srcset.charAt(i) == ',')) {
				i++;
			}
			if (i >= len) {
				break;
			}
			// URL は空白まで。途中のカンマは URL の一部として保持する
			int start = i;
			while (i < len && !isSrcsetWhitespace(srcset.charAt(i))) {
				i++;
			}
			String url = srcset.substring(start, i);
			if (url.endsWith(",")) {
				// URL 末尾のカンマは記述子なし候補の区切り
				int end = url.length();
				while (end > 0 && url.charAt(end - 1) == ',') {
					end--;
				}
				url = url.substring(0, end);
			} else {
				// 記述子を次の候補区切りカンマまで読み飛ばす
				while (i < len && srcset.charAt(i) != ',') {
					i++;
				}
				if (i < len) {
					i++;
				}
			}
			String normalized = normalizeRefererProxyUrl(url);
			if (normalized != null) {
				return normalized;
			}
		}
		return null;
	}

	/**
	 * {@code <img>} 要素から Referer 付き中継対象の優先 URL を抽出する。
	 * {@code data-fm-referer-proxy-src} → {@code src} → {@code srcset} の順に確認する。
	 */
	public static String extractPreferredImageUrl(Element img) {
		if (img == null) {
			return null;
		}
		if (img.hasAttr(PROXY_SRC_ATTR)) {
			String fromAttr = normalizeRefererProxyUrl(img.attr(PROXY_SRC_ATTR));
			if (fromAttr != null) {
				return fromAttr;
			}
		}
		if (img.hasAttr("src")) {
			String fromSrc = normalizeRefererProxyUrl(img.attr("src"));
			if (fromSrc != null) {
				return fromSrc;
			}
		}
		if (img.hasAttr("srcset")) {
			return extractFirstAllowedSrcsetUrl(img.attr("srcset"));
		}
		return null;
	}

	/**
	 * 記事 HTML を前処理し、Referer 必須画像を仮想ホスト URL へ置換してトークンマップを構築する。
	 * 対象キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする。
	 */
	public static ProcessResult process(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return new ProcessResult("", "", Collections.<String, String>emptyMap());
		}

		if (!mayContainRefererProxyImage(articleHtml)) {
			return new ProcessResult(articleHtml, "", Collections.<String, String>emptyMap());
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		// <pre><code> 内の改行・インデントが自動整形で壊れるのを防ぐ
		doc.outputSettings().prettyPrint(false);
		Element body = doc.body();

		String sessionToken = generateRandomHexToken();
		Map<String, String> tokenToUrl = new LinkedHashMap<>();
		Map<String, String> urlToToken = new HashMap<>();
		boolean modified = false;

		for (Element img : body.select("img[" + PROXY_SRC_ATTR + "], img[src], img[srcset]")) {
			String targetUrl = extractPreferredImageUrl(img);
			if (targetUrl == null) {
				continue;
			}
			String imageToken = urlToToken.get(targetUrl);
			if (imageToken == null) {
				if (tokenToUrl.size() >= MAX_STORED_TOKENS) {
					continue;
				}
				imageToken = generateRandomHexToken();
				urlToToken.put(targetUrl, imageToken);
				tokenToUrl.put(imageToken, targetUrl);
			}
			img.attr(PROXY_SRC_ATTR, targetUrl);
			img.attr("src", buildProxyImageUrl(sessionToken, imageToken));
			if (img.hasAttr("srcset")) {
				img.removeAttr("srcset");
			}
			modified = true;
		}

		if (!modified) {
			return new ProcessResult(articleHtml, "", Collections.<String, String>emptyMap());
		}
		return new ProcessResult(body.html(), sessionToken, tokenToUrl);
	}

	/**
	 * 画像バイナリ先頭のマジックバイトから MIME タイプを判定する（JPEG / PNG / WebP / GIF / AVIF）。
	 * 非画像または未対応形式（SVG / HTML / MP4 等）の場合は {@code null} を返す。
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
		if (isAvifMagicBytes(body)) {
			return "image/avif";
		}
		return null;
	}

	/**
	 * 仮想ホスト上の Referer 付き画像中継エンドポイント URL を解析する。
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
		String host = uri.getHost();
		if (host == null || !ASSET_HOST.equalsIgnoreCase(host)) {
			return null;
		}
		if (!IMAGE_ENDPOINT_PATH.equals(uri.getPath())) {
			return null;
		}
		return new ParsedEndpointRequest(parseRawQuery(uri.getRawQuery()));
	}

	/**
	 * WebView からのリクエストをインターセプトし、許可対象画像レスポンスを返す。
	 *
	 * @param session 現在の記事用セッション（未設定時は {@code null}）
	 * @param request WebView リクエスト
	 * @return 中継レスポンス。対象パス以外の場合は {@code null}
	 */
	public static WebResourceResponse interceptRequest(Session session, WebResourceRequest request) {
		if (request == null || request.getUrl() == null) {
			return null;
		}
		ParsedEndpointRequest endpoint = parseEndpointRequest(request.getUrl().toString());
		if (endpoint == null) {
			return null;
		}
		if (!"GET".equalsIgnoreCase(request.getMethod())) {
			return jsonError(405, "Method Not Allowed", "method_not_allowed").toWebResourceResponse();
		}
		if (session == null) {
			return jsonError(403, "Forbidden", "unauthorized").toWebResourceResponse();
		}
		Map<String, String> params = endpoint.getQueryParams();
		return session.handleImageRequest(params.get("session"), params.get("token"))
				.toWebResourceResponse();
	}

	/**
	 * 長押しメニュー等向けに仮想ホスト URL を元の画像 URL へ逆引きする。
	 * 非対象 URL または逆引き不可の場合は入力文字列をそのまま返す。
	 */
	public static String resolveOriginalUrl(Session session, String url) {
		if (session == null || url == null) {
			return url;
		}
		ParsedEndpointRequest endpoint = parseEndpointRequest(url);
		if (endpoint == null) {
			return url;
		}
		Map<String, String> params = endpoint.getQueryParams();
		String original = session.resolveOriginalUrl(params.get("session"), params.get("token"));
		return original != null ? original : url;
	}

	/**
	 * Glide 用 OkHttpClient に組み込む NetworkInterceptor を生成する。
	 * 各ホップで許可ホスト完全一致を評価し、{@code Referer} 未設定時のみ固定 {@code Referer} を付与する。
	 */
	public static Interceptor createGlideRefererNetworkInterceptor() {
		return chain -> {
			Request request = chain.request();
			if (request.header("Referer") == null) {
				String referer = getRefererForUrl(request.url().toString());
				if (referer != null) {
					request = request.newBuilder()
							.header("Referer", referer)
							.build();
				}
			}
			return chain.proceed(request);
		};
	}

	private static boolean mayContainRefererProxyImage(String articleHtml) {
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (lower.contains(PROXY_SRC_ATTR)) {
			return true;
		}
		for (String host : REFERER_PROXY_RULES.keySet()) {
			if (lower.contains(host)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isAvifMagicBytes(byte[] body) {
		int len = body.length;
		if (len < 12) {
			return false;
		}
		if (body[4] != 'f' || body[5] != 't' || body[6] != 'y' || body[7] != 'p') {
			return false;
		}
		if (isAvifBrand(body, 8)) {
			return true;
		}
		long boxSize = ((body[0] & 0xFFL) << 24)
				| ((body[1] & 0xFFL) << 16)
				| ((body[2] & 0xFFL) << 8)
				| (body[3] & 0xFFL);
		int limit;
		if (boxSize == 0L) {
			limit = Math.min(len, 512);
		} else if (boxSize < 16L) {
			return false;
		} else {
			limit = Math.min(len, (int) Math.min(boxSize, 512L));
		}
		for (int offset = 16; offset + 4 <= limit; offset += 4) {
			if (isAvifBrand(body, offset)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isAvifBrand(byte[] body, int offset) {
		return body[offset] == 'a'
				&& body[offset + 1] == 'v'
				&& body[offset + 2] == 'i'
				&& (body[offset + 3] == 'f' || body[offset + 3] == 's');
	}

	private static String normalizeContentTypeMime(String rawContentType) {
		if (rawContentType == null || rawContentType.isEmpty()) {
			return "";
		}
		int semi = rawContentType.indexOf(';');
		String mime = semi >= 0 ? rawContentType.substring(0, semi) : rawContentType;
		return trimAsciiSpaces(mime).toLowerCase(Locale.ROOT);
	}

	private static boolean isSrcsetWhitespace(char ch) {
		return ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\f';
	}

	private static String buildProxyImageUrl(String sessionToken, String imageToken) {
		return IMAGE_ENDPOINT_URL + "?session=" + sessionToken + "&token=" + imageToken;
	}

	private static EndpointResponse jsonError(int statusCode, String reason, String errorCode) {
		JsonObject obj = new JsonObject();
		obj.addProperty("ok", false);
		obj.addProperty("error", errorCode);
		byte[] bytes = GSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
		Map<String, String> headers = new HashMap<>();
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
				String key = urlDecodeUtf8(rawKey, true);
				String val = urlDecodeUtf8(rawVal, true);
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

	private static String strictUrlDecodeUtf8(String value) {
		return urlDecodeUtf8(value, false);
	}

	private static String urlDecodeUtf8(String value, boolean plusAsSpace) {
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
