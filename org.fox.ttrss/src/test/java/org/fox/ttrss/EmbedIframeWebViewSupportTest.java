package org.fox.ttrss;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.EmbedIframeWebViewSupport;
import org.junit.Test;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * EmbedIframeWebViewSupport の単体テスト。
 */
public class EmbedIframeWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	@Test
	public void nullEmptyAndPlainArticleReturnFalse() {
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(null));
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(""));
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(
				"<article class=\"entry\"><p>通常の記事本文です。</p></article>"));
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(
				"<iframe src=\"https://example.com/embed\"></iframe>"));
	}

	@Test
	public void plainTextNonIframeAndExcludedElementsAreNotFalsePositive() {
		String textOnly = "<p>data-embed-sizing や --embed-ar および embed-responsive の解説です。</p>";
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(textOnly));

		String divDataAttr = "<div data-embed-sizing=\"fluid\"><p>非 iframe 要素</p></div>";
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(divDataAttr));

		String divStyleVar = "<div style=\"--embed-w: 100%;\"><p>非 iframe 要素</p></div>";
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(divStyleVar));

		String otherClass = "<div class=\"embed-responsive-custom\"><iframe src=\"https://example.com/\"></iframe></div>";
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(otherClass));

		String unknownSizing = "<iframe data-embed-sizing=\"unknown\" src=\"https://example.com/\"></iframe>";
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(unknownSizing));

		String standaloneYahooVideo = "<iframe class=\"fm-yahoo-video\" data-embed-sizing=\"fluid\" "
				+ "style=\"--embed-ar: 16 / 9;\" src=\"https://news.yahoo.co.jp/embed\"></iframe>";
		assertFalse(EmbedIframeWebViewSupport.hasEmbedIframe(standaloneYahooVideo));
	}

	@Test
	public void embedSizingAttributesVarsAndResponsiveWrapperAreDetected() {
		assertTrue(EmbedIframeWebViewSupport.hasEmbedIframe(
				"<iframe data-embed-sizing=\"fluid\" style=\"--embed-ar: 560 / 315;\" "
						+ "src=\"https://www.youtube.com/embed/abc\"></iframe>"));
		assertTrue(EmbedIframeWebViewSupport.hasEmbedIframe(
				"<iframe data-embed-sizing=\"fluid\" src=\"https://www.youtube.com/embed/abc\"></iframe>"));
		assertTrue(EmbedIframeWebViewSupport.hasEmbedIframe(
				"<iframe data-embed-sizing=\"fixed\" style=\"--embed-w: 200px; --embed-ar: 200 / 300;\" "
						+ "src=\"https://example.com/widget\"></iframe>"));
		assertTrue(EmbedIframeWebViewSupport.hasEmbedIframe(
				"<iframe style=\"--embed-w: 100%; --embed-h: 352px;\" "
						+ "src=\"https://open.spotify.com/embed/track/abc\"></iframe>"));
		assertTrue(EmbedIframeWebViewSupport.hasEmbedIframe(
				"<iframe style=\"width: 100%; --embed-h: 400px;\" "
						+ "src=\"https://example.com/embed\"></iframe>"));
		assertTrue(EmbedIframeWebViewSupport.hasEmbedIframe(
				"<div class=\"embed-responsive\"><iframe src=\"https://example.com/embed\"></iframe></div>"));
		// 親に .embed-responsive がある場合はラッパー中和のため true とする
		assertTrue(EmbedIframeWebViewSupport.hasEmbedIframe(
				"<div class=\"embed-responsive\"><iframe class=\"fm-yahoo-video\" "
						+ "src=\"https://example.com/v\"></iframe></div>"));
	}

	@Test
	public void cssContainsWrapperNeutralizationFluidFixedAndYahooExclusion() {
		String css = EmbedIframeWebViewSupport.getEmbedIframeCss();

		// .embed-responsive ラッパー中和ルール
		assertTrue(css.contains(".embed-responsive {"));
		assertTrue(css.contains("overflow: visible !important;"));
		assertTrue(css.contains("padding-bottom: 0 !important;"));
		assertTrue(css.contains("position: static !important;"));
		assertTrue(css.contains("aspect-ratio: auto !important;"));

		// ベースルール（width / height には !important を付けず inline style を尊重する）
		String baseSelector = "iframe[style*=\"--embed-\"]:not(.fm-yahoo-video), "
				+ ".embed-responsive iframe:not(.fm-yahoo-video)";
		String fluidSelector = "iframe[data-embed-sizing=\"fluid\"]:not(.fm-yahoo-video)";
		String fixedSelector = "iframe[data-embed-sizing=\"fixed\"]:not(.fm-yahoo-video)";

		int baseIndex = css.indexOf(baseSelector);
		int fluidIndex = css.indexOf(fluidSelector);
		int fixedIndex = css.indexOf(fixedSelector);

		assertTrue("ベースルールが存在すること", baseIndex >= 0);
		assertTrue("fluid ルールが存在すること", fluidIndex >= 0);
		assertTrue("fixed ルールが存在すること", fixedIndex >= 0);
		assertTrue("fluid ルールがベースルールより後にあること", fluidIndex > baseIndex);
		assertTrue("fixed ルールがベースルールより後にあること", fixedIndex > baseIndex);

		assertTrue(css.contains("width: var(--embed-w, auto);"));
		assertTrue(css.contains("height: var(--embed-h, auto);"));
		assertTrue(css.contains("max-width: 100%;"));
		assertTrue(css.contains("width: 100%;"));
		assertTrue(css.contains("height: auto;"));
		assertTrue(css.contains("aspect-ratio: var(--embed-ar, 16 / 9);"));
		assertTrue(css.contains("aspect-ratio: var(--embed-ar);"));

		assertFalse("width に !important を付けないこと", css.contains("width: var(--embed-w, auto) !important"));
		assertFalse("height に !important を付けないこと", css.contains("height: var(--embed-h, auto) !important"));
		assertFalse("width: 100% に !important を付けないこと", css.contains("width: 100% !important"));
		assertFalse("height: auto に !important を付けないこと", css.contains("height: auto !important"));

		assertFalse("詳細度を上げる div.embed-responsive を含まないこと", css.contains("div.embed-responsive"));

		// すべての iframe セレクタが Yahoo!ニュース動画を除外していることを検証する
		Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
		int blockCount = 0;
		while (matcher.find()) {
			blockCount++;
			String[] selectors = matcher.group(1).split(",");
			for (String rawSelector : selectors) {
				String selector = rawSelector.trim();
				if (selector.contains("iframe")) {
					assertTrue("iframe セレクタが :not(.fm-yahoo-video) を含むこと: " + selector,
							selector.contains(":not(.fm-yahoo-video)"));
				}
			}
		}
		assertTrue("CSS ブロック数が 4 であること: " + blockCount, blockCount == 4);
	}
}
