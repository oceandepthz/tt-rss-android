package org.fox.ttrss;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.fox.ttrss.types.Article;
import org.fox.ttrss.util.RefererImageProxyWebViewSupport;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.Interceptor;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;

/**
 * RefererImageProxyWebViewSupport および関連抽出処理の単体テスト。
 */
public class RefererImageProxyWebViewSupportTest {

	private static final String SAMPLE_URL =
			"https://storage.mantan-web.jp/w=1280,h=534,f=webp:auto/images/2026/12/18/20261218dog00m200027000a/001.jpg";
	private static final String SAMPLE_URL_2 =
			"https://storage.mantan-web.jp/w=680,f=webp:auto,q=90/images/2026/12/18/002.jpg";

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
	private static final byte[] SAMPLE_AVIF_MAJOR = new byte[]{
			0x00, 0x00, 0x00, 0x18,
			'f', 't', 'y', 'p',
			'a', 'v', 'i', 'f',
			0x00, 0x00, 0x00, 0x00,
			'm', 'i', 'f', '1',
			'm', 'i', 'a', 'f'
	};
	private static final byte[] SAMPLE_AVIF_COMPAT = new byte[]{
			0x00, 0x00, 0x00, 0x1C,
			'f', 't', 'y', 'p',
			'm', 'i', 'f', '1',
			0x00, 0x00, 0x00, 0x00,
			'm', 'i', 'a', 'f',
			'a', 'v', 'i', 'f',
			'm', 'a', '1', 'B'
	};
	private static final byte[] SAMPLE_MP4 = new byte[]{
			0x00, 0x00, 0x00, 0x18,
			'f', 't', 'y', 'p',
			'i', 's', 'o', 'm',
			0x00, 0x00, 0x02, 0x00,
			'i', 's', 'o', 'm',
			'm', 'p', '4', '1'
	};

	private interface MockResponder {
		RefererImageProxyWebViewSupport.HttpResult respond(
				String method,
				String url,
				Map<String, String> headers,
				int maxBytes) throws IOException;
	}

	private static final class MockHttpTransport implements RefererImageProxyWebViewSupport.HttpTransport {
		final AtomicBoolean cancelled = new AtomicBoolean(false);
		final List<String> requestedMethods = new ArrayList<>();
		final List<String> requestedUrls = new ArrayList<>();
		final List<Map<String, String>> requestedHeaders = new ArrayList<>();
		final List<Integer> requestedMaxBytes = new ArrayList<>();
		private final MockResponder responder;

		MockHttpTransport(MockResponder responder) {
			this.responder = responder;
		}

		@Override
		public RefererImageProxyWebViewSupport.HttpResult request(
				String method,
				String url,
				Map<String, String> headers,
				int maxBytes) throws IOException {
			requestedMethods.add(method);
			requestedUrls.add(url);
			requestedHeaders.add(headers);
			requestedMaxBytes.add(Integer.valueOf(maxBytes));
			return responder.respond(method, url, headers, maxBytes);
		}

		@Override
		public void cancelAll() {
			cancelled.set(true);
		}
	}

	private static String repeatChar(char ch, int count) {
		StringBuilder sb = new StringBuilder(count);
		for (int i = 0; i < count; i++) {
			sb.append(ch);
		}
		return sb.toString();
	}

	private static String singleToken(RefererImageProxyWebViewSupport.ProcessResult result) {
		return result.getTokenToUrl().keySet().iterator().next();
	}

	@Test
	public void normalizeRefererProxyUrl_acceptsValidUrlsAndRejectsUnsafeUrls() {
		assertEquals(SAMPLE_URL, RefererImageProxyWebViewSupport.normalizeRefererProxyUrl(SAMPLE_URL));
		assertEquals("https://mantan-web.jp/", RefererImageProxyWebViewSupport.getRefererForUrl(SAMPLE_URL));
		assertTrue(RefererImageProxyWebViewSupport.isAllowedRefererProxyUrl(SAMPLE_URL));
		assertEquals(
				"https://storage.mantan-web.jp/contents/1/a.jpg?x=1",
				RefererImageProxyWebViewSupport.normalizeRefererProxyUrl(
						"  http://STORAGE.MANTAN-WEB.JP/contents/1/a.jpg?x=1  "));
		assertEquals(
				"https://storage.mantan-web.jp/images/a.jpg",
				RefererImageProxyWebViewSupport.normalizeRefererProxyUrl("//storage.mantan-web.jp/images/a.jpg"));

		String[] rejectedUrls = new String[]{
				null,
				"",
				"   ",
				"https://example.com/a.jpg",
				"https://mantan-web.jp/a.jpg",
				"https://evil-storage.mantan-web.jp/a.jpg",
				"https://storage.mantan-web.jp.evil.com/a.jpg",
				"javascript:alert(1)",
				"https://user@storage.mantan-web.jp/a.jpg",
				"https://user:pass@storage.mantan-web.jp/a.jpg",
				"https://storage.mantan-web.jp:443/a.jpg",
				"https://storage.mantan-web.jp:8443/a.jpg",
				"https://storage.mantan-web.jp/images/../secret.jpg",
				"https://storage.mantan-web.jp/images/%2e%2e/secret.jpg",
				"https://storage.mantan-web.jp/images/a%2fb.jpg",
				"https://storage.mantan-web.jp/images/a%5cb.jpg",
				"https://storage.mantan-web.jp/images/a%ZZ.jpg",
				"https://storage.mantan-web.jp/images/a\\b.jpg",
				"https://storage.mantan-web.jp/images/a.jpg#frag",
				"https://storage.mantan-web.jp/images/a b.jpg",
				"https://storage.mantan-web.jp/images/a.jpg\r\nX: 1",
				"https://storage.mantan-web.jp/" + repeatChar('a', RefererImageProxyWebViewSupport.MAX_URL_LENGTH)
		};
		for (String bad : rejectedUrls) {
			assertNull("Should reject: " + bad, RefererImageProxyWebViewSupport.normalizeRefererProxyUrl(bad));
			assertNull("Should not return referer for: " + bad, RefererImageProxyWebViewSupport.getRefererForUrl(bad));
			assertFalse("Should disallow: " + bad, RefererImageProxyWebViewSupport.isAllowedRefererProxyUrl(bad));
		}
	}

	@Test
	public void extractFirstAllowedSrcsetUrl_handlesCommaContainingUrls() {
		String srcset = "https://example.com/skip,1.jpg 1x, "
				+ SAMPLE_URL_2 + " 1x,"
				+ SAMPLE_URL + " 1.76x";
		assertEquals(SAMPLE_URL_2, RefererImageProxyWebViewSupport.extractFirstAllowedSrcsetUrl(srcset));

		String validNoDescriptor = "https://example.com/skip,1.jpg 1x, " + SAMPLE_URL_2 + ", https://example.com/end.jpg 2x";
		assertEquals(SAMPLE_URL_2, RefererImageProxyWebViewSupport.extractFirstAllowedSrcsetUrl(validNoDescriptor));

		assertNull(RefererImageProxyWebViewSupport.extractFirstAllowedSrcsetUrl("https://example.com/a,b.jpg 1x"));
		assertNull(RefererImageProxyWebViewSupport.extractFirstAllowedSrcsetUrl(""));
		assertNull(RefererImageProxyWebViewSupport.extractFirstAllowedSrcsetUrl(null));
	}

	@Test
	public void process_fastSkipsNormalArticleWithoutModification() {
		String html = "<p>通常の記事</p><pre><code>line1\n  line2</code></pre><img src=\"https://example.com/a.jpg\">";
		RefererImageProxyWebViewSupport.ProcessResult result = RefererImageProxyWebViewSupport.process(html);
		assertFalse(result.hasProxiedImages());
		assertSame(html, result.getHtml());
		assertEquals("", result.getSessionToken());
		assertTrue(result.getTokenToUrl().isEmpty());
	}

	@Test
	public void process_convertsNewAndLegacyImagesAndIsIdempotent() {
		String html = "<pre><code>int x = 1;\n    int y = 2;</code></pre>"
				+ "<img id=\"m1\" src=\"" + RefererImageProxyWebViewSupport.PLACEHOLDER_DATA_URI + "\" "
				+ RefererImageProxyWebViewSupport.PROXY_SRC_ATTR + "=\"" + SAMPLE_URL + "\">"
				+ "<img id=\"m2\" src=\"" + SAMPLE_URL + "\" referrerpolicy=\"no-referrer\" "
				+ "srcset=\"" + SAMPLE_URL_2 + " 1x, " + SAMPLE_URL + " 2x\">"
				+ "<img id=\"m3\" srcset=\"" + SAMPLE_URL_2 + " 1x\" referrerpolicy=\"no-referrer\">"
				+ "<img id=\"b1\" src=\"https://app.kozono.org/imgproxy/bunshunismcdn/mwimgs/a/b.jpg\">"
				+ "<img id=\"o1\" src=\"https://example.com/d.jpg\">"
				+ "<img id=\"bad\" " + RefererImageProxyWebViewSupport.PROXY_SRC_ATTR + "=\"https://evil.example/a.jpg\" src=\"https://example.com/keep.jpg\">";

		RefererImageProxyWebViewSupport.ProcessResult first = RefererImageProxyWebViewSupport.process(html);
		assertTrue(first.hasProxiedImages());
		// m1/m2 は同一 URL のためトークン再利用（計 2 トークン）
		assertEquals(2, first.getTokenToUrl().size());
		assertTrue(first.getHtml().contains("int x = 1;\n    int y = 2;"));

		Document doc = Jsoup.parseBodyFragment(first.getHtml());
		Element m1 = doc.getElementById("m1");
		Element m2 = doc.getElementById("m2");
		Element m3 = doc.getElementById("m3");
		assertNotNull(m1);
		assertNotNull(m2);
		assertNotNull(m3);

		assertTrue(m1.attr("src").startsWith(RefererImageProxyWebViewSupport.IMAGE_ENDPOINT_URL + "?session=" + first.getSessionToken() + "&token="));
		assertEquals(SAMPLE_URL, m1.attr(RefererImageProxyWebViewSupport.PROXY_SRC_ATTR));
		assertEquals(m1.attr("src"), m2.attr("src"));
		assertFalse(m2.hasAttr("srcset"));
		assertFalse(m3.hasAttr("srcset"));
		assertEquals(SAMPLE_URL_2, m3.attr(RefererImageProxyWebViewSupport.PROXY_SRC_ATTR));
		assertEquals("https://app.kozono.org/imgproxy/bunshunismcdn/mwimgs/a/b.jpg", doc.getElementById("b1").attr("src"));
		assertEquals("https://example.com/d.jpg", doc.getElementById("o1").attr("src"));
		assertEquals("https://example.com/keep.jpg", doc.getElementById("bad").attr("src"));

		// 冪等性検証: 変換済み HTML を再処理しても対象 URL・件数・srcset 不在が維持される
		RefererImageProxyWebViewSupport.ProcessResult second = RefererImageProxyWebViewSupport.process(first.getHtml());
		assertTrue(second.hasProxiedImages());
		assertEquals(2, second.getTokenToUrl().size());
		Document doc2 = Jsoup.parseBodyFragment(second.getHtml());
		assertEquals(SAMPLE_URL, doc2.getElementById("m1").attr(RefererImageProxyWebViewSupport.PROXY_SRC_ATTR));
		assertEquals(SAMPLE_URL_2, doc2.getElementById("m3").attr(RefererImageProxyWebViewSupport.PROXY_SRC_ATTR));
		assertFalse(doc2.getElementById("m2").hasAttr("srcset"));
	}

	@Test
	public void process_skipsWhenOnlyDisallowedHostMentionedInText() {
		String html = "<p>URL 例: https://storage.mantan-web.jp/not-an-img.jpg</p>"
				+ "<img src=\"https://storage.mantan-web.jp:8443/bad.jpg\">";
		RefererImageProxyWebViewSupport.ProcessResult result = RefererImageProxyWebViewSupport.process(html);
		assertFalse(result.hasProxiedImages());
		assertSame(html, result.getHtml());
	}

	@Test
	public void session_handlesAuthorizedRequestTtlCloseAndReverseLookup() {
		String html = "<img src=\"" + SAMPLE_URL + "\">";
		RefererImageProxyWebViewSupport.ProcessResult result = RefererImageProxyWebViewSupport.process(html);
		String token = singleToken(result);
		AtomicLong now = new AtomicLong(1_000_000L);
		MockHttpTransport transport = new MockHttpTransport((method, url, headers, maxBytes) ->
				new RefererImageProxyWebViewSupport.HttpResult(200, "image/webp; charset=binary", SAMPLE_WEBP, ""));

		RefererImageProxyWebViewSupport.Session session =
				RefererImageProxyWebViewSupport.Session.createForTest(result, transport, now::get);

		// 長押しメニュー逆引き
		String proxiedUrl = RefererImageProxyWebViewSupport.IMAGE_ENDPOINT_URL
				+ "?session=" + session.getSessionToken() + "&token=" + token;
		assertEquals(SAMPLE_URL, RefererImageProxyWebViewSupport.resolveOriginalUrl(session, proxiedUrl));
		assertEquals(
				"https://example.com/normal.jpg",
				RefererImageProxyWebViewSupport.resolveOriginalUrl(session, "https://example.com/normal.jpg"));
		String wrongSessionUrl = RefererImageProxyWebViewSupport.IMAGE_ENDPOINT_URL
				+ "?session=00000000000000000000000000000000&token=" + token;
		assertEquals(wrongSessionUrl, RefererImageProxyWebViewSupport.resolveOriginalUrl(session, wrongSessionUrl));

		// 正常取得＋固定 Referer ヘッダ検証
		RefererImageProxyWebViewSupport.EndpointResponse ok =
				session.handleImageRequest(session.getSessionToken(), token);
		assertEquals(200, ok.getStatusCode());
		assertEquals("image/webp", ok.getMimeType());
		assertNull(ok.getEncoding());
		assertArrayEquals(SAMPLE_WEBP, ok.getBody());
		assertEquals("no-store", ok.getHeaders().get("Cache-Control"));
		assertEquals("nosniff", ok.getHeaders().get("X-Content-Type-Options"));
		assertEquals(1, transport.requestedUrls.size());
		assertEquals("GET", transport.requestedMethods.get(0));
		assertEquals(SAMPLE_URL, transport.requestedUrls.get(0));
		assertEquals("https://mantan-web.jp/", transport.requestedHeaders.get(0).get("Referer"));
		assertEquals(Integer.valueOf(RefererImageProxyWebViewSupport.MAX_IMAGE_BYTES), transport.requestedMaxBytes.get(0));

		// 不正セッション・不正トークン
		assertEquals(403, session.handleImageRequest("00000000000000000000000000000000", token).getStatusCode());
		assertEquals(403, session.handleImageRequest(session.getSessionToken(), "invalid").getStatusCode());
		assertEquals(403, session.handleImageRequest(session.getSessionToken(), "11111111111111111111111111111111").getStatusCode());

		// attachments 用 registerImageUrl の重複再利用・非許可拒否
		String registered1 = session.registerImageUrl(SAMPLE_URL_2);
		String registered2 = session.registerImageUrl(SAMPLE_URL_2);
		assertNotNull(registered1);
		assertEquals(registered1, registered2);
		assertEquals(SAMPLE_URL_2, RefererImageProxyWebViewSupport.resolveOriginalUrl(session, registered1));
		assertNull(session.registerImageUrl("https://evil.example/a.jpg"));

		// TTL 超過
		now.addAndGet(RefererImageProxyWebViewSupport.IMAGE_TOKEN_TTL_MILLIS + 1L);
		assertEquals(403, session.handleImageRequest(session.getSessionToken(), token).getStatusCode());

		// close() で無効化＋cancelAll 呼び出し
		session.close();
		assertTrue(session.isClosed());
		assertTrue(transport.cancelled.get());
		assertNull(session.registerImageUrl(SAMPLE_URL));
		assertEquals(403, session.handleImageRequest(session.getSessionToken(), token).getStatusCode());
	}

	@Test
	public void handleImageRequest_validatesMimeMagicBytesRedirectsSizeAndErrors() {
		String html = "<img src=\"" + SAMPLE_URL + "\">";
		RefererImageProxyWebViewSupport.ProcessResult result = RefererImageProxyWebViewSupport.process(html);
		String token = singleToken(result);

		// 許可 MIME 5 種（AVIF major / compat 含む）
		assertImageSuccess(result, token, "image/jpeg", SAMPLE_JPEG, "image/jpeg");
		assertImageSuccess(result, token, "image/png", SAMPLE_PNG, "image/png");
		assertImageSuccess(result, token, "image/webp", SAMPLE_WEBP, "image/webp");
		assertImageSuccess(result, token, "image/gif", SAMPLE_GIF, "image/gif");
		assertImageSuccess(result, token, "image/avif", SAMPLE_AVIF_MAJOR, "image/avif");
		assertImageSuccess(result, token, "image/avif", SAMPLE_AVIF_COMPAT, "image/avif");

		// 拒否 MIME（SVG / HTML / 空）
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(200, "image/svg+xml", "<svg/>".getBytes(StandardCharsets.UTF_8), ""),
				"invalid_mime");
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(200, "text/html; charset=utf-8", "<html/>".getBytes(StandardCharsets.UTF_8), ""),
				"invalid_mime");
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(200, "", SAMPLE_JPEG, ""),
				"invalid_mime");

		// マジックバイト不一致（HTML / SVG / MP4 偽装）
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(200, "image/jpeg", "<html>not image</html>".getBytes(StandardCharsets.UTF_8), ""),
				"invalid_image_magic");
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(200, "image/avif", SAMPLE_MP4, ""),
				"invalid_image_magic");

		// リダイレクト拒否
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(301, "image/jpeg", SAMPLE_JPEG, ""),
				"redirect_forbidden");
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(302, "image/jpeg", SAMPLE_JPEG, ""),
				"redirect_forbidden");
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(307, "image/jpeg", SAMPLE_JPEG, ""),
				"redirect_forbidden");

		// サイズ超過・HTTP エラー・IOException
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(0, "image/jpeg", null, "response_too_large"),
				"image_too_large");
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(403, "text/plain", "Forbidden".getBytes(StandardCharsets.UTF_8), ""),
				"http_403");
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(404, "text/plain", "Not Found".getBytes(StandardCharsets.UTF_8), ""),
				"http_404");
		assertImageError(result, token,
				new RefererImageProxyWebViewSupport.HttpResult(500, "text/plain", "Error".getBytes(StandardCharsets.UTF_8), ""),
				"http_500");

		MockHttpTransport throwingTransport = new MockHttpTransport((m, u, h, max) -> {
			throw new IOException("timeout");
		});
		RefererImageProxyWebViewSupport.Session s =
				RefererImageProxyWebViewSupport.Session.createForTest(result, throwingTransport, System::currentTimeMillis);
		RefererImageProxyWebViewSupport.EndpointResponse ioErr = s.handleImageRequest(s.getSessionToken(), token);
		assertEquals(502, ioErr.getStatusCode());
		assertTrue(new String(ioErr.getBody(), StandardCharsets.UTF_8).contains("network_error"));
	}

	@Test
	public void glideRefererNetworkInterceptor_setsFixedRefererOnlyWhenAllowedAndMissing() throws IOException {
		Interceptor interceptor = RefererImageProxyWebViewSupport.createGlideRefererNetworkInterceptor();

		// 1. 許可ホストかつ Referer 未設定 -> 固定 Referer 付与
		Request allowedReq = new Request.Builder().url(SAMPLE_URL).build();
		Request capturedAllowed = interceptAndCapture(interceptor, allowedReq);
		assertEquals("https://mantan-web.jp/", capturedAllowed.header("Referer"));

		// 2. 既に Referer がある場合は上書きしない
		Request presetReq = new Request.Builder()
				.url(SAMPLE_URL)
				.header("Referer", "https://custom.example/")
				.build();
		Request capturedPreset = interceptAndCapture(interceptor, presetReq);
		assertEquals("https://custom.example/", capturedPreset.header("Referer"));

		// 3. 非許可ホスト・ポート付き URL には付与しない
		Request otherReq = new Request.Builder().url("https://example.com/a.jpg").build();
		Request capturedOther = interceptAndCapture(interceptor, otherReq);
		assertNull(capturedOther.header("Referer"));

		Request portReq = new Request.Builder().url("https://storage.mantan-web.jp:8443/a.jpg").build();
		Request capturedPort = interceptAndCapture(interceptor, portReq);
		assertNull(capturedPort.header("Referer"));
	}

	@Test
	public void articleCollectMediaInfo_resolvesRefererProxyPlaceholderAndSrcset() {
		Article marked = new Article();
		marked.flavor_image = RefererImageProxyWebViewSupport.PLACEHOLDER_DATA_URI;
		marked.content = "<img src=\"" + RefererImageProxyWebViewSupport.PLACEHOLDER_DATA_URI
				+ "\" " + RefererImageProxyWebViewSupport.PROXY_SRC_ATTR + "=\"" + SAMPLE_URL + "\">";
		marked.collectMediaInfo();
		assertEquals(SAMPLE_URL, marked.flavorImageUri);

		Article legacySrcset = new Article();
		legacySrcset.content = "<img srcset=\"" + SAMPLE_URL_2 + " 1x, " + SAMPLE_URL + " 2x\">";
		legacySrcset.collectMediaInfo();
		assertEquals(SAMPLE_URL_2, legacySrcset.flavorImageUri);

		Article normal = new Article();
		normal.flavor_image = "https://example.com/thumb.jpg";
		normal.content = "<img src=\"https://example.com/body.jpg\">";
		normal.collectMediaInfo();
		assertEquals("https://example.com/thumb.jpg", normal.flavorImageUri);
	}

	private static void assertImageSuccess(
			RefererImageProxyWebViewSupport.ProcessResult result,
			String token,
			String contentType,
			byte[] body,
			String expectedMime) {
		MockHttpTransport transport = new MockHttpTransport((m, u, h, max) ->
				new RefererImageProxyWebViewSupport.HttpResult(200, contentType, body, ""));
		RefererImageProxyWebViewSupport.Session session =
				RefererImageProxyWebViewSupport.Session.createForTest(result, transport, System::currentTimeMillis);
		RefererImageProxyWebViewSupport.EndpointResponse resp =
				session.handleImageRequest(session.getSessionToken(), token);
		assertEquals(200, resp.getStatusCode());
		assertEquals(expectedMime, resp.getMimeType());
		assertArrayEquals(body, resp.getBody());
	}

	private static void assertImageError(
			RefererImageProxyWebViewSupport.ProcessResult result,
			String token,
			RefererImageProxyWebViewSupport.HttpResult upstream,
			String expectedErrorCode) {
		MockHttpTransport transport = new MockHttpTransport((m, u, h, max) -> upstream);
		RefererImageProxyWebViewSupport.Session session =
				RefererImageProxyWebViewSupport.Session.createForTest(result, transport, System::currentTimeMillis);
		RefererImageProxyWebViewSupport.EndpointResponse resp =
				session.handleImageRequest(session.getSessionToken(), token);
		assertEquals(502, resp.getStatusCode());
		String json = new String(resp.getBody(), StandardCharsets.UTF_8);
		assertTrue("Expected " + expectedErrorCode + " in " + json, json.contains("\"" + expectedErrorCode + "\""));
	}

	private static Request interceptAndCapture(Interceptor interceptor, Request request) throws IOException {
		Interceptor.Chain chain = mock(Interceptor.Chain.class);
		when(chain.request()).thenReturn(request);
		when(chain.proceed(any(Request.class))).thenAnswer(invocation -> {
			Request proceeded = invocation.getArgument(0);
			return new Response.Builder()
					.request(proceeded)
					.protocol(Protocol.HTTP_1_1)
					.code(200)
					.message("OK")
					.build();
		});
		interceptor.intercept(chain);
		ArgumentCaptor<Request> captor = ArgumentCaptor.forClass(Request.class);
		verify(chain).proceed(captor.capture());
		return captor.getValue();
	}
}
