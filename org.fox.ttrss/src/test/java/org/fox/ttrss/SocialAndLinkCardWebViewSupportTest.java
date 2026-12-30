package org.fox.ttrss;

import org.fox.ttrss.util.ArticleImageWebViewSupport;
import org.fox.ttrss.util.SocialAndLinkCardWebViewSupport;
import org.fox.ttrss.util.SocialAndLinkCardWebViewSupport.Detection;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * {@link SocialAndLinkCardWebViewSupport} の単体テスト。
 * Bluesky 投稿・スレッド（.bsky-*）、OGP リンクカード（aside.fm-site-head-info）、
 * Qiita リンクカード（.custom-link-card）の検出精度、オンデマンド CSS 分離、
 * スコープ非干渉、詳細度保護、レスポンシブ定義、ライト／ダーク配色切替を検証する。
 */
public class SocialAndLinkCardWebViewSupportTest {

	private static final String MEDIA_MOBILE = "@media (max-width: 600px)";

	private static final class ParsedCss {
		final Map<String, String> topLevelRules = new LinkedHashMap<>();
		final Map<String, Integer> topLevelPositions = new LinkedHashMap<>();
		final Map<String, Map<String, String>> mediaRules = new LinkedHashMap<>();
		final List<String> allSelectors = new ArrayList<>();
	}

	@Test
	public void detectReturnsEmptyForNullEmptyAndPlainHtml() {
		assertFalse(SocialAndLinkCardWebViewSupport.detect(null).hasAny());
		assertFalse(SocialAndLinkCardWebViewSupport.detect("").hasAny());
		assertFalse(SocialAndLinkCardWebViewSupport.detect("<article><p>通常の記事本文です。</p></article>").hasAny());
	}

	@Test
	public void detectIgnoresPlainTextUnrelatedClassesAndWrongTags() {
		String html = "<p>bsky-thread や fm-site-head-info や custom-link-card の説明文</p>"
				+ "<div class=\"my-bsky-card\">unrelated</div>"
				+ "<div class=\"x-custom-link-card\">unrelated</div>"
				+ "<div class=\"fm-site-head-info\">wrong tag</div>";
		Detection detection = SocialAndLinkCardWebViewSupport.detect(html);
		assertFalse(detection.hasAny());
		assertFalse(detection.hasBluesky());
		assertFalse(detection.hasOgpLinkCard());
		assertFalse(detection.hasQiitaLinkCard());
	}

	@Test
	public void detectIdentifiesEachTargetIndependentlyAndCombined() {
		Detection bskyThread = SocialAndLinkCardWebViewSupport.detect(
				"<div class=\"bsky-thread\"><div class=\"bsky-post\">hello</div></div>");
		assertTrue(bskyThread.hasAny());
		assertTrue(bskyThread.hasBluesky());
		assertFalse(bskyThread.hasOgpLinkCard());
		assertFalse(bskyThread.hasQiitaLinkCard());

		// .bsky-reply-wrapper は .bsky-thread の兄弟要素として単独出現するため個別検出を保証する
		Detection bskyReplyOnly = SocialAndLinkCardWebViewSupport.detect(
				"<div class=\"foo bsky-reply-wrapper\"><div class=\"bsky-reply-item\">reply</div></div>");
		assertTrue(bskyReplyOnly.hasAny());
		assertTrue(bskyReplyOnly.hasBluesky());
		assertFalse(bskyReplyOnly.hasOgpLinkCard());
		assertFalse(bskyReplyOnly.hasQiitaLinkCard());

		Detection ogpOnly = SocialAndLinkCardWebViewSupport.detect(
				"<aside class=\"fm-site-head-info\"><a href=\"https://example.com\">card</a></aside>");
		assertTrue(ogpOnly.hasAny());
		assertFalse(ogpOnly.hasBluesky());
		assertTrue(ogpOnly.hasOgpLinkCard());
		assertFalse(ogpOnly.hasQiitaLinkCard());

		Detection qiitaOnly = SocialAndLinkCardWebViewSupport.detect(
				"<div class=\"custom-link-card\"><a href=\"https://example.com\"><div><div>title</div><span>example.com</span></div></a></div>");
		assertTrue(qiitaOnly.hasAny());
		assertFalse(qiitaOnly.hasBluesky());
		assertFalse(qiitaOnly.hasOgpLinkCard());
		assertTrue(qiitaOnly.hasQiitaLinkCard());

		Detection combined = SocialAndLinkCardWebViewSupport.detect(
				"<div class=\"bsky-thread\"></div>"
						+ "<aside class=\"fm-site-head-info\"></aside>"
						+ "<div class=\"custom-link-card\"></div>");
		assertTrue(combined.hasAny());
		assertTrue(combined.hasBluesky());
		assertTrue(combined.hasOgpLinkCard());
		assertTrue(combined.hasQiitaLinkCard());
	}

	@Test
	public void getCssReturnsOnlyDetectedSectionsAndEmptyForNone() {
		assertEquals("", SocialAndLinkCardWebViewSupport.getCss(null, false));
		assertEquals("", SocialAndLinkCardWebViewSupport.getCss(Detection.empty(), true));

		Detection bskyOnly = SocialAndLinkCardWebViewSupport.detect("<div class=\"bsky-thread\"></div>");
		String bskyCss = SocialAndLinkCardWebViewSupport.getCss(bskyOnly, false);
		assertTrue(bskyCss.contains(".bsky-thread:not(#fm-s)"));
		assertFalse(bskyCss.contains("fm-site-head-info"));
		assertFalse(bskyCss.contains("custom-link-card"));

		Detection ogpOnly = SocialAndLinkCardWebViewSupport.detect("<aside class=\"fm-site-head-info\"></aside>");
		String ogpCss = SocialAndLinkCardWebViewSupport.getCss(ogpOnly, false);
		assertTrue(ogpCss.contains("aside.fm-site-head-info:not(#fm-s)"));
		assertFalse(ogpCss.contains(".bsky-"));
		assertFalse(ogpCss.contains("custom-link-card"));

		Detection qiitaOnly = SocialAndLinkCardWebViewSupport.detect("<div class=\"custom-link-card\"></div>");
		String qiitaCss = SocialAndLinkCardWebViewSupport.getCss(qiitaOnly, false);
		assertTrue(qiitaCss.contains(".custom-link-card:not(#fm-s)"));
		assertFalse(qiitaCss.contains(".bsky-"));
		assertFalse(qiitaCss.contains("fm-site-head-info"));
	}

	@Test
	public void allSelectorsAreStrictlyScopedWithNotFmS() {
		Detection all = detectAll();
		for (boolean isDarkMode : new boolean[] { false, true }) {
			ParsedCss parsed = parseCss(SocialAndLinkCardWebViewSupport.getCss(all, isDarkMode));
			assertFalse("セレクタが 1 件以上解析されること", parsed.allSelectors.isEmpty());

			for (String selector : parsed.allSelectors) {
				boolean allowed = selector.startsWith(".bsky-")
						|| selector.startsWith("aside.fm-site-head-info")
						|| selector.startsWith(".custom-link-card");
				assertTrue("許可プレフィックスで始まること: " + selector, allowed);
				assertTrue("ID 詳細度確保のため :not(#fm-s) を含むこと: " + selector,
						selector.contains(":not(#fm-s)"));
			}
		}
	}

	@Test
	public void blueskyCssProtectsImagesSvgEmptyElementsAndRuleOrder() {
		assertArticleImageCssHasNoIdSelector();

		Detection bsky = SocialAndLinkCardWebViewSupport.detect("<div class=\"bsky-thread\"></div>");
		ParsedCss parsed = parseCss(SocialAndLinkCardWebViewSupport.getCss(bsky, false));
		Map<String, String> rules = parsed.topLevelRules;
		Map<String, Integer> pos = parsed.topLevelPositions;

		// マージンリセットがマージン付きルールより先に定義されていること
		assertTrue("thread リセットが embed より先であること",
				pos.get(".bsky-thread:not(#fm-s) *") < pos.get(".bsky-embed:not(#fm-s)"));
		assertTrue("thread リセットが quote-card より先であること",
				pos.get(".bsky-thread:not(#fm-s) *") < pos.get(".bsky-quote-card:not(#fm-s)"));
		assertTrue("reply リセットが reply-wrapper より先であること",
				pos.get(".bsky-reply-wrapper:not(#fm-s) *") < pos.get(".bsky-reply-wrapper:not(#fm-s)"));

		// 画像 5 種と SVG 1 種の寸法・object-fit・margin 保護
		assertHasDecls(rules, ".bsky-post__avatar-img:not(#fm-s)",
				"width: 48px !important;", "height: 48px !important;",
				"min-width: 48px !important;", "max-width: 48px !important;",
				"object-fit: cover !important;", "margin: 0 !important;");
		assertHasDecls(rules, ".bsky-reply-item__avatar-img:not(#fm-s)",
				"width: 36px !important;", "height: 36px !important;",
				"min-width: 36px !important;", "max-width: 36px !important;",
				"object-fit: cover !important;", "margin: 0 !important;");
		assertHasDecls(rules, ".bsky-quote__avatar-img:not(#fm-s)",
				"width: 20px !important;", "height: 20px !important;",
				"min-width: 20px !important;", "max-width: 20px !important;",
				"object-fit: cover !important;", "margin: 0 !important;");
		assertHasDecls(rules, ".bsky-embed-card__thumb:not(#fm-s)",
				"width: 100% !important;", "max-width: 100% !important;",
				"min-width: 0 !important;", "height: auto !important;",
				"object-fit: cover !important;", "margin: 0 !important;");
		assertHasDecls(rules, ".bsky-embed-gallery__img:not(#fm-s)",
				"width: 100% !important;", "max-width: 100% !important;",
				"height: 100% !important;", "object-fit: cover !important;",
				"margin: 0 !important;");
		assertHasDecls(rules, ".bsky-embed-gallery__item:not(#fm-s) > a",
				"display: block;", "width: 100%;", "height: 100%;");
		assertHasDecls(rules, ".bsky-svg-icon:not(#fm-s)",
				"width: 18px !important;", "height: 18px !important;",
				"min-width: 18px !important;", "max-width: 18px !important;");

		// 空要素（プレースホルダー・スレッド線・SVG 子要素）の表示保護
		assertHasDecls(rules, ".bsky-post__avatar-placeholder:not(#fm-s)",
				"display: block !important;", "width: 48px !important;", "height: 48px !important;");
		assertHasDecls(rules, ".bsky-reply-item__avatar-placeholder:not(#fm-s)",
				"display: block !important;", "width: 36px !important;", "height: 36px !important;");
		assertHasDecls(rules, ".bsky-reply-item__thread-line:not(#fm-s)",
				"display: block !important;", "width: 2px;", "min-height: 8px;");
		assertHasDecls(rules, ".bsky-svg-icon:not(#fm-s) :empty",
				"display: initial !important;");

		// 狭幅向けレスポンシブ指定
		Map<String, String> mobileRules = parsed.mediaRules.get(MEDIA_MOBILE);
		assertNotNull("Bluesky の @media (max-width: 600px) が存在すること", mobileRules);
		assertHasDecls(mobileRules, ".bsky-thread:not(#fm-s)", "padding: 12px;");
	}

	@Test
	public void ogpLinkCardCssContainsDesktopMobileAndImageProtectionRules() {
		assertArticleImageCssHasNoIdSelector();

		Detection ogp = SocialAndLinkCardWebViewSupport.detect("<aside class=\"fm-site-head-info\"></aside>");
		ParsedCss parsed = parseCss(SocialAndLinkCardWebViewSupport.getCss(ogp, false));
		Map<String, String> rules = parsed.topLevelRules;
		Map<String, Integer> pos = parsed.topLevelPositions;

		String p = "aside.fm-site-head-info:not(#fm-s)";
		assertTrue("マージンリセットが先頭にあること", pos.get(p + " *") < pos.get(p));
		assertHasDecls(rules, p, "display: block !important;", "text-align: left !important;");
		assertHasDecls(rules, p + " img.fm-site-head-info__favicon",
				"width: 16px !important;", "height: 16px !important;",
				"min-width: 16px !important;", "max-width: 16px !important;",
				"min-height: 16px !important;", "max-height: 16px !important;",
				"object-fit: contain !important;");
		assertHasDecls(rules, p + " img.fm-site-head-info__image",
				"width: 160px !important;", "height: 90px !important;",
				"min-width: 160px !important;", "max-width: 160px !important;",
				"min-height: 90px !important;", "max-height: 90px !important;",
				"object-fit: cover !important;", "margin: 0 !important;");

		Map<String, String> mobileRules = parsed.mediaRules.get(MEDIA_MOBILE);
		assertNotNull("OGP リンクカードの @media (max-width: 600px) が存在すること", mobileRules);
		assertEquals(3, mobileRules.size());
		assertHasDecls(mobileRules, p + " img.fm-site-head-info__image",
				"width: 100px !important;", "height: 70px !important;",
				"min-width: 100px !important;", "max-width: 100px !important;",
				"min-height: 70px !important;", "max-height: 70px !important;");
		assertHasDecls(mobileRules, p + " .fm-site-head-info__body", "padding: 8px 12px !important;");
		assertHasDecls(mobileRules, p + " .fm-site-head-info__title", "font-size: 13px !important;");
	}

	@Test
	public void qiitaLinkCardCssContainsDesktopMobileAndImageProtectionRules() {
		assertArticleImageCssHasNoIdSelector();

		Detection qiita = SocialAndLinkCardWebViewSupport.detect("<div class=\"custom-link-card\"></div>");
		ParsedCss parsed = parseCss(SocialAndLinkCardWebViewSupport.getCss(qiita, false));
		Map<String, String> rules = parsed.topLevelRules;
		Map<String, Integer> pos = parsed.topLevelPositions;

		String p = ".custom-link-card:not(#fm-s)";
		assertTrue("マージンリセットが先頭にあること", pos.get(p + " *") < pos.get(p));
		assertHasDecls(rules, p, "height: 112px;", "text-align: left;");
		assertHasDecls(rules, p + " a > div", "display: flex;", "flex-direction: column;", "min-width: 0;");
		assertHasDecls(rules, p + " a > div > div", "font-size: 15px;", "white-space: nowrap;", "text-overflow: ellipsis;");
		assertHasDecls(rules, p + " a > div > span", "font-size: 12px;", "white-space: nowrap;", "text-overflow: ellipsis;");
		assertHasDecls(rules, p + " a > img",
				"width: 224px !important;", "min-width: 224px !important;",
				"max-width: 224px !important;", "height: 100% !important;",
				"object-fit: cover !important;", "margin: 0 !important;");

		Map<String, String> mobileRules = parsed.mediaRules.get(MEDIA_MOBILE);
		assertNotNull("Qiita リンクカードの @media (max-width: 600px) が存在すること", mobileRules);
		assertEquals(4, mobileRules.size());
		assertHasDecls(mobileRules, p, "height: 90px;");
		assertHasDecls(mobileRules, p + " a > img",
				"width: 120px !important;", "min-width: 120px !important;",
				"max-width: 120px !important;", "height: 100% !important;");
		assertHasDecls(mobileRules, p + " a > div", "padding: 8px 12px;");
		assertHasDecls(mobileRules, p + " a > div > div", "font-size: 13px;");
	}

	@Test
	public void cssSwitchesColorsCleanlyForLightAndDarkThemes() {
		// Bluesky
		Detection bsky = SocialAndLinkCardWebViewSupport.detect("<div class=\"bsky-thread\"></div>");
		String bskyLight = SocialAndLinkCardWebViewSupport.getCss(bsky, false);
		String bskyDark = SocialAndLinkCardWebViewSupport.getCss(bsky, true);
		assertTrue(bskyLight.contains("#ffffff"));
		assertTrue(bskyLight.contains("#0f1419"));
		assertTrue(bskyLight.contains("#e1e8ed"));
		assertTrue(bskyLight.contains("#208bfe"));
		assertFalse(bskyDark.contains("#ffffff"));
		assertFalse(bskyDark.contains("#0f1419"));
		assertFalse(bskyDark.contains("#e1e8ed"));
		assertFalse(bskyDark.contains("#f8fafc"));
		assertTrue(bskyDark.contains("rgba(255, 255, 255, 0.05)"));
		assertTrue(bskyDark.contains("#e7e9ea"));
		assertTrue(bskyDark.contains("#3b9eff"));

		// OGP リンクカード
		Detection ogp = SocialAndLinkCardWebViewSupport.detect("<aside class=\"fm-site-head-info\"></aside>");
		String ogpLight = SocialAndLinkCardWebViewSupport.getCss(ogp, false);
		String ogpDark = SocialAndLinkCardWebViewSupport.getCss(ogp, true);
		assertTrue(ogpLight.contains("#fff"));
		assertTrue(ogpLight.contains("#333"));
		assertTrue(ogpLight.contains("#e1e4e8"));
		assertFalse(ogpDark.contains("#fff"));
		assertFalse(ogpDark.contains("#f9f9f9"));
		assertFalse(ogpDark.contains("#333"));
		assertFalse(ogpDark.contains("#e1e4e8"));
		assertTrue(ogpDark.contains("rgba(255, 255, 255, 0.05)"));
		assertTrue(ogpDark.contains("#e7e9ea"));
		assertTrue(ogpDark.contains("#b0bac4"));

		// Qiita リンクカード
		Detection qiita = SocialAndLinkCardWebViewSupport.detect("<div class=\"custom-link-card\"></div>");
		String qiitaLight = SocialAndLinkCardWebViewSupport.getCss(qiita, false);
		String qiitaDark = SocialAndLinkCardWebViewSupport.getCss(qiita, true);
		assertTrue(qiitaLight.contains("#fff"));
		assertTrue(qiitaLight.contains("#333"));
		assertTrue(qiitaLight.contains("#e1e4e8"));
		assertFalse(qiitaDark.contains("#fff"));
		assertFalse(qiitaDark.contains("#f9f9f9"));
		assertFalse(qiitaDark.contains("#333"));
		assertFalse(qiitaDark.contains("#e1e4e8"));
		assertTrue(qiitaDark.contains("rgba(255, 255, 255, 0.05)"));
		assertTrue(qiitaDark.contains("#e7e9ea"));
		assertTrue(qiitaDark.contains("#8b98a5"));
	}

	private static Detection detectAll() {
		return SocialAndLinkCardWebViewSupport.detect(
				"<div class=\"bsky-thread\"></div>"
						+ "<aside class=\"fm-site-head-info\"></aside>"
						+ "<div class=\"custom-link-card\"></div>");
	}

	private static void assertArticleImageCssHasNoIdSelector() {
		String imageCss = ArticleImageWebViewSupport.buildImageCss(8);
		assertTrue(imageCss.contains("img:not("));
		assertTrue(imageCss.contains("height: auto !important;"));
		assertFalse("ArticleImageWebViewSupport の img セレクタに ID セレクタが無い前提",
				imageCss.contains("#"));
	}

	/**
	 * 波括弧の深さを追跡して @media ネストを含む CSS をトップレベルと @media 配下へ分離解析する。
	 */
	private static ParsedCss parseCss(String css) {
		ParsedCss parsed = new ParsedCss();
		parseBlock(css, 0, css.length(), null, parsed, new int[] { 0 });
		return parsed;
	}

	private static void parseBlock(
			String css,
			int start,
			int end,
			String currentMedia,
			ParsedCss parsed,
			int[] order) {
		int i = start;
		while (i < end) {
			int openBrace = css.indexOf('{', i);
			if (openBrace < 0 || openBrace >= end) {
				break;
			}
			int closeBrace = findMatchingCloseBrace(css, openBrace, end);
			assertTrue("CSS の波括弧が正しく閉じられていること", closeBrace > openBrace);

			String header = css.substring(i, openBrace).trim();
			if (header.startsWith("@media")) {
				parsed.mediaRules.computeIfAbsent(header, key -> new LinkedHashMap<>());
				parseBlock(css, openBrace + 1, closeBrace, header, parsed, order);
			} else {
				String body = css.substring(openBrace + 1, closeBrace).trim();
				for (String rawSelector : header.split(",")) {
					String selector = rawSelector.trim();
					parsed.allSelectors.add(selector);
					if (currentMedia == null) {
						parsed.topLevelRules.put(selector, body);
						parsed.topLevelPositions.put(selector, order[0]++);
					} else {
						parsed.mediaRules.get(currentMedia).put(selector, body);
					}
				}
			}
			i = closeBrace + 1;
		}
	}

	private static int findMatchingCloseBrace(String css, int openBrace, int end) {
		int depth = 0;
		for (int i = openBrace; i < end; i++) {
			char c = css.charAt(i);
			if (c == '{') {
				depth++;
			} else if (c == '}') {
				depth--;
				if (depth == 0) {
					return i;
				}
			}
		}
		return -1;
	}

	private static void assertHasDecls(Map<String, String> rules, String selector, String... decls) {
		String body = rules.get(selector);
		assertNotNull("セレクタが存在すること: " + selector, body);
		for (String decl : decls) {
			assertTrue(selector + " に宣言が含まれること: " + decl + " (実際: " + body + ")",
					body.contains(decl));
		}
	}
}
