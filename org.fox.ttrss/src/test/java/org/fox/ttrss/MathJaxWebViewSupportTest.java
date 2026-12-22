package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.MathJaxWebViewSupport;
import org.junit.Test;

/**
 * MathJaxWebViewSupport の単体テスト。
 */
public class MathJaxWebViewSupportTest {

	@Test
	public void resolveAssetPathAllowsOnlyExactWhitelistedUrls() {
		assertEquals("mathjax/tex-svg-full.js",
				MathJaxWebViewSupport.resolveAssetPath(MathJaxWebViewSupport.MATHJAX_JS_URL));
		assertEquals("mathjax/ui/safe.js",
				MathJaxWebViewSupport.resolveAssetPath(MathJaxWebViewSupport.MATHJAX_SAFE_JS_URL));
		assertEquals("mathjax/mathjax-renderer.js",
				MathJaxWebViewSupport.resolveAssetPath(MathJaxWebViewSupport.MATHJAX_RENDERER_JS_URL));

		assertNull(MathJaxWebViewSupport.resolveAssetPath(MathJaxWebViewSupport.MATHJAX_JS_URL + "?v=3.2.2"));
		assertNull(MathJaxWebViewSupport.resolveAssetPath(MathJaxWebViewSupport.MATHJAX_SAFE_JS_URL + "#hash"));
		assertNull(MathJaxWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/mathjax/../mermaid/mermaid.min.js"));
		assertNull(MathJaxWebViewSupport.resolveAssetPath(
				"https://evil.example/assets/mathjax/tex-svg-full.js"));
		assertNull(MathJaxWebViewSupport.resolveAssetPath(
				"https://cdn.jsdelivr.net/npm/mathjax@3/es5/tex-svg-full.js"));
		assertNull(MathJaxWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/mathjax/other.js"));
		assertNull(MathJaxWebViewSupport.resolveAssetPath(""));
		assertNull(MathJaxWebViewSupport.resolveAssetPath(null));
	}

	@Test
	public void getMathJaxCssIncludesRequiredLayoutAndIsolationRules() {
		String css = MathJaxWebViewSupport.getMathJaxCss();

		assertTrue(css.contains(".fm-math-display"));
		assertTrue(css.contains("overflow-x: auto;"));
		assertTrue(css.contains("text-align: center;"));
		assertTrue(css.contains(".fm-math-inline"));
		assertTrue(css.contains("text-align: initial;"));
		assertTrue(css.contains(".fm-mathjax mjx-container"));
		assertTrue(css.contains(".fm-mathjax mjx-container svg"));
		assertTrue(css.contains("max-width: none !important;"));
		assertTrue(css.contains(".fm-mathjax mjx-container svg :empty { display: initial !important; }"));
		assertTrue(css.contains("text-align: left;"));
	}

	@Test
	public void buildScriptTagLoadsOnlyLocalRendererWithDefer() {
		String tag = MathJaxWebViewSupport.buildScriptTag();

		assertEquals(
				"<script src=\"" + MathJaxWebViewSupport.MATHJAX_RENDERER_JS_URL + "\" defer></script>",
				tag);
		assertTrue(tag.contains("https://" + MathJaxWebViewSupport.ASSET_HOST + "/assets/mathjax/mathjax-renderer.js"));
		assertTrue(tag.contains("defer"));
		assertFalse(tag.contains("tex-svg-full.js"));
		assertFalse(tag.contains("cdn.jsdelivr.net"));
	}
}
