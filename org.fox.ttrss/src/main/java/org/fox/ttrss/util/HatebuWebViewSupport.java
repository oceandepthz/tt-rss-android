package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * 記事表示用 WebView に対して、はてなブックマークのコメント欄・関連記事（HatebuUtils 出力）および
 * 個別ページ（コメント個別／エントリ個別）の検出と、ライト／ダーク両テーマ対応の専用 CSS を提供する補助クラス。
 * JavaScript 設定 OFF のまま動作し、対象マークアップ検出時のみ厳格スコープの CSS をオンデマンド注入する。
 */
public final class HatebuWebViewSupport {

	/**
	 * はてなブックマーク向け CSS の適用対象セクション。
	 */
	public enum Section {
		COMMENT_LIST,
		RELATION_CONTENTS,
		COMMENT_PERMALINK_PAGE,
		ENTRY_PAGE
	}

	/**
	 * 記事 HTML に対するはてなブックマーク固有マークアップの検出結果。
	 */
	public static final class Detection {
		private static final Detection EMPTY = new Detection(EnumSet.noneOf(Section.class));

		private final Set<Section> sections;

		private Detection(Set<Section> sections) {
			this.sections = Collections.unmodifiableSet(sections);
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
		 * いずれかの対象セクションが検出されたかを返す。
		 *
		 * @return 1 つ以上検出された場合 true
		 */
		public boolean hasAny() {
			return !sections.isEmpty();
		}

		/**
		 * 指定したセクションが検出されたかを返す。
		 *
		 * @param section 判定対象セクション
		 * @return 検出された場合 true
		 */
		public boolean has(Section section) {
			return section != null && sections.contains(section);
		}

		/**
		 * 検出されたセクションの不変集合を返す。
		 *
		 * @return 検出セクションの集合
		 */
		public Set<Section> getSections() {
			return sections;
		}
	}

	private HatebuWebViewSupport() {
	}

	/**
	 * 記事 HTML 内にはてなブックマーク固有のマークアップが存在するかを検出する。
	 * 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップし、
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
		boolean maybeCommentList = lower.contains("hatebu-comment");
		boolean maybeRelationContents = lower.contains("entry-relationcontents");
		boolean maybeCommentPermalink = lower.contains("breadcrumb-home")
				|| lower.contains("comment-body-contents")
				|| lower.contains("comment-entry");
		boolean maybeEntryPage = lower.contains("entry-user-icon")
				|| lower.contains("entry-info-title")
				|| lower.contains("entry-info-meta")
				|| lower.contains("entry-comment-contents")
				|| lower.contains("entry-comment-permalink");

		if (!maybeCommentList
				&& !maybeRelationContents
				&& !maybeCommentPermalink
				&& !maybeEntryPage) {
			return Detection.empty();
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();
		EnumSet<Section> detected = EnumSet.noneOf(Section.class);

		if (maybeCommentList && !body.select(".hatebu-comment").isEmpty()) {
			detected.add(Section.COMMENT_LIST);
		}
		if (maybeRelationContents && !body.select(".entry-relationContents").isEmpty()) {
			detected.add(Section.RELATION_CONTENTS);
		}
		if (maybeCommentPermalink && (!body.select(".breadcrumb .breadcrumb-home").isEmpty()
				|| !body.select(".comment-body > .comment-body-contents").isEmpty()
				|| !body.select(".comment-entry").isEmpty())) {
			detected.add(Section.COMMENT_PERMALINK_PAGE);
		}
		if (maybeEntryPage && hasStandaloneEntryPageMarkup(body)) {
			detected.add(Section.ENTRY_PAGE);
		}

		return detected.isEmpty() ? Detection.empty() : new Detection(detected);
	}

	/**
	 * はてなブックマークのエントリ個別ページ固有マークアップが存在するかを判定する。
	 * .hatebu-comment 配下のみに存在する .entry-comment-contents では誤発火させない。
	 *
	 * @param body パース済み本文要素
	 * @return エントリ個別ページ固有マークアップが存在する場合 true
	 */
	private static boolean hasStandaloneEntryPageMarkup(Element body) {
		if (!body.select(".entry-user-icon img, .entry-info-title, .entry-info-meta, .entry-comment-permalink").isEmpty()) {
			return true;
		}
		for (Element elem : body.select(".entry-comment-contents")) {
			if (elem.closest(".hatebu-comment") == null) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 検出結果に対応するはてなブックマーク向け CSS ブロックを結合して返す。
	 * 全セレクタに :not(#fm-s) を付与し、ArticleImageWebViewSupport の img:not(...)（詳細度 (0, 7, 1)）
	 * や ArticleFragment 既定のリンク・両端揃え指定を確実に上書きする。
	 *
	 * @param detection 検出結果
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return 注入する CSS ルール文字列（該当なしの場合は空文字）
	 */
	public static String buildCss(Detection detection, boolean isDarkMode) {
		if (detection == null || !detection.hasAny()) {
			return "";
		}

		StringBuilder css = new StringBuilder();
		if (detection.has(Section.COMMENT_LIST)) {
			appendCss(css, getCommentListCss(isDarkMode));
		}
		if (detection.has(Section.RELATION_CONTENTS)) {
			appendCss(css, getRelationContentsCss(isDarkMode));
		}
		if (detection.has(Section.COMMENT_PERMALINK_PAGE)) {
			appendCss(css, getCommentPermalinkPageCss(isDarkMode));
		}
		if (detection.has(Section.ENTRY_PAGE)) {
			appendCss(css, getEntryPageCss(isDarkMode));
		}
		return css.toString();
	}

	private static void appendCss(StringBuilder builder, String block) {
		if (builder.length() > 0) {
			builder.append(' ');
		}
		builder.append(block);
	}

	/**
	 * タグアイコンのインライン SVG data URI を返す（外部 URL 非依存・テーマ別配色）。
	 */
	private static String buildTagIconDataUri(boolean isDarkMode) {
		String encodedColor = isDarkMode ? "%239ca3af" : "%23999999";
		return "data:image/svg+xml,%3Csvg%20xmlns%3D%27http%3A%2F%2Fwww.w3.org%2F2000%2Fsvg%27%20viewBox%3D%270%200%2016%2016%27%3E%3Cpath%20fill%3D%27"
				+ encodedColor
				+ "%27%20fill-rule%3D%27evenodd%27%20d%3D%27M2%202h5.2l6.5%206.5-5.2%205.2L2%207.2V2zm3.2%202a1.2%201.2%200%201%200%200%202.4%201.2%201.2%200%200%200%200-2.4z%27%2F%3E%3C%2Fsvg%3E";
	}

	/**
	 * パンくず矢印アイコンのインライン SVG data URI を返す（外部 URL 非依存・テーマ別配色）。
	 */
	private static String buildBreadcrumbArrowDataUri(boolean isDarkMode) {
		String encodedColor = isDarkMode ? "%238b949e" : "%23cccccc";
		return "data:image/svg+xml,%3Csvg%20xmlns%3D%27http%3A%2F%2Fwww.w3.org%2F2000%2Fsvg%27%20viewBox%3D%270%200%208%2014%27%3E%3Cpath%20fill%3D%27none%27%20stroke%3D%27"
				+ encodedColor
				+ "%27%20stroke-width%3D%272%27%20d%3D%27M1%201l6%206-6%206%27%2F%3E%3C%2Fsvg%3E";
	}

	/**
	 * はてなブックマークのコメント欄（.hatebu-comment）向け CSS を返す。
	 */
	private static String getCommentListCss(boolean isDarkMode) {
		String commentBorder = isDarkMode ? "rgba(255, 255, 255, 0.30)" : "#666666";
		String dividerColor = isDarkMode ? "rgba(255, 255, 255, 0.14)" : "#ececec";
		String mutedColor = isDarkMode ? "#9ca3af" : "#777777";
		String tagColor = isDarkMode ? "#9ca3af" : "#888888";
		String tagIconUri = buildTagIconDataUri(isDarkMode);

		return ".hatebu-comment:not(#fm-s) { border: 2px solid " + commentBorder + "; padding: 10px; margin-top: 0; text-align: left; max-width: 100%; box-sizing: border-box; } "
				// マージンリセットは後続の個別マージン規則より先に定義する
				+ ".hatebu-comment:not(#fm-s) * { margin-top: 0; } "
				// ユーザーアイコン（32x32 固定サイズを ArticleImageWebViewSupport から保護する）
				+ ".hatebu-comment:not(#fm-s) img { width: 32px !important; height: 32px !important; max-width: 32px !important; min-width: 32px !important; border-radius: 3px; position: absolute; display: inline-block !important; top: 14px; left: 10px; margin: 0 !important; vertical-align: middle; object-fit: cover; } "
				+ ".hatebu-comment:not(#fm-s) .entry-comment-username { margin-right: 1em; font-weight: 600; } "
				+ ".hatebu-comment:not(#fm-s) .entry-comment-contents { display: block; border-bottom: 1px solid " + dividerColor + "; position: relative; margin: 0; padding: 9px 12px 9px 52px; min-height: 50px; font-size: 0.85em; line-height: 1.45; overflow-wrap: anywhere; box-sizing: border-box; } "
				+ ".hatebu-comment:not(#fm-s) .entry-comment-contents:last-child { border-bottom: none; } "
				+ ".hatebu-comment:not(#fm-s) .entry-comment-meta { margin: 2px 0 0 0; color: " + mutedColor + "; } "
				+ ".hatebu-comment:not(#fm-s) .entry-comment-tags { display: inline; margin: 0 0 0 5px; padding-left: 0; list-style: none; } "
				+ ".hatebu-comment:not(#fm-s) .entry-comment-tags li { display: inline; color: " + tagColor + "; margin: 0 6px 0 0; padding: 0; list-style: none; } "
				// :first-child は li より後に配置し、タグアイコンと左余白を上書き適用する
				+ ".hatebu-comment:not(#fm-s) .entry-comment-tags li:first-child { background: url(\"" + tagIconUri + "\") no-repeat left center; background-size: 10px 10px; padding: 0 0 0 14px; }";
	}

	/**
	 * はてなブックマークの関連記事欄（.entry-relationContents）向け CSS を返す。
	 */
	private static String getRelationContentsCss(boolean isDarkMode) {
		String sectionBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#efefef";
		String dividerColor = isDarkMode ? "rgba(255, 255, 255, 0.14)" : "#ececec";
		String titleLinkColor = isDarkMode ? "#e6edf3" : "#333333";
		String usersLinkColor = isDarkMode ? "#ff6b86" : "#ff4166";
		String mutedColor = isDarkMode ? "#9ca3af" : "#777777";

		return ".entry-relationContents:not(#fm-s) { margin-top: 1em; text-align: left; max-width: 100%; box-sizing: border-box; } "
				// マージンリセットは後続の個別マージン規則より先に定義する
				+ ".entry-relationContents:not(#fm-s) * { margin-top: 0; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-sectionTitle { background: " + sectionBg + "; font-size: 0.9em; line-height: 1.4; margin: 0; padding: 6px 10px; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-list { margin: 0 0 24px 0; padding-left: 0; list-style: none; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-list > li { border-bottom: 1px solid " + dividerColor + "; margin: 0; padding: 10px 10px 10px 36px; list-style: none; display: flex; align-items: center; font-size: 0.85em; position: relative; box-sizing: border-box; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-list > li > a { flex-shrink: 0; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-text { flex: 1; min-width: 0; position: relative; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-text > p { margin: 4px 0 0 0; padding: 0; line-height: 1.3; overflow-wrap: anywhere; } "
				// ファビコン（16x16 固定サイズを ArticleImageWebViewSupport から保護する）
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-favicon { position: absolute; top: 3px; left: -26px; display: inline-block !important; width: 16px !important; height: 16px !important; max-width: 16px !important; min-width: 16px !important; margin: 0 !important; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-title { margin: 0; padding: 0; font-size: 1em; line-height: 1.35; overflow: hidden; overflow-wrap: break-word; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-title a { color: " + titleLinkColor + "; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-users { font-size: 0.95em; margin: 0 10px 0 0; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-users a { color: " + usersLinkColor + "; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-domain { font-size: 0.95em; color: " + mutedColor + "; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-domain a { color: " + mutedColor + "; } "
				+ ".entry-relationContents:not(#fm-s) .entry-relationContents-thumb { display: inline-block !important; width: 50px; height: 50px; flex-shrink: 0; margin: 0 0 0 10px; vertical-align: middle; background-size: cover; background-position: center; border-radius: 3px; }";
	}

	/**
	 * はてなブックマークのコメント個別ページ向け CSS を返す。
	 * 他サイトの .breadcrumb / .comment-body への誤爆を防ぐため :has() で固有子要素に限定する。
	 */
	private static String getCommentPermalinkPageCss(boolean isDarkMode) {
		String mutedColor = isDarkMode ? "#9ca3af" : "#777777";
		String commentBoxBorder = isDarkMode ? "rgba(255, 255, 255, 0.35)" : "#666666";
		String arrowIconUri = buildBreadcrumbArrowDataUri(isDarkMode);

		return ".breadcrumb:has(.breadcrumb-home):not(#fm-s) { color: " + mutedColor + "; display: flex; flex-wrap: wrap; align-items: center; row-gap: 4px; flex-grow: 1; font-size: 0.8em; line-height: 1.4; overflow: hidden; margin: 0 0 8px 0; padding-left: 0; max-width: 100%; box-sizing: border-box; text-align: left; } "
				+ ".breadcrumb:has(.breadcrumb-home):not(#fm-s) li { background: url(\"" + arrowIconUri + "\") no-repeat right center / 8px 15px; flex-shrink: 0; margin: 0 8px 0 0; padding: 0 18px 0 0; list-style: none; max-width: 100%; box-sizing: border-box; } "
				// :last-child は li より後に配置し、末尾項目の矢印と右余白を除去する
				+ ".breadcrumb:has(.breadcrumb-home):not(#fm-s) li:last-child { background: none; margin-right: 0; padding-right: 0; } "
				// パンくずホームアイコン（16x16 固定サイズを ArticleImageWebViewSupport から保護する）
				+ ".breadcrumb:has(.breadcrumb-home):not(#fm-s) .breadcrumb-home { height: 16px !important; width: 16px !important; max-width: 16px !important; min-width: 16px !important; margin: 0 !important; display: inline-block !important; vertical-align: middle; } "
				+ ".comment-body:has(> .comment-body-contents):not(#fm-s), .comment-entry:not(#fm-s) { border: 2px dotted " + commentBoxBorder + "; padding: 10px; margin: 10px auto; max-width: 100%; box-sizing: border-box; text-align: left; }";
	}

	/**
	 * はてなブックマークのエントリ個別ページ向け CSS を返す。
	 * .entry-comment-contents:not(#fm-s)（詳細度 (1, 1, 0)）は
	 * .hatebu-comment:not(#fm-s) .entry-comment-contents（詳細度 (1, 2, 0)）より低いため共存時も干渉しない。
	 */
	private static String getEntryPageCss(boolean isDarkMode) {
		String infoBorder = isDarkMode ? "rgba(255, 255, 255, 0.22)" : "#cccccc";
		String dividerColor = isDarkMode ? "rgba(255, 255, 255, 0.14)" : "#ececec";

		return ".entry-user-icon:not(#fm-s) img { width: 32px !important; height: 32px !important; max-width: 32px !important; min-width: 32px !important; border-radius: 3px; vertical-align: middle; display: inline-block !important; margin: 0 !important; object-fit: cover; } "
				+ ".entry-info-title:not(#fm-s), .entry-info-meta:not(#fm-s) { border: 1px solid " + infoBorder + "; margin: 0 0 16px; position: relative; padding: 14px; max-width: 100%; box-sizing: border-box; text-align: left; } "
				+ ".entry-comment-contents:not(#fm-s) { border-bottom: 1px solid " + dividerColor + "; display: block; font-size: 0.85em; line-height: 1.45; margin: 0; padding: 9px 12px 9px 52px; position: relative; overflow-wrap: anywhere; box-sizing: border-box; text-align: left; } "
				+ ".entry-comment-permalink:not(#fm-s) { display: none !important; }";
	}
}
