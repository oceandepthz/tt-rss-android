package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して Nitter 記事内の SVG 形式認証バッジ検出および CSS を提供する補助クラス。
 */
public final class NitterWebViewSupport {

	private NitterWebViewSupport() {
	}

	/**
	 * 記事 HTML 内の .main-thread 配下に SVG 形式の Nitter 認証バッジが存在するかを判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return SVG 形式の認証バッジが存在する場合 true
	 */
	public static boolean hasVerifiedBadge(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return false;
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("main-thread")
				|| !lower.contains("verified-icon")
				|| !lower.contains("verified-badge")) {
			return false;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		return !doc.body().select(".main-thread div.verified-icon svg.verified-badge").isEmpty();
	}

	/**
	 * Nitter の SVG 形式認証バッジ表示用 CSS ルールを返す。
	 * 旧 span.icon-ok.verified-icon へ影響させないよう .main-thread div.verified-icon に限定する。
	 *
	 * @return Nitter 認証バッジ用 CSS ルール文字列
	 */
	public static String getVerifiedBadgeCss() {
		return ".main-thread div.verified-icon { "
				+ "display: inline-block; position: relative; width: 14px; height: 14px; "
				+ "margin: 0 2px; vertical-align: middle; } "
				+ ".main-thread div.verified-icon .verified-badge { "
				+ "display: block; width: 100%; height: 100%; margin: 0; } "
				+ ".main-thread div.verified-icon .verified-badge-bg { fill: currentColor; } "
				+ ".main-thread div.verified-icon .verified-badge-check { fill: #ffffff; } "
				+ ".main-thread div.verified-icon.blue .verified-badge-bg { fill: #1d9bf0; } "
				+ ".main-thread div.verified-icon.business .verified-badge-bg { fill: #e2b719; } "
				+ ".main-thread div.verified-icon.government .verified-badge-bg { fill: #829aab; }";
	}
}
