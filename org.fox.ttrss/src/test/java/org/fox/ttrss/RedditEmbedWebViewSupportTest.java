package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.RedditEmbedWebViewSupport;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RedditEmbedWebViewSupport の単体テスト。
 */
public class RedditEmbedWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		RedditEmbedWebViewSupport.Result nullResult = RedditEmbedWebViewSupport.process(null);
		assertFalse(nullResult.hasRedditEmbed());
		assertEquals("", nullResult.getHtml());

		RedditEmbedWebViewSupport.Result emptyResult = RedditEmbedWebViewSupport.process("");
		assertFalse(emptyResult.hasRedditEmbed());
		assertEquals("", emptyResult.getHtml());

		String plainHtml = "<article class=\"entry\"><p>通常の記事本文です。</p></article>";
		RedditEmbedWebViewSupport.Result plainResult = RedditEmbedWebViewSupport.process(plainHtml);
		assertFalse(plainResult.hasRedditEmbed());
		assertSame(plainHtml, plainResult.getHtml());
	}

	@Test
	public void plainTextMentioningKeywordsIsNotFalsePositive() {
		String textHtml = "<p>Reddit の fm-reddit-embed や reddit-embed-bq クラスについての解説です。</p>";
		RedditEmbedWebViewSupport.Result result = RedditEmbedWebViewSupport.process(textHtml);

		assertFalse(result.hasRedditEmbed());
		assertSame(textHtml, result.getHtml());
	}

	@Test
	public void convertedRedditEmbedCardsAreDetectedWithoutModification() {
		String normalCard = "<div class=\"fm-reddit-embed\" data-fm-reddit-type=\"gallery\">"
				+ "<div class=\"fm-reddit-header\">"
				+ "<img class=\"fm-reddit-icon\" src=\"https://styles.redditmedia.com/icon.png\" alt=\"\">"
				+ "<div class=\"fm-reddit-meta\">"
				+ "<div class=\"fm-reddit-sub-row\"><a class=\"fm-reddit-sub\" href=\"https://www.reddit.com/r/skyrim/\">r/skyrim</a></div>"
				+ "</div>"
				+ "<a class=\"fm-reddit-brand\" href=\"https://www.reddit.com/r/skyrim/comments/1abcde/title/\">Reddit</a>"
				+ "</div>"
				+ "<div class=\"fm-reddit-media fm-reddit-media--gallery\">"
				+ "<a class=\"fm-reddit-img-link\" href=\"https://www.reddit.com/r/skyrim/comments/1abcde/title/\">"
				+ "<img class=\"fm-reddit-img\" src=\"https://preview.redd.it/1.jpg\" alt=\"\"></a>"
				+ "</div>"
				+ "</div>";
		RedditEmbedWebViewSupport.Result normalResult = RedditEmbedWebViewSupport.process(normalCard);
		assertTrue(normalResult.hasRedditEmbed());
		assertSame(normalCard, normalResult.getHtml());

		String fallbackCard = "<div class=\"fm-reddit-embed fm-reddit-embed--fallback\" data-fm-reddit-type=\"fallback\">"
				+ "<div class=\"fm-reddit-title\"><a href=\"https://www.reddit.com/r/skyrim/comments/1abcde/\">Title</a></div>"
				+ "</div>";
		RedditEmbedWebViewSupport.Result fallbackResult = RedditEmbedWebViewSupport.process(fallbackCard);
		assertTrue(fallbackResult.hasRedditEmbed());
		assertSame(fallbackCard, fallbackResult.getHtml());
	}

	@Test
	public void legacyBlockquotePostIsConvertedAndRemovesAdjacentWidgetsScript() {
		String html = "<div style=\"width:100%;max-width:640px\">"
				+ "<blockquote class=\"reddit-embed-bq\" style=\"height:316px\" data-embed-height=\"316\"><br>"
				+ "<a href=\"https://old.reddit.com/r/skyrim/comments/1xobsvl/tes_6/?utm_source=share\">I'm scared &lt;script&gt;alert(1)&lt;/script&gt;</a><br> by<br>"
				+ "<a href=\"https://www.reddit.com/user/kingvince1512/\">u/kingvince1512</a> in<br>"
				+ "<a href=\"https://www.reddit.com/r/skyrim/\">skyrim</a><br>"
				+ "</blockquote><p class=\"preface\"></p>\n"
				+ "<script async=\"\" src=\"https://embed.reddit.com/widgets.js?v=1\" charset=\"UTF-8\"></script>"
				+ "<script src=\"https://example.com/other.js\"></script>"
				+ "</div>";

		RedditEmbedWebViewSupport.Result result = RedditEmbedWebViewSupport.process(html);
		assertTrue(result.hasRedditEmbed());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		assertTrue(doc.select("blockquote").isEmpty());
		assertNull(doc.selectFirst("script[src*=embed.reddit.com/widgets.js]"));
		assertNotNull("無関係な script は保持されること", doc.selectFirst("script[src='https://example.com/other.js']"));

		Element card = doc.selectFirst("div.fm-reddit-embed.fm-reddit-embed--fallback");
		assertNotNull(card);
		assertEquals("fallback", card.attr("data-fm-reddit-type"));

		Element subLink = card.selectFirst(".fm-reddit-sub");
		assertNotNull(subLink);
		assertEquals("r/skyrim", subLink.text());
		assertEquals("https://www.reddit.com/r/skyrim/", subLink.attr("href"));
		assertEquals("_blank", subLink.attr("target"));
		assertEquals("noopener noreferrer", subLink.attr("rel"));

		assertNull(card.selectFirst(".fm-reddit-badge--comment"));

		Element authorLink = card.selectFirst(".fm-reddit-author");
		assertNotNull(authorLink);
		assertEquals("u/kingvince1512", authorLink.text());
		assertEquals("https://www.reddit.com/user/kingvince1512/", authorLink.attr("href"));
		assertEquals("_blank", authorLink.attr("target"));
		assertEquals("noopener noreferrer", authorLink.attr("rel"));

		Element brandLink = card.selectFirst(".fm-reddit-brand");
		assertNotNull(brandLink);
		assertEquals("Reddit", brandLink.text());
		assertEquals("https://www.reddit.com/r/skyrim/comments/1xobsvl/tes_6/", brandLink.attr("href"));
		assertEquals("_blank", brandLink.attr("target"));
		assertEquals("noopener noreferrer", brandLink.attr("rel"));

		Element titleLink = card.selectFirst(".fm-reddit-title a");
		assertNotNull(titleLink);
		assertEquals("I'm scared <script>alert(1)</script>", titleLink.text());
		assertEquals("https://www.reddit.com/r/skyrim/comments/1xobsvl/tes_6/", titleLink.attr("href"));
		assertEquals(0, card.select("script").size());

		Element ctaLink = card.selectFirst(".fm-reddit-footer a.fm-reddit-cta");
		assertNotNull(ctaLink);
		assertEquals("View on Reddit", ctaLink.text());
		assertEquals("https://www.reddit.com/r/skyrim/comments/1xobsvl/tes_6/", ctaLink.attr("href"));
		assertEquals("_blank", ctaLink.attr("target"));
		assertEquals("noopener noreferrer", ctaLink.attr("rel"));

		// 冪等性検証: 2 回目の実行で変更されないこと
		RedditEmbedWebViewSupport.Result secondResult = RedditEmbedWebViewSupport.process(result.getHtml());
		assertTrue(secondResult.hasRedditEmbed());
		assertSame(result.getHtml(), secondResult.getHtml());
	}

	@Test
	public void legacyCardEmbedSluglessUserScopeAndCommentVariantsAreConverted() {
		String html = "<blockquote class=\"reddit-card\">"
				+ "<a href=\"https://m.reddit.com/user/kingvince1512/comments/1abcde\">User Post</a>"
				+ "</blockquote>"
				+ "<blockquote class=\"reddit-embed\">"
				+ "<a href=\"https://www.reddit.com/r/skyrim/comments/1ydrp4k/comment/19tpc7psouudf/\">Comment Short</a>"
				+ "</blockquote>"
				+ "<blockquote class=\"reddit-embed-bq\">"
				+ "<a href=\"https://www.reddit.com/r/skyrim/comments/1ydrp4k/my_slug/19tpc7psouudf/\">Comment Slug</a>"
				+ "</blockquote>";

		RedditEmbedWebViewSupport.Result result = RedditEmbedWebViewSupport.process(html);
		assertTrue(result.hasRedditEmbed());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		assertEquals(3, doc.select("div.fm-reddit-embed.fm-reddit-embed--fallback").size());
		assertEquals(0, doc.select("blockquote").size());

		Element userCard = doc.select("div.fm-reddit-embed").get(0);
		assertEquals("u/kingvince1512", userCard.selectFirst(".fm-reddit-sub").text());
		assertEquals("https://www.reddit.com/user/kingvince1512/", userCard.selectFirst(".fm-reddit-sub").attr("href"));
		assertEquals("https://www.reddit.com/user/kingvince1512/comments/1abcde/", userCard.selectFirst(".fm-reddit-title a").attr("href"));
		assertNull(userCard.selectFirst(".fm-reddit-badge--comment"));

		Element commentShortCard = doc.select("div.fm-reddit-embed").get(1);
		assertEquals("Comment", commentShortCard.selectFirst(".fm-reddit-badge.fm-reddit-badge--comment").text());
		assertEquals("https://www.reddit.com/r/skyrim/comments/1ydrp4k/comment/19tpc7psouudf/",
				commentShortCard.selectFirst(".fm-reddit-title a").attr("href"));

		Element commentSlugCard = doc.select("div.fm-reddit-embed").get(2);
		assertEquals("Comment", commentSlugCard.selectFirst(".fm-reddit-badge.fm-reddit-badge--comment").text());
		assertEquals("https://www.reddit.com/r/skyrim/comments/1ydrp4k/my_slug/19tpc7psouudf/",
				commentSlugCard.selectFirst(".fm-reddit-title a").attr("href"));
	}

	@Test
	public void regularBlockquoteAndInvalidRedditUrlsAreNotConverted() {
		String[] invalidHrefs = new String[] {
				"https://example.com/not-reddit",
				"https://evil.reddit.com.example.com/r/skyrim/comments/1xobsvl/",
				"javascript:alert(1)",
				"https://www.reddit.com/r/skyrim/comments/1xobsvl/../../etc/passwd",
				"https://www.reddit.com/r/skyrim/comments/1xobsvl/foo\\bar/",
				"https://www.reddit.com/r/skyrim/comments/1xobsvl/bad\nname/",
				"https://user:pass@www.reddit.com/r/skyrim/comments/1xobsvl/",
				"https://www.reddit.com:8443/r/skyrim/comments/1xobsvl/",
				"https://www.reddit.com/r/skyrim/",
				"https://www.reddit.com/r/../comments/1xobsvl/",
				"https://www.reddit.com/r/./comments/1xobsvl/",
		};

		for (String badHref : invalidHrefs) {
			String html = "<blockquote class=\"reddit-embed-bq\"><a href=\"" + badHref + "\">Bad</a></blockquote>";
			RedditEmbedWebViewSupport.Result result = RedditEmbedWebViewSupport.process(html);
			assertFalse("不正 URL は変換されないこと: " + badHref, result.hasRedditEmbed());
			assertSame(html, result.getHtml());
		}

		String regularQuote = "<blockquote class=\"regular-quote\"><a href=\"https://www.reddit.com/r/skyrim/comments/1xobsvl/tes_6/\">Quote</a></blockquote>";
		RedditEmbedWebViewSupport.Result regularResult = RedditEmbedWebViewSupport.process(regularQuote);
		assertFalse(regularResult.hasRedditEmbed());
		assertSame(regularQuote, regularResult.getHtml());
	}

	@Test
	public void codeBlockNewlinesAndIndentationArePreservedWhenConvertingLegacyBlockquote() {
		String codeText = "class Foo {\n    void bar() {\n        System.out.println(\"hi\");\n    }\n}";
		String html = "<pre><code class=\"language-java\">" + codeText + "</code></pre>"
				+ "<blockquote class=\"reddit-embed-bq\">"
				+ "<a href=\"https://www.reddit.com/r/java/comments/1abcde/test/\">Java Post</a>"
				+ "</blockquote>";

		RedditEmbedWebViewSupport.Result result = RedditEmbedWebViewSupport.process(html);
		assertTrue(result.hasRedditEmbed());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		Element code = doc.selectFirst("pre > code.language-java");
		assertNotNull(code);
		assertEquals(codeText, code.wholeText());
	}

	@Test
	public void cssContainsRequiredLayoutRulesAndStrictScoping() {
		String lightCss = RedditEmbedWebViewSupport.getRedditEmbedCss(false);
		String darkCss = RedditEmbedWebViewSupport.getRedditEmbedCss(true);

		for (String css : new String[] {lightCss, darkCss}) {
			assertTrue(css.contains("border-left: 4px solid #ff4500;"));
			assertTrue(css.contains("width: 32px; height: 32px;"));
			assertTrue(css.contains("border-radius: 50%;"));
			assertTrue(css.contains("object-fit: cover;"));
			assertTrue(css.contains("grid-template-columns: repeat(2, minmax(0, 1fr));"));
			assertTrue(css.contains("text-align: left;"));
			assertTrue(css.contains(".fm-reddit-embed .fm-reddit-badge--comment {"));
			assertTrue(css.contains(".fm-reddit-embed .fm-reddit-video {"));
			assertTrue(css.contains(".fm-reddit-embed .fm-reddit-img-link { display: block; min-width: 0; }"));
			assertFalse("固定 font-size: 14px を含まないこと", css.contains("font-size: 14px"));

			int badgeIndex = css.indexOf(".fm-reddit-embed .fm-reddit-badge {");
			int commentBadgeIndex = css.indexOf(".fm-reddit-embed .fm-reddit-badge--comment {");
			assertTrue(".fm-reddit-badge--comment は .fm-reddit-badge より後に定義されること",
					badgeIndex >= 0 && commentBadgeIndex > badgeIndex);

			Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
			int blockCount = 0;
			while (matcher.find()) {
				blockCount++;
				String[] selectors = matcher.group(1).split(",");
				for (String rawSelector : selectors) {
					String selector = rawSelector.trim();
					assertTrue("すべてのセレクタが .fm-reddit-embed 配下にスコープされていること: " + selector,
							selector.startsWith(".fm-reddit-embed"));
				}
			}
			assertTrue("CSS ブロック数が 24 以上であること: " + blockCount, blockCount >= 24);
		}
	}

	@Test
	public void cssSwitchesColorsForLightAndDarkThemes() {
		String lightCss = RedditEmbedWebViewSupport.getRedditEmbedCss(false);
		String darkCss = RedditEmbedWebViewSupport.getRedditEmbedCss(true);

		assertTrue(lightCss.contains("#ffffff"));
		assertTrue(lightCss.contains("#1c1c1c"));
		assertTrue(lightCss.contains("#d0d7de"));
		assertTrue(lightCss.contains("#edeff1"));
		assertTrue(lightCss.contains("#576f76"));
		assertTrue(lightCss.contains("#0079d3"));

		assertFalse("ダークモード時にライト固定背景 #ffffff を含まないこと", darkCss.contains("#ffffff"));
		assertFalse("ダークモード時にライト固定文字色 #1c1c1c を含まないこと", darkCss.contains("#1c1c1c"));
		assertFalse("ダークモード時にライト固定枠線 #d0d7de を含まないこと", darkCss.contains("#d0d7de"));
		assertFalse("ダークモード時にライト固定境界・バッジ色 #edeff1 を含まないこと", darkCss.contains("#edeff1"));
		assertFalse("ダークモード時にライト固定補助色 #576f76 を含まないこと", darkCss.contains("#576f76"));
		assertFalse("ダークモード時にライト固定 CTA 色 #0079d3 を含まないこと", darkCss.contains("#0079d3"));

		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.05)"));
		assertTrue(darkCss.contains("#e5e7eb"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.18)"));
		assertTrue(darkCss.contains("#f3f4f6"));
		assertTrue(darkCss.contains("#9ca3af"));
		assertTrue(darkCss.contains("#ff6a33"));
		assertTrue(darkCss.contains("rgba(255, 69, 0, 0.26)"));
		assertTrue(darkCss.contains("#ff8a65"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.12)"));
		assertTrue(darkCss.contains("#cbd5e1"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.14)"));
		assertTrue(darkCss.contains("#60a5fa"));
	}
}
