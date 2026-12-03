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
 * 記事表示用 WebView に対して Mermaid アセット配信・CSP・CSS・スクリプトタグを提供する補助クラス。
 */
public final class MermaidWebViewSupport {
    private static final String TAG = MermaidWebViewSupport.class.getSimpleName();

    public static final String ASSET_HOST = "appassets.androidplatform.net";
    public static final String MERMAID_JS_URL =
            "https://" + ASSET_HOST + "/assets/mermaid/mermaid.min.js";
    public static final String RENDERER_JS_URL =
            "https://" + ASSET_HOST + "/assets/mermaid/mermaid-renderer.js";
    public static final String JS_BRIDGE_NAME = "TtrssMermaidBridge";

    private static final String ASSET_MERMAID_JS = "mermaid/mermaid.min.js";
    private static final String ASSET_RENDERER_JS = "mermaid/mermaid-renderer.js";

    private MermaidWebViewSupport() {
    }

    /**
     * 許可された仮想アセット URL と完全一致する場合のみ APK 内アセットパスを返す。
     *
     * @param url リクエスト URL 文字列
     * @return APK 内アセット相対パス。許可対象外の場合は null
     */
    public static String resolveAssetPath(String url) {
        if (MERMAID_JS_URL.equals(url)) {
            return ASSET_MERMAID_JS;
        }
        if (RENDERER_JS_URL.equals(url)) {
            return ASSET_RENDERER_JS;
        }
        return null;
    }

    /**
     * WebView からのリクエストをインターセプトし、Mermaid 関連アセットを APK 内から返却する。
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
            Log.w(TAG, "Failed to load Mermaid asset: " + assetPath, e);
            return null;
        }
    }

    /**
     * ユーザー設定で記事 JS が無効な場合に限り、同梱アセット以外のスクリプト実行を遮断する CSP メタタグを返す。
     *
     * @param userJsEnabled ユーザー設定 article_javascript_enabled の値
     * @return CSP メタタグ文字列（ユーザー JS 有効時は空文字列）
     */
    public static String buildCspMetaTag(boolean userJsEnabled) {
        if (userJsEnabled) {
            return "";
        }
        return "<meta http-equiv=\"Content-Security-Policy\" content=\"script-src https://"
                + ASSET_HOST + ";\">";
    }

    /**
     * Mermaid 図表用の CSS スタイルを返す（記事内全体フィット・両端揃えの打ち消し・拡大ボタン配置）。
     */
    public static String getMermaidCss() {
        return ".fm-mermaid { position: relative; max-width: 100%; overflow-x: auto; "
                + "-webkit-overflow-scrolling: touch; text-align: initial; margin: 0.75em 0; cursor: zoom-in; } "
                + ".fm-mermaid svg { display: block; max-width: 100%; height: auto; margin: 0 auto; } "
                + ".fm-mermaid-zoom-btn { position: absolute; top: 4px; right: 4px; z-index: 1; "
                + "padding: 3px 7px; border: 1px solid rgba(128,128,128,0.35); border-radius: 6px; "
                + "background: rgba(128,128,128,0.18); color: inherit; font-size: 13px; "
                + "line-height: 1.2; cursor: pointer; }";
    }

    /**
     * Mermaid 本体および描画スクリプトを読み込む script タグ群を返す。
     *
     * @param isDarkMode ダークモード表示の場合 true
     * @return defer 属性付き script タグ文字列
     */
    public static String buildScriptTags(boolean isDarkMode) {
        String theme = isDarkMode ? "dark" : "default";
        return "<script src=\"" + MERMAID_JS_URL + "\" defer></script>"
                + "<script src=\"" + RENDERER_JS_URL + "\" data-mermaid-theme=\"" + theme + "\" defer></script>";
    }
}
