package org.fox.ttrss;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.fox.ttrss.util.ZennArticleWebViewSupport;
import org.fox.ttrss.util.ZennArticleWebViewSupport.Detection;
import org.junit.Test;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ZennArticleWebViewSupport の単体テスト。
 */
public class ZennArticleWebViewSupportTest {

	private static final Pattern CSS_BLOCK_PATTERN = Pattern.compile("([^{}]+)\\{([^}]*)\\}");
	private static final Pattern NESTED_HAS_PATTERN = Pattern.compile(":has\\([^)]*:has\\(");

	private static final String PUB_PREFIX =
			"[class*=\"_container\"]:has(> * > [class*=\"_inner\"] > a[class*=\"_link\"] > span[class*=\"_displayName\"]):has(> * > [class*=\"_inner\"] > span[class*=\"_label\"]):not(#fm-s):not(#fm-s)";
	private static final String AUTHOR_PREFIX =
			"[class*=\"_sidebarCard\"]:has(> [class*=\"_container\"] > [class*=\"_author\"] > a[class*=\"_name\"]):not(#fm-s):not(#fm-s)";

	private static final List<String> ALLOWED_SELECTOR_PREFIXES = List.of(
			"[class*=\"_topics\"]:has(> a[class$=\"_item\"]):not(#fm-s):not(#fm-s)",
			"[class*=\"_topics\"]:has(> a[class$=\"_topicLink\"]):not(#fm-s):not(#fm-s)",
			"[class*=\"_topics\"]:not(#fm-s):not(#fm-s) > a[class$=\"_item\"]",
			"[class*=\"_topics\"]:not(#fm-s):not(#fm-s) > a[class$=\"_topicLink\"]",
			PUB_PREFIX,
			AUTHOR_PREFIX
	);

	private static final List<String> UNDEFINED_ZENN_VARS = List.of(
			"--c-bg-base",
			"--c-bg-base-inner",
			"--c-neutral-border",
			"--c-neutral-border-lighter",
			"--c-text-body",
			"--c-text-low-priority",
			"--c-text-lower-priority",
			"--rounded-xs",
			"--rounded-full",
			"--rounded-publication"
	);

	private static final String SAMPLE_TOPICS_HTML =
			"<div class=\"VeVOXq_topics\">"
					+ "<a class=\"VeVOXq_item\" href=\"https://zenn.dev/topics/android\">"
					+ "<div class=\"VeVOXq_image\"><img class=\"VeVOXq_img\" src=\"https://storage.googleapis.com/zenn-user-upload/topics/android.png\" alt=\"Android\"></div>"
					+ "<div class=\"VeVOXq_name\">Android</div></a>"
					+ "<a class=\"VeVOXq_topicLink\" href=\"https://zenn.dev/tech-or-idea\">"
					+ "<div class=\"VeVOXq_topicImage\"><img class=\"VeVOXq_topicImg\" src=\"https://static.zenn.studio/images/drawing/tech-icon.svg\" alt=\"tech\"></div>"
					+ "<div class=\"VeVOXq_topicName\">tech</div></a>"
					+ "</div>";

	private static final String SAMPLE_PUBLICATION_HTML =
			"<div class=\"f-yXTW_container\">"
					+ "<div class=\"f-yXTW_common\">"
					+ "<div class=\"f-yXTW_inner\">"
					+ "<a class=\"f-yXTW_link\" href=\"https://zenn.dev/p/example\">"
					+ "<span class=\"f-yXTW_avatar\"><img src=\"https://example.com/pub.png\" alt=\"\"></span>"
					+ "<span class=\"f-yXTW_displayName\">Example Publication</span>"
					+ "</a>"
					+ "<span class=\"f-yXTW_label\"><a href=\"https://zenn.dev/faq/what-is-publication\">Publicationへの投稿</a></span>"
					+ "</div></div></div>";

	private static final String SAMPLE_AUTHOR_HTML =
			"<div class=\"XYSFnq_user XYSFnq_sidebarCard\">"
					+ "<div class=\"U24Xfa_container\">"
					+ "<a href=\"https://zenn.dev/author\"><img src=\"https://example.com/author.png\" alt=\"author\"></a>"
					+ "<div class=\"U24Xfa_author\">"
					+ "<a class=\"U24Xfa_name\" href=\"https://zenn.dev/author\">Author Name</a>"
					+ "<div class=\"U24Xfa_actions\">"
					+ "<a class=\"_5HfsSq_link\" href=\"https://github.com/author\"><svg viewBox=\"0 0 27 27\" aria-label=\"GitHub\"><path d=\"M0 0\"></path></svg></a>"
					+ "<a class=\"atS_0q_link\" href=\"https://x.com/author\"><svg width=\"27\" height=\"28\" viewBox=\"0 0 27 28\" aria-label=\"X(Twitter)\"><path d=\"M0 0\"></path></svg></a>"
					+ "<a class=\"_web_link\" href=\"https://example.com\"><svg viewBox=\"0 0 27 27\" aria-label=\"リンク\"><path d=\"M0 0\"></path></svg></a>"
					+ "</div></div></div>"
					+ "<p class=\"U24Xfa_description\">著者紹介文</p>"
					+ "<div class=\"XYSFnq_badgeAbout\"><a href=\"#\">バッジについて<svg viewBox=\"0 0 24 24\"><path d=\"M0 0\"></path></svg></a></div>"
					+ "</div>";

	@Test
	public void nullEmptyAndPlainArticleReturnEmptyDetectionAndNoCss() {
		Detection nullDetection = ZennArticleWebViewSupport.detect(null);
		assertFalse(nullDetection.hasAny());
		assertFalse(nullDetection.hasTopics());
		assertFalse(nullDetection.hasPublicationHeader());
		assertFalse(nullDetection.hasAuthorCard());
		assertEquals("", ZennArticleWebViewSupport.buildCss(null, false));
		assertEquals("", ZennArticleWebViewSupport.buildCss(null, true));
		assertEquals("", ZennArticleWebViewSupport.buildCss(nullDetection, false));
		assertEquals("", ZennArticleWebViewSupport.buildCss(nullDetection, true));

		Detection emptyDetection = ZennArticleWebViewSupport.detect("");
		assertFalse(emptyDetection.hasAny());
		assertEquals("", ZennArticleWebViewSupport.buildCss(emptyDetection, false));

		String plainHtml = "<article class=\"entry\"><h2>通常見出し</h2><p>通常の記事本文です。</p></article>";
		Detection plainDetection = ZennArticleWebViewSupport.detect(plainHtml);
		assertFalse(plainDetection.hasAny());
		assertEquals("", ZennArticleWebViewSupport.buildCss(plainDetection, false));
		assertEquals("", ZennArticleWebViewSupport.buildCss(plainDetection, true));
	}

	@Test
	public void genericMarkupAndPlainTextDoNotTriggerFalsePositives() {
		String[] nonMatchingSamples = {
				// 本文テキストにクラス名断片が含まれるだけの記事
				"<p>_topics _item _topicLink _container _inner _link _displayName _label _sidebarCard _author _name</p>",
				// 直下 a[class$="_item"] / a[class$="_topicLink"] を持たない汎用 _topics
				"<div class=\"site_topics\"><span class=\"site_item\">タグ</span><div><a class=\"site_item\" href=\"#\">孫リンク</a></div></div>",
				// 末尾が _item や _topicLink でないリンク
				"<div class=\"VeVOXq_topics\"><a class=\"VeVOXq_itemWrapper\" href=\"#\">タグ</a></div>",
				// Zenn 言語切替コンテナ（_displayName / _label 欠落）
				"<div class=\"WyFZrG_container\"><div class=\"WyFZrG_common\"><div class=\"WyFZrG_inner\"><a class=\"WyFZrG_link\" href=\"#\">日本語</a></div></div></div>",
				// _displayName のみで _label が欠落した _container
				"<div class=\"f-yXTW_container\"><div><div class=\"f-yXTW_inner\"><a class=\"f-yXTW_link\" href=\"#\"><span class=\"f-yXTW_displayName\">Pub</span></a></div></div></div>",
				// _displayName と _label が別々の _container に分散した HTML
				"<div class=\"f-yXTW_container\"><div><div class=\"f-yXTW_inner\"><a class=\"f-yXTW_link\" href=\"#\"><span class=\"f-yXTW_displayName\">Pub</span></a></div></div></div>"
						+ "<div class=\"f-yXTW_container\"><div><div class=\"f-yXTW_inner\"><span class=\"f-yXTW_label\"><a href=\"#\">Label</a></span></div></div></div>",
				// 構造条件（> _container > _author > a._name）を満たさない汎用 _sidebarCard
				"<div class=\"other_sidebarCard\"><div class=\"other_inner\"><div class=\"other_author\"><a class=\"other_name\" href=\"#\">Author</a></div></div></div>",
				// 著者名が <a> ではなく <span> の _sidebarCard
				"<div class=\"XYSFnq_sidebarCard\"><div class=\"U24Xfa_container\"><div class=\"U24Xfa_author\"><span class=\"U24Xfa_name\">Author</span></div></div></div>"
		};

		for (String sample : nonMatchingSamples) {
			Detection detection = ZennArticleWebViewSupport.detect(sample);
			assertFalse("誤検出が発生しました: " + sample, detection.hasAny());
			assertEquals("", ZennArticleWebViewSupport.buildCss(detection, false));
		}
	}

	@Test
	public void topicsDetectedForCurrentAndLegacyCssModuleHashes() {
		String itemOnlyHtml = "<div class=\"VeVOXq_topics\">"
				+ "<a class=\"VeVOXq_item\" href=\"https://zenn.dev/topics/java\">"
				+ "<div class=\"VeVOXq_image\"><img class=\"VeVOXq_img\" src=\"https://example.com/java.png\"></div>"
				+ "<div class=\"VeVOXq_name\">Java</div></a></div>";
		String typeOnlyHtml = "<div class=\"VeVOXq_topics\">"
				+ "<a class=\"VeVOXq_topicLink\" href=\"https://zenn.dev/tech-or-idea\">"
				+ "<div class=\"VeVOXq_topicImage\"><img class=\"VeVOXq_topicImg\" src=\"https://static.zenn.studio/images/drawing/idea-icon.svg\"></div>"
				+ "<div class=\"VeVOXq_topicName\">idea</div></a></div>";
		String legacyTopicsHtml = "<div class=\"View-module-scss-module__abcd12__topics\">"
				+ "<a class=\"View-module-scss-module__abcd12__item\" href=\"#\">"
				+ "<div class=\"View-module-scss-module__abcd12__image\"><img class=\"View-module-scss-module__abcd12__img\" src=\"https://example.com/t.png\"></div>"
				+ "<div class=\"View-module-scss-module__abcd12__name\">Topic</div></a>"
				+ "<a class=\"View-module-scss-module__abcd12__topicLink\" href=\"#\">"
				+ "<div class=\"View-module-scss-module__abcd12__topicImage\"><img class=\"View-module-scss-module__abcd12__topicImg\" src=\"https://static.zenn.studio/images/drawing/tech-icon.svg\"></div>"
				+ "<div class=\"View-module-scss-module__abcd12__topicName\">tech</div></a></div>";

		for (String html : new String[]{SAMPLE_TOPICS_HTML, itemOnlyHtml, typeOnlyHtml, legacyTopicsHtml}) {
			Detection detection = ZennArticleWebViewSupport.detect(html);
			assertTrue(detection.hasAny());
			assertTrue(detection.hasTopics());
			assertFalse(detection.hasPublicationHeader());
			assertFalse(detection.hasAuthorCard());

			String css = ZennArticleWebViewSupport.buildCss(detection, false);
			assertTrue(css.contains("display: flex;"));
			assertTrue(css.contains("img[class$=\"_img\"]"));
			assertTrue(css.contains("img[class$=\"_topicImg\"]"));
			assertTrue(css.contains("width: 26px !important;"));
			assertTrue(css.contains("height: 26px !important;"));
			assertTrue(css.contains("object-fit: contain !important;"));
			assertTrue(css.contains("text-transform: capitalize;"));
			assertFalse(css.contains("_displayName"));
			assertFalse(css.contains("_sidebarCard"));
		}
	}

	@Test
	public void publicationHeaderDetectedForCurrentAndLegacyHashes() {
		String legacyPublicationHtml = "<div class=\"PublicationHeader-module-scss-module__xyz__container extra\">"
				+ "<div class=\"PublicationHeader-module-scss-module__xyz__common\">"
				+ "<div class=\"PublicationHeader-module-scss-module__xyz__inner\">"
				+ "<a class=\"PublicationHeader-module-scss-module__xyz__link\" href=\"#\">"
				+ "<span class=\"PublicationHeader-module-scss-module__xyz__avatar\"><img src=\"https://example.com/p.png\"></span>"
				+ "<span class=\"PublicationHeader-module-scss-module__xyz__displayName\">Legacy Pub</span></a>"
				+ "<span class=\"PublicationHeader-module-scss-module__xyz__label\"><a href=\"#\">Publication</a></span>"
				+ "</div></div></div>";

		for (String html : new String[]{SAMPLE_PUBLICATION_HTML, legacyPublicationHtml}) {
			Detection detection = ZennArticleWebViewSupport.detect(html);
			assertTrue(detection.hasAny());
			assertFalse(detection.hasTopics());
			assertTrue(detection.hasPublicationHeader());
			assertFalse(detection.hasAuthorCard());

			String css = ZennArticleWebViewSupport.buildCss(detection, false);
			assertTrue(css.contains(PUB_PREFIX));
			assertTrue(css.contains("display: flex;"));
			assertTrue(css.contains("width: 45px !important;"));
			assertTrue(css.contains("height: 45px !important;"));
			assertTrue(css.contains("border-radius: 25%;"));
			assertTrue(css.contains("object-fit: cover !important;"));
			assertFalse(css.contains("_topics"));
			assertFalse(css.contains("_sidebarCard"));
		}
	}

	@Test
	public void authorCardDetectedForCurrentAndLegacyHashes() {
		String authorWithoutGitHubHtml = "<div class=\"XYSFnq_user XYSFnq_sidebarCard\">"
				+ "<div class=\"U24Xfa_container\">"
				+ "<a href=\"#\"><img src=\"https://example.com/a.png\"></a>"
				+ "<div class=\"U24Xfa_author\">"
				+ "<a class=\"U24Xfa_name\" href=\"#\">Author X Only</a>"
				+ "<div class=\"U24Xfa_actions\"><a href=\"https://x.com/author\"><svg viewBox=\"0 0 27 28\" aria-label=\"X(Twitter)\"><path d=\"M0 0\"></path></svg></a></div>"
				+ "</div></div></div>";
		String legacyAuthorHtml = "<div class=\"AuthorCard-module-scss-module__xyz__sidebarCard\">"
				+ "<div class=\"AuthorCard-module-scss-module__xyz__container\">"
				+ "<a href=\"#\"><img src=\"https://example.com/a.png\"></a>"
				+ "<div class=\"AuthorCard-module-scss-module__xyz__author\">"
				+ "<a class=\"AuthorCard-module-scss-module__xyz__name\" href=\"#\">Legacy Author</a>"
				+ "</div></div></div>";

		for (String html : new String[]{SAMPLE_AUTHOR_HTML, authorWithoutGitHubHtml, legacyAuthorHtml}) {
			Detection detection = ZennArticleWebViewSupport.detect(html);
			assertTrue(detection.hasAny());
			assertFalse(detection.hasTopics());
			assertFalse(detection.hasPublicationHeader());
			assertTrue(detection.hasAuthorCard());

			String css = ZennArticleWebViewSupport.buildCss(detection, false);
			assertTrue(css.contains(AUTHOR_PREFIX));
			assertTrue(css.contains("display: flex;"));
			assertTrue(css.contains("width: 60px !important;"));
			assertTrue(css.contains("height: 60px !important;"));
			assertTrue(css.contains("width: 23px !important;"));
			assertTrue(css.contains("svg[aria-label=\"X(Twitter)\"]"));
			assertTrue(css.contains("width: 18px !important;"));
			assertTrue(css.contains("[class*=\"_badgeAbout\"] svg"));
			assertTrue(css.contains("width: 14px !important;"));
			assertTrue(css.contains("svg :empty { display: initial !important; }"));
			assertFalse(css.contains("_topics"));
			assertFalse(css.contains("_displayName"));
		}
	}

	@Test
	public void combinedArticleIncludesAllThreeStructuresAndSwitchesLightDarkColors() {
		String combinedHtml = SAMPLE_PUBLICATION_HTML + SAMPLE_TOPICS_HTML + SAMPLE_AUTHOR_HTML;
		Detection detection = ZennArticleWebViewSupport.detect(combinedHtml);
		assertTrue(detection.hasAny());
		assertTrue(detection.hasTopics());
		assertTrue(detection.hasPublicationHeader());
		assertTrue(detection.hasAuthorCard());

		String lightCss = ZennArticleWebViewSupport.buildCss(detection, false);
		assertTrue(lightCss.contains("#ffffff"));
		assertTrue(lightCss.contains("#333333"));
		assertTrue(lightCss.contains("#d6e3ed"));
		assertTrue(lightCss.contains("#e4edf4"));
		assertTrue(lightCss.contains("#65717b"));
		assertTrue(lightCss.contains("#8f9faa"));

		String darkCss = ZennArticleWebViewSupport.buildCss(detection, true);
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.06)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.04)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.18)"));
		assertTrue(darkCss.contains("rgba(255, 255, 255, 0.14)"));
		assertTrue(darkCss.contains("#e2e8f0"));
		assertTrue(darkCss.contains("#94a3b8"));
		assertFalse(darkCss.contains("#ffffff"));
		assertFalse(darkCss.contains("#333333"));
	}

	@Test
	public void allCssRulesAreScopedHighSpecificityAndFreeOfUndefinedZennVars() {
		String combinedHtml = SAMPLE_PUBLICATION_HTML + SAMPLE_TOPICS_HTML + SAMPLE_AUTHOR_HTML;
		Detection detection = ZennArticleWebViewSupport.detect(combinedHtml);

		for (boolean isDarkMode : new boolean[]{false, true}) {
			String css = ZennArticleWebViewSupport.buildCss(detection, isDarkMode);
			Matcher matcher = CSS_BLOCK_PATTERN.matcher(css);
			int ruleCount = 0;

			while (matcher.find()) {
				ruleCount++;
				String selectorGroup = matcher.group(1).trim();
				String body = matcher.group(2);

				for (String varName : UNDEFINED_ZENN_VARS) {
					assertFalse(
							"未定義の Zenn CSS 変数が含まれています: " + varName + " in " + selectorGroup,
							body.contains(varName));
				}

				for (String rawSelector : selectorGroup.split(",")) {
					String selector = rawSelector.trim();
					assertTrue(
							"高詳細度ガード :not(#fm-s):not(#fm-s) が不足しています: " + selector,
							selector.contains(":not(#fm-s):not(#fm-s)"));
					assertFalse(
							":has() のネストが検出されました: " + selector,
							NESTED_HAS_PATTERN.matcher(selector).find());

					boolean scoped = false;
					for (String prefix : ALLOWED_SELECTOR_PREFIXES) {
						if (selector.startsWith(prefix)) {
							scoped = true;
							break;
						}
					}
					assertTrue("Zenn 厳格スコープ外のセレクタです: " + selector, scoped);
				}
			}

			// トピック 8 + Publication 12 + 著者カード 16 = 36 ルール
			assertEquals(36, ruleCount);
		}
	}
}
