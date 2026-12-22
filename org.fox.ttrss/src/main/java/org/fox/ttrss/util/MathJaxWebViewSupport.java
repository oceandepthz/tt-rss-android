package org.fox.ttrss.util;

import android.content.Context;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * 記事表示用 WebView に対して MathJax 3.2.2 アセット配信・専用 CSS・スクリプトタグを提供する補助クラス。
 */
public final class MathJaxWebViewSupport {
	private static final String TAG = MathJaxWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String MATHJAX_BASE_URL = "https://" + ASSET_HOST + "/assets/mathjax";
	public static final String MATHJAX_JS_URL = MATHJAX_BASE_URL + "/tex-svg-full.js";
	public static final String MATHJAX_SAFE_JS_URL = MATHJAX_BASE_URL + "/ui/safe.js";
	public static final String MATHJAX_RENDERER_JS_URL = MATHJAX_BASE_URL + "/mathjax-renderer.js";

	private static final String ASSET_MATHJAX_JS = "mathjax/tex-svg-full.js";
	private static final String ASSET_MATHJAX_SAFE_JS = "mathjax/ui/safe.js";
	private static final String ASSET_MATHJAX_RENDERER_JS = "mathjax/mathjax-renderer.js";

	private MathJaxWebViewSupport() {
	}

	/**
	 * 許可された仮想アセット URL と完全一致する場合のみ APK 内アセットパスを返す。
	 *
	 * @param url リクエスト URL 文字列
	 * @return APK 内アセット相対パス。許可対象外の場合は null
	 */
	public static String resolveAssetPath(String url) {
		if (MATHJAX_JS_URL.equals(url)) {
			return ASSET_MATHJAX_JS;
		}
		if (MATHJAX_SAFE_JS_URL.equals(url)) {
			return ASSET_MATHJAX_SAFE_JS;
		}
		if (MATHJAX_RENDERER_JS_URL.equals(url)) {
			return ASSET_MATHJAX_RENDERER_JS;
		}
		return null;
	}

	/**
	 * WebView からのリクエストをインターセプトし、MathJax 関連アセットを APK 内から返却する。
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
			Log.w(TAG, "Failed to load MathJax asset: " + assetPath, e);
			return null;
		}
	}

	/**
	 * MathJax 数式用の CSS スタイルを返す（横スクロール・両端揃えの打ち消し・既存 CSS 非干渉・:empty 対策）。
	 *
	 * @return MathJax 向け CSS ルール文字列
	 */
	public static String getMathJaxCss() {
		return ".fm-math-display { display: block; max-width: 100%; overflow-x: auto; "
				+ "overflow-y: hidden; -webkit-overflow-scrolling: touch; margin: 1em 0; text-align: center; } "
				+ ".fm-math-display > code.language-math, .fm-math-display > pre { "
				+ "display: block; white-space: pre-wrap; text-align: left; } "
				+ ".fm-math-inline { display: inline; text-align: initial; } "
				+ ".fm-mathjax mjx-container { display: inline-block; margin: 0; line-height: 0; text-align: initial; } "
				+ ".fm-mathjax.fm-math-display mjx-container[display=\"true\"] { display: block; margin: 0.25em 0; } "
				+ ".fm-mathjax mjx-container svg { display: inline-block; max-width: none !important; "
				+ "overflow: visible; vertical-align: middle; } "
				+ ".fm-mathjax mjx-container svg :empty { display: initial !important; }";
	}

	/**
	 * MathJax 遅延ロード・SVG 描画スクリプトを読み込む script タグを返す。
	 *
	 * @return defer 属性付き script タグ文字列
	 */
	public static String buildScriptTag() {
		return "<script src=\"" + MATHJAX_RENDERER_JS_URL + "\" defer></script>";
	}
}
