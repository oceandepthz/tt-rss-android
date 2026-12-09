package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.YnjnWebViewSupport;
import org.junit.Test;

/**
 * YnjnWebViewSupport の単体テスト。
 */
public class YnjnWebViewSupportTest {

	@Test
	public void nullEmptyAndPlainArticleReturnNone() {
		YnjnWebViewSupport.Detection nullRes = YnjnWebViewSupport.detect(null);
		assertFalse(nullRes.hasEpisodeMarkup());
		assertFalse(nullRes.hasGrid4x4Scramble());

		YnjnWebViewSupport.Detection emptyRes = YnjnWebViewSupport.detect("");
		assertFalse(emptyRes.hasEpisodeMarkup());
		assertFalse(emptyRes.hasGrid4x4Scramble());

		String plainHtml = "<p>通常の記事です。</p><img src=\"https://example.com/photo.jpg\" alt=\"写真\">";
		YnjnWebViewSupport.Detection plainRes = YnjnWebViewSupport.detect(plainHtml);
		assertFalse(plainRes.hasEpisodeMarkup());
		assertFalse(plainRes.hasGrid4x4Scramble());
	}

	@Test
	public void plainTextMentioningKeywordsIsNotFalsePositive() {
		String textHtml = "<p>ヤンジャン＋の fm-ynjn-img や data-fm-ynjn-scramble についての解説記事です。</p>";
		YnjnWebViewSupport.Detection result = YnjnWebViewSupport.detect(textHtml);

		assertFalse(result.hasEpisodeMarkup());
		assertFalse(result.hasGrid4x4Scramble());
	}

	@Test
	public void grid4x4EpisodeHtmlIsDetectedWithBothFlags() {
		String html = "<div class=\"fm-ynjn-episode\">"
				+ "<div class=\"fm-ynjn-header\"><h3 class=\"fm-ynjn-series\">作品名</h3></div>"
				+ "<div class=\"fm-ynjn-pages\">"
				+ "<figure class=\"fm-ynjn-page\" data-fm-ynjn-page=\"1\">"
				+ "<img class=\"fm-ynjn-img\" src=\"https://public.ynjn.jp/web_page/1.webp\" "
				+ "alt=\"ページ 1\" width=\"850\" height=\"1200\" data-fm-ynjn-scramble=\"grid4x4\" "
				+ "loading=\"lazy\" referrerpolicy=\"no-referrer\" data-fm-ynjn-attached=\"1\">"
				+ "</figure></div></div>";

		YnjnWebViewSupport.Detection result = YnjnWebViewSupport.detect(html);
		assertTrue(result.hasEpisodeMarkup());
		assertTrue(result.hasGrid4x4Scramble());
	}

	@Test
	public void nonScrambleAndUnavailableEpisodesEnableCssWithoutJs() {
		String plainEpisodeHtml = "<div class=\"fm-ynjn-episode\">"
				+ "<figure class=\"fm-ynjn-page\">"
				+ "<img class=\"fm-ynjn-img\" src=\"https://public.ynjn.jp/web_page/plain.webp\" alt=\"ページ 1\">"
				+ "</figure></div>";
		YnjnWebViewSupport.Detection plainEpisode = YnjnWebViewSupport.detect(plainEpisodeHtml);
		assertTrue(plainEpisode.hasEpisodeMarkup());
		assertFalse(plainEpisode.hasGrid4x4Scramble());

		String unavailableHtml = "<div class=\"fm-ynjn-episode fm-ynjn-unavailable\">"
				+ "<figure class=\"fm-ynjn-thumbnail\">"
				+ "<img class=\"fm-ynjn-thumb-img\" src=\"https://public.ynjn.jp/thumb.webp\" alt=\"サムネイル\">"
				+ "</figure>"
				+ "<p class=\"fm-ynjn-notice\">このエピソードは有料・会員限定または公開対象外のため、漫画ページ画像を取得できません。</p>"
				+ "</div>";
		YnjnWebViewSupport.Detection unavailable = YnjnWebViewSupport.detect(unavailableHtml);
		assertTrue(unavailable.hasEpisodeMarkup());
		assertFalse(unavailable.hasGrid4x4Scramble());
	}

	@Test
	public void standaloneGrid4x4ImageAndOtherFormatsAreHandledAccurately() {
		String standaloneHtml = "<figure><img src=\"https://public.ynjn.jp/web_page/p1.webp\" data-fm-ynjn-scramble=\" GRID4X4 \"></figure>";
		YnjnWebViewSupport.Detection standalone = YnjnWebViewSupport.detect(standaloneHtml);
		assertFalse(standalone.hasEpisodeMarkup());
		assertTrue(standalone.hasGrid4x4Scramble());

		String otherFormatHtml = "<figure><img src=\"https://public.ynjn.jp/web_page/p2.webp\" data-fm-ynjn-scramble=\"other\"></figure>";
		YnjnWebViewSupport.Detection otherFormat = YnjnWebViewSupport.detect(otherFormatHtml);
		assertFalse(otherFormat.hasEpisodeMarkup());
		assertFalse(otherFormat.hasGrid4x4Scramble());

		String gigaViewerHtml = "<figure><img src=\"https://cdn-img.comic-days.com/public/page/1\" data-fm-gv-scramble=\"baku\"></figure>";
		YnjnWebViewSupport.Detection gigaViewer = YnjnWebViewSupport.detect(gigaViewerHtml);
		assertFalse(gigaViewer.hasEpisodeMarkup());
		assertFalse(gigaViewer.hasGrid4x4Scramble());
	}

	@Test
	public void webViewSupportResolvesOnlyExactAllowedAssetUrl() {
		assertEquals("ynjn/ynjn-renderer.js",
				YnjnWebViewSupport.resolveAssetPath(YnjnWebViewSupport.RENDERER_JS_URL));

		assertNull(YnjnWebViewSupport.resolveAssetPath(YnjnWebViewSupport.RENDERER_JS_URL + "?v=1"));
		assertNull(YnjnWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/ynjn/../secret"));
		assertNull(YnjnWebViewSupport.resolveAssetPath(
				"https://evil.example/assets/ynjn/ynjn-renderer.js"));
		assertNull(YnjnWebViewSupport.resolveAssetPath(null));
	}

	@Test
	public void webViewSupportBuildsCssAndScriptTagCorrectly() {
		String css = YnjnWebViewSupport.getYnjnCss();
		assertTrue(css.contains(".fm-ynjn-page"));
		assertTrue(css.contains("canvas.fm-ynjn-canvas"));
		assertTrue(css.contains(".fm-ynjn-thumb-img"));
		assertTrue(css.contains("max-width: 240px"));
		assertTrue(css.contains(".fm-ynjn-notice"));
		assertTrue(css.contains("max-width: 100%"));
		assertTrue(css.contains("visibility: hidden"));
		assertTrue(css.contains("max-height: 60vh"));

		String scriptTag = YnjnWebViewSupport.buildScriptTag();
		assertTrue(scriptTag.contains(YnjnWebViewSupport.RENDERER_JS_URL));
		assertTrue(scriptTag.contains("defer"));
	}
}
