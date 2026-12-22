package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.MathJaxArticleProcessor;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.junit.Test;

/**
 * MathJaxArticleProcessor の単体テスト。
 */
public class MathJaxArticleProcessorTest {

	@Test
	public void nullEmptyAndPlainArticleAreSkippedWithoutModification() {
		MathJaxArticleProcessor.Result nullResult = MathJaxArticleProcessor.process(null);
		assertFalse(nullResult.hasMath());
		assertFalse(nullResult.hasDisplayMath());
		assertEquals("", nullResult.getHtml());

		MathJaxArticleProcessor.Result emptyResult = MathJaxArticleProcessor.process("");
		assertFalse(emptyResult.hasMath());
		assertFalse(emptyResult.hasDisplayMath());
		assertEquals("", emptyResult.getHtml());

		String plainHtml = "<p>通常の記事です。価格は $100 と $200 です。</p>"
				+ "<pre><code class=\"language-java\">int x = 1 + 2;</code></pre>";
		MathJaxArticleProcessor.Result plainResult = MathJaxArticleProcessor.process(plainHtml);
		assertFalse(plainResult.hasMath());
		assertFalse(plainResult.hasDisplayMath());
		assertSame(plainHtml, plainResult.getHtml());
	}

	@Test
	public void plainTextMentioningLanguageMathIsNotFalsePositive() {
		String html = "<p>Qiita では language-math クラスで数式を表現します。</p>";
		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);

		assertFalse(result.hasMath());
		assertFalse(result.hasDisplayMath());
		assertSame(html, result.getHtml());
	}

	@Test
	public void normalizedDisplayAndInlineElementsAreDetectedWithoutRewriting() {
		String displayHtml = "<span class=\"fm-math fm-math-display\">"
				+ "<code class=\"language-math\">\\frac{a}{b}</code></span>";
		MathJaxArticleProcessor.Result displayResult = MathJaxArticleProcessor.process(displayHtml);
		assertTrue(displayResult.hasMath());
		assertTrue(displayResult.hasDisplayMath());
		assertSame(displayHtml, displayResult.getHtml());

		String preDisplayHtml = "<div class=\"fm-math fm-math-display\">"
				+ "<pre><code class=\"language-math\">x^2 + y^2 = r^2</code></pre></div>";
		MathJaxArticleProcessor.Result preDisplayResult = MathJaxArticleProcessor.process(preDisplayHtml);
		assertTrue(preDisplayResult.hasMath());
		assertTrue(preDisplayResult.hasDisplayMath());
		assertSame(preDisplayHtml, preDisplayResult.getHtml());

		String inlineHtml = "<p>式 <span class=\"fm-math fm-math-inline\">"
				+ "<code class=\"language-math-inline\">E=mc^2</code></span> です。</p>";
		MathJaxArticleProcessor.Result inlineResult = MathJaxArticleProcessor.process(inlineHtml);
		assertTrue(inlineResult.hasMath());
		assertFalse(inlineResult.hasDisplayMath());
		assertSame(inlineHtml, inlineResult.getHtml());
	}

	@Test
	public void whitespaceOnlyNormalizedCodeDoesNotActivateMathJax() {
		String html = "<span class=\"fm-math fm-math-display\"><code class=\"language-math\">   \n  </code></span>"
				+ "<span class=\"fm-math fm-math-inline\"><code class=\"language-math-inline\">  </code></span>";
		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);

		assertFalse(result.hasMath());
		assertFalse(result.hasDisplayMath());
		assertSame(html, result.getHtml());
	}

	@Test
	public void issue1800RealPatternsAreNormalizedInLegacyQiitaArticle() {
		String html = "<section class=\"it-MdContent\"><div class=\"mdContent-inner\">"
				+ "<p data-sourcepos=\"30:1-32:2\">$$<br>\n"
				+ "\\text{労働生産性:低い} = \\frac{\\text{（付加価値額：？？？）}}{\\text{（労働投入量：働いてない方）}}<br>\n"
				+ "$$</p>"
				+ "<p data-sourcepos=\"36:1-38:2\">$$<br>\n"
				+ "\\textbf{付加価値額：そこそこ低い} = \\text{労働生産性：低い} \\times \\text{労働投入量：働いてない方}<br>\n"
				+ "$$</p>"
				+ "<p data-sourcepos=\"60:1-63:2\"><strong>憤る発言をする人の思考</strong><br>\n"
				+ "$$<br>\n"
				+ "\\text{労働生産性} = \\frac{\\text{付加価値額}}{\\text{労働投入量}\\textbf{←こっちにAIの力を足している}}<br>\n"
				+ "$$</p>"
				+ "<p data-sourcepos=\"65:1-68:2\"><strong>AIに未来を感じている人の思考</strong><br>\n"
				+ "$$<br>\n"
				+ "\\text{労働生産性} = \\frac{\\text{付加価値額}\\textbf{←こっちにAIの力を足している}}{\\text{労働投入量}}<br>\n"
				+ "$$</p>"
				+ "</div></section>";

		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);
		assertTrue(result.hasMath());
		assertTrue(result.hasDisplayMath());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		Elements codes = doc.select("span.fm-math-display > code.language-math");
		assertEquals(4, codes.size());
		assertEquals(
				"\\text{労働生産性:低い} = \\frac{\\text{（付加価値額：？？？）}}{\\text{（労働投入量：働いてない方）}}",
				codes.get(0).wholeText());
		assertEquals(
				"\\textbf{付加価値額：そこそこ低い} = \\text{労働生産性：低い} \\times \\text{労働投入量：働いてない方}",
				codes.get(1).wholeText());
		assertEquals(
				"\\text{労働生産性} = \\frac{\\text{付加価値額}}{\\text{労働投入量}\\textbf{←こっちにAIの力を足している}}",
				codes.get(2).wholeText());
		assertEquals(
				"\\text{労働生産性} = \\frac{\\text{付加価値額}\\textbf{←こっちにAIの力を足している}}{\\text{労働投入量}}",
				codes.get(3).wholeText());

		// 周囲の strong テキストが保持され、不要な直前 <br> と $$ が除去されていること
		Elements strongs = doc.select("strong");
		assertEquals(2, strongs.size());
		assertEquals("憤る発言をする人の思考", strongs.get(0).text());
		assertEquals("AIに未来を感じている人の思考", strongs.get(1).text());
		assertEquals(0, doc.select("p[data-sourcepos=\"60:1-63:2\"] > br").size());
		assertFalse(result.getHtml().contains("$$"));
	}

	@Test
	public void allFourQiitaNotationsAndEntitiesAreNormalized() {
		String html = "<section class=\"it-MdContent\">"
				// 1. ```math コードフレーム
				+ "<div class=\"code-frame\" data-lang=\"math\"><div class=\"highlight\">"
				+ "<pre><code>\\left( \\sum_{k=1}^n a_k b_k \\right)^2</code></pre></div></div>"
				// 2. $`...`$ 由来の属性なし span
				+ "<p>式は <span>$x^2 + y^2 = 1$</span> です。</p>"
				// 3. 従来の $...$ インライン
				+ "<p>$a = \\{1, 2, 3\\}$ と $b &lt; 2$ です。</p>"
				// 4. 1 行 $$...$$ および複数行 align $$...$$（&amp; を含む）
				+ "<p>$$e^{i\\pi} + 1 = 0$$</p>"
				+ "<p>$$<br>\n"
				+ "\\begin{align}<br>\n"
				+ "y &amp;= x^2 + 4x + 4 \\\\<br>\n"
				+ "  &amp;= (x+2)^2<br>\n"
				+ "\\end{align}<br>\n"
				+ "$$</p>"
				+ "</section>";

		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);
		assertTrue(result.hasMath());
		assertTrue(result.hasDisplayMath());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());

		Elements frameCodes = doc.select("div.fm-math-display > pre > code.language-math");
		assertEquals(1, frameCodes.size());
		assertEquals("\\left( \\sum_{k=1}^n a_k b_k \\right)^2", frameCodes.get(0).wholeText());

		// 属性なし span 由来で二重 span になっていないこと
		assertEquals(0, doc.select("p > span > span.fm-math-inline").size());

		Elements inlines = doc.select("span.fm-math-inline > code.language-math-inline");
		assertEquals(3, inlines.size());
		assertEquals("x^2 + y^2 = 1", inlines.get(0).wholeText());
		assertEquals("a = \\{1, 2, 3\\}", inlines.get(1).wholeText());
		assertEquals("b < 2", inlines.get(2).wholeText());

		Elements displays = doc.select("span.fm-math-display > code.language-math");
		assertEquals(2, displays.size());
		assertEquals("e^{i\\pi} + 1 = 0", displays.get(0).wholeText());
		assertEquals(
				"\\begin{align}\ny &= x^2 + 4x + 4 \\\\\n  &= (x+2)^2\n\\end{align}",
				displays.get(1).wholeText());
	}

	@Test
	public void mdContentInnerAloneIsAlsoNormalized() {
		String html = "<div class=\"mdContent-inner\"><p>式は $a + b$ です。</p></div>";
		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);

		assertTrue(result.hasMath());
		assertFalse(result.hasDisplayMath());
		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		Element code = doc.selectFirst("span.fm-math-inline > code.language-math-inline");
		assertNotNull(code);
		assertEquals("a + b", code.wholeText());
	}

	@Test
	public void skipTagsAndIgnoreClassesAreUntouched() {
		String html = "<section class=\"it-MdContent\">"
				+ "<pre><code>$x = 1$</code></pre>"
				+ "<p><code>$y = 2$</code></p>"
				+ "<p><a href=\"https://example.com\">$a = 3$</a></p>"
				+ "<h1>$h1$</h1><h2>$h2$</h2><h3>$h3$</h3><h4>$h4$</h4><h5>$h5$</h5><h6>$h6$</h6>"
				+ "<textarea>$ta$</textarea>"
				+ "<style>.x { content: \"$st$\"; }</style>"
				+ "<script>var s = \"$sc$\";</script>"
				+ "<noscript>$ns$</noscript>"
				+ "<div class=\"tex2jax_ignore\"><p>$ignored$</p></div>"
				+ "<div class=\"tex2jax_ignore\"><div class=\"code-frame\" data-lang=\"math\"><pre><code>x+1</code></pre></div></div>"
				+ "<div class=\"fm-math\"><p>$already$</p></div>"
				+ "</section>";

		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);
		assertFalse(result.hasMath());
		assertFalse(result.hasDisplayMath());
		assertSame(html, result.getHtml());
	}

	@Test
	public void escapedUnmatchedAndEmptyDelimitersAreUntouched() {
		String html = "<section class=\"it-MdContent\">"
				+ "<p>価格は \\$100 と \\$200 です。</p>"
				+ "<p>孤立した $ 記号と孤立した $$ 記号です。</p>"
				+ "<p>空白のみ: $   $ と $$   $$ と $$<br>$$</p>"
				+ "<p>通常改行またぎ: $a\nb$</p>"
				+ "</section>";

		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);
		assertFalse(result.hasMath());
		assertFalse(result.hasDisplayMath());
		assertSame(html, result.getHtml());
	}

	@Test
	public void escapedDollarInsideInlineMathAndDoubleBackslashBeforeClose() {
		String html = "<section class=\"it-MdContent\">"
				+ "<p>$a + \\$b$ と $c\\\\$</p>"
				+ "</section>";

		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);
		assertTrue(result.hasMath());
		assertFalse(result.hasDisplayMath());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		Elements inlines = doc.select("span.fm-math-inline > code.language-math-inline");
		assertEquals(2, inlines.size());
		assertEquals("a + \\$b", inlines.get(0).wholeText());
		assertEquals("c\\\\", inlines.get(1).wholeText());
	}

	@Test
	public void nonQiitaArticleWithDollarsAndCodeFrameIsNeverModified() {
		String html = "<div class=\"article-body\">"
				+ "<p>価格は $100 と $200 です。$$x + y = z$$</p>"
				+ "<div class=\"code-frame\" data-lang=\"math\"><pre><code>x^2</code></pre></div>"
				+ "</div>";

		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);
		assertFalse(result.hasMath());
		assertFalse(result.hasDisplayMath());
		assertSame(html, result.getHtml());
	}

	@Test
	public void qiitaContainerWithoutDollarOrDataLangSkipsFast() {
		String html = "<section class=\"it-MdContent\"><p>数式のない通常 Qiita 記事です。</p></section>";
		MathJaxArticleProcessor.Result result = MathJaxArticleProcessor.process(html);

		assertFalse(result.hasMath());
		assertFalse(result.hasDisplayMath());
		assertSame(html, result.getHtml());
	}

	@Test
	public void processIsIdempotent() {
		String html = "<section class=\"it-MdContent\">"
				+ "<div class=\"code-frame\" data-lang=\"math\"><pre><code>x^2</code></pre></div>"
				+ "<p>$$<br>a+b<br>$$</p>"
				+ "<p><span>$c+d$</span></p>"
				+ "</section>";

		MathJaxArticleProcessor.Result first = MathJaxArticleProcessor.process(html);
		assertTrue(first.hasMath());
		assertTrue(first.hasDisplayMath());

		MathJaxArticleProcessor.Result second = MathJaxArticleProcessor.process(first.getHtml());
		assertTrue(second.hasMath());
		assertTrue(second.hasDisplayMath());
		assertSame(first.getHtml(), second.getHtml());
	}
}
