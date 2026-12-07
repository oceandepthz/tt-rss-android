package org.fox.ttrss.util;

import android.content.Context;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 記事表示用 WebView に対して Zenn 記事内の GitHub コード埋め込み（.fm-zenn-github）の検出・
 * 旧 iframe 救済・専用 CSS・横スクロール抑止スクリプト配信を提供する補助クラス。
 */
public final class ZennGitHubWebViewSupport {
	private static final String TAG = ZennGitHubWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String SCROLL_JS_URL =
			"https://" + ASSET_HOST + "/assets/zenn/zenn-github-scroll.js";

	private static final String ASSET_SCROLL_JS = "zenn/zenn-github-scroll.js";
	private static final String FALLBACK_LINK_TEXT = "GitHubでファイルを確認する";

	private static final Pattern GITHUB_BLOB_URL_PATTERN = Pattern.compile(
			"^https://github\\.com/([a-zA-Z0-9-]{1,39})/([a-zA-Z0-9._-]{1,100})/blob/([^/?#]+(?:/[^/?#]+)+)(?:\\?[^#]*)?(?:#L(\\d+)(?:C\\d+)?(?:-L(\\d+)(?:C\\d+)?)?)?$");
	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");

	/**
	 * Zenn GitHub 埋め込み前処理の結果を保持する不変クラス。
	 */
	public static final class Result {
		private final String html;
		private final boolean hasZennGitHub;
		private final boolean hasScrollableCode;

		/**
		 * 前処理結果を生成する。
		 *
		 * @param html 前処理後の記事 HTML
		 * @param hasZennGitHub .fm-zenn-github ブロックが存在する場合 true
		 * @param hasScrollableCode 横スクロール可能なコードブロック（.fm-zenn-github-pre）が存在する場合 true
		 */
		public Result(String html, boolean hasZennGitHub, boolean hasScrollableCode) {
			this.html = html;
			this.hasZennGitHub = hasZennGitHub;
			this.hasScrollableCode = hasScrollableCode;
		}

		/**
		 * 前処理後の記事 HTML を返す。
		 */
		public String getHtml() {
			return html;
		}

		/**
		 * .fm-zenn-github ブロックが存在するかを返す。
		 */
		public boolean hasZennGitHub() {
			return hasZennGitHub;
		}

		/**
		 * 横スクロール可能なコードブロック（.fm-zenn-github-pre）が存在するかを返す。
		 */
		public boolean hasScrollableCode() {
			return hasScrollableCode;
		}
	}

	private static final class GitHubBlobInfo {
		private final String url;
		private final String displayTitle;

		private GitHubBlobInfo(String url, String displayTitle) {
			this.url = url;
			this.displayTitle = displayTitle;
		}
	}

	private ZennGitHubWebViewSupport() {
	}

	/**
	 * 記事 HTML を走査し、未変換の旧 Zenn GitHub 埋め込み iframe をフォールバックカードへ置換しつつ、
	 * .fm-zenn-github およびコード領域の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 前処理結果
	 */
	public static Result process(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return new Result(articleHtml == null ? "" : articleHtml, false, false);
		}

		// 関連キーワードが含まれない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		boolean maybeConverted = lower.contains("fm-zenn-github");
		boolean maybeLegacyIframe = lower.contains("embed.zenn.studio");
		if (!maybeConverted && !maybeLegacyIframe) {
			return new Result(articleHtml, false, false);
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		// <pre><code> 内の改行・インデントが自動整形で壊れるのを防ぐ
		doc.outputSettings().prettyPrint(false);
		Element body = doc.body();

		boolean modified = maybeLegacyIframe && convertLegacyGitHubIframes(body);
		boolean hasZennGitHub = !body.select(".fm-zenn-github").isEmpty();
		boolean hasScrollableCode = !body.select(".fm-zenn-github-pre").isEmpty();

		return new Result(modified ? body.html() : articleHtml, hasZennGitHub, hasScrollableCode);
	}

	/**
	 * 旧 Zenn GitHub 埋め込み iframe（embed.zenn.studio/github）をフォールバックリンクカードへ変換する。
	 */
	private static boolean convertLegacyGitHubIframes(Element body) {
		List<Element> iframes = new ArrayList<>(
				body.select("iframe[id^=zenn-embedded__], iframe[src*=embed.zenn.studio/]"));
		boolean modified = false;

		for (Element iframe : iframes) {
			if (iframe.parent() == null) {
				continue;
			}
			String src = iframe.attr("src").trim();
			if (!isZennGitHubSrc(src)) {
				continue;
			}

			String url = rawUrlDecode(iframe.attr("data-content")).trim();
			GitHubBlobInfo info = parseGitHubBlobUrl(url);
			if (info == null) {
				continue;
			}

			Element target = resolveEmbedTarget(iframe);
			if (target.parent() == null) {
				continue;
			}
			target.replaceWith(createFallbackNode(info.url, info.displayTitle));
			modified = true;
		}

		return modified;
	}

	private static boolean isZennGitHubSrc(String src) {
		if (src.isEmpty()) {
			return false;
		}
		try {
			URI uri = new URI(src);
			String scheme = uri.getScheme();
			return ("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
					&& "embed.zenn.studio".equalsIgnoreCase(uri.getHost())
					&& "/github".equals(uri.getPath());
		} catch (URISyntaxException e) {
			return false;
		}
	}

	private static GitHubBlobInfo parseGitHubBlobUrl(String url) {
		if (url.isEmpty()) {
			return null;
		}
		Matcher matcher = GITHUB_BLOB_URL_PATTERN.matcher(url);
		if (!matcher.matches()) {
			return null;
		}

		String owner = matcher.group(1);
		String repo = matcher.group(2);
		String refAndPath = matcher.group(3);
		if (owner == null || repo == null || refAndPath == null) {
			return null;
		}

		String[] segments = refAndPath.split("/", -1);
		if (segments.length < 2) {
			return null;
		}

		for (String seg : segments) {
			if (seg.isEmpty() || seg.indexOf('\\') >= 0) {
				return null;
			}
			String decoded = rawUrlDecode(seg);
			if (decoded.isEmpty()
					|| ".".equals(decoded)
					|| "..".equals(decoded)
					|| decoded.indexOf('/') >= 0
					|| decoded.indexOf('\\') >= 0
					|| CONTROL_CHAR_PATTERN.matcher(decoded).find()) {
				return null;
			}
		}

		StringBuilder pathBuilder = new StringBuilder();
		for (int i = 1; i < segments.length; i++) {
			if (i > 1) {
				pathBuilder.append('/');
			}
			pathBuilder.append(rawUrlDecode(segments[i]));
		}

		String displayTitle = owner + "/" + repo + "/" + pathBuilder;
		return new GitHubBlobInfo(url, displayTitle);
	}

	private static Element resolveEmbedTarget(Element iframe) {
		Element target = iframe;
		Element parent = target.parent();
		if (parent != null
				&& "div".equalsIgnoreCase(parent.tagName())
				&& parent.hasClass("embed-responsive")
				&& isSoleMeaningfulChild(parent, target)) {
			target = parent;
			parent = target.parent();
		}
		if (parent != null
				&& "span".equalsIgnoreCase(parent.tagName())
				&& parent.hasClass("zenn-embedded")
				&& isSoleMeaningfulChild(parent, target)) {
			target = parent;
		}
		return target;
	}

	private static boolean isSoleMeaningfulChild(Element parent, Element child) {
		for (Node node : parent.childNodes()) {
			if (node == child) {
				continue;
			}
			if (node instanceof TextNode) {
				if (!((TextNode) node).isBlank()) {
					return false;
				}
			} else if (node instanceof Element) {
				return false;
			}
		}
		return true;
	}

	private static Element createFallbackNode(String url, String displayTitle) {
		Element container = new Element("div").addClass("fm-zenn-github");

		Element header = container.appendElement("div").addClass("fm-zenn-github-header");
		Element title = header.appendElement("div").addClass("fm-zenn-github-title");
		Element titleLink = title.appendElement("a")
				.attr("href", url)
				.attr("target", "_blank")
				.attr("rel", "nofollow noopener noreferrer");
		titleLink.text(displayTitle);

		Element fallback = container.appendElement("div").addClass("fm-zenn-github-fallback");
		Element fallbackLink = fallback.appendElement("a")
				.attr("href", url)
				.attr("target", "_blank")
				.attr("rel", "nofollow noopener noreferrer");
		fallbackLink.text(FALLBACK_LINK_TEXT);

		return container;
	}

	/**
	 * PHP の rawurldecode() と同様に '+' を空白へ変換せず UTF-8 パーセントデコードを行う。
	 * 不正な '%' シーケンスはリテラル文字として保持する。
	 */
	static String rawUrlDecode(String encoded) {
		if (encoded == null || encoded.isEmpty() || encoded.indexOf('%') == -1) {
			return encoded == null ? "" : encoded;
		}

		ByteArrayOutputStream out = new ByteArrayOutputStream(encoded.length());
		int len = encoded.length();
		int chunkStart = 0;

		for (int i = 0; i < len; i++) {
			if (encoded.charAt(i) == '%' && i + 2 < len) {
				int hi = Character.digit(encoded.charAt(i + 1), 16);
				int lo = Character.digit(encoded.charAt(i + 2), 16);
				if (hi >= 0 && lo >= 0) {
					if (i > chunkStart) {
						byte[] raw = encoded.substring(chunkStart, i).getBytes(StandardCharsets.UTF_8);
						out.write(raw, 0, raw.length);
					}
					out.write((hi << 4) | lo);
					i += 2;
					chunkStart = i + 1;
				}
			}
		}

		if (chunkStart < len) {
			byte[] tail = encoded.substring(chunkStart, len).getBytes(StandardCharsets.UTF_8);
			out.write(tail, 0, tail.length);
		}

		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}

	/**
	 * 許可された仮想アセット URL と完全一致する場合のみ APK 内アセットパスを返す。
	 *
	 * @param url リクエスト URL 文字列
	 * @return APK 内アセット相対パス。許可対象外の場合は null
	 */
	public static String resolveAssetPath(String url) {
		if (SCROLL_JS_URL.equals(url)) {
			return ASSET_SCROLL_JS;
		}
		return null;
	}

	/**
	 * WebView からのリクエストをインターセプトし、Zenn GitHub スクロール補助アセットを APK 内から返却する。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param request WebView リクエスト
	 * @return 同梱アセットのレスポンス。対象外の場合は null
	 */
	public static WebResourceResponse interceptRequest(Context appContext, WebResourceRequest request) {
		if (appContext == null || request == null || request.getUrl() == null) {
			return null;
		}
		if (!"GET".equalsIgnoreCase(request.getMethod())) {
			return null;
		}

		String assetPath = resolveAssetPath(request.getUrl().toString());
		if (assetPath == null) {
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
			Log.w(TAG, "Failed to load Zenn GitHub asset: " + assetPath, e);
			return null;
		}
	}

	/**
	 * Zenn GitHub コード埋め込み用の CSS スタイルを返す（ライト/ダーク両テーマ対応）。
	 *
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return Zenn GitHub 埋め込み向け CSS ルール文字列
	 */
	public static String getZennGitHubCss(boolean isDarkMode) {
		String borderColor = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d6e3ed";
		String headerBg = isDarkMode ? "rgba(255, 255, 255, 0.06)" : "#f6f8fa";
		String mutedColor = isDarkMode ? "#8b949e" : "#6e7781";

		return ".fm-zenn-github { "
				+ "display: block !important; max-width: 100% !important; margin: 1.2em 0 !important; "
				+ "padding: 0 !important; border: 1px solid " + borderColor + " !important; "
				+ "border-radius: 6px !important; overflow: hidden !important; text-align: left !important; "
				+ "box-sizing: border-box !important; } "
				+ ".fm-zenn-github .fm-zenn-github-header { "
				+ "display: block !important; margin: 0 !important; padding: 8px 14px !important; "
				+ "background: " + headerBg + " !important; border: 0 !important; "
				+ "border-bottom: 1px solid " + borderColor + " !important; box-sizing: border-box !important; } "
				+ ".fm-zenn-github .fm-zenn-github-title { "
				+ "display: block !important; margin: 0 !important; padding: 0 !important; "
				+ "font-size: 12px !important; font-weight: 600 !important; line-height: 1.4 !important; "
				+ "word-break: break-all !important; } "
				+ ".fm-zenn-github .fm-zenn-github-title a { text-decoration: none; } "
				+ ".fm-zenn-github .fm-zenn-github-meta { "
				+ "display: block !important; margin: 2px 0 0 !important; padding: 0 !important; "
				+ "font-size: 12px !important; line-height: 1.3 !important; color: " + mutedColor + " !important; } "
				+ ".fm-zenn-github .fm-zenn-github-pre { "
				+ "display: flex !important; flex-direction: row !important; flex-wrap: nowrap !important; "
				+ "align-items: flex-start !important; max-width: 100% !important; max-height: 300px !important; "
				+ "margin: 0 !important; padding: 12px 16px !important; border: 0 !important; border-radius: 0 !important; "
				+ "background: transparent !important; overflow: auto !important; -webkit-overflow-scrolling: touch !important; "
				+ "font-size: 13px !important; line-height: 20px !important; white-space: pre !important; "
				+ "word-break: normal !important; overflow-wrap: normal !important; word-wrap: normal !important; "
				+ "tab-size: 4 !important; box-sizing: border-box !important; } "
				+ ".fm-zenn-github .fm-zenn-github-lines { "
				+ "display: block !important; flex: 0 0 auto !important; width: auto !important; "
				+ "margin: 0 !important; padding: 0 16px 0 0 !important; border: 0 !important; "
				+ "background: transparent !important; text-align: right !important; color: " + mutedColor + " !important; "
				+ "font-size: 13px !important; line-height: 20px !important; white-space: normal !important; "
				+ "user-select: none !important; -webkit-user-select: none !important; pointer-events: none !important; "
				+ "font-family: ui-monospace, SFMono-Regular, \"SF Mono\", Menlo, Consolas, \"Liberation Mono\", monospace !important; "
				+ "box-sizing: border-box !important; } "
				+ ".fm-zenn-github .fm-zenn-github-lines > span { "
				+ "display: block !important; margin: 0 !important; padding: 0 !important; border: 0 !important; "
				+ "font-size: 13px !important; line-height: 20px !important; height: 20px !important; } "
				+ ".fm-zenn-github .fm-zenn-github-code { "
				+ "display: block !important; flex: 1 0 auto !important; min-width: 0 !important; "
				+ "margin: 0 !important; padding: 0 !important; border: 0 !important; border-radius: 0 !important; "
				+ "background: transparent !important; font-size: 13px !important; line-height: 20px !important; "
				+ "white-space: pre !important; word-break: normal !important; overflow-wrap: normal !important; "
				+ "word-wrap: normal !important; "
				+ "font-family: ui-monospace, SFMono-Regular, \"SF Mono\", Menlo, Consolas, \"Liberation Mono\", monospace !important; "
				+ "box-sizing: border-box !important; } "
				+ ".fm-zenn-github .fm-zenn-github-fallback { "
				+ "display: block !important; margin: 0 !important; padding: 16px !important; "
				+ "text-align: center !important; font-size: 0.9rem !important; box-sizing: border-box !important; } "
				+ ".fm-zenn-github .fm-zenn-github-truncated { "
				+ "display: block !important; margin: 0 !important; padding: 8px 14px !important; "
				+ "border: 0 !important; border-top: 1px solid " + borderColor + " !important; "
				+ "background: " + headerBg + " !important; font-size: 12px !important; "
				+ "box-sizing: border-box !important; }";
	}

	/**
	 * 横スクロール競合抑止スクリプトを読み込む script タグを返す。
	 *
	 * @return defer 属性付き script タグ文字列
	 */
	public static String buildScriptTag() {
		return "<script src=\"" + SCROLL_JS_URL + "\" defer></script>";
	}
}
