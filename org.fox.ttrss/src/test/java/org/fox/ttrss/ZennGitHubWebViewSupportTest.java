package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.ZennGitHubWebViewSupport;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ZennGitHubWebViewSupport の単体テスト。
 */
public class ZennGitHubWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		ZennGitHubWebViewSupport.Result nullResult = ZennGitHubWebViewSupport.process(null);
		assertFalse(nullResult.hasZennGitHub());
		assertFalse(nullResult.hasScrollableCode());
		assertEquals("", nullResult.getHtml());

		ZennGitHubWebViewSupport.Result emptyResult = ZennGitHubWebViewSupport.process("");
		assertFalse(emptyResult.hasZennGitHub());
		assertFalse(emptyResult.hasScrollableCode());
		assertEquals("", emptyResult.getHtml());

		String plainHtml = "<p>通常の記事です。</p><pre><code class=\"language-java\">int x = 1;</code></pre>";
		ZennGitHubWebViewSupport.Result plainResult = ZennGitHubWebViewSupport.process(plainHtml);
		assertFalse(plainResult.hasZennGitHub());
		assertFalse(plainResult.hasScrollableCode());
		assertSame(plainHtml, plainResult.getHtml());
	}

	@Test
	public void plainTextMentioningKeywordsIsNotFalsePositive() {
		String textHtml = "<p>Zenn の fm-zenn-github や embed.zenn.studio についての解説です。</p>";
		ZennGitHubWebViewSupport.Result result = ZennGitHubWebViewSupport.process(textHtml);

		assertFalse(result.hasZennGitHub());
		assertFalse(result.hasScrollableCode());
	}

	@Test
	public void convertedZennGitHubBlockWithPreIsDetectedWithoutModification() {
		String html = "<div class=\"fm-zenn-github\">"
				+ "<div class=\"fm-zenn-github-header\">"
				+ "<div class=\"fm-zenn-github-title\"><a href=\"https://github.com/dotnet/skills/blob/main/SKILL.md\" target=\"_blank\" rel=\"nofollow noopener noreferrer\">dotnet/skills/SKILL.md</a></div>"
				+ "<div class=\"fm-zenn-github-meta\">Lines 1 to 500 in main</div>"
				+ "</div>"
				+ "<pre class=\"fm-zenn-github-pre\"><span class=\"fm-zenn-github-lines\"><span>1</span><span>2</span></span><code class=\"fm-zenn-github-code\">line1\nline2</code></pre>"
				+ "<div class=\"fm-zenn-github-truncated\"><a href=\"https://github.com/dotnet/skills/blob/main/SKILL.md\" target=\"_blank\" rel=\"nofollow noopener noreferrer\">残り 10 行を GitHub で確認する</a></div>"
				+ "</div>";

		ZennGitHubWebViewSupport.Result result = ZennGitHubWebViewSupport.process(html);
		assertTrue(result.hasZennGitHub());
		assertTrue(result.hasScrollableCode());
		assertSame(html, result.getHtml());
	}

	@Test
	public void fallbackOnlyZennGitHubBlockHasNoScrollableCode() {
		String html = "<div class=\"fm-zenn-github\">"
				+ "<div class=\"fm-zenn-github-header\">"
				+ "<div class=\"fm-zenn-github-title\"><a href=\"https://github.com/example/repo/blob/main/README.md\">example/repo/README.md</a></div>"
				+ "</div>"
				+ "<div class=\"fm-zenn-github-fallback\"><a href=\"https://github.com/example/repo/blob/main/README.md\">GitHubでファイルを確認する</a></div>"
				+ "</div>";

		ZennGitHubWebViewSupport.Result result = ZennGitHubWebViewSupport.process(html);
		assertTrue(result.hasZennGitHub());
		assertFalse(result.hasScrollableCode());
		assertSame(html, result.getHtml());
	}

	@Test
	public void legacyEmbedResponsiveIframeIsConvertedToFallbackCard() {
		String targetUrl = "https://github.com/dotnet/skills/blob/main/dir%20a/C%2B%2B%20%E6%97%A5%E6%9C%AC%E8%AA%9E.md#L1-L10";
		String encodedUrl = "https%3A%2F%2Fgithub.com%2Fdotnet%2Fskills%2Fblob%2Fmain%2Fdir%2520a%2FC%252B%252B%2520%25E6%2597%25A5%25E6%259C%25AC%25E8%25AA%259E.md%23L1-L10";
		String html = "<p>導入</p>"
				+ "<div class=\"embed-responsive\">"
				+ "<iframe id=\"zenn-embedded__96ea8e1bde2d2\" "
				+ "src=\"https://embed.zenn.studio/github#zenn-embedded__96ea8e1bde2d2\" "
				+ "data-content=\"" + encodedUrl + "\" frameborder=\"0\" scrolling=\"no\"></iframe>"
				+ "</div>"
				+ "<p>後続</p>";

		ZennGitHubWebViewSupport.Result result = ZennGitHubWebViewSupport.process(html);
		assertTrue(result.hasZennGitHub());
		assertFalse(result.hasScrollableCode());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		assertTrue(doc.select("div.embed-responsive").isEmpty());
		assertTrue(doc.select("iframe").isEmpty());

		Element titleLink = doc.selectFirst(".fm-zenn-github .fm-zenn-github-title a");
		assertNotNull(titleLink);
		assertEquals(targetUrl, titleLink.attr("href"));
		assertEquals("dotnet/skills/dir a/C++ 日本語.md", titleLink.text());

		Element fallbackLink = doc.selectFirst(".fm-zenn-github .fm-zenn-github-fallback a");
		assertNotNull(fallbackLink);
		assertEquals(targetUrl, fallbackLink.attr("href"));
		assertEquals("GitHubでファイルを確認する", fallbackLink.text());
	}

	@Test
	public void legacySpanWrappedIframesAreReplacedCleanly() {
		String encoded = "https%3A%2F%2Fgithub.com%2Foctocat%2Fhello-world%2Fblob%2Fmain%2Fsrc%2FApp.java";
		String htmlWithResponsive = "<span class=\"embed-block zenn-embedded zenn-embedded-github\">"
				+ "<div class=\"embed-responsive\">"
				+ "<iframe id=\"zenn-embedded__a1\" src=\"https://embed.zenn.studio/github#zenn-embedded__a1\" data-content=\"" + encoded + "\"></iframe>"
				+ "</div>"
				+ "</span>";

		ZennGitHubWebViewSupport.Result res1 = ZennGitHubWebViewSupport.process(htmlWithResponsive);
		assertTrue(res1.hasZennGitHub());
		Document doc1 = Jsoup.parseBodyFragment(res1.getHtml());
		assertTrue(doc1.select("span.zenn-embedded").isEmpty());
		assertTrue(doc1.select("div.embed-responsive").isEmpty());
		assertEquals("octocat/hello-world/src/App.java",
				doc1.selectFirst(".fm-zenn-github-title a").text());

		String htmlDirect = "<span class=\"embed-block zenn-embedded zenn-embedded-github\">"
				+ "<iframe id=\"zenn-embedded__a2\" src=\"https://embed.zenn.studio/github#zenn-embedded__a2\" data-content=\"" + encoded + "\"></iframe>"
				+ "</span>";

		ZennGitHubWebViewSupport.Result res2 = ZennGitHubWebViewSupport.process(htmlDirect);
		assertTrue(res2.hasZennGitHub());
		Document doc2 = Jsoup.parseBodyFragment(res2.getHtml());
		assertTrue(doc2.select("span.zenn-embedded").isEmpty());
		assertEquals("octocat/hello-world/src/App.java",
				doc2.selectFirst(".fm-zenn-github-title a").text());
	}

	@Test
	public void invalidUrlsAndOtherZennEmbedsAreNotConverted() {
		String[] invalidUrls = new String[] {
				"https%3A%2F%2Fgithub.com%2Fdotnet%2Fskills",
				"javascript%3Aalert(1)",
				"https%3A%2F%2Fgithub.com%2Fo%2Fr%2Fblob%2Fmain%2F%252e%252e%2Fsecret.txt",
				"https%3A%2F%2Fgithub.com%2Fo%2Fr%2Fblob%2Fmain%2Ffoo%5Cbar.txt",
				"https%3A%2F%2Fgithub.com%2Fo%2Fr%2Fblob%2Fmain%2Fbad%0Aname.txt",
		};

		for (String bad : invalidUrls) {
			String html = "<iframe id=\"zenn-embedded__bad\" src=\"https://embed.zenn.studio/github#bad\" data-content=\"" + bad + "\"></iframe>";
			ZennGitHubWebViewSupport.Result result = ZennGitHubWebViewSupport.process(html);
			assertFalse("不正 URL は変換されないこと: " + bad, result.hasZennGitHub());
			assertSame(html, result.getHtml());
		}

		String otherEmbeds = "<iframe src=\"https://embed.zenn.studio/card\" data-content=\"https%3A%2F%2Fexample.com\"></iframe>"
				+ "<iframe src=\"https://embed.zenn.studio/github/extra\" data-content=\"https%3A%2F%2Fgithub.com%2Fo%2Fr%2Fblob%2Fmain%2Fa.txt\"></iframe>";
		ZennGitHubWebViewSupport.Result otherResult = ZennGitHubWebViewSupport.process(otherEmbeds);
		assertFalse(otherResult.hasZennGitHub());
		assertSame(otherEmbeds, otherResult.getHtml());
	}

	@Test
	public void codeBlockNewlinesAndIndentationArePreservedWhenConvertingLegacyIframe() {
		String codeText = "class Foo {\n    void bar() {\n        System.out.println(\"hi\");\n    }\n}";
		String html = "<pre><code class=\"language-java\">" + codeText + "</code></pre>"
				+ "<div class=\"embed-responsive\">"
				+ "<iframe src=\"https://embed.zenn.studio/github#x\" data-content=\"https%3A%2F%2Fgithub.com%2Fo%2Fr%2Fblob%2Fmain%2FA.java\"></iframe>"
				+ "</div>";

		ZennGitHubWebViewSupport.Result result = ZennGitHubWebViewSupport.process(html);
		assertTrue(result.hasZennGitHub());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		Element code = doc.selectFirst("pre > code.language-java");
		assertNotNull(code);
		assertEquals(codeText, code.wholeText());
	}

	@Test
	public void webViewSupportResolvesOnlyExactAllowedAssetUrl() {
		assertEquals("zenn/zenn-github-scroll.js",
				ZennGitHubWebViewSupport.resolveAssetPath(ZennGitHubWebViewSupport.SCROLL_JS_URL));

		assertNull(ZennGitHubWebViewSupport.resolveAssetPath(ZennGitHubWebViewSupport.SCROLL_JS_URL + "?v=1"));
		assertNull(ZennGitHubWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/zenn/../secret"));
		assertNull(ZennGitHubWebViewSupport.resolveAssetPath(
				"https://evil.example/assets/zenn/zenn-github-scroll.js"));
		assertNull(ZennGitHubWebViewSupport.resolveAssetPath(null));
	}

	@Test
	public void cssSupportsLightAndDarkThemesWithoutZncScope() {
		String lightCss = ZennGitHubWebViewSupport.getZennGitHubCss(false);
		String darkCss = ZennGitHubWebViewSupport.getZennGitHubCss(true);

		for (String css : new String[] {lightCss, darkCss}) {
			assertTrue(css.contains("display: flex !important;"));
			assertTrue(css.contains("flex-direction: row !important;"));
			assertTrue(css.contains("flex-wrap: nowrap !important;"));
			assertTrue(css.contains("max-height: 300px !important;"));
			assertTrue(css.contains("overflow: auto !important;"));
			assertTrue(css.contains("text-align: left !important;"));
			assertTrue(css.contains("display: block !important;"));
			assertTrue(css.contains("line-height: 20px !important;"));
			assertTrue(css.contains("height: 20px !important;"));
			assertTrue(css.contains("white-space: pre !important;"));

			Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
			int blockCount = 0;
			while (matcher.find()) {
				blockCount++;
				String[] selectors = matcher.group(1).split(",");
				for (String rawSelector : selectors) {
					String selector = rawSelector.trim();
					assertFalse(".znc に依存しないセレクタであること: " + selector,
							selector.contains(".znc"));
					assertTrue(".fm-zenn-github 基準のセレクタであること: " + selector,
							selector.startsWith(".fm-zenn-github"));
				}
			}
			assertTrue(blockCount >= 10);
		}

		assertTrue(lightCss.contains("#f6f8fa"));
		assertTrue(lightCss.contains("#d6e3ed"));
		assertTrue(lightCss.contains("#6e7781"));

		assertFalse("ダークモード時にライト背景 #f6f8fa を含まないこと", darkCss.contains("#f6f8fa"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.06)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.18)"));
		assertTrue(darkCss.contains("#8b949e"));
	}

	@Test
	public void buildScriptTagContainsAllowedUrlAndDefer() {
		String scriptTag = ZennGitHubWebViewSupport.buildScriptTag();
		assertTrue(scriptTag.contains(ZennGitHubWebViewSupport.SCROLL_JS_URL));
		assertTrue(scriptTag.contains("defer"));
	}
}
