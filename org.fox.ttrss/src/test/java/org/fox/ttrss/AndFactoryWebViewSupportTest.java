package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import org.fox.ttrss.util.AndFactoryWebViewSupport;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AndFactoryWebViewSupport の単体テスト。
 */
public class AndFactoryWebViewSupportTest {

	private interface MockResponder {
		AndFactoryWebViewSupport.HttpResult respond(String url, Map<String, String> headers, int maxBytes)
				throws IOException;
	}

	private static final class MockHttpTransport implements AndFactoryWebViewSupport.HttpTransport {
		final AtomicBoolean cancelled = new AtomicBoolean(false);
		final List<String> requestedUrls = new ArrayList<>();
		final List<Map<String, String>> requestedHeaders = new ArrayList<>();
		private final MockResponder responder;

		MockHttpTransport(MockResponder responder) {
			this.responder = responder;
		}

		@Override
		public AndFactoryWebViewSupport.HttpResult get(String url, Map<String, String> headers, int maxBytes)
				throws IOException {
			requestedUrls.add(url);
			requestedHeaders.add(headers);
			return responder.respond(url, headers, maxBytes);
		}

		@Override
		public void cancelAll() {
			cancelled.set(true);
		}
	}

	private static String digestHex(String algorithm, String input) {
		try {
			MessageDigest md = MessageDigest.getInstance(algorithm);
			byte[] bytes = md.digest(input.getBytes(StandardCharsets.UTF_8));
			StringBuilder sb = new StringBuilder(bytes.length * 2);
			for (byte b : bytes) {
				sb.append(String.format("%02x", b & 0xFF));
			}
			return sb.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static AndFactoryWebViewSupport.HttpResult jsonResult(int statusCode, String json) {
		return new AndFactoryWebViewSupport.HttpResult(
				statusCode,
				"application/json",
				json.getBytes(StandardCharsets.UTF_8),
				"");
	}

	@Test
	public void nullEmptyAndPlainArticlesReturnNone() {
		AndFactoryWebViewSupport.Detection nullRes = AndFactoryWebViewSupport.detect(null);
		assertFalse(nullRes.hasEpisodeMarkup());
		assertFalse(nullRes.hasViewerPlaceholder());
		assertTrue(nullRes.getViewers().isEmpty());

		AndFactoryWebViewSupport.Detection emptyRes = AndFactoryWebViewSupport.detect("");
		assertFalse(emptyRes.hasEpisodeMarkup());
		assertFalse(emptyRes.hasViewerPlaceholder());

		AndFactoryWebViewSupport.Detection plainRes = AndFactoryWebViewSupport.detect(
				"<p>通常の記事です。</p><img src=\"https://example.com/photo.jpg\">");
		assertFalse(plainRes.hasEpisodeMarkup());
		assertFalse(plainRes.hasViewerPlaceholder());

		// CSS クラスではなく本文に文字列が含まれるだけの通常記事は誤検出しない
		AndFactoryWebViewSupport.Detection keywordRes = AndFactoryWebViewSupport.detect(
				"<p>解説: fm-andfactory-viewer と data-fm-andfactory-site について。</p>");
		assertFalse(keywordRes.hasEpisodeMarkup());
		assertFalse(keywordRes.hasViewerPlaceholder());
	}

	@Test
	public void detectExtractsValidViewersDeduplicatesAndRejectsInvalidAttributes() {
		String html = "<div class=\"fm-andfactory-episode\">"
				+ "<div class=\"fm-andfactory-header\"><h2>作品名 / 第1話</h2></div>"
				+ "<div class=\"fm-andfactory-viewer\" "
				+ "data-fm-andfactory-site=\"pocket\" "
				+ "data-fm-andfactory-tid=\"02798\" "
				+ "data-fm-andfactory-eid=\"00446977\" "
				+ "data-fm-andfactory-permalink=\"https://pocket.shonenmagazine.com/title/2798/episode/446977\">"
				+ "</div>"
				// 同一 (site, eid) は重複排除される
				+ "<div class=\"fm-andfactory-viewer\" "
				+ "data-fm-andfactory-site=\" pocket \" "
				+ "data-fm-andfactory-eid=\"446977\"></div>"
				// 有効な ciao ビューアー
				+ "<div class=\"fm-andfactory-viewer\" "
				+ "data-fm-andfactory-site=\"ciao\" "
				+ "data-fm-andfactory-eid=\"4415\"></div>"
				// 不正サイト / 不正 ID は除外
				+ "<div class=\"fm-andfactory-viewer\" data-fm-andfactory-site=\"evil\" data-fm-andfactory-eid=\"123\"></div>"
				+ "<div class=\"fm-andfactory-viewer\" data-fm-andfactory-site=\"pocket\" data-fm-andfactory-eid=\"0\"></div>"
				+ "<div class=\"fm-andfactory-viewer\" data-fm-andfactory-site=\"ciao\" data-fm-andfactory-eid=\"99999999999\"></div>"
				+ "</div>";

		AndFactoryWebViewSupport.Detection det = AndFactoryWebViewSupport.detect(html);
		assertTrue(det.hasEpisodeMarkup());
		assertTrue(det.hasViewerPlaceholder());
		assertEquals(2, det.getViewers().size());
		assertEquals("pocket", det.getViewers().get(0).getSite());
		assertEquals(446977, det.getViewers().get(0).getEpisodeId());
		assertEquals("ciao", det.getViewers().get(1).getSite());
		assertEquals(4415, det.getViewers().get(1).getEpisodeId());
	}

	@Test
	public void unavailableEpisodeEnablesCssWithoutEnablingJs() {
		String html = "<div class=\"fm-andfactory-episode fm-andfactory-episode--unavailable\">"
				+ "<div class=\"fm-andfactory-header\"><h2>タイトル</h2><p class=\"fm-andfactory-meta\">著者</p></div>"
				+ "<figure class=\"fm-andfactory-thumbnail\"><img src=\"https://example.com/t.jpg\"></figure>"
				+ "<p class=\"fm-andfactory-notice\">このエピソードはちゃおプラス上で有料または会員限定公開のため取得対象外です。</p>"
				+ "<p class=\"fm-andfactory-permalink\"><a href=\"https://ciao.shogakukan.co.jp/comics/title/45/episode/4418\">元ページで読む</a></p>"
				+ "</div>";

		AndFactoryWebViewSupport.Detection det = AndFactoryWebViewSupport.detect(html);
		assertTrue(det.hasEpisodeMarkup());
		assertFalse(det.hasViewerPlaceholder());
		assertTrue(det.getViewers().isEmpty());
	}

	@Test
	public void computeHashAndBuildApiRequestMatchReferenceVectors() {
		String expectedPocket = digestHex(
				"SHA-512",
				digestHex("SHA-256", digestHex("SHA-256", "episode_id") + "_" + digestHex("SHA-512", "446977"))
						+ digestHex("SHA-256", "") + "_" + digestHex("SHA-512", ""));
		assertEquals(
				expectedPocket,
				AndFactoryWebViewSupport.computeHash("pocket", Collections.singletonMap("episode_id", "446977")));

		Map<String, String> ciaoA = new LinkedHashMap<>();
		ciaoA.put("version", "6.0.0");
		ciaoA.put("platform", "3");
		ciaoA.put("episode_id", "4415");
		Map<String, String> ciaoB = new LinkedHashMap<>();
		ciaoB.put("episode_id", "4415");
		ciaoB.put("platform", "3");
		ciaoB.put("version", "6.0.0");

		String hA = AndFactoryWebViewSupport.computeHash("ciao", ciaoA);
		String hB = AndFactoryWebViewSupport.computeHash("ciao", ciaoB);
		assertEquals(hA, hB);

		String joinedCiao = digestHex("SHA-256", "episode_id") + "_" + digestHex("SHA-512", "4415")
				+ "," + digestHex("SHA-256", "platform") + "_" + digestHex("SHA-512", "3")
				+ "," + digestHex("SHA-256", "version") + "_" + digestHex("SHA-512", "6.0.0");
		assertEquals(digestHex("SHA-512", digestHex("SHA-256", joinedCiao)), hA);
		assertEquals("", AndFactoryWebViewSupport.computeHash("unknown", Collections.singletonMap("a", "b")));

		// buildApiRequest: pocket secure + headers
		AndFactoryWebViewSupport.ApiRequest pocketReq = AndFactoryWebViewSupport.buildApiRequest(
				"pocket",
				"/web/episode/viewer",
				Collections.singletonMap("episode_id", "446977"),
				true);
		assertEquals("https://se-api.pocket.shonenmagazine.com/web/episode/viewer?episode_id=446977", pocketReq.getUrl());
		assertEquals(expectedPocket, pocketReq.getHeaders().get("x-manga-hash"));
		assertEquals("false", pocketReq.getHeaders().get("x-manga-is-crawler"));
		assertEquals("3", pocketReq.getHeaders().get("x-manga-platform"));
		assertEquals("0", pocketReq.getHeaders().get("x-manga-client-id"));
		assertEquals("https://pocket.shonenmagazine.com", pocketReq.getHeaders().get("Origin"));
		assertEquals("https://pocket.shonenmagazine.com/", pocketReq.getHeaders().get("Referer"));

		// buildApiRequest: ciao merges base query before signing
		AndFactoryWebViewSupport.ApiRequest ciaoReq = AndFactoryWebViewSupport.buildApiRequest(
				"ciao",
				"/web/episode/viewer",
				Collections.singletonMap("episode_id", "4415"),
				false);
		assertEquals(
				"https://api.ciao.shogakukan.co.jp/web/episode/viewer?version=6.0.0&platform=3&episode_id=4415",
				ciaoReq.getUrl());
		assertEquals(hA, ciaoReq.getHeaders().get("x-bambi-hash"));
		assertEquals("false", ciaoReq.getHeaders().get("x-bambi-is-crawler"));
		assertNull(ciaoReq.getHeaders().get("x-manga-platform"));
	}

	@Test
	public void decodeAndResolveScrambleSeedCoverPocketTablesAndCiaoUint32() {
		// 実測データ: title_id=2798 (偶数 -> テーブル0 'svdk0m7acl'), episode_id=446977, raw="lmcdd7al"
		assertEquals(
				Long.valueOf(95485880L),
				AndFactoryWebViewSupport.decodePocketScrambleSeed("lmcdd7al", 2798, 446977));

		// 奇数 title_id=2799 -> テーブル1 'q6jtf2xnog': "6jtf" -> "1234" ^ ((2799 + 1) & 0xffffffff) = 1234 ^ 2800 = 3890
		assertEquals(
				Long.valueOf(3890L),
				AndFactoryWebViewSupport.decodePocketScrambleSeed("6jtf", 2799, 1));

		assertNull(AndFactoryWebViewSupport.decodePocketScrambleSeed("zzzz", 2798, 446977));
		assertNull(AndFactoryWebViewSupport.decodePocketScrambleSeed("", 2798, 446977));
		assertNull(AndFactoryWebViewSupport.decodePocketScrambleSeed("sssssssssss", 2798, 446977));

		// pocket resolveScrambleSeed
		AndFactoryWebViewSupport.ScrambleSeedResult pocketOk = AndFactoryWebViewSupport.resolveScrambleSeed(
				"pocket", new JsonPrimitive("lmcdd7al"), 2798, 446977);
		assertTrue(pocketOk.isOk());
		assertEquals(Long.valueOf(95485880L), pocketOk.getSeed());

		AndFactoryWebViewSupport.ScrambleSeedResult pocketNull = AndFactoryWebViewSupport.resolveScrambleSeed(
				"pocket", JsonNull.INSTANCE, 2798, 446977);
		assertTrue(pocketNull.isOk());
		assertNull(pocketNull.getSeed());

		AndFactoryWebViewSupport.ScrambleSeedResult pocketBad = AndFactoryWebViewSupport.resolveScrambleSeed(
				"pocket", new JsonPrimitive("invalid!"), 2798, 446977);
		assertFalse(pocketBad.isOk());
		assertEquals("unsupported_scramble_seed", pocketBad.getError());

		// ciao resolveScrambleSeed: uint32 が int 上限を超える 3922537462L を正しく扱うこと
		AndFactoryWebViewSupport.ScrambleSeedResult ciaoLarge = AndFactoryWebViewSupport.resolveScrambleSeed(
				"ciao", new JsonPrimitive(3922537462L), 45, 4415);
		assertTrue(ciaoLarge.isOk());
		assertEquals(Long.valueOf(3922537462L), ciaoLarge.getSeed());

		AndFactoryWebViewSupport.ScrambleSeedResult ciaoZero = AndFactoryWebViewSupport.resolveScrambleSeed(
				"ciao", new JsonPrimitive(0), 45, 4415);
		assertTrue(ciaoZero.isOk());
		assertNull(ciaoZero.getSeed());

		AndFactoryWebViewSupport.ScrambleSeedResult ciaoFloat = AndFactoryWebViewSupport.resolveScrambleSeed(
				"ciao", new JsonPrimitive(12.5), 45, 4415);
		assertFalse(ciaoFloat.isOk());
		assertEquals("unsupported_scramble_seed", ciaoFloat.getError());

		AndFactoryWebViewSupport.ScrambleSeedResult ciaoOverflow = AndFactoryWebViewSupport.resolveScrambleSeed(
				"ciao", new JsonPrimitive("4294967296"), 45, 4415);
		assertFalse(ciaoOverflow.isOk());
		assertEquals("unsupported_scramble_seed", ciaoOverflow.getError());
	}

	@Test
	public void cdnAllowlistExpiresAndAssetHelpersValidateInputs() {
		assertTrue(AndFactoryWebViewSupport.isAllowedCdnImageUrl(
				"pocket",
				"https://mgpk-cdn.magazinepocket.com/page1.jpg?Expires=1796780252&Signature=abc"));
		assertTrue(AndFactoryWebViewSupport.isAllowedCdnImageUrl(
				"ciao",
				"https://CDN.CIAO.SHOGAKUKAN.CO.JP/p.jpg?Expires=1796780252"));
		assertFalse(AndFactoryWebViewSupport.isAllowedCdnImageUrl(
				"pocket",
				"http://mgpk-cdn.magazinepocket.com/insecure.jpg"));
		assertFalse(AndFactoryWebViewSupport.isAllowedCdnImageUrl(
				"pocket",
				"https://evil.example/a.jpg"));
		assertFalse(AndFactoryWebViewSupport.isAllowedCdnImageUrl(
				"ciao",
				"https://cdn.ciao.shogakukan.co.jp:8443/p.jpg"));
		assertFalse(AndFactoryWebViewSupport.isAllowedCdnImageUrl(
				"ciao",
				"https://cdn.ciao.shogakukan.co.jp/p.jpg\n"));

		assertEquals(
				Long.valueOf(1796780252L),
				AndFactoryWebViewSupport.extractUrlExpires(
						"https://mgpk-cdn.magazinepocket.com/p1.jpg?Expires=1796780252&Signature=abc"));
		assertNull(AndFactoryWebViewSupport.extractUrlExpires(
				"https://mgpk-cdn.magazinepocket.com/p1.jpg?Expires=notdigits"));

		assertEquals(
				"andfactory/andfactory-renderer.js",
				AndFactoryWebViewSupport.resolveAssetPath(AndFactoryWebViewSupport.RENDERER_JS_URL));
		assertNull(AndFactoryWebViewSupport.resolveAssetPath(
				AndFactoryWebViewSupport.RENDERER_JS_URL + "?foo=1"));

		AndFactoryWebViewSupport.ParsedEndpointRequest parsed =
				AndFactoryWebViewSupport.parseEndpointRequest(
						AndFactoryWebViewSupport.VIEWER_ENDPOINT_URL
								+ "?session=0123456789abcdef0123456789abcdef&site=pocket&eid=446977");
		assertNotNull(parsed);
		assertEquals("pocket", parsed.getQueryParams().get("site"));
		assertEquals("446977", parsed.getQueryParams().get("eid"));
		assertNull(AndFactoryWebViewSupport.parseEndpointRequest("http://appassets.androidplatform.net/andfactory/viewer"));

		String validToken = "0123456789abcdef0123456789abcdef";
		String tag = AndFactoryWebViewSupport.buildScriptTag(validToken);
		assertTrue(tag.contains("data-andfactory-session=\"" + validToken + "\""));
		assertEquals("", AndFactoryWebViewSupport.buildScriptTag("bad-token"));

		String css = AndFactoryWebViewSupport.getAndFactoryCss();
		assertTrue(css.contains(".fm-andfactory-episode .fm-andfactory-thumbnail {"));
		assertTrue(css.contains("max-width: 240px !important;"));
		assertTrue(css.contains("max-width: min(240px, 100%) !important;"));
		assertTrue(css.contains(".fm-andfactory-fallback-link"));
		assertTrue(css.contains(".fm-andfactory-permalink"));
	}

	@Test
	public void sessionEnforcesVisibilityGateAndDoesNotCallViewerApiWhenUnavailable() {
		String html = "<div class=\"fm-andfactory-viewer\" data-fm-andfactory-site=\"ciao\" data-fm-andfactory-eid=\"4418\"></div>";
		AndFactoryWebViewSupport.Detection detection = AndFactoryWebViewSupport.detect(html);

		MockHttpTransport transport = new MockHttpTransport((url, headers, maxBytes) -> {
			if (url.contains("/web/episode?")) {
				return jsonResult(200, "{"
						+ "\"status\":\"success\","
						+ "\"response_code\":0,"
						+ "\"episode\":{"
						+ "\"title_id\":45,"
						+ "\"episode_id\":4418,"
						+ "\"point\":40,"
						+ "\"is_page_visible\":0,"
						+ "\"ticket_rental_enabled\":1"
						+ "}}");
			}
			throw new AssertionError("非公開話で viewer API が呼ばれてはならない: " + url);
		});

		AndFactoryWebViewSupport.Session session =
				AndFactoryWebViewSupport.Session.createForTest(detection, transport, new AtomicLong(1796778000_000L)::get);
		AndFactoryWebViewSupport.EndpointResponse resp =
				session.handleViewerRequest(session.getSessionToken(), "ciao", "4418");

		assertEquals(200, resp.getStatusCode());
		assertEquals(1, transport.requestedUrls.size());
		assertTrue(transport.requestedUrls.get(0).contains("/web/episode?"));

		JsonObject body = JsonParser.parseString(new String(resp.getBody(), StandardCharsets.UTF_8)).getAsJsonObject();
		assertFalse(body.get("ok").getAsBoolean());
		assertEquals("episode_unavailable", body.get("error").getAsString());
		assertEquals(40, body.get("point").getAsInt());
		assertTrue(body.get("ticketRentalEnabled").getAsBoolean());
	}

	@Test
	public void sessionResolvesFreeEpisodeFiltersCdnAndRejectsUnauthorizedOrInvalidRequests() {
		String html = "<div class=\"fm-andfactory-viewer\" data-fm-andfactory-site=\"pocket\" data-fm-andfactory-eid=\"446977\"></div>"
				+ "<div class=\"fm-andfactory-viewer\" data-fm-andfactory-site=\"ciao\" data-fm-andfactory-eid=\"4415\"></div>";
		AndFactoryWebViewSupport.Detection detection = AndFactoryWebViewSupport.detect(html);

		MockHttpTransport transport = new MockHttpTransport((url, headers, maxBytes) -> {
			if (url.startsWith("https://api.pocket.shonenmagazine.com/web/episode?")) {
				return jsonResult(200, "{\"status\":\"success\",\"response_code\":0,\"episode\":{\"title_id\":2798,\"episode_id\":446977,\"is_page_visible\":1}}");
			}
			if (url.startsWith("https://se-api.pocket.shonenmagazine.com/web/episode/viewer?")) {
				return jsonResult(200, "{"
						+ "\"status\":\"success\","
						+ "\"response_code\":0,"
						+ "\"title_id\":2798,"
						+ "\"episode_id\":446977,"
						+ "\"scramble_seed\":\"lmcdd7al\","
						+ "\"page_list\":["
						+ "\"https://evil.example/a.jpg\","
						+ "\"http://mgpk-cdn.magazinepocket.com/insecure.jpg\","
						+ "\"https://mgpk-cdn.magazinepocket.com/p1.jpg?Expires=1796780252&Signature=abc\","
						+ "\"https://mgpk-cdn.magazinepocket.com/p2.jpg?Expires=1796780252&Signature=def\""
						+ "]}");
			}
			if (url.startsWith("https://api.ciao.shogakukan.co.jp/web/episode?")) {
				return jsonResult(200, "{\"status\":\"success\",\"response_code\":0,\"episode\":{\"title_id\":45,\"episode_id\":4415,\"is_page_visible\":1}}");
			}
			if (url.startsWith("https://api.ciao.shogakukan.co.jp/web/episode/viewer?")) {
				return jsonResult(200, "{"
						+ "\"status\":\"success\","
						+ "\"response_code\":0,"
						+ "\"title_id\":45,"
						+ "\"episode_id\":4415,"
						+ "\"scramble_seed\":3922537462,"
						+ "\"scramble_ver\":1,"
						+ "\"page_list\":["
						+ "\"https://cdn.ciao.shogakukan.co.jp/p1.jpg\""
						+ "]}");
			}
			return jsonResult(404, "");
		});

		AtomicLong clockMs = new AtomicLong(1796778000_000L);
		AndFactoryWebViewSupport.Session session =
				AndFactoryWebViewSupport.Session.createForTest(detection, transport, clockMs::get);
		String token = session.getSessionToken();

		// 1. 不正トークン / ホワイトリスト外は拒否
		assertEquals(403, session.handleViewerRequest("wrong", "pocket", "446977").getStatusCode());
		assertEquals(400, session.handleViewerRequest(token, "pocket", "999999").getStatusCode());
		assertEquals(400, session.handleViewerRequest(token, "unknown", "446977").getStatusCode());

		// 2. pocket 解決検証
		AndFactoryWebViewSupport.EndpointResponse pocketResp = session.handleViewerRequest(token, "pocket", "446977");
		assertEquals(200, pocketResp.getStatusCode());
		assertTrue(transport.requestedHeaders.get(0).containsKey("x-manga-hash"));
		assertEquals("3", transport.requestedHeaders.get(1).get("x-manga-platform"));
		JsonObject pocketJson = JsonParser.parseString(new String(pocketResp.getBody(), StandardCharsets.UTF_8)).getAsJsonObject();
		assertTrue(pocketJson.get("ok").getAsBoolean());
		assertEquals(95485880L, pocketJson.get("scrambleSeed").getAsLong());
		assertEquals(0, pocketJson.get("scrambleVer").getAsInt());
		assertEquals(4, pocketJson.get("divNum").getAsInt());
		assertEquals(1796780252L, pocketJson.get("expiresAt").getAsLong());
		JsonArray pocketPages = pocketJson.getAsJsonArray("pages");
		assertEquals(2, pocketPages.size());
		assertEquals(
				"https://mgpk-cdn.magazinepocket.com/p1.jpg?Expires=1796780252&Signature=abc",
				pocketPages.get(0).getAsJsonObject().get("url").getAsString());

		// 3. ciao 解決検証（Expires なし時はデフォルト TTL 540 秒、uint32 シード保持）
		AndFactoryWebViewSupport.EndpointResponse ciaoResp = session.handleViewerRequest(token, "ciao", "4415");
		assertEquals(200, ciaoResp.getStatusCode());
		JsonObject ciaoJson = JsonParser.parseString(new String(ciaoResp.getBody(), StandardCharsets.UTF_8)).getAsJsonObject();
		assertTrue(ciaoJson.get("ok").getAsBoolean());
		assertEquals(3922537462L, ciaoJson.get("scrambleSeed").getAsLong());
		assertEquals(1, ciaoJson.get("scrambleVer").getAsInt());
		assertEquals(1796778000L + 540L, ciaoJson.get("expiresAt").getAsLong());

		// 4. close() で通信キャンセル・以降 403
		session.close();
		assertTrue(transport.cancelled.get());
		assertTrue(session.isClosed());
		assertEquals(403, session.handleViewerRequest(token, "pocket", "446977").getStatusCode());
	}

	@Test
	public void sessionReturns502OnUnsupportedScrambleSeedOrApiFailure() {
		String html = "<div class=\"fm-andfactory-viewer\" data-fm-andfactory-site=\"pocket\" data-fm-andfactory-eid=\"446977\"></div>";
		AndFactoryWebViewSupport.Detection detection = AndFactoryWebViewSupport.detect(html);

		MockHttpTransport badSeedTransport = new MockHttpTransport((url, headers, maxBytes) -> {
			if (url.contains("/web/episode?")) {
				return jsonResult(200, "{\"status\":\"success\",\"response_code\":0,\"episode\":{\"title_id\":2798,\"episode_id\":446977,\"is_page_visible\":1}}");
			}
			return jsonResult(200, "{\"status\":\"success\",\"response_code\":0,\"title_id\":2798,\"episode_id\":446977,\"scramble_seed\":\"UNKNOWN!\",\"page_list\":[\"https://mgpk-cdn.magazinepocket.com/p1.jpg\"]}");
		});

		AndFactoryWebViewSupport.Session badSeedSession =
				AndFactoryWebViewSupport.Session.createForTest(detection, badSeedTransport, () -> 1796778000_000L);
		AndFactoryWebViewSupport.EndpointResponse seedResp =
				badSeedSession.handleViewerRequest(badSeedSession.getSessionToken(), "pocket", "446977");
		assertEquals(502, seedResp.getStatusCode());
		JsonObject seedBody = JsonParser.parseString(new String(seedResp.getBody(), StandardCharsets.UTF_8)).getAsJsonObject();
		assertFalse(seedBody.get("ok").getAsBoolean());
		assertEquals("unsupported_scramble_seed", seedBody.get("error").getAsString());

		MockHttpTransport ioErrorTransport = new MockHttpTransport((url, headers, maxBytes) -> {
			throw new IOException("network down");
		});
		AndFactoryWebViewSupport.Session ioSession =
				AndFactoryWebViewSupport.Session.createForTest(detection, ioErrorTransport, () -> 1796778000_000L);
		AndFactoryWebViewSupport.EndpointResponse ioResp =
				ioSession.handleViewerRequest(ioSession.getSessionToken(), "pocket", "446977");
		assertEquals(502, ioResp.getStatusCode());
		JsonObject ioBody = JsonParser.parseString(new String(ioResp.getBody(), StandardCharsets.UTF_8)).getAsJsonObject();
		assertEquals("episode_fetch_failed", ioBody.get("error").getAsString());
	}
}
