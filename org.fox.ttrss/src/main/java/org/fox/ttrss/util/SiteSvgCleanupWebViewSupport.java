package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して主要 4 サイト（Google Cloud / Workspace Blog、VS Code ドキュメント、
 * Google Blog、Anthropic）の既保存記事向け不要 UI 非表示防御および Anthropic チャート再現 CSS を提供する補助クラス。
 * JavaScript 設定 OFF のまま動作し、対象構造を検出した記事へ厳格スコープの CSS のみをオンデマンド注入する。
 */
public final class SiteSvgCleanupWebViewSupport {

	/** Anthropic チャート本体の厳格スコープセレクタ（CSS Modules ハッシュ変動耐性あり）。 */
	public static final String ANTHROPIC_FRAME_SELECTOR =
			"[class$=\"_frame\"]:has(> [class$=\"_panel\"] > [class$=\"_plot\"] > svg[class$=\"_svg\"])";

	/** Anthropic カルーセル／メニュー展開不要 UI の厳格スコープセレクタ。 */
	public static final String ANTHROPIC_MORE_SELECTOR =
			"[class$=\"_more\"]:has(> button[class$=\"_more-button\"])";

	private SiteSvgCleanupWebViewSupport() {
	}

	/**
	 * 記事 HTML 内の対象構造検出結果を保持する不変クラス。
	 */
	public static final class Detection {
		private static final Detection EMPTY = new Detection(false, false, false, false, false);

		private final boolean hasGoogleCloudCleanupTarget;
		private final boolean hasVsCodeSettingDropdown;
		private final boolean hasGoogleBlogNewsletter;
		private final boolean hasAnthropicChart;
		private final boolean hasAnthropicMoreUi;

		private Detection(
				boolean hasGoogleCloudCleanupTarget,
				boolean hasVsCodeSettingDropdown,
				boolean hasGoogleBlogNewsletter,
				boolean hasAnthropicChart,
				boolean hasAnthropicMoreUi) {
			this.hasGoogleCloudCleanupTarget = hasGoogleCloudCleanupTarget;
			this.hasVsCodeSettingDropdown = hasVsCodeSettingDropdown;
			this.hasGoogleBlogNewsletter = hasGoogleBlogNewsletter;
			this.hasAnthropicChart = hasAnthropicChart;
			this.hasAnthropicMoreUi = hasAnthropicMoreUi;
		}

		/**
		 * 対象構造が存在しないことを表す空の検出結果を返す。
		 *
		 * @return 空の検出結果
		 */
		public static Detection empty() {
			return EMPTY;
		}

		/**
		 * いずれかの対象構造が検出されたかを返す。
		 *
		 * @return 1 件以上該当する場合 true
		 */
		public boolean hasAny() {
			return hasGoogleCloudCleanupTarget
					|| hasVsCodeSettingDropdown
					|| hasGoogleBlogNewsletter
					|| hasAnthropicChart
					|| hasAnthropicMoreUi;
		}

		/**
		 * Google Cloud / Workspace Blog の不要 UI 構造が存在するかを返す。
		 *
		 * @return 該当する場合 true
		 */
		public boolean hasGoogleCloudCleanupTarget() {
			return hasGoogleCloudCleanupTarget;
		}

		/**
		 * VS Code ドキュメントの設定ドロップダウン UI が存在するかを返す。
		 *
		 * @return 該当する場合 true
		 */
		public boolean hasVsCodeSettingDropdown() {
			return hasVsCodeSettingDropdown;
		}

		/**
		 * Google Blog の不要ニュースレター UI が存在するかを返す。
		 *
		 * @return 該当する場合 true
		 */
		public boolean hasGoogleBlogNewsletter() {
			return hasGoogleBlogNewsletter;
		}

		/**
		 * Anthropic チャート構造が存在するかを返す。
		 *
		 * @return 該当する場合 true
		 */
		public boolean hasAnthropicChart() {
			return hasAnthropicChart;
		}

		/**
		 * Anthropic のカルーセル／メニュー展開不要 UI が存在するかを返す。
		 *
		 * @return 該当する場合 true
		 */
		public boolean hasAnthropicMoreUi() {
			return hasAnthropicMoreUi;
		}
	}

	/**
	 * 記事 HTML を走査し、主要 4 サイトの不要 UI 防御および Anthropic チャート再現の対象構造を検出する。
	 * 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.empty();
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		boolean maybeGoogleCloud = lower.contains("nrhijb-hekmr")
				|| lower.contains("nrhijb-qijihe")
				|| lower.contains("kg99be");
		boolean maybeVsCode = lower.contains("setting-dropdown");
		boolean maybeGoogleBlog = lower.contains("uni-article-newsletter")
				|| lower.contains("uni-landing-newsletter-success");
		boolean maybeAnthropicChart = lower.contains("_frame")
				&& lower.contains("_panel")
				&& lower.contains("_plot")
				&& lower.contains("_svg");
		boolean maybeAnthropicMore = lower.contains("_more-button");

		if (!maybeGoogleCloud
				&& !maybeVsCode
				&& !maybeGoogleBlog
				&& !maybeAnthropicChart
				&& !maybeAnthropicMore) {
			return Detection.empty();
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);

		boolean hasGoogleCloud = maybeGoogleCloud && (
				!doc.body().select(".glue-video__preview-container .nRhiJb-hEKMR").isEmpty()
						|| !doc.body().select(".nRhiJb-j5y3u > ul.nRhiJb-Qijihe").isEmpty()
						|| !doc.body().select(".kg99be > .GaRnv[jsaction]").isEmpty());
		boolean hasVsCode = maybeVsCode && (
				!doc.body().select(".setting-dropdown > button.setting-dropdown-trigger").isEmpty()
						|| !doc.body().select(".setting-dropdown > .setting-dropdown-menu").isEmpty());
		boolean hasGoogleBlog = maybeGoogleBlog
				&& !doc.body().select(".uni-article-newsletter, .uni-landing-newsletter-success").isEmpty();
		boolean hasAnthropicChart = maybeAnthropicChart
				&& !doc.body().select("[class$=\"_frame\"] > [class$=\"_panel\"] > [class$=\"_plot\"] > svg[class$=\"_svg\"]").isEmpty();
		boolean hasAnthropicMore = maybeAnthropicMore
				&& !doc.body().select("[class$=\"_more\"] > button[class$=\"_more-button\"]").isEmpty();

		if (!hasGoogleCloud
				&& !hasVsCode
				&& !hasGoogleBlog
				&& !hasAnthropicChart
				&& !hasAnthropicMore) {
			return Detection.empty();
		}

		return new Detection(
				hasGoogleCloud,
				hasVsCode,
				hasGoogleBlog,
				hasAnthropicChart,
				hasAnthropicMore);
	}

	/**
	 * 検出結果に応じた厳格スコープ CSS ルール文字列を返す。
	 * 裸の汎用要素セレクタや未限定のクラス部分一致セレクタは含めない。
	 *
	 * @param detection {@link #detect(String)} の結果
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return 該当サイト向けの CSS ルール文字列（対象なしの場合は空文字）
	 */
	public static String getCss(Detection detection, boolean isDarkMode) {
		if (detection == null || !detection.hasAny()) {
			return "";
		}

		StringBuilder css = new StringBuilder();

		if (detection.hasGoogleCloudCleanupTarget()) {
			appendRule(css, ".glue-video__preview-container .nRhiJb-hEKMR { display: none !important; }");
			appendRule(css, ".nRhiJb-j5y3u:has(> ul.nRhiJb-Qijihe) { display: none !important; }");
			appendRule(css, ".kg99be > .GaRnv[jsaction] { display: none !important; }");
		}

		if (detection.hasVsCodeSettingDropdown()) {
			// 設定名本体（.setting-link-main）は維持し、トリガとメニューのみ非表示にする
			appendRule(css, ".setting-dropdown > button.setting-dropdown-trigger { display: none !important; }");
			appendRule(css, ".setting-dropdown > .setting-dropdown-menu { display: none !important; }");
		}

		if (detection.hasGoogleBlogNewsletter()) {
			appendRule(css, ".uni-article-newsletter { display: none !important; }");
			appendRule(css, ".uni-landing-newsletter-success { display: none !important; }");
		}

		if (detection.hasAnthropicMoreUi()) {
			appendRule(css, ANTHROPIC_MORE_SELECTOR + " { display: none !important; }");
		}

		if (detection.hasAnthropicChart()) {
			appendRule(css, buildAnthropicChartCss(isDarkMode));
		}

		return css.toString();
	}

	private static void appendRule(StringBuilder css, String rule) {
		if (css.length() > 0) {
			css.append(' ');
		}
		css.append(rule);
	}

	/**
	 * Anthropic チャートの配色変数・凡例レイアウト・スウォッチ寸法・:empty 保護 CSS を生成する。
	 * SVG 内部の text fill 属性を上書きしないよう、汎用 svg text ルールは記述しない。
	 */
	private static String buildAnthropicChartCss(boolean isDarkMode) {
		String ink = isDarkMode ? "#f2f0e8" : "#141413";
		String paper = isDarkMode ? "#1f1f1d" : "#faf9f5";
		String muted = isDarkMode ? "#b0aea5" : "#5e5d59";
		String grid = isDarkMode ? "#3d3c37" : "#d1cfc5";
		String border = isDarkMode ? "#3d3c37" : "#d1cfc5";
		String gray = isDarkMode ? "#2e2d29" : "#e8e6dc";
		String gray550 = isDarkMode ? "#a8a69e" : "#73726c";
		String gray400 = isDarkMode ? "#7a7870" : "#b0aea5";
		String gray300 = isDarkMode ? "#4a4943" : "#d1cfc5";
		String slate = isDarkMode ? "#b0aea5" : "#5e5d59";
		String patternInk = isDarkMode ? "rgba(242, 240, 232, 0.35)" : "rgba(20, 20, 19, 0.35)";
		String markInk = isDarkMode ? "#1f1f1d" : "#faf9f5";

		String p = ANTHROPIC_FRAME_SELECTOR;

		return p + " { "
				+ "--chart-ink: " + ink + "; "
				+ "--chart-paper: " + paper + "; "
				+ "--chart-muted: " + muted + "; "
				+ "--chart-grid: " + grid + "; "
				+ "--chart-border: " + border + "; "
				+ "--chart-matcha: #ced6bf; "
				+ "--chart-cloud: #c5d3e0; "
				+ "--chart-cactus: #bcd1ca; "
				+ "--chart-gray: " + gray + "; "
				+ "--chart-heather: #cbcadb; "
				+ "--chart-coral: #ebcece; "
				+ "--chart-orchid: #e5cada; "
				+ "--chart-peach: #ebc9b7; "
				+ "--chart-orange: #eb6834; "
				+ "--chart-aqua: #1baf7a; "
				+ "--chart-sky: #6a9bcc; "
				+ "--chart-fig: #c46686; "
				+ "--chart-plum: #827dbd; "
				+ "--chart-olive: #788c5d; "
				+ "--chart-mineral: #629987; "
				+ "--chart-yellow: #eda100; "
				+ "--chart-pencil: #f0ac54; "
				+ "--chart-clay: #d97757; "
				+ "--chart-gray-550: " + gray550 + "; "
				+ "--chart-gray-400: " + gray400 + "; "
				+ "--chart-gray-300: " + gray300 + "; "
				+ "--chart-slate: " + slate + "; "
				+ "--chart-line-shade: 10%; "
				+ "--chart-pattern-ink: " + patternInk + "; "
				+ "--chart-mark-ink: " + markInk + "; "
				+ "color: var(--chart-ink); margin: 0 0 1em 0; max-width: 100%; box-sizing: border-box; text-align: left; } "
				+ p + " [class$=\"_panel\"] { padding: 16px; border: 1px solid var(--chart-border); border-radius: 6px; background: var(--chart-paper); box-sizing: border-box; } "
				+ p + " [class$=\"_header\"] { display: flex; align-items: flex-start; gap: 12px; margin: 0 0 12px 0; } "
				+ p + " [class$=\"_caption\"] { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 4px 12px; margin: 0; flex: 1; } "
				+ p + " [class$=\"_title\"] { color: var(--chart-ink); font-weight: 600; line-height: 1.4; } "
				+ p + " [class$=\"_subtitle\"] { color: var(--chart-muted); font-size: 0.9em; line-height: 1.4; } "
				+ p + " [class$=\"_download\"][data-chart-export-skip], " + p + " span[data-chart-export-skip] { display: none !important; } "
				+ p + " ul[class*=\"_legend\"] { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 16px; margin: 0 0 12px 0; padding: 0; list-style: none; font-size: 13px; line-height: 1.4; } "
				+ p + " li[class$=\"_legendItem\"] { display: inline-flex; align-items: center; gap: 8px; margin: 0; padding: 0; list-style: none; } "
				+ p + " button[class$=\"_legendButton\"] { display: inline-flex; align-items: center; gap: 8px; padding: 0; margin: 0; border: 0; background: transparent; color: inherit; font: inherit; text-align: left; cursor: default; } "
				+ p + " svg[class*=\"_swatch\"] { display: inline-block !important; flex: none; width: 14px !important; min-width: 14px !important; max-width: 14px !important; height: 14px !important; min-height: 14px !important; max-height: 14px !important; margin: 0 !important; overflow: visible; } "
				+ p + " svg[class*=\"_swatchOutlined\"] { width: 20px !important; min-width: 20px !important; max-width: 20px !important; height: 20px !important; min-height: 20px !important; max-height: 20px !important; margin: -3px !important; } "
				+ p + " svg[class$=\"_svg\"] { display: block; width: 100%; max-width: 100%; height: auto; overflow: visible; } "
				+ p + " svg :empty { display: initial !important; }";
	}
}
