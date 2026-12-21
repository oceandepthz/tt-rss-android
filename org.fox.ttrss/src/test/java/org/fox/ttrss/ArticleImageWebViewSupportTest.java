package org.fox.ttrss;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.ArticleImageWebViewSupport;
import org.junit.Test;

/**
 * ArticleImageWebViewSupport の単体テスト。
 */
public class ArticleImageWebViewSupportTest {

	@Test
	public void buildImageCssIncludesMarginFallbackAndExclusions() {
		String css = ArticleImageWebViewSupport.buildImageCss(24);

		assertTrue(css.contains("img:not(.fm-gigaviewer-thumb-img):not(.fm-ynjn-thumb-img):not(.fm-comici-thumb-img):not(.fm-fanbox-card-thumb):not(.fm-newsdig-poster):not(.fm-reddit-icon):not(.fm-ganganonline-thumb-img), picture, canvas {"));
		assertTrue(css.contains("max-width: 100% !important;"));
		assertTrue(css.contains("max-width: min(100%, calc(100vw - 48px)) !important;"));
		assertTrue(css.contains("height: auto !important;"));
		assertTrue(css.contains("min-width: 0 !important;"));
		assertTrue(css.contains("box-sizing: border-box;"));

		assertFalse(css.contains("iframe"));

		assertTrue(css.contains("svg { max-width: 100%; height: auto; }"));
		assertTrue(css.contains("figure { max-width: 100% !important; margin-left: 0; margin-right: 0; box-sizing: border-box; }"));
		assertTrue(css.contains("div, p, section, article, aside, main, header, footer, blockquote { max-width: 100%; box-sizing: border-box; }"));
		assertTrue(css.contains("pre { max-width: 100%; overflow-x: auto; box-sizing: border-box; }"));
	}

	@Test
	public void buildImageCssClampsZeroAndNegativeMarginsToViewportWidth() {
		String zeroCss = ArticleImageWebViewSupport.buildImageCss(0);
		assertTrue(zeroCss.contains("max-width: min(100%, 100vw) !important;"));
		assertFalse(zeroCss.contains("calc(100vw - "));

		String negativeCss = ArticleImageWebViewSupport.buildImageCss(-8);
		assertTrue(negativeCss.contains("max-width: min(100%, 100vw) !important;"));
		assertFalse(negativeCss.contains("calc(100vw - -"));
		assertFalse(negativeCss.contains("calc(100vw - "));
	}
}
