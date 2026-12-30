package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.ArticleImageWebViewSupport;
import org.fox.ttrss.util.HatebuWebViewSupport;
import org.fox.ttrss.util.HatebuWebViewSupport.Detection;
import org.fox.ttrss.util.HatebuWebViewSupport.Section;
import org.junit.Test;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * HatebuWebViewSupport の単体テスト。
 */
public class HatebuWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	private static final Set<String> BARE_GENERIC_SELECTORS = Set.of(
			"h1", "h2", "h3", "h4", "h5", "h6", "p", "div", "span", "a",
			"img", "iframe", "ul", "ol", "li", "figure", "section", "*",
			".breadcrumb", ".comment-body"
	);

	@Test
	public void nullEmptyAndPlainArticleReturnEmptyDetectionAndNoCss() {
		Detection nullDetection = HatebuWebViewSupport.detect(null);
		assertFalse(nullDetection.hasAny());
		assertTrue(nullDetection.getSections().isEmpty());
		assertFalse(nullDetection.has(null));
		assertFalse(nullDetection.has(Section.COMMENT_LIST));
		assertEquals("", HatebuWebViewSupport.buildCss(null, false));
		assertEquals("", HatebuWebViewSupport.buildCss(nullDetection, false));
		assertEquals("", HatebuWebViewSupport.buildCss(nullDetection, true));

		Detection emptyDetection = HatebuWebViewSupport.detect("");
		assertFalse(emptyDetection.hasAny());
		assertEquals("", HatebuWebViewSupport.buildCss(emptyDetection, false));

		String plainHtml = "<article class=\"entry\"><h2>通常記事</h2><p>本文です。</p></article>";
		Detection plainDetection = HatebuWebViewSupport.detect(plainHtml);
		assertFalse(plainDetection.hasAny());
		assertEquals("", HatebuWebViewSupport.buildCss(plainDetection, false));
		assertEquals("", HatebuWebViewSupport.buildCss(plainDetection, true));
	}

	@Test
	public void plainTextAndGenericMarkupDoNotTriggerFalsePositives() {
		String[] nonMatchingSamples = {
				// テキスト中にクラス名が含まれるだけの記事
				"<p>hatebu-comment entry-relationContents breadcrumb-home comment-body-contents "
						+ "comment-entry entry-user-icon entry-info-title entry-info-meta "
						+ "entry-comment-contents entry-comment-permalink</p>",
				// .breadcrumb-home を持たない汎用 .breadcrumb
				"<ul class=\"breadcrumb\"><li><a href=\"/\">ホーム</a></li></ul>",
				// 直下 .comment-body-contents を持たない汎用 .comment-body
				"<div class=\"comment-body\"><p>GitHub コメント本文</p></div>",
				// img を持たない .entry-user-icon
				"<span class=\"entry-user-icon\">user</span>"
		};

		for (String html : nonMatchingSamples) {
			Detection detection = HatebuWebViewSupport.detect(html);
			assertFalse("誤検出しないこと: " + html, detection.hasAny());
			assertEquals("非検出時は CSS を注入しないこと", "",
					HatebuWebViewSupport.buildCss(detection, false));
		}
	}

	@Test
	public void eachSectionIsDetectedIndependentlyWithScopedCss() {
		// コメント欄のみ
		String commentHtml = "<div class=\"hatebu-comment\"><span>コメント</span></div>";
		Detection commentDetection = HatebuWebViewSupport.detect(commentHtml);
		assertEquals(Collections.singleton(Section.COMMENT_LIST), commentDetection.getSections());
		String commentCss = HatebuWebViewSupport.buildCss(commentDetection, false);
		assertTrue(commentCss.contains(".hatebu-comment:not(#fm-s)"));
		assertTrue(commentCss.contains("data:image/svg+xml"));
		assertFalse(commentCss.contains(".entry-relationContents"));
		assertFalse(commentCss.contains(".breadcrumb"));
		assertFalse(commentCss.contains(".entry-comment-permalink"));

		// 関連記事のみ
		String relationHtml = "<section class=\"entry-relationContents\">"
				+ "<h3 class=\"entry-relationContents-sectionTitle\">関連記事</h3></section>";
		Detection relationDetection = HatebuWebViewSupport.detect(relationHtml);
		assertEquals(Collections.singleton(Section.RELATION_CONTENTS), relationDetection.getSections());
		String relationCss = HatebuWebViewSupport.buildCss(relationDetection, false);
		assertTrue(relationCss.contains(".entry-relationContents:not(#fm-s)"));
		assertTrue(relationCss.contains(".entry-relationContents-thumb"));
		assertFalse(relationCss.contains(".hatebu-comment"));
		assertFalse(relationCss.contains(".breadcrumb"));
		assertFalse(relationCss.contains(".entry-comment-permalink"));

		// コメント個別ページのみ
		String permalinkHtml = "<ul class=\"breadcrumb\"><li>"
				+ "<img class=\"breadcrumb-home\" src=\"/home.svg\" alt=\"\"></li></ul>"
				+ "<div class=\"comment-body\"><div class=\"comment-body-contents\">本文</div></div>";
		Detection permalinkDetection = HatebuWebViewSupport.detect(permalinkHtml);
		assertEquals(Collections.singleton(Section.COMMENT_PERMALINK_PAGE), permalinkDetection.getSections());
		String permalinkCss = HatebuWebViewSupport.buildCss(permalinkDetection, false);
		assertTrue(permalinkCss.contains(".breadcrumb:has(.breadcrumb-home):not(#fm-s)"));
		assertTrue(permalinkCss.contains(".comment-body:has(> .comment-body-contents):not(#fm-s)"));
		assertTrue(permalinkCss.contains("data:image/svg+xml"));
		assertFalse(permalinkCss.contains(".hatebu-comment"));
		assertFalse(permalinkCss.contains(".entry-relationContents"));
		assertFalse(permalinkCss.contains(".entry-comment-permalink"));

		// エントリ個別ページのみ
		String entryHtml = "<h1 class=\"entry-info-title\">タイトル</h1>"
				+ "<div class=\"entry-info-meta\">メタ</div>"
				+ "<a class=\"entry-user-icon\"><img src=\"/icon.png\" alt=\"\"></a>"
				+ "<span class=\"entry-comment-permalink\">リンク</span>";
		Detection entryDetection = HatebuWebViewSupport.detect(entryHtml);
		assertEquals(Collections.singleton(Section.ENTRY_PAGE), entryDetection.getSections());
		String entryCss = HatebuWebViewSupport.buildCss(entryDetection, false);
		assertTrue(entryCss.contains(".entry-user-icon:not(#fm-s) img"));
		assertTrue(entryCss.contains(".entry-info-title:not(#fm-s)"));
		assertTrue(entryCss.contains(".entry-info-meta:not(#fm-s)"));
		assertTrue(entryCss.contains(".entry-comment-permalink:not(#fm-s)"));
		assertTrue(entryCss.contains("display: none !important;"));
		assertFalse(entryCss.contains(".hatebu-comment"));
		assertFalse(entryCss.contains(".entry-relationContents"));
		assertFalse(entryCss.contains(".breadcrumb"));
	}

	@Test
	public void hatebuCommentWithNestedEntryCommentContentsDoesNotTriggerEntryPage() {
		String hatebuUtilsCommentHtml = "<div class=\"hatebu-comment\">"
				+ "<div class=\"entry-comment-contents\">"
				+ "<img src=\"/avatar.png\" alt=\"user\">"
				+ "<span class=\"entry-comment-username\">user</span>"
				+ "<span class=\"entry-comment-text\">コメント</span>"
				+ "<ul class=\"entry-comment-tags\"><li>tag</li></ul>"
				+ "<p class=\"entry-comment-meta\"><span class=\"entry-comment-timestamp\">2026/12/30 12:00</span></p>"
				+ "</div></div>";

		Detection commentOnly = HatebuWebViewSupport.detect(hatebuUtilsCommentHtml);
		assertEquals(Collections.singleton(Section.COMMENT_LIST), commentOnly.getSections());
		assertFalse("ENTRY_PAGE が誤発火しないこと", commentOnly.has(Section.ENTRY_PAGE));

		String combinedHtml = hatebuUtilsCommentHtml
				+ "<section class=\"entry-relationContents\">"
				+ "<h3 class=\"entry-relationContents-sectionTitle\">関連記事</h3>"
				+ "<ul class=\"entry-relationContents-list\"><li>"
				+ "<div class=\"entry-relationContents-text\">"
				+ "<img class=\"entry-relationContents-favicon\" src=\"/favicon.ico\" alt=\"\">"
				+ "<h4 class=\"entry-relationContents-title\"><a href=\"https://example.com\">記事</a></h4>"
				+ "<p><span class=\"entry-relationContents-users\"><a href=\"https://b.hatena.ne.jp\">10 users</a></span>"
				+ "<span class=\"entry-relationContents-domain\"><a href=\"https://b.hatena.ne.jp\">example.com</a></span></p>"
				+ "</div><a href=\"https://example.com\"><span class=\"entry-relationContents-thumb\"></span></a>"
				+ "</li></ul></section>";

		Detection combined = HatebuWebViewSupport.detect(combinedHtml);
		assertEquals(EnumSet.of(Section.COMMENT_LIST, Section.RELATION_CONTENTS), combined.getSections());
		assertFalse("関連記事併設時も ENTRY_PAGE が誤発火しないこと", combined.has(Section.ENTRY_PAGE));
	}

	@Test
	public void standaloneEntryCommentContentsTriggersEntryPage() {
		String standaloneHtml = "<div class=\"entry-comment-contents\">単独コメント</div>";
		Detection standaloneDetection = HatebuWebViewSupport.detect(standaloneHtml);
		assertEquals(Collections.singleton(Section.ENTRY_PAGE), standaloneDetection.getSections());

		String mixedPageHtml = "<div class=\"comment-entry\">エントリ枠</div>"
				+ "<div class=\"entry-info-title\">タイトル</div>"
				+ "<div class=\"entry-info-meta\">メタ</div>"
				+ "<a class=\"entry-user-icon\"><img src=\"/u.png\" alt=\"\"></a>"
				+ "<span class=\"entry-comment-permalink\">perm</span>";
		Detection mixedDetection = HatebuWebViewSupport.detect(mixedPageHtml);
		assertEquals(EnumSet.of(Section.COMMENT_PERMALINK_PAGE, Section.ENTRY_PAGE),
				mixedDetection.getSections());
	}

	@Test
	public void imageRulesOutrankArticleImageWebViewSupport() {
		String imageCss = ArticleImageWebViewSupport.buildImageCss(8);
		assertTrue(imageCss.contains("img:not("));
		assertTrue(imageCss.contains("height: auto !important;"));
		assertFalse("ArticleImageWebViewSupport の img セレクタに ID セレクタが無い前提",
				imageCss.contains("#"));

		Map<String, String> rules = parseRules(buildAllSectionsCss(false));
		assertHasImageProtection(rules, ".hatebu-comment:not(#fm-s) img", "32px");
		assertHasImageProtection(rules, ".entry-relationContents:not(#fm-s) .entry-relationContents-favicon", "16px");
		assertHasImageProtection(rules, ".breadcrumb:has(.breadcrumb-home):not(#fm-s) .breadcrumb-home", "16px");
		assertHasImageProtection(rules, ".entry-user-icon:not(#fm-s) img", "32px");
	}

	@Test
	public void cssRuleOrderPreservesSpecificOverrides() {
		Map<String, Integer> positions = parseRulePositions(buildAllSectionsCss(false));

		assertOrder(positions,
				".hatebu-comment:not(#fm-s) *",
				".hatebu-comment:not(#fm-s) .entry-comment-meta");
		assertOrder(positions,
				".hatebu-comment:not(#fm-s) .entry-comment-tags li",
				".hatebu-comment:not(#fm-s) .entry-comment-tags li:first-child");
		assertOrder(positions,
				".entry-relationContents:not(#fm-s) *",
				".entry-relationContents:not(#fm-s) .entry-relationContents-text > p");
		assertOrder(positions,
				".breadcrumb:has(.breadcrumb-home):not(#fm-s) li",
				".breadcrumb:has(.breadcrumb-home):not(#fm-s) li:last-child");
	}

	@Test
	public void cssSwitchesColorsForLightAndDarkThemes() {
		String lightCss = buildAllSectionsCss(false);
		String darkCss = buildAllSectionsCss(true);

		assertTrue(lightCss.contains("#efefef"));
		assertTrue(lightCss.contains("#333333"));
		assertTrue(lightCss.contains("#ececec"));
		assertTrue(lightCss.contains("#cccccc"));
		assertTrue(lightCss.contains("#ff4166"));

		assertFalse("ダークモードにライト専用色 #efefef を含まないこと", darkCss.contains("#efefef"));
		assertFalse("ダークモードにライト専用色 #333333 を含まないこと", darkCss.contains("#333333"));
		assertFalse("ダークモードにライト専用色 #ececec を含まないこと", darkCss.contains("#ececec"));
		assertFalse("ダークモードにライト専用色 #cccccc を含まないこと", darkCss.contains("#cccccc"));

		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.08)"));
		assertTrue(darkCss.contains("#e6edf3"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.14)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.22)"));
		assertTrue(darkCss.contains("#ff6b86"));
	}

	@Test
	public void noBareGenericSelectorsAndNoExternalHttpUrls() {
		for (boolean isDarkMode : new boolean[] {false, true}) {
			String css = buildAllSectionsCss(isDarkMode);
			assertFalse("外部 http:// URL を含まないこと", css.contains("http://"));
			assertFalse("外部 https:// URL を含まないこと", css.contains("https://"));
			assertTrue("インライン data:image/svg+xml を使用すること", css.contains("data:image/svg+xml"));

			Map<String, String> rules = parseRules(css);
			assertFalse(rules.isEmpty());
			for (String selector : rules.keySet()) {
				assertFalse("裸の汎用セレクタが含まれないこと: " + selector,
						BARE_GENERIC_SELECTORS.contains(selector));
				assertTrue("全セレクタに :not(#fm-s) が付与されていること: " + selector,
						selector.contains(":not(#fm-s)"));
				if (selector.startsWith(".breadcrumb")) {
					assertTrue(".breadcrumb 起点セレクタは :has(.breadcrumb-home) で限定すること: " + selector,
							selector.contains(":has(.breadcrumb-home)"));
				}
				if (selector.startsWith(".comment-body")) {
					assertTrue(".comment-body 起点セレクタは :has(> .comment-body-contents) で限定すること: " + selector,
							selector.contains(":has(> .comment-body-contents)"));
				}
			}
		}
	}

	private static String buildAllSectionsCss(boolean isDarkMode) {
		String allHtml = "<div class=\"hatebu-comment\"></div>"
				+ "<section class=\"entry-relationContents\"></section>"
				+ "<ul class=\"breadcrumb\"><li><img class=\"breadcrumb-home\" src=\"/home.svg\" alt=\"\"></li></ul>"
				+ "<div class=\"comment-body\"><div class=\"comment-body-contents\"></div></div>"
				+ "<a class=\"entry-user-icon\"><img src=\"/u.png\" alt=\"\"></a>";
		Detection detection = HatebuWebViewSupport.detect(allHtml);
		assertEquals(EnumSet.allOf(Section.class), detection.getSections());
		return HatebuWebViewSupport.buildCss(detection, isDarkMode);
	}

	private static void assertHasImageProtection(Map<String, String> rules, String selector, String size) {
		assertTrue("ID 詳細度確保のため :not(#fm-s) を含むこと: " + selector, selector.contains(":not(#fm-s)"));
		String body = rules.get(selector);
		assertNotNull("画像セレクタが存在すること: " + selector, body);
		assertTrue(selector + " に width: " + size + " !important;", body.contains("width: " + size + " !important;"));
		assertTrue(selector + " に height: " + size + " !important;", body.contains("height: " + size + " !important;"));
		assertTrue(selector + " に max-width: " + size + " !important;", body.contains("max-width: " + size + " !important;"));
		assertTrue(selector + " に min-width: " + size + " !important;", body.contains("min-width: " + size + " !important;"));
	}

	private static void assertOrder(Map<String, Integer> positions, String earlier, String later) {
		Integer earlierPos = positions.get(earlier);
		Integer laterPos = positions.get(later);
		assertNotNull("セレクタが存在すること: " + earlier, earlierPos);
		assertNotNull("セレクタが存在すること: " + later, laterPos);
		assertTrue(earlier + " が " + later + " より前に定義されていること", earlierPos < laterPos);
	}

	private static Map<String, String> parseRules(String css) {
		Map<String, String> rules = new LinkedHashMap<>();
		Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
		while (matcher.find()) {
			String body = matcher.group(2).trim();
			for (String rawSelector : matcher.group(1).split(",")) {
				rules.put(rawSelector.trim(), body);
			}
		}
		return rules;
	}

	private static Map<String, Integer> parseRulePositions(String css) {
		Map<String, Integer> positions = new LinkedHashMap<>();
		Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
		int index = 0;
		while (matcher.find()) {
			for (String rawSelector : matcher.group(1).split(",")) {
				positions.putIfAbsent(rawSelector.trim(), index);
			}
			index++;
		}
		return positions;
	}
}
