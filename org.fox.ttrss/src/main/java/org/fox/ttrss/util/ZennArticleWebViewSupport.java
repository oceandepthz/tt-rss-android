package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して Zenn 記事のトピックタグ一覧・Publication ヘッダ・著者サイドバーカードの
 * SVG 巨大化および縦積み崩れを防ぐ専用 CSS をオンデマンドで検出・注入する補助クラス（JS 設定 OFF で動作）。
 */
public final class ZennArticleWebViewSupport {

	// トピックタグ一覧（通常トピック _item 系・記事種別タグ _topicLink 系）
	private static final String TOPICS_ITEM_CONTAINER =
			"[class*=\"_topics\"]:has(> a[class$=\"_item\"]):not(#fm-s):not(#fm-s)";
	private static final String TOPICS_TYPE_CONTAINER =
			"[class*=\"_topics\"]:has(> a[class$=\"_topicLink\"]):not(#fm-s):not(#fm-s)";
	private static final String TOPICS_SCOPED =
			"[class*=\"_topics\"]:not(#fm-s):not(#fm-s)";

	// Publication ヘッダ（並列 :has() で言語切替コンテナや他サイトへの誤爆を防止）
	private static final String PUB_SCOPED =
			"[class*=\"_container\"]:has(> * > [class*=\"_inner\"] > a[class*=\"_link\"] > span[class*=\"_displayName\"]):has(> * > [class*=\"_inner\"] > span[class*=\"_label\"]):not(#fm-s):not(#fm-s)";

	// 著者サイドバーカード（GitHub リンクを持たない著者にも対応しつつ他サイトへの誤爆を防止）
	private static final String AUTHOR_SCOPED =
			"[class*=\"_sidebarCard\"]:has(> [class*=\"_container\"] > [class*=\"_author\"] > a[class*=\"_name\"]):not(#fm-s):not(#fm-s)";

	/**
	 * 記事 HTML に対する Zenn 記事固有構造の検出結果を保持する不変クラス。
	 */
	public static final class Detection {
		private static final Detection EMPTY = new Detection(false, false, false);

		private final boolean hasTopics;
		private final boolean hasPublicationHeader;
		private final boolean hasAuthorCard;

		private Detection(boolean hasTopics, boolean hasPublicationHeader, boolean hasAuthorCard) {
			this.hasTopics = hasTopics;
			this.hasPublicationHeader = hasPublicationHeader;
			this.hasAuthorCard = hasAuthorCard;
		}

		/**
		 * 検出なしの結果を返す。
		 *
		 * @return 空の検出結果
		 */
		public static Detection empty() {
			return EMPTY;
		}

		/**
		 * いずれかの対象構造が検出されたかを返す。
		 *
		 * @return 1 つ以上検出された場合 true
		 */
		public boolean hasAny() {
			return hasTopics || hasPublicationHeader || hasAuthorCard;
		}

		/**
		 * トピックタグ一覧が検出されたかを返す。
		 *
		 * @return 検出された場合 true
		 */
		public boolean hasTopics() {
			return hasTopics;
		}

		/**
		 * Publication ヘッダが検出されたかを返す。
		 *
		 * @return 検出された場合 true
		 */
		public boolean hasPublicationHeader() {
			return hasPublicationHeader;
		}

		/**
		 * 著者サイドバーカードが検出されたかを返す。
		 *
		 * @return 検出された場合 true
		 */
		public boolean hasAuthorCard() {
			return hasAuthorCard;
		}
	}

	private ZennArticleWebViewSupport() {
	}

	/**
	 * 記事 HTML 内に Zenn 固有のトピックタグ一覧・Publication ヘッダ・著者サイドバーカードが
	 * 存在するかを検出する。関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップし、
	 * 候補がある場合のみ Jsoup パースを 1 回だけ実行して厳密判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.empty();
		}

		String lower = articleHtml.toLowerCase(Locale.ROOT);
		boolean maybeTopics = lower.contains("_topics")
				&& (lower.contains("_item") || lower.contains("_topiclink"));
		boolean maybePublicationHeader = lower.contains("_container")
				&& lower.contains("_inner")
				&& lower.contains("_link")
				&& lower.contains("_displayname")
				&& lower.contains("_label");
		boolean maybeAuthorCard = lower.contains("_sidebarcard")
				&& lower.contains("_container")
				&& lower.contains("_author")
				&& lower.contains("_name");

		if (!maybeTopics && !maybePublicationHeader && !maybeAuthorCard) {
			return Detection.empty();
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasTopics = maybeTopics
				&& !body.select("[class*=\"_topics\"] > a[class$=\"_item\"], [class*=\"_topics\"] > a[class$=\"_topicLink\"]").isEmpty();
		boolean hasPublicationHeader = maybePublicationHeader && hasPublicationHeader(body);
		boolean hasAuthorCard = maybeAuthorCard
				&& !body.select("[class*=\"_sidebarCard\"] > [class*=\"_container\"] > [class*=\"_author\"] > a[class*=\"_name\"]").isEmpty();

		if (!hasTopics && !hasPublicationHeader && !hasAuthorCard) {
			return Detection.empty();
		}
		return new Detection(hasTopics, hasPublicationHeader, hasAuthorCard);
	}

	/**
	 * 同一の [class*="_container"] 配下（> * > [class*="_inner"]）に
	 * a[class*="_link"] > span[class*="_displayName"] と span[class*="_label"] の
	 * 双方が存在するかを DOM 走査で厳密判定する（並列 :has() と完全等価）。
	 */
	private static boolean hasPublicationHeader(Element body) {
		for (Element container : body.select("[class*=\"_container\"]")) {
			boolean hasDisplayName = false;
			boolean hasLabel = false;

			for (Element child : container.children()) {
				for (Element inner : child.children()) {
					if (!hasClassContaining(inner, "_inner")) {
						continue;
					}
					for (Element innerChild : inner.children()) {
						String tag = innerChild.tagName();
						if (!hasDisplayName
								&& "a".equalsIgnoreCase(tag)
								&& hasClassContaining(innerChild, "_link")) {
							for (Element linkChild : innerChild.children()) {
								if ("span".equalsIgnoreCase(linkChild.tagName())
										&& hasClassContaining(linkChild, "_displayName")) {
									hasDisplayName = true;
									break;
								}
							}
						} else if (!hasLabel
								&& "span".equalsIgnoreCase(tag)
								&& hasClassContaining(innerChild, "_label")) {
							hasLabel = true;
						}
						if (hasDisplayName && hasLabel) {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	private static boolean hasClassContaining(Element element, String needle) {
		return element.attr("class").contains(needle);
	}

	/**
	 * 検出された Zenn 構造向けの CSS スタイルを返す（ライト／ダーク両テーマ対応）。
	 * 未定義の Zenn CSS 変数に依存せず明示値を使用し、全セレクタに :not(#fm-s):not(#fm-s) を付与して
	 * ArticleImageWebViewSupport の img:not(...) およびリンク色指定を確実に上回る。
	 *
	 * @param detection 検出結果
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return Zenn 記事向け CSS ルール文字列（対象なしの場合は空文字）
	 */
	public static String buildCss(Detection detection, boolean isDarkMode) {
		if (detection == null || !detection.hasAny()) {
			return "";
		}

		StringBuilder css = new StringBuilder();
		if (detection.hasTopics()) {
			appendCss(css, getTopicsCss(isDarkMode));
		}
		if (detection.hasPublicationHeader()) {
			appendCss(css, getPublicationHeaderCss(isDarkMode));
		}
		if (detection.hasAuthorCard()) {
			appendCss(css, getAuthorCardCss(isDarkMode));
		}
		return css.toString();
	}

	private static void appendCss(StringBuilder builder, String chunk) {
		if (builder.length() > 0) {
			builder.append(' ');
		}
		builder.append(chunk);
	}

	/**
	 * Zenn 記事トピックタグ一覧（通常トピック _item 系・記事種別タグ _topicLink 系）の CSS を返す。
	 */
	private static String getTopicsCss(boolean isDarkMode) {
		String pillBg = isDarkMode ? "rgba(255, 255, 255, 0.06)" : "#ffffff";
		String pillHoverBg = isDarkMode ? "rgba(255, 255, 255, 0.12)" : "#f1f5f9";
		String pillBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d6e3ed";
		String pillHoverBorder = isDarkMode ? "rgba(255, 255, 255, 0.28)" : "#b8cad9";
		String textColor = isDarkMode ? "#e2e8f0" : "#333333";

		return TOPICS_ITEM_CONTAINER + ", " + TOPICS_TYPE_CONTAINER + " { "
				+ "display: flex; flex-wrap: wrap; align-items: center; gap: 0.6rem; "
				+ "margin: 0 0 0.8rem 0; padding: 0; font-size: 12.5px; line-height: 1.4; text-align: left; } "
				+ TOPICS_ITEM_CONTAINER + " *, " + TOPICS_TYPE_CONTAINER + " * { "
				+ "margin-top: 0; box-sizing: border-box; } "
				+ TOPICS_SCOPED + " > a[class$=\"_item\"], " + TOPICS_SCOPED + " > a[class$=\"_topicLink\"] { "
				+ "display: flex; flex-shrink: 0; align-items: center; justify-content: center; "
				+ "width: auto; height: 32px; padding: 2px; margin: 0; "
				+ "background: " + pillBg + "; border: 1px solid " + pillBorder + "; border-radius: 99rem; "
				+ "color: " + textColor + "; font-size: 0.8rem; line-height: 1.4; "
				+ "text-decoration: none; box-sizing: border-box; } "
				+ TOPICS_SCOPED + " > a[class$=\"_item\"]:hover, " + TOPICS_SCOPED + " > a[class$=\"_topicLink\"]:hover { "
				+ "background: " + pillHoverBg + "; border-color: " + pillHoverBorder + "; text-decoration: none; } "
				+ TOPICS_SCOPED + " > a[class$=\"_item\"] [class$=\"_image\"], " + TOPICS_SCOPED + " > a[class$=\"_topicLink\"] [class$=\"_topicImage\"] { "
				+ "flex-shrink: 0; width: 26px; height: 26px; margin: 0 0.45em 0 0; "
				+ "display: flex; align-items: center; justify-content: center; } "
				+ TOPICS_SCOPED + " > a[class$=\"_item\"] img[class$=\"_img\"], " + TOPICS_SCOPED + " > a[class$=\"_topicLink\"] img[class$=\"_topicImg\"] { "
				+ "display: block !important; width: 26px !important; min-width: 26px !important; max-width: 26px !important; "
				+ "height: 26px !important; min-height: 26px !important; max-height: 26px !important; "
				+ "margin: 0 !important; padding: 0 !important; border: none; border-radius: 99rem; "
				+ "object-fit: contain !important; } "
				+ TOPICS_SCOPED + " > a[class$=\"_item\"] [class$=\"_name\"], " + TOPICS_SCOPED + " > a[class$=\"_topicLink\"] [class$=\"_topicName\"] { "
				+ "flex: 1; color: " + textColor + "; padding: 0 0.6em 0 0; margin: 0; "
				+ "line-height: 1.4; white-space: nowrap; } "
				+ TOPICS_SCOPED + " > a[class$=\"_topicLink\"] [class$=\"_topicName\"] { "
				+ "text-transform: capitalize; }";
	}

	/**
	 * Zenn 記事 Publication ヘッダ（12 セレクタ）の CSS を返す。
	 */
	private static String getPublicationHeaderCss(boolean isDarkMode) {
		String pubBg = isDarkMode ? "rgba(255, 255, 255, 0.04)" : "#ffffff";
		String subtleBorder = isDarkMode ? "rgba(255, 255, 255, 0.14)" : "#e4edf4";
		String pillBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d6e3ed";
		String textColor = isDarkMode ? "#e2e8f0" : "#333333";
		String mutedTextColor = isDarkMode ? "#94a3b8" : "#65717b";

		return PUB_SCOPED + " { "
				+ "background: " + pubBg + "; border-bottom: 1px solid " + subtleBorder + "; "
				+ "margin: 0 0 0.8rem 0; padding: 0; color: " + textColor + "; text-align: left; box-sizing: border-box; } "
				+ PUB_SCOPED + " * { margin-top: 0; box-sizing: border-box; } "
				+ PUB_SCOPED + " [class*=\"_common\"] { margin: 0; padding: 0; } "
				+ PUB_SCOPED + " [class*=\"_inner\"] { "
				+ "display: flex; flex-wrap: wrap; align-items: center; gap: 0.4rem 0.6rem; padding: 0.7rem 0; margin: 0; } "
				+ PUB_SCOPED + " a[class*=\"_link\"] { "
				+ "display: flex; align-items: center; min-width: 0; margin: 0; color: " + textColor + "; text-decoration: none; } "
				+ PUB_SCOPED + " a[class*=\"_link\"]:hover { text-decoration: none; } "
				+ PUB_SCOPED + " span[class*=\"_avatar\"] { "
				+ "display: flex; align-items: center; flex-shrink: 0; margin: 0 0.6rem 0 0; padding: 0; } "
				+ PUB_SCOPED + " span[class*=\"_avatar\"] > img { "
				+ "display: block !important; width: 45px !important; min-width: 45px !important; max-width: 45px !important; "
				+ "height: 45px !important; min-height: 45px !important; max-height: 45px !important; "
				+ "margin: 0 !important; padding: 0 !important; border: 1px solid " + subtleBorder + "; "
				+ "border-radius: 25%; object-fit: cover !important; } "
				+ PUB_SCOPED + " span[class*=\"_displayName\"] { "
				+ "font-size: 16px; font-weight: 600; line-height: 1.4; color: " + textColor + "; margin: 0; } "
				+ PUB_SCOPED + " span[class*=\"_label\"] { "
				+ "display: inline-flex; align-items: center; flex-shrink: 0; margin: 0; } "
				+ PUB_SCOPED + " span[class*=\"_label\"] > a { "
				+ "display: inline-flex; align-items: center; padding: 0.27rem 0.6rem; margin: 0; "
				+ "border: 1px solid " + pillBorder + "; border-radius: 99rem; color: " + mutedTextColor + "; "
				+ "font-size: 0.78rem; line-height: 1.1; white-space: nowrap; text-decoration: none; } "
				+ PUB_SCOPED + " span[class*=\"_label\"] > a:hover { "
				+ "color: " + textColor + "; text-decoration: none; }";
	}

	/**
	 * Zenn 記事 著者サイドバーカード（16 セレクタ）の CSS を返す。
	 * アバター（60×60）・GitHub / Web 等 SVG（23×23）・X(Twitter) SVG（18×18）・
	 * バッジ案内矢印 SVG（14×14）の寸法固定および :empty による SVG path 消失抑止を行う。
	 */
	private static String getAuthorCardCss(boolean isDarkMode) {
		String cardBg = isDarkMode ? "rgba(255, 255, 255, 0.06)" : "#ffffff";
		String subtleBorder = isDarkMode ? "rgba(255, 255, 255, 0.14)" : "#e4edf4";
		String textColor = isDarkMode ? "#e2e8f0" : "#333333";
		String iconColor = isDarkMode ? "#94a3b8" : "#8f9faa";
		String iconHoverColor = isDarkMode ? "#e2e8f0" : "#333333";

		return AUTHOR_SCOPED + " { "
				+ "background: " + cardBg + "; border: 1px solid " + subtleBorder + "; border-radius: 4px; "
				+ "padding: 20px; margin: 1.5rem 0 0 0; color: " + textColor + "; text-align: left; box-sizing: border-box; } "
				+ AUTHOR_SCOPED + " * { margin-top: 0; box-sizing: border-box; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] { "
				+ "display: flex; align-items: center; gap: 10px; margin: 0; padding: 0; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > a { "
				+ "display: block; flex-shrink: 0; margin: 0; text-decoration: none; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > a > img { "
				+ "display: block !important; width: 60px !important; min-width: 60px !important; max-width: 60px !important; "
				+ "height: 60px !important; min-height: 60px !important; max-height: 60px !important; "
				+ "margin: 0 !important; padding: 0 !important; border: 1px solid " + subtleBorder + "; "
				+ "border-radius: 99rem; object-fit: cover !important; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > [class*=\"_author\"] { "
				+ "flex: 1; min-width: 0; margin: 0; line-height: 1.4; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > [class*=\"_author\"] > a[class*=\"_name\"] { "
				+ "display: block; margin: 3px 0 0 0; color: " + textColor + "; "
				+ "font-size: 1rem; font-weight: 700; line-height: 1.4; text-decoration: none; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > [class*=\"_author\"] > a[class*=\"_name\"]:hover { "
				+ "text-decoration: underline; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > [class*=\"_author\"] > [class*=\"_actions\"] { "
				+ "display: flex; flex-wrap: wrap; align-items: center; gap: 10px; margin: 7px 0 0 0; padding: 0; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > [class*=\"_author\"] > [class*=\"_actions\"] > a { "
				+ "display: inline-flex; align-items: center; justify-content: center; flex-shrink: 0; "
				+ "width: 23px; height: 23px; margin: 0; padding: 0; color: " + iconColor + "; text-decoration: none; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > [class*=\"_author\"] > [class*=\"_actions\"] > a:hover { "
				+ "color: " + iconHoverColor + "; text-decoration: none; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > [class*=\"_author\"] > [class*=\"_actions\"] > a > svg { "
				+ "display: block !important; flex-shrink: 0; width: 23px !important; min-width: 23px !important; max-width: 23px !important; "
				+ "height: 23px !important; min-height: 23px !important; max-height: 23px !important; "
				+ "margin: 0 !important; padding: 0 !important; } "
				+ AUTHOR_SCOPED + " > [class*=\"_container\"] > [class*=\"_author\"] > [class*=\"_actions\"] > a > svg[aria-label=\"X(Twitter)\"] { "
				+ "width: 18px !important; min-width: 18px !important; max-width: 18px !important; "
				+ "height: 18px !important; min-height: 18px !important; max-height: 18px !important; } "
				+ AUTHOR_SCOPED + " p[class*=\"_description\"] { "
				+ "margin: 0; font-size: 0.9rem; line-height: 1.7; } "
				+ AUTHOR_SCOPED + " [class*=\"_badgeAbout\"] svg { "
				+ "display: inline-block !important; width: 14px !important; min-width: 14px !important; max-width: 14px !important; "
				+ "height: 14px !important; min-height: 14px !important; max-height: 14px !important; "
				+ "margin: 0 0 0 0.2em !important; vertical-align: text-bottom; } "
				+ AUTHOR_SCOPED + " svg :empty { display: initial !important; }";
	}
}
