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

import org.fox.ttrss.util.YanmagaWebViewSupport;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * YanmagaWebViewSupport の単体テスト。
 */
public class YanmagaWebViewSupportTest {

	private static final List<String> SAMPLE_PTBL = Arrays.asList(
			"=8-8-4-HHHHHHFGHEDDDAAEGi1zZ203KTrqXDoesQWvEFLtkcmnJgxRYywflbCAHNapSd4VPuhIMjU-7658_9OB",
			"=8-8-4-HAFGGCCBDFFHFGFBY8gnEUSIdQskDPr6bWluz_5yoBChTAJvN2GpaHwM1V-tcxXOLKF473ij9fqeRZ0m",
			"=8-8-4-HHHHHHFGHEDDDAAEGi1zZ203KTrqXDoesQWvEFLtkcmnJgxRYywflbCAHNapSd4VPuhIMjU-7658_9OB",
			"=8-8-4-HHHHHHFGHEDDDAAEGi1zZ203KTrqXDoesQWvEFLtkcmnJgxRYywflbCAHNapSd4VPuhIMjU-7658_9OB",
			"=8-8-4-HHHHHHFGHEDDDAAEGi1zZ203KTrqXDoesQWvEFLtkcmnJgxRYywflbCAHNapSd4VPuhIMjU-7658_9OB",
			"=8-8-4-HHHHHHFGHEDDDAAEGi1zZ203KTrqXDoesQWvEFLtkcmnJgxRYywflbCAHNapSd4VPuhIMjU-7658_9OB",
			"=8-8-4-HHHHHHFGHEDDDAAEGi1zZ203KTrqXDoesQWvEFLtkcmnJgxRYywflbCAHNapSd4VPuhIMjU-7658_9OB",
			"=8-8-4-HHHHHHFGHEDDDAAEGi1zZ203KTrqXDoesQWvEFLtkcmnJgxRYywflbCAHNapSd4VPuhIMjU-7658_9OB");

	private static final List<String> SAMPLE_CTBL = Arrays.asList(
			"=8-8+4-GGGGGGAFAAAAFAFADsiSfHVQ8O_cCbUlX2NLMpkITE9qdWFAKeJR65uorh-jnm347ZaPtBgYwxzy0Gv1",
			"=8-8+4-HGCFECCCBBFHGHEBuIO8dyqBDFhG1oNJTne2ibLm-cAjsZz5U3QYRCaflPwgp6K0tM79_HEvSkrxW4XV",
			"=8-8+4-GGGGGGAFAAAAFAFADsiSfHVQ8O_cCbUlX2NLMpkITE9qdWFAKeJR65uorh-jnm347ZaPtBgYwxzy0Gv1",
			"=8-8+4-GGGGGGAFAAAAFAFADsiSfHVQ8O_cCbUlX2NLMpkITE9qdWFAKeJR65uorh-jnm347ZaPtBgYwxzy0Gv1",
			"=8-8+4-GGGGGGAFAAAAFAFADsiSfHVQ8O_cCbUlX2NLMpkITE9qdWFAKeJR65uorh-jnm347ZaPtBgYwxzy0Gv1",
			"=8-8+4-GGGGGGAFAAAAFAFADsiSfHVQ8O_cCbUlX2NLMpkITE9qdWFAKeJR65uorh-jnm347ZaPtBgYwxzy0Gv1",
			"=8-8+4-GGGGGGAFAAAAFAFADsiSfHVQ8O_cCbUlX2NLMpkITE9qdWFAKeJR65uorh-jnm347ZaPtBgYwxzy0Gv1",
			"=8-8+4-GGGGGGAFAAAAFAFADsiSfHVQ8O_cCbUlX2NLMpkITE9qdWFAKeJR65uorh-jnm347ZaPtBgYwxzy0Gv1");

	private static final String SAMPLE_SLUG = "%E5%AE%87%E5%AE%99%E4%BA%BA%E3%82%A6%E3%83%80%E3%83%81%E8%A5%B2%E6%9D%A5";
	private static final String SAMPLE_RID = "5d521ea6e455f12d990bb5a7dfd2a81e";
	private static final String SAMPLE_CID = "06Z1100000001028FREE";

	private interface MockResponder {
		YanmagaWebViewSupport.HttpResult respond(
				String url,
				Map<String, String> headers,
				int maxBytes,
				int maxRedirects) throws IOException;
	}

	private static final class MockHttpTransport implements YanmagaWebViewSupport.HttpTransport {
		final AtomicBoolean cancelled = new AtomicBoolean(false);
		final List<String> requestedUrls = new ArrayList<>();
		final List<Map<String, String>> requestedHeaders = new ArrayList<>();
		final List<Integer> requestedMaxRedirects = new ArrayList<>();
		private final MockResponder responder;

		MockHttpTransport(MockResponder responder) {
			this.responder = responder;
		}

		@Override
		public YanmagaWebViewSupport.HttpResult get(
				String url,
				Map<String, String> headers,
				int maxBytes,
				int maxRedirects) throws IOException {
			requestedUrls.add(url);
			requestedHeaders.add(headers);
			requestedMaxRedirects.add(Integer.valueOf(maxRedirects));
			return responder.respond(url, headers, maxBytes, maxRedirects);
		}

		@Override
		public void cancelAll() {
			cancelled.set(true);
		}
	}

	private static String encodeRawString(String cid, String k, String jsonStr) {
		String seedStr = cid + ":" + k;
		byte[] seedBytes = seedStr.getBytes(StandardCharsets.UTF_8);
		long e = 0L;
		for (int i = 0; i < seedBytes.length; i++) {
			e += ((long) (seedBytes[i] & 0xFF)) << (i % 16);
		}
		e &= 2147483647L;
		if (e == 0L) {
			e = 305419896L;
		}

		long u = e;
		StringBuilder encoded = new StringBuilder(jsonStr.length());
		for (int i = 0; i < jsonStr.length(); i++) {
			u = ((u & 0xFFFFFFFFL) >>> 1) ^ ((u & 1L) != 0L ? 1210056708L : 0L);
			long val = (((((long) jsonStr.charAt(i) - 32L) - (u % 94L)) % 94L) + 94L) % 94L + 32L;
			encoded.append((char) val);
		}
		return encoded.toString();
	}

	private static String encodeScrambleTable(String cid, String k, List<String> list) {
		JsonArray arr = new JsonArray();
		for (String entry : list) {
			arr.add(entry);
		}
		return encodeRawString(cid, k, arr.toString());
	}

	private static String buildSampleViewerHtml() {
		return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body>"
				+ "<div id=\"content\" class=\"pages\" "
				+ "data-ptbinb=\"/viewer/bibGetCntntInfo?random_identification="
				+ SAMPLE_RID + "&amp;type=comics\"></div>"
				+ "</body></html>";
	}

	private static String buildSampleBibJson(String cid, String k) {
		JsonObject item = new JsonObject();
		item.addProperty("Title", "宇宙人ウダチ襲来");
		item.addProperty("ParentTitle", "宇宙人ウダチ襲来");
		item.addProperty("ServerType", 2);
		item.addProperty("ViewMode", 1);
		item.addProperty("ContentsServer", "https://sbc.yanmaga.jp/books/" + cid + "/20261211112528/2");
		item.addProperty("ptbl", encodeScrambleTable(cid, k, SAMPLE_PTBL));
		item.addProperty("ctbl", encodeScrambleTable(cid, k, SAMPLE_CTBL));

		JsonArray items = new JsonArray();
		items.add(item);
		JsonObject root = new JsonObject();
		root.addProperty("result", 1);
		root.add("items", items);
		return root.toString();
	}

	private static String extractQueryParam(String url, String key) {
		int qIdx = url.indexOf('?');
		if (qIdx < 0) {
			return null;
		}
		String[] pairs = url.substring(qIdx + 1).split("&", -1);
		for (String pair : pairs) {
			int eqIdx = pair.indexOf('=');
			if (eqIdx > 0 && key.equals(pair.substring(0, eqIdx))) {
				return pair.substring(eqIdx + 1);
			}
		}
		return null;
	}

	@Test
	public void nullEmptyAndPlainArticlesReturnNone() {
		YanmagaWebViewSupport.Detection nullRes = YanmagaWebViewSupport.detect(null);
		assertFalse(nullRes.hasEpisodeMarkup());
		assertFalse(nullRes.hasViewerPlaceholder());
		assertTrue(nullRes.getViewers().isEmpty());

		YanmagaWebViewSupport.Detection emptyRes = YanmagaWebViewSupport.detect("");
		assertFalse(emptyRes.hasEpisodeMarkup());
		assertFalse(emptyRes.hasViewerPlaceholder());

		YanmagaWebViewSupport.Detection plainRes = YanmagaWebViewSupport.detect(
				"<p>通常の記事です。</p><img src=\"https://example.com/photo.jpg\">");
		assertFalse(plainRes.hasEpisodeMarkup());
		assertFalse(plainRes.hasViewerPlaceholder());

		// CSS クラスではなく本文に文字列が含まれるだけの通常記事は誤検出しない
		YanmagaWebViewSupport.Detection keywordRes = YanmagaWebViewSupport.detect(
				"<p>解説: fm-yanmaga-viewer と data-fm-yanmaga-slug について。</p>");
		assertFalse(keywordRes.hasEpisodeMarkup());
		assertFalse(keywordRes.hasViewerPlaceholder());
	}

	@Test
	public void detectExtractsValidViewersDeduplicatesAndRejectsInvalidAttributes() {
		String html = "<div class=\"fm-yanmaga-episode\">"
				+ "<header class=\"fm-yanmaga-header\"><h2 class=\"fm-yanmaga-title\">宇宙人ウダチ襲来</h2></header>"
				+ "<div class=\"fm-yanmaga-viewer\" "
				+ "data-fm-yanmaga-slug=\"" + SAMPLE_SLUG + "\" "
				+ "data-fm-yanmaga-rid=\"" + SAMPLE_RID + "\" "
				+ "data-fm-yanmaga-cid=\"" + SAMPLE_CID + "\" "
				+ "data-fm-yanmaga-permalink=\"https://yanmaga.jp/viewer/comics/"
				+ SAMPLE_SLUG + "/" + SAMPLE_RID + "?cid=" + SAMPLE_CID + "\">"
				+ "<p class=\"fm-yanmaga-status\">漫画ページを読み込んでいます…</p>"
				+ "</div>"
				// 同一要素の重複は 1 件へ統合
				+ "<div class=\"fm-yanmaga-viewer\" "
				+ "data-fm-yanmaga-slug=\" " + SAMPLE_SLUG + " \" "
				+ "data-fm-yanmaga-rid=\"" + SAMPLE_RID + "\" "
				+ "data-fm-yanmaga-cid=\"" + SAMPLE_CID + "\"></div>"
				// 不正 slug / rid / cid は除外
				+ "<div class=\"fm-yanmaga-viewer\" data-fm-yanmaga-slug=\"../evil\" data-fm-yanmaga-rid=\""
				+ SAMPLE_RID + "\" data-fm-yanmaga-cid=\"" + SAMPLE_CID + "\"></div>"
				+ "<div class=\"fm-yanmaga-viewer\" data-fm-yanmaga-slug=\"udachi\" data-fm-yanmaga-rid=\"short\" data-fm-yanmaga-cid=\""
				+ SAMPLE_CID + "\"></div>"
				+ "<div class=\"fm-yanmaga-viewer\" data-fm-yanmaga-slug=\"udachi\" data-fm-yanmaga-rid=\""
				+ SAMPLE_RID + "\" data-fm-yanmaga-cid=\"ab\"></div>"
				+ "</div>";

		YanmagaWebViewSupport.Detection det = YanmagaWebViewSupport.detect(html);
		assertTrue(det.hasEpisodeMarkup());
		assertTrue(det.hasViewerPlaceholder());
		assertEquals(1, det.getViewers().size());
		YanmagaWebViewSupport.ViewerTarget target = det.getViewers().get(0);
		assertEquals(SAMPLE_SLUG, target.getSlug());
		assertEquals(SAMPLE_RID, target.getRid());
		assertEquals(SAMPLE_CID, target.getCid());
	}

	@Test
	public void unavailableEpisodeEnablesCssWithoutEnablingJs() {
		String html = "<div class=\"fm-yanmaga-episode fm-yanmaga-episode--unavailable\">"
				+ "<header class=\"fm-yanmaga-header\"><h2 class=\"fm-yanmaga-title\">作品名 — 第50話</h2></header>"
				+ "<div class=\"fm-yanmaga-thumbnail\"><img src=\"https://example.com/t.jpg\" alt=\"\"></div>"
				+ "<p class=\"fm-yanmaga-notice\">このエピソードはヤンマガWebで有料・ログイン限定または公開終了のため、無料ページを取得できませんでした。</p>"
				+ "<p class=\"fm-yanmaga-fallback-link\"><a href=\"https://yanmaga.jp/viewer/comics/x/"
				+ SAMPLE_RID + "?cid=" + SAMPLE_CID + "\">元ページで読む</a></p>"
				+ "</div>";

		YanmagaWebViewSupport.Detection det = YanmagaWebViewSupport.detect(html);
		assertTrue(det.hasEpisodeMarkup());
		assertFalse(det.hasViewerPlaceholder());
		assertTrue(det.getViewers().isEmpty());
	}

	@Test
	public void validatorsEnforceStrictUrlSlugRidCidAndCdnAllowlist() {
		assertTrue(YanmagaWebViewSupport.isValidSlug(SAMPLE_SLUG));
		assertTrue(YanmagaWebViewSupport.isValidSlug("udachi_2026-01"));
		assertFalse(YanmagaWebViewSupport.isValidSlug(""));
		assertFalse(YanmagaWebViewSupport.isValidSlug(".."));
		assertFalse(YanmagaWebViewSupport.isValidSlug("%2e%2e"));
		assertFalse(YanmagaWebViewSupport.isValidSlug("a%2Fb"));
		assertFalse(YanmagaWebViewSupport.isValidSlug("title\\sub"));
		assertFalse(YanmagaWebViewSupport.isValidSlug("title\n"));

		assertTrue(YanmagaWebViewSupport.isValidRid(SAMPLE_RID));
		assertFalse(YanmagaWebViewSupport.isValidRid("short"));
		assertFalse(YanmagaWebViewSupport.isValidRid("bad/rid?1234"));

		assertTrue(YanmagaWebViewSupport.isValidCid(SAMPLE_CID));
		assertTrue(YanmagaWebViewSupport.isValidCid("06A0000000000642171L"));
		assertFalse(YanmagaWebViewSupport.isValidCid("ab"));
		assertFalse(YanmagaWebViewSupport.isValidCid("bad/cid"));

		assertEquals(
				"https://yanmaga.jp/viewer/comics/" + SAMPLE_SLUG + "/" + SAMPLE_RID + "?cid=" + SAMPLE_CID,
				YanmagaWebViewSupport.buildViewerUrl(SAMPLE_SLUG, SAMPLE_RID, SAMPLE_CID));
		assertNull(YanmagaWebViewSupport.buildViewerUrl("../x", SAMPLE_RID, SAMPLE_CID));

		assertTrue(YanmagaWebViewSupport.isAllowedContentsServer(
				"https://sbc.yanmaga.jp/books/06Z1100000001028FREE/20261211112528/2"));
		assertFalse(YanmagaWebViewSupport.isAllowedContentsServer(
				"https://evil.example.com/books/1"));
		assertFalse(YanmagaWebViewSupport.isAllowedContentsServer(
				"http://sbc.yanmaga.jp/books/1"));
		assertFalse(YanmagaWebViewSupport.isAllowedContentsServer(
				"https://sbc.yanmaga.jp:8443/books/1"));
		assertFalse(YanmagaWebViewSupport.isAllowedContentsServer(
				"https://sbc.yanmaga.jp/books/../secret"));

		assertTrue(YanmagaWebViewSupport.isAllowedImageUrl(
				"https://sbc.yanmaga.jp/books/06Z/1/img/pages/KqUq3AC3.jpg?dmytime=2026"));
		assertFalse(YanmagaWebViewSupport.isAllowedImageUrl(
				"https://yanmaga.jp/img/pages/1.jpg"));
		assertFalse(YanmagaWebViewSupport.isAllowedImageUrl(
				"https://sbc.yanmaga.jp/books/1/img/pages/1.jpg#frag"));
		assertFalse(YanmagaWebViewSupport.isAllowedImageUrl(
				"https://sbc.yanmaga.jp/books/1/img//pages/1.jpg"));
	}

	@Test
	public void setCookieExtractionAndCloudFrontHeaderValidation() {
		List<String> rawHeaders = Arrays.asList(
				"HTTP/2 200",
				"content-type: application/json",
				"Set-Cookie: CloudFront-Policy=pol_val_123; Domain=.yanmaga.jp; Path=/; Secure; HttpOnly",
				"set-cookie: CloudFront-Signature=sig%7Eval_456~__; Domain=.yanmaga.jp; Path=/; Secure",
				"Set-Cookie: CloudFront-Key-Pair-Id=K123456; Path=/",
				"Set-Cookie: _app_session=sess_xyz; HttpOnly");

		Map<String, String> cookies = YanmagaWebViewSupport.extractCookiesFromRawHeaders(rawHeaders);
		assertEquals("pol_val_123", cookies.get("CloudFront-Policy"));
		assertEquals("sig%7Eval_456~__", cookies.get("CloudFront-Signature"));
		assertEquals("K123456", cookies.get("CloudFront-Key-Pair-Id"));
		assertEquals("sess_xyz", cookies.get("_app_session"));

		String cfHeader = YanmagaWebViewSupport.buildCloudFrontCookieHeader(cookies);
		assertEquals(
				"CloudFront-Policy=pol_val_123; CloudFront-Signature=sig%7Eval_456~__; CloudFront-Key-Pair-Id=K123456",
				cfHeader);
		assertTrue(YanmagaWebViewSupport.isValidCloudFrontCookieHeader(cfHeader));

		assertFalse(YanmagaWebViewSupport.isValidCloudFrontCookieHeader("CloudFront-Policy=only_one"));
		assertFalse(YanmagaWebViewSupport.isValidCloudFrontCookieHeader(cfHeader + "; extra=1"));
		assertFalse(YanmagaWebViewSupport.isValidCloudFrontCookieHeader(cfHeader + "\r\nX-Inject: 1"));
	}

	@Test
	public void generateRequestKeyAndDecodeScrambleTableRoundTrip() {
		String kFixed = YanmagaWebViewSupport.generateRequestKey(SAMPLE_CID, "0123456789abcdef");
		assertEquals(32, kFixed.length());
		assertEquals(kFixed, YanmagaWebViewSupport.generateRequestKey(SAMPLE_CID, "0123456789abcdef"));
		assertTrue(kFixed.matches("^[A-Za-z0-9_-]{32}$"));

		String kRand = YanmagaWebViewSupport.generateRequestKey(SAMPLE_CID);
		assertEquals(32, kRand.length());
		assertTrue(kRand.matches("^[A-Za-z0-9_-]{32}$"));

		String encoded = encodeScrambleTable(SAMPLE_CID, kFixed, SAMPLE_PTBL);
		List<String> decoded = YanmagaWebViewSupport.decodeScrambleTable(SAMPLE_CID, kFixed, encoded);
		assertEquals(SAMPLE_PTBL, decoded);

		assertNull(YanmagaWebViewSupport.decodeScrambleTable(SAMPLE_CID, kFixed + "x", encoded));
		assertNull(YanmagaWebViewSupport.decodeScrambleTable(SAMPLE_CID, kFixed, ""));
		assertNull(YanmagaWebViewSupport.decodeScrambleTable(
				SAMPLE_CID, kFixed, encodeRawString(SAMPLE_CID, kFixed, "{\"not\":8}")));
	}

	@Test
	public void selectScramblePairAndIsValidScramblePairCoverAllModes() {
		YanmagaWebViewSupport.ScramblePair pairF =
				YanmagaWebViewSupport.selectScramblePair("pages/KqUq3AC3.jpg", SAMPLE_PTBL, SAMPLE_CTBL);
		assertNotNull(pairF);
		assertTrue(YanmagaWebViewSupport.isValidScramblePair(pairF.getPtbl(), pairF.getCtbl()));

		List<String> aTable = Collections.nCopies(8, "2-2-AaBbCcDd");
		YanmagaWebViewSupport.ScramblePair pairA =
				YanmagaWebViewSupport.selectScramblePair("p.jpg", aTable, aTable);
		assertNotNull(pairA);
		assertEquals("2-2-AaBbCcDd", pairA.getPtbl());
		assertEquals("2-2-AaBbCcDd", pairA.getCtbl());

		List<String> uTable = Collections.nCopies(8, "");
		YanmagaWebViewSupport.ScramblePair pairU =
				YanmagaWebViewSupport.selectScramblePair("p.jpg", uTable, uTable);
		assertNotNull(pairU);
		assertEquals("", pairU.getPtbl());
		assertEquals("", pairU.getCtbl());

		assertFalse(YanmagaWebViewSupport.isValidScramblePair("=8-8-4-SHORT", "=8-8+4-SHORT"));
		assertFalse(YanmagaWebViewSupport.isValidScramblePair("=8-8+4-A", "=8-8-4-A"));
		assertNull(YanmagaWebViewSupport.selectScramblePair(
				"pages/a.jpg", Collections.nCopies(8, "invalid"), aTable));
	}

	@Test
	public void parseTtxPagesDeduplicatesPortraitAndRejectsUnsafeSrc() {
		String ttx = "<html><head><title>テスト</title></head><body>"
				+ "<t-case screen.portrait=\"screen.portrait\">"
				+ "<t-img src=\"pages/p1.jpg\" orgwidth=\"1125\" orgheight=\"1600\" id=\"P0000\"><t-pb>"
				+ "<t-img src=\"pages/p2.jpg\" orgwidth=\"1125\" orgheight=\"1600\" id=\"P0001\"><t-pb>"
				+ "<t-img src=\"../secret.jpg\" orgwidth=\"100\" orgheight=\"100\" id=\"P0002\">"
				+ "<t-img src=\"/abs.jpg\" orgwidth=\"100\" orgheight=\"100\" id=\"P0003\">"
				+ "</t-case>"
				+ "<t-nocase screen.portrait=\"screen.portrait\">"
				+ "<t-img src=\"pages/p1.jpg\" orgwidth=\"1125\" orgheight=\"1600\" id=\"L0000\"><t-pb>"
				+ "<t-img src=\"pages/p2.jpg\" orgwidth=\"1125\" orgheight=\"1600\" id=\"L0001\">"
				+ "</t-nocase>"
				+ "</body></html>";

		List<YanmagaWebViewSupport.TtxPage> pages = YanmagaWebViewSupport.parseTtxPages(ttx);
		assertEquals(2, pages.size());
		assertEquals("pages/p1.jpg", pages.get(0).getSrc());
		assertEquals(1125, pages.get(0).getWidth());
		assertEquals(1600, pages.get(0).getHeight());
		assertEquals("pages/p2.jpg", pages.get(1).getSrc());

		String fallbackTtx = "<t-nocase screen.portrait=\"screen.portrait\"></t-nocase>"
				+ "<t-case screen.portrait=\"screen.portrait\"></t-case>"
				+ "<t-img src=\"pages/only.jpg\" orgwidth=\"800\" orgheight=\"1200\">";
		List<YanmagaWebViewSupport.TtxPage> fallbackPages = YanmagaWebViewSupport.parseTtxPages(fallbackTtx);
		assertEquals(1, fallbackPages.size());
		assertEquals("pages/only.jpg", fallbackPages.get(0).getSrc());
	}

	@Test
	public void extractDataPtbinbAndBuildBibInfoUrlWorkCorrectly() {
		String html = buildSampleViewerHtml();
		String ptbinb = YanmagaWebViewSupport.extractDataPtbinb(html);
		assertEquals(
				"/viewer/bibGetCntntInfo?random_identification=" + SAMPLE_RID + "&type=comics",
				ptbinb);

		String bibUrl = YanmagaWebViewSupport.buildBibInfoUrl(
				ptbinb, SAMPLE_CID, "KEY_32_CHARS_0123456789ABCDEF012", "1797000000000");
		assertEquals(
				"https://yanmaga.jp/viewer/bibGetCntntInfo?cid=" + SAMPLE_CID
						+ "&dmytime=1797000000000&k=KEY_32_CHARS_0123456789ABCDEF012"
						+ "&random_identification=" + SAMPLE_RID + "&type=comics",
				bibUrl);

		assertNull(YanmagaWebViewSupport.extractDataPtbinb(
				"<div data-ptbinb=\"//evil.example/viewer/bibGetCntntInfo\"></div>"));
		assertNull(YanmagaWebViewSupport.extractDataPtbinb(
				"<div data-ptbinb=\"https://evil.example/bibGetCntntInfo\"></div>"));
	}

	@Test
	public void detectImageMimeFromMagicBytesValidatesSupportedFormats() {
		assertEquals("image/jpeg", YanmagaWebViewSupport.detectImageMimeFromMagicBytes(
				new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0 }));
		assertEquals("image/png", YanmagaWebViewSupport.detectImageMimeFromMagicBytes(
				new byte[] { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0x00 }));
		assertEquals("image/webp", YanmagaWebViewSupport.detectImageMimeFromMagicBytes(
				"RIFF\u0010\u0000\u0000\u0000WEBPVP8 ".getBytes(StandardCharsets.US_ASCII)));
		assertEquals("image/gif", YanmagaWebViewSupport.detectImageMimeFromMagicBytes(
				"GIF89aDATA".getBytes(StandardCharsets.US_ASCII)));
		assertNull(YanmagaWebViewSupport.detectImageMimeFromMagicBytes(
				"<html>403</html>".getBytes(StandardCharsets.UTF_8)));
		assertNull(YanmagaWebViewSupport.detectImageMimeFromMagicBytes(new byte[0]));
	}

	@Test
	public void assetAllowlistEndpointParsingAndScriptTag() {
		assertEquals("yanmaga/yanmaga-renderer.js",
				YanmagaWebViewSupport.resolveAssetPath(YanmagaWebViewSupport.RENDERER_JS_URL));
		assertNull(YanmagaWebViewSupport.resolveAssetPath(YanmagaWebViewSupport.RENDERER_JS_URL + "?v=1"));
		assertNull(YanmagaWebViewSupport.resolveAssetPath("https://evil.example/assets/yanmaga/yanmaga-renderer.js"));

		YanmagaWebViewSupport.ParsedEndpointRequest viewerReq = YanmagaWebViewSupport.parseEndpointRequest(
				YanmagaWebViewSupport.VIEWER_ENDPOINT_URL
						+ "?session=0123456789abcdef0123456789abcdef"
						+ "&slug=" + SAMPLE_SLUG + "&rid=" + SAMPLE_RID + "&cid=" + SAMPLE_CID);
		assertNotNull(viewerReq);
		assertEquals(YanmagaWebViewSupport.EndpointKind.VIEWER, viewerReq.getKind());
		assertEquals(SAMPLE_RID, viewerReq.getQueryParams().get("rid"));

		YanmagaWebViewSupport.ParsedEndpointRequest imageReq = YanmagaWebViewSupport.parseEndpointRequest(
				YanmagaWebViewSupport.IMAGE_ENDPOINT_URL
						+ "?session=0123456789abcdef0123456789abcdef"
						+ "&token=abcdef0123456789abcdef0123456789");
		assertNotNull(imageReq);
		assertEquals(YanmagaWebViewSupport.EndpointKind.IMAGE, imageReq.getKind());

		assertNull(YanmagaWebViewSupport.parseEndpointRequest("https://evil.example/yanmaga/viewer?session=abc"));
		assertNull(YanmagaWebViewSupport.parseEndpointRequest(
				YanmagaWebViewSupport.VIEWER_ENDPOINT_URL + ":8443?session=abc"));

		String tag = YanmagaWebViewSupport.buildScriptTag("0123456789abcdef0123456789abcdef");
		assertTrue(tag.contains(YanmagaWebViewSupport.RENDERER_JS_URL));
		assertTrue(tag.contains("data-yanmaga-session=\"0123456789abcdef0123456789abcdef\""));
		assertEquals("", YanmagaWebViewSupport.buildScriptTag("invalid_token"));
	}

	@Test
	public void sessionResolvesFreeEpisodeAndRelaysImageEndToEnd() {
		String viewerHtml = "<div class=\"fm-yanmaga-episode\">"
				+ "<div class=\"fm-yanmaga-viewer\" "
				+ "data-fm-yanmaga-slug=\"" + SAMPLE_SLUG + "\" "
				+ "data-fm-yanmaga-rid=\"" + SAMPLE_RID + "\" "
				+ "data-fm-yanmaga-cid=\"" + SAMPLE_CID + "\"></div></div>";
		YanmagaWebViewSupport.Detection detection = YanmagaWebViewSupport.detect(viewerHtml);
		AtomicLong nowMillis = new AtomicLong(1_797_000_000_000L);
		byte[] expectedJpeg = new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x01, 0x02 };
		String contentsServer = "https://sbc.yanmaga.jp/books/" + SAMPLE_CID + "/20261211112528/2";

		MockHttpTransport transport = new MockHttpTransport((url, headers, maxBytes, maxRedirects) -> {
			if (url.startsWith("https://yanmaga.jp/viewer/comics/")) {
				assertEquals(YanmagaWebViewSupport.MAX_HTML_REDIRECTS, maxRedirects);
				return new YanmagaWebViewSupport.HttpResult(
						200,
						"text/html",
						buildSampleViewerHtml().getBytes(StandardCharsets.UTF_8),
						Collections.singletonList("_app_session=sess_ok; Path=/; HttpOnly"),
						url,
						"");
			}
			if (url.startsWith("https://yanmaga.jp/viewer/bibGetCntntInfo?")) {
				assertEquals(0, maxRedirects);
				assertEquals("_app_session=sess_ok", headers.get("Cookie"));
				String k = extractQueryParam(url, "k");
				return new YanmagaWebViewSupport.HttpResult(
						200,
						"application/json",
						buildSampleBibJson(SAMPLE_CID, k).getBytes(StandardCharsets.UTF_8),
						Arrays.asList(
								"CloudFront-Policy=pol_ok; Path=/",
								"CloudFront-Signature=sig_ok; Path=/",
								"CloudFront-Key-Pair-Id=kid_ok; Path=/"),
						url,
						"");
			}
			if (url.equals(contentsServer + "/content")) {
				assertEquals(0, maxRedirects);
				assertEquals(
						"CloudFront-Policy=pol_ok; CloudFront-Signature=sig_ok; CloudFront-Key-Pair-Id=kid_ok",
						headers.get("Cookie"));
				assertEquals("https://yanmaga.jp/", headers.get("Referer"));
				JsonObject contentObj = new JsonObject();
				contentObj.addProperty("result", 1);
				contentObj.addProperty("ttx",
						"<t-case screen.portrait=\"screen.portrait\">"
								+ "<t-img src=\"pages/KqUq3AC3.jpg\" orgwidth=\"1125\" orgheight=\"1600\" id=\"P0000\">"
								+ "</t-case>"
								+ "<t-nocase screen.portrait=\"screen.portrait\">"
								+ "<t-img src=\"pages/KqUq3AC3.jpg\" orgwidth=\"1125\" orgheight=\"1600\" id=\"L0000\">"
								+ "</t-nocase>");
				String jsonp = "cb123(" + contentObj.toString() + ")";
				return new YanmagaWebViewSupport.HttpResult(
						200,
						"application/json",
						jsonp.getBytes(StandardCharsets.UTF_8),
						Collections.<String>emptyList(),
						url,
						"");
			}
			if (url.equals(contentsServer + "/img/pages/KqUq3AC3.jpg")) {
				assertEquals(0, maxRedirects);
				assertEquals(
						"CloudFront-Policy=pol_ok; CloudFront-Signature=sig_ok; CloudFront-Key-Pair-Id=kid_ok",
						headers.get("Cookie"));
				assertEquals("https://yanmaga.jp/", headers.get("Referer"));
				return new YanmagaWebViewSupport.HttpResult(
						200,
						"image/jpeg",
						expectedJpeg,
						Collections.<String>emptyList(),
						url,
						"");
			}
			throw new AssertionError("Unexpected URL: " + url);
		});

		YanmagaWebViewSupport.Session session =
				YanmagaWebViewSupport.Session.createForTest(detection, transport, nowMillis::get);

		YanmagaWebViewSupport.EndpointResponse viewerRes = session.handleViewerRequest(
				session.getSessionToken(), SAMPLE_SLUG, SAMPLE_RID, SAMPLE_CID);
		assertEquals(200, viewerRes.getStatusCode());
		String viewerJsonStr = new String(viewerRes.getBody(), StandardCharsets.UTF_8);
		// 実画像 URL や CloudFront Cookie がクライアント JSON へ露出しないこと
		assertFalse(viewerJsonStr.contains("sbc.yanmaga.jp"));
		assertFalse(viewerJsonStr.contains("CloudFront-Signature"));
		assertFalse(viewerJsonStr.contains("pol_ok"));

		JsonObject viewerJson = JsonParser.parseString(viewerJsonStr).getAsJsonObject();
		assertTrue(viewerJson.get("ok").getAsBoolean());
		assertEquals(1, viewerJson.get("totalPages").getAsInt());
		JsonObject page0 = viewerJson.getAsJsonArray("pages").get(0).getAsJsonObject();
		assertEquals(1125, page0.get("width").getAsInt());
		assertEquals(1600, page0.get("height").getAsInt());
		String token = page0.get("token").getAsString();
		assertTrue(token.matches("^[0-9a-f]{32}$"));

		YanmagaWebViewSupport.EndpointResponse imageRes =
				session.handleImageRequest(session.getSessionToken(), token);
		assertEquals(200, imageRes.getStatusCode());
		assertEquals("image/jpeg", imageRes.getMimeType());
		assertEquals("no-store", imageRes.getHeaders().get("Cache-Control"));
		assertEquals("nosniff", imageRes.getHeaders().get("X-Content-Type-Options"));
		assertArrayEquals(expectedJpeg, imageRes.getBody());

		// 期限切れ後は 403 invalid_token
		nowMillis.addAndGet(YanmagaWebViewSupport.IMAGE_TOKEN_TTL_MILLIS + 1L);
		YanmagaWebViewSupport.EndpointResponse expiredRes =
				session.handleImageRequest(session.getSessionToken(), token);
		assertEquals(403, expiredRes.getStatusCode());
		assertTrue(new String(expiredRes.getBody(), StandardCharsets.UTF_8).contains("invalid_token"));
	}

	@Test
	public void sessionReturnsEpisodeUnavailableForPaidOrMissingPtbinb() {
		String html = "<div class=\"fm-yanmaga-viewer\" "
				+ "data-fm-yanmaga-slug=\"" + SAMPLE_SLUG + "\" "
				+ "data-fm-yanmaga-rid=\"" + SAMPLE_RID + "\" "
				+ "data-fm-yanmaga-cid=\"" + SAMPLE_CID + "\"></div>";
		YanmagaWebViewSupport.Detection detection = YanmagaWebViewSupport.detect(html);

		// 1. data-ptbinb が無い HTML
		MockHttpTransport missingPtbinbTransport = new MockHttpTransport((url, headers, maxBytes, maxRedirects) ->
				new YanmagaWebViewSupport.HttpResult(
						200, "text/html", "<html><body>ログイン必須</body></html>".getBytes(StandardCharsets.UTF_8),
						Collections.<String>emptyList(), url, ""));
		YanmagaWebViewSupport.Session s1 = YanmagaWebViewSupport.Session.createForTest(
				detection, missingPtbinbTransport, () -> 1000L);
		YanmagaWebViewSupport.EndpointResponse r1 =
				s1.handleViewerRequest(s1.getSessionToken(), SAMPLE_SLUG, SAMPLE_RID, SAMPLE_CID);
		assertEquals(200, r1.getStatusCode());
		assertTrue(new String(r1.getBody(), StandardCharsets.UTF_8).contains("episode_unavailable"));

		// 2. ViewMode = -1（有料話）
		MockHttpTransport paidTransport = new MockHttpTransport((url, headers, maxBytes, maxRedirects) -> {
			if (url.startsWith("https://yanmaga.jp/viewer/comics/")) {
				return new YanmagaWebViewSupport.HttpResult(
						200, "text/html", buildSampleViewerHtml().getBytes(StandardCharsets.UTF_8),
						Collections.<String>emptyList(), url, "");
			}
			JsonObject item = new JsonObject();
			item.addProperty("ViewMode", -1);
			item.addProperty("ServerType", 2);
			item.addProperty("ContentsServer", "");
			JsonArray items = new JsonArray();
			items.add(item);
			JsonObject bib = new JsonObject();
			bib.addProperty("result", 1);
			bib.add("items", items);
			return new YanmagaWebViewSupport.HttpResult(
					200, "application/json", bib.toString().getBytes(StandardCharsets.UTF_8),
					Collections.<String>emptyList(), url, "");
		});
		YanmagaWebViewSupport.Session s2 = YanmagaWebViewSupport.Session.createForTest(
				detection, paidTransport, () -> 1000L);
		YanmagaWebViewSupport.EndpointResponse r2 =
				s2.handleViewerRequest(s2.getSessionToken(), SAMPLE_SLUG, SAMPLE_RID, SAMPLE_CID);
		assertEquals(200, r2.getStatusCode());
		assertTrue(new String(r2.getBody(), StandardCharsets.UTF_8).contains("episode_unavailable"));
	}

	@Test
	public void sessionHandlesErrorsUnauthorizedAndClose() {
		String html = "<div class=\"fm-yanmaga-viewer\" "
				+ "data-fm-yanmaga-slug=\"" + SAMPLE_SLUG + "\" "
				+ "data-fm-yanmaga-rid=\"" + SAMPLE_RID + "\" "
				+ "data-fm-yanmaga-cid=\"" + SAMPLE_CID + "\"></div>";
		YanmagaWebViewSupport.Detection detection = YanmagaWebViewSupport.detect(html);

		// 404 / viewer_unavailable
		MockHttpTransport notFoundTransport = new MockHttpTransport((url, headers, maxBytes, maxRedirects) ->
				new YanmagaWebViewSupport.HttpResult(
						404, "text/html", "Not Found".getBytes(StandardCharsets.UTF_8),
						Collections.<String>emptyList(), "https://yanmaga.jp/viewer_unavailable", ""));
		YanmagaWebViewSupport.Session s404 = YanmagaWebViewSupport.Session.createForTest(
				detection, notFoundTransport, () -> 1000L);
		YanmagaWebViewSupport.EndpointResponse res404 =
				s404.handleViewerRequest(s404.getSessionToken(), SAMPLE_SLUG, SAMPLE_RID, SAMPLE_CID);
		assertEquals(502, res404.getStatusCode());
		assertTrue(new String(res404.getBody(), StandardCharsets.UTF_8).contains("viewer_unavailable"));

		// ServerType != 2
		MockHttpTransport badServerTypeTransport = new MockHttpTransport((url, headers, maxBytes, maxRedirects) -> {
			if (url.startsWith("https://yanmaga.jp/viewer/comics/")) {
				return new YanmagaWebViewSupport.HttpResult(
						200, "text/html", buildSampleViewerHtml().getBytes(StandardCharsets.UTF_8),
						Collections.<String>emptyList(), url, "");
			}
			JsonObject item = new JsonObject();
			item.addProperty("ViewMode", 1);
			item.addProperty("ServerType", 1);
			item.addProperty("ContentsServer", "https://sbc.yanmaga.jp/books/1");
			JsonArray items = new JsonArray();
			items.add(item);
			JsonObject bib = new JsonObject();
			bib.addProperty("result", 1);
			bib.add("items", items);
			return new YanmagaWebViewSupport.HttpResult(
					200, "application/json", bib.toString().getBytes(StandardCharsets.UTF_8),
					Collections.<String>emptyList(), url, "");
		});
		YanmagaWebViewSupport.Session sServer = YanmagaWebViewSupport.Session.createForTest(
				detection, badServerTypeTransport, () -> 1000L);
		YanmagaWebViewSupport.EndpointResponse resServer =
				sServer.handleViewerRequest(sServer.getSessionToken(), SAMPLE_SLUG, SAMPLE_RID, SAMPLE_CID);
		assertEquals(502, resServer.getStatusCode());
		assertTrue(new String(resServer.getBody(), StandardCharsets.UTF_8).contains("unsupported_server_type"));

		// 画像リダイレクト禁止 & マジックバイト検証
		String contentsServer = "https://sbc.yanmaga.jp/books/" + SAMPLE_CID + "/20261211112528/2";
		MockHttpTransport redirectOrHtmlImageTransport = new MockHttpTransport((url, headers, maxBytes, maxRedirects) -> {
			if (url.startsWith("https://yanmaga.jp/viewer/comics/")) {
				return new YanmagaWebViewSupport.HttpResult(
						200, "text/html", buildSampleViewerHtml().getBytes(StandardCharsets.UTF_8),
						Collections.singletonList("_app_session=s1"), url, "");
			}
			if (url.startsWith("https://yanmaga.jp/viewer/bibGetCntntInfo?")) {
				String k = extractQueryParam(url, "k");
				return new YanmagaWebViewSupport.HttpResult(
						200, "application/json", buildSampleBibJson(SAMPLE_CID, k).getBytes(StandardCharsets.UTF_8),
						Arrays.asList(
								"CloudFront-Policy=p1",
								"CloudFront-Signature=s1",
								"CloudFront-Key-Pair-Id=k1"),
						url, "");
			}
			if (url.equals(contentsServer + "/content")) {
				JsonObject contentObj = new JsonObject();
				contentObj.addProperty("result", 1);
				contentObj.addProperty("ttx",
						"<t-img src=\"pages/p1.jpg\" orgwidth=\"1000\" orgheight=\"1400\">"
								+ "<t-img src=\"pages/p2.jpg\" orgwidth=\"1000\" orgheight=\"1400\">");
				return new YanmagaWebViewSupport.HttpResult(
						200, "application/json", contentObj.toString().getBytes(StandardCharsets.UTF_8),
						Collections.<String>emptyList(), url, "");
			}
			if (url.endsWith("p1.jpg")) {
				return new YanmagaWebViewSupport.HttpResult(
						302, "text/html", new byte[0], Collections.<String>emptyList(), url, "");
			}
			return new YanmagaWebViewSupport.HttpResult(
					200, "image/jpeg", "<html>403</html>".getBytes(StandardCharsets.UTF_8),
					Collections.<String>emptyList(), url, "");
		});

		YanmagaWebViewSupport.Session sImg = YanmagaWebViewSupport.Session.createForTest(
				detection, redirectOrHtmlImageTransport, () -> 1000L);
		YanmagaWebViewSupport.EndpointResponse vr =
				sImg.handleViewerRequest(sImg.getSessionToken(), SAMPLE_SLUG, SAMPLE_RID, SAMPLE_CID);
		JsonArray pages = JsonParser.parseString(new String(vr.getBody(), StandardCharsets.UTF_8))
				.getAsJsonObject().getAsJsonArray("pages");
		String tok0 = pages.get(0).getAsJsonObject().get("token").getAsString();
		String tok1 = pages.get(1).getAsJsonObject().get("token").getAsString();

		YanmagaWebViewSupport.EndpointResponse redirRes = sImg.handleImageRequest(sImg.getSessionToken(), tok0);
		assertEquals(502, redirRes.getStatusCode());
		assertTrue(new String(redirRes.getBody(), StandardCharsets.UTF_8).contains("redirect_forbidden"));

		YanmagaWebViewSupport.EndpointResponse magicRes = sImg.handleImageRequest(sImg.getSessionToken(), tok1);
		assertEquals(502, magicRes.getStatusCode());
		assertTrue(new String(magicRes.getBody(), StandardCharsets.UTF_8).contains("invalid_image_magic"));

		// 未認可セッション & 未登録ターゲット & close() 後拒否
		assertEquals(403, sImg.handleViewerRequest("wrong", SAMPLE_SLUG, SAMPLE_RID, SAMPLE_CID).getStatusCode());
		assertEquals(400, sImg.handleViewerRequest(
				sImg.getSessionToken(), "other", SAMPLE_RID, SAMPLE_CID).getStatusCode());

		sImg.close();
		assertTrue(sImg.isClosed());
		assertTrue(redirectOrHtmlImageTransport.cancelled.get());
		assertEquals(403, sImg.handleViewerRequest(
				sImg.getSessionToken(), SAMPLE_SLUG, SAMPLE_RID, SAMPLE_CID).getStatusCode());
		assertEquals(403, sImg.handleImageRequest(sImg.getSessionToken(), tok0).getStatusCode());
	}

	@Test
	public void yanmagaCssIncludesAllRequiredSelectorsAndThemeAdaptation() {
		String css = YanmagaWebViewSupport.getYanmagaCss();
		assertTrue(css.contains(".fm-yanmaga-episode"));
		assertTrue(css.contains(".fm-yanmaga-header"));
		assertTrue(css.contains(".fm-yanmaga-title"));
		assertTrue(css.contains(".fm-yanmaga-meta"));
		assertTrue(css.contains(".fm-yanmaga-pages"));
		assertTrue(css.contains(".fm-yanmaga-page"));
		assertTrue(css.contains("canvas.fm-yanmaga-canvas"));
		assertTrue(css.contains("display: block !important"));
		assertTrue(css.contains(".fm-yanmaga-status"));
		assertTrue(css.contains(".fm-yanmaga-thumbnail"));
		assertTrue(css.contains("max-width: 240px !important"));
		assertTrue(css.contains(".fm-yanmaga-intro"));
		assertTrue(css.contains(".fm-yanmaga-notice"));
		assertTrue(css.contains(".fm-yanmaga-retry"));
		assertTrue(css.contains(".fm-yanmaga-fallback-link"));
		assertTrue(css.contains("color: inherit"));
	}
}
