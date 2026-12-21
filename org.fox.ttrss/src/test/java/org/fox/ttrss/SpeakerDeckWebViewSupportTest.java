package org.fox.ttrss;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.SpeakerDeckWebViewSupport;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SpeakerDeckWebViewSupport の単体テスト。
 */
public class SpeakerDeckWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		assertFalse(SpeakerDeckWebViewSupport.hasSpeakerDeck(null));
		assertFalse(SpeakerDeckWebViewSupport.hasSpeakerDeck(""));
		assertFalse(SpeakerDeckWebViewSupport.hasSpeakerDeck(
				"<article class=\"entry\"><p>通常の記事本文です。</p></article>"));
	}

	@Test
	public void plainTextMentioningClassNameAndOtherClassAreNotFalsePositive() {
		String textHtml = "<p>Speaker Deck の fm-speakerdeck-deck クラスについての解説です。</p>";
		assertFalse(SpeakerDeckWebViewSupport.hasSpeakerDeck(textHtml));

		String unavailableOnlyHtml = "<article class=\"fm-speakerdeck-unavailable\"><p>取得不可風</p></article>";
		assertFalse(SpeakerDeckWebViewSupport.hasSpeakerDeck(unavailableOnlyHtml));

		String customClassHtml = "<article class=\"fm-speakerdeck-deck-custom\"><p>別クラス風</p></article>";
		assertFalse(SpeakerDeckWebViewSupport.hasSpeakerDeck(customClassHtml));
	}

	@Test
	public void speakerDeckAndUnavailableDeckAreDetected() {
		String normalDeck = "<article class=\"fm-speakerdeck-deck\">"
				+ "<header class=\"fm-speakerdeck-header\">"
				+ "<h2 class=\"fm-speakerdeck-title\">テストスライド</h2>"
				+ "</header>"
				+ "<div class=\"fm-speakerdeck-slides\">"
				+ "<figure class=\"fm-speakerdeck-slide\">"
				+ "<img class=\"fm-speakerdeck-slide-img\" src=\"https://files.speakerdeck.com/presentations/abc/slide_0.jpg\">"
				+ "</figure>"
				+ "</div>"
				+ "</article>";
		assertTrue(SpeakerDeckWebViewSupport.hasSpeakerDeck(normalDeck));

		String unavailableDeck = "<div class=\"wrapper\">"
				+ "<article class=\"fm-speakerdeck-deck fm-speakerdeck-unavailable\">"
				+ "<p class=\"fm-speakerdeck-notice\">このスライドは処理中またはスライド画像を取得できません。</p>"
				+ "</article>"
				+ "</div>";
		assertTrue(SpeakerDeckWebViewSupport.hasSpeakerDeck(unavailableDeck));
	}

	@Test
	public void cssContainsRequiredLayoutRulesAndStrictScoping() {
		String lightCss = SpeakerDeckWebViewSupport.getSpeakerDeckCss(false);
		String darkCss = SpeakerDeckWebViewSupport.getSpeakerDeckCss(true);

		for (String css : new String[] {lightCss, darkCss}) {
			assertTrue(css.contains(".fm-speakerdeck-deck .fm-speakerdeck-meta { display: flex; flex-wrap: wrap;"));
			assertTrue(css.contains(".fm-speakerdeck-deck .fm-speakerdeck-slide, .fm-speakerdeck-deck .fm-speakerdeck-cover {"));
			assertTrue(css.contains(".fm-speakerdeck-deck .fm-speakerdeck-slide-img { display: block; width: 100%;"));
			assertTrue(css.contains(".fm-speakerdeck-deck .fm-speakerdeck-slide-note {"));
			assertTrue(css.contains("border-left: 3px solid "));
			assertTrue(css.contains("white-space: pre-wrap;"));
			assertTrue(css.contains(".fm-speakerdeck-deck .fm-speakerdeck-slide-text-body {"));
			assertTrue(css.contains(".fm-speakerdeck-deck .fm-speakerdeck-notice {"));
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
					assertTrue("すべてのセレクタが .fm-speakerdeck-deck 配下にスコープされていること: " + selector,
							selector.startsWith(".fm-speakerdeck-deck"));
				}
			}
			assertTrue("CSS ブロック数が 19 以上であること: " + blockCount, blockCount >= 19);
		}
	}

	@Test
	public void cssSwitchesColorsForLightAndDarkThemes() {
		String lightCss = SpeakerDeckWebViewSupport.getSpeakerDeckCss(false);
		String darkCss = SpeakerDeckWebViewSupport.getSpeakerDeckCss(true);

		assertTrue(lightCss.contains("#d0d7de"));
		assertTrue(lightCss.contains("#e5e7eb"));
		assertTrue(lightCss.contains("#57606a"));
		assertTrue(lightCss.contains("#f9fafb"));
		assertTrue(lightCss.contains("#ffffff"));
		assertTrue(lightCss.contains("#f6f8fa"));
		assertTrue(lightCss.contains("#0969da"));
		assertTrue(lightCss.contains("#444444"));

		assertFalse("ダークモード時にライト専用枠線 #d0d7de を含まないこと", darkCss.contains("#d0d7de"));
		assertFalse("ダークモード時にライト専用枠線 #e5e7eb を含まないこと", darkCss.contains("#e5e7eb"));
		assertFalse("ダークモード時にライト専用補助色 #57606a を含まないこと", darkCss.contains("#57606a"));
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
		assertTrue(darkCss.contains("#9ca3af"));
		assertTrue(darkCss.contains("#93cdf6"));
		assertTrue(darkCss.contains("#cbd5e1"));
	}
}
