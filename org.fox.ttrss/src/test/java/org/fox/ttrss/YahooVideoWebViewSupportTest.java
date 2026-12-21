package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.YahooVideoWebViewSupport;
import org.junit.Test;

/**
 * YahooVideoWebViewSupport の単体テスト。
 */
public class YahooVideoWebViewSupportTest {

	@Test
	public void nullEmptyAndPlainArticleReturnNone() {
		YahooVideoWebViewSupport.Detection nullRes = YahooVideoWebViewSupport.detect(null);
		assertFalse(nullRes.hasVideoMarkup());
		assertFalse(nullRes.hasActivePlayer());

		YahooVideoWebViewSupport.Detection emptyRes = YahooVideoWebViewSupport.detect("");
		assertFalse(emptyRes.hasVideoMarkup());
		assertFalse(emptyRes.hasActivePlayer());

		String plainHtml = "<p>通常のニュース記事です。</p><img src=\"https://example.com/photo.jpg\" alt=\"写真\">";
		YahooVideoWebViewSupport.Detection plainRes = YahooVideoWebViewSupport.detect(plainHtml);
		assertFalse(plainRes.hasVideoMarkup());
		assertFalse(plainRes.hasActivePlayer());
	}

	@Test
	public void plainTextMentioningKeywordsIsNotFalsePositive() {
		String textHtml = "<p>Yahoo!ニュースの div.yvpub-player や fm-yahoo-video についての解説記事です。</p>";
		YahooVideoWebViewSupport.Detection result = YahooVideoWebViewSupport.detect(textHtml);

		assertFalse(result.hasVideoMarkup());
		assertFalse(result.hasActivePlayer());
	}

	@Test
	public void validPlaceholderIsDetectedWithBothFlags() {
		String html = "<div class=\"yvpub-player\" "
				+ "data-contentid=\"29173923\" "
				+ "data-shannonid=\"9fa3c67ca9b8cd3d0086f0cee4c393af211df84b\" "
				+ "data-width=\"640\" "
				+ "data-height=\"360\" "
				+ "data-propertyname=\"jp_news\" "
				+ "data-recommend=\"0\" "
				+ "data-autostart=\"1\" "
				+ "data-repeat=\"0\" "
				+ "data-mute=\"1\" "
				+ "data-ds=\"88946_529602\" "
				+ "data-afc=\"0\"></div>";

		YahooVideoWebViewSupport.Detection result = YahooVideoWebViewSupport.detect(html);
		assertTrue(result.hasVideoMarkup());
		assertTrue(result.hasActivePlayer());
	}

	@Test
	public void detectsValidPlaceholderEvenAfterInvalidOne() {
		String html = "<div class=\"yvpub-player\" data-contentid=\"invalid\" data-shannonid=\"../bad\"></div>"
				+ "<div class=\"yvpub-player\" data-contentid=\"29182503\" "
				+ "data-shannonid=\"2957d2f63eb4b504a6d9bc0f1eb50a06a9ffc1ed\"></div>";

		YahooVideoWebViewSupport.Detection result = YahooVideoWebViewSupport.detect(html);
		assertTrue(result.hasVideoMarkup());
		assertTrue(result.hasActivePlayer());
	}

	@Test
	public void invalidOrIncompletePlaceholdersFailClosed() {
		String[] cases = new String[] {
				// XSS 混入
				"<div class=\"yvpub-player\" data-contentid=\"29173923&quot;&gt;&lt;script&gt;\" data-shannonid=\"9fa3c67ca9b8cd3d0086f0cee4c393af211df84b\"></div>",
				// パストラバーサル
				"<div class=\"yvpub-player\" data-contentid=\"29173923\" data-shannonid=\"../../etc/passwd\"></div>",
				// 空文字
				"<div class=\"yvpub-player\" data-contentid=\"\" data-shannonid=\"abc123\"></div>",
				"<div class=\"yvpub-player\" data-contentid=\"12345\" data-shannonid=\"\"></div>",
				// 前後空白
				"<div class=\"yvpub-player\" data-contentid=\" 29173923 \" data-shannonid=\"abc123\"></div>",
				"<div class=\"yvpub-player\" data-contentid=\"29173923\" data-shannonid=\" abc123\"></div>",
				// 桁超過
				"<div class=\"yvpub-player\" data-contentid=\"123456789012345678901\" data-shannonid=\"abc123\"></div>",
				// 必須属性の片側欠落
				"<div class=\"yvpub-player\" data-contentid=\"29173923\"></div>",
				"<div class=\"yvpub-player\" data-shannonid=\"9fa3c67ca9b8cd3d0086f0cee4c393af211df84b\"></div>",
				// div 以外のタグ
				"<span class=\"yvpub-player\" data-contentid=\"29173923\" data-shannonid=\"9fa3c67ca9b8cd3d0086f0cee4c393af211df84b\"></span>"
		};

		for (String html : cases) {
			YahooVideoWebViewSupport.Detection result = YahooVideoWebViewSupport.detect(html);
			assertFalse("Should not mark video markup for: " + html, result.hasVideoMarkup());
			assertFalse("Should fail closed for: " + html, result.hasActivePlayer());
		}
	}

	@Test
	public void convertedIframeOnlyEnablesCssWithoutJs() {
		String html = "<iframe class=\"fm-yahoo-video\" src=\"https://s.yimg.jp/images/yvpub/player/vamos/ply/bar/pc/player.html?contentid=29173923\"></iframe>";
		YahooVideoWebViewSupport.Detection result = YahooVideoWebViewSupport.detect(html);

		assertTrue(result.hasVideoMarkup());
		assertFalse(result.hasActivePlayer());
	}

	@Test
	public void webViewSupportResolvesOnlyExactAllowedAssetUrl() {
		assertEquals("yahoo/yahoo-video-renderer.js",
				YahooVideoWebViewSupport.resolveAssetPath(YahooVideoWebViewSupport.RENDERER_JS_URL));

		assertNull(YahooVideoWebViewSupport.resolveAssetPath(YahooVideoWebViewSupport.RENDERER_JS_URL + "?v=1"));
		assertNull(YahooVideoWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/yahoo/../secret"));
		assertNull(YahooVideoWebViewSupport.resolveAssetPath(
				"https://evil.example/assets/yahoo/yahoo-video-renderer.js"));
		assertNull(YahooVideoWebViewSupport.resolveAssetPath(null));
	}

	@Test
	public void webViewSupportBuildsCssAndScriptTagCorrectly() {
		String css = YahooVideoWebViewSupport.getYahooVideoCss();
		assertTrue(css.contains("iframe.fm-yahoo-video"));
		assertTrue(css.contains("aspect-ratio: 16 / 9"));
		assertTrue(css.contains("width: 100%"));
		assertTrue(css.contains("border: 0"));

		String scriptTag = YahooVideoWebViewSupport.buildScriptTag();
		assertTrue(scriptTag.contains(YahooVideoWebViewSupport.RENDERER_JS_URL));
		assertTrue(scriptTag.contains("defer"));
	}
}
