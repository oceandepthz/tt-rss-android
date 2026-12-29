package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.SiteSpecificCssWebViewSupport;
import org.fox.ttrss.util.SiteSpecificCssWebViewSupport.Detection;
import org.fox.ttrss.util.SiteSpecificCssWebViewSupport.Site;
import org.junit.Test;

import java.util.Collections;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SiteSpecificCssWebViewSupport の単体テスト。
 */
public class SiteSpecificCssWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");

	private static final Set<String> BARE_GENERIC_SELECTORS = Set.of(
			"h1", "h2", "h3", "h4", "h5", "h6", "p", "div", "span", "a",
			"img", "iframe", "ul", "ol", "li", "dt", "dd", "figure", "figcaption",
			"blockquote", "article", "section", "*",
			".article", ".article_body", ".body", ".caption", ".inner", ".column",
			".tweet", ".breadcrumb", ".comment-body", ".entry-comment-contents",
			".size-full", ".data_body", ".twitter-tweet",
			"#articleBody", "#content", "#author"
	);

	@Test
	public void nullEmptyAndPlainArticleReturnEmptyDetectionAndNoCss() {
		Detection nullDetection = SiteSpecificCssWebViewSupport.detect(null);
		assertFalse(nullDetection.hasAny());
		assertTrue(nullDetection.getSites().isEmpty());
		assertFalse(nullDetection.has(null));
		assertFalse(nullDetection.has(Site.NOTE_EMBED));
		assertEquals("", SiteSpecificCssWebViewSupport.buildCss(null, false));
		assertEquals("", SiteSpecificCssWebViewSupport.buildCss(nullDetection, false));
		assertEquals("", SiteSpecificCssWebViewSupport.buildCss(nullDetection, true));

		Detection emptyDetection = SiteSpecificCssWebViewSupport.detect("");
		assertFalse(emptyDetection.hasAny());
		assertEquals("", SiteSpecificCssWebViewSupport.buildCss(emptyDetection, false));

		String plainHtml = "<article class=\"entry\"><h2>通常見出し</h2><p>通常の記事本文です。</p></article>";
		Detection plainDetection = SiteSpecificCssWebViewSupport.detect(plainHtml);
		assertFalse(plainDetection.hasAny());
		assertEquals("", SiteSpecificCssWebViewSupport.buildCss(plainDetection, false));
		assertEquals("", SiteSpecificCssWebViewSupport.buildCss(plainDetection, true));
	}

	@Test
	public void genericMarkupAndPlainTextDoNotTriggerFalsePositives() {
		String[] nonMatchingSamples = {
				// 本文テキストにクラス名や ID 名が含まれるだけの記事
				"<p>note-embed highLightSearchTarget info_status_box list_box swiper-main sanchor "
						+ "refererlist nipc.jp/ artPhotoThumb entry-profile-icon-wrapper author_head "
						+ "image-wrap hdg-03 data_body articleHeader_info photo_table</p>",
				// iframe 以外の note-embed
				"<div class=\"note-embed\">リンクテキスト</div>",
				// Yahoo! 以外の汎用 .article_body
				"<div class=\"article_body\"><div><p>汎用記事本文</p></div></div>",
				// .tweet / .icon_30 を含まない .list_box 単体
				"<div class=\"list_box\"><p>汎用リスト</p></div>",
				// .swiper-wrapper > .swiper-slide を含まない .swiper-main 単体
				"<div class=\"swiper-main\"><img src=\"https://example.com/a.jpg\"></div>",
				// はてな匿名ダイアリー条件を満たさない汎用マークアップ
				"<h2><span>2026-12-29</span></h2>"
						+ "<div class=\"body\"><div class=\"section\"><h3><a><span>見出し</span></a></h3></div></div>"
						+ "<div class=\"refererlist\"><ul><li>参照</li></ul></div>",
				// 他ドメインの blank.gif および nipc.jp/ の通常 JPEG
				"<dl><dt><a href=\"https://example.com\"><img src=\"https://example.com/blank.gif\"></a></dt></dl>"
						+ "<dl><dt><a href=\"https://www.nikkansports.com\"><img src=\"https://cache2.nipc.jp/photo/sample.jpg\"></a></dt></dl>",
				// .entry-profile-icon-wrapper のない汎用 #articleBody img.size-full
				"<div id=\"articleBody\"><img class=\"size-full\" src=\"https://example.com/a.jpg\"></div>",
				// #author_head のない汎用 #content / #author
				"<div id=\"content\"><h2>見出し</h2></div><div id=\"author\"><div class=\"author_title\">著者</div></div>",
				// 直下 .inner のない汎用 .image-wrap
				"<div class=\"image-wrap\"><img src=\"https://example.com/a.jpg\"></div>",
				// .articleHeader_info のない汎用 .article
				"<article class=\"article\"><p>本文</p></article>",
				// ID ではなくクラスの data_body
				"<div class=\"data_body\"><p>別サイト本文</p></div>",
				// 別 Issue 管理の Twitter 埋め込み（#73）とはてブ個別ページ（#71）
				"<blockquote class=\"twitter-tweet\"><p>ツイート</p></blockquote>"
						+ "<ul class=\"breadcrumb\"><li><img class=\"breadcrumb-home\" src=\"https://b.hatena.ne.jp/home.svg\"></li></ul>"
						+ "<div class=\"entry-comment-contents\"><p>ブコメ</p></div>"
		};

		for (String html : nonMatchingSamples) {
			Detection detection = SiteSpecificCssWebViewSupport.detect(html);
			assertFalse("誤検出しないこと: " + html, detection.hasAny());
			assertEquals("非検出時は CSS を注入しないこと", "",
					SiteSpecificCssWebViewSupport.buildCss(detection, false));
		}
	}

	@Test
	public void majorSitesAreDetectedIndividuallyWithScopedCss() {
		// note.com 系
		String noteHtml = "<iframe class=\"note-embed\" src=\"https://note.com/embed/notes/n809f2d11bd02\" "
				+ "style=\"border: 0; display: block; visibility: hidden;\"></iframe>";
		Detection noteDetection = SiteSpecificCssWebViewSupport.detect(noteHtml);
		assertEquals(Collections.singleton(Site.NOTE_EMBED), noteDetection.getSites());
		String noteCss = SiteSpecificCssWebViewSupport.buildCss(noteDetection, false);
		assertTrue(noteCss.contains(".note-embed:is(iframe)"));
		assertTrue(noteCss.contains("visibility: visible !important;"));
		assertFalse(noteCss.contains("highLightSearchTarget"));

		// Yahoo!ニュース
		String yahooHtml = "<div class=\"article_body highLightSearchTarget\"><div>"
				+ "<p class=\"yjSlinkDirectlink\">1行目\n2行目</p></div></div>";
		Detection yahooDetection = SiteSpecificCssWebViewSupport.detect(yahooHtml);
		assertEquals(Collections.singleton(Site.YAHOO_NEWS), yahooDetection.getSites());
		String yahooCss = SiteSpecificCssWebViewSupport.buildCss(yahooDetection, false);
		assertTrue(yahooCss.contains(".article_body.highLightSearchTarget:not(#fm-s):not(#fm-s) > div > p"));
		assertTrue(yahooCss.contains("white-space: pre-wrap;"));
		assertFalse(yahooCss.contains("note-embed"));

		// Togetter（現行ヘッダ・ツイート本文および旧 .icon_30）
		String togetterHtml = "<div class=\"info_status_box\"><ul class=\"info_status\">"
				+ "<li class=\"user_icon_wrap\"><span class=\"user_icon\">"
				+ "<img class=\"icon_30\" src=\"https://example.com/icon.png\"></span></li></ul></div>"
				+ "<div class=\"list_box\"><p class=\"tweet\">改行\nあり</p></div>";
		Detection togetterDetection = SiteSpecificCssWebViewSupport.detect(togetterHtml);
		assertEquals(Collections.singleton(Site.TOGETTER), togetterDetection.getSites());
		String togetterCss = SiteSpecificCssWebViewSupport.buildCss(togetterDetection, false);
		assertTrue(togetterCss.contains(".info_status_box:not(#fm-s):not(#fm-s)"));
		assertTrue(togetterCss.contains("flex-wrap: wrap;"));
		assertTrue(togetterCss.contains(".info_status_box:not(#fm-s):not(#fm-s) .icon_30"));
		assertTrue(togetterCss.contains(".list_box:not(#fm-s):not(#fm-s) .icon_30"));
		assertTrue(togetterCss.contains("width: 30px !important;"));
		assertTrue(togetterCss.contains("height: 30px !important;"));
		assertTrue(togetterCss.contains(".list_box:not(#fm-s):not(#fm-s) .tweet { white-space: pre-wrap; }"));
		assertFalse(togetterCss.contains("swiper-main"));

		// bestcarweb.jp
		String bestcarHtml = "<div class=\"swiper-main\"><div class=\"swiper-wrapper\">"
				+ "<div class=\"swiper-slide\"><a href=\"#\"><img src=\"https://bestcarweb.jp/1.jpg\"></a></div>"
				+ "</div></div>";
		Detection bestcarDetection = SiteSpecificCssWebViewSupport.detect(bestcarHtml);
		assertEquals(Collections.singleton(Site.BESTCARWEB), bestcarDetection.getSites());
		String bestcarCss = SiteSpecificCssWebViewSupport.buildCss(bestcarDetection, false);
		assertTrue(bestcarCss.contains(".swiper-main:not(#fm-s):not(#fm-s) { max-width: min(100%, 720px); }"));
		assertTrue(bestcarCss.contains(".swiper-main:not(#fm-s):not(#fm-s) .swiper-wrapper"));
		assertTrue(bestcarCss.contains("display: grid;"));
		assertTrue(bestcarCss.contains("minmax(min(100%, 105px), 1fr)"));
		assertFalse(bestcarCss.contains("info_status_box"));
	}

	@Test
	public void individualSitesAreDetectedIndividuallyWithScopedCss() {
		// はてな匿名ダイアリー（各要素個別および組み合わせ）
		String anondDateHtml = "<h2><a href=\"#\"><span class=\"date\">2026-12-29</span></a></h2>";
		assertEquals(Collections.singleton(Site.HATENA_ANOND),
				SiteSpecificCssWebViewSupport.detect(anondDateHtml).getSites());

		String anondSanchorHtml = "<div class=\"body\"><div class=\"section\">"
				+ "<h3><a href=\"#\"><span class=\"sanchor\">■</span></a></h3>"
				+ "<p><a class=\"keyword\" href=\"#\">キーワード</a></p></div></div>";
		assertEquals(Collections.singleton(Site.HATENA_ANOND),
				SiteSpecificCssWebViewSupport.detect(anondSanchorHtml).getSites());

		String anondRefererHtml = "<div class=\"refererlist\"><div class=\"caption\">リンク元</div>"
				+ "<ul><li><div class=\"box-curve\"><p>コメント</p></div></li></ul></div>";
		Detection anondDetection = SiteSpecificCssWebViewSupport.detect(anondRefererHtml);
		assertEquals(Collections.singleton(Site.HATENA_ANOND), anondDetection.getSites());
		String anondCss = SiteSpecificCssWebViewSupport.buildCss(anondDetection, false);
		assertTrue(anondCss.contains("h2:has(> a > span.date):not(#fm-s):not(#fm-s)"));
		assertTrue(anondCss.contains(".body:has(> .section > h3 > a > span.sanchor):not(#fm-s):not(#fm-s)"));
		assertTrue(anondCss.contains(".refererlist:has(> .caption):not(#fm-s):not(#fm-s)"));
		assertTrue(anondCss.contains(".box-curve"));
		assertFalse(anondCss.contains("artPhotoThumb"));

		// 日刊スポーツ（メイン写真・サムネイル）
		String nikkanMainHtml = "<dl id=\"artPhotoMain\"><dt><a href=\"#\">"
				+ "<img src=\"https://cache2.nipc.jp/baseball/news/images/blank.gif\" "
				+ "style=\"background-image:url(https://cache2.nipc.jp/photo.jpg)\"></a></dt></dl>";
		assertEquals(Collections.singleton(Site.NIKKANSPORTS),
				SiteSpecificCssWebViewSupport.detect(nikkanMainHtml).getSites());

		String nikkanThumbHtml = "<ul id=\"artPhotoThumb\"><li><a href=\"#\">"
				+ "<img src=\"https://cache2.nipc.jp/blank.gif\"></a></li></ul>";
		Detection nikkanDetection = SiteSpecificCssWebViewSupport.detect(nikkanThumbHtml);
		assertEquals(Collections.singleton(Site.NIKKANSPORTS), nikkanDetection.getSites());
		String nikkanCss = SiteSpecificCssWebViewSupport.buildCss(nikkanDetection, false);
		assertTrue(nikkanCss.contains("dt:not(#fm-s):not(#fm-s) > a > img[src*=\"nipc.jp/\"][src$=\"/blank.gif\"]"));
		assertTrue(nikkanCss.contains("height: 250px !important;"));
		assertTrue(nikkanCss.contains("width: 300px !important;"));
		assertTrue(nikkanCss.contains("max-width: min(100%, 300px) !important;"));
		assertTrue(nikkanCss.contains("#artPhotoThumb:not(#fm-s):not(#fm-s) li a img"));
		assertTrue(nikkanCss.contains("height: 70px !important;"));
		assertTrue(nikkanCss.contains("width: 70px !important;"));
		assertFalse("旧タイポ heigh: を含まないこと", nikkanCss.contains("heigh:"));

		// 電ファミニコゲーマー
		String denfamiHtml = "<div id=\"articleBody\"><img class=\"size-full\" src=\"https://news.denfaminicogamer.jp/a.jpg\">"
				+ "<figure><figcaption>説明</figcaption></figure></div>"
				+ "<div class=\"entry-profile-icon-wrapper\">"
				+ "<span class=\"entry-profile-icon-prof\">文</span>"
				+ "<div class=\"entry-profile-icon-box\">"
				+ "<div class=\"entry-profile-icon-img\"><img src=\"https://news.denfaminicogamer.jp/icon.jpg\"></div>"
				+ "<div class=\"entry-profile-icon-textbox\">紹介文</div></div></div>";
		Detection denfamiDetection = SiteSpecificCssWebViewSupport.detect(denfamiHtml);
		assertEquals(Collections.singleton(Site.DENFAMINICOGAMER), denfamiDetection.getSites());
		String denfamiCss = SiteSpecificCssWebViewSupport.buildCss(denfamiDetection, false);
		assertTrue(denfamiCss.contains("#articleBody:has(~ .entry-profile-icon-wrapper):not(#fm-s):not(#fm-s) img.size-full"));
		assertTrue(denfamiCss.contains("#articleBody:has(~ .entry-profile-icon-wrapper):not(#fm-s):not(#fm-s) figure figcaption"));
		assertTrue(denfamiCss.contains("font-size: 0.85em;"));
		assertFalse("モバイルで巨大化する 1.2rem を使わないこと", denfamiCss.contains("1.2rem"));
		assertTrue(denfamiCss.contains(".entry-profile-icon-img:not(#fm-s):not(#fm-s) img"));
		assertTrue(denfamiCss.contains("height: 80px !important;"));
		assertTrue(denfamiCss.contains("width: 80px !important;"));

		// 難民支援協会（複雑な世界）
		String refugeeHtml = "<div id=\"author_head\"><img src=\"https://www.refugee.or.jp/a.jpg\"></div>"
				+ "<div id=\"content\"><h2>見出し</h2></div>"
				+ "<div id=\"author\"><div class=\"author_title\">著者</div>"
				+ "<div class=\"img\"><img src=\"https://www.refugee.or.jp/b.jpg\"></div></div>";
		Detection refugeeDetection = SiteSpecificCssWebViewSupport.detect(refugeeHtml);
		assertEquals(Collections.singleton(Site.REFUGEE_FUKUZATSU), refugeeDetection.getSites());
		String refugeeCss = SiteSpecificCssWebViewSupport.buildCss(refugeeDetection, false);
		assertTrue(refugeeCss.contains("#author_head:not(#fm-s):not(#fm-s) img"));
		assertTrue(refugeeCss.contains("height: 50px !important;"));
		assertTrue(refugeeCss.contains("#author_head:not(#fm-s):not(#fm-s) ~ #content h2"));
		assertTrue(refugeeCss.contains("#author_head:not(#fm-s):not(#fm-s) ~ #author .author_title"));
		assertTrue(refugeeCss.contains("#author_head:not(#fm-s):not(#fm-s) ~ #author .img img"));
		assertTrue(refugeeCss.contains("height: 150px !important;"));
		assertTrue(refugeeCss.contains("max-width: min(100%, 150px) !important;"));

		// Impress Watch 群（.image-wrap > .inner および .hdg-03）
		String impressHtml = "<div class=\"image-wrap\"><div class=\"inner\">"
				+ "<div class=\"column\"><span class=\"caption\">写真説明</span></div></div></div>";
		assertEquals(Collections.singleton(Site.IMPRESS_WATCH),
				SiteSpecificCssWebViewSupport.detect(impressHtml).getSites());

		String impressHeadingHtml = "<h2 class=\"hdg-03\"><span>見出し</span></h2>";
		Detection impressDetection = SiteSpecificCssWebViewSupport.detect(impressHeadingHtml);
		assertEquals(Collections.singleton(Site.IMPRESS_WATCH), impressDetection.getSites());
		String impressCss = SiteSpecificCssWebViewSupport.buildCss(impressDetection, false);
		assertTrue(impressCss.contains(".image-wrap:has(> .inner):not(#fm-s):not(#fm-s) > .inner"));
		assertTrue(impressCss.contains(".hdg-03:not(#fm-s):not(#fm-s)"));
		assertTrue(impressCss.contains(".hdg-03:not(#fm-s):not(#fm-s) span"));

		// 9db.jp
		String nineDbHtml = "<div id=\"data_body\"><p>データ本文</p></div>";
		Detection nineDbDetection = SiteSpecificCssWebViewSupport.detect(nineDbHtml);
		assertEquals(Collections.singleton(Site.NINEDB), nineDbDetection.getSites());
		String nineDbCss = SiteSpecificCssWebViewSupport.buildCss(nineDbDetection, false);
		assertTrue(nineDbCss.contains("#data_body:not(#fm-s):not(#fm-s) { width: 100%; max-width: min(100%, 540px); }"));

		// マイナビニュース
		String mynaviHtml = "<div class=\"articleHeader_info\"><span class=\"articleHeader_update\">2026/12/29</span>"
				+ "<span class=\"articleHeader_last\">更新</span></div>"
				+ "<article class=\"article\"><ul class=\"photo_table\">"
				+ "<li><p class=\"photo_table__caption\">キャプション</p></li></ul></article>";
		Detection mynaviDetection = SiteSpecificCssWebViewSupport.detect(mynaviHtml);
		assertEquals(Collections.singleton(Site.MYNAVI_NEWS), mynaviDetection.getSites());
		String mynaviCss = SiteSpecificCssWebViewSupport.buildCss(mynaviDetection, false);
		assertTrue(mynaviCss.contains(".articleHeader_info:not(#fm-s):not(#fm-s) ~ .article"));
		assertTrue(mynaviCss.contains(".photo_table:not(#fm-s):not(#fm-s):not(#fm-s) li"));
		assertTrue(mynaviCss.contains("font-size: 0.85em;"));
		assertTrue(mynaviCss.contains("https://news.mynavi.jp/assets/design_renewal_2020/icon-clock-"));
		assertTrue(mynaviCss.contains("https://news.mynavi.jp/assets/design_renewal_2020/icon-update-"));
		assertFalse("非 HTTPS URL を含まないこと", mynaviCss.contains("http://"));
	}

	@Test
	public void multipleSitesInSingleArticleAreAllDetectedAndCombined() {
		String combinedHtml = "<h2><a href=\"#\"><span class=\"date\">2026-12-29</span></a></h2>"
				+ "<iframe class=\"note-embed\" src=\"https://note.com/embed/notes/n123\"></iframe>";
		Detection detection = SiteSpecificCssWebViewSupport.detect(combinedHtml);
		assertTrue(detection.has(Site.NOTE_EMBED));
		assertTrue(detection.has(Site.HATENA_ANOND));
		assertEquals(2, detection.getSites().size());

		String css = SiteSpecificCssWebViewSupport.buildCss(detection, false);
		assertTrue(css.contains(".note-embed:is(iframe)"));
		assertTrue(css.contains("h2:has(> a > span.date):not(#fm-s):not(#fm-s)"));
	}

	@Test
	public void darkModeSwitchesColorsAndAvoidsLightOnlyBackgrounds() {
		String fullHtml = "<h2><a href=\"#\"><span class=\"date\">2026-12-29</span></a></h2>"
				+ "<div class=\"body\"><div class=\"section\"><h3><a href=\"#\"><span class=\"sanchor\">■</span></a></h3>"
				+ "<a class=\"keyword\" href=\"#\">語</a></div></div>"
				+ "<div class=\"refererlist\"><div class=\"caption\">元</div><div class=\"box-curve\"><p>文</p></div></div>"
				+ "<dl><dt><a href=\"#\"><img src=\"https://cache2.nipc.jp/blank.gif\"></a></dt></dl>"
				+ "<ul id=\"artPhotoThumb\"><li><a href=\"#\"><img src=\"https://cache2.nipc.jp/blank.gif\"></a></li></ul>"
				+ "<div class=\"entry-profile-icon-wrapper\"></div>"
				+ "<div id=\"author_head\"><img src=\"https://www.refugee.or.jp/a.jpg\"></div>"
				+ "<div class=\"image-wrap\"><div class=\"inner\"></div></div>"
				+ "<h2 class=\"hdg-03\"><span>見出し</span></h2>"
				+ "<div class=\"articleHeader_info\"><span class=\"articleHeader_update\">更新</span></div>";
		Detection detection = SiteSpecificCssWebViewSupport.detect(fullHtml);
		assertEquals(6, detection.getSites().size());

		String lightCss = SiteSpecificCssWebViewSupport.buildCss(detection, false);
		assertTrue(lightCss.contains("#edf1fd"));
		assertTrue(lightCss.contains("color: #000000;"));
		assertTrue(lightCss.contains("background: #ffffff"));
		assertTrue(lightCss.contains("#f0f0f0"));
		assertTrue(lightCss.contains("#dbe1e6"));
		assertTrue(lightCss.contains("#e0e0e0"));
		assertTrue(lightCss.contains("#efefef"));
		assertTrue(lightCss.contains("#46aa28"));
		assertTrue(lightCss.contains("#1ea0fa"));
		assertTrue(lightCss.contains("#3366ff"));
		assertFalse("ライトモードではアイコン反転しないこと", lightCss.contains("filter: invert(0.85)"));

		String darkCss = SiteSpecificCssWebViewSupport.buildCss(detection, true);
		assertFalse("ダークモードにライト専用 #edf1fd を含まないこと", darkCss.contains("#edf1fd"));
		assertFalse("ダークモードに黒文字 #000000 を含まないこと", darkCss.contains("color: #000000;"));
		assertFalse("ダークモードに白背景 .box-curve を含まないこと", darkCss.contains("background: #ffffff"));
		assertFalse("ダークモードにライト専用 #f0f0f0 を含まないこと", darkCss.contains("#f0f0f0"));
		assertFalse("ダークモードにライト専用 #dbe1e6 を含まないこと", darkCss.contains("#dbe1e6"));
		assertFalse("ダークモードにライト専用 #e0e0e0 を含まないこと", darkCss.contains("#e0e0e0"));
		assertFalse("ダークモードにライト専用 #efefef を含まないこと", darkCss.contains("#efefef"));

		assertTrue(darkCss.contains("rgba(82, 121, 231, 0.14)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.08)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.10)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.12)"));
		assertTrue(darkCss.contains("#68cc4a"));
		assertTrue(darkCss.contains("#52b8ff"));
		assertTrue(darkCss.contains("#60a5fa"));
		assertTrue(darkCss.contains("filter: invert(0.85);"));
	}

	@Test
	public void allCssBlocksHaveStrictScopingAndNoUnsafeMarkup() {
		String allSitesHtml = "<iframe class=\"note-embed\"></iframe>"
				+ "<div class=\"article_body highLightSearchTarget\"><div><p>本文</p></div></div>"
				+ "<div class=\"info_status_box\"></div>"
				+ "<div class=\"swiper-main\"><div class=\"swiper-wrapper\"><div class=\"swiper-slide\"></div></div></div>"
				+ "<h2><a href=\"#\"><span class=\"date\">2026-12-29</span></a></h2>"
				+ "<dl><dt><a href=\"#\"><img src=\"https://cache2.nipc.jp/blank.gif\"></a></dt></dl>"
				+ "<div class=\"entry-profile-icon-wrapper\"></div>"
				+ "<div id=\"author_head\"></div>"
				+ "<div class=\"image-wrap\"><div class=\"inner\"></div></div>"
				+ "<div id=\"data_body\"></div>"
				+ "<div class=\"articleHeader_info\"></div>";
		Detection detection = SiteSpecificCssWebViewSupport.detect(allSitesHtml);
		assertEquals(Site.values().length, detection.getSites().size());

		for (boolean isDarkMode : new boolean[] {false, true}) {
			String css = SiteSpecificCssWebViewSupport.buildCss(detection, isDarkMode);
			assertFalse("style 閉じタグを含まないこと", css.toLowerCase(java.util.Locale.ROOT).contains("</style"));
			assertFalse("非 HTTPS URL を含まないこと", css.contains("http://"));
			assertFalse("旧タイポ heigh: を含まないこと", css.contains("heigh:"));

			Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
			int blockCount = 0;
			while (matcher.find()) {
				blockCount++;
				String[] selectors = matcher.group(1).split(",");
				for (String rawSelector : selectors) {
					String selector = rawSelector.trim();
					assertFalse("裸の汎用要素・汎用クラス単体ではないこと: " + selector,
							BARE_GENERIC_SELECTORS.contains(selector));
					boolean hasStrictGuard = selector.contains(":not(#fm-s):not(#fm-s)")
							|| selector.equals(".note-embed:is(iframe)");
					assertTrue("厳格スコープガードを含むこと: " + selector, hasStrictGuard);
				}
			}
			assertTrue("全 11 サイト分の CSS ブロックが出力されること", blockCount >= 40);
		}
	}
}
