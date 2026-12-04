package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.GigaViewerWebViewSupport;
import org.junit.Test;

/**
 * GigaViewerWebViewSupport の単体テスト。
 */
public class GigaViewerWebViewSupportTest {

	@Test
	public void nullEmptyAndPlainArticleReturnNone() {
		GigaViewerWebViewSupport.Detection nullRes = GigaViewerWebViewSupport.detect(null);
		assertFalse(nullRes.hasEpisodeMarkup());
		assertFalse(nullRes.hasBakuScramble());

		GigaViewerWebViewSupport.Detection emptyRes = GigaViewerWebViewSupport.detect("");
		assertFalse(emptyRes.hasEpisodeMarkup());
		assertFalse(emptyRes.hasBakuScramble());

		String plainHtml = "<p>通常の記事です。</p><img src=\"https://example.com/photo.jpg\" alt=\"写真\">";
		GigaViewerWebViewSupport.Detection plainRes = GigaViewerWebViewSupport.detect(plainHtml);
		assertFalse(plainRes.hasEpisodeMarkup());
		assertFalse(plainRes.hasBakuScramble());
	}

	@Test
	public void plainTextMentioningKeywordsIsNotFalsePositive() {
		String textHtml = "<p>GigaViewer の fm-gigaviewer-img や data-fm-gv-scramble についての解説記事です。</p>";
		GigaViewerWebViewSupport.Detection result = GigaViewerWebViewSupport.detect(textHtml);

		assertFalse(result.hasEpisodeMarkup());
		assertFalse(result.hasBakuScramble());
	}

	@Test
	public void bakuEpisodeHtmlIsDetectedWithBothFlags() {
		String html = "<div class=\"fm-gigaviewer-episode\">"
				+ "<div class=\"fm-gigaviewer-header\"><h3 class=\"fm-gigaviewer-series\">作品名</h3></div>"
				+ "<div class=\"fm-gigaviewer-pages\">"
				+ "<figure class=\"fm-gigaviewer-page\" data-fm-gv-page=\"1\">"
				+ "<img class=\"fm-gigaviewer-img\" src=\"https://cdn-img.comic-days.com/public/page/1\" "
				+ "alt=\"ページ 1\" width=\"1125\" height=\"1600\" data-fm-gv-scramble=\"baku\" "
				+ "loading=\"lazy\" referrerpolicy=\"no-referrer\" data-fm-gv-attached=\"1\">"
				+ "</figure></div></div>";

		GigaViewerWebViewSupport.Detection result = GigaViewerWebViewSupport.detect(html);
		assertTrue(result.hasEpisodeMarkup());
		assertTrue(result.hasBakuScramble());
	}

	@Test
	public void nonScrambleAndUnavailableEpisodesEnableCssWithoutJs() {
		String plainEpisodeHtml = "<div class=\"fm-gigaviewer-episode\">"
				+ "<figure class=\"fm-gigaviewer-page\">"
				+ "<img class=\"fm-gigaviewer-img\" src=\"https://cdn.example.test/page1.jpg\" alt=\"ページ 1\">"
				+ "</figure></div>";
		GigaViewerWebViewSupport.Detection plainEpisode = GigaViewerWebViewSupport.detect(plainEpisodeHtml);
		assertTrue(plainEpisode.hasEpisodeMarkup());
		assertFalse(plainEpisode.hasBakuScramble());

		String unavailableHtml = "<div class=\"fm-gigaviewer-episode fm-gigaviewer-unavailable\">"
				+ "<p class=\"fm-gigaviewer-notice\">このエピソードは有料または公開終了のため、漫画ページ画像を取得できません。</p>"
				+ "</div>";
		GigaViewerWebViewSupport.Detection unavailable = GigaViewerWebViewSupport.detect(unavailableHtml);
		assertTrue(unavailable.hasEpisodeMarkup());
		assertFalse(unavailable.hasBakuScramble());
	}

	@Test
	public void standaloneBakuImageAndCaseInsensitiveValueAreDetected() {
		String html = "<figure><img src=\"https://cdn.example.test/p1.jpg\" data-fm-gv-scramble=\" BAKU \"></figure>";
		GigaViewerWebViewSupport.Detection result = GigaViewerWebViewSupport.detect(html);

		assertFalse(result.hasEpisodeMarkup());
		assertTrue(result.hasBakuScramble());
	}

	@Test
	public void webViewSupportResolvesOnlyExactAllowedAssetUrl() {
		assertEquals("gigaviewer/gigaviewer-renderer.js",
				GigaViewerWebViewSupport.resolveAssetPath(GigaViewerWebViewSupport.RENDERER_JS_URL));

		assertNull(GigaViewerWebViewSupport.resolveAssetPath(GigaViewerWebViewSupport.RENDERER_JS_URL + "?v=1"));
		assertNull(GigaViewerWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/gigaviewer/../secret"));
		assertNull(GigaViewerWebViewSupport.resolveAssetPath(
				"https://evil.example/assets/gigaviewer/gigaviewer-renderer.js"));
		assertNull(GigaViewerWebViewSupport.resolveAssetPath(null));
	}

	@Test
	public void webViewSupportBuildsCssAndScriptTagCorrectly() {
		String css = GigaViewerWebViewSupport.getGigaViewerCss();
		assertTrue(css.contains(".fm-gigaviewer-page"));
		assertTrue(css.contains("canvas.fm-gigaviewer-canvas"));
		assertTrue(css.contains("max-width: 100%"));
		assertTrue(css.contains("visibility: hidden"));

		String scriptTag = GigaViewerWebViewSupport.buildScriptTag();
		assertTrue(scriptTag.contains(GigaViewerWebViewSupport.RENDERER_JS_URL));
		assertTrue(scriptTag.contains("defer"));
	}
}
