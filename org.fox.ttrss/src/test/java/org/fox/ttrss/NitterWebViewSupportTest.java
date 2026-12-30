package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import android.content.Context;
import android.content.res.AssetManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.fox.ttrss.util.MermaidWebViewSupport;
import org.fox.ttrss.util.NitterWebViewSupport;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NitterWebViewSupport の単体テスト。
 */
public class NitterWebViewSupportTest {

	private static final Pattern FONT_FACE_PATTERN = Pattern.compile("@font-face\\s*\\{[^}]*\\}");
	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");
	private static final Pattern UNSCOPED_VERIFIED_ICON_PATTERN =
			Pattern.compile("(?<!div)\\.verified-icon(?![\\w-])");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(null));
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(""));
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(
				"<p>通常の記事です。</p><svg viewBox=\"0 0 24 24\"><path d=\"M0 0h24v24H0z\"></path></svg>"));
	}

	@Test
	public void plainTextMentioningKeywordsIsNotFalsePositive() {
		String textHtml = "<p>Nitter の main-thread や verified-icon と verified-badge の解説記事です。</p>";
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(textHtml));
	}

	@Test
	public void nitterSvgVerifiedBadgesAreDetected() {
		String[] variants = new String[] {"verified-icon blue", "verified-icon business",
				"verified-icon government", "verified-icon"};

		for (String iconClass : variants) {
			String html = "<div class=\"timeline main-thread\">"
					+ "<div class=\"main-tweet\"><div class=\"tweet-header\">"
					+ "<div class=\"fullname-and-username\">"
					+ "<a class=\"fullname\" href=\"https://example.test/user\">Example User</a>"
					+ "<div class=\"" + iconClass + "\">"
					+ "<svg class=\"verified-badge\" viewBox=\"0 0 24 24\" role=\"img\">"
					+ "<path class=\"verified-badge-bg\" d=\"M0 0h24v24H0z\"></path>"
					+ "<path class=\"verified-badge-check\" d=\"M10 16l-4-4\"></path>"
					+ "</svg></div>"
					+ "</div></div></div></div>";
			assertTrue("種別クラス '" + iconClass + "' が検出されること",
					NitterWebViewSupport.hasVerifiedBadge(html));
		}
	}

	@Test
	public void legacyFontelloAndSpanIconsAreNotDetected() {
		String legacySpanHtml = "<div class=\"main-thread\">"
				+ "<span class=\"icon-ok verified-icon blue\"></span>"
				+ "</div>";
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(legacySpanHtml));

		String legacyFontelloHtml = "<div class=\"main-thread\">"
				+ "<div class=\"verified-icon blue\">"
				+ "<span class=\"icon-circle verified-icon-circle\"></span>"
				+ "<span class=\"icon-ok verified-icon-check\"></span>"
				+ "</div></div>";
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(legacyFontelloHtml));
	}

	@Test
	public void verifiedBadgeOutsideMainThreadIsNotDetected() {
		String outsideHtml = "<div class=\"article-body\">"
				+ "<div class=\"verified-icon blue\">"
				+ "<svg class=\"verified-badge\" viewBox=\"0 0 24 24\">"
				+ "<path class=\"verified-badge-bg\" d=\"M0 0h24v24H0z\"></path>"
				+ "</svg></div></div>";
		assertFalse(NitterWebViewSupport.hasVerifiedBadge(outsideHtml));
	}

	@Test
	public void verifiedBadgeCssContainsRequiredRulesAndScoping() {
		String css = NitterWebViewSupport.getVerifiedBadgeCss();

		assertTrue(css.contains(".main-thread div.verified-icon {"));
		assertTrue(css.contains("display: inline-block;"));
		assertTrue(css.contains("position: relative;"));
		assertTrue(css.contains("width: 14px;"));
		assertTrue(css.contains("height: 14px;"));
		assertTrue(css.contains("margin: 0 2px;"));
		assertTrue(css.contains("vertical-align: middle;"));

		assertTrue(css.contains(".main-thread div.verified-icon .verified-badge {"));
		assertTrue(css.contains("display: block;"));
		assertTrue(css.contains("width: 100%;"));
		assertTrue(css.contains("height: 100%;"));
		assertTrue(css.contains("margin: 0;"));

		assertTrue(css.contains(".main-thread div.verified-icon .verified-badge :empty { display: initial !important; }"));
		assertTrue(css.contains(".main-thread div.verified-icon .verified-badge-bg { fill: currentColor; }"));
		assertTrue(css.contains(".main-thread div.verified-icon .verified-badge-check { fill: #ffffff; }"));
		assertTrue(css.contains(".main-thread div.verified-icon.blue .verified-badge-bg { fill: #1d9bf0; }"));
		assertTrue(css.contains(".main-thread div.verified-icon.business .verified-badge-bg { fill: #e2b719; }"));
		assertTrue(css.contains(".main-thread div.verified-icon.government .verified-badge-bg { fill: #829aab; }"));

		// すべての .verified-icon セレクタが div.verified-icon に限定されていることを検証
		Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
		int blockCount = 0;
		while (matcher.find()) {
			blockCount++;
			String[] selectors = matcher.group(1).split(",");
			for (String rawSelector : selectors) {
				String selector = rawSelector.trim();
				assertTrue("すべてのセレクタが .main-thread 配下にスコープされていること: " + selector,
						selector.startsWith(".main-thread "));
				assertFalse("div.verified-icon に限定されていないセレクタ: " + selector,
						UNSCOPED_VERIFIED_ICON_PATTERN.matcher(selector).find());
			}
		}
		assertTrue(blockCount >= 8);
	}

	@Test
	public void hasNitterContentDetectsMainThreadWithoutFalsePositives() {
		assertFalse(NitterWebViewSupport.hasNitterContent(null));
		assertFalse(NitterWebViewSupport.hasNitterContent(""));
		assertFalse(NitterWebViewSupport.hasNitterContent("<article><p>通常の記事です。</p></article>"));
		assertFalse(NitterWebViewSupport.hasNitterContent("<p>Nitter の main-thread の解説記事です。</p>"));

		String[] validSamples = new String[] {
				"<div class=\"main-thread\"><div class=\"tweet-content\">1行目\n2行目</div></div>",
				"<div class=\"main-thread\"><div class=\"media-body\">本文</div></div>",
				"<div class=\"main-thread\"><div class=\"quote-text\">引用</div></div>",
				"<div class=\"main-thread\"><div class=\"card-description\">説明</div></div>",
				"<div class=\"main-thread\"><div class=\"community-note-text\">ノート</div></div>",
				"<div class=\"main-thread\"><span class=\"tweet-stat\"><div class=\"icon-container\"><span class=\"icon-heart\"></span>10</div></span></div>",
				"<div class=\"main-thread\"><div class=\"verified-icon blue\"><svg class=\"verified-badge\"></svg></div></div>",
				"<div class=\"main-thread\"><div class=\"verified-icon business\"><span class=\"icon-circle verified-icon-circle\"></span><span class=\"icon-ok verified-icon-check\"></span></div></div>",
				"<div class=\"timeline main-thread\"><div class=\"tweet-content media-body\">本文\n改行</div><span class=\"tweet-stat\"><div class=\"icon-container\"><span class=\"icon-retweet\"></span>3</div></span></div>"
		};

		for (String sample : validSamples) {
			assertTrue(".main-thread コンテンツが検出されること: " + sample,
					NitterWebViewSupport.hasNitterContent(sample));
		}
	}

	@Test
	public void nitterCssContainsWhitespacePreservationAndStatSpacingRules() {
		String css = NitterWebViewSupport.getNitterCss();
		Map<String, String> selectorBodies = parseSelectorBodies(css);

		Map<String, String[]> expectedRules = new LinkedHashMap<>();
		expectedRules.put(".main-thread .tweet-content", new String[] {
				"white-space: pre-wrap;",
				"overflow-wrap: break-word;"
		});
		expectedRules.put(".main-thread .media-body", new String[] {
				"white-space: pre-wrap;",
				"overflow-wrap: break-word;"
		});
		expectedRules.put(".main-thread .quote-text", new String[] {
				"white-space: pre-wrap;",
				"overflow-wrap: break-word;"
		});
		expectedRules.put(".main-thread .card-description", new String[] {
				"white-space: pre-wrap;",
				"overflow-wrap: break-word;"
		});
		expectedRules.put(".main-thread .community-note-text", new String[] {
				"white-space: pre-line;",
				"overflow-wrap: break-word;"
		});
		expectedRules.put(".main-thread .tweet-stat", new String[] {
				"margin-right: 0.8em;"
		});

		for (Map.Entry<String, String[]> entry : expectedRules.entrySet()) {
			String selector = entry.getKey();
			String body = selectorBodies.get(selector);
			assertNotNull("必須セレクタが定義されていること: " + selector, body);
			for (String declaration : entry.getValue()) {
				assertTrue(selector + " に宣言 '" + declaration + "' が含まれること",
						body.contains(declaration));
			}
		}
	}

	@Test
	public void nitterCssContainsFontFaceAllIconsVerifiedBadgesAndStrictScoping() {
		String css = NitterWebViewSupport.getNitterCss();

		Matcher fontFaceMatcher = FONT_FACE_PATTERN.matcher(css);
		assertTrue("@font-face が定義されていること", fontFaceMatcher.find());
		String fontFace = fontFaceMatcher.group(0);
		assertTrue(fontFace.contains("font-family: \"" + NitterWebViewSupport.FONT_FAMILY + "\";"));
		assertTrue(fontFace.contains("src: url(\"" + NitterWebViewSupport.FONTELLO_WOFF2_URL + "\") format(\"woff2\");"));
		assertTrue(fontFace.contains("font-display: swap;"));
		assertFalse(fontFace.contains("plugins.local"));
		assertFalse(fontFaceMatcher.find());

		assertTrue(css.contains(".main-thread .icon-container { display: inline !important; }"));
		assertTrue(css.contains("[class^=\"icon-\"]"));
		assertTrue(css.contains("[class*=\" icon-\"]"));
		assertTrue(css.contains("display: inline-block !important;"));
		assertTrue(css.contains("font-family: \"" + NitterWebViewSupport.FONT_FAMILY + "\" !important;"));

		Map<String, String> selectorBodies = parseSelectorBodies(css);

		Map<String, String> expectedIcons = new LinkedHashMap<>();
		expectedIcons.put("icon-group", "\\e0c3");
		expectedIcons.put("icon-views", "\\e800");
		expectedIcons.put("icon-heart", "\\e801");
		expectedIcons.put("icon-quote", "\\e802");
		expectedIcons.put("icon-comment", "\\e803");
		expectedIcons.put("icon-play", "\\e805");
		expectedIcons.put("icon-link", "\\e806");
		expectedIcons.put("icon-calendar", "\\e807");
		expectedIcons.put("icon-location", "\\e808");
		expectedIcons.put("icon-picture", "\\e809");
		expectedIcons.put("icon-lock", "\\e80a");
		expectedIcons.put("icon-down", "\\e80b");
		expectedIcons.put("icon-retweet", "\\e80c");
		expectedIcons.put("icon-search", "\\e80d");
		expectedIcons.put("icon-pin", "\\e80e");
		expectedIcons.put("icon-cog", "\\e80f");
		expectedIcons.put("icon-rss", "\\e810");
		expectedIcons.put("icon-ok", "\\e811");
		expectedIcons.put("icon-attention-circled", "\\e812");
		expectedIcons.put("icon-attention", "\\e812");
		expectedIcons.put("icon-download-alt", "\\e813");
		expectedIcons.put("icon-circle", "\\f111");
		expectedIcons.put("icon-info", "\\f128");
		expectedIcons.put("icon-bird", "\\f309");

		assertEquals(24, expectedIcons.size());
		for (Map.Entry<String, String> entry : expectedIcons.entrySet()) {
			String selector = ".main-thread .icon-container > ." + entry.getKey() + "::before";
			String body = selectorBodies.get(selector);
			assertNotNull("アイコンセレクタが定義されていること: " + selector, body);
			assertTrue(selector + " のコードポイントが " + entry.getValue() + " であること",
					body.contains("content: \"" + entry.getValue() + "\";"));
		}

		// SVG 認証バッジおよび旧 fontello 形式認証バッジ互換ルールの検証
		assertNotNull(selectorBodies.get(".main-thread div.verified-icon .verified-badge :empty"));
		assertTrue(selectorBodies.get(".main-thread div.verified-icon .verified-badge :empty")
				.contains("display: initial !important;"));
		assertTrue(selectorBodies.get(".main-thread div.verified-icon .verified-icon-circle")
				.contains("position: absolute;"));
		assertTrue(selectorBodies.get(".main-thread div.verified-icon .verified-icon-check")
				.contains("color: #ffffff;"));
		assertTrue(selectorBodies.get(".main-thread div.verified-icon.blue .verified-icon-circle")
				.contains("color: #1d9bf0;"));
		assertTrue(selectorBodies.get(".main-thread div.verified-icon.business .verified-icon-circle")
				.contains("color: #e2b719;"));
		assertTrue(selectorBodies.get(".main-thread div.verified-icon.government .verified-icon-circle")
				.contains("color: #829aab;"));

		// @font-face 以外の全セレクタが .main-thread 配下にスコープされ、div.verified-icon に限定されていること
		for (String selector : selectorBodies.keySet()) {
			assertTrue("すべてのセレクタが .main-thread 配下にスコープされていること: " + selector,
					selector.startsWith(".main-thread "));
			assertFalse("div.verified-icon に限定されていないセレクタ: " + selector,
					UNSCOPED_VERIFIED_ICON_PATTERN.matcher(selector).find());
		}
	}

	@Test
	public void resolveAssetPathAllowsOnlyExactWhitelistedFontUrl() {
		assertEquals("nitter/nitter-fontello.woff2",
				NitterWebViewSupport.resolveAssetPath(NitterWebViewSupport.FONTELLO_WOFF2_URL));

		assertNull(NitterWebViewSupport.resolveAssetPath(NitterWebViewSupport.FONTELLO_WOFF2_URL + "?v=7"));
		assertNull(NitterWebViewSupport.resolveAssetPath(NitterWebViewSupport.FONTELLO_WOFF2_URL + "#hash"));
		assertNull(NitterWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/nitter/../mermaid/mermaid.min.js"));
		assertNull(NitterWebViewSupport.resolveAssetPath(
				"https://evil.example/assets/nitter/nitter-fontello.woff2"));
		assertNull(NitterWebViewSupport.resolveAssetPath(
				"https://appassets.androidplatform.net/assets/nitter/other.woff2"));
		assertNull(NitterWebViewSupport.resolveAssetPath(""));
		assertNull(NitterWebViewSupport.resolveAssetPath(null));
	}

	@Test
	public void interceptRequestAndHeadersServeBundledFontSafely() throws IOException {
		assertEquals("font/woff2", NitterWebViewSupport.FONT_MIME_TYPE);
		Map<String, String> headers = NitterWebViewSupport.buildFontResponseHeaders();
		assertEquals("*", headers.get("Access-Control-Allow-Origin"));
		assertTrue(headers.get("Cache-Control").contains("immutable"));

		Context context = mock(Context.class);
		AssetManager assetManager = mock(AssetManager.class);
		when(context.getAssets()).thenReturn(assetManager);
		when(assetManager.open("nitter/nitter-fontello.woff2"))
				.thenReturn(new ByteArrayInputStream(new byte[] {'w', 'O', 'F', '2'}));

		WebResourceResponse response = NitterWebViewSupport.interceptRequest(
				context, "GET", NitterWebViewSupport.FONTELLO_WOFF2_URL);
		assertNotNull(response);
		verify(assetManager, times(1)).open("nitter/nitter-fontello.woff2");

		Context rejectedContext = mock(Context.class);
		AssetManager rejectedAssets = mock(AssetManager.class);
		when(rejectedContext.getAssets()).thenReturn(rejectedAssets);
		assertNull(NitterWebViewSupport.interceptRequest(
				rejectedContext, "POST", NitterWebViewSupport.FONTELLO_WOFF2_URL));
		assertNull(NitterWebViewSupport.interceptRequest(
				rejectedContext, "GET", NitterWebViewSupport.FONTELLO_WOFF2_URL + "?v=7"));
		assertNull(NitterWebViewSupport.interceptRequest(
				rejectedContext, "GET", "https://evil.example/assets/nitter/nitter-fontello.woff2"));
		assertNull(NitterWebViewSupport.interceptRequest(null, (WebResourceRequest) null));
		assertNull(NitterWebViewSupport.interceptRequest(rejectedContext, (WebResourceRequest) null));
		assertNull(NitterWebViewSupport.interceptRequest(rejectedContext, null, NitterWebViewSupport.FONTELLO_WOFF2_URL));
		assertNull(NitterWebViewSupport.interceptRequest(rejectedContext, "GET", null));
		verifyNoInteractions(rejectedAssets);

		Context failingContext = mock(Context.class);
		AssetManager failingAssets = mock(AssetManager.class);
		when(failingContext.getAssets()).thenReturn(failingAssets);
		when(failingAssets.open("nitter/nitter-fontello.woff2")).thenThrow(new IOException("missing"));
		assertNull(NitterWebViewSupport.interceptRequest(
				failingContext, "GET", NitterWebViewSupport.FONTELLO_WOFF2_URL));
	}

	@Test
	public void bundledWoff2AssetFileExistsAndHasValidHeader() throws IOException {
		File fontFile = new File("src/main/assets/nitter/nitter-fontello.woff2");
		if (!fontFile.exists()) {
			fontFile = new File("org.fox.ttrss/src/main/assets/nitter/nitter-fontello.woff2");
		}
		assertTrue("同梱フォントファイルが存在すること: " + fontFile.getPath(), fontFile.isFile());

		byte[] bytes = Files.readAllBytes(fontFile.toPath());
		assertTrue("フォントファイルサイズが 1024 バイト以上であること", bytes.length >= 1024);
		assertEquals("wOF2", new String(bytes, 0, 4, StandardCharsets.US_ASCII));
	}

	@Test
	public void strictCspDoesNotBlockBundledNitterFont() {
		String csp = MermaidWebViewSupport.buildCspMetaTag(false);
		assertTrue(csp.contains("script-src https://" + NitterWebViewSupport.ASSET_HOST + ";"));

		boolean hasDefaultSrc = csp.contains("default-src");
		boolean hasFontSrc = csp.contains("font-src");
		if (hasFontSrc) {
			assertTrue("font-src が指定されている場合は仮想ホストを許可すること",
					csp.contains("https://" + NitterWebViewSupport.ASSET_HOST));
		} else {
			assertFalse("font-src 未指定時は default-src による暗黙ブロックがないこと", hasDefaultSrc);
		}
	}

	private static Map<String, String> parseSelectorBodies(String css) {
		String withoutFontFace = FONT_FACE_PATTERN.matcher(css).replaceAll("");
		Map<String, String> selectorBodies = new HashMap<>();
		Matcher matcher = CSS_BLOCK_PATTERN.matcher(withoutFontFace);
		while (matcher.find()) {
			String body = matcher.group(2);
			String[] selectors = matcher.group(1).split(",");
			for (String rawSelector : selectors) {
				String selector = rawSelector.trim();
				if (selector.isEmpty()) {
					continue;
				}
				String previous = selectorBodies.get(selector);
				selectorBodies.put(selector, previous == null ? body : previous + " " + body);
			}
		}
		return selectorBodies;
	}
}
