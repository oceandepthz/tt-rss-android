package org.fox.ttrss;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.FanboxWebViewSupport;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FanboxWebViewSupport の単体テスト。
 */
public class FanboxWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		assertFalse(FanboxWebViewSupport.hasFanboxPost(null));
		assertFalse(FanboxWebViewSupport.hasFanboxPost(""));
		assertFalse(FanboxWebViewSupport.hasFanboxPost(
				"<article class=\"entry\"><p>通常の記事本文です。</p></article>"));
	}

	@Test
	public void plainTextMentioningClassNameAndModifierOnlyAreNotFalsePositive() {
		String textHtml = "<p>pixivFANBOX の fm-fanbox-post クラスについての解説です。</p>";
		assertFalse(FanboxWebViewSupport.hasFanboxPost(textHtml));

		String modifierOnlyHtml = "<article class=\"fm-fanbox-post--restricted\"><p>限定記事風</p></article>";
		assertFalse(FanboxWebViewSupport.hasFanboxPost(modifierOnlyHtml));
	}

	@Test
	public void fanboxPostAndRestrictedPostAreDetected() {
		String normalPost = "<article class=\"fm-fanbox-post\">"
				+ "<header class=\"fm-fanbox-header\">"
				+ "<h1 class=\"fm-fanbox-title\">テスト投稿</h1>"
				+ "</header>"
				+ "<div class=\"fm-fanbox-body\"><p>本文</p></div>"
				+ "</article>";
		assertTrue(FanboxWebViewSupport.hasFanboxPost(normalPost));

		String restrictedPost = "<div class=\"wrapper\">"
				+ "<article class=\"fm-fanbox-post fm-fanbox-post--restricted\">"
				+ "<div class=\"fm-fanbox-restricted\"><p>支援者限定です。</p></div>"
				+ "</article>"
				+ "</div>";
		assertTrue(FanboxWebViewSupport.hasFanboxPost(restrictedPost));
	}

	@Test
	public void cssContainsRequiredLayoutRulesAndStrictScoping() {
		String lightCss = FanboxWebViewSupport.getFanboxCss(false);
		String darkCss = FanboxWebViewSupport.getFanboxCss(true);

		for (String css : new String[] {lightCss, darkCss}) {
			assertTrue(css.contains(".fm-fanbox-post .fm-fanbox-badges { display: flex; flex-wrap: wrap;"));
			assertTrue(css.contains(".fm-fanbox-post .fm-fanbox-meta { display: flex; flex-wrap: wrap;"));
			assertTrue(css.contains(".fm-fanbox-post .fm-fanbox-tags { display: flex; flex-wrap: wrap;"));
			assertTrue(css.contains(".fm-fanbox-post .fm-fanbox-card-link { display: flex;"));
			assertTrue(css.contains(".fm-fanbox-post .fm-fanbox-card-text { display: flex; flex-direction: column;"));
			assertTrue(css.contains("width: 112px; height: 64px; max-width: 112px; object-fit: cover;"));
			assertTrue(css.contains("width: 100%; max-width: 640px; aspect-ratio: 16 / 9; height: auto;"));

			assertFalse("ライト固定の本文色 #222222 を含まないこと", css.contains("#222222"));
			assertFalse("固定 font-size: 15px を含まないこと", css.contains("font-size: 15px"));

			Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
			int blockCount = 0;
			while (matcher.find()) {
				blockCount++;
				String[] selectors = matcher.group(1).split(",");
				for (String rawSelector : selectors) {
					String selector = rawSelector.trim();
					assertTrue("すべてのセレクタが .fm-fanbox-post 配下にスコープされていること: " + selector,
							selector.startsWith(".fm-fanbox-post"));
				}
			}
			assertTrue(blockCount >= 25);
		}
	}

	@Test
	public void cssSwitchesColorsForLightAndDarkThemes() {
		String lightCss = FanboxWebViewSupport.getFanboxCss(false);
		String darkCss = FanboxWebViewSupport.getFanboxCss(true);

		assertTrue(lightCss.contains("#ffe8c2"));
		assertTrue(lightCss.contains("#fde2e2"));
		assertTrue(lightCss.contains("#fffbeb"));
		assertTrue(lightCss.contains("#f9fafb"));
		assertTrue(lightCss.contains("#ffffff"));
		assertTrue(lightCss.contains("#e5e7eb"));

		assertFalse("ダークモード時にライト専用背景 #fffbeb を含まないこと", darkCss.contains("#fffbeb"));
		assertFalse("ダークモード時にライト専用背景 #f9fafb を含まないこと", darkCss.contains("#f9fafb"));
		assertFalse("ダークモード時にライト専用背景 #ffffff を含まないこと", darkCss.contains("#ffffff"));
		assertFalse("ダークモード時にライト専用背景 #ffe8c2 を含まないこと", darkCss.contains("#ffe8c2"));
		assertFalse("ダークモード時にライト専用背景 #fde2e2 を含まないこと", darkCss.contains("#fde2e2"));
		assertFalse("ダークモード時にライト専用仕切り線 #e5e7eb を含まないこと", darkCss.contains("#e5e7eb"));

		assertTrue(darkCss.contains("#fcd34d"));
		assertTrue(darkCss.contains("#fca5a5"));
		assertTrue(darkCss.contains("#fde68a"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.06)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.14)"));
	}
}
