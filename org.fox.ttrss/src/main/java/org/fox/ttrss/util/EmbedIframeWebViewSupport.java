package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して、サーバー側プラグイン local_sanitize_relax が付与する
 * 埋め込み iframe サイズ制御属性（data-embed-sizing / --embed-w / --embed-h / --embed-ar）
 * および .embed-responsive ラッパーの検出と専用 CSS を提供する補助クラス。
 * アプリの JavaScript 設定が OFF のままでも安全に動作する。
 */
public final class EmbedIframeWebViewSupport {

	private EmbedIframeWebViewSupport() {
	}

	/**
	 * 記事 HTML 内に local_sanitize_relax のサイズ制御対象 iframe（Yahoo!ニュース動画専用
	 * iframe.fm-yahoo-video を除く）または .embed-responsive ラッパーが存在するかを判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return サイズ制御対象 iframe または .embed-responsive 要素が存在する場合 true
	 */
	public static boolean hasEmbedIframe(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return false;
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("data-embed-sizing")
				&& !lower.contains("--embed-")
				&& !lower.contains("embed-responsive")) {
			return false;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		return !doc.body().select(
				"iframe[data-embed-sizing=fluid]:not(.fm-yahoo-video), "
						+ "iframe[data-embed-sizing=fixed]:not(.fm-yahoo-video), "
						+ "iframe[style*=\"--embed-\"]:not(.fm-yahoo-video), "
						+ ".embed-responsive").isEmpty();
	}

	/**
	 * .embed-responsive ラッパー中和および --embed-w / --embed-h / --embed-ar /
	 * data-embed-sizing に対応した埋め込み iframe 用 CSS スタイルを返す。
	 * 全 iframe セレクタの詳細度を (0, 2, 1) に統一し、ベースルール → fluid → fixed の順で
	 * 出力することで .embed-responsive 内外を問わず意図通りに上書きさせる。
	 * 既存の Yahoo!ニュース動画プレイヤー（iframe.fm-yahoo-video）には干渉しない。
	 *
	 * @return 埋め込み iframe 向け CSS ルール文字列
	 */
	public static String getEmbedIframeCss() {
		return ".embed-responsive { "
				+ "overflow: visible !important; padding-bottom: 0 !important; "
				+ "position: static !important; aspect-ratio: auto !important; } "
				+ "iframe[style*=\"--embed-\"]:not(.fm-yahoo-video), "
				+ ".embed-responsive iframe:not(.fm-yahoo-video) { "
				+ "position: static !important; width: var(--embed-w, auto); "
				+ "height: var(--embed-h, auto); max-width: 100%; box-sizing: border-box; } "
				+ "iframe[data-embed-sizing=\"fluid\"]:not(.fm-yahoo-video) { "
				+ "position: static !important; width: 100%; max-width: 100%; "
				+ "height: auto; aspect-ratio: var(--embed-ar, 16 / 9); box-sizing: border-box; } "
				+ "iframe[data-embed-sizing=\"fixed\"]:not(.fm-yahoo-video) { "
				+ "position: static !important; width: var(--embed-w, auto); max-width: 100%; "
				+ "height: auto; aspect-ratio: var(--embed-ar); box-sizing: border-box; }";
	}
}
