package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.ArticleVideoWebViewSupport;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.junit.Test;

/**
 * ArticleVideoWebViewSupport の単体テスト。
 */
public class ArticleVideoWebViewSupportTest {

	@Test
	public void nullEmptyAndPlainArticleAreUnchanged() {
		ArticleVideoWebViewSupport.Result nullRes = ArticleVideoWebViewSupport.process(null);
		assertFalse(nullRes.hasVideo());
		assertEquals("", nullRes.getHtml());

		ArticleVideoWebViewSupport.Result emptyRes = ArticleVideoWebViewSupport.process("");
		assertFalse(emptyRes.hasVideo());
		assertEquals("", emptyRes.getHtml());

		String plainHtml = "<p>通常の記事です。</p><img src=\"https://example.com/photo.jpg\" alt=\"写真\">";
		ArticleVideoWebViewSupport.Result plainRes = ArticleVideoWebViewSupport.process(plainHtml);
		assertFalse(plainRes.hasVideo());
		assertEquals(plainHtml, plainRes.getHtml());

		// テキストとして &lt;video や説明文が含まれていても実要素が無ければスキップされること
		String escapedHtml = "<p>HTML では &lt;video controls&gt; タグを使って動画を埋め込みます。</p>";
		ArticleVideoWebViewSupport.Result escapedRes = ArticleVideoWebViewSupport.process(escapedHtml);
		assertFalse(escapedRes.hasVideo());
		assertEquals(escapedHtml, escapedRes.getHtml());
	}

	@Test
	public void issue7VideoHtmlGetsPreloadMetadataAndPreservesAttributes() {
		String html = "<div class=\"list_box type_tweet impl_profile\" data-index=\"0\">"
				+ "<span class=\"name\"><a class=\"user_link\" href=\"https://x.com/htn_rk\">"
				+ "<img class=\"lzpk\" src=\"https://pbs.twimg.com/profile_images/1874770805428772864/xSfpzKuU_normal.jpg\" "
				+ "referrerpolicy=\"no-referrer\" loading=\"lazy\">"
				+ "</a></span>"
				+ "<div class=\"list_photo_box\">"
				+ "<video controls=\"controls\" playsinline=\"playsinline\" style=\"width:500px;height:281.25px\">"
				+ "<source src=\"https://video.twimg.com/amplify_video/2127768248913743872/vid/avc1/1280x720/sWU_ZlNRlAY5tt4i.mp4\" type=\"video/mp4\">"
				+ "</video>"
				+ "</div></div>";

		ArticleVideoWebViewSupport.Result result = ArticleVideoWebViewSupport.process(html);
		assertTrue(result.hasVideo());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		Element video = doc.selectFirst("video");
		assertNotNull(video);
		assertEquals("metadata", video.attr("preload"));
		assertEquals("controls", video.attr("controls"));
		assertEquals("playsinline", video.attr("playsinline"));
		assertEquals("width:500px;height:281.25px", video.attr("style"));

		Element source = video.selectFirst("source");
		assertNotNull(source);
		assertEquals(
				"https://video.twimg.com/amplify_video/2127768248913743872/vid/avc1/1280x720/sWU_ZlNRlAY5tt4i.mp4",
				source.attr("src"));
		assertEquals("video/mp4", source.attr("type"));

		Element img = doc.selectFirst("img");
		assertNotNull(img);
		assertEquals("no-referrer", img.attr("referrerpolicy"));
	}

	@Test
	public void videoWithDirectSrcGetsPreloadAndPlaysinline() {
		String html = "<video src=\"https://example.test/movie.mp4\" controls></video>";

		ArticleVideoWebViewSupport.Result result = ArticleVideoWebViewSupport.process(html);
		assertTrue(result.hasVideo());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		Element video = doc.selectFirst("video");
		assertNotNull(video);
		assertEquals("https://example.test/movie.mp4", video.attr("src"));
		assertEquals("metadata", video.attr("preload"));
		assertTrue(video.hasAttr("playsinline"));
		assertTrue(video.hasAttr("controls"));
	}

	@Test
	public void existingPreloadAttributeIsPreserved() {
		String html = "<video src=\"https://example.test/a.mp4\" preload=\"none\" playsinline></video>"
				+ "<video src=\"https://example.test/b.mp4\" preload=\"auto\"></video>";

		ArticleVideoWebViewSupport.Result result = ArticleVideoWebViewSupport.process(html);
		assertTrue(result.hasVideo());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		Elements videos = doc.select("video");
		assertEquals(2, videos.size());
		assertEquals("none", videos.get(0).attr("preload"));
		assertTrue(videos.get(0).hasAttr("playsinline"));
		assertEquals("auto", videos.get(1).attr("preload"));
		assertTrue(videos.get(1).hasAttr("playsinline"));
	}

	@Test
	public void mixedIframesReceiveStrictOriginReferrerPolicyWithoutOverridingExisting() {
		String html = "<video controls><source src=\"https://video.twimg.com/sample.mp4\" type=\"video/mp4\"></video>"
				+ "<iframe src=\"https://www.youtube.com/embed/dQw4w9WgXcQ\"></iframe>"
				+ "<iframe src=\"https://example.test/embed\" referrerpolicy=\"no-referrer\"></iframe>";

		ArticleVideoWebViewSupport.Result result = ArticleVideoWebViewSupport.process(html);
		assertTrue(result.hasVideo());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		Elements iframes = doc.select("iframe");
		assertEquals(2, iframes.size());
		assertEquals("strict-origin-when-cross-origin", iframes.get(0).attr("referrerpolicy"));
		assertEquals("no-referrer", iframes.get(1).attr("referrerpolicy"));
	}

	@Test
	public void preCodeFormattingIsPreservedWhenVideoExists() {
		String codeContent = "line1\n    line2\n";
		String html = "<video src=\"https://example.test/movie.mp4\" controls></video>"
				+ "<pre><code>" + codeContent + "</code></pre>";

		ArticleVideoWebViewSupport.Result result = ArticleVideoWebViewSupport.process(html);
		assertTrue(result.hasVideo());

		Document doc = Jsoup.parseBodyFragment(result.getHtml());
		doc.outputSettings().prettyPrint(false);
		Element code = doc.selectFirst("pre > code");
		assertNotNull(code);
		assertEquals(codeContent, code.wholeText());
	}

	@Test
	public void referrerMetaTagAndVideoCssAreBuiltCorrectly() {
		assertEquals("<meta name=\"referrer\" content=\"same-origin\">",
				ArticleVideoWebViewSupport.buildReferrerMetaTag());

		String css = ArticleVideoWebViewSupport.getVideoCss();
		assertTrue(css.contains("max-width: 100% !important"));
		assertTrue(css.contains("height: auto !important"));
		assertTrue(css.contains("background-color: #000"));
	}
}
