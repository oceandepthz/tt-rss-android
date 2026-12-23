package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.CodeBlockWebViewSupport;
import org.junit.Test;

/**
 * CodeBlockWebViewSupport の単体テスト。
 */
public class CodeBlockWebViewSupportTest {

	@Test
	public void nullEmptyAndPlainArticleReturnEmptyDetection() {
		CodeBlockWebViewSupport.Detection nullResult = CodeBlockWebViewSupport.detect(null);
		assertFalse(nullResult.hasCodeBlock());
		assertFalse(nullResult.hasZennGitHubCode());
		assertFalse(nullResult.hasInlineCode());
		assertFalse(nullResult.hasAnyCode());

		CodeBlockWebViewSupport.Detection emptyResult = CodeBlockWebViewSupport.detect("");
		assertFalse(emptyResult.hasAnyCode());

		String plainHtml = "<article><p>通常のニュース記事です。</p><img src=\"https://example.com/a.jpg\"></article>";
		CodeBlockWebViewSupport.Detection plainResult = CodeBlockWebViewSupport.detect(plainHtml);
		assertFalse(plainResult.hasAnyCode());
	}

	@Test
	public void mermaidAndMathJaxOnlyArticlesAreNotFalsePositive() {
		String mermaidOnly = "<pre><code class=\"language-mermaid\">graph TD; A-->B;</code></pre>"
				+ "<div class=\"fm-mermaid\"><svg></svg></div>"
				+ "<div class=\"code-frame\" data-lang=\"mermaid\"><pre>sequenceDiagram</pre></div>"
				+ "<div class=\"code-frame\" data-lang=\"mermaid:flow\"><pre>flowchart LR</pre></div>";
		CodeBlockWebViewSupport.Detection mermaidResult = CodeBlockWebViewSupport.detect(mermaidOnly);
		assertFalse(mermaidResult.hasCodeBlock());
		assertFalse(mermaidResult.hasZennGitHubCode());
		assertFalse(mermaidResult.hasInlineCode());
		assertFalse(mermaidResult.hasAnyCode());

		String mathOnly = "<div class=\"fm-math fm-math-display\"><pre><code class=\"language-math\">E=mc^2</code></pre></div>"
				+ "<span class=\"fm-math fm-math-inline\"><code class=\"language-math-inline\">x^2</code></span>"
				+ "<div class=\"code-frame\" data-lang=\"math\"><pre>\\sum_{i=1}^n i</pre></div>"
				+ "<div class=\"code-frame\" data-lang=\"math:eq\"><pre>a+b=c</pre></div>";
		CodeBlockWebViewSupport.Detection mathResult = CodeBlockWebViewSupport.detect(mathOnly);
		assertFalse(mathResult.hasCodeBlock());
		assertFalse(mathResult.hasZennGitHubCode());
		assertFalse(mathResult.hasInlineCode());
		assertFalse(mathResult.hasAnyCode());
	}

	@Test
	public void emptyPreAndButtonOnlyPreAreIgnored() {
		String html = "<pre>   \n  </pre>"
				+ "<pre><button type=\"button\">Copy</button></pre>"
				+ "<pre><code>   </code></pre>";
		CodeBlockWebViewSupport.Detection result = CodeBlockWebViewSupport.detect(html);
		assertFalse(result.hasCodeBlock());
		assertFalse(result.hasAnyCode());
	}

	@Test
	public void standardCodeBlockFormatsAreDetected() {
		String qiita = "<div class=\"code-frame\" data-lang=\"php:App.php\">"
				+ "<div class=\"code-lang\"><span class=\"bold\">App.php</span></div>"
				+ "<div class=\"highlight\"><pre><code>echo 1;</code></pre></div></div>";
		CodeBlockWebViewSupport.Detection qiitaResult = CodeBlockWebViewSupport.detect(qiita);
		assertTrue(qiitaResult.hasCodeBlock());
		assertFalse(qiitaResult.hasInlineCode());
		assertTrue(qiitaResult.hasAnyCode());

		String zenn = "<div class=\"code-block-container\">"
				+ "<div class=\"code-block-filename-container\"><span class=\"code-block-filename\">index.ts</span></div>"
				+ "<pre class=\"shiki\"><code>const a = 1;</code></pre></div>";
		assertTrue(CodeBlockWebViewSupport.detect(zenn).hasCodeBlock());

		String github = "<div class=\"highlight highlight-source-shell\"><pre>echo hello</pre></div>";
		assertTrue(CodeBlockWebViewSupport.detect(github).hasCodeBlock());

		String plainPre = "<pre>plain text block</pre>";
		assertTrue(CodeBlockWebViewSupport.detect(plainPre).hasCodeBlock());

		String mixedWithMermaid = "<pre><code class=\"language-mermaid\">graph TD; A-->B;</code></pre>"
				+ "<pre><code class=\"language-java\">int x = 1;</code></pre>";
		assertTrue(CodeBlockWebViewSupport.detect(mixedWithMermaid).hasCodeBlock());
	}

	@Test
	public void zennGitHubAndInlineCodeAreDetectedAccurately() {
		String zennGithubWithCode = "<div class=\"fm-zenn-github\">"
				+ "<div class=\"fm-zenn-github-header\"><div class=\"fm-zenn-github-title\">a/b/Main.java</div></div>"
				+ "<pre class=\"fm-zenn-github-pre\"><code class=\"fm-zenn-github-code\">class Main {}</code></pre>"
				+ "</div>";
		CodeBlockWebViewSupport.Detection zghResult = CodeBlockWebViewSupport.detect(zennGithubWithCode);
		assertFalse(zghResult.hasCodeBlock());
		assertTrue(zghResult.hasZennGitHubCode());
		assertFalse(zghResult.hasInlineCode());
		assertTrue(zghResult.hasAnyCode());

		String zennGithubFallbackOnly = "<div class=\"fm-zenn-github\">"
				+ "<div class=\"fm-zenn-github-fallback\"><a href=\"https://github.com/a/b\">link</a></div>"
				+ "</div>";
		assertFalse(CodeBlockWebViewSupport.detect(zennGithubFallbackOnly).hasAnyCode());

		String inlineOnly = "<p>Use <code>npm test</code> to run tests.</p>";
		CodeBlockWebViewSupport.Detection inlineResult = CodeBlockWebViewSupport.detect(inlineOnly);
		assertFalse(inlineResult.hasCodeBlock());
		assertFalse(inlineResult.hasZennGitHubCode());
		assertTrue(inlineResult.hasInlineCode());
		assertTrue(inlineResult.hasAnyCode());
	}

	@Test
	public void resolveAssetPathAllowsOnlyExactWhitelistedUrls() {
		assertEquals("highlight/highlight.min.js",
				CodeBlockWebViewSupport.resolveAssetPath(CodeBlockWebViewSupport.HIGHLIGHT_JS_URL));
		assertEquals("highlight/code-block-renderer.js",
				CodeBlockWebViewSupport.resolveAssetPath(CodeBlockWebViewSupport.RENDERER_JS_URL));

		assertNull(CodeBlockWebViewSupport.resolveAssetPath(CodeBlockWebViewSupport.HIGHLIGHT_JS_URL + "?v=11.13.0"));
		assertNull(CodeBlockWebViewSupport.resolveAssetPath(CodeBlockWebViewSupport.RENDERER_JS_URL + "#hash"));
		assertNull(CodeBlockWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/highlight/../mermaid/mermaid.min.js"));
		assertNull(CodeBlockWebViewSupport.resolveAssetPath(
				"https://evil.example/assets/highlight/highlight.min.js"));
		assertNull(CodeBlockWebViewSupport.resolveAssetPath(
				"https://cdn.jsdelivr.net/gh/highlightjs/cdn-assets@11.13.0/build/highlight.min.js"));
		assertNull(CodeBlockWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/highlight/other.js"));
		assertNull(CodeBlockWebViewSupport.resolveAssetPath(""));
		assertNull(CodeBlockWebViewSupport.resolveAssetPath(null));
	}

	@Test
	public void getCodeBlockCssSupportsBothThemesAndWebViewProtections() {
		String lightCss = CodeBlockWebViewSupport.getCodeBlockCss(false);
		String darkCss = CodeBlockWebViewSupport.getCodeBlockCss(true);

		assertTrue(lightCss.contains(".fm-code-block"));
		assertTrue(lightCss.contains(".fm-inline-code"));
		assertTrue(lightCss.contains(".fm-zenn-github"));
		assertTrue(lightCss.contains(".hljs-keyword"));
		assertTrue(lightCss.contains("--fm-code-bg: #ffffff;"));
		assertTrue(lightCss.contains("--fm-hljs-keyword: #cf222e;"));
		assertTrue(lightCss.contains("text-align: left !important;"));
		assertTrue(lightCss.contains("word-wrap: normal !important;"));
		assertTrue(lightCss.contains("direction: ltr !important;"));
		assertTrue(lightCss.contains("-webkit-overflow-scrolling: touch !important;"));
		assertTrue(lightCss.contains(".fm-code-block .fm-code-copy svg { width: 14px !important; height: 14px !important;"));
		assertTrue(lightCss.contains(".fm-code-block .fm-code-copy svg :empty { display: initial !important; }"));

		assertTrue(darkCss.contains(".fm-code-block, .fm-zenn-github { --fm-code-bg: #0d1117;"));
		assertTrue(darkCss.contains("--fm-hljs-keyword: #ff7b72;"));
		assertTrue(darkCss.contains(".fm-code-theme-dark"));
		assertTrue(darkCss.contains(".fm-code-theme-light"));
	}

	@Test
	public void buildScriptTagLoadsOnlyLocalRendererWithThemeAndDefer() {
		String lightTag = CodeBlockWebViewSupport.buildScriptTag(false);
		assertEquals(
				"<script src=\"" + CodeBlockWebViewSupport.RENDERER_JS_URL + "\" data-code-theme=\"light\" defer></script>",
				lightTag);
		assertFalse(lightTag.contains("highlight.min.js"));
		assertFalse(lightTag.contains("cdn.jsdelivr.net"));

		String darkTag = CodeBlockWebViewSupport.buildScriptTag(true);
		assertEquals(
				"<script src=\"" + CodeBlockWebViewSupport.RENDERER_JS_URL + "\" data-code-theme=\"dark\" defer></script>",
				darkTag);
		assertTrue(darkTag.contains("defer"));
	}
}
