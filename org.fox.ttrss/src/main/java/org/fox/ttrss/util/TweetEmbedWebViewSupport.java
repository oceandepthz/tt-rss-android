package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して埋め込みツイートカード（.fm-tweet-embed）および
 * 未展開 blockquote.twitter-tweet の検出と、ライト／ダーク両テーマ対応の専用 CSS を提供する補助クラス。
 */
public final class TweetEmbedWebViewSupport {

	private TweetEmbedWebViewSupport() {
	}

	/**
	 * 記事 HTML 内に展開済み .fm-tweet-embed 要素または未展開の blockquote.twitter-tweet 要素が存在するかを判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 対象要素が存在する場合 true
	 */
	public static boolean hasTweetEmbed(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return false;
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-tweet-embed") && !lower.contains("twitter-tweet")) {
			return false;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		return !doc.body().select(".fm-tweet-embed, blockquote.twitter-tweet").isEmpty();
	}

	/**
	 * 埋め込みツイートカード（.fm-tweet-embed）および未展開 blockquote.twitter-tweet 用の CSS スタイルを返す。
	 * ArticleImageWebViewSupport の img:not(...)（詳細度 (0, 7, 1)）や ArticleFragment 既定 blockquote 装飾を上回るため、
	 * 全セレクタに :not(#fm-s) を付与し、寸法保護が必要な画像ルールへ !important を併用する。
	 * 既保存記事のインライン style と共存できるよう、カード本体の background / color には !important を付けない。
	 *
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return 埋め込みツイート向け CSS ルール文字列
	 */
	public static String getTweetEmbedCss(boolean isDarkMode) {
		String cardBg = isDarkMode ? "rgba(255, 255, 255, 0.05)" : "#ffffff";
		String cardBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#cfd9de";
		String cardColor = isDarkMode ? "#e7e9ea" : "#0f1419";
		String mutedColor = isDarkMode ? "#8b98a5" : "#657786";
		String linkCardBorder = isDarkMode ? "rgba(255, 255, 255, 0.16)" : "#e1e8ed";
		String unexpandedBg = isDarkMode ? "rgba(255, 255, 255, 0.05)" : "#ffffff";
		String unexpandedBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#cfd9de";
		String unexpandedShadow = isDarkMode
				? "0 1px 3px rgba(0, 0, 0, 0.35)"
				: "0 1px 3px rgba(0, 0, 0, 0.15)";

		String unexpanded = "blockquote.twitter-tweet:not(:has(> .fm-tweet-embed)):not(#fm-s)";
		String p = ".fm-tweet-embed:not(#fm-s)";

		return unexpanded + " { "
				+ "margin: 8px 0 !important; padding: 12px 14px !important; "
				+ "border: 1px solid " + unexpandedBorder + " !important; "
				+ "border-radius: 8px !important; "
				+ "background: " + unexpandedBg + " !important; "
				+ "color: " + cardColor + " !important; "
				+ "box-shadow: " + unexpandedShadow + " !important; "
				+ "font-size: 0.85em; line-height: 1.4; text-align: left; box-sizing: border-box; } "
				+ unexpanded + " p { font-size: 1.15em; line-height: 1.45; margin: 6px 0 !important; } "
				// 未展開ツイート内の Twemoji SVG 巨大化を防止する
				+ unexpanded + " img[src$=\".svg\"] { "
				+ "width: 16px !important; max-width: 16px !important; min-width: 16px !important; "
				+ "height: 16px !important; display: inline-block !important; "
				+ "vertical-align: -0.2em; margin: 0 !important; } "
				// 展開済みカードを包む blockquote の共通左枠線・余白・背景・影・斜体を中和する
				+ "blockquote.twitter-tweet:has(> .fm-tweet-embed):not(#fm-s), "
				+ "blockquote.twitter-video:has(> .fm-tweet-embed):not(#fm-s) { "
				+ "margin: 0 !important; padding: 0 !important; border: 0 !important; "
				+ "border-radius: 0 !important; background: transparent !important; "
				+ "box-shadow: none !important; font-style: normal !important; } "
				// マージンリセットは後続のマージン付きルールより先に定義する
				+ p + " * { margin-top: 0; } "
				// カード本体（既保存記事のインライン style との暗背景＋黒文字衝突を避けるため background / color に !important を付けない）
				+ p + " { "
				+ "border: 1px solid " + cardBorder + "; border-radius: 16px; "
				+ "background: " + cardBg + "; color: " + cardColor + "; "
				+ "padding: 12px 16px; margin: 8px 0; line-height: 1.5; "
				+ "text-align: left; word-wrap: break-word; overflow-wrap: break-word; box-sizing: border-box; } "
				+ p + " .fm-tweet-embed__header { display: flex; align-items: center; margin-bottom: 8px; } "
				// アバター（44x44 円形、ArticleImageWebViewSupport の height: auto !important 等を上書き保護する）
				+ p + " .fm-tweet-embed__avatar { "
				+ "width: 44px !important; height: 44px !important; "
				+ "max-width: 44px !important; min-width: 44px !important; "
				+ "border-radius: 50%; object-fit: cover; display: block; "
				+ "margin: 0 10px 0 0 !important; flex-shrink: 0; } "
				+ p + " .fm-tweet-embed__names { flex: 1; min-width: 0; } "
				+ p + " .fm-tweet-embed__fullname { "
				+ "display: block; color: " + cardColor + "; font-weight: 700; font-size: 0.93em; "
				+ "text-decoration: none; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; } "
				+ p + " .fm-tweet-embed__fullname:hover { text-decoration: underline; } "
				+ p + " .fm-tweet-embed__username { "
				+ "display: block; color: " + mutedColor + "; font-size: 0.87em; "
				+ "text-decoration: none; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; } "
				+ p + " .fm-tweet-embed__username:hover { text-decoration: underline; } "
				+ p + " .fm-tweet-embed__date { "
				+ "margin-left: auto; padding-left: 8px; color: " + mutedColor + "; font-size: 0.87em; "
				+ "text-decoration: none; white-space: nowrap; flex-shrink: 0; } "
				+ p + " .fm-tweet-embed__date:hover { text-decoration: underline; } "
				// Nitter 由来本文: ADR-0004 に従いリテラル改行を white-space: pre-wrap で再現する
				+ p + " .fm-tweet-embed__text { margin: 0 0 8px 0; white-space: pre-wrap; overflow-wrap: break-word; } "
				// 本文中の Twemoji 絵文字画像の巨大化・改行崩れを防ぐ
				+ p + " .fm-tweet-embed__text img.emoji { "
				+ "display: inline-block !important; width: 1.2em !important; max-width: 1.2em !important; "
				+ "min-width: 0 !important; height: 1.2em !important; "
				+ "vertical-align: -0.2em; margin: 0 0.05em !important; } "
				// feed 由来 <p> フォールバック本文: ADR-0004 に従い pre-wrap は付与しない
				+ p + " .fm-tweet-embed__fallback-text { "
				+ "margin: 0 0 8px 0; font-family: inherit; font-size: inherit; line-height: inherit; } "
				+ p + " .fm-tweet-embed__media { margin: 4px 0; } "
				+ p + " .fm-tweet-embed__media--grid { "
				+ "display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 4px; } "
				+ p + " .fm-tweet-embed__media video { "
				+ "max-width: 100%; height: auto; display: block; border-radius: 12px; } "
				// 単一画像ルール（グリッド画像ルールより先に定義する）
				+ p + " .fm-tweet-embed__media-img { "
				+ "max-width: 100% !important; height: auto !important; display: block; "
				+ "border-radius: 12px; margin: 0 !important; } "
				+ p + " .fm-tweet-embed__media--grid .fm-tweet-embed__media-img { "
				+ "width: 100% !important; max-width: 100% !important; height: auto !important; "
				+ "display: block; border-radius: 0; margin: 0 !important; } "
				// リンクカード（新規 BEM クラスおよび既保存記事の Nitter 由来クラスの双方に対応）
				+ p + " .fm-tweet-embed__card { "
				+ "border: 1px solid " + linkCardBorder + "; border-radius: 12px; overflow: hidden; margin: 2px 0; } "
				+ p + " .fm-tweet-embed__card-link, " + p + " a.card-container { "
				+ "display: flex; align-items: stretch; text-decoration: none; color: inherit; } "
				+ p + " .fm-tweet-embed__card-link:hover, " + p + " a.card-container:hover { text-decoration: none; } "
				+ p + " .fm-tweet-embed__card-image, " + p + " .card-image-container { "
				+ "width: 35%; min-width: 110px; flex-shrink: 0; } "
				+ p + " .fm-tweet-embed__card-img, " + p + " .card-image-container img { "
				+ "width: 100% !important; max-width: 100% !important; min-width: 0 !important; "
				+ "height: 100% !important; object-fit: cover; display: block; margin: 0 !important; } "
				+ p + " .fm-tweet-embed__card-content, " + p + " .card-content-container { "
				+ "padding: 8px 12px; font-family: inherit; flex: 1; min-width: 0; overflow-wrap: anywhere; } "
				+ p + " .fm-tweet-embed__card-title, " + p + " .card-title { "
				+ "font-size: 0.93em; font-weight: 700; line-height: 1.35; margin: 0; padding: 0; border: 0; "
				+ "color: " + cardColor + "; text-align: left; } "
				+ p + " .fm-tweet-embed__card-description, " + p + " .card-description { "
				+ "font-size: 0.87em; line-height: 1.4; color: " + mutedColor + "; margin: 2px 0 0; font-family: inherit; } "
				+ p + " .fm-tweet-embed__card-destination, " + p + " .card-destination { "
				+ "display: block; font-size: 0.87em; color: " + mutedColor + "; margin-top: 4px; }";
	}
}
