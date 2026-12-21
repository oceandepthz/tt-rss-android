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

import org.fox.ttrss.util.ComicFuzWebViewSupport;
import org.fox.ttrss.util.ProtobufWire;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * ComicFuzWebViewSupport の単体テスト。
 */
public class ComicFuzWebViewSupportTest {

	private static final String TEST_AES_KEY_HEX =
			"00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
	private static final String TEST_AES_IV_HEX =
			"0102030405060708090a0b0c0d0e0f10";
	private static final String TEST_FUZ_TOKEN = "AbCdEf0123456789_test-token";

	private static final byte[] SAMPLE_JPEG = new byte[]{
			(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
			0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00, 0x00, 0x01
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
		ComicFuzWebViewSupport.HttpResult respond(
				String method,
				String url,
				Map<String, String> headers,
				byte[] requestBody,
				int maxBytes) throws IOException;
	}

	private static final class MockHttpTransport implements ComicFuzWebViewSupport.HttpTransport {
		final AtomicBoolean cancelled = new AtomicBoolean(false);
		final List<String> requestedMethods = new ArrayList<>();
		final List<String> requestedUrls = new ArrayList<>();
		final List<Map<String, String>> requestedHeaders = new ArrayList<>();
		final List<byte[]> requestedBodies = new ArrayList<>();
		private final MockResponder responder;

		MockHttpTransport(MockResponder responder) {
			this.responder = responder;
		}

		@Override
		public ComicFuzWebViewSupport.HttpResult request(
				String method,
				String url,
				Map<String, String> headers,
				byte[] requestBody,
				int maxBytes) throws IOException {
			requestedMethods.add(method);
			requestedUrls.add(url);
			requestedHeaders.add(headers);
			requestedBodies.add(requestBody == null ? null : Arrays.copyOf(requestBody, requestBody.length));
			return responder.respond(method, url, headers, requestBody, maxBytes);
		}

		@Override
		public void cancelAll() {
			cancelled.set(true);
		}
	}

	private static byte[] encryptAes256Cbc(byte[] plaintext, String keyHex, String ivHex) {
		try {
			byte[] keyBytes = decodeHex(keyHex);
			byte[] ivBytes = decodeHex(ivHex);
			Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
			cipher.init(
					Cipher.ENCRYPT_MODE,
					new SecretKeySpec(keyBytes, "AES"),
					new IvParameterSpec(ivBytes));
			return cipher.doFinal(plaintext);
		} catch (GeneralSecurityException e) {
			throw new RuntimeException(e);
		}
	}

	private static byte[] decodeHex(String hex) {
		byte[] out = new byte[hex.length() / 2];
		for (int i = 0; i < hex.length(); i += 2) {
			int hi = Character.digit(hex.charAt(i), 16);
			int lo = Character.digit(hex.charAt(i + 1), 16);
			out[i / 2] = (byte) ((hi << 4) | lo);
		}
		return out;
	}

	private static byte[] buildImagePage(
			String imageUrl,
			String ivHex,
			String keyHex,
			int width,
			int height,
			boolean isExtraPage) {
		ByteArrayOutputStream img = new ByteArrayOutputStream();
		byte[] f1 = ProtobufWire.encodeStringField(1, imageUrl);
		img.write(f1, 0, f1.length);
		if (!ivHex.isEmpty()) {
			// field 3 = IV
			byte[] f3 = ProtobufWire.encodeStringField(3, ivHex);
			img.write(f3, 0, f3.length);
		}
		if (!keyHex.isEmpty()) {
			// field 4 = encryptionKey
			byte[] f4 = ProtobufWire.encodeStringField(4, keyHex);
			img.write(f4, 0, f4.length);
		}
		if (width > 0) {
			byte[] f5 = ProtobufWire.encodeVarintField(5, width);
			img.write(f5, 0, f5.length);
		}
		if (height > 0) {
			byte[] f6 = ProtobufWire.encodeVarintField(6, height);
			img.write(f6, 0, f6.length);
		}
		if (isExtraPage) {
			byte[] f7 = ProtobufWire.encodeVarintField(7, 1L);
			img.write(f7, 0, f7.length);
		}
		return ProtobufWire.encodeBytesField(1, img.toByteArray());
	}

	private static byte[] buildViewerResponse(byte[]... viewerPages) {
		ByteArrayOutputStream viewerData = new ByteArrayOutputStream();
		byte[] title = ProtobufWire.encodeStringField(1, "第1話");
		viewerData.write(title, 0, title.length);
		for (byte[] vp : viewerPages) {
			byte[] wrapped = ProtobufWire.encodeBytesField(2, vp);
			viewerData.write(wrapped, 0, wrapped.length);
		}
		return ProtobufWire.encodeBytesField(2, viewerData.toByteArray());
	}

	@Test
	public void detect_normalArticleReturnsNone() {
		ComicFuzWebViewSupport.Detection d = ComicFuzWebViewSupport.detect(
				"<div><p>通常の記事本文です。</p></div>");
		assertFalse(d.hasEpisodeMarkup());
		assertFalse(d.hasViewerPlaceholder());
		assertTrue(d.getChapterIds().isEmpty());
	}

	@Test
	public void detect_freeViewerPlaceholderExtractsUniqueValidChapterIds() {
		String html = "<div class=\"fm-comicfuz-episode\">"
				+ "<div class=\"fm-comicfuz-header\"><h3 class=\"fm-comicfuz-title\">作品名</h3></div>"
				+ "<div class=\"fm-comicfuz-viewer\" data-fm-comicfuz-cid=\"24407\"></div>"
				+ "<div class=\"fm-comicfuz-viewer\" data-fm-comicfuz-cid=\"24407\"></div>"
				+ "<div class=\"fm-comicfuz-viewer\" data-fm-comicfuz-cid=\" 81838 \"></div>"
				+ "</div>";
		ComicFuzWebViewSupport.Detection d = ComicFuzWebViewSupport.detect(html);
		assertTrue(d.hasEpisodeMarkup());
		assertTrue(d.hasViewerPlaceholder());
		assertEquals(Arrays.asList(24407, 81838), d.getChapterIds());
	}

	@Test
	public void detect_unavailableCardHasEpisodeMarkupWithoutViewer() {
		String html = "<div class=\"fm-comicfuz-episode fm-comicfuz-unavailable\">"
				+ "<p class=\"fm-comicfuz-notice\">有料話です。</p>"
				+ "</div>";
		ComicFuzWebViewSupport.Detection d = ComicFuzWebViewSupport.detect(html);
		assertTrue(d.hasEpisodeMarkup());
		assertFalse(d.hasViewerPlaceholder());
		assertTrue(d.getChapterIds().isEmpty());
	}

	@Test
	public void detect_rejectsInvalidChapterIds() {
		String html = "<div class=\"fm-comicfuz-episode\">"
				+ "<div class=\"fm-comicfuz-viewer\" data-fm-comicfuz-cid=\"0\"></div>"
				+ "<div class=\"fm-comicfuz-viewer\" data-fm-comicfuz-cid=\"-1\"></div>"
				+ "<div class=\"fm-comicfuz-viewer\" data-fm-comicfuz-cid=\"0123\"></div>"
				+ "<div class=\"fm-comicfuz-viewer\" data-fm-comicfuz-cid=\"2147483648\"></div>"
				+ "<div class=\"fm-comicfuz-viewer\" data-fm-comicfuz-cid=\"12\n34\"></div>"
				+ "<div class=\"fm-comicfuz-viewer\" data-fm-comicfuz-cid=\"\"></div>"
				+ "</div>";
		ComicFuzWebViewSupport.Detection d = ComicFuzWebViewSupport.detect(html);
		assertTrue(d.hasEpisodeMarkup());
		assertFalse(d.hasViewerPlaceholder());
		assertTrue(d.getChapterIds().isEmpty());
	}

	@Test
	public void buildViewerRequest_encodesExpectedProtobufFields() {
		byte[] encoded = ComicFuzWebViewSupport.buildViewerRequest(24407);
		List<ProtobufWire.Field> top = ProtobufWire.decode(encoded);

		List<ProtobufWire.Field> deviceInfo = ProtobufWire.firstMessage(top, 1);
		assertNotNull(deviceInfo);
		assertEquals(Long.valueOf(2L), ProtobufWire.firstVarint(deviceInfo, 3));
		assertEquals(Long.valueOf(0L), ProtobufWire.firstVarint(top, 2));
		assertEquals(Long.valueOf(24407L), ProtobufWire.firstVarint(top, 4));
	}

	@Test(expected = IllegalArgumentException.class)
	public void buildViewerRequest_rejectsNonPositiveChapterId() {
		ComicFuzWebViewSupport.buildViewerRequest(0);
	}

	@Test
	public void parseViewerResponse_extractsMainPagesAndExcludesAdsAndExtras() {
		byte[] p1 = buildImagePage(
				"/manga/page1.jpg.enc",
				TEST_AES_IV_HEX,
				TEST_AES_KEY_HEX,
				800,
				1200,
				false);
		byte[] pExtra = buildImagePage(
				"/manga/ad.jpg.enc",
				TEST_AES_IV_HEX,
				TEST_AES_KEY_HEX,
				800,
				600,
				true);
		byte[] pWebview = ProtobufWire.encodeStringField(2, "https://example.com/banner");
		byte[] pLastPage = ProtobufWire.encodeStringField(3, "end");
		byte[] pGoogleAds = ProtobufWire.encodeStringField(4, "ads");
		byte[] p2 = buildImagePage(
				"https://img.comic-fuz.com/manga/page2.png",
				"",
				"",
				720,
				1080,
				false);

		byte[] raw = buildViewerResponse(p1, pExtra, pWebview, pLastPage, pGoogleAds, p2);
		ComicFuzWebViewSupport.ParsedViewerResponse parsed =
				ComicFuzWebViewSupport.parseViewerResponse(raw);

		assertTrue(parsed.isOk());
		assertEquals(2, parsed.getPages().size());

		ComicFuzWebViewSupport.ViewerPage first = parsed.getPages().get(0);
		assertEquals("https://img.comic-fuz.com/manga/page1.jpg.enc", first.getUrl());
		// field 3 = IV、field 4 = Key が正しく対応していることを確認
		assertEquals(TEST_AES_IV_HEX, first.getAesIvHex());
		assertEquals(TEST_AES_KEY_HEX, first.getAesKeyHex());
		assertEquals(800, first.getWidth());
		assertEquals(1200, first.getHeight());
		assertEquals("ページ 1", first.getAlt());

		ComicFuzWebViewSupport.ViewerPage second = parsed.getPages().get(1);
		assertEquals("https://img.comic-fuz.com/manga/page2.png", second.getUrl());
		assertEquals("", second.getAesIvHex());
		assertEquals("", second.getAesKeyHex());
		assertEquals(720, second.getWidth());
		assertEquals(1080, second.getHeight());
		assertEquals("ページ 2", second.getAlt());
	}

	@Test
	public void parseViewerResponse_handlesEmptyInvalidMissingViewerDataAndErrors() {
		assertFalse(ComicFuzWebViewSupport.parseViewerResponse(new byte[0]).isOk());
		assertEquals("empty_protobuf",
				ComicFuzWebViewSupport.parseViewerResponse(new byte[0]).getError());

		assertFalse(ComicFuzWebViewSupport.parseViewerResponse(new byte[]{(byte) 0xFF}).isOk());
		assertEquals("invalid_protobuf",
				ComicFuzWebViewSupport.parseViewerResponse(new byte[]{(byte) 0xFF}).getError());

		// ViewerData (field 2) 欠損時は ok=true, 0 ページ
		byte[] noViewerData = ProtobufWire.encodeVarintField(1, 1L);
		ComicFuzWebViewSupport.ParsedViewerResponse emptyOk =
				ComicFuzWebViewSupport.parseViewerResponse(noViewerData);
		assertTrue(emptyOk.isOk());
		assertTrue(emptyOk.getPages().isEmpty());

		// 鍵のみ設定・IV 空は invalid_crypto_params
		byte[] badCrypto = buildViewerResponse(
				buildImagePage("/a.enc", "", TEST_AES_KEY_HEX, 100, 100, false));
		ComicFuzWebViewSupport.ParsedViewerResponse badRes =
				ComicFuzWebViewSupport.parseViewerResponse(badCrypto);
		assertFalse(badRes.isOk());
		assertEquals("invalid_crypto_params", badRes.getError());

		// 500 ページ超過は too_many_pages
		byte[][] pages = new byte[ComicFuzWebViewSupport.MAX_PAGES + 1][];
		for (int i = 0; i < pages.length; i++) {
			pages[i] = buildImagePage("/p" + i + ".jpg", "", "", 10, 10, false);
		}
		ComicFuzWebViewSupport.ParsedViewerResponse tooMany =
				ComicFuzWebViewSupport.parseViewerResponse(buildViewerResponse(pages));
		assertFalse(tooMany.isOk());
		assertEquals("too_many_pages", tooMany.getError());
	}

	@Test
	public void extractFuzImageToken_handlesMultipleCookiesAndValidation() {
		assertNull(ComicFuzWebViewSupport.extractFuzImageToken(null));
		assertNull(ComicFuzWebViewSupport.extractFuzImageToken(Collections.<String>emptyList()));

		List<String> headers = Arrays.asList(
				"other_cookie=value123; Path=/",
				"Set-Cookie: FUZ_IMAGE_TOKEN=first_valid_token; Path=/; HttpOnly",
				"fuz_image_token=short; Path=/",
				"fuz_image_token=final_valid.token~123/=+; Secure; SameSite=Lax"
		);
		assertEquals("final_valid.token~123/=+",
				ComicFuzWebViewSupport.extractFuzImageToken(headers));

		assertFalse(ComicFuzWebViewSupport.isValidFuzImageToken("bad"));
		assertFalse(ComicFuzWebViewSupport.isValidFuzImageToken("bad token with space"));
		assertFalse(ComicFuzWebViewSupport.isValidFuzImageToken("bad;token=123"));
		char[] tooLong = new char[257];
		Arrays.fill(tooLong, 'a');
		assertFalse(ComicFuzWebViewSupport.isValidFuzImageToken(new String(tooLong)));
		assertTrue(ComicFuzWebViewSupport.isValidFuzImageToken(TEST_FUZ_TOKEN));
	}

	@Test
	public void normalizeAndValidateImageUrl_enforcesStrictCdnPolicy() {
		assertEquals("https://img.comic-fuz.com/foo/bar.jpg",
				ComicFuzWebViewSupport.normalizeAssetUrl("/foo/bar.jpg"));
		assertEquals("https://img.comic-fuz.com/foo/bar.jpg?a=1",
				ComicFuzWebViewSupport.normalizeAssetUrl("https://img.comic-fuz.com/foo/bar.jpg?a=1"));

		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("//img.comic-fuz.com/foo.jpg"));
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("http://img.comic-fuz.com/foo.jpg"));
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("https://evil.example/foo.jpg"));
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("https://user@img.comic-fuz.com/foo.jpg"));
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("https://img.comic-fuz.com:8443/foo.jpg"));
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("https://img.comic-fuz.com/foo.jpg#frag"));
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("https://img.comic-fuz.com/../secret"));
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("https://img.comic-fuz.com/"));
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("https://img.comic-fuz.com/a b.jpg"));
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("https://img.comic-fuz.com/a\\b.jpg"));
		char[] longPath = new char[1025];
		Arrays.fill(longPath, 'a');
		assertNull(ComicFuzWebViewSupport.normalizeAssetUrl("/" + new String(longPath)));
	}

	@Test
	public void decryptAes256CbcAndMagicBytes_roundTripsAllSupportedFormats() {
		byte[][] samples = new byte[][]{SAMPLE_JPEG, SAMPLE_PNG, SAMPLE_WEBP, SAMPLE_GIF};
		String[] expectedMimes = new String[]{"image/jpeg", "image/png", "image/webp", "image/gif"};
		for (int i = 0; i < samples.length; i++) {
			byte[] enc = encryptAes256Cbc(samples[i], TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
			byte[] dec = ComicFuzWebViewSupport.decryptAes256Cbc(enc, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
			assertArrayEquals(samples[i], dec);
			assertEquals(expectedMimes[i], ComicFuzWebViewSupport.detectImageMimeFromMagicBytes(dec));
		}

		// 不正入力
		assertNull(ComicFuzWebViewSupport.decryptAes256Cbc(new byte[8], TEST_AES_KEY_HEX, TEST_AES_IV_HEX));
		assertNull(ComicFuzWebViewSupport.decryptAes256Cbc(new byte[17], TEST_AES_KEY_HEX, TEST_AES_IV_HEX));
		assertNull(ComicFuzWebViewSupport.decryptAes256Cbc(new byte[16], "bad", TEST_AES_IV_HEX));
		byte[] corrupted = encryptAes256Cbc(SAMPLE_JPEG, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
		corrupted[corrupted.length - 1] ^= 0xFF;
		assertNull(ComicFuzWebViewSupport.decryptAes256Cbc(corrupted, TEST_AES_KEY_HEX, TEST_AES_IV_HEX));

		// 非画像拒否
		assertNull(ComicFuzWebViewSupport.detectImageMimeFromMagicBytes(
				"<html><body>error</body></html>".getBytes(StandardCharsets.UTF_8)));
		assertNull(ComicFuzWebViewSupport.detectImageMimeFromMagicBytes(
				"<svg></svg>".getBytes(StandardCharsets.UTF_8)));
		assertNull(ComicFuzWebViewSupport.detectImageMimeFromMagicBytes(new byte[]{1, 2}));
	}

	@Test
	public void session_endToEndHidesSecretsSendsCookieAndDecryptsImage() {
		byte[] encryptedJpeg = encryptAes256Cbc(SAMPLE_JPEG, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
		byte[] apiBody = buildViewerResponse(
				buildImagePage("/manga/p1.enc", TEST_AES_IV_HEX, TEST_AES_KEY_HEX, 800, 1200, false),
				buildImagePage("/manga/ad.enc", TEST_AES_IV_HEX, TEST_AES_KEY_HEX, 800, 300, true)
		);

		MockHttpTransport transport = new MockHttpTransport((method, url, headers, body, maxBytes) -> {
			if (ComicFuzWebViewSupport.API_VIEWER_URL.equals(url)) {
				return new ComicFuzWebViewSupport.HttpResult(
						200,
						"application/protobuf",
						apiBody,
						Collections.singletonList("fuz_image_token=" + TEST_FUZ_TOKEN + "; Path=/; HttpOnly"),
						"");
			}
			if ("https://img.comic-fuz.com/manga/p1.enc".equals(url)) {
				return new ComicFuzWebViewSupport.HttpResult(
						200,
						"application/octet-stream",
						encryptedJpeg,
						Collections.<String>emptyList(),
						"");
			}
			return new ComicFuzWebViewSupport.HttpResult(404, "", null, null, "not_found");
		});

		AtomicLong clock = new AtomicLong(1_000_000L);
		ComicFuzWebViewSupport.Detection detection = new ComicFuzWebViewSupport.Detection(
				true, true, Collections.singletonList(24407));
		ComicFuzWebViewSupport.Session session =
				ComicFuzWebViewSupport.Session.createForTest(detection, transport, clock::get);

		// 未認可セッション・ホワイトリスト外 cid は拒否
		assertEquals(403, session.handleViewerRequest("bad", "24407").getStatusCode());
		assertEquals(400, session.handleViewerRequest(session.getSessionToken(), "99999").getStatusCode());

		ComicFuzWebViewSupport.EndpointResponse viewerRes =
				session.handleViewerRequest(session.getSessionToken(), "24407");
		assertEquals(200, viewerRes.getStatusCode());
		assertEquals("nosniff", viewerRes.getHeaders().get("X-Content-Type-Options"));
		assertEquals("no-store", viewerRes.getHeaders().get("Cache-Control"));

		String jsonText = new String(viewerRes.getBody(), StandardCharsets.UTF_8);
		assertFalse(jsonText.contains(TEST_FUZ_TOKEN));
		assertFalse(jsonText.contains(TEST_AES_KEY_HEX));
		assertFalse(jsonText.contains(TEST_AES_IV_HEX));
		assertFalse(jsonText.contains("img.comic-fuz.com"));

		JsonObject root = JsonParser.parseString(jsonText).getAsJsonObject();
		assertTrue(root.get("ok").getAsBoolean());
		assertEquals(24407, root.get("chapterId").getAsInt());
		assertEquals(1, root.get("totalPages").getAsInt());
		JsonArray pages = root.getAsJsonArray("pages");
		String token = pages.get(0).getAsJsonObject().get("token").getAsString();

		// API リクエストの検証（POST + Origin/Referer + Protobuf ボディ）
		assertEquals("POST", transport.requestedMethods.get(0));
		assertEquals(ComicFuzWebViewSupport.ORIGIN_URL, transport.requestedHeaders.get(0).get("Origin"));
		assertEquals(ComicFuzWebViewSupport.REFERER_URL, transport.requestedHeaders.get(0).get("Referer"));
		assertArrayEquals(
				ComicFuzWebViewSupport.buildViewerRequest(24407),
				transport.requestedBodies.get(0));

		// 画像中継・Cookie 送信・復号検証
		ComicFuzWebViewSupport.EndpointResponse imgRes =
				session.handleImageRequest(session.getSessionToken(), token);
		assertEquals(200, imgRes.getStatusCode());
		assertEquals("image/jpeg", imgRes.getMimeType());
		assertEquals("nosniff", imgRes.getHeaders().get("X-Content-Type-Options"));
		assertEquals("no-store", imgRes.getHeaders().get("Cache-Control"));
		assertArrayEquals(SAMPLE_JPEG, imgRes.getBody());
		assertEquals("GET", transport.requestedMethods.get(1));
		assertEquals("fuz_image_token=" + TEST_FUZ_TOKEN,
				transport.requestedHeaders.get(1).get("Cookie"));

		// TTL 期限切れは 403
		clock.set(1_000_000L + ComicFuzWebViewSupport.IMAGE_TOKEN_TTL_MILLIS + 1L);
		assertEquals(403, session.handleImageRequest(session.getSessionToken(), token).getStatusCode());

		// close() 後は 403 かつ cancelAll() 呼び出し
		session.close();
		assertTrue(session.isClosed());
		assertTrue(transport.cancelled.get());
		assertEquals(403, session.handleViewerRequest(session.getSessionToken(), "24407").getStatusCode());
	}

	@Test
	public void session_handlesUnavailableStatusesEmptyPagesMissingTokenAndRedirect() {
		int[] unavailableStatuses = new int[]{401, 402, 403, 404, 410};
		ComicFuzWebViewSupport.Detection detection = new ComicFuzWebViewSupport.Detection(
				true, true, Collections.singletonList(123));

		for (int status : unavailableStatuses) {
			MockHttpTransport t = new MockHttpTransport((m, u, h, b, max) ->
					new ComicFuzWebViewSupport.HttpResult(status, "", null, null, ""));
			ComicFuzWebViewSupport.Session s =
					ComicFuzWebViewSupport.Session.createForTest(detection, t, () -> 0L);
			ComicFuzWebViewSupport.EndpointResponse res =
					s.handleViewerRequest(s.getSessionToken(), "123");
			assertEquals(200, res.getStatusCode());
			JsonObject json = JsonParser.parseString(
					new String(res.getBody(), StandardCharsets.UTF_8)).getAsJsonObject();
			assertFalse(json.get("ok").getAsBoolean());
			assertEquals("episode_unavailable", json.get("error").getAsString());
			assertEquals(status, json.get("httpStatus").getAsInt());
		}

		// 0 ページ時は HTTP 200 episode_unavailable (httpStatus=200)
		MockHttpTransport emptyTransport = new MockHttpTransport((m, u, h, b, max) ->
				new ComicFuzWebViewSupport.HttpResult(200, "application/protobuf",
						buildViewerResponse(), null, ""));
		ComicFuzWebViewSupport.Session emptySession =
				ComicFuzWebViewSupport.Session.createForTest(detection, emptyTransport, () -> 0L);
		JsonObject emptyJson = JsonParser.parseString(new String(
				emptySession.handleViewerRequest(emptySession.getSessionToken(), "123").getBody(),
				StandardCharsets.UTF_8)).getAsJsonObject();
		assertEquals("episode_unavailable", emptyJson.get("error").getAsString());
		assertEquals(200, emptyJson.get("httpStatus").getAsInt());

		// Set-Cookie 欠落時は 502 missing_image_token
		byte[] onePage = buildViewerResponse(
				buildImagePage("/p1.jpg", "", "", 100, 100, false));
		MockHttpTransport noCookieTransport = new MockHttpTransport((m, u, h, b, max) ->
				new ComicFuzWebViewSupport.HttpResult(200, "application/protobuf", onePage, null, ""));
		ComicFuzWebViewSupport.Session noCookieSession =
				ComicFuzWebViewSupport.Session.createForTest(detection, noCookieTransport, () -> 0L);
		ComicFuzWebViewSupport.EndpointResponse noCookieRes =
				noCookieSession.handleViewerRequest(noCookieSession.getSessionToken(), "123");
		assertEquals(502, noCookieRes.getStatusCode());
		assertTrue(new String(noCookieRes.getBody(), StandardCharsets.UTF_8)
				.contains("missing_image_token"));

		// API 3xx リダイレクトは 502 redirect_forbidden
		MockHttpTransport redirectApiTransport = new MockHttpTransport((m, u, h, b, max) ->
				new ComicFuzWebViewSupport.HttpResult(302, "", null, null, ""));
		ComicFuzWebViewSupport.Session redirectApiSession =
				ComicFuzWebViewSupport.Session.createForTest(detection, redirectApiTransport, () -> 0L);
		ComicFuzWebViewSupport.EndpointResponse redirectApiRes =
				redirectApiSession.handleViewerRequest(redirectApiSession.getSessionToken(), "123");
		assertEquals(502, redirectApiRes.getStatusCode());
		assertTrue(new String(redirectApiRes.getBody(), StandardCharsets.UTF_8)
				.contains("redirect_forbidden"));

		// 画像 CDN 3xx リダイレクトは 502 redirect_forbidden
		MockHttpTransport redirectImgTransport = new MockHttpTransport((m, u, h, b, max) -> {
			if (ComicFuzWebViewSupport.API_VIEWER_URL.equals(u)) {
				return new ComicFuzWebViewSupport.HttpResult(
						200,
						"application/protobuf",
						onePage,
						Collections.singletonList("fuz_image_token=" + TEST_FUZ_TOKEN),
						"");
			}
			return new ComicFuzWebViewSupport.HttpResult(302, "", null, null, "");
		});
		ComicFuzWebViewSupport.Session redirectImgSession =
				ComicFuzWebViewSupport.Session.createForTest(detection, redirectImgTransport, () -> 0L);
		JsonObject viewerJson = JsonParser.parseString(new String(
				redirectImgSession.handleViewerRequest(redirectImgSession.getSessionToken(), "123").getBody(),
				StandardCharsets.UTF_8)).getAsJsonObject();
		String pageToken = viewerJson.getAsJsonArray("pages").get(0).getAsJsonObject()
				.get("token").getAsString();
		ComicFuzWebViewSupport.EndpointResponse redirectImgRes =
				redirectImgSession.handleImageRequest(redirectImgSession.getSessionToken(), pageToken);
		assertEquals(502, redirectImgRes.getStatusCode());
		assertTrue(new String(redirectImgRes.getBody(), StandardCharsets.UTF_8)
				.contains("redirect_forbidden"));
	}

	@Test
	public void assetEndpointCssAndScriptTag_matchContract() {
		assertEquals("comicfuz/comicfuz-renderer.js",
				ComicFuzWebViewSupport.resolveAssetPath(ComicFuzWebViewSupport.RENDERER_JS_URL));
		assertNull(ComicFuzWebViewSupport.resolveAssetPath(
				ComicFuzWebViewSupport.RENDERER_JS_URL + "?x=1"));

		ComicFuzWebViewSupport.ParsedEndpointRequest viewerReq =
				ComicFuzWebViewSupport.parseEndpointRequest(
						ComicFuzWebViewSupport.VIEWER_ENDPOINT_URL + "?session=abc&cid=24407");
		assertNotNull(viewerReq);
		assertEquals(ComicFuzWebViewSupport.EndpointKind.VIEWER, viewerReq.getKind());
		assertEquals("abc", viewerReq.getQueryParams().get("session"));
		assertEquals("24407", viewerReq.getQueryParams().get("cid"));

		ComicFuzWebViewSupport.ParsedEndpointRequest imageReq =
				ComicFuzWebViewSupport.parseEndpointRequest(
						ComicFuzWebViewSupport.IMAGE_ENDPOINT_URL + "?session=abc&token=def");
		assertNotNull(imageReq);
		assertEquals(ComicFuzWebViewSupport.EndpointKind.IMAGE, imageReq.getKind());
		assertEquals("def", imageReq.getQueryParams().get("token"));

		assertNull(ComicFuzWebViewSupport.parseEndpointRequest(
				"http://appassets.androidplatform.net/comicfuz/viewer?cid=1"));
		assertNull(ComicFuzWebViewSupport.parseEndpointRequest(
				"https://evil.example/comicfuz/viewer?cid=1"));

		String lightCss = ComicFuzWebViewSupport.getComicFuzCss(false);
		String darkCss = ComicFuzWebViewSupport.getComicFuzCss(true);
		String[] requiredSelectors = new String[]{
				".fm-comicfuz-episode",
				".fm-comicfuz-header",
				".fm-comicfuz-title",
				".fm-comicfuz-meta",
				".fm-comicfuz-thumbnail",
				"img.fm-comicfuz-thumbnail-img",
				".fm-comicfuz-pages",
				".fm-comicfuz-page",
				"img.fm-comicfuz-img",
				".fm-comicfuz-status",
				".fm-comicfuz-notice",
				".fm-comicfuz-retry",
				".fm-comicfuz-fallback-link"
		};
		for (String sel : requiredSelectors) {
			assertTrue("light CSS missing " + sel, lightCss.contains(sel));
			assertTrue("dark CSS missing " + sel, darkCss.contains(sel));
		}
		assertTrue(lightCss.contains("#f6f8fa"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.08)"));

		String validToken = "0123456789abcdef0123456789abcdef";
		String tag = ComicFuzWebViewSupport.buildScriptTag(validToken);
		assertEquals("<script src=\"" + ComicFuzWebViewSupport.RENDERER_JS_URL
				+ "\" data-comicfuz-session=\"" + validToken + "\" defer></script>", tag);
		assertEquals("", ComicFuzWebViewSupport.buildScriptTag("invalid"));
		assertEquals("", ComicFuzWebViewSupport.buildScriptTag(null));
	}
}
