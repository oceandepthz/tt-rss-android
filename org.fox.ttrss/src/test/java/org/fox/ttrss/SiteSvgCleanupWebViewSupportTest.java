package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.SiteSvgCleanupWebViewSupport;
import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SiteSvgCleanupWebViewSupport の単体テスト（Issue #69）。
 */
public class SiteSvgCleanupWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");
	private static final Pattern BARE_GENERIC_SELECTOR_PATTERN = Pattern.compile(
			"^(?:video|div|img|iframe|p|table|pre|ul|li|h3|h4|section|span|a|button|figure|svg)(?:\\b|[\\s.:#\\[>+~]|$)",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern UNSCOPED_SWATCH_PATTERN = Pattern.compile(
			"^\\[class\\*=[\"']_swatch[\"']\\]");

	private static final List<String> ALLOWED_PREFIXES = Arrays.asList(
			".glue-video__preview-container",
			".nRhiJb-j5y3u:has(> ul.nRhiJb-Qijihe)",
			".kg99be",
			".setting-dropdown",
			".uni-article-newsletter",
			".uni-landing-newsletter-success",
			SiteSvgCleanupWebViewSupport.ANTHROPIC_MORE_SELECTOR,
			SiteSvgCleanupWebViewSupport.ANTHROPIC_FRAME_SELECTOR);

	@Test
	public void nullEmptyAndPlainArticlesReturnEmptyDetectionAndEmptyCss() {
		assertFalse(SiteSvgCleanupWebViewSupport.detect(null).hasAny());
		assertFalse(SiteSvgCleanupWebViewSupport.detect("").hasAny());
		assertFalse(SiteSvgCleanupWebViewSupport.detect(
				"<article><p>通常の記事本文です。</p></article>").hasAny());
		assertEquals("", SiteSvgCleanupWebViewSupport.getCss(null, false));
		assertEquals("", SiteSvgCleanupWebViewSupport.getCss(SiteSvgCleanupWebViewSupport.Detection.empty(), false));
		assertEquals("", SiteSvgCleanupWebViewSupport.getCss(SiteSvgCleanupWebViewSupport.Detection.empty(), true));
	}

	@Test
	public void plainTextKeywordsAndOtherDiagramsDoNotTriggerDetection() {
		String keywordText = "<p>nRhiJb-hEKMR nRhiJb-Qijihe kg99be setting-dropdown "
				+ "uni-article-newsletter uni-landing-newsletter-success "
				+ "_frame _panel _plot _svg _more-button の解説記事です。</p>";
		assertFalse(SiteSvgCleanupWebViewSupport.detect(keywordText).hasAny());

		String mermaidHtml = "<div class=\"fm-mermaid\"><svg id=\"fm-mermaid-1\" viewBox=\"0 0 200 100\">"
				+ "<rect width=\"200\" height=\"100\"></rect></svg></div>";
		assertFalse(SiteSvgCleanupWebViewSupport.detect(mermaidHtml).hasAny());

		String mathJaxHtml = "<div class=\"fm-mathjax\"><mjx-container><svg viewBox=\"0 0 50 20\">"
				+ "<path d=\"M0 0\"></path></svg></mjx-container></div>";
		assertFalse(SiteSvgCleanupWebViewSupport.detect(mathJaxHtml).hasAny());

		String largeSvgHtml = "<figure><svg viewBox=\"0 0 960 540\"><rect width=\"960\" height=\"540\"></rect></svg></figure>";
		assertFalse(SiteSvgCleanupWebViewSupport.detect(largeSvgHtml).hasAny());
	}

	@Test
	public void googleCloudAndWorkspaceCleanupTargetsAreDetectedStrictly() {
		String playButtonHtml = "<div class=\"glue-video__preview-container\">"
				+ "<div class=\"nRhiJb-hEKMR\"><svg viewBox=\"0 0 24 24\"><path d=\"M0 0\"></path></svg></div>"
				+ "</div>";
		SiteSvgCleanupWebViewSupport.Detection d1 = SiteSvgCleanupWebViewSupport.detect(playButtonHtml);
		assertTrue(d1.hasGoogleCloudCleanupTarget());
		assertFalse(d1.hasVsCodeSettingDropdown());
		assertFalse(d1.hasGoogleBlogNewsletter());
		assertFalse(d1.hasAnthropicChart());
		assertFalse(d1.hasAnthropicMoreUi());

		String shareListHtml = "<div class=\"nRhiJb-j5y3u\"><ul class=\"nRhiJb-Qijihe\"><li>share</li></ul></div>";
		assertTrue(SiteSvgCleanupWebViewSupport.detect(shareListHtml).hasGoogleCloudCleanupTarget());

		String copyButtonHtml = "<div class=\"kg99be\"><div class=\"GaRnv\" jsaction=\"click:copy\">"
				+ "<svg viewBox=\"0 0 20 20\"></svg></div></div>";
		assertTrue(SiteSvgCleanupWebViewSupport.detect(copyButtonHtml).hasGoogleCloudCleanupTarget());

		// 構造条件を満たさない類似マークアップでは誤検知しないこと
		assertFalse(SiteSvgCleanupWebViewSupport.detect("<div class=\"nRhiJb-hEKMR\"></div>").hasAny());
		assertFalse(SiteSvgCleanupWebViewSupport.detect("<div class=\"nRhiJb-j5y3u\"><p>通常要素</p></div>").hasAny());
		assertFalse(SiteSvgCleanupWebViewSupport.detect("<div class=\"kg99be\"><div class=\"GaRnv\"></div></div>").hasAny());
	}

	@Test
	public void vsCodeDropdownIsDetectedWithoutAffectingSettingLinkMain() {
		String dropdownHtml = "<span class=\"setting-dropdown\">"
				+ "<span class=\"setting-link-main\">editor.fontSize</span>"
				+ "<button type=\"button\" class=\"setting-dropdown-trigger\">"
				+ "<svg class=\"setting-dropdown-chevron\" viewBox=\"0 0 16 16\"></svg>"
				+ "</button>"
				+ "<span class=\"setting-dropdown-menu\">menu</span>"
				+ "</span>";
		SiteSvgCleanupWebViewSupport.Detection detection = SiteSvgCleanupWebViewSupport.detect(dropdownHtml);
		assertTrue(detection.hasVsCodeSettingDropdown());
		assertFalse(detection.hasGoogleCloudCleanupTarget());

		String css = SiteSvgCleanupWebViewSupport.getCss(detection, false);
		assertTrue(css.contains(".setting-dropdown > button.setting-dropdown-trigger { display: none !important; }"));
		assertTrue(css.contains(".setting-dropdown > .setting-dropdown-menu { display: none !important; }"));
		assertFalse("設定名 .setting-link-main を隠すルールを含まないこと", css.contains("setting-link-main"));

		// メニューのみ残存するパターンも検出すること
		String menuOnlyHtml = "<span class=\"setting-dropdown\"><span class=\"setting-dropdown-menu\">menu</span></span>";
		assertTrue(SiteSvgCleanupWebViewSupport.detect(menuOnlyHtml).hasVsCodeSettingDropdown());

		// サーバー側 cleanup 済みで設定名のみ残った記事は非検出であること
		String cleanedHtml = "<span class=\"setting-dropdown\"><span class=\"setting-link-main\">editor.fontSize</span></span>";
		assertFalse(SiteSvgCleanupWebViewSupport.detect(cleanedHtml).hasAny());
	}

	@Test
	public void googleBlogNewsletterTargetsAreDetected() {
		String sectionHtml = "<section class=\"uni-article-newsletter\"><p>newsletter</p></section>";
		SiteSvgCleanupWebViewSupport.Detection d1 = SiteSvgCleanupWebViewSupport.detect(sectionHtml);
		assertTrue(d1.hasGoogleBlogNewsletter());
		assertFalse(d1.hasAnthropicChart());

		String successHtml = "<div class=\"uni-landing-newsletter-success is-hidden\">"
				+ "<svg aria-hidden=\"true\"><use href=\"#check-circle\"></use></svg></div>";
		assertTrue(SiteSvgCleanupWebViewSupport.detect(successHtml).hasGoogleBlogNewsletter());

		String css = SiteSvgCleanupWebViewSupport.getCss(d1, false);
		assertTrue(css.contains(".uni-article-newsletter { display: none !important; }"));
		assertTrue(css.contains(".uni-landing-newsletter-success { display: none !important; }"));
	}

	@Test
	public void anthropicChartAndMoreUiAreDetectedAcrossCssModuleHashes() {
		String chartHtml = "<figure class=\"ab12cd_frame\">"
				+ "<div class=\"ab12cd_panel\">"
				+ "<div class=\"ab12cd_header\"><figcaption class=\"ab12cd_caption\">"
				+ "<span class=\"ab12cd_title\">タイトル</span>"
				+ "<span class=\"ab12cd_subtitle\">サブタイトル</span>"
				+ "</figcaption>"
				+ "<span class=\"ab12cd_download\" data-chart-export-skip=\"true\">PNG</span></div>"
				+ "<ul class=\"ab12cd_legend\"><li class=\"ab12cd_legendItem\">"
				+ "<button class=\"ab12cd_legendButton\">"
				+ "<svg class=\"ab12cd_swatch\" viewBox=\"0 0 14 14\"><circle cx=\"7\" cy=\"7\" r=\"6\"></circle></svg>"
				+ "</button></li></ul>"
				+ "<div class=\"ab12cd_plot\"><svg class=\"ab12cd_svg\" viewBox=\"0 0 600 300\"></svg></div>"
				+ "</div></figure>";
		SiteSvgCleanupWebViewSupport.Detection chartDetection = SiteSvgCleanupWebViewSupport.detect(chartHtml);
		assertTrue(chartDetection.hasAnthropicChart());
		assertFalse(chartDetection.hasAnthropicMoreUi());

		// 別ハッシュでも検出されること
		String otherHashChart = chartHtml.replace("ab12cd_", "zz98yx_");
		assertTrue(SiteSvgCleanupWebViewSupport.detect(otherHashChart).hasAnthropicChart());

		// 構造を欠く単なる _frame では誤検知しないこと
		String fakeFrame = "<figure class=\"ab12cd_frame\"><div class=\"ab12cd_panel\">"
				+ "<div class=\"ab12cd_plot\"><img src=\"https://example.com/a.png\"></div></div></figure>"
				+ "<svg class=\"ab12cd_svg\"></svg>";
		assertFalse(SiteSvgCleanupWebViewSupport.detect(fakeFrame).hasAny());

		// _more UI 検出と誤検知防止
		String moreHtml = "<div class=\"eAdPIq_more\"><button class=\"eAdPIq_more-button\">"
				+ "<svg viewBox=\"0 0 12 12\"></svg></button></div>";
		SiteSvgCleanupWebViewSupport.Detection moreDetection = SiteSvgCleanupWebViewSupport.detect(moreHtml);
		assertTrue(moreDetection.hasAnthropicMoreUi());
		assertFalse(moreDetection.hasAnthropicChart());

		String fakeMore = "<div class=\"eAdPIq_more\"><button class=\"other-button\">展開</button></div>";
		assertFalse(SiteSvgCleanupWebViewSupport.detect(fakeMore).hasAny());
	}

	@Test
	public void cssIsInjectedOnDemandPerDetectedCategory() {
		String googleCloudHtml = "<div class=\"kg99be\"><div class=\"GaRnv\" jsaction=\"click:copy\"></div></div>";
		String googleCloudCss = SiteSvgCleanupWebViewSupport.getCss(
				SiteSvgCleanupWebViewSupport.detect(googleCloudHtml), false);
		assertTrue(googleCloudCss.contains(".kg99be > .GaRnv[jsaction] { display: none !important; }"));
		assertFalse(googleCloudCss.contains("setting-dropdown"));
		assertFalse(googleCloudCss.contains("uni-article-newsletter"));
		assertFalse(googleCloudCss.contains("--chart-ink"));
		assertFalse(googleCloudCss.contains("_more-button"));

		String combinedHtml = googleCloudHtml
				+ "<section class=\"uni-article-newsletter\"></section>"
				+ "<div class=\"abc_more\"><button class=\"abc_more-button\"></button></div>";
		String combinedCss = SiteSvgCleanupWebViewSupport.getCss(
				SiteSvgCleanupWebViewSupport.detect(combinedHtml), false);
		assertTrue(combinedCss.contains(".kg99be > .GaRnv[jsaction]"));
		assertTrue(combinedCss.contains(".uni-article-newsletter"));
		assertTrue(combinedCss.contains(SiteSvgCleanupWebViewSupport.ANTHROPIC_MORE_SELECTOR));
		assertFalse(combinedCss.contains("setting-dropdown"));
		assertFalse(combinedCss.contains("--chart-ink"));
	}

	@Test
	public void anthropicChartCssContainsRequiredPropertiesAndSwitchesTheme() {
		String chartHtml = "<figure class=\"x_frame\"><div class=\"x_panel\">"
				+ "<div class=\"x_plot\"><svg class=\"x_svg\"></svg></div></div></figure>";
		SiteSvgCleanupWebViewSupport.Detection detection = SiteSvgCleanupWebViewSupport.detect(chartHtml);
		String lightCss = SiteSvgCleanupWebViewSupport.getCss(detection, false);
		String darkCss = SiteSvgCleanupWebViewSupport.getCss(detection, true);

		// ライトモード固有パレット
		assertTrue(lightCss.contains("--chart-ink: #141413;"));
		assertTrue(lightCss.contains("--chart-paper: #faf9f5;"));
		assertTrue(lightCss.contains("--chart-border: #d1cfc5;"));
		assertTrue(lightCss.contains("--chart-gray-300: #d1cfc5;"));
		assertTrue(lightCss.contains("--chart-gray-400: #b0aea5;"));

		// ダークモード固有パレット
		assertTrue(darkCss.contains("--chart-ink: #f2f0e8;"));
		assertTrue(darkCss.contains("--chart-paper: #1f1f1d;"));
		assertTrue(darkCss.contains("--chart-border: #3d3c37;"));
		assertTrue(darkCss.contains("--chart-gray-300: #4a4943;"));
		assertTrue(darkCss.contains("--chart-gray-400: #7a7870;"));
		assertFalse("ダークモードにライト背景 #faf9f5 を含まないこと", darkCss.contains("#faf9f5"));

		// 両モード共通の必須変数・レイアウト・スウォッチ寸法・SVG :empty 保護
		for (String css : new String[] {lightCss, darkCss}) {
			assertTrue(css.contains("--chart-olive: #788c5d;"));
			assertTrue(css.contains("--chart-sky: #6a9bcc;"));
			assertTrue(css.contains("--chart-clay: #d97757;"));
			assertTrue(css.contains("--chart-fig: #c46686;"));
			assertTrue(css.contains("[class$=\"_download\"][data-chart-export-skip]"));
			assertTrue(css.contains("span[data-chart-export-skip] { display: none !important; }"));
			assertTrue(css.contains("ul[class*=\"_legend\"] { display: flex;"));
			assertTrue(css.contains("list-style: none;"));
			assertTrue(css.contains("li[class$=\"_legendItem\"] { display: inline-flex;"));
			assertTrue(css.contains("button[class$=\"_legendButton\"] { display: inline-flex;"));
			assertTrue(css.contains("width: 14px !important;"));
			assertTrue(css.contains("height: 14px !important;"));
			assertTrue(css.contains("width: 20px !important;"));
			assertTrue(css.contains("height: 20px !important;"));
			assertTrue(css.contains("svg[class$=\"_svg\"] { display: block; width: 100%; max-width: 100%; height: auto;"));
			assertTrue(css.contains("svg :empty { display: initial !important; }"));
			assertFalse("SVG text 属性 fill を上書きするルールを含まないこと", css.contains("svg text"));
		}
	}

	@Test
	public void allGeneratedCssSelectorsFollowStrictScopingRules() {
		String allTargetsHtml = "<div class=\"glue-video__preview-container\"><div class=\"nRhiJb-hEKMR\"></div></div>"
				+ "<span class=\"setting-dropdown\"><button class=\"setting-dropdown-trigger\"></button></span>"
				+ "<section class=\"uni-article-newsletter\"></section>"
				+ "<div class=\"m_more\"><button class=\"m_more-button\"></button></div>"
				+ "<figure class=\"c_frame\"><div class=\"c_panel\"><div class=\"c_plot\">"
				+ "<svg class=\"c_svg\"></svg></div></div></figure>";
		SiteSvgCleanupWebViewSupport.Detection detection = SiteSvgCleanupWebViewSupport.detect(allTargetsHtml);
		assertTrue(detection.hasGoogleCloudCleanupTarget());
		assertTrue(detection.hasVsCodeSettingDropdown());
		assertTrue(detection.hasGoogleBlogNewsletter());
		assertTrue(detection.hasAnthropicMoreUi());
		assertTrue(detection.hasAnthropicChart());

		for (boolean isDarkMode : new boolean[] {false, true}) {
			String css = SiteSvgCleanupWebViewSupport.getCss(detection, isDarkMode);
			Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
			int blockCount = 0;
			while (matcher.find()) {
				blockCount++;
				String[] selectors = matcher.group(1).split(",");
				for (String rawSelector : selectors) {
					String selector = rawSelector.trim();
					assertFalse("裸の汎用要素セレクタが検出されました: " + selector,
							BARE_GENERIC_SELECTOR_PATTERN.matcher(selector).find());
					assertFalse("未限定の _swatch セレクタが検出されました: " + selector,
							UNSCOPED_SWATCH_PATTERN.matcher(selector).find());
					if (selector.contains("[class$=\"_frame\"]")) {
						assertTrue("Anthropic 固有構造で限定されていない _frame セレクタ: " + selector,
								selector.startsWith(SiteSvgCleanupWebViewSupport.ANTHROPIC_FRAME_SELECTOR));
					}
					if (selector.contains("[class$=\"_more\"]")) {
						assertTrue("固有子ボタンで限定されていない _more セレクタ: " + selector,
								selector.startsWith(SiteSvgCleanupWebViewSupport.ANTHROPIC_MORE_SELECTOR));
					}
					boolean allowed = false;
					for (String prefix : ALLOWED_PREFIXES) {
						if (selector.startsWith(prefix)) {
							allowed = true;
							break;
						}
					}
					assertTrue("許可プレフィックス外のセレクタ: " + selector, allowed);
				}
			}
			assertTrue("期待する CSS ルールブロック数が不足しています: " + blockCount, blockCount >= 22);
		}
	}
}
