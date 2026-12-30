package org.fox.ttrss.util;

import android.content.Context;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 記事表示用 WebView に対して Nitter/X 記事（.main-thread）の検出・改行保持・統計アイコン描画・認証バッジ用 CSS および同梱フォント配信を提供する補助クラス。
 */
public final class NitterWebViewSupport {
	private static final String TAG = NitterWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String FONTELLO_WOFF2_URL =
			"https://" + ASSET_HOST + "/assets/nitter/nitter-fontello.woff2";
	public static final String FONT_FAMILY = "af-feedmod-nitter-fontello";
	public static final String FONT_MIME_TYPE = "font/woff2";

	private static final String ASSET_FONTELLO_WOFF2 = "nitter/nitter-fontello.woff2";

	private NitterWebViewSupport() {
	}

	/**
	 * 記事 HTML 内に Nitter/X の .main-thread コンテンツが存在するかを判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return .main-thread 要素が存在する場合 true
	 */
	public static boolean hasNitterContent(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return false;
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("main-thread")) {
			return false;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		return !doc.body().select(".main-thread").isEmpty();
	}

	/**
	 * 記事 HTML 内の .main-thread 配下に SVG 形式の Nitter 認証バッジが存在するかを判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return SVG 形式の認証バッジが存在する場合 true
	 */
	public static boolean hasVerifiedBadge(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return false;
		}

		// 関連キーワードを含まない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("main-thread")
				|| !lower.contains("verified-icon")
				|| !lower.contains("verified-badge")) {
			return false;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		return !doc.body().select(".main-thread div.verified-icon svg.verified-badge").isEmpty();
	}

	/**
	 * 許可された仮想アセット URL と完全一致する場合のみ APK 内アセットパスを返す。
	 *
	 * @param url リクエスト URL 文字列
	 * @return APK 内アセット相対パス。許可対象外の場合は null
	 */
	public static String resolveAssetPath(String url) {
		if (FONTELLO_WOFF2_URL.equals(url)) {
			return ASSET_FONTELLO_WOFF2;
		}
		return null;
	}

	/**
	 * 同梱 WOFF2 フォント配信時のレスポンスヘッダーを返す。
	 *
	 * @return 変更不可のレスポンスヘッダーマップ
	 */
	public static Map<String, String> buildFontResponseHeaders() {
		Map<String, String> headers = new HashMap<>();
		headers.put("Access-Control-Allow-Origin", "*");
		headers.put("Cache-Control", "public, max-age=31536000, immutable");
		return Collections.unmodifiableMap(headers);
	}

	/**
	 * WebView からのリクエストをインターセプトし、Nitter アイコン用フォントを APK 内から返却する。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param request WebView リクエスト
	 * @return 同梱アセットのレスポンス。対象外の場合は null
	 */
	public static WebResourceResponse interceptRequest(Context appContext, WebResourceRequest request) {
		if (appContext == null || request == null || request.getUrl() == null) {
			return null;
		}
		return interceptRequest(appContext, request.getMethod(), request.getUrl().toString());
	}

	/**
	 * HTTP メソッドと URL を指定してリクエストをインターセプトし、Nitter アイコン用フォントを APK 内から返却する。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param method HTTP メソッド
	 * @param url リクエスト URL 文字列
	 * @return 同梱アセットのレスポンス。対象外の場合は null
	 */
	public static WebResourceResponse interceptRequest(Context appContext, String method, String url) {
		if (appContext == null || !"GET".equalsIgnoreCase(method)) {
			return null;
		}

		String assetPath = resolveAssetPath(url);
		if (assetPath == null) {
			return null;
		}

		try {
			InputStream stream = appContext.getAssets().open(assetPath);
			return new WebResourceResponse(
					FONT_MIME_TYPE,
					null,
					200,
					"OK",
					new HashMap<>(buildFontResponseHeaders()),
					stream);
		} catch (IOException e) {
			Log.w(TAG, "Failed to load Nitter asset: " + assetPath, e);
			return null;
		}
	}

	/**
	 * Nitter の SVG 形式認証バッジ表示用 CSS ルールを返す。
	 * 旧 span.icon-ok.verified-icon へ影響させないよう .main-thread div.verified-icon に限定する。
	 *
	 * @return Nitter 認証バッジ用 CSS ルール文字列
	 */
	public static String getVerifiedBadgeCss() {
		return ".main-thread div.verified-icon { "
				+ "display: inline-block; position: relative; width: 14px; height: 14px; "
				+ "margin: 0 2px; vertical-align: middle; } "
				+ ".main-thread div.verified-icon .verified-badge { "
				+ "display: block; width: 100%; height: 100%; margin: 0; } "
				+ ".main-thread div.verified-icon .verified-badge :empty { "
				+ "display: initial !important; } "
				+ ".main-thread div.verified-icon .verified-badge-bg { fill: currentColor; } "
				+ ".main-thread div.verified-icon .verified-badge-check { fill: #ffffff; } "
				+ ".main-thread div.verified-icon.blue .verified-badge-bg { fill: #1d9bf0; } "
				+ ".main-thread div.verified-icon.business .verified-badge-bg { fill: #e2b719; } "
				+ ".main-thread div.verified-icon.government .verified-badge-bg { fill: #829aab; }";
	}

	/**
	 * Nitter/X 記事（.main-thread）向けのアイコンフォント・グリフ定義・認証バッジ互換・統計行間隔・改行保持 CSS を返す。
	 *
	 * @return Nitter/X コンテンツ用 CSS ルール文字列
	 */
	public static String getNitterCss() {
		return "@font-face { "
				+ "font-family: \"" + FONT_FAMILY + "\"; "
				+ "src: url(\"" + FONTELLO_WOFF2_URL + "\") format(\"woff2\"); "
				+ "font-weight: normal; font-style: normal; font-display: swap; } "
				+ ".main-thread .icon-container { display: inline !important; } "
				+ ".main-thread .icon-container > [class^=\"icon-\"], "
				+ ".main-thread .icon-container > [class*=\" icon-\"] { "
				+ "display: inline-block !important; margin: 0 !important; } "
				+ ".main-thread .icon-container > [class^=\"icon-\"]::before, "
				+ ".main-thread .icon-container > [class*=\" icon-\"]::before { "
				+ "font-family: \"" + FONT_FAMILY + "\" !important; "
				+ "font-style: normal; font-weight: normal; speak: never; "
				+ "display: inline-block; text-decoration: inherit; width: 1em; "
				+ "margin-right: 0.2em; text-align: center; font-variant: normal; "
				+ "text-transform: none; line-height: 1em; "
				+ "-webkit-font-smoothing: antialiased; -moz-osx-font-smoothing: grayscale; } "
				+ ".main-thread .icon-container > .icon-group::before { content: \"\\e0c3\"; } "
				+ ".main-thread .icon-container > .icon-views::before { content: \"\\e800\"; } "
				+ ".main-thread .icon-container > .icon-heart::before { content: \"\\e801\"; } "
				+ ".main-thread .icon-container > .icon-quote::before { content: \"\\e802\"; } "
				+ ".main-thread .icon-container > .icon-comment::before { content: \"\\e803\"; } "
				+ ".main-thread .icon-container > .icon-play::before { content: \"\\e805\"; } "
				+ ".main-thread .icon-container > .icon-link::before { content: \"\\e806\"; } "
				+ ".main-thread .icon-container > .icon-calendar::before { content: \"\\e807\"; } "
				+ ".main-thread .icon-container > .icon-location::before { content: \"\\e808\"; } "
				+ ".main-thread .icon-container > .icon-picture::before { content: \"\\e809\"; } "
				+ ".main-thread .icon-container > .icon-lock::before { content: \"\\e80a\"; } "
				+ ".main-thread .icon-container > .icon-down::before { content: \"\\e80b\"; } "
				+ ".main-thread .icon-container > .icon-retweet::before { content: \"\\e80c\"; } "
				+ ".main-thread .icon-container > .icon-search::before { content: \"\\e80d\"; } "
				+ ".main-thread .icon-container > .icon-pin::before { content: \"\\e80e\"; } "
				+ ".main-thread .icon-container > .icon-cog::before { content: \"\\e80f\"; } "
				+ ".main-thread .icon-container > .icon-rss::before { content: \"\\e810\"; } "
				+ ".main-thread .icon-container > .icon-ok::before { content: \"\\e811\"; } "
				+ ".main-thread .icon-container > .icon-attention-circled::before, "
				+ ".main-thread .icon-container > .icon-attention::before { content: \"\\e812\"; } "
				+ ".main-thread .icon-container > .icon-download-alt::before { content: \"\\e813\"; } "
				+ ".main-thread .icon-container > .icon-circle::before { content: \"\\f111\"; } "
				+ ".main-thread .icon-container > .icon-info::before { content: \"\\f128\"; } "
				+ ".main-thread .icon-container > .icon-bird::before { content: \"\\f309\"; } "
				+ ".main-thread div.verified-icon .verified-icon-circle { "
				+ "position: absolute; top: 0; left: 0; font-size: 14px; line-height: 14px; } "
				+ ".main-thread div.verified-icon .verified-icon-check { "
				+ "position: absolute; top: 0; left: 0; font-size: 8px; line-height: 14px; "
				+ "width: 14px; text-align: center; color: #ffffff; } "
				+ ".main-thread div.verified-icon .verified-icon-circle::before, "
				+ ".main-thread div.verified-icon .verified-icon-check::before { margin-right: 0; } "
				+ ".main-thread div.verified-icon.blue .verified-icon-circle { color: #1d9bf0; } "
				+ ".main-thread div.verified-icon.business .verified-icon-circle { color: #e2b719; } "
				+ ".main-thread div.verified-icon.government .verified-icon-circle { color: #829aab; } "
				+ getVerifiedBadgeCss() + " "
				+ ".main-thread .tweet-stat { margin-right: 0.8em; } "
				+ ".main-thread .tweet-content, "
				+ ".main-thread .media-body, "
				+ ".main-thread .quote-text, "
				+ ".main-thread .card-description { "
				+ "white-space: pre-wrap; overflow-wrap: break-word; } "
				+ ".main-thread .community-note-text { "
				+ "white-space: pre-line; overflow-wrap: break-word; }";
	}
}
