package org.fox.ttrss;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.GanganOnlineWebViewSupport;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GanganOnlineWebViewSupport の単体テスト。
 */
public class GanganOnlineWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		assertFalse(GanganOnlineWebViewSupport.hasGanganOnlineEpisode(null));
		assertFalse(GanganOnlineWebViewSupport.hasGanganOnlineEpisode(""));
		assertFalse(GanganOnlineWebViewSupport.hasGanganOnlineEpisode(
				"<article class=\"entry\"><p>通常の記事本文です。</p></article>"));
	}

	@Test
	public void plainTextMentioningClassNameAndOtherClassAreNotFalsePositive() {
		String textHtml = "<p>ガンガンONLINE の fm-ganganonline-episode クラスについての解説です。</p>";
		assertFalse(GanganOnlineWebViewSupport.hasGanganOnlineEpisode(textHtml));

		String unavailableOnlyHtml = "<div class=\"fm-ganganonline-unavailable\"><p>取得不可風</p></div>";
		assertFalse(GanganOnlineWebViewSupport.hasGanganOnlineEpisode(unavailableOnlyHtml));

		String customClassHtml = "<div class=\"fm-ganganonline-episode-custom\"><p>別クラス風</p></div>";
		assertFalse(GanganOnlineWebViewSupport.hasGanganOnlineEpisode(customClassHtml));
	}

	@Test
	public void ganganOnlineEpisodeAndUnavailableEpisodeAreDetected() {
		String normalEpisode = "<div class=\"fm-ganganonline-episode\">"
				+ "<div class=\"fm-ganganonline-header\">"
				+ "<h3 class=\"fm-ganganonline-series\">テスト作品</h3>"
				+ "<p class=\"fm-ganganonline-title\">第1話</p>"
				+ "<p class=\"fm-ganganonline-author\">テスト作者</p>"
				+ "</div>"
				+ "<div class=\"fm-ganganonline-pages\">"
				+ "<figure class=\"fm-ganganonline-page\" data-fm-gg-page=\"1\">"
				+ "<img class=\"fm-ganganonline-img\" src=\"https://www.ganganonline.com/secure/title/1/chapter/2/manga_page/high/1.webp\">"
				+ "</figure>"
				+ "</div>"
				+ "</div>";
		assertTrue(GanganOnlineWebViewSupport.hasGanganOnlineEpisode(normalEpisode));

		String unavailableEpisode = "<div class=\"wrapper\">"
				+ "<div class=\"fm-ganganonline-episode fm-ganganonline-unavailable\">"
				+ "<figure class=\"fm-ganganonline-thumbnail\">"
				+ "<img class=\"fm-ganganonline-thumb-img\" src=\"https://www.ganganonline.com/secure/title/1/title_thumbnail_main/thumb.webp\">"
				+ "</figure>"
				+ "<p class=\"fm-ganganonline-notice\">このエピソードはアプリ限定または公開終了のため、Web から漫画ページ画像を取得できません。</p>"
				+ "</div>"
				+ "</div>";
		assertTrue(GanganOnlineWebViewSupport.hasGanganOnlineEpisode(unavailableEpisode));
	}

	@Test
	public void cssContainsRequiredLayoutRulesAndStrictScoping() {
		String lightCss = GanganOnlineWebViewSupport.getGanganOnlineCss(false);
		String darkCss = GanganOnlineWebViewSupport.getGanganOnlineCss(true);

		for (String css : new String[] {lightCss, darkCss}) {
			assertTrue(css.contains(".fm-ganganonline-episode { max-width: 900px; max-width: min(100%, 900px);"));
			assertTrue(css.contains("text-align: initial;"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-header { margin: 0 0 1rem; }"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-series { margin: 0 0 0.25rem; line-height: 1.4; }"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-title { margin: 0; line-height: 1.4; }"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-author { margin: 0.25rem 0 0;"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-pages { margin: 0; padding: 0; }"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-page { margin: 0 0 12px; padding: 0; text-align: center; }"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-img { display: block; max-width: 100%; height: auto; margin: 0 auto; }"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-thumbnail { margin: 0 0 12px; padding: 0; }"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-thumb-img { display: block; max-width: 240px; max-width: min(240px, 100%); height: auto; }"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-description { margin: 0 0 12px; line-height: 1.6; }"));
			assertTrue(css.contains(".fm-ganganonline-episode .fm-ganganonline-notice { margin: 12px 0; padding: 10px 14px;"));
			assertTrue(css.contains("border-radius: 4px;"));

			assertFalse("ライト固定の本文色 #222222 を含まないこと", css.contains("#222222"));
			assertFalse("固定 font-size: 15px を含まないこと", css.contains("font-size: 15px"));

			Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
			int blockCount = 0;
			while (matcher.find()) {
				blockCount++;
				String[] selectors = matcher.group(1).split(",");
				for (String rawSelector : selectors) {
					String selector = rawSelector.trim();
					assertTrue("すべてのセレクタが .fm-ganganonline-episode 配下にスコープされていること: " + selector,
							selector.startsWith(".fm-ganganonline-episode"));
				}
			}
			assertTrue("CSS ブロック数が 12 以上であること: " + blockCount, blockCount >= 12);
		}
	}

	@Test
	public void cssSwitchesColorsForLightAndDarkThemes() {
		String lightCss = GanganOnlineWebViewSupport.getGanganOnlineCss(false);
		String darkCss = GanganOnlineWebViewSupport.getGanganOnlineCss(true);

		assertTrue(lightCss.contains("#555555"));
		assertTrue(lightCss.contains("#d0d7de"));
		assertTrue(lightCss.contains("#f6f8fa"));
		assertTrue(lightCss.contains("#444444"));

		assertFalse("ダークモード時にライト専用作者文字色 #555555 を含まないこと", darkCss.contains("#555555"));
		assertFalse("ダークモード時にライト専用枠線 #d0d7de を含まないこと", darkCss.contains("#d0d7de"));
		assertFalse("ダークモード時にライト専用背景 #f6f8fa を含まないこと", darkCss.contains("#f6f8fa"));
		assertFalse("ダークモード時にライト専用案内文字色 #444444 を含まないこと", darkCss.contains("#444444"));

		assertTrue(darkCss.contains("#9ca3af"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.18)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.08)"));
		assertTrue(darkCss.contains("#d1d5db"));
	}
}
