package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.ShincomiWebViewSupport;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ShincomiWebViewSupport の単体テスト。
 */
public class ShincomiWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		assertFalse(ShincomiWebViewSupport.hasShincomiEpisode(null));
		assertFalse(ShincomiWebViewSupport.hasShincomiEpisode(""));
		assertFalse(ShincomiWebViewSupport.hasShincomiEpisode(
				"<article class=\"entry\"><p>通常の記事本文です。</p></article>"));
	}

	@Test
	public void plainTextMentioningClassNameAndOtherClassAreNotFalsePositive() {
		String textHtml = "<p>小学館 新人コミック大賞 の fm-shincomi-episode クラスについての解説です。</p>";
		assertFalse(ShincomiWebViewSupport.hasShincomiEpisode(textHtml));

		String pageOnlyHtml = "<figure class=\"fm-shincomi-page\"><img class=\"fm-shincomi-img\" src=\"https://shincomi.shogakukan.co.jp/viewer/98/04/301/1.jpg\"></figure>";
		assertFalse(ShincomiWebViewSupport.hasShincomiEpisode(pageOnlyHtml));

		String customClassHtml = "<div class=\"fm-shincomi-episode-custom\"><p>別クラス風</p></div>";
		assertFalse(ShincomiWebViewSupport.hasShincomiEpisode(customClassHtml));
	}

	@Test
	public void shincomiEpisodeWithAndWithoutHeaderAreDetected() {
		String normalEpisode = "<div class=\"fm-shincomi-episode\">"
				+ "<div class=\"fm-shincomi-header\">"
				+ "<h2 class=\"fm-shincomi-title\">第98回 青年部門 入選「テスト作品」</h2>"
				+ "</div>"
				+ "<div class=\"fm-shincomi-pages\">"
				+ "<figure class=\"fm-shincomi-page\" data-fm-shincomi-page=\"1\">"
				+ "<img class=\"fm-shincomi-img\" src=\"https://shincomi.shogakukan.co.jp/viewer/98/04/301/1.jpg\" alt=\"ページ 1\" loading=\"lazy\" referrerpolicy=\"no-referrer\">"
				+ "</figure>"
				+ "<figure class=\"fm-shincomi-page\" data-fm-shincomi-page=\"2\">"
				+ "<img class=\"fm-shincomi-img\" src=\"https://shincomi.shogakukan.co.jp/viewer/98/04/301/2.jpg\" alt=\"ページ 2\" loading=\"lazy\" referrerpolicy=\"no-referrer\">"
				+ "</figure>"
				+ "</div>"
				+ "</div>"
				+ "<div style=\"font-size:8px;\">shincomi</div>";
		assertTrue(ShincomiWebViewSupport.hasShincomiEpisode(normalEpisode));

		String headerlessWrappedEpisode = "<section class=\"wrapper\">"
				+ "<div CLASS=\"container fm-shincomi-episode\">"
				+ "<div class=\"fm-shincomi-pages\">"
				+ "<figure class=\"fm-shincomi-page\" data-fm-shincomi-page=\"1\">"
				+ "<img class=\"fm-shincomi-img\" src=\"https://shincomi.shogakukan.co.jp/eximages/viewer/92/04/401/1.jpg\" alt=\"ページ 1\" loading=\"lazy\" referrerpolicy=\"no-referrer\">"
				+ "</figure>"
				+ "</div>"
				+ "</div>"
				+ "</section>";
		assertTrue(ShincomiWebViewSupport.hasShincomiEpisode(headerlessWrappedEpisode));
	}

	@Test
	public void cssContainsRequiredLayoutRulesAndStrictScoping() {
		String css = ShincomiWebViewSupport.getShincomiCss();

		assertTrue(css.contains(".fm-shincomi-episode { max-width: 900px; max-width: min(100%, 900px); margin: 0 auto;"));
		assertTrue(css.contains("text-align: initial;"));
		assertTrue(css.contains(".fm-shincomi-episode .fm-shincomi-header { margin: 0 0 1rem; }"));
		assertTrue(css.contains(".fm-shincomi-episode .fm-shincomi-title { margin: 0; line-height: 1.4; }"));
		assertTrue(css.contains(".fm-shincomi-episode .fm-shincomi-pages { margin: 0; padding: 0; }"));
		assertTrue(css.contains(".fm-shincomi-episode .fm-shincomi-page { margin: 0 0 12px; padding: 0; text-align: center; }"));
		assertTrue(css.contains(".fm-shincomi-episode .fm-shincomi-img { display: block; max-width: 100%; height: auto; margin: 0 auto; }"));

		assertFalse("テーマ依存を壊す固定文字色を含まないこと", css.contains("color:"));
		assertFalse("テーマ依存を壊す固定背景色を含まないこと", css.contains("background"));
		assertFalse("固定 font-size を含まないこと", css.contains("font-size"));
		assertFalse("ArticleImageWebViewSupport と競合する !important を含まないこと", css.contains("!important"));

		Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
		int blockCount = 0;
		while (matcher.find()) {
			blockCount++;
			String[] selectors = matcher.group(1).split(",");
			for (String rawSelector : selectors) {
				String selector = rawSelector.trim();
				assertTrue("すべてのセレクタが .fm-shincomi-episode 配下にスコープされていること: " + selector,
						selector.startsWith(".fm-shincomi-episode"));
			}
		}
		assertEquals("CSS ブロック数が 6 であること", 6, blockCount);
	}
}
