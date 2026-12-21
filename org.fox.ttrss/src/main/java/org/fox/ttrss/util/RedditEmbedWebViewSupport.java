package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 記事表示用 WebView に対して Reddit 埋め込み（.fm-reddit-embed）の検出、
 * 未変換 blockquote（reddit-embed-bq / reddit-card / reddit-embed）のフォールバックカード救済、
 * およびライト／ダーク両テーマ対応の専用 CSS を提供する補助クラス。
 */
public final class RedditEmbedWebViewSupport {

	private static final Set<String> ALLOWED_HOSTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
			"reddit.com",
			"www.reddit.com",
			"old.reddit.com",
			"new.reddit.com",
			"np.reddit.com",
			"m.reddit.com",
			"amp.reddit.com",
			"embed.reddit.com",
			"sh.reddit.com")));

	private static final Pattern CONTROL_CHAR_PATTERN = Pattern.compile("[\\x00-\\x1f\\x7f]");
	private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
	private static final Pattern COMMENT_SHORT_PATH_PATTERN = Pattern.compile(
			"^/(r|user)/([A-Za-z0-9_.-]+)/comments/([A-Za-z0-9]+)/comment/([A-Za-z0-9]+)/?$");
	private static final Pattern COMMENT_SLUG_PATH_PATTERN = Pattern.compile(
			"^/(r|user)/([A-Za-z0-9_.-]+)/comments/([A-Za-z0-9]+)/([^/?#]+)/([A-Za-z0-9]+)/?$");
	private static final Pattern POST_PATH_PATTERN = Pattern.compile(
			"^/(r|user)/([A-Za-z0-9_.-]+)/comments/([A-Za-z0-9]+)(?:/([^/?#]*))?/?$");
	private static final Pattern SUBREDDIT_HREF_PATTERN = Pattern.compile(
			"/r/([A-Za-z0-9_.-]+)/?(?:[?#].*)?$");
	private static final Pattern AUTHOR_PREFIX_PATTERN = Pattern.compile(
			"^/?u/", Pattern.CASE_INSENSITIVE);
	private static final Pattern WIDGETS_SCRIPT_SRC_PATTERN = Pattern.compile(
			"^https?://embed\\.reddit\\.com/widgets\\.js(?:[?#]|$)", Pattern.CASE_INSENSITIVE);

	private static final String LINK_TARGET = "_blank";
	private static final String LINK_REL = "noopener noreferrer";
	private static final String BRAND_LABEL = "Reddit";
	private static final String COMMENT_BADGE_LABEL = "Comment";
	private static final String CTA_LABEL = "View on Reddit";

	/**
	 * Reddit 埋め込み前処理の結果を保持する不変クラス。
	 */
	public static final class Result {
		private final String html;
		private final boolean hasRedditEmbed;

		/**
		 * 前処理結果を生成する。
		 *
		 * @param html 前処理後の記事 HTML
		 * @param hasRedditEmbed .fm-reddit-embed 要素が存在する場合 true
		 */
		public Result(String html, boolean hasRedditEmbed) {
			this.html = html;
			this.hasRedditEmbed = hasRedditEmbed;
		}

		/**
		 * 前処理後の記事 HTML を返す。
		 */
		public String getHtml() {
			return html;
		}

		/**
		 * .fm-reddit-embed 要素が存在するかを返す。
		 */
		public boolean hasRedditEmbed() {
			return hasRedditEmbed;
		}
	}

	private static final class RedditUrlInfo {
		private final String kind;
		private final String scope;
		private final String community;
		private final String canonicalUrl;

		private RedditUrlInfo(String kind, String scope, String community, String canonicalUrl) {
			this.kind = kind;
			this.scope = scope;
			this.community = community;
			this.canonicalUrl = canonicalUrl;
		}
	}

	private static final class FallbackMeta {
		private final String title;
		private final String author;
		private final String subreddit;

		private FallbackMeta(String title, String author, String subreddit) {
			this.title = title;
			this.author = author;
			this.subreddit = subreddit;
		}
	}

	private static final class AnchorMatch {
		private final Element anchor;
		private final RedditUrlInfo urlInfo;

		private AnchorMatch(Element anchor, RedditUrlInfo urlInfo) {
			this.anchor = anchor;
			this.urlInfo = urlInfo;
		}
	}

	private RedditEmbedWebViewSupport() {
	}

	/**
	 * 記事 HTML を走査し、未変換の Reddit 埋め込み blockquote をフォールバックカードへ整形しつつ、
	 * .fm-reddit-embed 要素の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 前処理結果
	 */
	public static Result process(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return new Result("", false);
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		boolean maybeConverted = lower.contains("fm-reddit-embed");
		boolean maybeLegacyBlockquote = lower.contains("reddit-embed") || lower.contains("reddit-card");
		if (!maybeConverted && !maybeLegacyBlockquote) {
			return new Result(articleHtml, false);
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		// <pre><code> 内の改行・インデントが自動整形で壊れるのを防ぐ
		doc.outputSettings().prettyPrint(false);
		Element body = doc.body();

		boolean modified = maybeLegacyBlockquote && convertLegacyBlockquotes(body);
		boolean hasRedditEmbed = !body.select(".fm-reddit-embed").isEmpty();

		return new Result(modified ? body.html() : articleHtml, hasRedditEmbed);
	}

	/**
	 * 未変換の Reddit 埋め込み blockquote を安全なフォールバックカードへ置換する。
	 */
	private static boolean convertLegacyBlockquotes(Element body) {
		List<Element> blockquotes = new ArrayList<>(
				body.select("blockquote.reddit-embed-bq, blockquote.reddit-card, blockquote.reddit-embed"));
		boolean modified = false;

		for (Element bq : blockquotes) {
			if (bq.parent() == null) {
				continue;
			}

			AnchorMatch match = findRedditLinkInBlockquote(bq);
			if (match == null) {
				continue;
			}

			FallbackMeta meta = extractFallbackMeta(bq, match.anchor, match.urlInfo);
			Element card = buildFallbackCard(match.urlInfo, meta);
			removeAdjacentWidgetsScript(bq);
			bq.replaceWith(card);
			modified = true;
		}

		return modified;
	}

	/**
	 * blockquote 内から最初に見つかった有効な Reddit 投稿・コメント URL を返す。
	 */
	private static AnchorMatch findRedditLinkInBlockquote(Element bq) {
		for (Element a : bq.select("a[href]")) {
			String href = a.attr("href").trim();
			if (href.isEmpty()) {
				continue;
			}
			RedditUrlInfo urlInfo = parseRedditUrl(href);
			if (urlInfo != null) {
				return new AnchorMatch(a, urlInfo);
			}
		}
		return null;
	}

	/**
	 * Reddit の投稿・コメント URL を検証・正規化する。
	 */
	private static RedditUrlInfo parseRedditUrl(String url) {
		if (url == null || CONTROL_CHAR_PATTERN.matcher(url).find()) {
			return null;
		}
		String trimmed = url.trim();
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
		if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
			return null;
		}
		if (uri.getRawUserInfo() != null || uri.getPort() != -1) {
			return null;
		}

		String host = uri.getHost();
		if (host == null || !ALLOWED_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
			return null;
		}

		String rawPath = uri.getRawPath();
		if (rawPath == null || rawPath.isEmpty() || rawPath.indexOf('\\') >= 0) {
			return null;
		}

		String decodedPath = rawUrlDecode(rawPath);
		if (decodedPath.contains("..")
				|| decodedPath.indexOf('\\') >= 0
				|| CONTROL_CHAR_PATTERN.matcher(decodedPath).find()) {
			return null;
		}

		String kind;
		String scope;
		String community;
		String normalizedPath;

		Matcher shortCommentMatcher = COMMENT_SHORT_PATH_PATTERN.matcher(rawPath);
		Matcher slugCommentMatcher = COMMENT_SLUG_PATH_PATTERN.matcher(rawPath);
		Matcher postMatcher = POST_PATH_PATTERN.matcher(rawPath);

		if (shortCommentMatcher.matches()) {
			kind = "comment";
			scope = shortCommentMatcher.group(1);
			community = shortCommentMatcher.group(2);
			String postId = shortCommentMatcher.group(3);
			String commentId = shortCommentMatcher.group(4);
			if (isInvalidPathSegment(community)) {
				return null;
			}
			normalizedPath = "/" + scope + "/" + community + "/comments/" + postId + "/comment/" + commentId + "/";
		} else if (slugCommentMatcher.matches()) {
			kind = "comment";
			scope = slugCommentMatcher.group(1);
			community = slugCommentMatcher.group(2);
			String postId = slugCommentMatcher.group(3);
			String slug = slugCommentMatcher.group(4);
			String commentId = slugCommentMatcher.group(5);
			if (isInvalidPathSegment(community) || isInvalidPathSegment(slug)) {
				return null;
			}
			normalizedPath = "/" + scope + "/" + community + "/comments/" + postId + "/" + slug + "/" + commentId + "/";
		} else if (postMatcher.matches()) {
			kind = "post";
			scope = postMatcher.group(1);
			community = postMatcher.group(2);
			String postId = postMatcher.group(3);
			String slug = postMatcher.group(4);
			if (isInvalidPathSegment(community)) {
				return null;
			}
			if (slug != null && !slug.isEmpty()) {
				if (isInvalidPathSegment(slug)) {
					return null;
				}
				normalizedPath = "/" + scope + "/" + community + "/comments/" + postId + "/" + slug + "/";
			} else {
				normalizedPath = "/" + scope + "/" + community + "/comments/" + postId + "/";
			}
		} else {
			return null;
		}

		return new RedditUrlInfo(kind, scope, community, "https://www.reddit.com" + normalizedPath);
	}

	private static boolean isInvalidPathSegment(String segment) {
		if (segment == null || segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
			return true;
		}
		String decoded = rawUrlDecode(segment);
		return ".".equals(decoded) || "..".equals(decoded);
	}

	/**
	 * 元の blockquote からフォールバックカード表示用のメタデータを抽出する。
	 */
	private static FallbackMeta extractFallbackMeta(Element bq, Element mainAnchor, RedditUrlInfo urlInfo) {
		String title = normalizeWhitespace(mainAnchor.text());

		String author = "";
		for (Element a : bq.select("a[href*=/user/]")) {
			String candidate = AUTHOR_PREFIX_PATTERN.matcher(normalizeWhitespace(a.text())).replaceFirst("");
			if (!candidate.isEmpty()) {
				author = candidate;
				break;
			}
		}

		String subreddit = "";
		for (Element a : bq.select("a[href*=/r/]")) {
			String href = a.attr("href").trim();
			Matcher matcher = SUBREDDIT_HREF_PATTERN.matcher(href);
			if (matcher.find()) {
				String candidate = matcher.group(1);
				if (!isInvalidPathSegment(candidate)) {
					subreddit = candidate;
					break;
				}
			}
		}
		if (subreddit.isEmpty()) {
			subreddit = urlInfo.community;
		}

		return new FallbackMeta(title, author, subreddit);
	}

	/**
	 * af_feedmod の RedditHandler::build_fallback_card() と同一構造のフォールバックカード DOM を生成する。
	 */
	private static Element buildFallbackCard(RedditUrlInfo urlInfo, FallbackMeta meta) {
		Element card = new Element("div")
				.addClass("fm-reddit-embed")
				.addClass("fm-reddit-embed--fallback")
				.attr("data-fm-reddit-type", "fallback");

		String scope = "user".equals(urlInfo.scope) ? "user" : "r";
		boolean isComment = "comment".equals(urlInfo.kind);
		String canonicalUrl = urlInfo.canonicalUrl;

		Element header = card.appendElement("div").addClass("fm-reddit-header");
		Element metaEl = header.appendElement("div").addClass("fm-reddit-meta");

		Element subRow = new Element("div").addClass("fm-reddit-sub-row");
		if (!meta.subreddit.isEmpty()) {
			String subUrl = "https://www.reddit.com/" + scope + "/" + rawUrlEncode(meta.subreddit) + "/";
			String subLabel = ("user".equals(scope) ? "u/" : "r/") + meta.subreddit;
			Element subLink = createExternalLink(subUrl, subLabel).addClass("fm-reddit-sub");
			subRow.appendChild(subLink);
		}
		if (isComment) {
			Element commentBadge = new Element("span")
					.addClass("fm-reddit-badge")
					.addClass("fm-reddit-badge--comment");
			commentBadge.text(COMMENT_BADGE_LABEL);
			subRow.appendChild(commentBadge);
		}
		if (subRow.childNodeSize() > 0) {
			metaEl.appendChild(subRow);
		}

		if (!meta.author.isEmpty()) {
			Element authorRow = metaEl.appendElement("div").addClass("fm-reddit-author-row");
			String authorUrl = "https://www.reddit.com/user/" + rawUrlEncode(meta.author) + "/";
			Element authorLink = createExternalLink(authorUrl, "u/" + meta.author).addClass("fm-reddit-author");
			authorRow.appendChild(authorLink);
		}

		Element brandLink = createExternalLink(canonicalUrl, BRAND_LABEL).addClass("fm-reddit-brand");
		header.appendChild(brandLink);

		String titleText = !meta.title.isEmpty() ? meta.title : canonicalUrl;
		Element titleEl = card.appendElement("div").addClass("fm-reddit-title");
		titleEl.appendChild(createExternalLink(canonicalUrl, titleText));

		Element footer = card.appendElement("div").addClass("fm-reddit-footer");
		Element ctaLink = createExternalLink(canonicalUrl, CTA_LABEL).addClass("fm-reddit-cta");
		footer.appendChild(ctaLink);

		return card;
	}

	private static Element createExternalLink(String url, String text) {
		Element link = new Element("a")
				.attr("href", url)
				.attr("target", LINK_TARGET)
				.attr("rel", LINK_REL);
		link.text(text);
		return link;
	}

	/**
	 * blockquote の直後（空白テキストノードや空の p 要素を挟む場合を含む）にある
	 * embed.reddit.com/widgets.js の script 要素を除去する。
	 */
	private static void removeAdjacentWidgetsScript(Element bq) {
		Node cursor = bq.nextSibling();
		while (cursor != null) {
			Node next = cursor.nextSibling();
			if (cursor instanceof TextNode && ((TextNode) cursor).isBlank()) {
				cursor = next;
				continue;
			}
			if (cursor instanceof Element) {
				Element el = (Element) cursor;
				String tag = el.tagName().toLowerCase(Locale.ROOT);
				if ("script".equals(tag)) {
					String src = el.attr("src").trim();
					if (WIDGETS_SCRIPT_SRC_PATTERN.matcher(src).find()) {
						el.remove();
					}
					break;
				}
				// blockquote と script の間に空の <p class="preface"></p> 等が挟まる場合を考慮する
				if ("p".equals(tag) && el.childNodeSize() == 0) {
					cursor = next;
					continue;
				}
			}
			break;
		}
	}

	private static String normalizeWhitespace(String text) {
		if (text == null || text.isEmpty()) {
			return "";
		}
		return WHITESPACE_PATTERN.matcher(text).replaceAll(" ").trim();
	}

	/**
	 * RFC 3986 非予約文字以外を UTF-8 の大文字パーセントエンコード形式へ変換する。
	 * Android API 24 互換のため URLEncoder.encode(String, Charset)（API 33+）は使用しない。
	 */
	private static String rawUrlEncode(String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		StringBuilder sb = new StringBuilder(bytes.length);
		for (byte b : bytes) {
			int ch = b & 0xFF;
			if ((ch >= 'A' && ch <= 'Z')
					|| (ch >= 'a' && ch <= 'z')
					|| (ch >= '0' && ch <= '9')
					|| ch == '-'
					|| ch == '_'
					|| ch == '.'
					|| ch == '~') {
				sb.append((char) ch);
			} else {
				sb.append('%');
				sb.append(Character.toUpperCase(Character.forDigit((ch >>> 4) & 0x0F, 16)));
				sb.append(Character.toUpperCase(Character.forDigit(ch & 0x0F, 16)));
			}
		}
		return sb.toString();
	}

	/**
	 * PHP の rawurldecode() と同様に '+' を空白へ変換せず UTF-8 パーセントデコードを行う。
	 * 不正な '%' シーケンスはリテラル文字として保持する。
	 */
	private static String rawUrlDecode(String encoded) {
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
	 * Reddit 埋め込みカード（.fm-reddit-embed）用の CSS スタイルを返す（ライト／ダーク両テーマ対応）。
	 * 記事フォントサイズはアプリ設定を継承し、全セレクタを .fm-reddit-embed 配下に限定する。
	 *
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return Reddit 埋め込み向け CSS ルール文字列
	 */
	public static String getRedditEmbedCss(boolean isDarkMode) {
		String cardBg = isDarkMode ? "rgba(255, 255, 255, 0.05)" : "#ffffff";
		String cardColor = isDarkMode ? "#e5e7eb" : "#1c1c1c";
		String borderColor = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d0d7de";
		String accentColor = "#ff4500";
		String primaryTextColor = isDarkMode ? "#f3f4f6" : "#1c1c1c";
		String mutedColor = isDarkMode ? "#9ca3af" : "#576f76";
		String brandColor = isDarkMode ? "#ff6a33" : "#ff4500";
		String badgeBg = isDarkMode ? "rgba(255, 69, 0, 0.26)" : "#ff4500";
		String badgeColor = isDarkMode ? "#ff8a65" : "#ffffff";
		String commentBadgeBg = isDarkMode ? "rgba(255, 255, 255, 0.12)" : "#edeff1";
		String commentBadgeColor = isDarkMode ? "#cbd5e1" : "#576f76";
		String footerBorderColor = isDarkMode ? "rgba(255, 255, 255, 0.14)" : "#edeff1";
		String ctaColor = isDarkMode ? "#60a5fa" : "#0079d3";

		return ".fm-reddit-embed { max-width: min(100%, 640px); margin: 12px 0; padding: 12px 16px; border: 1px solid " + borderColor + "; border-left: 4px solid " + accentColor + "; border-radius: 8px; background: " + cardBg + "; color: " + cardColor + "; line-height: 1.5; text-align: left; box-sizing: border-box; word-wrap: break-word; overflow-wrap: anywhere; } "
				+ ".fm-reddit-embed .fm-reddit-header { display: flex; align-items: center; gap: 10px; margin-bottom: 8px; } "
				+ ".fm-reddit-embed .fm-reddit-icon { display: block; width: 32px; height: 32px; max-width: 32px; border-radius: 50%; object-fit: cover; flex-shrink: 0; margin: 0; } "
				+ ".fm-reddit-embed .fm-reddit-meta { flex: 1; min-width: 0; } "
				+ ".fm-reddit-embed .fm-reddit-sub-row { display: flex; align-items: center; flex-wrap: wrap; gap: 4px; } "
				+ ".fm-reddit-embed .fm-reddit-sub { font-weight: 700; color: " + primaryTextColor + "; text-decoration: none; } "
				+ ".fm-reddit-embed .fm-reddit-author-row { font-size: 0.85em; color: " + mutedColor + "; } "
				+ ".fm-reddit-embed .fm-reddit-author { color: inherit; text-decoration: none; } "
				+ ".fm-reddit-embed .fm-reddit-brand { margin-left: auto; font-size: 0.85em; font-weight: 700; color: " + brandColor + "; text-decoration: none; white-space: nowrap; } "
				+ ".fm-reddit-embed .fm-reddit-badge { display: inline-block; margin-left: 6px; padding: 1px 6px; border-radius: 4px; font-size: 0.78em; font-weight: 700; background: " + badgeBg + "; color: " + badgeColor + "; } "
				+ ".fm-reddit-embed .fm-reddit-badge--comment { background: " + commentBadgeBg + "; color: " + commentBadgeColor + "; } "
				+ ".fm-reddit-embed .fm-reddit-title { margin: 0 0 8px; font-size: 1.12em; font-weight: 700; line-height: 1.35; text-align: left; } "
				+ ".fm-reddit-embed .fm-reddit-title a { color: " + primaryTextColor + "; text-decoration: none; } "
				+ ".fm-reddit-embed .fm-reddit-body { margin: 0 0 10px; word-wrap: break-word; overflow-wrap: anywhere; } "
				+ ".fm-reddit-embed .fm-reddit-body p { margin: 0 0 8px; } "
				+ ".fm-reddit-embed .fm-reddit-body p:last-child { margin-bottom: 0; } "
				+ ".fm-reddit-embed .fm-reddit-link { margin: 0 0 10px; font-size: 0.9em; word-break: break-all; overflow-wrap: anywhere; } "
				+ ".fm-reddit-embed .fm-reddit-media { margin: 8px 0 10px; } "
				+ ".fm-reddit-embed .fm-reddit-media--gallery { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 6px; } "
				+ ".fm-reddit-embed .fm-reddit-img-link { display: block; min-width: 0; } "
				+ ".fm-reddit-embed .fm-reddit-img { display: block; max-width: 100%; height: auto; border-radius: 6px; margin: 0 auto; } "
				+ ".fm-reddit-embed .fm-reddit-video { display: block; width: 100%; max-width: 100%; max-height: 540px; border-radius: 6px; background: #000000; } "
				+ ".fm-reddit-embed .fm-reddit-footer { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; padding-top: 8px; border-top: 1px solid " + footerBorderColor + "; font-size: 0.85em; color: " + mutedColor + "; } "
				+ ".fm-reddit-embed .fm-reddit-cta { font-weight: 600; color: " + ctaColor + "; text-decoration: none; }";
	}
}
