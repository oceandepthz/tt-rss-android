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

import org.fox.ttrss.util.ProtobufWire;
import org.fox.ttrss.util.ShogakukanWebViewSupport;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * ShogakukanWebViewSupport の単体テスト。
 */
public class ShogakukanWebViewSupportTest {

	private static final String TEST_AES_KEY_HEX =
			"00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
	private static final String TEST_AES_IV_HEX =
			"0102030405060708090a0b0c0d0e0f10";

	private static final byte[] SAMPLE_WEBP = new byte[]{
			'R', 'I', 'F', 'F', 0x20, 0x00, 0x00, 0x00,
			'W', 'E', 'B', 'P', 'V', 'P', '8', ' ',
			0x10, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04
	};

	private interface MockResponder {
		ShogakukanWebViewSupport.HttpResult respond(
				String method,
				String url,
				Map<String, String> headers,
				int maxBytes) throws IOException;
	}

	private static final class MockHttpTransport implements ShogakukanWebViewSupport.HttpTransport {
		final AtomicBoolean cancelled = new AtomicBoolean(false);
		final List<String> requestedMethods = new ArrayList<>();
		final List<String> requestedUrls = new ArrayList<>();
		final List<Map<String, String>> requestedHeaders = new ArrayList<>();
		private final MockResponder responder;

		MockHttpTransport(MockResponder responder) {
			this.responder = responder;
		}

		@Override
		public ShogakukanWebViewSupport.HttpResult request(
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

	private static byte[] concat(byte[]... arrays) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (byte[] arr : arrays) {
			out.write(arr, 0, arr.length);
		}
		return out.toByteArray();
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

	private static byte[] buildMangaOneResponse(
			List<String> imageUrls,
			String aesKey,
			String aesIv,
			boolean includePromoAction) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (int i = 0; i < imageUrls.size(); i++) {
			byte[] imgMsg = concat(
					ProtobufWire.encodeStringField(1, imageUrls.get(i)),
					ProtobufWire.encodeVarintField(2, 720L),
					ProtobufWire.encodeVarintField(3, 1020L));
			byte[] pageMsg = ProtobufWire.encodeBytesField(1, imgMsg);
			byte[] chunk = ProtobufWire.encodeBytesField(1, pageMsg);
			out.write(chunk, 0, chunk.length);
		}
		if (includePromoAction) {
			byte[] promoAction = ProtobufWire.encodeStringField(1, "https://app.manga-one.com/promo/ad.webp");
			byte[] promoPage = ProtobufWire.encodeBytesField(2, promoAction);
			byte[] chunk = ProtobufWire.encodeBytesField(1, promoPage);
			out.write(chunk, 0, chunk.length);
		}
		if (!aesKey.isEmpty()) {
			byte[] k = ProtobufWire.encodeStringField(3, aesKey);
			out.write(k, 0, k.length);
		}
		if (!aesIv.isEmpty()) {
			byte[] iv = ProtobufWire.encodeStringField(4, aesIv);
			out.write(iv, 0, iv.length);
		}
		return out.toByteArray();
	}

	private static byte[] buildCorocoroResponse(
			List<String> pageUrls,
			String aesKey,
			String aesIv,
			boolean includeBanners) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		if (includeBanners) {
			byte[] beforeBanner = ProtobufWire.encodeStringField(1, "https://img.www.corocoro.jp/banner/before.webp");
			byte[] chunk = ProtobufWire.encodeBytesField(3, beforeBanner);
			out.write(chunk, 0, chunk.length);
		}
		for (int i = 0; i < pageUrls.size(); i++) {
			// 注意: コロコロは #2=height, #3=width
			byte[] pageMsg = concat(
					ProtobufWire.encodeStringField(1, pageUrls.get(i)),
					ProtobufWire.encodeVarintField(2, 2048L),
					ProtobufWire.encodeVarintField(3, 1414L),
					ProtobufWire.encodeStringField(4, "P" + (i + 1)));
			byte[] chunk = ProtobufWire.encodeBytesField(2, pageMsg);
			out.write(chunk, 0, chunk.length);
		}
		if (includeBanners) {
			byte[] afterBanner = ProtobufWire.encodeStringField(1, "https://img.www.corocoro.jp/banner/after.webp");
			byte[] chunk = ProtobufWire.encodeBytesField(4, afterBanner);
			out.write(chunk, 0, chunk.length);
		}
		if (!aesKey.isEmpty()) {
			byte[] k = ProtobufWire.encodeStringField(19, aesKey);
			out.write(k, 0, k.length);
		}
		if (!aesIv.isEmpty()) {
			byte[] iv = ProtobufWire.encodeStringField(20, aesIv);
			out.write(iv, 0, iv.length);
		}
		return out.toByteArray();
	}

	@Test
	public void detect_mangaOneAndCorocoroAndUnavailable_behavesCorrectly() {
		assertEquals(ShogakukanWebViewSupport.Detection.NONE, ShogakukanWebViewSupport.detect(null));
		assertEquals(ShogakukanWebViewSupport.Detection.NONE, ShogakukanWebViewSupport.detect(""));
		assertEquals(
				ShogakukanWebViewSupport.Detection.NONE,
				ShogakukanWebViewSupport.detect("<p>通常記事</p>"));

		String mangaOneHtml = "<div class=\"fm-shogakukan-episode\">"
				+ "<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"mangaone\" "
				+ "data-fm-shogakukan-tid=\"28498\" data-fm-shogakukan-cid=\"362506\" "
				+ "data-fm-shogakukan-permalink=\"https://manga-one.com/manga/28498/chapter/362506\">"
				+ "<p class=\"fm-shogakukan-status\">漫画ページを読み込んでいます…</p>"
				+ "</div></div>";
		ShogakukanWebViewSupport.Detection d1 = ShogakukanWebViewSupport.detect(mangaOneHtml);
		assertTrue(d1.hasEpisodeMarkup());
		assertTrue(d1.hasViewerPlaceholder());
		assertEquals(1, d1.getViewers().size());
		assertEquals("mangaone", d1.getViewers().get(0).getSite());
		assertEquals(28498, d1.getViewers().get(0).getTitleId());
		assertEquals(362506, d1.getViewers().get(0).getChapterId());

		// コロコロは tid="0" でも tid 省略でも有効
		String corocoroHtml = "<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"corocoro\" "
				+ "data-fm-shogakukan-cid=\"44808\"></div>"
				+ "<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"corocoro\" "
				+ "data-fm-shogakukan-tid=\"0\" data-fm-shogakukan-cid=\"44808\"></div>";
		ShogakukanWebViewSupport.Detection d2 = ShogakukanWebViewSupport.detect(corocoroHtml);
		assertTrue(d2.hasEpisodeMarkup());
		assertTrue(d2.hasViewerPlaceholder());
		assertEquals(1, d2.getViewers().size());
		assertEquals(0, d2.getViewers().get(0).getTitleId());
		assertEquals(44808, d2.getViewers().get(0).getChapterId());

		// 有料案内カードは CSS のみ有効・JS 無効
		String unavailableHtml = "<div class=\"fm-shogakukan-episode fm-shogakukan-unavailable\">"
				+ "<p class=\"fm-shogakukan-notice\">有料エピソード</p></div>";
		ShogakukanWebViewSupport.Detection d3 = ShogakukanWebViewSupport.detect(unavailableHtml);
		assertTrue(d3.hasEpisodeMarkup());
		assertFalse(d3.hasViewerPlaceholder());
		assertTrue(d3.getViewers().isEmpty());

		// 不正属性は除外
		String invalidHtml = "<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"mangaone\" "
				+ "data-fm-shogakukan-tid=\"0\" data-fm-shogakukan-cid=\"362506\"></div>"
				+ "<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"unknown\" "
				+ "data-fm-shogakukan-tid=\"1\" data-fm-shogakukan-cid=\"2\"></div>"
				+ "<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"corocoro\" "
				+ "data-fm-shogakukan-tid=\"abc\" data-fm-shogakukan-cid=\"44808\"></div>";
		ShogakukanWebViewSupport.Detection d4 = ShogakukanWebViewSupport.detect(invalidHtml);
		assertTrue(d4.hasEpisodeMarkup());
		assertFalse(d4.hasViewerPlaceholder());
		assertTrue(d4.getViewers().isEmpty());
	}

	@Test
	public void urlBuildersAndCdnValidation_enforceAllowlist() {
		assertEquals(Arrays.asList("mangaone", "corocoro"), ShogakukanWebViewSupport.supportedSites());
		assertEquals(
				"https://manga-one.com/manga/28498/chapter/362506",
				ShogakukanWebViewSupport.buildEpisodeUrl("mangaone", 28498, 362506));
		assertEquals(
				"https://www.corocoro.jp/chapter/44808/viewer",
				ShogakukanWebViewSupport.buildEpisodeUrl("corocoro", 0, 44808));
		assertNull(ShogakukanWebViewSupport.buildEpisodeUrl("mangaone", 0, 362506));
		assertNull(ShogakukanWebViewSupport.buildEpisodeUrl("corocoro", 0, 0));

		assertEquals(
				"https://manga-one.com/api/client?rq=viewer_v2&title_id=28498&chapter_id=362506"
						+ "&free_point=0&event_point=0&paid_point=0",
				ShogakukanWebViewSupport.buildApiUrl("mangaone", 28498, 362506));
		assertEquals(
				"https://www.corocoro.jp/api/csr?rq=chapter/viewer&chapter_id=44808"
						+ "&use_ticket=0&event_point=0&paid_point=0",
				ShogakukanWebViewSupport.buildApiUrl("corocoro", 0, 44808));

		assertTrue(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"mangaone", "https://app.manga-one.com/img/p1.webp.enc?Expires=1"));
		assertTrue(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"corocoro", "https://img.www.corocoro.jp/pages/1.enc"));

		// サイト越境・非HTTPS・不正URL拒否
		assertFalse(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"mangaone", "https://img.www.corocoro.jp/pages/1.enc"));
		assertFalse(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"corocoro", "https://app.manga-one.com/img/p1.enc"));
		assertFalse(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"mangaone", "http://app.manga-one.com/img/p1.enc"));
		assertFalse(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"mangaone", "https://app.manga-one.com:8443/img/p1.enc"));
		assertFalse(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"mangaone", "https://user@app.manga-one.com/img/p1.enc"));
		assertFalse(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"mangaone", "https://app.manga-one.com/img/../secret.enc"));
		assertFalse(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"mangaone", "https://app.manga-one.com/img/p1.enc#frag"));
		assertFalse(ShogakukanWebViewSupport.isAllowedCdnUrl(
				"mangaone", "https://app.manga-one.com/"));
	}

	@Test
	public void parseViewerResponse_extractsMangaOneAndCorocoroPagesAndFiltersAds() {
		byte[] moBin = buildMangaOneResponse(
				Arrays.asList(
						"https://app.manga-one.com/v1/page1.webp.enc",
						"https://app.manga-one.com/v1/page2.webp.enc"),
				TEST_AES_KEY_HEX.toUpperCase(),
				TEST_AES_IV_HEX.toUpperCase(),
				true);
		ShogakukanWebViewSupport.ParsedViewerResponse moParsed =
				ShogakukanWebViewSupport.parseViewerResponse("mangaone", moBin);
		assertTrue(moParsed.isOk());
		assertTrue(moParsed.isEncrypted());
		assertEquals(TEST_AES_KEY_HEX, moParsed.getAesKeyHex());
		assertEquals(TEST_AES_IV_HEX, moParsed.getAesIvHex());
		assertEquals(2, moParsed.getPages().size());
		assertEquals(720, moParsed.getPages().get(0).getWidth());
		assertEquals(1020, moParsed.getPages().get(0).getHeight());

		byte[] ccBin = buildCorocoroResponse(
				Arrays.asList(
						"https://img.www.corocoro.jp/ch/1.webp.enc",
						"https://img.www.corocoro.jp/ch/2.webp.enc"),
				TEST_AES_KEY_HEX,
				TEST_AES_IV_HEX,
				true);
		ShogakukanWebViewSupport.ParsedViewerResponse ccParsed =
				ShogakukanWebViewSupport.parseViewerResponse("corocoro", ccBin);
		assertTrue(ccParsed.isOk());
		assertTrue(ccParsed.isEncrypted());
		assertEquals(2, ccParsed.getPages().size());
		// コロコロ #2=height(2048), #3=width(1414) が正しくマッピングされること
		assertEquals(1414, ccParsed.getPages().get(0).getWidth());
		assertEquals(2048, ccParsed.getPages().get(0).getHeight());
		assertEquals("P1", ccParsed.getPages().get(0).getAlt());

		// 非暗号化ページ（鍵/IV なし、拡張子 .webp）は透過許可
		byte[] plainBin = buildCorocoroResponse(
				Arrays.asList("https://img.www.corocoro.jp/ch/1.webp"),
				"",
				"",
				false);
		ShogakukanWebViewSupport.ParsedViewerResponse plainParsed =
				ShogakukanWebViewSupport.parseViewerResponse("corocoro", plainBin);
		assertTrue(plainParsed.isOk());
		assertFalse(plainParsed.isEncrypted());

		// .enc なのに鍵なしは拒否
		byte[] missingKeyBin = buildMangaOneResponse(
				Arrays.asList("https://app.manga-one.com/v1/page1.enc"),
				"",
				"",
				false);
		ShogakukanWebViewSupport.ParsedViewerResponse missingKeyParsed =
				ShogakukanWebViewSupport.parseViewerResponse("mangaone", missingKeyBin);
		assertFalse(missingKeyParsed.isOk());
		assertEquals("missing_crypto_params", missingKeyParsed.getError());

		// 500 ページ超過拒否
		List<String> overPages = new ArrayList<>();
		for (int i = 0; i <= ShogakukanWebViewSupport.MAX_PAGES; i++) {
			overPages.add("https://app.manga-one.com/v1/p" + i + ".webp");
		}
		ShogakukanWebViewSupport.ParsedViewerResponse overParsed =
				ShogakukanWebViewSupport.parseViewerResponse(
						"mangaone", buildMangaOneResponse(overPages, "", "", false));
		assertFalse(overParsed.isOk());
		assertEquals("too_many_pages", overParsed.getError());
	}

	@Test
	public void decryptAndMagicBytes_validateEncryptedAndPlainImages() {
		byte[] cipherBytes = encryptAes256Cbc(SAMPLE_WEBP, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
		byte[] decrypted = ShogakukanWebViewSupport.decryptAes256Cbc(
				cipherBytes, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
		assertArrayEquals(SAMPLE_WEBP, decrypted);

		// 破損暗号文・不正鍵・空入力は null
		byte[] broken = Arrays.copyOf(cipherBytes, cipherBytes.length);
		broken[broken.length - 1] ^= (byte) 0xFF;
		assertNull(ShogakukanWebViewSupport.decryptAes256Cbc(broken, TEST_AES_KEY_HEX, TEST_AES_IV_HEX));
		assertNull(ShogakukanWebViewSupport.decryptAes256Cbc(cipherBytes, "short", TEST_AES_IV_HEX));
		assertNull(ShogakukanWebViewSupport.decryptAes256Cbc(new byte[0], TEST_AES_KEY_HEX, TEST_AES_IV_HEX));

		assertEquals("image/webp", ShogakukanWebViewSupport.detectImageMimeFromMagicBytes(SAMPLE_WEBP));
		assertEquals("image/jpeg", ShogakukanWebViewSupport.detectImageMimeFromMagicBytes(
				new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}));
		assertEquals("image/png", ShogakukanWebViewSupport.detectImageMimeFromMagicBytes(
				new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}));
		assertEquals("image/gif", ShogakukanWebViewSupport.detectImageMimeFromMagicBytes(
				"GIF89a1234".getBytes(StandardCharsets.US_ASCII)));
		assertEquals("image/avif", ShogakukanWebViewSupport.detectImageMimeFromMagicBytes(
				new byte[]{0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'a', 'v', 'i', 'f'}));
		assertNull(ShogakukanWebViewSupport.detectImageMimeFromMagicBytes(
				"<html>not image</html>".getBytes(StandardCharsets.UTF_8)));
	}

	@Test
	public void session_mangaOneAndCorocoroEndToEnd_decryptsAndHidesSecrets() {
		byte[] encryptedWebp = encryptAes256Cbc(SAMPLE_WEBP, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
		byte[] moProto = buildMangaOneResponse(
				Arrays.asList("https://app.manga-one.com/ch/p1.webp.enc"),
				TEST_AES_KEY_HEX,
				TEST_AES_IV_HEX,
				true);
		byte[] ccProto = buildCorocoroResponse(
				Arrays.asList("https://img.www.corocoro.jp/ch/p1.webp"),
				"",
				"",
				true);

		MockHttpTransport transport = new MockHttpTransport((method, url, headers, maxBytes) -> {
			if (url.startsWith("https://manga-one.com/api/client")) {
				return new ShogakukanWebViewSupport.HttpResult(200, "application/x-protobuf", moProto, "");
			}
			if (url.startsWith("https://www.corocoro.jp/api/csr")) {
				return new ShogakukanWebViewSupport.HttpResult(200, "application/x-protobuf", ccProto, "");
			}
			if ("https://app.manga-one.com/ch/p1.webp.enc".equals(url)) {
				return new ShogakukanWebViewSupport.HttpResult(200, "application/octet-stream", encryptedWebp, "");
			}
			if ("https://img.www.corocoro.jp/ch/p1.webp".equals(url)) {
				return new ShogakukanWebViewSupport.HttpResult(200, "image/webp", SAMPLE_WEBP, "");
			}
			return new ShogakukanWebViewSupport.HttpResult(404, "text/plain", new byte[0], "");
		});

		String html = "<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"mangaone\" "
				+ "data-fm-shogakukan-tid=\"28498\" data-fm-shogakukan-cid=\"362506\"></div>"
				+ "<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"corocoro\" "
				+ "data-fm-shogakukan-tid=\"0\" data-fm-shogakukan-cid=\"44808\"></div>";
		ShogakukanWebViewSupport.Detection detection = ShogakukanWebViewSupport.detect(html);
		AtomicLong clock = new AtomicLong(1_700_000_000_000L);
		ShogakukanWebViewSupport.Session session =
				ShogakukanWebViewSupport.Session.createForTest(detection, transport, clock::get);

		// 1. マンガワン（POST + AES-256-CBC 復号）
		ShogakukanWebViewSupport.EndpointResponse moViewerRes =
				session.handleViewerRequest(session.getSessionToken(), "mangaone", "28498", "362506");
		assertEquals(200, moViewerRes.getStatusCode());
		String moJsonStr = new String(moViewerRes.getBody(), StandardCharsets.UTF_8);
		assertFalse(moJsonStr.contains(TEST_AES_KEY_HEX));
		assertFalse(moJsonStr.contains(TEST_AES_IV_HEX));
		assertFalse(moJsonStr.contains("app.manga-one.com"));

		assertEquals("POST", transport.requestedMethods.get(0));
		assertEquals("https://manga-one.com", transport.requestedHeaders.get(0).get("Origin"));
		assertEquals("https://manga-one.com/", transport.requestedHeaders.get(0).get("Referer"));

		JsonObject moObj = JsonParser.parseString(moJsonStr).getAsJsonObject();
		assertTrue(moObj.get("ok").getAsBoolean());
		JsonArray moPages = moObj.getAsJsonArray("pages");
		assertEquals(1, moPages.size());
		String moToken = moPages.get(0).getAsJsonObject().get("token").getAsString();

		ShogakukanWebViewSupport.EndpointResponse moImgRes =
				session.handleImageRequest(session.getSessionToken(), moToken);
		assertEquals(200, moImgRes.getStatusCode());
		assertEquals("image/webp", moImgRes.getMimeType());
		assertEquals("nosniff", moImgRes.getHeaders().get("X-Content-Type-Options"));
		assertEquals("no-store", moImgRes.getHeaders().get("Cache-Control"));
		assertArrayEquals(SAMPLE_WEBP, moImgRes.getBody());

		// 2. コロコロ（PUT + 非暗号化透過）
		ShogakukanWebViewSupport.EndpointResponse ccViewerRes =
				session.handleViewerRequest(session.getSessionToken(), "corocoro", "", "44808");
		assertEquals(200, ccViewerRes.getStatusCode());
		assertEquals("PUT", transport.requestedMethods.get(2));
		assertEquals("https://www.corocoro.jp", transport.requestedHeaders.get(2).get("Origin"));
		JsonObject ccObj = JsonParser.parseString(
				new String(ccViewerRes.getBody(), StandardCharsets.UTF_8)).getAsJsonObject();
		JsonObject ccPage0 = ccObj.getAsJsonArray("pages").get(0).getAsJsonObject();
		assertEquals(1414, ccPage0.get("width").getAsInt());
		assertEquals(2048, ccPage0.get("height").getAsInt());
		assertEquals("P1", ccPage0.get("alt").getAsString());

		ShogakukanWebViewSupport.EndpointResponse ccImgRes =
				session.handleImageRequest(session.getSessionToken(), ccPage0.get("token").getAsString());
		assertEquals(200, ccImgRes.getStatusCode());
		assertArrayEquals(SAMPLE_WEBP, ccImgRes.getBody());

		// 3. TTL 期限切れは 403
		clock.addAndGet(ShogakukanWebViewSupport.IMAGE_TOKEN_TTL_MILLIS + 1L);
		ShogakukanWebViewSupport.EndpointResponse expiredRes =
				session.handleImageRequest(session.getSessionToken(), moToken);
		assertEquals(403, expiredRes.getStatusCode());

		// 4. セッション終了後は遮断 & 通信キャンセル
		session.close();
		assertTrue(session.isClosed());
		assertTrue(transport.cancelled.get());
		assertEquals(
				403,
				session.handleViewerRequest(session.getSessionToken(), "mangaone", "28498", "362506")
						.getStatusCode());
	}

	@Test
	public void session_unavailableStatusesAndRedirectsAndSecurityGuards() {
		int[] unavailableCodes = new int[]{307, 401, 403, 404, 410};
		for (int code : unavailableCodes) {
			MockHttpTransport transport = new MockHttpTransport((m, u, h, max) ->
					new ShogakukanWebViewSupport.HttpResult(code, "text/plain", new byte[0], ""));
			ShogakukanWebViewSupport.Detection det = ShogakukanWebViewSupport.detect(
					"<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"mangaone\" "
							+ "data-fm-shogakukan-tid=\"1\" data-fm-shogakukan-cid=\"2\"></div>");
			ShogakukanWebViewSupport.Session session =
					ShogakukanWebViewSupport.Session.createForTest(det, transport, () -> 1000L);
			ShogakukanWebViewSupport.EndpointResponse res =
					session.handleViewerRequest(session.getSessionToken(), "mangaone", "1", "2");
			assertEquals(200, res.getStatusCode());
			JsonObject obj = JsonParser.parseString(
					new String(res.getBody(), StandardCharsets.UTF_8)).getAsJsonObject();
			assertFalse(obj.get("ok").getAsBoolean());
			assertEquals("episode_unavailable", obj.get("error").getAsString());
		}

		// 302 リダイレクト禁止
		MockHttpTransport redirectTransport = new MockHttpTransport((m, u, h, max) ->
				new ShogakukanWebViewSupport.HttpResult(302, "text/html", new byte[0], ""));
		ShogakukanWebViewSupport.Detection det = ShogakukanWebViewSupport.detect(
				"<div class=\"fm-shogakukan-viewer\" data-fm-shogakukan-site=\"corocoro\" "
						+ "data-fm-shogakukan-tid=\"0\" data-fm-shogakukan-cid=\"99\"></div>");
		ShogakukanWebViewSupport.Session redirectSession =
				ShogakukanWebViewSupport.Session.createForTest(det, redirectTransport, () -> 1000L);
		ShogakukanWebViewSupport.EndpointResponse redirRes =
				redirectSession.handleViewerRequest(redirectSession.getSessionToken(), "corocoro", "0", "99");
		assertEquals(502, redirRes.getStatusCode());
		assertTrue(new String(redirRes.getBody(), StandardCharsets.UTF_8).contains("redirect_forbidden"));

		// 未許可 target / 不正セッション
		assertEquals(400, redirectSession.handleViewerRequest(
				redirectSession.getSessionToken(), "corocoro", "0", "100").getStatusCode());
		assertEquals(403, redirectSession.handleViewerRequest(
				"wrong-session", "corocoro", "0", "99").getStatusCode());
	}

	@Test
	public void endpointParsingCssAndScriptTag_workAsExpected() {
		assertEquals(
				"shogakukan/shogakukan-renderer.js",
				ShogakukanWebViewSupport.resolveAssetPath(ShogakukanWebViewSupport.RENDERER_JS_URL));
		assertNull(ShogakukanWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/shogakukan/other.js"));

		ShogakukanWebViewSupport.ParsedEndpointRequest viewerReq =
				ShogakukanWebViewSupport.parseEndpointRequest(
						"https://appassets.androidplatform.net/shogakukan/viewer?session=abc&site=mangaone&tid=1&cid=2");
		assertNotNull(viewerReq);
		assertEquals(ShogakukanWebViewSupport.EndpointKind.VIEWER, viewerReq.getKind());
		assertEquals("mangaone", viewerReq.getQueryParams().get("site"));

		ShogakukanWebViewSupport.ParsedEndpointRequest imageReq =
				ShogakukanWebViewSupport.parseEndpointRequest(
						"https://appassets.androidplatform.net/shogakukan/image?session=abc&token=def");
		assertNotNull(imageReq);
		assertEquals(ShogakukanWebViewSupport.EndpointKind.IMAGE, imageReq.getKind());
		assertEquals("def", imageReq.getQueryParams().get("token"));

		assertNull(ShogakukanWebViewSupport.parseEndpointRequest(
				"http://appassets.androidplatform.net/shogakukan/viewer"));

		String lightCss = ShogakukanWebViewSupport.getShogakukanCss(false);
		String darkCss = ShogakukanWebViewSupport.getShogakukanCss(true);
		String[] requiredSelectors = new String[]{
				".fm-shogakukan-episode",
				".fm-shogakukan-header",
				".fm-shogakukan-title",
				".fm-shogakukan-meta",
				".fm-shogakukan-thumbnail",
				"img.fm-shogakukan-thumbnail-img",
				".fm-shogakukan-intro",
				".fm-shogakukan-pages",
				".fm-shogakukan-page",
				"img.fm-shogakukan-img",
				".fm-shogakukan-status",
				".fm-shogakukan-notice",
				".fm-shogakukan-retry",
				".fm-shogakukan-fallback-link"
		};
		for (String selector : requiredSelectors) {
			assertTrue("Missing selector in light CSS: " + selector, lightCss.contains(selector));
			assertTrue("Missing selector in dark CSS: " + selector, darkCss.contains(selector));
		}
		assertTrue(lightCss.contains("#f6f8fa"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.08)"));

		String token = "0123456789abcdef0123456789abcdef";
		String tag = ShogakukanWebViewSupport.buildScriptTag(token);
		assertTrue(tag.contains(ShogakukanWebViewSupport.RENDERER_JS_URL));
		assertTrue(tag.contains("data-shogakukan-session=\"" + token + "\""));
		assertTrue(tag.contains("defer"));
		assertEquals("", ShogakukanWebViewSupport.buildScriptTag("invalid"));
	}
}
