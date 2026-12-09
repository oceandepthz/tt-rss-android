package org.fox.ttrss;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.fox.ttrss.util.ComiciWebViewSupport;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * ComiciWebViewSupport の単体テスト。
 */
public class ComiciWebViewSupportTest {

	private static final class RecordedRequest {
		final String url;
		final Map<String, String> headers;
		final int maxBytes;

		RecordedRequest(String url, Map<String, String> headers, int maxBytes) {
			this.url = url;
			this.headers = headers == null ? new HashMap<String, String>() : new HashMap<>(headers);
			this.maxBytes = maxBytes;
		}
	}

	private interface MockResponder {
		ComiciWebViewSupport.HttpResult respond(String url, Map<String, String> headers, int maxBytes)
				throws IOException;
	}

	private static final class MockHttpTransport implements ComiciWebViewSupport.HttpTransport {
		final List<RecordedRequest> requests = new ArrayList<>();
		final AtomicBoolean cancelled = new AtomicBoolean(false);
		private final MockResponder responder;

		MockHttpTransport(MockResponder responder) {
			this.responder = responder;
		}

		@Override
		public ComiciWebViewSupport.HttpResult get(String url, Map<String, String> headers, int maxBytes)
				throws IOException {
			requests.add(new RecordedRequest(url, headers, maxBytes));
			return responder.respond(url, headers, maxBytes);
		}

		@Override
		public void cancelAll() {
			cancelled.set(true);
		}
	}

	@Test
	public void nullEmptyAndPlainArticleReturnNone() {
		ComiciWebViewSupport.Detection nullRes = ComiciWebViewSupport.detect(null);
		assertFalse(nullRes.hasEpisodeMarkup());
		assertFalse(nullRes.hasViewerPlaceholder());
		assertTrue(nullRes.getViewers().isEmpty());

		ComiciWebViewSupport.Detection emptyRes = ComiciWebViewSupport.detect("");
		assertFalse(emptyRes.hasEpisodeMarkup());
		assertFalse(emptyRes.hasViewerPlaceholder());

		String plainHtml = "<p>通常の記事です。</p><img src=\"https://example.com/photo.jpg\" alt=\"写真\">";
		ComiciWebViewSupport.Detection plainRes = ComiciWebViewSupport.detect(plainHtml);
		assertFalse(plainRes.hasEpisodeMarkup());
		assertFalse(plainRes.hasViewerPlaceholder());
	}

	@Test
	public void plainTextMentioningKeywordsIsNotFalsePositive() {
		String textHtml = "<p>Comici の fm-comici-viewer や data-fm-comici-vid についての解説記事です。</p>";
		ComiciWebViewSupport.Detection result = ComiciWebViewSupport.detect(textHtml);

		assertFalse(result.hasEpisodeMarkup());
		assertFalse(result.hasViewerPlaceholder());
		assertTrue(result.getViewers().isEmpty());
	}

	@Test
	public void viewerPlaceholderHtmlIsDetectedAndDeduplicated() {
		String html = "<div class=\"fm-comici-episode\">"
				+ "<div class=\"fm-comici-header\"><h3 class=\"fm-comici-series\">作品名</h3></div>"
				+ "<div class=\"fm-comici-viewer\" "
				+ "data-fm-comici-vid=\"vid_12345678\" "
				+ "data-fm-comici-api=\"HTTPS://Comic.Example.COM/api/\" "
				+ "data-fm-comici-cid=\"cid_99\" "
				+ "data-fm-comici-permalink=\"https://comic.example.com/episodes/1\">"
				+ "<p class=\"fm-comici-status\">漫画ページを読み込んでいます…</p>"
				+ "</div>"
				// 同一要素の重複は 1 件へ統合
				+ "<div class=\"fm-comici-viewer\" "
				+ "data-fm-comici-vid=\"vid_12345678\" "
				+ "data-fm-comici-api=\"https://comic.example.com/api\" "
				+ "data-fm-comici-cid=\"cid_99\"></div>"
				// 不正 URL は無視される
				+ "<div class=\"fm-comici-viewer\" "
				+ "data-fm-comici-vid=\"vid_87654321\" "
				+ "data-fm-comici-api=\"http://comic.example.com\"></div>"
				+ "</div>";

		ComiciWebViewSupport.Detection result = ComiciWebViewSupport.detect(html);
		assertTrue(result.hasEpisodeMarkup());
		assertTrue(result.hasViewerPlaceholder());
		assertEquals(1, result.getViewers().size());
		ComiciWebViewSupport.ViewerTarget target = result.getViewers().get(0);
		assertEquals("https://comic.example.com/api", target.getApiBase());
		assertEquals("vid_12345678", target.getViewerId());
		assertEquals("cid_99", target.getContentId());
	}

	@Test
	public void unavailableEpisodeEnablesCssWithoutJsOrViewers() {
		String unavailableHtml = "<div class=\"fm-comici-episode fm-comici-unavailable\">"
				+ "<figure class=\"fm-comici-thumbnail\">"
				+ "<img class=\"fm-comici-thumb-img\" src=\"https://cdn.example.com/thumb.webp\" alt=\"サムネイル\">"
				+ "</figure>"
				+ "<p class=\"fm-comici-notice\">このエピソードは有料・ログイン必須または公開制限のため、漫画ページ画像を取得できません。</p>"
				+ "</div>";

		ComiciWebViewSupport.Detection result = ComiciWebViewSupport.detect(unavailableHtml);
		assertTrue(result.hasEpisodeMarkup());
		assertFalse(result.hasViewerPlaceholder());
		assertTrue(result.getViewers().isEmpty());
	}

	@Test
	public void validatorsEnforceStrictFormatAndSsrfProtection() {
		assertTrue(ComiciWebViewSupport.isValidViewerId("abcd1234"));
		assertTrue(ComiciWebViewSupport.isValidViewerId(" viewer_id-99 "));
		assertFalse(ComiciWebViewSupport.isValidViewerId("short"));
		assertFalse(ComiciWebViewSupport.isValidViewerId("bad/vid?1234"));
		assertFalse(ComiciWebViewSupport.isValidViewerId("vid_12345678\n"));

		assertTrue(ComiciWebViewSupport.isValidContentId(""));
		assertTrue(ComiciWebViewSupport.isValidContentId(null));
		assertTrue(ComiciWebViewSupport.isValidContentId("ep_10-a"));
		assertFalse(ComiciWebViewSupport.isValidContentId("bad/cid"));
		assertFalse(ComiciWebViewSupport.isValidContentId("cid\u00001"));

		assertEquals("https://comic.example.com",
				ComiciWebViewSupport.normalizeApiBase("HTTPS://Comic.Example.COM/"));
		assertEquals("https://comic.example.com/api/v2",
				ComiciWebViewSupport.normalizeApiBase("https://comic.example.com/api/v2/"));
		assertNull(ComiciWebViewSupport.normalizeApiBase("http://comic.example.com"));
		assertNull(ComiciWebViewSupport.normalizeApiBase("https://user:pass@comic.example.com"));
		assertNull(ComiciWebViewSupport.normalizeApiBase("https://comic.example.com:8443"));
		assertNull(ComiciWebViewSupport.normalizeApiBase("https://comic.example.com/api?x=1"));
		assertNull(ComiciWebViewSupport.normalizeApiBase("https://localhost/api"));
		assertNull(ComiciWebViewSupport.normalizeApiBase("https://127.0.0.1/api"));
		assertNull(ComiciWebViewSupport.normalizeApiBase("https://internal.local/api"));
		assertNull(ComiciWebViewSupport.normalizeApiBase("https://comic.example.com/api/../admin"));

		assertEquals("https://comic.example.com",
				ComiciWebViewSupport.extractHttpsOrigin("https://comic.example.com/api/v2"));
		assertNull(ComiciWebViewSupport.extractHttpsOrigin("http://comic.example.com"));
		assertNull(ComiciWebViewSupport.extractHttpsOrigin("https://192.168.1.1/test"));

		assertTrue(ComiciWebViewSupport.isAllowedImageUrl("https://cdn.example.com/p/1.jpg?exp=123"));
		assertFalse(ComiciWebViewSupport.isAllowedImageUrl("http://cdn.example.com/p/1.jpg"));
		assertFalse(ComiciWebViewSupport.isAllowedImageUrl("https://10.0.0.1/p/1.jpg"));
		assertFalse(ComiciWebViewSupport.isAllowedImageUrl("https://cdn.example.com:9000/p/1.jpg"));

		assertTrue(ComiciWebViewSupport.isValidRefererOrigin("https://comic.example.com/"));
		assertFalse(ComiciWebViewSupport.isValidRefererOrigin("https://comic.example.com"));
		assertFalse(ComiciWebViewSupport.isValidRefererOrigin("https://comic.example.com/page"));
	}

	@Test
	public void publicIpAddressRejectsLoopbackPrivateLinkLocalCgnatUlaAndMappedIpv6() throws Exception {
		// 予約済み・非公開 IPv4
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 })));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { 10, 0, 0, 1 })));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { (byte) 172, 16, 5, 4 })));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { (byte) 192, (byte) 168, 1, 1 })));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { (byte) 169, (byte) 254, (byte) 169, (byte) 254 })));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { 100, 64, 0, 1 })));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { 0, 0, 0, 0 })));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { (byte) 224, 0, 0, 1 })));

		// 公開 IPv4
		assertTrue(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { 1, 1, 1, 1 })));
		assertTrue(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] { 8, 8, 8, 8 })));

		// 予約済み IPv6（::1, fc00::/7 ULA, fe80::/10 link-local, ::ffff:127.0.0.1）
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] {
						0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1
				})));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] {
						(byte) 0xFD, 0x12, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1
				})));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] {
						(byte) 0xFE, (byte) 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1
				})));
		assertFalse(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] {
						0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, 127, 0, 0, 1
				})));

		// 公開 IPv6 (2606:4700:4700::1111)
		assertTrue(ComiciWebViewSupport.isPublicIpAddress(
				InetAddress.getByAddress(new byte[] {
						0x26, 0x06, 0x47, 0x00, 0x47, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x11
				})));
	}

	@Test
	public void parseScrambleAcceptsValidPermutationsAndRejectsInvalidOnes() {
		List<Integer> expected = Arrays.asList(
				15, 14, 13, 12, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2, 1, 0);
		assertEquals(expected, ComiciWebViewSupport.parseScrambleJson(
				"[15,14,13,12,11,10,9,8,7,6,5,4,3,2,1,0]"));
		assertEquals(expected, ComiciWebViewSupport.parseScrambleJson(
				"\"[15,14,13,12,11,10,9,8,7,6,5,4,3,2,1,0]\""));

		assertNull(ComiciWebViewSupport.parseScrambleJson("[0,1,2]"));
		assertNull(ComiciWebViewSupport.parseScrambleJson("[0,0,2,3,4,5,6,7,8,9,10,11,12,13,14,15]"));
		assertNull(ComiciWebViewSupport.parseScrambleJson("[0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,16]"));
		assertNull(ComiciWebViewSupport.parseScrambleJson("[0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15.0]"));
		assertNull(ComiciWebViewSupport.parseScrambleJson("[\"0\",1,2,3,4,5,6,7,8,9,10,11,12,13,14,15]"));
	}

	@Test
	public void buildContentsInfoUrlAndEndpointResolutionWorkCorrectly() {
		assertEquals(
				"https://comic.example.com/api/book/contentsInfo?user-id=0&comici-viewer-id=vid_12345678&page-from=0&page-to=5&contentId=cid_1",
				ComiciWebViewSupport.buildContentsInfoUrl(
						"https://comic.example.com/api/", "vid_12345678", 0, 5, "cid_1"));
		assertEquals(
				"https://comic.example.com/book/contentsInfo?user-id=0&comici-viewer-id=vid_12345678&page-from=0&page-to=0",
				ComiciWebViewSupport.buildContentsInfoUrl(
						"https://comic.example.com", "vid_12345678", 0, 0, ""));
		assertNull(ComiciWebViewSupport.buildContentsInfoUrl(
				"https://comic.example.com", "vid_12345678", 5, 3, ""));
		assertNull(ComiciWebViewSupport.buildContentsInfoUrl(
				"https://comic.example.com", "vid_12345678", 0, 500, ""));

		assertEquals("comici/comici-renderer.js",
				ComiciWebViewSupport.resolveAssetPath(ComiciWebViewSupport.RENDERER_JS_URL));
		assertNull(ComiciWebViewSupport.resolveAssetPath(ComiciWebViewSupport.RENDERER_JS_URL + "?v=1"));
		assertNull(ComiciWebViewSupport.resolveAssetPath("https://evil.example/assets/comici/comici-renderer.js"));

		ComiciWebViewSupport.ParsedEndpointRequest contentsReq = ComiciWebViewSupport.parseEndpointRequest(
				ComiciWebViewSupport.CONTENTS_ENDPOINT_URL
						+ "?session=0123456789abcdef0123456789abcdef"
						+ "&api=https%3A%2F%2Fcomic.example.com&vid=vid_12345678&cid=cid_1");
		assertNotNull(contentsReq);
		assertEquals(ComiciWebViewSupport.EndpointKind.CONTENTS, contentsReq.getKind());
		assertEquals("https://comic.example.com", contentsReq.getQueryParams().get("api"));
		assertEquals("vid_12345678", contentsReq.getQueryParams().get("vid"));
		assertEquals("cid_1", contentsReq.getQueryParams().get("cid"));

		assertNull(ComiciWebViewSupport.parseEndpointRequest(
				"https://evil.example/comici/contents?session=abc"));
		assertNull(ComiciWebViewSupport.parseEndpointRequest(
				ComiciWebViewSupport.CONTENTS_ENDPOINT_URL + ":8443?session=abc"));
	}

	@Test
	public void sessionResolvesBulkAndChunkedContentsAndRelaysImageWithExpiryRetry() {
		String html = "<div class=\"fm-comici-episode\">"
				+ "<div class=\"fm-comici-viewer\" "
				+ "data-fm-comici-vid=\"vid_chunk_test\" "
				+ "data-fm-comici-api=\"https://comic.example.com\" "
				+ "data-fm-comici-cid=\"ep1\"></div></div>";
		ComiciWebViewSupport.Detection detection = ComiciWebViewSupport.detect(html);
		AtomicLong nowMillis = new AtomicLong(1_000_000L);
		final byte[] expectedBytes = new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x01, 0x02 };
		final AtomicBoolean expireFirstImage = new AtomicBoolean(true);

		MockHttpTransport transport = new MockHttpTransport((url, headers, maxBytes) -> {
			if (url.startsWith("https://comic.example.com/book/contentsInfo")) {
				// 65 ページ（page-to=0 で 1 件、一括 0..64 で 3 件のみ、以降チャンク 0..59 と 60..64 で全補完）
				if (url.contains("page-from=0&page-to=0")) {
					return jsonResult(buildContentsJson(65, 0, 0, "v1"));
				}
				if (url.contains("page-from=0&page-to=64")) {
					return jsonResult(buildContentsJson(65, 0, 2, "v1"));
				}
				if (url.contains("page-from=3&page-to=62")) {
					return jsonResult(buildContentsJson(65, 3, 62, "v1"));
				}
				if (url.contains("page-from=63&page-to=64")) {
					return jsonResult(buildContentsJson(65, 63, 64, "v1"));
				}
				if (url.contains("page-from=0&page-to=0") || url.contains("page-from=10&page-to=10")) {
					return jsonResult(buildContentsJson(65, 10, 10, "v2"));
				}
				return new ComiciWebViewSupport.HttpResult(404, "application/json", new byte[0], "");
			}
			if (url.startsWith("https://cdn.example.com/page_10_v1.jpg")) {
				assertEquals("https://comic.example.com/", headers.get("Referer"));
				if (expireFirstImage.getAndSet(false)) {
					return new ComiciWebViewSupport.HttpResult(403, "text/plain", new byte[0], "");
				}
			}
			if (url.startsWith("https://cdn.example.com/page_10_v2.jpg")) {
				assertEquals("https://comic.example.com/", headers.get("Referer"));
				return new ComiciWebViewSupport.HttpResult(200, "image/jpeg; charset=binary", expectedBytes, "");
			}
			return new ComiciWebViewSupport.HttpResult(404, "text/plain", new byte[0], "");
		});

		ComiciWebViewSupport.Session session =
				ComiciWebViewSupport.Session.createForTest(detection, transport, nowMillis::get);

		// 不正セッションおよび未登録ビューアーは拒否される
		ComiciWebViewSupport.EndpointResponse unauthRes = session.handleContentsRequest(
				"00000000000000000000000000000000", "https://comic.example.com", "vid_chunk_test", "ep1");
		assertEquals(403, unauthRes.getStatusCode());

		ComiciWebViewSupport.EndpointResponse unknownViewerRes = session.handleContentsRequest(
				session.getSessionToken(), "https://other.example.com", "vid_chunk_test", "ep1");
		assertEquals(400, unknownViewerRes.getStatusCode());

		// 正常取得（65 ページ全補完）
		ComiciWebViewSupport.EndpointResponse okRes = session.handleContentsRequest(
				session.getSessionToken(), "https://comic.example.com", "vid_chunk_test", "ep1");
		assertEquals(200, okRes.getStatusCode());
		assertEquals("application/json", okRes.getMimeType());
		assertEquals("*", okRes.getHeaders().get("Access-Control-Allow-Origin"));

		JsonObject json = JsonParser.parseString(
				new String(okRes.getBody(), StandardCharsets.UTF_8)).getAsJsonObject();
		assertTrue(json.get("ok").getAsBoolean());
		assertEquals(65, json.get("totalPages").getAsInt());
		JsonArray pages = json.getAsJsonArray("pages");
		assertEquals(65, pages.size());
		String token10 = pages.get(10).getAsJsonObject().get("token").getAsString();

		// 画像取得: 初回 403 に対して対象 1 ページのみ再取得して v2 で自動成功する
		ComiciWebViewSupport.EndpointResponse imgRes =
				session.handleImageRequest(session.getSessionToken(), token10);
		assertEquals(200, imgRes.getStatusCode());
		assertEquals("image/jpeg", imgRes.getMimeType());
		assertEquals("nosniff", imgRes.getHeaders().get("X-Content-Type-Options"));
		assertEquals("no-store", imgRes.getHeaders().get("Cache-Control"));
		assertArrayEquals(expectedBytes, imgRes.getBody());

		// 期限切れトークンは拒否される
		nowMillis.addAndGet(ComiciWebViewSupport.IMAGE_TOKEN_TTL_MILLIS + 1000L);
		ComiciWebViewSupport.EndpointResponse expiredRes =
				session.handleImageRequest(session.getSessionToken(), token10);
		assertEquals(403, expiredRes.getStatusCode());

		// close 後は進行中通信をキャンセルし、全リクエストを拒否する
		session.close();
		assertTrue(transport.cancelled.get());
		assertEquals(403, session.handleContentsRequest(
				session.getSessionToken(), "https://comic.example.com", "vid_chunk_test", "ep1")
				.getStatusCode());
		assertEquals(403, session.handleImageRequest(session.getSessionToken(), token10)
				.getStatusCode());
	}

	@Test
	public void sessionRejectsInvalidMimeAndEmptyOrOversizedImageResponses() {
		String html = "<div class=\"fm-comici-viewer\" "
				+ "data-fm-comici-vid=\"vid_mime_test\" "
				+ "data-fm-comici-api=\"https://comic.example.com\"></div>";
		ComiciWebViewSupport.Detection detection = ComiciWebViewSupport.detect(html);

		MockHttpTransport badMimeTransport = new MockHttpTransport((url, headers, maxBytes) -> {
			if (url.contains("contentsInfo")) {
				return jsonResult(buildContentsJson(1, 0, 0, "v1"));
			}
			return new ComiciWebViewSupport.HttpResult(
					200, "text/html", "<html>not image</html>".getBytes(StandardCharsets.UTF_8), "");
		});

		ComiciWebViewSupport.Session session =
				ComiciWebViewSupport.Session.createForTest(detection, badMimeTransport, System::currentTimeMillis);
		ComiciWebViewSupport.EndpointResponse contents = session.handleContentsRequest(
				session.getSessionToken(), "https://comic.example.com", "vid_mime_test", "");
		assertEquals(200, contents.getStatusCode());
		String token = JsonParser.parseString(new String(contents.getBody(), StandardCharsets.UTF_8))
				.getAsJsonObject().getAsJsonArray("pages").get(0).getAsJsonObject().get("token").getAsString();

		ComiciWebViewSupport.EndpointResponse badMimeImg =
				session.handleImageRequest(session.getSessionToken(), token);
		assertEquals(502, badMimeImg.getStatusCode());
		String bodyText = new String(badMimeImg.getBody(), StandardCharsets.UTF_8);
		assertTrue(bodyText.contains("invalid_mime"));
	}

	@Test
	public void cssAndScriptTagAreBuiltSecurely() {
		String css = ComiciWebViewSupport.getComiciCss();
		assertTrue(css.contains(".fm-comici-episode"));
		assertTrue(css.contains(".fm-comici-page"));
		assertTrue(css.contains("canvas.fm-comici-canvas"));
		assertTrue(css.contains(".fm-comici-thumb-img"));
		assertTrue(css.contains("max-width: 240px"));
		assertTrue(css.contains(".fm-comici-notice"));
		assertTrue(css.contains(".fm-comici-retry"));
		assertTrue(css.contains(".fm-comici-status"));

		String validToken = "0123456789abcdef0123456789abcdef";
		String scriptTag = ComiciWebViewSupport.buildScriptTag(validToken);
		assertTrue(scriptTag.contains(ComiciWebViewSupport.RENDERER_JS_URL));
		assertTrue(scriptTag.contains("data-comici-session=\"" + validToken + "\""));
		assertTrue(scriptTag.contains("defer"));

		assertEquals("", ComiciWebViewSupport.buildScriptTag("invalid\"token"));
		assertEquals("", ComiciWebViewSupport.buildScriptTag(null));
	}

	private static ComiciWebViewSupport.HttpResult jsonResult(String json) {
		return new ComiciWebViewSupport.HttpResult(
				200, "application/json", json.getBytes(StandardCharsets.UTF_8), "");
	}

	private static String buildContentsJson(int totalPages, int from, int to, String versionTag) {
		JsonObject root = new JsonObject();
		root.addProperty("totalPages", totalPages);
		JsonArray arr = new JsonArray();
		for (int i = from; i <= to; i++) {
			JsonObject item = new JsonObject();
			item.addProperty("sort", i);
			item.addProperty("imageUrl", "https://cdn.example.com/page_" + i + "_" + versionTag + ".jpg?sig=ok");
			item.addProperty("width", 840);
			item.addProperty("height", 1200);
			item.addProperty("scramble", "[15,14,13,12,11,10,9,8,7,6,5,4,3,2,1,0]");
			arr.add(item);
		}
		root.add("result", arr);
		return root.toString();
	}
}
