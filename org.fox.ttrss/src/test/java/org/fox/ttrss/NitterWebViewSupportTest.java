package org.fox.ttrss;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.NitterWebViewSupport;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NitterWebViewSupport の単体テスト。
 */
public class NitterWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");
	private static final Pattern UNSCOPED_VERIFIED_ICON_PATTERN =
			Pattern.compile("(?<!div)\\.verified-icon(?![\\w-])");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(null));
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(""));
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(
				"<p>通常の記事です。</p><svg viewBox=\"0 0 24 24\"><path d=\"M0 0h24v24H0z\"></path></svg>"));
	}

	@Test
	public void plainTextMentioningKeywordsIsNotFalsePositive() {
		String textHtml = "<p>Nitter の main-thread や verified-icon と verified-badge の解説記事です。</p>";
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(textHtml));
	}

	@Test
	public void nitterSvgVerifiedBadgesAreDetected() {
		String[] variants = new String[] {"verified-icon blue", "verified-icon business",
				"verified-icon government", "verified-icon"};

		for (String iconClass : variants) {
			String html = "<div class=\"timeline main-thread\">"
					+ "<div class=\"main-tweet\"><div class=\"tweet-header\">"
					+ "<div class=\"fullname-and-username\">"
					+ "<a class=\"fullname\" href=\"https://example.test/user\">Example User</a>"
					+ "<div class=\"" + iconClass + "\">"
					+ "<svg class=\"verified-badge\" viewBox=\"0 0 24 24\" role=\"img\">"
					+ "<path class=\"verified-badge-bg\" d=\"M0 0h24v24H0z\"></path>"
					+ "<path class=\"verified-badge-check\" d=\"M10 16l-4-4\"></path>"
					+ "</svg></div>"
					+ "</div></div></div></div>";
			assertTrue("種別クラス '" + iconClass + "' が検出されること",
					NitterWebViewSupport.hasVerifiedBadge(html));
		}
	}

	@Test
	public void legacyFontelloAndSpanIconsAreNotDetected() {
		String legacySpanHtml = "<div class=\"main-thread\">"
				+ "<span class=\"icon-ok verified-icon blue\"></span>"
				+ "</div>";
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(legacySpanHtml));

		String legacyFontelloHtml = "<div class=\"main-thread\">"
				+ "<div class=\"verified-icon blue\">"
				+ "<span class=\"icon-circle verified-icon-circle\"></span>"
				+ "<span class=\"icon-ok verified-icon-check\"></span>"
				+ "</div></div>";
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(legacyFontelloHtml));
	}

	@Test
	public void verifiedBadgeOutsideMainThreadIsNotDetected() {
		String outsideHtml = "<div class=\"article-body\">"
				+ "<div class=\"verified-icon blue\">"
				+ "<svg class=\"verified-badge\" viewBox=\"0 0 24 24\">"
				+ "<path class=\"verified-badge-bg\" d=\"M0 0h24v24H0z\"></path>"
				+ "</svg></div></div>";
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(outsideHtml));
	}

	@Test
	public void verifiedBadgeCssContainsRequiredRulesAndScoping() {
		String css = NitterWebViewSupport.getVerifiedBadgeCss();

		assertTrue(css.contains(".main-thread div.verified-icon {"));
		assertTrue(css.contains("display: inline-block;"));
		assertTrue(css.contains("position: relative;"));
		assertTrue(css.contains("width: 14px;"));
		assertTrue(css.contains("height: 14px;"));
		assertTrue(css.contains("margin: 0 2px;"));
		assertTrue(css.contains("vertical-align: middle;"));

		assertTrue(css.contains(".main-thread div.verified-icon .verified-badge {"));
		assertTrue(css.contains("display: block;"));
		assertTrue(css.contains("width: 100%;"));
		assertTrue(css.contains("height: 100%;"));
		assertTrue(css.contains("margin: 0;"));

		assertTrue(css.contains(".main-thread div.verified-icon .verified-badge-bg { fill: currentColor; }"));
		assertTrue(css.contains(".main-thread div.verified-icon .verified-badge-check { fill: #ffffff; }"));
		assertTrue(css.contains(".main-thread div.verified-icon.blue .verified-badge-bg { fill: #1d9bf0; }"));
		assertTrue(css.contains(".main-thread div.verified-icon.business .verified-badge-bg { fill: #e2b719; }"));
		assertTrue(css.contains(".main-thread div.verified-icon.government .verified-badge-bg { fill: #829aab; }"));

		// すべての .verified-icon セレクタが div.verified-icon に限定されていることを検証
		Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
		int blockCount = 0;
		while (matcher.find()) {
			blockCount++;
			String[] selectors = matcher.group(1).split(",");
			for (String rawSelector : selectors) {
				String selector = rawSelector.trim();
				assertTrue("すべてのセレクタが .main-thread 配下にスコープされていること: " + selector,
						selector.startsWith(".main-thread "));
				assertFalse("div.verified-icon に限定されていないセレクタ: " + selector,
						UNSCOPED_VERIFIED_ICON_PATTERN.matcher(selector).find());
			}
		}
		assertTrue(blockCount >= 7);
	}
}
