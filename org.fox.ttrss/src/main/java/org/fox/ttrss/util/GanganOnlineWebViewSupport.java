package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.util.Locale;

/**
 * 記事表示用 WebView に対してガンガンONLINE 漫画記事（.fm-ganganonline-episode）の検出および
 * ライト/ダーク両テーマ対応の専用 CSS を提供する補助クラス。
 */
public final class GanganOnlineWebViewSupport {

	private GanganOnlineWebViewSupport() {
	}

	/**
	 * 記事 HTML 内にガンガンONLINE 専用エンジンが出力する .fm-ganganonline-episode 要素が存在するかを判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return .fm-ganganonline-episode 要素が存在する場合 true
	 */
	public static boolean hasGanganOnlineEpisode(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return false;
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		if (!articleHtml.toLowerCase(Locale.ROOT).contains("fm-ganganonline-episode")) {
			return false;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		return !doc.body().select(".fm-ganganonline-episode").isEmpty();
	}

	/**
	 * ガンガンONLINE 漫画記事（.fm-ganganonline-episode）用の CSS スタイルを返す（ライト/ダーク両テーマ対応）。
	 * 記事フォントサイズや基本文字色はテーマ設定を継承し、全セレクタを .fm-ganganonline-episode 配下に限定する。
	 *
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return ガンガンONLINE 漫画記事向け CSS ルール文字列
	 */
	public static String getGanganOnlineCss(boolean isDarkMode) {
		String authorColor = isDarkMode ? "#9ca3af" : "#555555";
		String noticeBorderColor = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d0d7de";
		String noticeBg = isDarkMode ? "rgba(255, 255, 255, 0.08)" : "#f6f8fa";
		String noticeColor = isDarkMode ? "#d1d5db" : "#444444";

		return ".fm-ganganonline-episode { max-width: 900px; max-width: min(100%, 900px); margin: 0 auto; word-wrap: break-word; overflow-wrap: anywhere; text-align: initial; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-header { margin: 0 0 1rem; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-series { margin: 0 0 0.25rem; line-height: 1.4; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-title { margin: 0; line-height: 1.4; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-author { margin: 0.25rem 0 0; color: " + authorColor + "; font-size: 0.9em; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-pages { margin: 0; padding: 0; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-page { margin: 0 0 12px; padding: 0; text-align: center; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-img { display: block; max-width: 100%; height: auto; margin: 0 auto; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-thumbnail { margin: 0 0 12px; padding: 0; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-thumb-img { display: block; max-width: 240px; max-width: min(240px, 100%); height: auto; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-description { margin: 0 0 12px; line-height: 1.6; } "
				+ ".fm-ganganonline-episode .fm-ganganonline-notice { margin: 12px 0; padding: 10px 14px; border: 1px solid " + noticeBorderColor + "; border-radius: 4px; background: " + noticeBg + "; color: " + noticeColor + "; font-size: 0.9em; line-height: 1.5; }";
	}
}
