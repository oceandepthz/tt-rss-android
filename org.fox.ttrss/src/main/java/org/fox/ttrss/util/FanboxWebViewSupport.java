package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して pixivFANBOX 投稿（.fm-fanbox-post）の検出および
 * ライト/ダーク両テーマ対応の専用 CSS を提供する補助クラス。
 */
public final class FanboxWebViewSupport {

	private FanboxWebViewSupport() {
	}

	/**
	 * 記事 HTML 内に pixivFANBOX 専用エンジンが出力する .fm-fanbox-post 要素が存在するかを判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return .fm-fanbox-post 要素が存在する場合 true
	 */
	public static boolean hasFanboxPost(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return false;
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		if (!articleHtml.toLowerCase(Locale.ROOT).contains("fm-fanbox-post")) {
			return false;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		return !doc.body().select(".fm-fanbox-post").isEmpty();
	}

	/**
	 * pixivFANBOX 投稿（.fm-fanbox-post）用の CSS スタイルを返す（ライト/ダーク両テーマ対応）。
	 * 記事フォントサイズや基本文字色はテーマ設定を継承し、全セレクタを .fm-fanbox-post 配下に限定する。
	 *
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return pixivFANBOX 投稿向け CSS ルール文字列
	 */
	public static String getFanboxCss(boolean isDarkMode) {
		String dividerBorder = isDarkMode ? "rgba(255, 255, 255, 0.14)" : "#e5e7eb";
		String surfaceBorder = isDarkMode ? "rgba(255, 255, 255, 0.18)" : "#d1d5db";
		String mutedColor = isDarkMode ? "#9ca3af" : "#6b7280";
		String secondaryColor = isDarkMode ? "#cbd5e1" : "#4b5563";
		String excerptColor = isDarkMode ? "#d1d5db" : "#374151";
		String cardTitleColor = isDarkMode ? "#f3f4f6" : "#111827";
		String fileBg = isDarkMode ? "rgba(255, 255, 255, 0.06)" : "#f9fafb";
		String cardBg = isDarkMode ? "rgba(255, 255, 255, 0.06)" : "#ffffff";
		String tagBg = isDarkMode ? "rgba(255, 255, 255, 0.10)" : "#f3f4f6";
		String feeBadgeBg = isDarkMode ? "rgba(245, 158, 11, 0.22)" : "#ffe8c2";
		String feeBadgeColor = isDarkMode ? "#fcd34d" : "#7a4b00";
		String r18BadgeBg = isDarkMode ? "rgba(239, 68, 68, 0.24)" : "#fde2e2";
		String r18BadgeColor = isDarkMode ? "#fca5a5" : "#b91c1c";
		String restrictedBorder = isDarkMode ? "rgba(245, 158, 11, 0.55)" : "#f59e0b";
		String restrictedBg = isDarkMode ? "rgba(245, 158, 11, 0.14)" : "#fffbeb";
		String restrictedColor = isDarkMode ? "#fde68a" : "#78350f";

		return ".fm-fanbox-post { max-width: min(100%, 720px); margin: 0 auto; line-height: 1.75; word-wrap: break-word; overflow-wrap: anywhere; } "
				+ ".fm-fanbox-post .fm-fanbox-cover { margin: 0 0 16px; } "
				+ ".fm-fanbox-post .fm-fanbox-cover-img { display: block; width: 100%; max-width: 100%; height: auto; border-radius: 6px; } "
				+ ".fm-fanbox-post .fm-fanbox-header { margin: 0 0 16px; padding-bottom: 12px; border-bottom: 1px solid " + dividerBorder + "; text-align: left; } "
				+ ".fm-fanbox-post .fm-fanbox-badges { display: flex; flex-wrap: wrap; gap: 6px; margin-bottom: 8px; } "
				+ ".fm-fanbox-post .fm-fanbox-badge { display: inline-block; padding: 2px 8px; border-radius: 999px; font-size: 0.8em; font-weight: 700; line-height: 1.4; } "
				+ ".fm-fanbox-post .fm-fanbox-badge--restricted, .fm-fanbox-post .fm-fanbox-badge--fee { background: " + feeBadgeBg + "; color: " + feeBadgeColor + "; } "
				+ ".fm-fanbox-post .fm-fanbox-badge--r18 { background: " + r18BadgeBg + "; color: " + r18BadgeColor + "; } "
				+ ".fm-fanbox-post .fm-fanbox-title { margin: 0 0 8px; font-size: 1.35em; font-weight: 700; line-height: 1.4; text-align: left; } "
				+ ".fm-fanbox-post .fm-fanbox-title a { color: inherit; text-decoration: none; } "
				+ ".fm-fanbox-post .fm-fanbox-meta { display: flex; flex-wrap: wrap; align-items: baseline; gap: 4px 12px; font-size: 0.85em; color: " + mutedColor + "; text-align: left; } "
				+ ".fm-fanbox-post .fm-fanbox-body p { margin: 0 0 0.9em; } "
				+ ".fm-fanbox-post .fm-fanbox-body .fm-fanbox-spacer { margin: 0; line-height: 1.2; } "
				+ ".fm-fanbox-post .fm-fanbox-heading { margin: 1.4em 0 0.6em; font-size: 1.15em; font-weight: 700; line-height: 1.4; text-align: left; } "
				+ ".fm-fanbox-post .fm-fanbox-image { margin: 1em 0; } "
				+ ".fm-fanbox-post .fm-fanbox-img { display: block; max-width: 100%; height: auto; border-radius: 4px; margin: 0 auto; } "
				+ ".fm-fanbox-post .fm-fanbox-file { margin: 0.9em 0; padding: 10px 14px; border: 1px solid " + surfaceBorder + "; border-radius: 6px; background: " + fileBg + "; font-size: 0.93em; text-align: left; } "
				+ ".fm-fanbox-post .fm-fanbox-file-link { font-weight: 600; text-decoration: none; } "
				+ ".fm-fanbox-post .fm-fanbox-file-size { margin-left: 6px; font-size: 0.85em; color: " + mutedColor + "; } "
				+ ".fm-fanbox-post .fm-fanbox-embed { margin: 1em 0; } "
				+ ".fm-fanbox-post .fm-fanbox-embed iframe { display: block; width: 100%; max-width: 640px; aspect-ratio: 16 / 9; height: auto; border: 0; border-radius: 6px; } "
				+ ".fm-fanbox-post .fm-fanbox-embed-link { margin: 0.6em 0; font-size: 0.93em; text-align: left; } "
				+ ".fm-fanbox-post .fm-fanbox-url-html { margin: 1em 0; max-width: 100%; overflow-x: auto; } "
				+ ".fm-fanbox-post .fm-fanbox-card { margin: 1em 0; border: 1px solid " + surfaceBorder + "; border-radius: 6px; background: " + cardBg + "; overflow: hidden; text-align: left; } "
				+ ".fm-fanbox-post .fm-fanbox-card-link { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 12px 14px; color: inherit; text-decoration: none; } "
				+ ".fm-fanbox-post .fm-fanbox-card-text { display: flex; flex-direction: column; gap: 4px; min-width: 0; flex: 1 1 auto; } "
				+ ".fm-fanbox-post .fm-fanbox-card-title { font-weight: 700; font-size: 0.93em; line-height: 1.4; color: " + cardTitleColor + "; } "
				+ ".fm-fanbox-post .fm-fanbox-card-desc { font-size: 0.8em; line-height: 1.5; color: " + secondaryColor + "; } "
				+ ".fm-fanbox-post .fm-fanbox-card-meta { font-size: 0.8em; color: " + mutedColor + "; } "
				+ ".fm-fanbox-post .fm-fanbox-card-thumb { display: block; width: 112px; height: 64px; max-width: 112px; object-fit: cover; border-radius: 4px; flex-shrink: 0; } "
				+ ".fm-fanbox-post .fm-fanbox-excerpt { margin: 1em 0; color: " + excerptColor + "; } "
				+ ".fm-fanbox-post .fm-fanbox-restricted { margin: 1em 0; padding: 14px 16px; border: 1px solid " + restrictedBorder + "; border-radius: 6px; background: " + restrictedBg + "; color: " + restrictedColor + "; text-align: left; } "
				+ ".fm-fanbox-post .fm-fanbox-restricted p { margin: 0 0 8px; } "
				+ ".fm-fanbox-post .fm-fanbox-restricted p:last-child { margin-bottom: 0; } "
				+ ".fm-fanbox-post .fm-fanbox-tags { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 16px; padding-top: 12px; border-top: 1px solid " + dividerBorder + "; text-align: left; } "
				+ ".fm-fanbox-post .fm-fanbox-tag { display: inline-block; padding: 2px 8px; border-radius: 4px; background: " + tagBg + "; color: " + secondaryColor + "; font-size: 0.8em; text-decoration: none; }";
	}
}
