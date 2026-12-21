package org.fox.ttrss.util;

/**
 * 記事表示用 WebView に対して記事内画像および親コンテナの横幅はみ出しを防ぐ CSS を提供する補助クラス。
 */
public final class ArticleImageWebViewSupport {

	private ArticleImageWebViewSupport() {
	}

	/**
	 * 記事内の画像・メディア・親コンテナがビューポート幅を超過しないための CSS ルールを返す。
	 * インライン style や table・固定幅ラッパーによるはみ出しを抑えつつ、
	 * GigaViewer サムネイル（.fm-gigaviewer-thumb-img）・ヤンジャン＋サムネイル（.fm-ynjn-thumb-img）・Comici サムネイル（.fm-comici-thumb-img）・pixivFANBOX カードサムネイル（.fm-fanbox-card-thumb）・TBS NEWS DIG 動画ポスター（.fm-newsdig-poster）・Reddit アイコン（.fm-reddit-icon）・ガンガンONLINE サムネイル（.fm-ganganonline-thumb-img）や埋め込み iframe の高さは維持する。
	 *
	 * @param bodyHorizontalMarginPx body 左右マージンの片側 px 値（負値の場合は 0 として扱う）
	 * @return 記事表示用 CSS ルール文字列
	 */
	public static String buildImageCss(int bodyHorizontalMarginPx) {
		long horizontalMarginSum = Math.max(0L, (long) bodyHorizontalMarginPx) * 2L;
		String viewportLimit = horizontalMarginSum > 0L
				? "calc(100vw - " + horizontalMarginSum + "px)"
				: "100vw";

		return "img:not(.fm-gigaviewer-thumb-img):not(.fm-ynjn-thumb-img):not(.fm-comici-thumb-img):not(.fm-fanbox-card-thumb):not(.fm-newsdig-poster):not(.fm-reddit-icon):not(.fm-ganganonline-thumb-img), picture, canvas { "
				+ "max-width: 100% !important; "
				+ "max-width: min(100%, " + viewportLimit + ") !important; "
				+ "height: auto !important; "
				+ "min-width: 0 !important; "
				+ "box-sizing: border-box; } "
				+ "svg { max-width: 100%; height: auto; } "
				+ "figure { max-width: 100% !important; margin-left: 0; margin-right: 0; box-sizing: border-box; } "
				+ "div, p, section, article, aside, main, header, footer, blockquote { max-width: 100%; box-sizing: border-box; } "
				+ "pre { max-width: 100%; overflow-x: auto; box-sizing: border-box; }";
	}
}
