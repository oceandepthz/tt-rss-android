package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.MermaidArticleProcessor;
import org.fox.ttrss.util.MermaidFullscreenDialog;
import org.fox.ttrss.util.MermaidWebViewSupport;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.Test;

/**
 * MermaidArticleProcessor および MermaidWebViewSupport の単体テスト。
 */
public class MermaidArticleProcessorTest {

    @Test
    public void plainArticleIsSkippedWithoutModification() {
        String html = "<p>通常の記事本文です。</p><pre><code class=\"language-java\">int x = 1 + 2;</code></pre>";
        MermaidArticleProcessor.Result result = MermaidArticleProcessor.process(html);

        assertFalse(result.hasMermaid());
        assertSame(html, result.getHtml());
    }

    @Test
    public void nullOrEmptyArticleIsHandledSafely() {
        MermaidArticleProcessor.Result nullResult = MermaidArticleProcessor.process(null);
        assertFalse(nullResult.hasMermaid());
        assertEquals("", nullResult.getHtml());

        MermaidArticleProcessor.Result emptyResult = MermaidArticleProcessor.process("");
        assertFalse(emptyResult.hasMermaid());
        assertEquals("", emptyResult.getHtml());
    }

    @Test
    public void existingCodeBlockIsDetectedWithoutRewritingHtml() {
        String html = "<p>前書き</p><div><pre><code class=\"language-mermaid\">graph TD;\n    A-->B;\n</code></pre></div>";
        MermaidArticleProcessor.Result result = MermaidArticleProcessor.process(html);

        assertTrue(result.hasMermaid());
        assertSame(html, result.getHtml());
    }

    @Test
    public void plainTextMentioningLanguageMermaidIsNotFalsePositive() {
        String html = "<p>Markdown で language-mermaid を指定すると図を描けます。</p>";
        MermaidArticleProcessor.Result result = MermaidArticleProcessor.process(html);

        assertFalse(result.hasMermaid());
        assertSame(html, result.getHtml());
    }

    @Test
    public void zennMermaidIframeWithWrapperSpanPreservesPlusUtf8AndNewlines() {
        // '+' を含む classDiagram 構文と日本語 UTF-8・複数行改行を data-content にエンコード
        String rawEncoded = "classDiagram%0A%20%20%20%20class%20Sample%20%7B%0A%20%20%20%20%20%20%20%20+publicMethod()%20%E6%97%A5%E6%9C%AC%E8%AA%9E%0A%20%20%20%20%7D";
        String html = "<p>記事</p><span class=\"zenn-embedded zenn-embedded-mermaid\">"
                + "<iframe id=\"zenn-embedded__123\" src=\"https://embed.zenn.studio/mermaid#abc\" "
                + "data-content=\"" + rawEncoded + "\"></iframe>"
                + "</span><p>続き</p>";

        MermaidArticleProcessor.Result result = MermaidArticleProcessor.process(html);

        assertTrue(result.hasMermaid());
        Document doc = Jsoup.parseBodyFragment(result.getHtml());
        assertTrue(doc.select("span.zenn-embedded").isEmpty());
        assertTrue(doc.select("iframe").isEmpty());

        Element code = doc.selectFirst("div > pre > code.language-mermaid");
        assertTrue(code != null);
        String expected = "classDiagram\n    class Sample {\n        +publicMethod() 日本語\n    }";
        assertEquals(expected, code.wholeText());
    }

    @Test
    public void zennMermaidIframeWithoutWrapperSpanIsConverted() {
        String html = "<iframe src=\"https://embed.zenn.studio/mermaid\" data-content=\"graph%20LR%0AA--%3EB\"></iframe>";
        MermaidArticleProcessor.Result result = MermaidArticleProcessor.process(html);

        assertTrue(result.hasMermaid());
        Document doc = Jsoup.parseBodyFragment(result.getHtml());
        assertTrue(doc.select("iframe").isEmpty());
        Element code = doc.selectFirst("code.language-mermaid");
        assertTrue(code != null);
        assertEquals("graph LR\nA-->B", code.wholeText());
    }

    @Test
    public void zennNonMermaidIframesAreNotModified() {
        String html = "<span class=\"zenn-embedded\"><iframe src=\"https://embed.zenn.studio/card\" data-content=\"https%3A%2F%2Fexample.com\"></iframe></span>"
                + "<iframe src=\"https://embed.zenn.studio/html\" data-content=\"%3Cp%3Ehi%3C%2Fp%3E\"></iframe>"
                + "<iframe src=\"https://embed.zenn.studio/tweet\" data-content=\"https%3A%2F%2Fx.com%2Fa%2Fstatus%2F1\"></iframe>";
        MermaidArticleProcessor.Result result = MermaidArticleProcessor.process(html);

        assertFalse(result.hasMermaid());
        assertSame(html, result.getHtml());
    }

    @Test
    public void qiitaMermaidIframeIsConvertedAndLinkCardIsPreserved() {
        String html = "<iframe id=\"qiita-embed-content__1\" src=\"https://qiita.com/embed-contents/mermaid\" "
                + "data-content=\"{&quot;data&quot;:&quot;sequenceDiagram\\nAlice-&gt;&gt;Bob: +Hello 日本語&quot;}\"></iframe>"
                + "<iframe id=\"qiita-embed-content__2\" src=\"https://qiita.com/embed-contents/link-card\" "
                + "data-content=\"https%3A%2F%2Fexample.com\"></iframe>";

        MermaidArticleProcessor.Result result = MermaidArticleProcessor.process(html);

        assertTrue(result.hasMermaid());
        Document doc = Jsoup.parseBodyFragment(result.getHtml());
        Element code = doc.selectFirst("div > pre > code.language-mermaid");
        assertTrue(code != null);
        assertEquals("sequenceDiagram\nAlice->>Bob: +Hello 日本語", code.wholeText());

        // link-card 用 iframe は変換されずそのまま残る
        assertEquals(1, doc.select("iframe[id=qiita-embed-content__2]").size());
    }

    @Test
    public void invalidDataContentAndPercentSequenceDoNotThrow() {
        String html = "<iframe id=\"qiita-embed-content__bad1\" src=\"https://qiita.com/embed-contents/mermaid\" data-content=\"{broken json\"></iframe>"
                + "<iframe id=\"qiita-embed-content__bad2\" src=\"https://qiita.com/embed-contents/mermaid\" data-content=\"   \"></iframe>"
                + "<iframe src=\"https://embed.zenn.studio/mermaid\" data-content=\"graph%20TD%3B%ZZ100%25\"></iframe>";

        MermaidArticleProcessor.Result result = MermaidArticleProcessor.process(html);

        // Zenn の不正 '%ZZ' はリテラル保持して安全にデコードされる
        assertTrue(result.hasMermaid());
        Document doc = Jsoup.parseBodyFragment(result.getHtml());
        Element code = doc.selectFirst("code.language-mermaid");
        assertTrue(code != null);
        assertEquals("graph TD;%ZZ100%", code.wholeText());
        assertEquals(2, doc.select("iframe").size());
    }

    @Test
    public void webViewSupportResolvesOnlyExactAllowedAssetUrls() {
        assertEquals("mermaid/mermaid.min.js",
                MermaidWebViewSupport.resolveAssetPath(MermaidWebViewSupport.MERMAID_JS_URL));
        assertEquals("mermaid/mermaid-renderer.js",
                MermaidWebViewSupport.resolveAssetPath(MermaidWebViewSupport.RENDERER_JS_URL));

        assertNull(MermaidWebViewSupport.resolveAssetPath(MermaidWebViewSupport.MERMAID_JS_URL + "?v=1"));
        assertNull(MermaidWebViewSupport.resolveAssetPath("https://appassets.androidplatform.net/assets/mermaid/../secret"));
        assertNull(MermaidWebViewSupport.resolveAssetPath("https://evil.example/assets/mermaid/mermaid.min.js"));
        assertNull(MermaidWebViewSupport.resolveAssetPath(null));
    }

    @Test
    public void webViewSupportBuildsCspAndScriptTagsCorrectly() {
        String restrictedCsp = MermaidWebViewSupport.buildCspMetaTag(false);
        assertTrue(restrictedCsp.contains("Content-Security-Policy"));
        assertTrue(restrictedCsp.contains("script-src https://" + MermaidWebViewSupport.ASSET_HOST + ";"));

        assertEquals("", MermaidWebViewSupport.buildCspMetaTag(true));

        String darkScripts = MermaidWebViewSupport.buildScriptTags(true);
        assertTrue(darkScripts.contains(MermaidWebViewSupport.MERMAID_JS_URL));
        assertTrue(darkScripts.contains(MermaidWebViewSupport.RENDERER_JS_URL));
        assertTrue(darkScripts.contains("data-mermaid-theme=\"dark\""));

        String lightScripts = MermaidWebViewSupport.buildScriptTags(false);
        assertTrue(lightScripts.contains("data-mermaid-theme=\"default\""));

        String css = MermaidWebViewSupport.getMermaidCss();
        assertTrue(css.contains("max-width: 100%"));
        assertTrue(css.contains(".fm-mermaid-zoom-btn"));
    }

    @Test
    public void fullscreenDialogExtractsValidViewBoxDimensions() {
        double[] dims = MermaidFullscreenDialog.extractSvgDimensions(
                "<svg id=\"fm-1\" viewBox=\"0, 0, 1280.5, 420\"><g /></svg>");
        assertTrue(dims != null);
        assertEquals(1280.5, dims[0], 0.001);
        assertEquals(420.0, dims[1], 0.001);

        assertNull(MermaidFullscreenDialog.extractSvgDimensions("<svg viewBox=\"0 0 0 100\"></svg>"));
        assertNull(MermaidFullscreenDialog.extractSvgDimensions("<svg width=\"100%\"></svg>"));
        assertNull(MermaidFullscreenDialog.extractSvgDimensions(null));
    }

    @Test
    public void fullscreenDialogBuildsIsolatedHtmlPreservingSvgCase() {
        String largeSvg = "<svg id=\"fm-wide\" viewBox=\"0 0 1080 500\"><foreignObject><span>Label</span></foreignObject></svg>";
        String largeHtml = MermaidFullscreenDialog.buildFullscreenHtml(largeSvg, "#111111", "#EEEEEE");
        assertTrue(largeHtml.contains("default-src 'none'"));
        assertTrue(largeHtml.contains("width=1112"));
        assertTrue(largeHtml.contains("width: 1080px; height: 500px;"));
        assertTrue(largeHtml.contains("viewBox=\"0 0 1080 500\""));
        assertTrue(largeHtml.contains("<foreignObject>"));

        String smallSvg = "<svg id=\"fm-small\" viewBox=\"0 0 240 120\"></svg>";
        String smallHtml = MermaidFullscreenDialog.buildFullscreenHtml(smallSvg, "#FFFFFF", "#000000");
        assertTrue(smallHtml.contains("width=device-width"));
        assertTrue(smallHtml.contains("width: 240px; height: 120px;"));
    }
}
