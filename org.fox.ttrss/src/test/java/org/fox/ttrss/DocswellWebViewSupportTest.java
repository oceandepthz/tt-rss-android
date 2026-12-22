package org.fox.ttrss;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.DocswellWebViewSupport;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DocswellWebViewSupport の単体テスト。
 */
public class DocswellWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		assertFalse(DocswellWebViewSupport.hasDocswellDeck(null));
		assertFalse(DocswellWebViewSupport.hasDocswellDeck(""));
		assertFalse(DocswellWebViewSupport.hasDocswellDeck(
				"<article class=\"entry\"><p>通常の記事本文です。</p></article>"));
	}

	@Test
	public void plainTextMentioningClassNameAndOtherClassAreNotFalsePositive() {
		String textHtml = "<p>Docswell の fm-docswell-deck クラスについての解説です。</p>";
		assertFalse(DocswellWebViewSupport.hasDocswellDeck(textHtml));

		String unavailableOnlyHtml = "<article class=\"fm-docswell-unavailable\"><p>取得不可風</p></article>";
		assertFalse(DocswellWebViewSupport.hasDocswellDeck(unavailableOnlyHtml));

		String customClassHtml = "<article class=\"fm-docswell-deck-custom\"><p>別クラス風</p></article>";
		assertFalse(DocswellWebViewSupport.hasDocswellDeck(customClassHtml));
	}

	@Test
	public void docswellDeckAndUnavailableDeckAreDetected() {
		String articleDeck = "<article class=\"fm-docswell-deck\">"
				+ "<header class=\"fm-docswell-header\">"
				+ "<h2 class=\"fm-docswell-title\">テストスライド</h2>"
				+ "<div class=\"fm-docswell-tags\"><span class=\"fm-docswell-tag\">Android</span></div>"
				+ "</header>"
				+ "<div class=\"fm-docswell-slides\">"
				+ "<figure class=\"fm-docswell-slide\">"
				+ "<img class=\"fm-docswell-slide-img\" src=\"https://bcdn.docswell.com/slide/1.jpg\">"
				+ "</figure>"
				+ "</div>"
				+ "</article>";
		assertTrue(DocswellWebViewSupport.hasDocswellDeck(articleDeck));

		String divDeck = "<div class=\"fm-docswell-deck\">"
				+ "<div class=\"fm-docswell-description\"><p>説明文</p></div>"
				+ "</div>";
		assertTrue(DocswellWebViewSupport.hasDocswellDeck(divDeck));

		String unavailableDeck = "<div class=\"wrapper\">"
				+ "<article class=\"fm-docswell-deck fm-docswell-unavailable\">"
				+ "<figure class=\"fm-docswell-cover\">"
				+ "<img class=\"fm-docswell-slide-img\" src=\"https://bcdn.docswell.com/cover.jpg\">"
				+ "</figure>"
				+ "<p class=\"fm-docswell-notice\">このスライドはスライド画像を取得できないため、画像を展開できません。</p>"
				+ "<div class=\"fm-docswell-slides\">"
				+ "<div class=\"fm-docswell-slide\"><div class=\"fm-docswell-slide-caption\">"
				+ "<div class=\"fm-docswell-slide-index\">ページ 1</div>"
				+ "<details class=\"fm-docswell-slide-text\">"
				+ "<summary class=\"fm-docswell-slide-text-summary\">テキストを表示</summary>"
				+ "<div class=\"fm-docswell-slide-text-body\">本文テキスト</div>"
				+ "</details>"
				+ "</div></div>"
				+ "</div>"
				+ "</article>"
				+ "</div>";
		assertTrue(DocswellWebViewSupport.hasDocswellDeck(unavailableDeck));
	}

	@Test
	public void cssContainsRequiredLayoutRulesAndStrictScoping() {
		String lightCss = DocswellWebViewSupport.getDocswellCss(false);
		String darkCss = DocswellWebViewSupport.getDocswellCss(true);

		for (String css : new String[] {lightCss, darkCss}) {
			assertTrue(css.contains(".fm-docswell-deck .fm-docswell-meta { display: flex; flex-wrap: wrap;"));
			assertTrue(css.contains(".fm-docswell-deck .fm-docswell-tags { display: flex; flex-wrap: wrap;"));
			assertTrue(css.contains(".fm-docswell-deck .fm-docswell-tag {"));
			assertTrue(css.contains("border-radius: 999px;"));
			assertTrue(css.contains(".fm-docswell-deck .fm-docswell-slide, .fm-docswell-deck .fm-docswell-cover {"));
			assertTrue(css.contains(".fm-docswell-deck .fm-docswell-slide-img { display: block; width: 100%;"));
			assertTrue(css.contains(".fm-docswell-deck .fm-docswell-slide-caption:first-child { border-top: none; }"));
			assertTrue(css.contains("white-space: pre-wrap;"));
			assertTrue(css.contains(".fm-docswell-deck .fm-docswell-slide-text-body {"));
			assertTrue(css.contains(".fm-docswell-deck .fm-docswell-notice {"));
			assertTrue(css.contains("text-align: left;"));

			assertFalse("ライト固定の本文色 #222222 を含まないこと", css.contains("#222222"));
			assertFalse("固定 font-size: 15px を含まないこと", css.contains("font-size: 15px"));

			Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
			int blockCount = 0;
			while (matcher.find()) {
				blockCount++;
				String[] selectors = matcher.group(1).split(",");
				for (String rawSelector : selectors) {
					String selector = rawSelector.trim();
					assertTrue("すべてのセレクタが .fm-docswell-deck 配下にスコープされていること: " + selector,
							selector.startsWith(".fm-docswell-deck"));
				}
			}
			assertTrue("CSS ブロック数が 21 以上であること: " + blockCount, blockCount >= 21);
		}
	}

	@Test
	public void cssSwitchesColorsForLightAndDarkThemes() {
		String lightCss = DocswellWebViewSupport.getDocswellCss(false);
		String darkCss = DocswellWebViewSupport.getDocswellCss(true);

		assertTrue(lightCss.contains("#d0d7de"));
		assertTrue(lightCss.contains("#e5e7eb"));
		assertTrue(lightCss.contains("#57606a"));
		assertTrue(lightCss.contains("#e0f2fe"));
		assertTrue(lightCss.contains("#0369a1"));
		assertTrue(lightCss.contains("#f9fafb"));
		assertTrue(lightCss.contains("#ffffff"));
		assertTrue(lightCss.contains("#f6f8fa"));
		assertTrue(lightCss.contains("#0969da"));
		assertTrue(lightCss.contains("#444444"));

		assertFalse("ダークモード時にライト専用枠線 #d0d7de を含まないこと", darkCss.contains("#d0d7de"));
		assertFalse("ダークモード時にライト専用枠線 #e5e7eb を含まないこと", darkCss.contains("#e5e7eb"));
		assertFalse("ダークモード時にライト専用補助色 #57606a を含まないこと", darkCss.contains("#57606a"));
		assertFalse("ダークモード時にライト専用タグ背景 #e0f2fe を含まないこと", darkCss.contains("#e0f2fe"));
		assertFalse("ダークモード時にライト専用タグ文字色 #0369a1 を含まないこと", darkCss.contains("#0369a1"));
		assertFalse("ダークモード時にライト専用背景 #f9fafb を含まないこと", darkCss.contains("#f9fafb"));
		assertFalse("ダークモード時にライト専用背景 #ffffff を含まないこと", darkCss.contains("#ffffff"));
		assertFalse("ダークモード時にライト専用背景 #f6f8fa を含まないこと", darkCss.contains("#f6f8fa"));
		assertFalse("ダークモード時にライト専用アクセント色 #0969da を含まないこと", darkCss.contains("#0969da"));
		assertFalse("ダークモード時にライト専用案内文字色 #444444 を含まないこと", darkCss.contains("#444444"));

		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.18)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.14)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.06)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.05)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.04)"));
		assertTrue(darkCss.contains("rgba(56, 189, 248, 0.18)"));
		assertTrue(darkCss.contains("#7dd3fc"));
		assertTrue(darkCss.contains("#9ca3af"));
		assertTrue(darkCss.contains("#93cdf6"));
		assertTrue(darkCss.contains("#cbd5e1"));
	}
}
