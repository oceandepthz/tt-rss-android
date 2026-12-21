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

import org.fox.ttrss.util.NicoMangaWebViewSupport;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * NicoMangaWebViewSupport の単体テスト。
 */
public class NicoMangaWebViewSupportTest {

	private static final String TEST_DRM_HASH = "0123456789abcdefdeadbeefcafebabe";
	private static final String TEST_DRM_URL =
			"https://drm.cdn.nicomanga.jp/image/" + TEST_DRM_HASH + "/1234567.0";
	private static final String TEST_DELIVER_URL =
			"https://deliver.cdn.nicomanga.jp/image/user/1234567.jpg";

	private static final byte[] SAMPLE_JPEG = new byte[]{
			(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
			0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0x02
	};
	private static final byte[] SAMPLE_PNG = new byte[]{
			(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n',
			0x00, 0x00, 0x00, 0x0D, 'I', 'H', 'D', 'R'
	};
	private static final byte[] SAMPLE_WEBP = new byte[]{
			'R', 'I', 'F', 'F', 0x20, 0x00, 0x00, 0x00,
			'W', 'E', 'B', 'P', 'V', 'P', '8', ' ',
			0x10, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04
	};
	private static final byte[] SAMPLE_GIF = new byte[]{
			'G', 'I', 'F', '8', '9', 'a', 0x01, 0x00,
			0x01, 0x00, 0x00, 0x00, 0x00, ';'
	};

	private interface MockResponder {
		NicoMangaWebViewSupport.HttpResult respond(
				String method,
				String url,
				Map<String, String> headers,
				int maxBytes) throws IOException;
	}

	private static final class MockHttpTransport implements NicoMangaWebViewSupport.HttpTransport {
		final AtomicBoolean cancelled = new AtomicBoolean(false);
		final List<String> requestedMethods = new ArrayList<>();
		final List<String> requestedUrls = new ArrayList<>();
		private final MockResponder responder;

		MockHttpTransport(MockResponder responder) {
			this.responder = responder;
		}

		@Override
		public NicoMangaWebViewSupport.HttpResult request(
				String method,
				String url,
				Map<String, String> headers,
				int maxBytes) throws IOException {
			requestedMethods.add(method);
			requestedUrls.add(url);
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

	private static String episodeJson(
			String sellStatus,
			boolean isPlayable,
			boolean isPubFinished,
			boolean isPreSales,
			int planPrice,
			int metaPrice) {
		return "{\"data\":{\"result\":{"
				+ "\"meta\":{"
				+ "\"is_playable\":" + isPlayable + ","
				+ "\"price\":" + metaPrice + ","
				+ "\"plan\":{\"is_pre_sales\":" + isPreSales + ",\"price\":" + planPrice + "}"
				+ "},"
				+ "\"own_status\":{"
				+ "\"sell_status\":\"" + sellStatus + "\","
				+ "\"is_publication_finished\":" + isPubFinished
				+ "}"
				+ "}}}";
	}

	private static byte[] xorWithHash(byte[] plain, String drmHash) {
		// テスト用暗号化（XOR は自己逆写像のためテストで直接適用）
		byte[] encrypted = NicoMangaWebViewSupport.xorDecrypt(plain, drmHash);
		assertNotNull(encrypted);
		return encrypted;
	}

	@Test
	public void detect_normalArticleReturnsNone() {
		NicoMangaWebViewSupport.Detection d = NicoMangaWebViewSupport.detect(
				"<div><p>通常の記事本文です。</p></div>");
		assertFalse(d.hasEpisodeMarkup());
		assertFalse(d.hasViewerPlaceholder());
		assertTrue(d.getEpisodeIds().isEmpty());
	}

	@Test
	public void detect_freeViewerPlaceholderExtractsUniqueValidEpisodeIds() {
		String html = "<div class=\"fm-nicomanga-episode\">"
				+ "<header class=\"fm-nicomanga-header\"><h3 class=\"fm-nicomanga-title\">作品名</h3></header>"
				+ "<div class=\"fm-nicomanga-viewer\" data-fm-nicomanga-eid=\"1177625\"></div>"
				+ "<div class=\"fm-nicomanga-viewer\" data-fm-nicomanga-eid=\"1177625\"></div>"
				+ "<div class=\"fm-nicomanga-viewer\" data-fm-nicomanga-eid=\" 500000 \"></div>"
				+ "</div>";
		NicoMangaWebViewSupport.Detection d = NicoMangaWebViewSupport.detect(html);
		assertTrue(d.hasEpisodeMarkup());
		assertTrue(d.hasViewerPlaceholder());
		assertEquals(Arrays.asList(1177625, 500000), d.getEpisodeIds());
	}

	@Test
	public void detect_unavailableCardHasEpisodeMarkupWithoutViewer() {
		String html = "<div class=\"fm-nicomanga-episode\">"
				+ "<div class=\"fm-nicomanga-unavailable\">"
				+ "<p class=\"fm-nicomanga-notice\">有料話です。</p>"
				+ "</div></div>";
		NicoMangaWebViewSupport.Detection d = NicoMangaWebViewSupport.detect(html);
		assertTrue(d.hasEpisodeMarkup());
		assertFalse(d.hasViewerPlaceholder());
		assertTrue(d.getEpisodeIds().isEmpty());
	}

	@Test
	public void detect_rejectsInvalidEpisodeIds() {
		String html = "<div class=\"fm-nicomanga-episode\">"
				+ "<div class=\"fm-nicomanga-viewer\" data-fm-nicomanga-eid=\"0\"></div>"
				+ "<div class=\"fm-nicomanga-viewer\" data-fm-nicomanga-eid=\"-1\"></div>"
				+ "<div class=\"fm-nicomanga-viewer\" data-fm-nicomanga-eid=\"0123\"></div>"
				+ "<div class=\"fm-nicomanga-viewer\" data-fm-nicomanga-eid=\"2147483648\"></div>"
				+ "<div class=\"fm-nicomanga-viewer\" data-fm-nicomanga-eid=\"12\n34\"></div>"
				+ "<div class=\"fm-nicomanga-viewer\" data-fm-nicomanga-eid=\"\"></div>"
				+ "</div>";
		NicoMangaWebViewSupport.Detection d = NicoMangaWebViewSupport.detect(html);
		assertTrue(d.hasEpisodeMarkup());
		assertFalse(d.hasViewerPlaceholder());
		assertTrue(d.getEpisodeIds().isEmpty());
	}

	@Test
	public void parseEpisodeAvailability_evaluatesAllStates() {
		// 無料閲覧可能
		NicoMangaWebViewSupport.EpisodeAvailability free =
				NicoMangaWebViewSupport.parseEpisodeAvailability(
						utf8(episodeJson("free", true, false, false, 0, 0)));
		assertTrue(free.isValidJson());
		assertTrue(free.isFreePlayable());
		assertEquals("", free.getErrorCode());
		assertEquals(0, free.getPrice());

		// 有料 selling（plan.price 優先）
		NicoMangaWebViewSupport.EpisodeAvailability selling =
				NicoMangaWebViewSupport.parseEpisodeAvailability(
						utf8(episodeJson("selling", false, false, false, 80, 50)));
		assertTrue(selling.isValidJson());
		assertFalse(selling.isFreePlayable());
		assertEquals("NOT_PURCHASED", selling.getErrorCode());
		assertEquals(80, selling.getPrice());

		// 先読み pre_selling（plan.price=0 のため meta.price へフォールバック）
		NicoMangaWebViewSupport.EpisodeAvailability preSelling =
				NicoMangaWebViewSupport.parseEpisodeAvailability(
						utf8(episodeJson("pre_selling", false, false, true, 0, 120)));
		assertTrue(preSelling.isValidJson());
		assertFalse(preSelling.isFreePlayable());
		assertEquals("PRE_SELLING", preSelling.getErrorCode());
		assertEquals(120, preSelling.getPrice());

		// 公開終了優先
		NicoMangaWebViewSupport.EpisodeAvailability finished =
				NicoMangaWebViewSupport.parseEpisodeAvailability(
						utf8(episodeJson("selling", false, true, true, 80, 80)));
		assertTrue(finished.isValidJson());
		assertFalse(finished.isFreePlayable());
		assertEquals("PUBLICATION_FINISHED", finished.getErrorCode());

		// is_playable=false の無料話
		NicoMangaWebViewSupport.EpisodeAvailability unplayable =
				NicoMangaWebViewSupport.parseEpisodeAvailability(
						utf8(episodeJson("free", false, false, false, 0, 0)));
		assertTrue(unplayable.isValidJson());
		assertFalse(unplayable.isFreePlayable());
		assertEquals("", unplayable.getErrorCode());

		// 不正 JSON・result 欠損
		assertFalse(NicoMangaWebViewSupport.parseEpisodeAvailability(utf8("{broken")).isValidJson());
		assertFalse(NicoMangaWebViewSupport.parseEpisodeAvailability(utf8("{\"data\":{}}")).isValidJson());
	}

	@Test
	public void extractApiErrorCode_parsesErrorCodeSafely() {
		assertEquals("PUBLICATION_FINISHED",
				NicoMangaWebViewSupport.extractApiErrorCode(
						utf8("{\"meta\":{\"error_code\":\" PUBLICATION_FINISHED \"}}")));
		assertEquals("", NicoMangaWebViewSupport.extractApiErrorCode(utf8("{\"meta\":{}}")));
		assertEquals("", NicoMangaWebViewSupport.extractApiErrorCode(utf8("{invalid")));
		assertEquals("", NicoMangaWebViewSupport.extractApiErrorCode(null));
	}

	@Test
	public void parseFramesResponse_handlesDrmNonDrmInvalidAndMaxLimit() {
		String json = "{\"data\":{\"result\":["
				+ "{\"meta\":{\"source_url\":\"" + TEST_DRM_URL + "\",\"drm_hash\":\"" + TEST_DRM_HASH + "\",\"width\":800,\"height\":1200}},"
				+ "{\"meta\":{\"source_url\":\"" + TEST_DELIVER_URL + "\",\"drm_hash\":null,\"width\":720,\"height\":1080}},"
				+ "{\"meta\":{\"source_url\":\"https://drm.cdn.nicomanga.jp/image/nohash/1.0\",\"drm_hash\":null,\"width\":100,\"height\":100}},"
				+ "{\"meta\":{\"source_url\":\"https://evil.example/a.jpg\",\"drm_hash\":null,\"width\":100,\"height\":100}},"
				+ "{\"meta\":{\"source_url\":\"" + TEST_DELIVER_URL + "\",\"drm_hash\":12345,\"width\":100,\"height\":100}}"
				+ "]}}";
		NicoMangaWebViewSupport.ParsedFramesResponse parsed =
				NicoMangaWebViewSupport.parseFramesResponse(utf8(json));
		assertTrue(parsed.isOk());
		assertEquals(2, parsed.getPages().size());
		assertEquals(TEST_DRM_URL, parsed.getPages().get(0).getUrl());
		assertEquals(TEST_DRM_HASH, parsed.getPages().get(0).getDrmHash());
		assertEquals("ページ 1", parsed.getPages().get(0).getAlt());
		assertEquals(TEST_DELIVER_URL, parsed.getPages().get(1).getUrl());
		assertEquals("", parsed.getPages().get(1).getDrmHash());
		assertEquals("ページ 2", parsed.getPages().get(1).getAlt());

		// 500 ページ上限で打ち切り
		StringBuilder many = new StringBuilder("{\"data\":{\"result\":[");
		for (int i = 0; i < NicoMangaWebViewSupport.MAX_PAGES + 10; i++) {
			if (i > 0) {
				many.append(',');
			}
			many.append("{\"meta\":{\"source_url\":\"https://deliver.cdn.nicomanga.jp/p")
					.append(i)
					.append(".jpg\",\"drm_hash\":null,\"width\":10,\"height\":20}}");
		}
		many.append("]}}");
		NicoMangaWebViewSupport.ParsedFramesResponse capped =
				NicoMangaWebViewSupport.parseFramesResponse(utf8(many.toString()));
		assertTrue(capped.isOk());
		assertEquals(NicoMangaWebViewSupport.MAX_PAGES, capped.getPages().size());

		// 空配列・不正 JSON
		NicoMangaWebViewSupport.ParsedFramesResponse empty =
				NicoMangaWebViewSupport.parseFramesResponse(utf8("{\"data\":{\"result\":[]}}"));
		assertTrue(empty.isOk());
		assertTrue(empty.getPages().isEmpty());

		assertFalse(NicoMangaWebViewSupport.parseFramesResponse(utf8("{\"data\":{}}")).isOk());
		assertFalse(NicoMangaWebViewSupport.parseFramesResponse(utf8("[]")).isOk());
	}

	@Test
	public void validateImageUrlAndDrmHash_enforcesStrictRules() {
		assertTrue(NicoMangaWebViewSupport.isAllowedImageUrl(TEST_DRM_URL));
		assertTrue(NicoMangaWebViewSupport.isAllowedImageUrl(TEST_DELIVER_URL));
		assertFalse(NicoMangaWebViewSupport.isAllowedImageUrl("http://deliver.cdn.nicomanga.jp/a.jpg"));
		assertFalse(NicoMangaWebViewSupport.isAllowedImageUrl("https://evil.example/a.jpg"));
		assertFalse(NicoMangaWebViewSupport.isAllowedImageUrl("https://user@deliver.cdn.nicomanga.jp/a.jpg"));
		assertFalse(NicoMangaWebViewSupport.isAllowedImageUrl("https://deliver.cdn.nicomanga.jp:8443/a.jpg"));
		assertFalse(NicoMangaWebViewSupport.isAllowedImageUrl("https://deliver.cdn.nicomanga.jp/a.jpg#frag"));
		assertFalse(NicoMangaWebViewSupport.isAllowedImageUrl("https://deliver.cdn.nicomanga.jp/../secret"));
		assertFalse(NicoMangaWebViewSupport.isAllowedImageUrl("https://deliver.cdn.nicomanga.jp/"));
		assertFalse(NicoMangaWebViewSupport.isAllowedImageUrl("https://deliver.cdn.nicomanga.jp/a b.jpg"));
		assertFalse(NicoMangaWebViewSupport.isAllowedImageUrl("https://deliver.cdn.nicomanga.jp/a\\b.jpg"));

		assertTrue(NicoMangaWebViewSupport.isValidDrmHash(TEST_DRM_HASH));
		assertTrue(NicoMangaWebViewSupport.isValidDrmHash("ABCDEF0123456789"));
		assertFalse(NicoMangaWebViewSupport.isValidDrmHash("0123456789abcde"));
		assertFalse(NicoMangaWebViewSupport.isValidDrmHash("zzzz456789abcdef"));
		assertFalse(NicoMangaWebViewSupport.isValidDrmHash("0123456789abcdef bad"));

		assertTrue(NicoMangaWebViewSupport.isValidHostHashPair(TEST_DRM_URL, TEST_DRM_HASH));
		assertFalse(NicoMangaWebViewSupport.isValidHostHashPair(TEST_DRM_URL, ""));
		assertTrue(NicoMangaWebViewSupport.isValidHostHashPair(TEST_DELIVER_URL, ""));
		assertTrue(NicoMangaWebViewSupport.isValidHostHashPair(TEST_DELIVER_URL, TEST_DRM_HASH));
		assertFalse(NicoMangaWebViewSupport.isValidHostHashPair(TEST_DELIVER_URL, "short"));
	}

	@Test
	public void xorDecryptAndMagicBytes_roundTripsIncludingNonMultipleAndLargeData() {
		// 非 8 倍数長を含む全フォーマットの往復確認
		byte[][] samples = new byte[][]{SAMPLE_JPEG, SAMPLE_PNG, SAMPLE_WEBP, SAMPLE_GIF};
		String[] expectedMimes = new String[]{"image/jpeg", "image/png", "image/webp", "image/gif"};
		for (int i = 0; i < samples.length; i++) {
			byte[] copy = Arrays.copyOf(samples[i], samples[i].length);
			byte[] enc = xorWithHash(samples[i], TEST_DRM_HASH);
			assertArrayEquals(copy, samples[i]); // 入力非破壊
			byte[] dec = NicoMangaWebViewSupport.xorDecrypt(enc, TEST_DRM_HASH);
			assertArrayEquals(samples[i], dec);
			assertEquals(expectedMimes[i], NicoMangaWebViewSupport.detectImageMimeFromMagicBytes(dec));
		}

		// 64 KiB 超かつ非 8 倍数長のデータ
		byte[] large = new byte[70003];
		for (int i = 0; i < large.length; i++) {
			large[i] = (byte) ((i * 31) & 0xFF);
		}
		byte[] largeEnc = xorWithHash(large, TEST_DRM_HASH);
		assertArrayEquals(large, NicoMangaWebViewSupport.xorDecrypt(largeEnc, TEST_DRM_HASH));

		// 不正入力・非画像拒否
		assertNull(NicoMangaWebViewSupport.xorDecrypt(new byte[0], TEST_DRM_HASH));
		assertNull(NicoMangaWebViewSupport.xorDecrypt(SAMPLE_JPEG, "invalid"));
		assertNull(NicoMangaWebViewSupport.detectImageMimeFromMagicBytes(utf8("<html>error</html>")));
		assertNull(NicoMangaWebViewSupport.detectImageMimeFromMagicBytes(new byte[]{1, 2}));
	}

	@Test
	public void session_handlesDrmDecryptionNonDrmPassthroughAndSecurityGuards() {
		AtomicLong clock = new AtomicLong(1_000_000L);
		byte[] drmEncrypted = xorWithHash(SAMPLE_JPEG, TEST_DRM_HASH);
		String framesJson = "{\"data\":{\"result\":["
				+ "{\"meta\":{\"source_url\":\"" + TEST_DRM_URL + "\",\"drm_hash\":\"" + TEST_DRM_HASH + "\",\"width\":800,\"height\":1200}},"
				+ "{\"meta\":{\"source_url\":\"" + TEST_DELIVER_URL + "\",\"drm_hash\":null,\"width\":720,\"height\":1080}}"
				+ "]}}";

		MockHttpTransport transport = new MockHttpTransport((method, url, headers, maxBytes) -> {
			assertEquals("GET", method);
			if (url.endsWith("/episodes/1177625")) {
				return new NicoMangaWebViewSupport.HttpResult(
						200, "application/json", utf8(episodeJson("free", true, false, false, 0, 0)), "");
			}
			if (url.endsWith("/episodes/1177625/frames")) {
				return new NicoMangaWebViewSupport.HttpResult(
						200, "application/json", utf8(framesJson), "");
			}
			if (TEST_DRM_URL.equals(url)) {
				return new NicoMangaWebViewSupport.HttpResult(
						200, "application/octet-stream", drmEncrypted, "");
			}
			if (TEST_DELIVER_URL.equals(url)) {
				return new NicoMangaWebViewSupport.HttpResult(
						200, "image/png", SAMPLE_PNG, "");
			}
			return new NicoMangaWebViewSupport.HttpResult(404, "", new byte[0], "");
		});

		NicoMangaWebViewSupport.Detection detection = new NicoMangaWebViewSupport.Detection(
				true, true, Arrays.asList(1177625));
		NicoMangaWebViewSupport.Session session =
				NicoMangaWebViewSupport.Session.createForTest(detection, transport, clock::get);
		String sTok = session.getSessionToken();

		// 認可エラー / ホワイトリスト外 eid
		assertEquals(403, session.handleViewerRequest("bad", "1177625").getStatusCode());
		assertEquals(400, session.handleViewerRequest(sTok, "999999").getStatusCode());

		// ビューアー解決成功・秘密情報非露出
		NicoMangaWebViewSupport.EndpointResponse viewerRes =
				session.handleViewerRequest(sTok, "1177625");
		assertEquals(200, viewerRes.getStatusCode());
		String viewerBody = new String(viewerRes.getBody(), StandardCharsets.UTF_8);
		assertFalse(viewerBody.contains(TEST_DRM_HASH));
		assertFalse(viewerBody.contains(TEST_DRM_URL));
		assertFalse(viewerBody.contains(TEST_DELIVER_URL));

		JsonObject root = JsonParser.parseString(viewerBody).getAsJsonObject();
		assertTrue(root.get("ok").getAsBoolean());
		JsonArray pages = root.getAsJsonArray("pages");
		assertEquals(2, pages.size());
		String drmToken = pages.get(0).getAsJsonObject().get("token").getAsString();
		String deliverToken = pages.get(1).getAsJsonObject().get("token").getAsString();

		// DRM 画像復号成功
		NicoMangaWebViewSupport.EndpointResponse drmImgRes =
				session.handleImageRequest(sTok, drmToken);
		assertEquals(200, drmImgRes.getStatusCode());
		assertEquals("image/jpeg", drmImgRes.getMimeType());
		assertEquals("no-store", drmImgRes.getHeaders().get("Cache-Control"));
		assertEquals("nosniff", drmImgRes.getHeaders().get("X-Content-Type-Options"));
		assertArrayEquals(SAMPLE_JPEG, drmImgRes.getBody());

		// 非 DRM 画像透過成功
		NicoMangaWebViewSupport.EndpointResponse deliverImgRes =
				session.handleImageRequest(sTok, deliverToken);
		assertEquals(200, deliverImgRes.getStatusCode());
		assertEquals("image/png", deliverImgRes.getMimeType());
		assertArrayEquals(SAMPLE_PNG, deliverImgRes.getBody());

		// TTL 超過で 403
		clock.addAndGet(NicoMangaWebViewSupport.IMAGE_TOKEN_TTL_MILLIS + 1L);
		assertEquals(403, session.handleImageRequest(sTok, drmToken).getStatusCode());

		// close() 後は 403 かつ cancelAll() 呼び出し
		session.close();
		assertTrue(transport.cancelled.get());
		assertEquals(403, session.handleViewerRequest(sTok, "1177625").getStatusCode());
	}

	@Test
	public void session_handlesUnavailablePaidEmptyRedirectAndTooLarge() {
		// 1. /episodes 404 → episode_unavailable + errorCode
		MockHttpTransport t404 = new MockHttpTransport((m, u, h, mb) ->
				new NicoMangaWebViewSupport.HttpResult(
						404, "application/json", utf8("{\"meta\":{\"error_code\":\"NOT_FOUND\"}}"), ""));
		NicoMangaWebViewSupport.Session s404 = NicoMangaWebViewSupport.Session.createForTest(
				new NicoMangaWebViewSupport.Detection(true, true, Arrays.asList(1)),
				t404, () -> 1000L);
		JsonObject r404 = JsonParser.parseString(
				new String(s404.handleViewerRequest(s404.getSessionToken(), "1").getBody(),
						StandardCharsets.UTF_8)).getAsJsonObject();
		assertEquals("episode_unavailable", r404.get("error").getAsString());
		assertEquals(404, r404.get("httpStatus").getAsInt());
		assertEquals("NOT_FOUND", r404.get("errorCode").getAsString());
		assertEquals(1, t404.requestedUrls.size());

		// 2. /episodes 有料化 → /frames を呼ばず episode_unavailable + price
		MockHttpTransport tPaid = new MockHttpTransport((m, u, h, mb) ->
				new NicoMangaWebViewSupport.HttpResult(
						200, "application/json", utf8(episodeJson("pre_selling", false, false, true, 100, 0)), ""));
		NicoMangaWebViewSupport.Session sPaid = NicoMangaWebViewSupport.Session.createForTest(
				new NicoMangaWebViewSupport.Detection(true, true, Arrays.asList(2)),
				tPaid, () -> 1000L);
		JsonObject rPaid = JsonParser.parseString(
				new String(sPaid.handleViewerRequest(sPaid.getSessionToken(), "2").getBody(),
						StandardCharsets.UTF_8)).getAsJsonObject();
		assertEquals("episode_unavailable", rPaid.get("error").getAsString());
		assertEquals("PRE_SELLING", rPaid.get("errorCode").getAsString());
		assertEquals(100, rPaid.get("price").getAsInt());
		assertEquals(1, tPaid.requestedUrls.size());

		// 3. /frames 空配列 → EMPTY_FRAMES
		MockHttpTransport tEmpty = new MockHttpTransport((m, u, h, mb) -> {
			if (u.endsWith("/episodes/3")) {
				return new NicoMangaWebViewSupport.HttpResult(
						200, "application/json", utf8(episodeJson("free", true, false, false, 0, 0)), "");
			}
			return new NicoMangaWebViewSupport.HttpResult(
					200, "application/json", utf8("{\"data\":{\"result\":[]}}"), "");
		});
		NicoMangaWebViewSupport.Session sEmpty = NicoMangaWebViewSupport.Session.createForTest(
				new NicoMangaWebViewSupport.Detection(true, true, Arrays.asList(3)),
				tEmpty, () -> 1000L);
		JsonObject rEmpty = JsonParser.parseString(
				new String(sEmpty.handleViewerRequest(sEmpty.getSessionToken(), "3").getBody(),
						StandardCharsets.UTF_8)).getAsJsonObject();
		assertEquals("episode_unavailable", rEmpty.get("error").getAsString());
		assertEquals("EMPTY_FRAMES", rEmpty.get("errorCode").getAsString());

		// 4. 画像リダイレクト 302 / サイズ超過
		MockHttpTransport tImgErr = new MockHttpTransport((m, u, h, mb) -> {
			if (u.endsWith("/episodes/4")) {
				return new NicoMangaWebViewSupport.HttpResult(
						200, "application/json", utf8(episodeJson("free", true, false, false, 0, 0)), "");
			}
			if (u.endsWith("/episodes/4/frames")) {
				String f = "{\"data\":{\"result\":["
						+ "{\"meta\":{\"source_url\":\"" + TEST_DELIVER_URL + "\",\"drm_hash\":null,\"width\":10,\"height\":10}},"
						+ "{\"meta\":{\"source_url\":\"" + TEST_DRM_URL + "\",\"drm_hash\":\"" + TEST_DRM_HASH + "\",\"width\":10,\"height\":10}}"
						+ "]}}";
				return new NicoMangaWebViewSupport.HttpResult(200, "application/json", utf8(f), "");
			}
			if (TEST_DELIVER_URL.equals(u)) {
				return new NicoMangaWebViewSupport.HttpResult(302, "", new byte[0], "");
			}
			return new NicoMangaWebViewSupport.HttpResult(0, "", null, "response_too_large");
		});
		NicoMangaWebViewSupport.Session sImgErr = NicoMangaWebViewSupport.Session.createForTest(
				new NicoMangaWebViewSupport.Detection(true, true, Arrays.asList(4)),
				tImgErr, () -> 1000L);
		JsonObject v4 = JsonParser.parseString(
				new String(sImgErr.handleViewerRequest(sImgErr.getSessionToken(), "4").getBody(),
						StandardCharsets.UTF_8)).getAsJsonObject();
		String tokRedirect = v4.getAsJsonArray("pages").get(0).getAsJsonObject().get("token").getAsString();
		String tokTooLarge = v4.getAsJsonArray("pages").get(1).getAsJsonObject().get("token").getAsString();

		NicoMangaWebViewSupport.EndpointResponse redirectRes =
				sImgErr.handleImageRequest(sImgErr.getSessionToken(), tokRedirect);
		assertEquals(502, redirectRes.getStatusCode());
		assertTrue(new String(redirectRes.getBody(), StandardCharsets.UTF_8).contains("redirect_forbidden"));

		NicoMangaWebViewSupport.EndpointResponse tooLargeRes =
				sImgErr.handleImageRequest(sImgErr.getSessionToken(), tokTooLarge);
		assertEquals(502, tooLargeRes.getStatusCode());
		assertTrue(new String(tooLargeRes.getBody(), StandardCharsets.UTF_8).contains("image_too_large"));
	}

	@Test
	public void assetEndpointCssAndScriptTag_matchSpecification() {
		assertEquals("nicomanga/nicomanga-renderer.js",
				NicoMangaWebViewSupport.resolveAssetPath(NicoMangaWebViewSupport.RENDERER_JS_URL));
		assertNull(NicoMangaWebViewSupport.resolveAssetPath(
				NicoMangaWebViewSupport.RENDERER_JS_URL + "?v=1"));

		NicoMangaWebViewSupport.ParsedEndpointRequest viewerReq =
				NicoMangaWebViewSupport.parseEndpointRequest(
						NicoMangaWebViewSupport.VIEWER_ENDPOINT_URL + "?session=abc&eid=1177625");
		assertNotNull(viewerReq);
		assertEquals(NicoMangaWebViewSupport.EndpointKind.VIEWER, viewerReq.getKind());
		assertEquals("abc", viewerReq.getQueryParams().get("session"));
		assertEquals("1177625", viewerReq.getQueryParams().get("eid"));

		NicoMangaWebViewSupport.ParsedEndpointRequest imageReq =
				NicoMangaWebViewSupport.parseEndpointRequest(
						NicoMangaWebViewSupport.IMAGE_ENDPOINT_URL + "?session=abc&token=def");
		assertNotNull(imageReq);
		assertEquals(NicoMangaWebViewSupport.EndpointKind.IMAGE, imageReq.getKind());
		assertNull(NicoMangaWebViewSupport.parseEndpointRequest("https://evil.example/nicomanga/viewer"));

		String lightCss = NicoMangaWebViewSupport.getNicoMangaCss(false);
		String darkCss = NicoMangaWebViewSupport.getNicoMangaCss(true);
		String[] expectedClasses = new String[]{
				".fm-nicomanga-episode",
				".fm-nicomanga-header",
				".fm-nicomanga-title",
				".fm-nicomanga-meta",
				".fm-nicomanga-thumbnail",
				".fm-nicomanga-thumb-img",
				".fm-nicomanga-description",
				".fm-nicomanga-pages",
				".fm-nicomanga-page",
				".fm-nicomanga-img",
				".fm-nicomanga-status",
				".fm-nicomanga-unavailable",
				".fm-nicomanga-notice",
				".fm-nicomanga-retry",
				".fm-nicomanga-fallback-link"
		};
		for (String cls : expectedClasses) {
			assertTrue("Light CSS missing " + cls, lightCss.contains(cls));
			assertTrue("Dark CSS missing " + cls, darkCss.contains(cls));
		}
		assertTrue(lightCss.contains("#f6f8fa"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.08)"));
		assertTrue(lightCss.contains("max-width: min(240px, 100%) !important;"));

		String validToken = "0123456789abcdef0123456789abcdef";
		String tag = NicoMangaWebViewSupport.buildScriptTag(validToken);
		assertTrue(tag.contains(NicoMangaWebViewSupport.RENDERER_JS_URL));
		assertTrue(tag.contains("data-nicomanga-session=\"" + validToken + "\""));
		assertEquals("", NicoMangaWebViewSupport.buildScriptTag("invalid"));
	}
}
