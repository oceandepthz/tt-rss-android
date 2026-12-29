package org.fox.ttrss;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.ArticleImageWebViewSupport;
import org.fox.ttrss.util.TweetEmbedWebViewSupport;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * TweetEmbedWebViewSupport の単体テスト。
 */
public class TweetEmbedWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");
	private static final Pattern IMPORTANT_BG_OR_COLOR_PATTERN = Pattern.compile(
			"(?:^|;)\\s*(?:background(?:-color)?|color)\\s*:[^;]*!important");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		assertFalse(TweetEmbedWebViewSupport.hasTweetEmbed(null));
		assertFalse(TweetEmbedWebViewSupport.hasTweetEmbed(""));
		assertFalse(TweetEmbedWebViewSupport.hasTweetEmbed(
				"<article class=\"entry\"><p>通常の記事本文です。</p></article>"));
	}

	@Test
	public void plainTextAndUnrelatedElementsAreNotFalsePositive() {
		String textHtml = "<p>解説: fm-tweet-embed や twitter-tweet クラスについて説明します。</p>";
		assertFalse(TweetEmbedWebViewSupport.hasTweetEmbed(textHtml));

		String divTwitterTweet = "<div class=\"twitter-tweet\"><p>blockquote ではない要素</p></div>";
		assertFalse(TweetEmbedWebViewSupport.hasTweetEmbed(divTwitterTweet));

		String orphanChild = "<div class=\"fm-tweet-embed__text\">親カードなしの本文要素</div>";
		assertFalse(TweetEmbedWebViewSupport.hasTweetEmbed(orphanChild));

		String unexpandedVideo = "<blockquote class=\"twitter-video\">"
				+ "<a href=\"https://example.test/user/status/1\">動画リンク</a>"
				+ "</blockquote>";
		assertFalse(TweetEmbedWebViewSupport.hasTweetEmbed(unexpandedVideo));
	}

	@Test
	public void expandedAndUnexpandedTweetEmbedsAreDetected() {
		String expandedTweet = "<blockquote class=\"twitter-tweet\">"
				+ "<div class=\"fm-tweet-embed\">"
				+ "<div class=\"fm-tweet-embed__text\">本文</div>"
				+ "</div></blockquote>";
		assertTrue(TweetEmbedWebViewSupport.hasTweetEmbed(expandedTweet));

		String expandedVideo = "<blockquote class=\"twitter-video\">"
				+ "<div class=\"fm-tweet-embed\">"
				+ "<div class=\"fm-tweet-embed__media\"><video controls></video></div>"
				+ "</div></blockquote>";
		assertTrue(TweetEmbedWebViewSupport.hasTweetEmbed(expandedVideo));

		String standalone = "<div class=\"fm-tweet-embed\">"
				+ "<p class=\"fm-tweet-embed__fallback-text\">フォールバック本文</p>"
				+ "</div>";
		assertTrue(TweetEmbedWebViewSupport.hasTweetEmbed(standalone));

		String unexpandedTweet = "<blockquote class=\"twitter-tweet\">"
				+ "<p>未展開ツイート本文 <img src=\"https://example.test/emoji/1f600.svg\" alt=\"\"></p>"
				+ "<a href=\"https://example.test/user/status/2\">Dec 29, 2026</a>"
				+ "</blockquote>";
		assertTrue(TweetEmbedWebViewSupport.hasTweetEmbed(unexpandedTweet));
	}

	@Test
	public void cssContainsRequiredRulesOrderingAndStrictScoping() {
		String unexpanded = "blockquote.twitter-tweet:not(:has(> .fm-tweet-embed)):not(#fm-s)";
		String p = ".fm-tweet-embed:not(#fm-s)";

		for (boolean isDark : new boolean[] {false, true}) {
			String css = TweetEmbedWebViewSupport.getTweetEmbedCss(isDark);
			Map<String, String> rules = new LinkedHashMap<>();
			Map<String, Integer> positions = new LinkedHashMap<>();

			Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
			int idx = 0;
			while (matcher.find()) {
				String body = matcher.group(2).trim();
				for (String rawSelector : matcher.group(1).split(",")) {
					String selector = rawSelector.trim();
					assertTrue("全セレクタが対象ルートにスコープされていること: " + selector,
							selector.startsWith(".fm-tweet-embed")
									|| selector.startsWith("blockquote.twitter-tweet")
									|| selector.startsWith("blockquote.twitter-video"));
					rules.put(selector, body);
					positions.putIfAbsent(selector, idx);
				}
				idx++;
			}

			// 未展開 blockquote.twitter-tweet 3 ルール
			assertHasDecls(rules, unexpanded, "border-radius: 8px !important;", "padding: 12px 14px !important;",
					"text-align: left;", "box-sizing: border-box;");
			assertHasDecls(rules, unexpanded + " p", "font-size: 1.15em;", "margin: 6px 0 !important;");
			assertHasDecls(rules, unexpanded + " img[src$=\".svg\"]",
					"width: 16px !important;", "max-width: 16px !important;",
					"min-width: 16px !important;", "height: 16px !important;",
					"display: inline-block !important;", "margin: 0 !important;");

			// 展開済み blockquote の既定装飾中和
			for (String expandedBq : new String[] {
					"blockquote.twitter-tweet:has(> .fm-tweet-embed):not(#fm-s)",
					"blockquote.twitter-video:has(> .fm-tweet-embed):not(#fm-s)"}) {
				assertHasDecls(rules, expandedBq,
						"margin: 0 !important;", "padding: 0 !important;",
						"border: 0 !important;", "border-radius: 0 !important;",
						"background: transparent !important;", "box-shadow: none !important;",
						"font-style: normal !important;");
			}

			// カード本体および配下ルール
			assertHasDecls(rules, p + " *", "margin-top: 0;");
			assertHasDecls(rules, p, "border-radius: 16px;", "padding: 12px 16px;",
					"margin: 8px 0;", "line-height: 1.5;", "text-align: left;", "box-sizing: border-box;");
			assertHasDecls(rules, p + " .fm-tweet-embed__header", "display: flex;", "align-items: center;");
			assertHasDecls(rules, p + " .fm-tweet-embed__avatar",
					"width: 44px !important;", "height: 44px !important;",
					"max-width: 44px !important;", "min-width: 44px !important;",
					"border-radius: 50%;", "object-fit: cover;", "flex-shrink: 0;");
			assertHasDecls(rules, p + " .fm-tweet-embed__names", "flex: 1;", "min-width: 0;");
			assertHasDecls(rules, p + " .fm-tweet-embed__fullname", "font-weight: 700;", "text-decoration: none;");
			assertHasDecls(rules, p + " .fm-tweet-embed__fullname:hover", "text-decoration: underline;");
			assertHasDecls(rules, p + " .fm-tweet-embed__username", "text-decoration: none;");
			assertHasDecls(rules, p + " .fm-tweet-embed__username:hover", "text-decoration: underline;");
			assertHasDecls(rules, p + " .fm-tweet-embed__date", "margin-left: auto;", "white-space: nowrap;");
			assertHasDecls(rules, p + " .fm-tweet-embed__date:hover", "text-decoration: underline;");
			assertHasDecls(rules, p + " .fm-tweet-embed__text", "white-space: pre-wrap;", "overflow-wrap: break-word;");
			assertHasDecls(rules, p + " .fm-tweet-embed__text img.emoji",
					"display: inline-block !important;", "width: 1.2em !important;",
					"max-width: 1.2em !important;", "height: 1.2em !important;");
			assertHasDecls(rules, p + " .fm-tweet-embed__fallback-text",
					"margin: 0 0 8px 0;", "font-family: inherit;", "font-size: inherit;", "line-height: inherit;");
			assertHasDecls(rules, p + " .fm-tweet-embed__media", "margin: 4px 0;");
			assertHasDecls(rules, p + " .fm-tweet-embed__media--grid",
					"display: grid;", "grid-template-columns: repeat(2, minmax(0, 1fr));", "gap: 4px;");
			assertHasDecls(rules, p + " .fm-tweet-embed__media video",
					"max-width: 100%;", "height: auto;", "border-radius: 12px;");
			assertHasDecls(rules, p + " .fm-tweet-embed__media-img",
					"max-width: 100% !important;", "height: auto !important;",
					"border-radius: 12px;", "margin: 0 !important;");
			assertHasDecls(rules, p + " .fm-tweet-embed__media--grid .fm-tweet-embed__media-img",
					"width: 100% !important;", "max-width: 100% !important;",
					"height: auto !important;", "border-radius: 0;", "margin: 0 !important;");

			// リンクカード新旧クラス両対応
			assertHasDecls(rules, p + " .fm-tweet-embed__card", "border-radius: 12px;", "overflow: hidden;", "margin: 2px 0;");
			for (String sel : new String[] {p + " .fm-tweet-embed__card-link", p + " a.card-container"}) {
				assertHasDecls(rules, sel, "display: flex;", "align-items: stretch;", "text-decoration: none;");
			}
			for (String sel : new String[] {p + " .fm-tweet-embed__card-link:hover", p + " a.card-container:hover"}) {
				assertHasDecls(rules, sel, "text-decoration: none;");
			}
			for (String sel : new String[] {p + " .fm-tweet-embed__card-image", p + " .card-image-container"}) {
				assertHasDecls(rules, sel, "width: 35%;", "min-width: 110px;", "flex-shrink: 0;");
			}
			for (String sel : new String[] {p + " .fm-tweet-embed__card-img", p + " .card-image-container img"}) {
				assertHasDecls(rules, sel, "width: 100% !important;", "max-width: 100% !important;",
						"min-width: 0 !important;", "height: 100% !important;", "object-fit: cover;");
			}
			for (String sel : new String[] {p + " .fm-tweet-embed__card-content", p + " .card-content-container"}) {
				assertHasDecls(rules, sel, "padding: 8px 12px;", "flex: 1;", "min-width: 0;", "overflow-wrap: anywhere;");
			}
			for (String sel : new String[] {p + " .fm-tweet-embed__card-title", p + " .card-title"}) {
				assertHasDecls(rules, sel, "font-weight: 700;", "margin: 0;", "text-align: left;");
			}
			for (String sel : new String[] {p + " .fm-tweet-embed__card-description", p + " .card-description"}) {
				assertHasDecls(rules, sel, "margin: 2px 0 0;", "font-family: inherit;");
			}
			for (String sel : new String[] {p + " .fm-tweet-embed__card-destination", p + " .card-destination"}) {
				assertHasDecls(rules, sel, "display: block;", "margin-top: 4px;");
			}

			// 既保存記事互換: カード本体の background / color に !important が付いていないこと
			assertFalse("カード本体の background / color に !important を付けないこと: " + rules.get(p),
					IMPORTANT_BG_OR_COLOR_PATTERN.matcher(rules.get(p)).find());

			// 出現順序: マージンリセットがマージン付きルールより前であること
			int resetPos = positions.get(p + " *");
			for (String laterSel : new String[] {
					p + " .fm-tweet-embed__media",
					p + " .fm-tweet-embed__card",
					p + " .fm-tweet-embed__card-description",
					p + " .card-description",
					p + " .fm-tweet-embed__card-destination",
					p + " .card-destination"}) {
				assertTrue("マージンリセットより後に定義すること: " + laterSel, positions.get(laterSel) > resetPos);
			}

			// 出現順序: グリッド画像ルールが単一画像ルールより後であること
			assertTrue("グリッド画像ルールは単一画像ルールより後に定義すること",
					positions.get(p + " .fm-tweet-embed__media--grid .fm-tweet-embed__media-img")
							> positions.get(p + " .fm-tweet-embed__media-img"));
		}
	}

	@Test
	public void preWrapAppliedOnlyToNitterTextAndNotFallbackText() {
		String p = ".fm-tweet-embed:not(#fm-s)";
		Map<String, String> rules = parseRules(TweetEmbedWebViewSupport.getTweetEmbedCss(false));

		String textBody = rules.get(p + " .fm-tweet-embed__text");
		assertNotNull(textBody);
		assertTrue(textBody.contains("white-space: pre-wrap;"));

		String fallbackBody = rules.get(p + " .fm-tweet-embed__fallback-text");
		assertNotNull(fallbackBody);
		assertFalse("フォールバック本文に pre-wrap を付与しないこと", fallbackBody.contains("pre-wrap"));
	}

	@Test
	public void imageRulesOutrankArticleImageWebViewSupport() {
		String imageCss = ArticleImageWebViewSupport.buildImageCss(8);
		assertTrue(imageCss.contains("img:not("));
		assertTrue(imageCss.contains("height: auto !important;"));
		assertFalse("ArticleImageWebViewSupport の img セレクタに ID セレクタが無い前提",
				imageCss.contains("#"));

		Map<String, String> rules = parseRules(TweetEmbedWebViewSupport.getTweetEmbedCss(false));
		String p = ".fm-tweet-embed:not(#fm-s)";
		String unexpanded = "blockquote.twitter-tweet:not(:has(> .fm-tweet-embed)):not(#fm-s)";

		String[] imageSelectors = new String[] {
				p + " .fm-tweet-embed__avatar",
				p + " .fm-tweet-embed__text img.emoji",
				p + " .fm-tweet-embed__card-img",
				p + " .card-image-container img",
				unexpanded + " img[src$=\".svg\"]",
				p + " .fm-tweet-embed__media-img",
				p + " .fm-tweet-embed__media--grid .fm-tweet-embed__media-img"
		};
		for (String selector : imageSelectors) {
			assertTrue("ID 詳細度確保のため :not(#fm-s) を含むこと: " + selector,
					selector.contains(":not(#fm-s)"));
			assertNotNull("ルールが存在すること: " + selector, rules.get(selector));
		}

		assertHasDecls(rules, p + " .fm-tweet-embed__avatar",
				"width: 44px !important;", "height: 44px !important;",
				"max-width: 44px !important;", "min-width: 44px !important;");
		assertHasDecls(rules, p + " .fm-tweet-embed__text img.emoji",
				"width: 1.2em !important;", "max-width: 1.2em !important;", "height: 1.2em !important;");
		assertHasDecls(rules, p + " .fm-tweet-embed__card-img",
				"width: 100% !important;", "max-width: 100% !important;", "height: 100% !important;");
		assertHasDecls(rules, p + " .card-image-container img",
				"width: 100% !important;", "max-width: 100% !important;", "height: 100% !important;");
		assertHasDecls(rules, unexpanded + " img[src$=\".svg\"]",
				"width: 16px !important;", "max-width: 16px !important;", "height: 16px !important;");
	}

	@Test
	public void cssSwitchesColorsForLightAndDarkThemes() {
		String lightCss = TweetEmbedWebViewSupport.getTweetEmbedCss(false);
		String darkCss = TweetEmbedWebViewSupport.getTweetEmbedCss(true);

		assertTrue(lightCss.contains("#ffffff"));
		assertTrue(lightCss.contains("#0f1419"));
		assertTrue(lightCss.contains("#cfd9de"));
		assertTrue(lightCss.contains("#e1e8ed"));
		assertTrue(lightCss.contains("#657786"));

		assertFalse("ダークモード時にライト専用色 #ffffff を含まないこと", darkCss.contains("#ffffff"));
		assertFalse("ダークモード時にライト専用色 #0f1419 を含まないこと", darkCss.contains("#0f1419"));
		assertFalse("ダークモード時にライト専用色 #cfd9de を含まないこと", darkCss.contains("#cfd9de"));
		assertFalse("ダークモード時にライト専用色 #e1e8ed を含まないこと", darkCss.contains("#e1e8ed"));

		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.05)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.18)"));
		assertTrue(darkCss.contains("#e7e9ea"));
		assertTrue(darkCss.contains("#8b98a5"));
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

	private static void assertHasDecls(Map<String, String> rules, String selector, String... decls) {
		String body = rules.get(selector);
		assertNotNull("セレクタが存在すること: " + selector, body);
		for (String decl : decls) {
			assertTrue(selector + " に宣言が含まれること: " + decl + " (実際: " + body + ")",
					body.contains(decl));
		}
	}
}
