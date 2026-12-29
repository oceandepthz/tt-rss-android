package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * 記事表示用 WebView に対して、af_feedmod の init.css へ移行された主要・個別サイト向けの
 * CSS をオンデマンドで検出・注入する補助クラス（JS 設定 OFF で動作）。
 */
public final class SiteSpecificCssWebViewSupport {

	/**
	 * 対象となる主要・個別サイトグループ。
	 */
	public enum Site {
		NOTE_EMBED,
		YAHOO_NEWS,
		TOGETTER,
		BESTCARWEB,
		HATENA_ANOND,
		NIKKANSPORTS,
		DENFAMINICOGAMER,
		REFUGEE_FUKUZATSU,
		IMPRESS_WATCH,
		NINEDB,
		MYNAVI_NEWS
	}

	/**
	 * 記事 HTML に対するサイト固有マークアップの検出結果。
	 */
	public static final class Detection {
		private static final Detection EMPTY = new Detection(EnumSet.noneOf(Site.class));

		private final Set<Site> sites;

		private Detection(Set<Site> sites) {
			this.sites = Collections.unmodifiableSet(sites);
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
		 * いずれかの対象サイトが検出されたかを返す。
		 *
		 * @return 1 つ以上検出された場合 true
		 */
		public boolean hasAny() {
			return !sites.isEmpty();
		}

		/**
		 * 指定したサイトが検出されたかを返す。
		 *
		 * @param site 判定対象サイト
		 * @return 検出された場合 true
		 */
		public boolean has(Site site) {
			return site != null && sites.contains(site);
		}

		/**
		 * 検出されたサイトの不変集合を返す。
		 *
		 * @return 検出サイトの集合
		 */
		public Set<Site> getSites() {
			return sites;
		}
	}

	private SiteSpecificCssWebViewSupport() {
	}

	/**
	 * 記事 HTML 内に各サイト固有のマークアップが存在するかを検出する。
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
		boolean maybeNoteEmbed = lower.contains("note-embed");
		boolean maybeYahooNews = lower.contains("highlightsearchtarget");
		boolean maybeTogetter = lower.contains("info_status_box") || lower.contains("list_box");
		boolean maybeBestcarweb = lower.contains("swiper-main");
		boolean maybeHatenaAnond = lower.contains("sanchor")
				|| lower.contains("refererlist")
				|| (lower.contains("<h2") && lower.contains("span") && lower.contains("date"));
		boolean maybeNikkansports = lower.contains("nipc.jp/") || lower.contains("artphotothumb");
		boolean maybeDenfaminicogamer = lower.contains("entry-profile-icon-");
		boolean maybeRefugeeFukuzatsu = lower.contains("author_head");
		boolean maybeImpressWatch = lower.contains("image-wrap") || lower.contains("hdg-03");
		boolean maybeNineDb = lower.contains("data_body");
		boolean maybeMynaviNews = lower.contains("articleheader_") || lower.contains("photo_table");

		if (!maybeNoteEmbed
				&& !maybeYahooNews
				&& !maybeTogetter
				&& !maybeBestcarweb
				&& !maybeHatenaAnond
				&& !maybeNikkansports
				&& !maybeDenfaminicogamer
				&& !maybeRefugeeFukuzatsu
				&& !maybeImpressWatch
				&& !maybeNineDb
				&& !maybeMynaviNews) {
			return Detection.empty();
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();
		EnumSet<Site> detected = EnumSet.noneOf(Site.class);

		if (maybeNoteEmbed && !body.select("iframe.note-embed").isEmpty()) {
			detected.add(Site.NOTE_EMBED);
		}
		if (maybeYahooNews && !body.select(".article_body.highLightSearchTarget > div > p").isEmpty()) {
			detected.add(Site.YAHOO_NEWS);
		}
		if (maybeTogetter && (!body.select(".info_status_box").isEmpty()
				|| !body.select(".list_box .tweet, .list_box .icon_30").isEmpty())) {
			detected.add(Site.TOGETTER);
		}
		if (maybeBestcarweb && !body.select(".swiper-main > .swiper-wrapper > .swiper-slide").isEmpty()) {
			detected.add(Site.BESTCARWEB);
		}
		if (maybeHatenaAnond && (!body.select("h2 > a > span.date").isEmpty()
				|| !body.select(".body > .section > h3 > a > span.sanchor").isEmpty()
				|| !body.select(".refererlist > .caption").isEmpty())) {
			detected.add(Site.HATENA_ANOND);
		}
		if (maybeNikkansports && (!body.select("dt > a > img[src*=\"nipc.jp/\"][src$=\"/blank.gif\"]").isEmpty()
				|| !body.select("#artPhotoThumb li a img").isEmpty())) {
			detected.add(Site.NIKKANSPORTS);
		}
		if (maybeDenfaminicogamer && !body.select(
				".entry-profile-icon-wrapper, .entry-profile-icon-prof, .entry-profile-icon-box, "
						+ ".entry-profile-icon-img, .entry-profile-icon-textbox").isEmpty()) {
			detected.add(Site.DENFAMINICOGAMER);
		}
		if (maybeRefugeeFukuzatsu && !body.select("#author_head").isEmpty()) {
			detected.add(Site.REFUGEE_FUKUZATSU);
		}
		if (maybeImpressWatch && (!body.select(".image-wrap > .inner").isEmpty()
				|| !body.select(".hdg-03").isEmpty())) {
			detected.add(Site.IMPRESS_WATCH);
		}
		if (maybeNineDb && !body.select("#data_body").isEmpty()) {
			detected.add(Site.NINEDB);
		}
		if (maybeMynaviNews && !body.select(
				".articleHeader_info, .articleHeader_img, .articleHeader_update, "
						+ ".articleHeader_last, .photo_table, .photo_table__caption").isEmpty()) {
			detected.add(Site.MYNAVI_NEWS);
		}

		return detected.isEmpty() ? Detection.empty() : new Detection(detected);
	}

	/**
	 * 検出結果に対応するサイト固有 CSS ブロックを結合して返す。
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
		if (detection.has(Site.NOTE_EMBED)) {
			appendCss(css, getNoteEmbedCss());
		}
		if (detection.has(Site.YAHOO_NEWS)) {
			appendCss(css, getYahooNewsCss());
		}
		if (detection.has(Site.TOGETTER)) {
			appendCss(css, getTogetterCss());
		}
		if (detection.has(Site.BESTCARWEB)) {
			appendCss(css, getBestcarwebCss());
		}
		if (detection.has(Site.HATENA_ANOND)) {
			appendCss(css, getHatenaAnondCss(isDarkMode));
		}
		if (detection.has(Site.NIKKANSPORTS)) {
			appendCss(css, getNikkansportsCss(isDarkMode));
		}
		if (detection.has(Site.DENFAMINICOGAMER)) {
			appendCss(css, getDenfaminicogamerCss(isDarkMode));
		}
		if (detection.has(Site.REFUGEE_FUKUZATSU)) {
			appendCss(css, getRefugeeFukuzatsuCss(isDarkMode));
		}
		if (detection.has(Site.IMPRESS_WATCH)) {
			appendCss(css, getImpressWatchCss(isDarkMode));
		}
		if (detection.has(Site.NINEDB)) {
			appendCss(css, getNineDbCss());
		}
		if (detection.has(Site.MYNAVI_NEWS)) {
			appendCss(css, getMynaviNewsCss(isDarkMode));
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
	 * note.com 系埋め込み iframe（visibility:hidden のまま配信されるもの）を可視化する CSS を返す。
	 */
	private static String getNoteEmbedCss() {
		return ".note-embed:is(iframe) { visibility: visible !important; }";
	}

	/**
	 * Yahoo!ニュース本文段落の生改行を保持する CSS を返す。
	 */
	private static String getYahooNewsCss() {
		return ".article_body.highLightSearchTarget:not(#fm-s):not(#fm-s) > div > p { white-space: pre-wrap; }";
	}

	/**
	 * Togetter まとめヘッダ・旧アイコン・ツイート本文用の CSS を返す。
	 * .icon_30 は ArticleImageWebViewSupport の img:not(...) (0,7,1) を上回る詳細度で保護する。
	 */
	private static String getTogetterCss() {
		return ".info_status_box:not(#fm-s):not(#fm-s) { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 4px; } "
				+ ".info_status_box:not(#fm-s):not(#fm-s) * { margin-top: 0; } "
				+ ".info_status_box:not(#fm-s):not(#fm-s) .info_status { display: flex; flex-wrap: wrap; align-items: center; margin: 0; padding-left: 0; } "
				+ ".info_status_box:not(#fm-s):not(#fm-s) .info_status li { margin: 0 5px 0 0; padding: 0; white-space: nowrap; list-style-position: outside; list-style-type: none; } "
				+ ".info_status_box:not(#fm-s):not(#fm-s) .info_status li.user_icon_wrap { position: relative; } "
				+ ".info_status_box:not(#fm-s):not(#fm-s) .info_status li .user_icon img { border-radius: 100px; margin: 0 3px 0 0 !important; display: inline-block; } "
				+ ".info_status_box:not(#fm-s):not(#fm-s) .icon_30, .list_box:not(#fm-s):not(#fm-s) .icon_30 { border: 0 solid transparent; width: 30px !important; max-width: 30px !important; height: 30px !important; padding: 0; } "
				+ ".list_box:not(#fm-s):not(#fm-s) .tweet { white-space: pre-wrap; }";
	}

	/**
	 * bestcarweb.jp 画像ギャラリー用のモバイル向けレスポンシブグリッド CSS を返す。
	 */
	private static String getBestcarwebCss() {
		return ".swiper-main:not(#fm-s):not(#fm-s) { max-width: min(100%, 720px); } "
				+ ".swiper-main:not(#fm-s):not(#fm-s) .swiper-wrapper { display: grid; grid-template-columns: repeat(auto-fill, minmax(105px, 1fr)); grid-template-columns: repeat(auto-fill, minmax(min(100%, 105px), 1fr)); gap: 6px; margin: 0; } "
				+ ".swiper-main:not(#fm-s):not(#fm-s) .swiper-slide { min-width: 0; box-sizing: border-box; margin: 0; } "
				+ ".swiper-main:not(#fm-s):not(#fm-s) .swiper-slide img { width: 100%; max-width: 100% !important; height: auto !important; display: block; margin: 0 !important; }";
	}

	/**
	 * はてな匿名ダイアリー用の CSS を返す（ライト/ダーク両テーマ対応）。
	 */
	private static String getHatenaAnondCss(boolean isDarkMode) {
		String headingBg = isDarkMode ? "#3b5fc4" : "#5279e7";
		String accentBorder = isDarkMode ? "#5b82f0" : "#5279e7";
		String keywordColor = isDarkMode ? "inherit" : "#000000";
		String keywordBorder = isDarkMode ? "rgba(255, 255, 255, 0.35)" : "#d0d0d0";
		String refererListBg = isDarkMode ? "rgba(82, 121, 231, 0.14)" : "#edf1fd";
		String boxCurveBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#ffffff";

		return "h2:has(> a > span.date):not(#fm-s):not(#fm-s) { background-color: " + headingBg + "; font-size: 100%; margin: 5px 0 0; padding: 3px 0 2px 10px; width: auto; text-align: left; } "
				+ "h2:has(> a > span.date):not(#fm-s):not(#fm-s) span.date { color: #ffffff; font-size: 100%; font-style: normal; margin-left: 2px; margin-right: 2px; } "
				+ ".body:has(> .section > h3 > a > span.sanchor):not(#fm-s):not(#fm-s) { border: 1px solid " + accentBorder + "; font-size: 90%; line-height: 1.5; margin-bottom: 0; margin-top: 0; padding: 3px 10px; width: auto; } "
				+ ".body:has(> .section > h3 > a > span.sanchor):not(#fm-s):not(#fm-s) a.keyword { border-bottom: 1px solid " + keywordBorder + "; color: " + keywordColor + "; text-decoration: none; } "
				+ ".refererlist:has(> .caption):not(#fm-s):not(#fm-s) { font-size: 90%; margin: 0; padding: 0; width: auto; } "
				+ ".refererlist:has(> .caption):not(#fm-s):not(#fm-s) .caption { border-bottom: 1px solid " + accentBorder + "; margin: 8px 0 0; text-align: left; } "
				+ ".refererlist:has(> .caption):not(#fm-s):not(#fm-s) ul { background-color: " + refererListBg + "; list-style-position: inside; list-style-type: circle; margin: 0; padding: 5px; } "
				+ ".refererlist:has(> .caption):not(#fm-s):not(#fm-s) ul ul { background-color: " + refererListBg + "; list-style-position: inside; list-style-type: disc; margin: 0 0 0 5%; padding: 0; } "
				+ ".refererlist:has(> .caption):not(#fm-s):not(#fm-s) li { list-style-type: disc; margin-left: 0; } "
				+ ".refererlist:has(> .caption):not(#fm-s):not(#fm-s) li li { list-style-type: circle; } "
				+ ".refererlist:has(> .caption):not(#fm-s):not(#fm-s) .box-curve { background: " + boxCurveBg + " none repeat scroll 0 0; border-radius: 6px; margin: 3px auto 8px 0; padding: 4px 0; width: 80%; max-width: 100%; } "
				+ ".refererlist:has(> .caption):not(#fm-s):not(#fm-s) .box-curve p { margin: 0; padding: 1px 6px; text-indent: 0; }";
	}

	/**
	 * 日刊スポーツの blank.gif + background-image 型メイン写真・サムネイル用の CSS を返す。
	 * ArticleImageWebViewSupport の img:not(...) (0,7,1) を上回る詳細度で固定寸法を保護する。
	 */
	private static String getNikkansportsCss(boolean isDarkMode) {
		String mainBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#f0f0f0";
		String thumbBg = isDarkMode ? "rgba(255, 255, 255, 0.12)" : "#dbe1e6";

		return "dt:not(#fm-s):not(#fm-s) > a > img[src*=\"nipc.jp/\"][src$=\"/blank.gif\"] { background-color: " + mainBg + "; background-position: center center; background-repeat: no-repeat; background-size: contain; height: 250px !important; width: 300px !important; max-width: min(100%, 300px) !important; display: block; } "
				+ "#artPhotoThumb:not(#fm-s):not(#fm-s) li a img { background-color: " + thumbBg + "; background-position: center center; background-repeat: no-repeat; background-size: contain; height: 70px !important; width: 70px !important; max-width: 70px !important; display: inline-block; margin: 0 !important; }";
	}

	/**
	 * 電ファミニコゲーマーの記事画像・キャプション・ライタープロフィール用の CSS を返す。
	 * figcaption のフォントサイズは Android WebView の基準に合わせて em 指定へ調整する。
	 */
	private static String getDenfaminicogamerCss(boolean isDarkMode) {
		String captionBg = isDarkMode ? "rgba(255, 255, 255, 0.10)" : "#e0e0e0";
		String profBg = isDarkMode ? "#3f3f46" : "#333333";
		String profColor = isDarkMode ? "#f4f4f5" : "#ffffff";
		String boxBorder = isDarkMode ? "#52525b" : "#333333";

		return "#articleBody:has(~ .entry-profile-icon-wrapper):not(#fm-s):not(#fm-s) img.size-full { width: min(100%, 500px) !important; max-width: min(100%, 500px) !important; height: auto !important; } "
				+ "#articleBody:has(~ .entry-profile-icon-wrapper):not(#fm-s):not(#fm-s) figure figcaption { background-color: " + captionBg + "; font-size: 0.85em; font-style: normal; line-height: 1.4; padding: 8px; text-align: left; } "
				+ ".entry-profile-icon-prof:not(#fm-s):not(#fm-s) { background-color: " + profBg + "; color: " + profColor + "; display: inline-block; font-size: 0.9em; padding: 5px 10px; } "
				+ ".entry-profile-icon-box:not(#fm-s):not(#fm-s) { border: 2px solid " + boxBorder + "; overflow: hidden; padding: 10px 14px; position: relative; } "
				+ ".entry-profile-icon-img:not(#fm-s):not(#fm-s) { display: block; float: left; width: 80px; } "
				+ ".entry-profile-icon-img:not(#fm-s):not(#fm-s) img { width: 80px !important; max-width: 80px !important; height: 80px !important; margin: 0 !important; object-fit: cover; } "
				+ ".entry-profile-icon-textbox:not(#fm-s):not(#fm-s) { margin-left: 96px; text-align: left; }";
	}

	/**
	 * 難民支援協会（複雑な世界）の著者ヘッダ・見出し・著者紹介用の CSS を返す。
	 * 固有 ID #author_head を起点として他サイトの #content / #author への誤爆を防ぐ。
	 */
	private static String getRefugeeFukuzatsuCss(boolean isDarkMode) {
		String headingColor = isDarkMode ? "#68cc4a" : "#46aa28";
		String authorTitleColor = isDarkMode ? "#52b8ff" : "#1ea0fa";

		return "#author_head:not(#fm-s):not(#fm-s) { display: flex; align-items: center; } "
				+ "#author_head:not(#fm-s):not(#fm-s) img { border-radius: 25px; height: 50px !important; width: 50px !important; max-width: 50px !important; margin: 0 10px 0 0 !important; object-fit: cover; flex-shrink: 0; } "
				+ "#author_head:not(#fm-s):not(#fm-s) ~ #content h2 { border-bottom: 1px solid " + headingColor + "; clear: both; color: " + headingColor + "; font-size: 100%; font-weight: bold; margin-bottom: 10px; margin-top: 30px; padding: 2px 0; width: 100%; } "
				+ "#author_head:not(#fm-s):not(#fm-s) ~ #author .author_title { border-bottom: 1px solid " + authorTitleColor + "; clear: both; color: " + authorTitleColor + "; font-size: 100%; font-weight: bold; margin-bottom: 10px; margin-top: 30px; padding: 2px 0; text-transform: uppercase; width: 100%; } "
				+ "#author_head:not(#fm-s):not(#fm-s) ~ #author .img img { height: 150px !important; width: 150px !important; max-width: min(100%, 150px) !important; margin: 4px 0 0 !important; }";
	}

	/**
	 * Impress Watch 群の画像枠・キャプション・見出し用の CSS を返す。
	 */
	private static String getImpressWatchCss(boolean isDarkMode) {
		String innerBorder = isDarkMode ? "rgba(255, 255, 255, 0.20)" : "#cccccc";
		String innerBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#efefef";
		String headingBorder = isDarkMode ? "rgba(255, 255, 255, 0.22)" : "#dadada";
		String headingAccent = isDarkMode ? "#60a5fa" : "#3366ff";

		return ".image-wrap:has(> .inner):not(#fm-s):not(#fm-s) > .inner { display: inline-block; max-width: 100%; box-sizing: border-box; margin: 0 auto 17px; padding: 5px; border: 1px solid " + innerBorder + "; background-color: " + innerBg + "; } "
				+ ".image-wrap:has(> .inner):not(#fm-s):not(#fm-s) .column span.caption { display: block; float: none; clear: both; margin: 4px 0 0; padding: 4px 2px 0; font-size: 75%; text-align: left; line-height: 1.3; } "
				+ ".hdg-03:not(#fm-s):not(#fm-s) { float: none; clear: both; margin: 0 0 7px; padding: 0 5px 7px 0; border-bottom: 1px solid " + headingBorder + "; font-size: 100%; font-weight: bold; line-height: 1.4; text-align: left; } "
				+ ".hdg-03:not(#fm-s):not(#fm-s) span { border-left-color: " + headingAccent + "; display: block; padding: 1px 0 2px 9px; border-style: solid; border-width: 0; border-left-width: 5px; }";
	}

	/**
	 * 9db.jp 本文最大幅制御用の CSS を返す。
	 */
	private static String getNineDbCss() {
		return "#data_body:not(#fm-s):not(#fm-s) { width: 100%; max-width: min(100%, 540px); }";
	}

	/**
	 * マイナビニュースの記事ヘッダ・写真テーブル・更新アイコン用の CSS を返す。
	 * キャプションはユーザー設定フォントサイズへ追従するよう em 指定とし、
	 * ダークモード時は暗色 SVG アイコンを反転して視認性を確保する。
	 */
	private static String getMynaviNewsCss(boolean isDarkMode) {
		String iconFilter = isDarkMode ? " filter: invert(0.85);" : "";

		return ".articleHeader_img:not(#fm-s):not(#fm-s), .articleHeader_info:not(#fm-s):not(#fm-s), .articleHeader_info:not(#fm-s):not(#fm-s) ~ .article { width: 100%; max-width: min(100%, 720px); } "
				+ ".photo_table__caption:not(#fm-s):not(#fm-s) { font-size: 0.85em; line-height: 1.4; text-align: left; } "
				+ ".photo_table:not(#fm-s):not(#fm-s):not(#fm-s) ul { padding-left: 0; } "
				+ ".photo_table:not(#fm-s):not(#fm-s):not(#fm-s) li { list-style-type: none; margin-left: 0; padding-left: 0; } "
				+ ".articleHeader_update:not(#fm-s):not(#fm-s)::before { content: \"\"; display: inline-block; background-image: url(\"https://news.mynavi.jp/assets/design_renewal_2020/icon-clock-df0a9cc21b443debc8978e60788cac262aba3505626ce52a8751476f48f819c2.svg\"); background-repeat: no-repeat; background-size: contain; vertical-align: middle; height: 13px; margin-right: 6px; width: 13px;" + iconFilter + " } "
				+ ".articleHeader_last:not(#fm-s):not(#fm-s)::before { content: \"\"; display: inline-block; background-image: url(\"https://news.mynavi.jp/assets/design_renewal_2020/icon-update-3111b75726a04d16953e0b0a7c14d2488250981f5d224e5eb4ae8159cb29fd54.svg\"); background-repeat: no-repeat; background-size: 11px 11px; vertical-align: middle; height: 11px; margin-right: 6px; width: 11px;" + iconFilter + " }";
	}
}
