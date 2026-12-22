package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して Docswell スライド記事（.fm-docswell-deck）の検出および
 * ライト/ダーク両テーマ対応の専用 CSS を提供する補助クラス。
 */
public final class DocswellWebViewSupport {

	private DocswellWebViewSupport() {
	}

	/**
	 * 記事 HTML 内に Docswell 専用エンジンが出力する .fm-docswell-deck 要素が存在するかを判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return .fm-docswell-deck 要素が存在する場合 true
	 */
	public static boolean hasDocswellDeck(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return false;
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		if (!articleHtml.toLowerCase(Locale.ROOT).contains("fm-docswell-deck")) {
			return false;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		return !doc.body().select(".fm-docswell-deck").isEmpty();
	}

	/**
	 * Docswell スライド記事（.fm-docswell-deck）用の CSS スタイルを返す（ライト/ダーク両テーマ対応）。
	 * 記事フォントサイズや基本文字色はテーマ設定を継承し、全セレクタを .fm-docswell-deck 配下に限定する。
	 *
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return Docswell スライド記事向け CSS ルール文字列
	 */
	public static String getDocswellCss(boolean isDarkMode) {
		String borderColor = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d0d7de";
		String subtleBorderColor = isDarkMode ? "rgba(255, 255, 255, 0.14)" : "#e5e7eb";
		String mutedColor = isDarkMode ? "#9ca3af" : "#57606a";
		String tagBg = isDarkMode ? "rgba(56, 189, 248, 0.18)" : "#e0f2fe";
		String tagColor = isDarkMode ? "#7dd3fc" : "#0369a1";
		String descriptionBg = isDarkMode ? "rgba(255, 255, 255, 0.06)" : "#f9fafb";
		String cardBg = isDarkMode ? "rgba(255, 255, 255, 0.04)" : "#ffffff";
		String captionBg = isDarkMode ? "rgba(255, 255, 255, 0.06)" : "#f6f8fa";
		String innerSurfaceBg = isDarkMode ? "rgba(255, 255, 255, 0.05)" : "#ffffff";
		String accentColor = isDarkMode ? "#93cdf6" : "#0969da";
		String noticeColor = isDarkMode ? "#cbd5e1" : "#444444";

		return ".fm-docswell-deck { max-width: 900px; max-width: min(100%, 900px); margin: 0 auto; word-wrap: break-word; overflow-wrap: anywhere; text-align: left; } "
				+ ".fm-docswell-deck .fm-docswell-header { margin: 0 0 1rem; padding-bottom: 0.75rem; border-bottom: 1px solid " + borderColor + "; } "
				+ ".fm-docswell-deck .fm-docswell-title { margin: 0 0 0.5rem; font-size: 1.25em; line-height: 1.4; text-align: left; } "
				+ ".fm-docswell-deck .fm-docswell-meta { display: flex; flex-wrap: wrap; gap: 0.4rem 0.9rem; color: " + mutedColor + "; font-size: 0.9em; } "
				+ ".fm-docswell-deck .fm-docswell-meta-item { display: inline-block; } "
				+ ".fm-docswell-deck .fm-docswell-tags { display: flex; flex-wrap: wrap; gap: 0.35rem; margin-top: 0.5rem; } "
				+ ".fm-docswell-deck .fm-docswell-tag { display: inline-block; padding: 0.1rem 0.55rem; border-radius: 999px; background: " + tagBg + "; color: " + tagColor + "; font-size: 0.8em; } "
				+ ".fm-docswell-deck .fm-docswell-description { margin: 0 0 1rem; padding: 0.75rem 1rem; border: 1px solid " + subtleBorderColor + "; border-radius: 6px; background: " + descriptionBg + "; line-height: 1.6; } "
				+ ".fm-docswell-deck .fm-docswell-description p { margin: 0 0 0.5rem; } "
				+ ".fm-docswell-deck .fm-docswell-description p:last-child { margin-bottom: 0; } "
				+ ".fm-docswell-deck .fm-docswell-slides { display: block; } "
				+ ".fm-docswell-deck .fm-docswell-slide, .fm-docswell-deck .fm-docswell-cover { margin: 0 0 1.25rem; padding: 0; border: 1px solid " + borderColor + "; border-radius: 6px; background: " + cardBg + "; overflow: hidden; } "
				+ ".fm-docswell-deck .fm-docswell-slide-img { display: block; width: 100%; max-width: 100%; height: auto; margin: 0; } "
				+ ".fm-docswell-deck .fm-docswell-slide-caption { padding: 0.6rem 0.9rem; border-top: 1px solid " + subtleBorderColor + "; background: " + captionBg + "; font-size: 0.9em; } "
				+ ".fm-docswell-deck .fm-docswell-slide-caption:first-child { border-top: none; } "
				+ ".fm-docswell-deck .fm-docswell-slide-index { color: " + mutedColor + "; font-size: 0.85em; font-weight: 600; } "
				+ ".fm-docswell-deck .fm-docswell-slide-links { margin: 0.4rem 0 0; padding-left: 1.2rem; font-size: 0.85em; word-break: break-all; overflow-wrap: anywhere; } "
				+ ".fm-docswell-deck .fm-docswell-slide-text { margin-top: 0.45rem; } "
				+ ".fm-docswell-deck .fm-docswell-slide-text-summary { cursor: pointer; color: " + accentColor + "; font-size: 0.85em; user-select: none; -webkit-user-select: none; } "
				+ ".fm-docswell-deck .fm-docswell-slide-text-body { margin-top: 0.45rem; padding: 0.55rem 0.7rem; border: 1px solid " + subtleBorderColor + "; border-radius: 4px; background: " + innerSurfaceBg + "; white-space: pre-wrap; word-break: break-word; line-height: 1.55; font-size: 0.9em; } "
				+ ".fm-docswell-deck .fm-docswell-notice { margin: 1rem 0; padding: 0.75rem 1rem; border: 1px solid " + borderColor + "; border-radius: 6px; background: " + captionBg + "; color: " + noticeColor + "; font-size: 0.9em; }";
	}
}
