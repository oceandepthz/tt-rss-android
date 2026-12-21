package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.fox.ttrss.util.MermaidWebViewSupport;
import org.fox.ttrss.util.NewsdigVideoWebViewSupport;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * NewsdigVideoWebViewSupport の単体テスト。
 */
public class NewsdigVideoWebViewSupportTest {

	private static final String TEST_MEDIA_ID = "bc5f7521561741a0a583898d37541dc6";
	private static final String TEST_MEDIA_ID_2 = "392f033256364b3190b44f2dafcc5ecc";
	private static final String TEST_ARTICLE_ID = "3156557";
	private static final String TEST_HLS_URL =
			"https://manifest.streaks.jp/v6/tbsnews-prod/manifest.m3u8?token=abc";

	private interface MockResponder {
		NewsdigVideoWebViewSupport.HttpResult respond(
				String method,
				String url,
				Map<String, String> headers,
				int maxBytes) throws IOException;
	}

	private static final class MockHttpTransport implements NewsdigVideoWebViewSupport.HttpTransport {
		final AtomicBoolean cancelled = new AtomicBoolean(false);
		final List<String> requestedMethods = new ArrayList<>();
		final List<String> requestedUrls = new ArrayList<>();
		final List<Map<String, String>> requestedHeaders = new ArrayList<>();
		private final MockResponder responder;

		MockHttpTransport(MockResponder responder) {
			this.responder = responder;
		}

		@Override
		public NewsdigVideoWebViewSupport.HttpResult request(
				String method,
				String url,
				Map<String, String> headers,
				int maxBytes) throws IOException {
			requestedMethods.add(method);
			requestedUrls.add(url);
			requestedHeaders.add(headers);
			return responder.respond(method, url, headers, maxBytes);
		}

		@Override
		public void cancelAll() {
			cancelled.set(true);
		}
	}

	private static byte[] utf8(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	private static JsonObject parseJson(NewsdigVideoWebViewSupport.EndpointResponse response) {
		return JsonParser.parseString(new String(response.getBody(), StandardCharsets.UTF_8))
				.getAsJsonObject();
	}

	@Test
	public void detectSkipsPlainAndEmptyArticles() {
		assertFalse(NewsdigVideoWebViewSupport.detect(null).hasVideoMarkup());
		assertFalse(NewsdigVideoWebViewSupport.detect("").hasActivePlayer());

		String plain = "<p>通常の記事本文です。</p><iframe src=\"https://www.youtube-nocookie.com/embed/abc\"></iframe>";
		NewsdigVideoWebViewSupport.ProcessResult result = NewsdigVideoWebViewSupport.process(plain);
		assertEquals(plain, result.getHtml());
		assertFalse(result.getDetection().hasVideoMarkup());
		assertFalse(result.getDetection().hasActivePlayer());
	}

	@Test
	public void detectAndProcessNewPlaceholderVariants() {
		String htmlWithPosterAndArticleId =
				"<div class=\"fm-newsdig-video\" data-fm-newsdig-media-id=\"" + TEST_MEDIA_ID
						+ "\" data-fm-newsdig-article-id=\"" + TEST_ARTICLE_ID + "\">"
						+ "<img class=\"fm-newsdig-poster\" src=\"https://newsdig.ismcdn.jp/poster.jpg\">"
						+ "<span class=\"fm-newsdig-play-badge\" aria-hidden=\"true\"></span>"
						+ "</div>";
		NewsdigVideoWebViewSupport.ProcessResult res1 =
				NewsdigVideoWebViewSupport.process(htmlWithPosterAndArticleId);
		assertEquals(htmlWithPosterAndArticleId, res1.getHtml());
		assertTrue(res1.getDetection().hasVideoMarkup());
		assertTrue(res1.getDetection().hasActivePlayer());
		assertEquals(Collections.singletonList(TEST_MEDIA_ID), res1.getDetection().getMediaIds());
		assertEquals(Collections.singletonList(TEST_ARTICLE_ID), res1.getDetection().getArticleIds());

		// article_id および poster が省略されたケース（/articles/withbloomberg/ 等）
		String htmlWithoutArticleId =
				"<div class=\"fm-newsdig-video\" data-fm-newsdig-media-id=\"" + TEST_MEDIA_ID_2 + "\"></div>";
		NewsdigVideoWebViewSupport.Detection det2 = NewsdigVideoWebViewSupport.detect(htmlWithoutArticleId);
		assertTrue(det2.hasActivePlayer());
		assertEquals(Collections.singletonList(TEST_MEDIA_ID_2), det2.getMediaIds());
		assertTrue(det2.getArticleIds().isEmpty());

		// 不正 ID のみのプレースホルダは activePlayer にならない
		String invalidHtml =
				"<div class=\"fm-newsdig-video\" data-fm-newsdig-media-id=\"bad!id\" "
						+ "data-fm-newsdig-article-id=\"abc\"></div>";
		NewsdigVideoWebViewSupport.Detection det3 = NewsdigVideoWebViewSupport.detect(invalidHtml);
		assertTrue(det3.hasVideoMarkup());
		assertFalse(det3.hasActivePlayer());
	}

	@Test
	public void processRewritesLegacyEmbedIframesAndPreservesPreAndOtherIframes() {
		String html = "<pre><code>line1\n    line2</code></pre>"
				+ "<div class=\"embed-responsive\">"
				+ "<iframe width=\"640\" height=\"360\" "
				+ "src=\"https://newsdig.tbs.co.jp/articles/embed/3156557?display=1\"></iframe>"
				+ "</div>"
				+ "<div class=\"embed-responsive\">"
				+ "<iframe src=\"https://newsdig.tbs.co.jp/articles/embed/3080818\"></iframe>"
				+ "<p class=\"caption\">補足テキスト</p>"
				+ "</div>"
				+ "<iframe src=\"https://www.youtube-nocookie.com/embed/abcdefghijk\"></iframe>";

		NewsdigVideoWebViewSupport.ProcessResult result = NewsdigVideoWebViewSupport.process(html);
		String out = result.getHtml();

		assertTrue(result.getDetection().hasVideoMarkup());
		assertTrue(result.getDetection().hasActivePlayer());
		assertEquals(2, result.getDetection().getArticleIds().size());
		assertTrue(result.getDetection().getArticleIds().contains("3156557"));
		assertTrue(result.getDetection().getArticleIds().contains("3080818"));

		// 単一子要素ラッパーは除去され、複数子要素ラッパーは維持される
		assertTrue(out.contains("data-fm-newsdig-article-id=\"3156557\""));
		assertTrue(out.contains("data-fm-newsdig-article-id=\"3080818\""));
		assertTrue(out.contains("<p class=\"caption\">補足テキスト</p>"));
		assertFalse(out.contains("newsdig.tbs.co.jp/articles/embed/"));
		// 他ドメイン iframe および <pre><code> の改行・インデントは保持される
		assertTrue(out.contains("https://www.youtube-nocookie.com/embed/abcdefghijk"));
		assertTrue(out.contains("<pre><code>line1\n    line2</code></pre>"));
	}

	@Test
	public void validatesMediaIdArticleIdAndEmbedSrc() {
		assertTrue(NewsdigVideoWebViewSupport.isValidMediaId(TEST_MEDIA_ID));
		assertTrue(NewsdigVideoWebViewSupport.isValidMediaId("abcd_1234-XYZ"));
		assertFalse(NewsdigVideoWebViewSupport.isValidMediaId(null));
		assertFalse(NewsdigVideoWebViewSupport.isValidMediaId("short"));
		assertFalse(NewsdigVideoWebViewSupport.isValidMediaId("bad!media-id"));
		assertFalse(NewsdigVideoWebViewSupport.isValidMediaId("a".repeat(129)));

		assertTrue(NewsdigVideoWebViewSupport.isValidArticleId("1"));
		assertTrue(NewsdigVideoWebViewSupport.isValidArticleId("123456789012"));
		assertFalse(NewsdigVideoWebViewSupport.isValidArticleId(null));
		assertFalse(NewsdigVideoWebViewSupport.isValidArticleId(""));
		assertFalse(NewsdigVideoWebViewSupport.isValidArticleId("1234567890123"));
		assertFalse(NewsdigVideoWebViewSupport.isValidArticleId("3156557/extra"));

		assertEquals("3156557", NewsdigVideoWebViewSupport.extractEmbedArticleId(
				"https://newsdig.tbs.co.jp/articles/embed/3156557"));
		assertEquals("3156557", NewsdigVideoWebViewSupport.extractEmbedArticleId(
				"https://newsdig.tbs.co.jp/articles/embed/3156557?autoplay=1#top"));
		assertNull(NewsdigVideoWebViewSupport.extractEmbedArticleId(
				"http://newsdig.tbs.co.jp/articles/embed/3156557"));
		assertNull(NewsdigVideoWebViewSupport.extractEmbedArticleId(
				"https://evil.example/articles/embed/3156557"));
		assertNull(NewsdigVideoWebViewSupport.extractEmbedArticleId(
				"https://newsdig.tbs.co.jp/articles/embed/3156557/extra"));
		assertNull(NewsdigVideoWebViewSupport.extractEmbedArticleId(
				"https://newsdig.tbs.co.jp/articles/embed/3156557\n"));
	}

	@Test
	public void normalizesPosterUrlsAndRejectsDangerousSchemes() {
		assertEquals(
				"https://newsdig.ismcdn.jp/mwimgs/a/a/680w/img.jpg",
				NewsdigVideoWebViewSupport.normalizePosterUrl("https://newsdig.ismcdn.jp/mwimgs/a/a/680w/img.jpg"));
		assertEquals(
				"http://example.com/poster.jpg",
				NewsdigVideoWebViewSupport.normalizePosterUrl("http://example.com/poster.jpg"));
		assertEquals(
				"https://newsdig.tbs.co.jp/mwimgs/a/a/680w/img.jpg",
				NewsdigVideoWebViewSupport.normalizePosterUrl("/mwimgs/a/a/680w/img.jpg"));

		assertEquals("", NewsdigVideoWebViewSupport.normalizePosterUrl(null));
		assertEquals("", NewsdigVideoWebViewSupport.normalizePosterUrl(""));
		assertEquals("", NewsdigVideoWebViewSupport.normalizePosterUrl("//evil.example/a.jpg"));
		assertEquals("", NewsdigVideoWebViewSupport.normalizePosterUrl("javascript:alert(1)"));
		assertEquals("", NewsdigVideoWebViewSupport.normalizePosterUrl("data:image/png;base64,AAAA"));
		assertEquals("", NewsdigVideoWebViewSupport.normalizePosterUrl("https://user:pass@newsdig.tbs.co.jp/a.jpg"));
		assertEquals("", NewsdigVideoWebViewSupport.normalizePosterUrl("https://newsdig.tbs.co.jp/a b.jpg"));
		assertEquals("", NewsdigVideoWebViewSupport.normalizePosterUrl("https://newsdig.tbs.co.jp/a\\b.jpg"));
	}

	@Test
	public void extractsEmbedMetaAndFallsBackAcrossInvalidCandidates() {
		String html = "<html><body>"
				+ "<div class=\"article-header-video\" data-mw-play-id=\"bad\"></div>"
				+ "<div class=\"article-header-video\" data-mw-play-id=\"" + TEST_MEDIA_ID + "\">"
				+ "<video poster=\"/mwimgs/a/a/680w/img_test.jpg\"></video>"
				+ "</div></body></html>";
		NewsdigVideoWebViewSupport.EmbedMeta meta = NewsdigVideoWebViewSupport.extractEmbedMeta(html);
		assertNotNull(meta);
		assertEquals(TEST_MEDIA_ID, meta.getMediaId());
		assertEquals("https://newsdig.tbs.co.jp/mwimgs/a/a/680w/img_test.jpg", meta.getPoster());

		assertNull(NewsdigVideoWebViewSupport.extractEmbedMeta(""));
		assertNull(NewsdigVideoWebViewSupport.extractEmbedMeta("<div class=\"article-header-video\"></div>"));
		assertNull(NewsdigVideoWebViewSupport.extractEmbedMeta(
				"<div class=\"article-header-video\" data-mw-play-id=\"x\"></div>"));
	}

	@Test
	public void extractsHttpsHlsUrlFromStreaksResponse() {
		String json = "{\"sources\":["
				+ "{\"type\":\"application/x-mpegURL\",\"src\":\"http://insecure.example/a.m3u8\"},"
				+ "{\"type\":\"video/mp4\",\"src\":\"https://cdn.example/a.mp4\"},"
				+ "{\"type\":\"application/x-mpegURL\",\"src\":\"" + TEST_HLS_URL + "\"}"
				+ "]}";
		assertEquals(TEST_HLS_URL, NewsdigVideoWebViewSupport.extractHlsUrl(utf8(json)));

		// type が空でも .m3u8 を含む https:// URL を許容する
		String byExtension = "{\"sources\":[{\"src\":\"https://manifest.streaks.jp/stream.m3u8\"}]}";
		assertEquals(
				"https://manifest.streaks.jp/stream.m3u8",
				NewsdigVideoWebViewSupport.extractHlsUrl(utf8(byExtension)));

		assertNull(NewsdigVideoWebViewSupport.extractHlsUrl(utf8("not-json")));
		assertNull(NewsdigVideoWebViewSupport.extractHlsUrl(utf8("{\"sources\":[]}")));
		assertNull(NewsdigVideoWebViewSupport.extractHlsUrl(utf8(
				"{\"sources\":[{\"type\":\"application/x-mpegURL\",\"src\":\"javascript:alert(1)\"}]}")));
		assertNull(NewsdigVideoWebViewSupport.extractHlsUrl(utf8(
				"{\"sources\":[{\"type\":\"application/x-mpegURL\",\"src\":\"https://user:pw@cdn.example/a.m3u8\"}]}")));
	}

	@Test
	public void sessionPerformsTwoStepResolutionAndSendsStreaksApiKey() {
		NewsdigVideoWebViewSupport.Detection detection = new NewsdigVideoWebViewSupport.Detection(
				true,
				true,
				Collections.<String>emptyList(),
				Collections.singletonList(TEST_ARTICLE_ID));
		MockHttpTransport transport = new MockHttpTransport((method, url, headers, maxBytes) -> {
			if (url.equals(NewsdigVideoWebViewSupport.EMBED_BASE_URL + TEST_ARTICLE_ID)) {
				String embedHtml = "<div class=\"article-header-video\" data-mw-play-id=\"" + TEST_MEDIA_ID + "\">"
						+ "<video poster=\"/mwimgs/p.jpg\"></video></div>";
				return new NewsdigVideoWebViewSupport.HttpResult(200, "text/html", utf8(embedHtml), "");
			}
			if (url.equals(NewsdigVideoWebViewSupport.STREAKS_API_BASE_URL + TEST_MEDIA_ID)) {
				assertEquals(NewsdigVideoWebViewSupport.STREAKS_API_KEY, headers.get("X-Streaks-Api-Key"));
				String playbackJson = "{\"sources\":[{\"type\":\"application/x-mpegURL\",\"src\":\""
						+ TEST_HLS_URL + "\"}]}";
				return new NewsdigVideoWebViewSupport.HttpResult(200, "application/json", utf8(playbackJson), "");
			}
			throw new AssertionError("予期しない URL: " + url);
		});

		NewsdigVideoWebViewSupport.Session session =
				NewsdigVideoWebViewSupport.Session.createForTest(detection, transport);
		String token = session.getSessionToken();

		// 解決前の media_id は記事許可リストに無いため 400
		NewsdigVideoWebViewSupport.EndpointResponse prePlayback =
				session.handlePlaybackRequest(token, TEST_MEDIA_ID);
		assertEquals(400, prePlayback.getStatusCode());
		assertEquals(0, transport.requestedUrls.size());

		// Step 1: /newsdig/embed 解決成功
		NewsdigVideoWebViewSupport.EndpointResponse embedRes =
				session.handleEmbedRequest(token, TEST_ARTICLE_ID);
		assertEquals(200, embedRes.getStatusCode());
		JsonObject embedJson = parseJson(embedRes);
		assertTrue(embedJson.get("ok").getAsBoolean());
		assertEquals(TEST_MEDIA_ID, embedJson.get("mediaId").getAsString());
		assertEquals("https://newsdig.tbs.co.jp/mwimgs/p.jpg", embedJson.get("poster").getAsString());
		assertEquals("no-store", embedRes.getHeaders().get("Cache-Control"));
		assertEquals("nosniff", embedRes.getHeaders().get("X-Content-Type-Options"));

		// Step 2: 解決済み media_id による /newsdig/playback 成功
		NewsdigVideoWebViewSupport.EndpointResponse playbackRes =
				session.handlePlaybackRequest(token, TEST_MEDIA_ID);
		assertEquals(200, playbackRes.getStatusCode());
		JsonObject playbackJson = parseJson(playbackRes);
		assertTrue(playbackJson.get("ok").getAsBoolean());
		assertEquals(TEST_HLS_URL, playbackJson.get("hlsUrl").getAsString());

		assertEquals(2, transport.requestedUrls.size());
		assertEquals(NewsdigVideoWebViewSupport.EMBED_BASE_URL + TEST_ARTICLE_ID, transport.requestedUrls.get(0));
		assertEquals(NewsdigVideoWebViewSupport.STREAKS_API_BASE_URL + TEST_MEDIA_ID, transport.requestedUrls.get(1));

		session.close();
		assertTrue(session.isClosed());
		assertTrue(transport.cancelled.get());

		// close 後は 403
		assertEquals(403, session.handleEmbedRequest(token, TEST_ARTICLE_ID).getStatusCode());
		assertEquals(403, session.handlePlaybackRequest(token, TEST_MEDIA_ID).getStatusCode());
	}

	@Test
	public void sessionEnforcesAuthAndAllowlistAndRejectsErrors() {
		NewsdigVideoWebViewSupport.Detection detection = new NewsdigVideoWebViewSupport.Detection(
				true,
				true,
				Collections.singletonList(TEST_MEDIA_ID),
				Collections.singletonList(TEST_ARTICLE_ID));
		MockHttpTransport noCallTransport = new MockHttpTransport((m, u, h, b) -> {
			throw new AssertionError("通信が発生してはならない: " + u);
		});
		NewsdigVideoWebViewSupport.Session guarded =
				NewsdigVideoWebViewSupport.Session.createForTest(detection, noCallTransport);
		String token = guarded.getSessionToken();

		assertEquals(403, guarded.handleEmbedRequest("0".repeat(32), TEST_ARTICLE_ID).getStatusCode());
		assertEquals(403, guarded.handlePlaybackRequest(null, TEST_MEDIA_ID).getStatusCode());
		assertEquals(400, guarded.handleEmbedRequest(token, "9999999").getStatusCode());
		assertEquals(400, guarded.handleEmbedRequest(token, "../etc/passwd").getStatusCode());
		assertEquals(400, guarded.handlePlaybackRequest(token, TEST_MEDIA_ID_2).getStatusCode());
		assertEquals(400, guarded.handlePlaybackRequest(token, "bad!id").getStatusCode());
		assertEquals(0, noCallTransport.requestedUrls.size());

		// 404 → not_found
		NewsdigVideoWebViewSupport.Session s404 = NewsdigVideoWebViewSupport.Session.createForTest(
				detection,
				new MockHttpTransport((m, u, h, b) ->
						new NewsdigVideoWebViewSupport.HttpResult(404, "text/html", utf8("not found"), "")));
		assertEquals("not_found", parseJson(s404.handleEmbedRequest(s404.getSessionToken(), TEST_ARTICLE_ID)).get("error").getAsString());

		// 302 → redirect_forbidden
		NewsdigVideoWebViewSupport.Session s302 = NewsdigVideoWebViewSupport.Session.createForTest(
				detection,
				new MockHttpTransport((m, u, h, b) ->
						new NewsdigVideoWebViewSupport.HttpResult(302, "", new byte[0], "")));
		assertEquals("redirect_forbidden", parseJson(s302.handlePlaybackRequest(s302.getSessionToken(), TEST_MEDIA_ID)).get("error").getAsString());

		// サイズ超過 → response_too_large
		NewsdigVideoWebViewSupport.Session sLarge = NewsdigVideoWebViewSupport.Session.createForTest(
				detection,
				new MockHttpTransport((m, u, h, b) ->
						new NewsdigVideoWebViewSupport.HttpResult(0, "", null, "response_too_large")));
		assertEquals("response_too_large", parseJson(sLarge.handlePlaybackRequest(sLarge.getSessionToken(), TEST_MEDIA_ID)).get("error").getAsString());

		// IOException → fetch_failed
		NewsdigVideoWebViewSupport.Session sIo = NewsdigVideoWebViewSupport.Session.createForTest(
				detection,
				new MockHttpTransport((m, u, h, b) -> {
					throw new IOException("timeout");
				}));
		assertEquals("fetch_failed", parseJson(sIo.handleEmbedRequest(sIo.getSessionToken(), TEST_ARTICLE_ID)).get("error").getAsString());

		// embed 200 だが data-mw-play-id 欠落 → media_not_found
		NewsdigVideoWebViewSupport.Session sNoMeta = NewsdigVideoWebViewSupport.Session.createForTest(
				detection,
				new MockHttpTransport((m, u, h, b) ->
						new NewsdigVideoWebViewSupport.HttpResult(200, "text/html", utf8("<div></div>"), "")));
		assertEquals("media_not_found", parseJson(sNoMeta.handleEmbedRequest(sNoMeta.getSessionToken(), TEST_ARTICLE_ID)).get("error").getAsString());

		// playback JSON に HLS 欠落 → hls_source_missing
		NewsdigVideoWebViewSupport.Session sNoHls = NewsdigVideoWebViewSupport.Session.createForTest(
				detection,
				new MockHttpTransport((m, u, h, b) ->
						new NewsdigVideoWebViewSupport.HttpResult(200, "application/json", utf8("{\"sources\":[]}"), "")));
		assertEquals("hls_source_missing", parseJson(sNoHls.handlePlaybackRequest(sNoHls.getSessionToken(), TEST_MEDIA_ID)).get("error").getAsString());

		// playback 不正 JSON → invalid_json
		NewsdigVideoWebViewSupport.Session sBadJson = NewsdigVideoWebViewSupport.Session.createForTest(
				detection,
				new MockHttpTransport((m, u, h, b) ->
						new NewsdigVideoWebViewSupport.HttpResult(200, "application/json", utf8("broken"), "")));
		assertEquals("invalid_json", parseJson(sBadJson.handlePlaybackRequest(sBadJson.getSessionToken(), TEST_MEDIA_ID)).get("error").getAsString());
	}

	@Test
	public void assetWhitelistEndpointParsingCssAndCspAreConsistent() {
		assertEquals("newsdig/hls.min.js",
				NewsdigVideoWebViewSupport.resolveAssetPath(NewsdigVideoWebViewSupport.HLS_JS_URL));
		assertEquals("newsdig/newsdig-video-renderer.js",
				NewsdigVideoWebViewSupport.resolveAssetPath(NewsdigVideoWebViewSupport.RENDERER_JS_URL));
		assertNull(NewsdigVideoWebViewSupport.resolveAssetPath(
				NewsdigVideoWebViewSupport.HLS_JS_URL + "?v=1"));
		assertNull(NewsdigVideoWebViewSupport.resolveAssetPath(
				"https://evil.example/assets/newsdig/hls.min.js"));
		assertNull(NewsdigVideoWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/newsdig/../mermaid/mermaid.min.js"));

		NewsdigVideoWebViewSupport.ParsedEndpointRequest embedReq =
				NewsdigVideoWebViewSupport.parseEndpointRequest(
						NewsdigVideoWebViewSupport.EMBED_ENDPOINT_URL + "?session=abc&article_id=3156557");
		assertNotNull(embedReq);
		assertEquals(NewsdigVideoWebViewSupport.EndpointKind.EMBED, embedReq.getKind());
		assertEquals("abc", embedReq.getQueryParams().get("session"));
		assertEquals("3156557", embedReq.getQueryParams().get("article_id"));

		NewsdigVideoWebViewSupport.ParsedEndpointRequest playbackReq =
				NewsdigVideoWebViewSupport.parseEndpointRequest(
						NewsdigVideoWebViewSupport.PLAYBACK_ENDPOINT_URL + "?session=abc&media_id=" + TEST_MEDIA_ID);
		assertNotNull(playbackReq);
		assertEquals(NewsdigVideoWebViewSupport.EndpointKind.PLAYBACK, playbackReq.getKind());
		assertEquals(TEST_MEDIA_ID, playbackReq.getQueryParams().get("media_id"));

		assertNull(NewsdigVideoWebViewSupport.parseEndpointRequest(
				"http://appassets.androidplatform.net/newsdig/embed?session=abc&article_id=1"));
		assertNull(NewsdigVideoWebViewSupport.parseEndpointRequest(
				"https://appassets.androidplatform.net:8443/newsdig/embed?session=abc&article_id=1"));
		assertNull(NewsdigVideoWebViewSupport.parseEndpointRequest(
				"https://evil.example/newsdig/embed?session=abc&article_id=1"));

		String css = NewsdigVideoWebViewSupport.getNewsdigCss();
		assertTrue(css.contains("aspect-ratio: 16 / 9;"));
		assertTrue(css.contains("max-width: min(100%, 640px);"));
		assertTrue(css.contains(".fm-newsdig-video img.fm-newsdig-poster"));
		assertTrue(css.contains(".fm-newsdig-video video.fm-newsdig-player"));
		assertTrue(css.contains("width: 100% !important; height: 100% !important;"));
		assertTrue(css.contains("a.fm-newsdig-fallback-link:visited"));

		String validToken = "0123456789abcdef0123456789abcdef";
		String scriptTag = NewsdigVideoWebViewSupport.buildScriptTag(validToken);
		assertTrue(scriptTag.contains(NewsdigVideoWebViewSupport.RENDERER_JS_URL));
		assertTrue(scriptTag.contains("data-newsdig-session=\"" + validToken + "\""));
		assertTrue(scriptTag.contains("defer"));
		assertEquals("", NewsdigVideoWebViewSupport.buildScriptTag("invalid-token"));

		String csp = MermaidWebViewSupport.buildCspMetaTag(false);
		assertTrue(csp.contains("script-src https://" + NewsdigVideoWebViewSupport.ASSET_HOST + ";"));
	}
}
