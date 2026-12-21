package org.fox.ttrss.util;

import android.content.Context;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 記事表示用 WebView に対して Yahoo!ニュース（news.yahoo.co.jp, div.yvpub-player）の
 * 検出・同梱スクリプト配信・レスポンシブ CSS・スクリプトタグを提供する補助クラス。
 */
public final class YahooVideoWebViewSupport {
	private static final String TAG = YahooVideoWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/yahoo/yahoo-video-renderer.js";

	private static final String ASSET_RENDERER_JS = "yahoo/yahoo-video-renderer.js";
	private static final Pattern CONTENT_ID_PATTERN = Pattern.compile("^[0-9]{1,20}$");
	private static final Pattern SHANNON_ID_PATTERN = Pattern.compile("^[0-9A-Za-z_-]{1,128}$");

	/**
	 * 記事 HTML 内の Yahoo!ニュース動画要素検出結果を保持する不変クラス。
	 */
	public static final class Detection {
		public static final Detection NONE = new Detection(false, false);

		private final boolean videoMarkup;
		private final boolean activePlayer;

		public Detection(boolean videoMarkup, boolean activePlayer) {
			this.videoMarkup = videoMarkup;
			this.activePlayer = activePlayer;
		}

		/**
		 * Yahoo!ニュース動画マークアップ（変換済み iframe.fm-yahoo-video または有効なプレースホルダ）が存在するかを返す。
		 */
		public boolean hasVideoMarkup() {
			return videoMarkup;
		}

		/**
		 * 有効な data-contentid / data-shannonid を持つ変換対象 div.yvpub-player が存在するかを返す。
		 */
		public boolean hasActivePlayer() {
			return activePlayer;
		}
	}

	private YahooVideoWebViewSupport() {
	}

	/**
	 * Yahoo!ニュース動画の data-contentid 形式を検証する。
	 *
	 * @param contentId 検証対象の contentid
	 * @return 許可形式に完全一致する場合 true
	 */
	public static boolean isValidContentId(String contentId) {
		return contentId != null && CONTENT_ID_PATTERN.matcher(contentId).matches();
	}

	/**
	 * Yahoo!ニュース動画の data-shannonid 形式を検証する。
	 *
	 * @param shannonId 検証対象の shannonid
	 * @return 許可形式に完全一致する場合 true
	 */
	public static boolean isValidShannonId(String shannonId) {
		return shannonId != null && SHANNON_ID_PATTERN.matcher(shannonId).matches();
	}

	/**
	 * 記事 HTML を走査し、Yahoo!ニュース動画プレースホルダおよび変換済み iframe の有無を判定する。
	 * 必須属性が不正なプレースホルダのみの場合は fail-closed で JS を有効化しない。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.NONE;
		}

		// 関連キーワードが含まれない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("yvpub-player") && !lower.contains("fm-yahoo-video")) {
			return Detection.NONE;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasVideoMarkup = !body.select("iframe.fm-yahoo-video").isEmpty();
		boolean hasActivePlayer = false;
		for (Element el : body.select("div.yvpub-player[data-contentid][data-shannonid]")) {
			if (isValidContentId(el.attr("data-contentid"))
					&& isValidShannonId(el.attr("data-shannonid"))) {
				hasActivePlayer = true;
				hasVideoMarkup = true;
				break;
			}
		}

		if (!hasVideoMarkup && !hasActivePlayer) {
			return Detection.NONE;
		}
		return new Detection(hasVideoMarkup, hasActivePlayer);
	}

	/**
	 * 許可された仮想アセット URL と完全一致する場合のみ APK 内アセットパスを返す。
	 *
	 * @param url リクエスト URL 文字列
	 * @return APK 内アセット相対パス。許可対象外の場合は null
	 */
	public static String resolveAssetPath(String url) {
		if (RENDERER_JS_URL.equals(url)) {
			return ASSET_RENDERER_JS;
		}
		return null;
	}

	/**
	 * WebView からのリクエストをインターセプトし、Yahoo!ニュース動画変換スクリプトを APK 内から返却する。
	 *
	 * @param appContext アプリケーションコンテキスト
	 * @param request WebView リクエスト
	 * @return 同梱アセットのレスポンス。対象外の場合は null
	 */
	public static WebResourceResponse interceptRequest(Context appContext, WebResourceRequest request) {
		if (appContext == null || request == null || request.getUrl() == null) {
			return null;
		}
		if (!"GET".equalsIgnoreCase(request.getMethod())) {
			return null;
		}

		String assetPath = resolveAssetPath(request.getUrl().toString());
		if (assetPath == null) {
			return null;
		}

		try {
			InputStream stream = appContext.getAssets().open(assetPath);
			Map<String, String> headers = new HashMap<>();
			headers.put("Access-Control-Allow-Origin", "*");
			headers.put("Cache-Control", "public, max-age=31536000, immutable");
			return new WebResourceResponse(
					"application/javascript",
					"UTF-8",
					200,
					"OK",
					headers,
					stream);
		} catch (IOException e) {
			Log.w(TAG, "Failed to load Yahoo video asset: " + assetPath, e);
			return null;
		}
	}

	/**
	 * Yahoo!ニュース動画プレイヤー iframe 用のレスポンシブ CSS スタイルを返す。
	 * 記事共通の iframe { width: auto; height: auto; } による縦幅潰れを防ぐ。
	 *
	 * @return Yahoo!ニュース動画 iframe 向け CSS ルール文字列
	 */
	public static String getYahooVideoCss() {
		return "iframe.fm-yahoo-video { display: block !important; width: 100% !important; "
				+ "max-width: 640px; max-width: min(100%, 640px); aspect-ratio: 16 / 9; "
				+ "height: auto !important; border: 0 !important; margin: 0 0 12px; "
				+ "background: #000000; box-sizing: border-box; }";
	}

	/**
	 * Yahoo!ニュース動画変換スクリプトを読み込む script タグを返す。
	 *
	 * @return defer 属性付き script タグ文字列
	 */
	public static String buildScriptTag() {
		return "<script src=\"" + RENDERER_JS_URL + "\" defer></script>";
	}
}
