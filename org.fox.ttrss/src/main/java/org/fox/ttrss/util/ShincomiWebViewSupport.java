package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して小学館 新人コミック大賞 漫画記事（.fm-shincomi-episode）の検出および
 * 専用 CSS を提供する補助クラス。
 */
public final class ShincomiWebViewSupport {

	private ShincomiWebViewSupport() {
	}

	/**
	 * 記事 HTML 内に小学館 新人コミック大賞 専用エンジンが出力する .fm-shincomi-episode 要素が存在するかを判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return .fm-shincomi-episode 要素が存在する場合 true
	 */
	public static boolean hasShincomiEpisode(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return false;
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		if (!articleHtml.toLowerCase(Locale.ROOT).contains("fm-shincomi-episode")) {
			return false;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		return !doc.body().select(".fm-shincomi-episode").isEmpty();
	}

	/**
	 * 小学館 新人コミック大賞 漫画記事（.fm-shincomi-episode）用の CSS スタイルを返す。
	 * 記事フォントサイズや文字色・背景色はライト/ダーク各テーマ設定を継承し、
	 * 全セレクタを .fm-shincomi-episode 配下に限定する。
	 *
	 * @return 小学館 新人コミック大賞 漫画記事向け CSS ルール文字列
	 */
	public static String getShincomiCss() {
		return ".fm-shincomi-episode { max-width: 900px; max-width: min(100%, 900px); margin: 0 auto; word-wrap: break-word; overflow-wrap: anywhere; text-align: initial; } "
				+ ".fm-shincomi-episode .fm-shincomi-header { margin: 0 0 1rem; } "
				+ ".fm-shincomi-episode .fm-shincomi-title { margin: 0; line-height: 1.4; } "
				+ ".fm-shincomi-episode .fm-shincomi-pages { margin: 0; padding: 0; } "
				+ ".fm-shincomi-episode .fm-shincomi-page { margin: 0 0 12px; padding: 0; text-align: center; } "
				+ ".fm-shincomi-episode .fm-shincomi-img { display: block; max-width: 100%; height: auto; margin: 0 auto; }";
	}
}
