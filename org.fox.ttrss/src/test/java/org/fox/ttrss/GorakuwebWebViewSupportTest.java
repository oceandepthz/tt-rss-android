package org.fox.ttrss;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.fox.ttrss.util.GorakuwebWebViewSupport;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * GorakuwebWebViewSupport の単体テスト。
 */
public class GorakuwebWebViewSupportTest {

	private static final String TITLE_ID = "1778636663673823603";
	private static final String EPISODE_ID = "3245449538020182016";
	private static final String LARGE_EPISODE_ID = "9059676375964869019";
	private static final String BASE_URL =
			"https://gorakuweb-content.akamaized.net/cloud/8832/4851/5322/1/1/fee282";
	private static final String ACCESS_KEY =
			"st=1797293212~exp=1797304012~acl=/cloud/8832/4851/5322/1/1/fee282*~hmac=04867ff8ebd0d51e";
	private static final String TEST_AES_KEY_HEX = "94c57bdaaa7a4e3da02c3356dc56c275";
	private static final String TEST_AES_IV_HEX = "059dcaf5041c5739a814008e443f1dde";

	private static final byte[] SAMPLE_WEBP = new byte[]{
			'R', 'I', 'F', 'F', 0x20, 0x00, 0x00, 0x00,
			'W', 'E', 'B', 'P', 'V', 'P', '8', ' ',
			0x10, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04
	};
	private static final byte[] SAMPLE_JPEG = new byte[]{
			(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
			0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 0x01
	};
	private static final byte[] SAMPLE_PNG = new byte[]{
			(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n',
			0x00, 0x00, 0x00, 0x0D
	};

	private static final Gson GSON = new Gson();

	private interface MockResponder {
		GorakuwebWebViewSupport.HttpResult respond(
				String method,
				String url,
				Map<String, String> headers,
				int maxBytes) throws IOException;
	}

	private static final class MockHttpTransport implements GorakuwebWebViewSupport.HttpTransport {
		final AtomicBoolean cancelled = new AtomicBoolean(false);
		final List<String> requestedMethods = new ArrayList<>();
		final List<String> requestedUrls = new ArrayList<>();
		final List<Map<String, String>> requestedHeaders = new ArrayList<>();
		private final MockResponder responder;

		MockHttpTransport(MockResponder responder) {
			this.responder = responder;
		}

		@Override
		public GorakuwebWebViewSupport.HttpResult request(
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

	private static byte[] encryptAes128Cbc(byte[] plaintext, String keyHex, String ivHex) {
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

	private static JsonObject makeFreeProps(String episodeId, JsonArray pages) {
		JsonObject props = new JsonObject();
		props.addProperty("titleId", TITLE_ID);
		props.addProperty("episodeId", episodeId);
		props.addProperty("base", BASE_URL);
		props.addProperty("accessKey", ACCESS_KEY);
		props.addProperty("keyBytes", TEST_AES_KEY_HEX);
		props.addProperty("ivBytes", TEST_AES_IV_HEX);
		props.addProperty("title", "第１話");
		props.addProperty("seriesTitle", "イメル・フウリ");
		props.addProperty("author", "こうの史代");
		props.addProperty("closeAt", "$undefined");

		JsonObject metadata = new JsonObject();
		metadata.addProperty("count", pages.size());
		metadata.add("pages", pages);
		props.add("metadata", metadata);
		return props;
	}

	private static JsonObject makePage(int page, String filename, int width, int height) {
		JsonObject obj = new JsonObject();
		obj.addProperty("page", page);
		obj.addProperty("filename", filename);
		obj.addProperty("width", width);
		obj.addProperty("height", height);
		return obj;
	}

	private static String buildRscHtml(JsonObject props, boolean includeModuleRef, boolean splitChunks) {
		StringBuilder stream = new StringBuilder();
		if (includeModuleRef) {
			stream.append("30:I[16456,[\"$4\",\"$5\"],\"Episode\"]\n");
			stream.append("14:[\"$\",\"$L30\",null,").append(GSON.toJson(props)).append("]\n");
		} else {
			stream.append("14:{\"root\":").append(GSON.toJson(props)).append("}\n");
		}
		return wrapFlightStreamInHtml(stream.toString(), splitChunks);
	}

	private static String wrapFlightStreamInHtml(String stream, boolean splitChunks) {
		StringBuilder scripts = new StringBuilder();
		if (splitChunks) {
			int mid = stream.length() / 2;
			String part1 = stream.substring(0, mid);
			String part2 = stream.substring(mid);
			scripts.append("<script>self.__next_f.push([1,").append(GSON.toJson(part1)).append("])</script>");
			scripts.append("<script>self.__next_f.push([1,").append(GSON.toJson(part2)).append("])</script>");
		} else {
			scripts.append("<script>self.__next_f.push([1,").append(GSON.toJson(stream)).append("])</script>");
		}
		return "<!DOCTYPE html><html lang=\"ja\"><head><meta charset=\"utf-8\"></head><body>"
				+ scripts + "</body></html>";
	}

	@Test
	public void detect_freeLargeIdUnavailableAndInvalid_behavesCorrectly() {
		assertEquals(GorakuwebWebViewSupport.Detection.NONE, GorakuwebWebViewSupport.detect(null));
		assertEquals(GorakuwebWebViewSupport.Detection.NONE, GorakuwebWebViewSupport.detect(""));
		assertEquals(
				GorakuwebWebViewSupport.Detection.NONE,
				GorakuwebWebViewSupport.detect("<p>通常記事</p>"));

		String freeHtml = "<div class=\"fm-gorakuweb-episode\">"
				+ "<div class=\"fm-gorakuweb-viewer\" data-fm-gorakuweb-tid=\"" + TITLE_ID + "\" "
				+ "data-fm-gorakuweb-eid=\"" + LARGE_EPISODE_ID + "\" "
				+ "data-fm-gorakuweb-permalink=\"https://gorakuweb.com/episode/" + TITLE_ID + "/" + LARGE_EPISODE_ID + "\">"
				+ "<p class=\"fm-gorakuweb-status\">漫画ページを読み込んでいます…</p>"
				+ "</div>"
				+ "<div class=\"fm-gorakuweb-viewer\" data-fm-gorakuweb-tid=\"" + TITLE_ID + "\" "
				+ "data-fm-gorakuweb-eid=\"" + LARGE_EPISODE_ID + "\"></div>"
				+ "</div>";
		GorakuwebWebViewSupport.Detection d1 = GorakuwebWebViewSupport.detect(freeHtml);
		assertTrue(d1.hasEpisodeMarkup());
		assertTrue(d1.hasViewerPlaceholder());
		assertEquals(1, d1.getViewers().size());
		assertEquals(TITLE_ID, d1.getViewers().get(0).getTitleId());
		assertEquals(LARGE_EPISODE_ID, d1.getViewers().get(0).getEpisodeId());

		// 有料案内カードは CSS のみ有効・JS 無効
		String unavailableHtml = "<div class=\"fm-gorakuweb-episode fm-gorakuweb-unavailable\">"
				+ "<p class=\"fm-gorakuweb-notice\">有料エピソード</p></div>";
		GorakuwebWebViewSupport.Detection d2 = GorakuwebWebViewSupport.detect(unavailableHtml);
		assertTrue(d2.hasEpisodeMarkup());
		assertFalse(d2.hasViewerPlaceholder());
		assertTrue(d2.getViewers().isEmpty());

		// 先頭 0・制御文字・非数値・26 桁超は除外
		String tooLongId = "12345678901234567890123456";
		String invalidHtml = "<div class=\"fm-gorakuweb-viewer\" data-fm-gorakuweb-tid=\"0123\" data-fm-gorakuweb-eid=\"1\"></div>"
				+ "<div class=\"fm-gorakuweb-viewer\" data-fm-gorakuweb-tid=\"123\" data-fm-gorakuweb-eid=\"abc\"></div>"
				+ "<div class=\"fm-gorakuweb-viewer\" data-fm-gorakuweb-tid=\"123\n\" data-fm-gorakuweb-eid=\"1\"></div>"
				+ "<div class=\"fm-gorakuweb-viewer\" data-fm-gorakuweb-tid=\"" + tooLongId + "\" data-fm-gorakuweb-eid=\"1\"></div>";
		GorakuwebWebViewSupport.Detection d3 = GorakuwebWebViewSupport.detect(invalidHtml);
		assertTrue(d3.hasEpisodeMarkup());
		assertFalse(d3.hasViewerPlaceholder());
		assertTrue(d3.getViewers().isEmpty());
	}

	@Test
	public void validators_enforceEntityIdCdnAndRedirectAllowlists() {
		assertTrue(GorakuwebWebViewSupport.isValidEntityId(TITLE_ID));
		assertTrue(GorakuwebWebViewSupport.isValidEntityId(LARGE_EPISODE_ID));
		assertFalse(GorakuwebWebViewSupport.isValidEntityId(""));
		assertFalse(GorakuwebWebViewSupport.isValidEntityId("0123"));
		assertFalse(GorakuwebWebViewSupport.isValidEntityId("123\n"));
		assertFalse(GorakuwebWebViewSupport.isValidEntityId("123abc"));
		assertFalse(GorakuwebWebViewSupport.isValidEntityId("12345678901234567890123456"));

		assertEquals(
				"https://gorakuweb.com/episode/" + TITLE_ID + "/" + EPISODE_ID,
				GorakuwebWebViewSupport.buildEpisodeUrl(TITLE_ID, EPISODE_ID));
		assertNull(GorakuwebWebViewSupport.buildEpisodeUrl("0", EPISODE_ID));

		assertTrue(GorakuwebWebViewSupport.isAllowedCdnUrl(BASE_URL + "/1?__token__=" + ACCESS_KEY));
		assertFalse(GorakuwebWebViewSupport.isAllowedCdnUrl("http://gorakuweb-content.akamaized.net/cloud/1"));
		assertFalse(GorakuwebWebViewSupport.isAllowedCdnUrl("https://gorakuweb-asset.akamaized.net/cloud/1"));
		assertFalse(GorakuwebWebViewSupport.isAllowedCdnUrl("https://127.0.0.1/cloud/1"));
		assertFalse(GorakuwebWebViewSupport.isAllowedCdnUrl("https://gorakuweb-content.akamaized.net:8443/cloud/1"));
		assertFalse(GorakuwebWebViewSupport.isAllowedCdnUrl("https://user@gorakuweb-content.akamaized.net/cloud/1"));
		assertFalse(GorakuwebWebViewSupport.isAllowedCdnUrl("https://gorakuweb-content.akamaized.net/cloud/../secret"));
		assertFalse(GorakuwebWebViewSupport.isAllowedCdnUrl("https://gorakuweb-content.akamaized.net/cloud/1#frag"));
		assertFalse(GorakuwebWebViewSupport.isAllowedCdnUrl("https://gorakuweb-content.akamaized.net/"));

		String current = "https://gorakuweb.com/episode/" + TITLE_ID + "/" + EPISODE_ID;
		assertEquals(
				"https://gorakuweb.com/episode/" + TITLE_ID + "/999",
				GorakuwebWebViewSupport.resolveAllowedEpisodeRedirectUrl(
						current, "/episode/" + TITLE_ID + "/999"));
		assertEquals(
				"https://gorakuweb.com/episode/" + TITLE_ID + "/999",
				GorakuwebWebViewSupport.resolveAllowedEpisodeRedirectUrl(
						current, "https://gorakuweb.com/episode/" + TITLE_ID + "/999"));
		assertNull(GorakuwebWebViewSupport.resolveAllowedEpisodeRedirectUrl(
				current, "https://evil.example/episode/1/2"));
		assertNull(GorakuwebWebViewSupport.resolveAllowedEpisodeRedirectUrl(
				current, "http://gorakuweb.com/episode/1/2"));
		assertNull(GorakuwebWebViewSupport.resolveAllowedEpisodeRedirectUrl(
				current, "https://gorakuweb.com:8443/episode/1/2"));
		assertNull(GorakuwebWebViewSupport.resolveAllowedEpisodeRedirectUrl(
				current, "https://gorakuweb.com/episode/1/2\n"));
	}

	@Test
	public void flightParsing_handlesSplitChunksHugeHtmlUtf8TextRefAndSorting() {
		JsonArray unsortedPages = new JsonArray();
		unsortedPages.add(makePage(2, "2", 844, 1200));
		unsortedPages.add(makePage(1, "1", 844, 1200));
		unsortedPages.add(makePage(2, "2b", 844, 1200));

		JsonObject props = makeFreeProps(LARGE_EPISODE_ID, unsortedPages);
		String singleHtml = buildRscHtml(props, true, false);
		String splitHtml = buildRscHtml(props, true, true);
		String fallbackHtml = buildRscHtml(props, false, false);

		JsonObject pSingle = GorakuwebWebViewSupport.extractEpisodePropsFromHtml(singleHtml);
		JsonObject pSplit = GorakuwebWebViewSupport.extractEpisodePropsFromHtml(splitHtml);
		JsonObject pFallback = GorakuwebWebViewSupport.extractEpisodePropsFromHtml(fallbackHtml);
		assertNotNull(pSingle);
		assertNotNull(pSplit);
		assertNotNull(pFallback);
		assertEquals("", pSingle.get("closeAt").getAsString());

		GorakuwebWebViewSupport.ParsedViewerResponse parsed =
				GorakuwebWebViewSupport.parseReadablePages(pSingle);
		assertNotNull(parsed);
		assertTrue(parsed.isOk());
		assertEquals(TEST_AES_KEY_HEX, parsed.getAesKeyHex());
		assertEquals(TEST_AES_IV_HEX, parsed.getAesIvHex());
		assertEquals(3, parsed.getPages().size());
		// page 昇順・同値時は元出現順（1 -> 2 -> 2b）
		assertTrue(parsed.getPages().get(0).getUrl().contains("/1?__token__="));
		assertEquals("ページ 1", parsed.getPages().get(0).getAlt());
		assertTrue(parsed.getPages().get(1).getUrl().contains("/2?__token__="));
		assertEquals("ページ 2", parsed.getPages().get(1).getAlt());
		assertTrue(parsed.getPages().get(2).getUrl().contains("/2b?__token__="));
		assertEquals("ページ 3", parsed.getPages().get(2).getAlt());

		// 巨大 HTML + 日本語 UTF-8 バイト長 T チャンク（"テスト説明文" = 18 bytes = 0x12）
		StringBuilder filler = new StringBuilder();
		for (int i = 0; i < 10000; i++) {
			filler.append("ダミーABC");
		}
		JsonObject propsWithTextRef = makeFreeProps(EPISODE_ID, unsortedPages);
		propsWithTextRef.addProperty("seriesDescription", "$1f");
		String stream = "1f:T12,テスト説明文\n"
				+ "30:I[16456,[\"$4\"],\"Episode\"]\n"
				+ "14:[\"$\",\"$L30\",null," + GSON.toJson(propsWithTextRef) + "]\n";
		String hugeHtml = "<!DOCTYPE html><html><body><!-- " + filler + " -->"
				+ "<script>self.__next_f.push([1," + GSON.toJson(stream) + "])</script>"
				+ "</body></html>";
		JsonObject parsedHuge = GorakuwebWebViewSupport.extractEpisodePropsFromHtml(hugeHtml);
		assertNotNull(parsedHuge);
		assertEquals("テスト説明文", parsedHuge.get("seriesDescription").getAsString());

		// クローズ話（base/accessKey/pages 欠落）は null
		JsonObject closed = new JsonObject();
		closed.addProperty("titleId", TITLE_ID);
		closed.addProperty("episodeId", EPISODE_ID);
		closed.addProperty("seriesTitle", "イメル・フウリ");
		assertNull(GorakuwebWebViewSupport.parseReadablePages(closed));

		// 不正 filename（.. や /）は null
		JsonArray badFilenamePages = new JsonArray();
		badFilenamePages.add(makePage(1, "../secret", 844, 1200));
		assertNull(GorakuwebWebViewSupport.parseReadablePages(makeFreeProps(EPISODE_ID, badFilenamePages)));

		// 不正 accessKey（空白・# 含む）は null
		JsonObject badKeyProps = makeFreeProps(EPISODE_ID, unsortedPages);
		badKeyProps.addProperty("accessKey", "st=1#frag");
		assertNull(GorakuwebWebViewSupport.parseReadablePages(badKeyProps));

		// 500 ページ超過は null
		JsonArray overPages = new JsonArray();
		for (int i = 1; i <= GorakuwebWebViewSupport.MAX_PAGES + 1; i++) {
			overPages.add(makePage(i, String.valueOf(i), 844, 1200));
		}
		assertNull(GorakuwebWebViewSupport.parseReadablePages(makeFreeProps(EPISODE_ID, overPages)));
	}

	@Test
	public void decryptAes128CbcAndMagicBytes_validateImages() {
		byte[] encWebp = encryptAes128Cbc(SAMPLE_WEBP, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
		byte[] encJpeg = encryptAes128Cbc(SAMPLE_JPEG, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
		byte[] encPng = encryptAes128Cbc(SAMPLE_PNG, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);

		assertArrayEquals(
				SAMPLE_WEBP,
				GorakuwebWebViewSupport.decryptAes128Cbc(encWebp, TEST_AES_KEY_HEX, TEST_AES_IV_HEX));
		assertArrayEquals(
				SAMPLE_JPEG,
				GorakuwebWebViewSupport.decryptAes128Cbc(encJpeg, TEST_AES_KEY_HEX, TEST_AES_IV_HEX));
		assertArrayEquals(
				SAMPLE_PNG,
				GorakuwebWebViewSupport.decryptAes128Cbc(encPng, TEST_AES_KEY_HEX, TEST_AES_IV_HEX));

		assertEquals("image/webp", GorakuwebWebViewSupport.detectImageMimeFromMagicBytes(SAMPLE_WEBP));
		assertEquals("image/jpeg", GorakuwebWebViewSupport.detectImageMimeFromMagicBytes(SAMPLE_JPEG));
		assertEquals("image/png", GorakuwebWebViewSupport.detectImageMimeFromMagicBytes(SAMPLE_PNG));
		assertNull(GorakuwebWebViewSupport.detectImageMimeFromMagicBytes(
				"<html>not image</html>".getBytes(StandardCharsets.UTF_8)));

		// 16 バイト非倍数・破損・誤鍵・64 hex 鍵・空入力は null
		assertNull(GorakuwebWebViewSupport.decryptAes128Cbc(new byte[15], TEST_AES_KEY_HEX, TEST_AES_IV_HEX));
		byte[] broken = Arrays.copyOf(encWebp, encWebp.length);
		broken[broken.length - 1] ^= (byte) 0xFF;
		assertNull(GorakuwebWebViewSupport.decryptAes128Cbc(broken, TEST_AES_KEY_HEX, TEST_AES_IV_HEX));
		assertNull(GorakuwebWebViewSupport.decryptAes128Cbc(encWebp, "00000000000000000000000000000000", TEST_AES_IV_HEX));
		assertNull(GorakuwebWebViewSupport.decryptAes128Cbc(encWebp, TEST_AES_KEY_HEX + TEST_AES_KEY_HEX, TEST_AES_IV_HEX));
		assertNull(GorakuwebWebViewSupport.decryptAes128Cbc(new byte[0], TEST_AES_KEY_HEX, TEST_AES_IV_HEX));
	}

	@Test
	public void session_endToEndDecryptsAndHidesSecrets() {
		byte[] encWebp = encryptAes128Cbc(SAMPLE_WEBP, TEST_AES_KEY_HEX, TEST_AES_IV_HEX);
		byte[] encHtml = encryptAes128Cbc(
				"<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8),
				TEST_AES_KEY_HEX,
				TEST_AES_IV_HEX);

		JsonArray pages = new JsonArray();
		pages.add(makePage(1, "1", 844, 1200));
		pages.add(makePage(2, "2", 844, 1200));
		String rscHtml = buildRscHtml(makeFreeProps(EPISODE_ID, pages), true, false);
		String epUrl = "https://gorakuweb.com/episode/" + TITLE_ID + "/" + EPISODE_ID;

		MockHttpTransport transport = new MockHttpTransport((method, url, headers, maxBytes) -> {
			if (epUrl.equals(url)) {
				return new GorakuwebWebViewSupport.HttpResult(
						200, "text/html", "", rscHtml.getBytes(StandardCharsets.UTF_8), "");
			}
			if (url.startsWith(BASE_URL + "/1?__token__=")) {
				return new GorakuwebWebViewSupport.HttpResult(
						200, "application/octet-stream", "", encWebp, "");
			}
			if (url.startsWith(BASE_URL + "/2?__token__=")) {
				return new GorakuwebWebViewSupport.HttpResult(
						200, "application/octet-stream", "", encHtml, "");
			}
			return new GorakuwebWebViewSupport.HttpResult(404, "text/plain", "", new byte[0], "");
		});

		GorakuwebWebViewSupport.Detection detection = GorakuwebWebViewSupport.detect(
				"<div class=\"fm-gorakuweb-viewer\" data-fm-gorakuweb-tid=\"" + TITLE_ID + "\" "
						+ "data-fm-gorakuweb-eid=\"" + EPISODE_ID + "\"></div>");
		AtomicLong clock = new AtomicLong(1_700_000_000_000L);
		GorakuwebWebViewSupport.Session session =
				GorakuwebWebViewSupport.Session.createForTest(detection, transport, clock::get);

		GorakuwebWebViewSupport.EndpointResponse viewerRes =
				session.handleViewerRequest(session.getSessionToken(), TITLE_ID, EPISODE_ID);
		assertEquals(200, viewerRes.getStatusCode());
		String jsonStr = new String(viewerRes.getBody(), StandardCharsets.UTF_8);
		assertFalse(jsonStr.contains(TEST_AES_KEY_HEX));
		assertFalse(jsonStr.contains(TEST_AES_IV_HEX));
		assertFalse(jsonStr.contains(ACCESS_KEY));
		assertFalse(jsonStr.contains("gorakuweb-content.akamaized.net"));

		JsonObject obj = JsonParser.parseString(jsonStr).getAsJsonObject();
		assertTrue(obj.get("ok").getAsBoolean());
		assertEquals(2, obj.get("totalPages").getAsInt());
		JsonArray resPages = obj.getAsJsonArray("pages");
		String tok1 = resPages.get(0).getAsJsonObject().get("token").getAsString();
		String tok2 = resPages.get(1).getAsJsonObject().get("token").getAsString();

		GorakuwebWebViewSupport.EndpointResponse imgRes =
				session.handleImageRequest(session.getSessionToken(), tok1);
		assertEquals(200, imgRes.getStatusCode());
		assertEquals("image/webp", imgRes.getMimeType());
		assertEquals("nosniff", imgRes.getHeaders().get("X-Content-Type-Options"));
		assertEquals("no-store", imgRes.getHeaders().get("Cache-Control"));
		assertArrayEquals(SAMPLE_WEBP, imgRes.getBody());
		assertEquals("https://gorakuweb.com", transport.requestedHeaders.get(1).get("Origin"));
		assertEquals("https://gorakuweb.com/", transport.requestedHeaders.get(1).get("Referer"));

		// 非画像マジックバイトは 502 invalid_image_magic
		GorakuwebWebViewSupport.EndpointResponse badMagicRes =
				session.handleImageRequest(session.getSessionToken(), tok2);
		assertEquals(502, badMagicRes.getStatusCode());
		assertTrue(new String(badMagicRes.getBody(), StandardCharsets.UTF_8).contains("invalid_image_magic"));

		// TTL 期限切れは 403
		clock.addAndGet(GorakuwebWebViewSupport.IMAGE_TOKEN_TTL_MILLIS + 1L);
		assertEquals(403, session.handleImageRequest(session.getSessionToken(), tok1).getStatusCode());

		// close() 後は遮断 & 通信キャンセル
		session.close();
		assertTrue(session.isClosed());
		assertTrue(transport.cancelled.get());
		assertEquals(
				403,
				session.handleViewerRequest(session.getSessionToken(), TITLE_ID, EPISODE_ID).getStatusCode());
	}

	@Test
	public void session_handlesRedirectsUnavailableStatusesAndSecurityGuards() {
		String epUrl = "https://gorakuweb.com/episode/" + TITLE_ID + "/" + EPISODE_ID;
		String redirectedUrl = "https://gorakuweb.com/episode/" + TITLE_ID + "/999";
		JsonArray pages = new JsonArray();
		pages.add(makePage(1, "1", 844, 1200));
		String rscHtml = buildRscHtml(makeFreeProps(EPISODE_ID, pages), true, false);
		GorakuwebWebViewSupport.Detection detection = GorakuwebWebViewSupport.detect(
				"<div class=\"fm-gorakuweb-viewer\" data-fm-gorakuweb-tid=\"" + TITLE_ID + "\" "
						+ "data-fm-gorakuweb-eid=\"" + EPISODE_ID + "\"></div>");

		// 1. 同一ホスト 302 リダイレクト追従（1 回成功）
		MockHttpTransport sameHostRedirect = new MockHttpTransport((m, u, h, max) -> {
			if (epUrl.equals(u)) {
				return new GorakuwebWebViewSupport.HttpResult(302, "", "/episode/" + TITLE_ID + "/999", new byte[0], "");
			}
			if (redirectedUrl.equals(u)) {
				return new GorakuwebWebViewSupport.HttpResult(200, "text/html", "", rscHtml.getBytes(StandardCharsets.UTF_8), "");
			}
			return new GorakuwebWebViewSupport.HttpResult(404, "", "", new byte[0], "");
		});
		GorakuwebWebViewSupport.Session s1 =
				GorakuwebWebViewSupport.Session.createForTest(detection, sameHostRedirect, () -> 1000L);
		assertEquals(200, s1.handleViewerRequest(s1.getSessionToken(), TITLE_ID, EPISODE_ID).getStatusCode());

		// 2. リダイレクト上限超過（3 回連続 302）は 502 too_many_redirects
		AtomicInteger hopCounter = new AtomicInteger(0);
		MockHttpTransport loopRedirect = new MockHttpTransport((m, u, h, max) -> {
			int n = hopCounter.incrementAndGet();
			return new GorakuwebWebViewSupport.HttpResult(
					302, "", "/episode/" + TITLE_ID + "/" + (1000 + n), new byte[0], "");
		});
		GorakuwebWebViewSupport.Session s2 =
				GorakuwebWebViewSupport.Session.createForTest(detection, loopRedirect, () -> 1000L);
		GorakuwebWebViewSupport.EndpointResponse loopRes =
				s2.handleViewerRequest(s2.getSessionToken(), TITLE_ID, EPISODE_ID);
		assertEquals(502, loopRes.getStatusCode());
		assertTrue(new String(loopRes.getBody(), StandardCharsets.UTF_8).contains("too_many_redirects"));

		// 3. 外部ホスト 302 リダイレクトは 502 invalid_redirect_host
		MockHttpTransport evilRedirect = new MockHttpTransport((m, u, h, max) ->
				new GorakuwebWebViewSupport.HttpResult(302, "", "https://evil.example/phish", new byte[0], ""));
		GorakuwebWebViewSupport.Session s3 =
				GorakuwebWebViewSupport.Session.createForTest(detection, evilRedirect, () -> 1000L);
		GorakuwebWebViewSupport.EndpointResponse evilRes =
				s3.handleViewerRequest(s3.getSessionToken(), TITLE_ID, EPISODE_ID);
		assertEquals(502, evilRes.getStatusCode());
		assertTrue(new String(evilRes.getBody(), StandardCharsets.UTF_8).contains("invalid_redirect_host"));

		// 4. 404 / 410 / クローズ話は 200 episode_unavailable
		for (int code : new int[]{404, 410}) {
			MockHttpTransport t = new MockHttpTransport((m, u, h, max) ->
					new GorakuwebWebViewSupport.HttpResult(code, "text/plain", "", new byte[0], ""));
			GorakuwebWebViewSupport.Session s =
					GorakuwebWebViewSupport.Session.createForTest(detection, t, () -> 1000L);
			GorakuwebWebViewSupport.EndpointResponse res =
					s.handleViewerRequest(s.getSessionToken(), TITLE_ID, EPISODE_ID);
			assertEquals(200, res.getStatusCode());
			assertTrue(new String(res.getBody(), StandardCharsets.UTF_8).contains("episode_unavailable"));
		}
		JsonObject closedProps = new JsonObject();
		closedProps.addProperty("titleId", TITLE_ID);
		closedProps.addProperty("episodeId", EPISODE_ID);
		String closedHtml = buildRscHtml(closedProps, true, false);
		MockHttpTransport closedTransport = new MockHttpTransport((m, u, h, max) ->
				new GorakuwebWebViewSupport.HttpResult(200, "text/html", "", closedHtml.getBytes(StandardCharsets.UTF_8), ""));
		GorakuwebWebViewSupport.Session sClosed =
				GorakuwebWebViewSupport.Session.createForTest(detection, closedTransport, () -> 1000L);
		GorakuwebWebViewSupport.EndpointResponse closedRes =
				sClosed.handleViewerRequest(sClosed.getSessionToken(), TITLE_ID, EPISODE_ID);
		assertEquals(200, closedRes.getStatusCode());
		assertTrue(new String(closedRes.getBody(), StandardCharsets.UTF_8).contains("episode_unavailable"));

		// 5. 画像取得時の 302 リダイレクト禁止（502 redirect_forbidden）
		MockHttpTransport imgRedirect = new MockHttpTransport((m, u, h, max) -> {
			if (epUrl.equals(u)) {
				return new GorakuwebWebViewSupport.HttpResult(200, "text/html", "", rscHtml.getBytes(StandardCharsets.UTF_8), "");
			}
			return new GorakuwebWebViewSupport.HttpResult(302, "", "https://127.0.0.1/secret", new byte[0], "");
		});
		GorakuwebWebViewSupport.Session sImgRedir =
				GorakuwebWebViewSupport.Session.createForTest(detection, imgRedirect, () -> 1000L);
		GorakuwebWebViewSupport.EndpointResponse vr =
				sImgRedir.handleViewerRequest(sImgRedir.getSessionToken(), TITLE_ID, EPISODE_ID);
		String tok = JsonParser.parseString(new String(vr.getBody(), StandardCharsets.UTF_8))
				.getAsJsonObject().getAsJsonArray("pages").get(0).getAsJsonObject().get("token").getAsString();
		GorakuwebWebViewSupport.EndpointResponse ir =
				sImgRedir.handleImageRequest(sImgRedir.getSessionToken(), tok);
		assertEquals(502, ir.getStatusCode());
		assertTrue(new String(ir.getBody(), StandardCharsets.UTF_8).contains("redirect_forbidden"));

		// 6. 未許可 target は 400 / 不正セッションは 403
		assertEquals(400, s1.handleViewerRequest(s1.getSessionToken(), TITLE_ID, "999999").getStatusCode());
		assertEquals(403, s1.handleViewerRequest("wrong-session", TITLE_ID, EPISODE_ID).getStatusCode());
	}

	@Test
	public void endpointParsingCssAndScriptTag_workAsExpected() {
		assertEquals(
				"gorakuweb/gorakuweb-renderer.js",
				GorakuwebWebViewSupport.resolveAssetPath(GorakuwebWebViewSupport.RENDERER_JS_URL));
		assertNull(GorakuwebWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/gorakuweb/other.js"));

		GorakuwebWebViewSupport.ParsedEndpointRequest viewerReq =
				GorakuwebWebViewSupport.parseEndpointRequest(
						"https://appassets.androidplatform.net/gorakuweb/viewer?session=abc&tid=" + TITLE_ID + "&eid=" + EPISODE_ID);
		assertNotNull(viewerReq);
		assertEquals(GorakuwebWebViewSupport.EndpointKind.VIEWER, viewerReq.getKind());
		assertEquals(TITLE_ID, viewerReq.getQueryParams().get("tid"));
		assertEquals(EPISODE_ID, viewerReq.getQueryParams().get("eid"));

		GorakuwebWebViewSupport.ParsedEndpointRequest imageReq =
				GorakuwebWebViewSupport.parseEndpointRequest(
						"https://appassets.androidplatform.net/gorakuweb/image?session=abc&token=def");
		assertNotNull(imageReq);
		assertEquals(GorakuwebWebViewSupport.EndpointKind.IMAGE, imageReq.getKind());
		assertEquals("def", imageReq.getQueryParams().get("token"));

		assertNull(GorakuwebWebViewSupport.parseEndpointRequest(
				"http://appassets.androidplatform.net/gorakuweb/viewer"));

		String lightCss = GorakuwebWebViewSupport.getGorakuwebCss(false);
		String darkCss = GorakuwebWebViewSupport.getGorakuwebCss(true);
		String[] requiredSelectors = new String[]{
				".fm-gorakuweb-episode",
				".fm-gorakuweb-header",
				".fm-gorakuweb-title",
				".fm-gorakuweb-meta",
				".fm-gorakuweb-pages",
				".fm-gorakuweb-page",
				".fm-gorakuweb-img",
				".fm-gorakuweb-status",
				".fm-gorakuweb-thumbnail",
				".fm-gorakuweb-thumbnail img",
				".fm-gorakuweb-intro",
				".fm-gorakuweb-notice",
				".fm-gorakuweb-retry",
				".fm-gorakuweb-fallback-link"
		};
		for (String selector : requiredSelectors) {
			assertTrue("Missing selector in light CSS: " + selector, lightCss.contains(selector));
			assertTrue("Missing selector in dark CSS: " + selector, darkCss.contains(selector));
		}
		assertTrue(lightCss.contains("#f6f8fa"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.08)"));

		String token = "0123456789abcdef0123456789abcdef";
		String tag = GorakuwebWebViewSupport.buildScriptTag(token);
		assertTrue(tag.contains(GorakuwebWebViewSupport.RENDERER_JS_URL));
		assertTrue(tag.contains("data-gorakuweb-session=\"" + token + "\""));
		assertTrue(tag.contains("defer"));
		assertEquals("", GorakuwebWebViewSupport.buildScriptTag("invalid"));
	}
}
