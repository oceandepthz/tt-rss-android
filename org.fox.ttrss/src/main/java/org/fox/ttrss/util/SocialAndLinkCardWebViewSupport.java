package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して Bluesky 投稿・スレッド（.bsky-*）、OGP リンクカード（aside.fm-site-head-info）、
 * Qiita リンクカード（.custom-link-card）を検出し、ライト／ダーク両テーマおよび狭幅画面（max-width: 600px）へ
 * 対応した専用 CSS をオンデマンド注入する補助クラス（JavaScript 設定 OFF で動作）。
 */
public final class SocialAndLinkCardWebViewSupport {

	/**
	 * 記事 HTML に対する対象マークアップの検出結果。
	 */
	public static final class Detection {
		private static final Detection EMPTY = new Detection(false, false, false);

		private final boolean hasBluesky;
		private final boolean hasOgpLinkCard;
		private final boolean hasQiitaLinkCard;

		private Detection(boolean hasBluesky, boolean hasOgpLinkCard, boolean hasQiitaLinkCard) {
			this.hasBluesky = hasBluesky;
			this.hasOgpLinkCard = hasOgpLinkCard;
			this.hasQiitaLinkCard = hasQiitaLinkCard;
		}

		/**
		 * 検出なしを表す空の結果を返す。
		 *
		 * @return 空の検出結果
		 */
		public static Detection empty() {
			return EMPTY;
		}

		/**
		 * いずれかの対象要素が検出されたかを返す。
		 *
		 * @return 1 つ以上検出された場合 true
		 */
		public boolean hasAny() {
			return hasBluesky || hasOgpLinkCard || hasQiitaLinkCard;
		}

		/**
		 * Bluesky 投稿・スレッド（.bsky-*）が検出されたかを返す。
		 *
		 * @return 検出された場合 true
		 */
		public boolean hasBluesky() {
			return hasBluesky;
		}

		/**
		 * OGP リンクカード（aside.fm-site-head-info）が検出されたかを返す。
		 *
		 * @return 検出された場合 true
		 */
		public boolean hasOgpLinkCard() {
			return hasOgpLinkCard;
		}

		/**
		 * Qiita リンクカード（.custom-link-card）が検出されたかを返す。
		 *
		 * @return 検出された場合 true
		 */
		public boolean hasQiitaLinkCard() {
			return hasQiitaLinkCard;
		}
	}

	private SocialAndLinkCardWebViewSupport() {
	}

	/**
	 * 記事 HTML 内に対象のソーシャル投稿・リンクカード要素が存在するかを検出する。
	 * 候補キーワードを含まない通常記事は Jsoup パースを行わず高速スキップし、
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
		boolean maybeBluesky = lower.contains("bsky-");
		boolean maybeOgpLinkCard = lower.contains("fm-site-head-info");
		boolean maybeQiitaLinkCard = lower.contains("custom-link-card");
		if (!maybeBluesky && !maybeOgpLinkCard && !maybeQiitaLinkCard) {
			return Detection.empty();
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasBluesky = maybeBluesky && hasBlueskyClassPrefix(body);
		boolean hasOgpLinkCard = maybeOgpLinkCard && !body.select("aside.fm-site-head-info").isEmpty();
		boolean hasQiitaLinkCard = maybeQiitaLinkCard && !body.select(".custom-link-card").isEmpty();

		if (!hasBluesky && !hasOgpLinkCard && !hasQiitaLinkCard) {
			return Detection.empty();
		}
		return new Detection(hasBluesky, hasOgpLinkCard, hasQiitaLinkCard);
	}

	/**
	 * body 配下に "bsky-" で始まるクラス名を持つ要素が存在するかを厳密判定する。
	 * my-bsky-foo のような無関係なクラス名での誤検出を避けるため、トークン単位で前方一致を確認する。
	 */
	private static boolean hasBlueskyClassPrefix(Element body) {
		for (Element el : body.select("[class*=\"bsky-\"]")) {
			for (String className : el.classNames()) {
				if (className.startsWith("bsky-")) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * 検出された種別のみに対応するライト／ダーク両テーマ対応 CSS を連結して返す。
	 * ArticleImageWebViewSupport の img:not(...)（詳細度 (0, 7, 1)）を上回るため、
	 * 全セレクタに :not(#fm-s) を付与し、寸法保護が必要な画像・SVG ルールへ !important を併用する。
	 *
	 * @param detection 検出結果
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return 注入用 CSS ルール文字列（未検出時は空文字）
	 */
	public static String getCss(Detection detection, boolean isDarkMode) {
		if (detection == null || !detection.hasAny()) {
			return "";
		}

		StringBuilder css = new StringBuilder();
		if (detection.hasBluesky()) {
			appendCss(css, getBlueskyCss(isDarkMode));
		}
		if (detection.hasOgpLinkCard()) {
			appendCss(css, getOgpLinkCardCss(isDarkMode));
		}
		if (detection.hasQiitaLinkCard()) {
			appendCss(css, getQiitaLinkCardCss(isDarkMode));
		}
		return css.toString();
	}

	private static void appendCss(StringBuilder builder, String section) {
		if (builder.length() > 0) {
			builder.append(' ');
		}
		builder.append(section);
	}

	/**
	 * Bluesky 投稿・スレッド（.bsky-*）用の CSS ルールを返す。
	 * .bsky-reply-wrapper は .bsky-thread の兄弟要素として出力されるため、
	 * 各 .bsky-* セレクタ自身に :not(#fm-s) を付与して詳細度を確保する。
	 */
	private static String getBlueskyCss(boolean isDarkMode) {
		String cardBg = isDarkMode ? "rgba(255, 255, 255, 0.05)" : "#ffffff";
		String cardHoverBg = isDarkMode ? "rgba(255, 255, 255, 0.09)" : "#f7f9f9";
		String quoteBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#f8fafc";
		String quoteHoverBg = isDarkMode ? "rgba(255, 255, 255, 0.12)" : "#f1f5f9";
		String threadBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#e1e8ed";
		String cardBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#cfd9de";
		String metaBorder = isDarkMode ? "rgba(255, 255, 255, 0.14)" : "#eff3f4";
		String replyBorder = isDarkMode ? "rgba(255, 255, 255, 0.20)" : "#e1e8ed";
		String textColor = isDarkMode ? "#e7e9ea" : "#0f1419";
		String mutedColor = isDarkMode ? "#8b98a5" : "#536471";
		String placeholderBg = isDarkMode ? "rgba(255, 255, 255, 0.22)" : "#cbd5e1";
		String badgeColor = isDarkMode ? "#3b9eff" : "#208bfe";

		// マージンリセットは後続の margin-top 付きルールより先に定義する
		return ".bsky-thread:not(#fm-s) *, .bsky-reply-wrapper:not(#fm-s) * { margin-top: 0; } "
				+ ".bsky-thread:not(#fm-s) { font-family: -apple-system, BlinkMacSystemFont, \"Segoe UI\", Roboto, Helvetica, Arial, sans-serif; width: 100%; max-width: 650px; margin: 16px 0; padding: 16px; background: " + cardBg + "; border: 1px solid " + threadBorder + "; border-radius: 12px; color: " + textColor + "; text-align: left; box-sizing: border-box; } "
				+ ".bsky-post:not(#fm-s) { display: flex; flex-direction: column; } "
				+ ".bsky-post__header:not(#fm-s) { display: flex; align-items: center; margin-bottom: 12px; } "
				+ ".bsky-post__avatar-wrapper:not(#fm-s) { margin-right: 12px; flex-shrink: 0; } "
				+ ".bsky-post__avatar-img:not(#fm-s) { width: 48px !important; height: 48px !important; min-width: 48px !important; max-width: 48px !important; border-radius: 50%; object-fit: cover !important; display: block; margin: 0 !important; } "
				+ ".bsky-post__avatar-placeholder:not(#fm-s) { display: block !important; width: 48px !important; height: 48px !important; border-radius: 50%; background-color: " + placeholderBg + "; } "
				+ ".bsky-post__user-info:not(#fm-s) { display: flex; flex-direction: column; min-width: 0; } "
				+ ".bsky-post__display-name-row:not(#fm-s) { display: flex; align-items: center; gap: 4px; } "
				+ ".bsky-post__display-name:not(#fm-s) { font-weight: 700; font-size: 16px; color: " + textColor + "; text-decoration: none; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; } "
				+ ".bsky-post__display-name:not(#fm-s):hover { text-decoration: underline; } "
				+ ".bsky-post__badge:not(#fm-s) { display: inline-flex; align-items: center; color: " + badgeColor + "; flex-shrink: 0; } "
				+ ".bsky-post__handle:not(#fm-s) { font-size: 14px; color: " + mutedColor + "; text-decoration: none; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; } "
				+ ".bsky-post__handle:not(#fm-s):hover { text-decoration: underline; } "
				+ ".bsky-post__body:not(#fm-s) { margin-bottom: 12px; } "
				+ ".bsky-post__text:not(#fm-s) { font-size: 16px; line-height: 1.5; word-break: break-word; color: " + textColor + "; } "
				+ ".bsky-svg-icon:not(#fm-s) { width: 18px !important; height: 18px !important; min-width: 18px !important; max-width: 18px !important; fill: currentColor; vertical-align: middle; flex-shrink: 0; } "
				// 空の SVG 図形要素が非表示ルールで消えないように保護する
				+ ".bsky-svg-icon:not(#fm-s) :empty { display: initial !important; } "
				+ ".bsky-embed:not(#fm-s) { margin-top: 12px; } "
				+ ".bsky-embed-card:not(#fm-s) { display: flex; flex-direction: column; border: 1px solid " + cardBorder + "; border-radius: 12px; overflow: hidden; text-decoration: none; color: inherit; background: " + cardBg + "; transition: background-color 0.2s; } "
				+ ".bsky-embed-card:not(#fm-s):hover { background-color: " + cardHoverBg + "; text-decoration: none; } "
				+ ".bsky-embed-card__thumb:not(#fm-s) { width: 100% !important; max-width: 100% !important; min-width: 0 !important; height: auto !important; max-height: 250px; object-fit: cover !important; display: block; margin: 0 !important; } "
				+ ".bsky-embed-card__body:not(#fm-s) { padding: 10px 14px; } "
				+ ".bsky-embed-card__title:not(#fm-s) { font-weight: 600; font-size: 15px; line-height: 1.3; margin-bottom: 4px; color: " + textColor + "; } "
				+ ".bsky-embed-card__description:not(#fm-s) { font-size: 13px; color: " + mutedColor + "; line-height: 1.4; margin-bottom: 6px; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; } "
				+ ".bsky-embed-card__domain:not(#fm-s) { font-size: 12px; color: " + mutedColor + "; display: flex; align-items: center; gap: 4px; } "
				+ ".bsky-embed-gallery:not(#fm-s) { display: flex; flex-wrap: wrap; gap: 6px; border-radius: 12px; overflow: hidden; } "
				+ ".bsky-embed-gallery__item:not(#fm-s) { flex: 1 1 calc(50% - 6px); min-width: 120px; max-height: 280px; overflow: hidden; } "
				+ ".bsky-embed-gallery__item:not(#fm-s) > a { display: block; width: 100%; height: 100%; } "
				+ ".bsky-embed-gallery__img:not(#fm-s) { width: 100% !important; max-width: 100% !important; height: 100% !important; object-fit: cover !important; display: block; margin: 0 !important; border-radius: 6px; } "
				+ ".bsky-quote-card:not(#fm-s) { display: block; border: 1px solid " + cardBorder + "; border-radius: 10px; padding: 10px 12px; text-decoration: none; color: inherit; background: " + quoteBg + "; margin-top: 8px; } "
				+ ".bsky-quote-card:not(#fm-s):hover { background: " + quoteHoverBg + "; text-decoration: none; } "
				+ ".bsky-quote-card__header:not(#fm-s) { display: flex; align-items: center; gap: 6px; margin-bottom: 4px; } "
				+ ".bsky-quote__avatar-img:not(#fm-s) { width: 20px !important; height: 20px !important; min-width: 20px !important; max-width: 20px !important; flex-shrink: 0; border-radius: 50%; object-fit: cover !important; display: block; margin: 0 !important; } "
				+ ".bsky-quote-card__display-name:not(#fm-s) { font-weight: 600; font-size: 13px; color: " + textColor + "; } "
				+ ".bsky-quote-card__handle:not(#fm-s) { font-size: 12px; color: " + mutedColor + "; } "
				+ ".bsky-quote-card__text:not(#fm-s) { font-size: 13px; line-height: 1.4; color: " + textColor + "; word-break: break-word; } "
				+ ".bsky-post__meta:not(#fm-s) { font-size: 14px; color: " + mutedColor + "; padding-bottom: 12px; border-bottom: 1px solid " + metaBorder + "; margin-bottom: 12px; } "
				+ ".bsky-post__stats:not(#fm-s) { display: flex; gap: 16px; flex-wrap: wrap; font-size: 14px; color: " + mutedColor + "; } "
				+ ".bsky-post__stat-count:not(#fm-s) { color: " + textColor + "; } "
				+ ".bsky-reply-wrapper:not(#fm-s) { margin-top: 10px; padding-left: 12px; border-left: 2px solid " + replyBorder + "; text-align: left; box-sizing: border-box; } "
				+ ".bsky-reply-item:not(#fm-s) { display: flex; margin-bottom: 12px; } "
				+ ".bsky-reply-item__avatar-column:not(#fm-s) { margin-right: 10px; display: flex; flex-direction: column; align-items: center; flex-shrink: 0; } "
				+ ".bsky-reply-item__avatar-img:not(#fm-s) { width: 36px !important; height: 36px !important; min-width: 36px !important; max-width: 36px !important; border-radius: 50%; object-fit: cover !important; display: block; margin: 0 !important; } "
				+ ".bsky-reply-item__avatar-placeholder:not(#fm-s) { display: block !important; width: 36px !important; height: 36px !important; border-radius: 50%; background-color: " + placeholderBg + "; } "
				+ ".bsky-reply-item__thread-line:not(#fm-s) { display: block !important; flex: 1; width: 2px; background-color: transparent; min-height: 8px; } "
				+ ".bsky-reply-item__body-column:not(#fm-s) { flex: 1; min-width: 0; } "
				+ ".bsky-reply-item__header:not(#fm-s) { display: flex; align-items: center; gap: 6px; margin-bottom: 2px; flex-wrap: wrap; } "
				+ ".bsky-reply-item__display-name:not(#fm-s) { font-weight: 700; font-size: 14px; color: " + textColor + "; text-decoration: none; } "
				+ ".bsky-reply-item__display-name:not(#fm-s):hover { text-decoration: underline; } "
				+ ".bsky-reply-item__handle:not(#fm-s) { font-size: 13px; color: " + mutedColor + "; text-decoration: none; } "
				+ ".bsky-reply-item__handle:not(#fm-s):hover { text-decoration: underline; } "
				+ ".bsky-reply-item__time-link:not(#fm-s) { font-size: 13px; color: " + mutedColor + "; text-decoration: none; } "
				+ ".bsky-reply-item__time-link:not(#fm-s):hover { text-decoration: underline; } "
				+ ".bsky-reply-item__text:not(#fm-s) { font-size: 14px; line-height: 1.4; word-break: break-word; color: " + textColor + "; } "
				+ "@media (max-width: 600px) { .bsky-thread:not(#fm-s) { padding: 12px; } }";
	}

	/**
	 * OGP リンクカード（aside.fm-site-head-info）用の CSS ルールを返す。
	 */
	private static String getOgpLinkCardCss(boolean isDarkMode) {
		String cardBg = isDarkMode ? "rgba(255, 255, 255, 0.05)" : "#fff";
		String cardHoverBg = isDarkMode ? "rgba(255, 255, 255, 0.09)" : "#f9f9f9";
		String cardBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#e1e4e8";
		String titleColor = isDarkMode ? "#e7e9ea" : "#333";
		String descColor = isDarkMode ? "#b0bac4" : "#586069";
		String domainColor = isDarkMode ? "#8b98a5" : "#6a737d";

		String p = "aside.fm-site-head-info:not(#fm-s)";

		// マージンリセットは後続の余白付きルールより先に定義する
		return p + " * { margin-top: 0; } "
				+ p + " { display: block !important; margin: 1em 0 !important; max-width: 720px !important; text-align: left !important; box-sizing: border-box !important; } "
				+ p + " > a { display: flex !important; flex-direction: row !important; align-items: stretch !important; border: 1px solid " + cardBorder + " !important; border-radius: 6px !important; text-decoration: none !important; background-color: " + cardBg + " !important; overflow: hidden !important; color: " + titleColor + " !important; transition: background-color 0.2s !important; box-sizing: border-box !important; width: auto !important; max-width: 100% !important; } "
				+ p + " > a:hover { background-color: " + cardHoverBg + " !important; text-decoration: none !important; } "
				+ p + " img.fm-site-head-info__favicon { flex: 0 0 auto !important; width: 16px !important; height: 16px !important; min-width: 16px !important; max-width: 16px !important; min-height: 16px !important; max-height: 16px !important; object-fit: contain !important; margin: 14px 0 0 12px !important; align-self: flex-start !important; display: block !important; border: none !important; padding: 0 !important; float: none !important; } "
				+ p + " .fm-site-head-info__body { flex: 1 1 auto !important; min-width: 0 !important; padding: 12px 16px !important; display: flex !important; flex-direction: column !important; justify-content: center !important; box-sizing: border-box !important; width: auto !important; margin: 0 !important; border: none !important; background: transparent !important; } "
				+ p + " .fm-site-head-info__title { font-size: 15px !important; font-weight: 600 !important; color: " + titleColor + " !important; line-height: 1.3 !important; margin: 0 0 4px 0 !important; padding: 0 !important; overflow: hidden !important; text-overflow: ellipsis !important; display: -webkit-box !important; -webkit-line-clamp: 2 !important; -webkit-box-orient: vertical !important; border: none !important; background: transparent !important; } "
				+ p + " .fm-site-head-info__description { font-size: 13px !important; color: " + descColor + " !important; line-height: 1.4 !important; margin: 0 0 4px 0 !important; padding: 0 !important; overflow: hidden !important; text-overflow: ellipsis !important; display: -webkit-box !important; -webkit-line-clamp: 2 !important; -webkit-box-orient: vertical !important; border: none !important; background: transparent !important; } "
				+ p + " .fm-site-head-info__domain { font-size: 12px !important; color: " + domainColor + " !important; white-space: nowrap !important; overflow: hidden !important; text-overflow: ellipsis !important; margin: 0 !important; padding: 0 !important; border: none !important; background: transparent !important; } "
				+ p + " img.fm-site-head-info__image { flex: 0 0 auto !important; width: 160px !important; height: 90px !important; min-width: 160px !important; max-width: 160px !important; min-height: 90px !important; max-height: 90px !important; object-fit: cover !important; margin: 0 !important; padding: 0 !important; display: block !important; border: none !important; float: none !important; } "
				+ "@media (max-width: 600px) { "
				+ p + " img.fm-site-head-info__image { width: 100px !important; height: 70px !important; min-width: 100px !important; max-width: 100px !important; min-height: 70px !important; max-height: 70px !important; } "
				+ p + " .fm-site-head-info__body { padding: 8px 12px !important; } "
				+ p + " .fm-site-head-info__title { font-size: 13px !important; } "
				+ "}";
	}

	/**
	 * Qiita リンクカード（.custom-link-card）用の CSS ルールを返す。
	 */
	private static String getQiitaLinkCardCss(boolean isDarkMode) {
		String cardBg = isDarkMode ? "rgba(255, 255, 255, 0.05)" : "#fff";
		String cardHoverBg = isDarkMode ? "rgba(255, 255, 255, 0.09)" : "#f9f9f9";
		String cardBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#e1e4e8";
		String titleColor = isDarkMode ? "#e7e9ea" : "#333";
		String domainColor = isDarkMode ? "#8b98a5" : "#6a737d";

		String p = ".custom-link-card:not(#fm-s)";

		// マージンリセットは後続の余白付きルールより先に定義する
		return p + " * { margin: 0; } "
				+ p + " { height: 112px; width: 100%; max-width: 720px; margin: 1.5em 0; text-align: left; box-sizing: border-box; } "
				+ p + " a { display: flex; align-items: stretch; height: 100%; border: 1px solid " + cardBorder + "; border-radius: 6px; text-decoration: none; background-color: " + cardBg + "; color: " + titleColor + "; overflow: hidden; box-sizing: border-box; transition: background-color 0.2s; } "
				+ p + " a:hover { background-color: " + cardHoverBg + "; text-decoration: none; } "
				+ p + " a > div { padding: 12px 16px; display: flex; flex-direction: column; justify-content: center; flex: 1; min-width: 0; box-sizing: border-box; } "
				+ p + " a > div > div { display: block; flex: 0 0 auto; padding: 0; font-size: 15px; font-weight: 600; color: " + titleColor + "; line-height: 1.3; margin-bottom: 4px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; } "
				+ p + " a > div > span { display: block; font-size: 12px; color: " + domainColor + "; line-height: 1.3; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; } "
				+ p + " a > img { width: 224px !important; min-width: 224px !important; max-width: 224px !important; height: 100% !important; flex-shrink: 0; object-fit: cover !important; margin: 0 !important; display: block; } "
				+ "@media (max-width: 600px) { "
				+ p + " { height: 90px; } "
				+ p + " a > img { width: 120px !important; min-width: 120px !important; max-width: 120px !important; height: 100% !important; } "
				+ p + " a > div { padding: 8px 12px; } "
				+ p + " a > div > div { font-size: 13px; } "
				+ "}";
	}
}
