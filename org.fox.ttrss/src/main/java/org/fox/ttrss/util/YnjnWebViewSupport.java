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

/**
 * 記事表示用 WebView に対してヤンジャン＋（ynjn.jp）漫画記事の検出・アセット配信・CSS・スクリプトタグを提供する補助クラス。
 */
public final class YnjnWebViewSupport {
	private static final String TAG = YnjnWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String RENDERER_JS_URL =
			"https://" + ASSET_HOST + "/assets/ynjn/ynjn-renderer.js";

	private static final String ASSET_RENDERER_JS = "ynjn/ynjn-renderer.js";

	/**
	 * 記事 HTML 内のヤンジャン＋要素検出結果を保持する不変クラス。
	 */
	public static final class Detection {
		public static final Detection NONE = new Detection(false, false);

		private final boolean episodeMarkup;
		private final boolean grid4x4Scramble;

		public Detection(boolean episodeMarkup, boolean grid4x4Scramble) {
			this.episodeMarkup = episodeMarkup;
			this.grid4x4Scramble = grid4x4Scramble;
		}

		/**
		 * ヤンジャン＋エピソード用マークアップが存在するかを返す。
		 */
		public boolean hasEpisodeMarkup() {
			return episodeMarkup;
		}

		/**
		 * grid4x4 スクランブル画像（img[data-fm-ynjn-scramble="grid4x4"]）が存在するかを返す。
		 */
		public boolean hasGrid4x4Scramble() {
			return grid4x4Scramble;
		}
	}

	private YnjnWebViewSupport() {
	}

	/**
	 * 記事 HTML を走査し、ヤンジャン＋用マークアップおよび grid4x4 スクランブル画像の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return Detection.NONE;
		}

		// ヤンジャン＋関連キーワードが含まれない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		if (!lower.contains("fm-ynjn-") && !lower.contains("data-fm-ynjn-scramble")) {
			return Detection.NONE;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasEpisode = !body.select(
				".fm-ynjn-episode, .fm-ynjn-page, .fm-ynjn-img, .fm-ynjn-thumb-img, .fm-ynjn-notice").isEmpty();
		boolean hasGrid4x4 = false;
		for (Element img : body.select("img[data-fm-ynjn-scramble]")) {
			if ("grid4x4".equalsIgnoreCase(img.attr("data-fm-ynjn-scramble").trim())) {
				hasGrid4x4 = true;
				break;
			}
		}

		if (!hasEpisode && !hasGrid4x4) {
			return Detection.NONE;
		}
		return new Detection(hasEpisode, hasGrid4x4);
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
	 * WebView からのリクエストをインターセプトし、ヤンジャン＋関連アセットを APK 内から返却する。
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
			Log.w(TAG, "Failed to load Ynjn asset: " + assetPath, e);
			return null;
		}
	}

	/**
	 * ヤンジャン＋漫画記事および復元キャンバス用の CSS スタイルを返す。
	 */
	public static String getYnjnCss() {
		return ".fm-ynjn-episode { max-width: 900px; margin: 0 auto; text-align: initial; } "
				+ ".fm-ynjn-episode .fm-ynjn-header { margin: 0 0 1em; } "
				+ ".fm-ynjn-episode .fm-ynjn-pages { margin: 0; padding: 0; } "
				+ ".fm-ynjn-episode .fm-ynjn-page { margin: 0 0 12px; padding: 0; text-align: center; } "
				+ ".fm-ynjn-episode .fm-ynjn-img { display: block; max-width: 100%; height: auto; margin: 0 auto; } "
				+ "img[data-fm-ynjn-scramble=\"grid4x4\"] { visibility: hidden; max-height: 60vh; } "
				+ "canvas.fm-ynjn-canvas { display: block; max-width: 100%; height: auto; margin: 0 auto; } "
				+ ".fm-ynjn-episode .fm-ynjn-thumbnail { margin: 0 0 12px; padding: 0; } "
				+ ".fm-ynjn-episode .fm-ynjn-thumb-img { display: block; max-width: 240px; height: auto; } "
				+ ".fm-ynjn-episode .fm-ynjn-notice { margin: 12px 0; padding: 10px 14px; "
				+ "border: 1px solid rgba(128,128,128,0.35); border-radius: 4px; "
				+ "background: rgba(128,128,128,0.12); color: inherit; font-size: 0.9em; }";
	}

	/**
	 * ヤンジャン＋画像復元スクリプトを読み込む script タグを返す。
	 *
	 * @return defer 属性付き script タグ文字列
	 */
	public static String buildScriptTag() {
		return "<script src=\"" + RENDERER_JS_URL + "\" defer></script>";
	}
}
