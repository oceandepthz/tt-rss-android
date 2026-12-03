package org.fox.ttrss.util;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.ImageButton;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import org.fox.ttrss.R;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mermaid SVG 図表をピンチズーム・パン可能な全画面ダイアログで表示するヘルパークラス。
 */
public final class MermaidFullscreenDialog {
    private static final double COMPACT_VIEWPORT_MAX_WIDTH = 360.0;
    private static final Pattern SVG_VIEWBOX_PATTERN = Pattern.compile(
            "<svg\\b[^>]*\\bviewBox\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)')",
            Pattern.CASE_INSENSITIVE);

    private MermaidFullscreenDialog() {
    }

    /**
     * SVG 文字列の viewBox 属性から幅・高さ（正の有限数値）を抽出する。
     *
     * @param svgMarkup SVG マークアップ文字列
     * @return [幅, 高さ] の 2 要素配列。抽出できない場合は null
     */
    public static double[] extractSvgDimensions(String svgMarkup) {
        if (svgMarkup == null || svgMarkup.isEmpty()) {
            return null;
        }
        Matcher matcher = SVG_VIEWBOX_PATTERN.matcher(svgMarkup);
        if (!matcher.find()) {
            return null;
        }
        String viewBox = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
        if (viewBox == null) {
            return null;
        }
        String[] parts = viewBox.trim().split("[\\s,]+");
        if (parts.length != 4) {
            return null;
        }
        try {
            double width = Double.parseDouble(parts[2]);
            double height = Double.parseDouble(parts[3]);
            if (Double.isFinite(width) && width > 0 && Double.isFinite(height) && height > 0) {
                return new double[]{width, height};
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return null;
    }

    /**
     * 全画面ズーム用 WebView で表示する HTML を生成する。
     * SVG の大文字・小文字属性（viewBox や foreignObject）を損なわないよう HTML パーサーは通さず、
     * 厳格 CSP と JS 無効設定の WebView 内にそのまま埋め込む。
     *
     * @param svgMarkup SVG マークアップ文字列
     * @param bgHexColor 背景色（#RRGGBB）
     * @param textHexColor 前景色（#RRGGBB）
     * @return 完全な HTML ドキュメント文字列
     */
    public static String buildFullscreenHtml(String svgMarkup, String bgHexColor, String textHexColor) {
        String safeBg = (bgHexColor != null && !bgHexColor.isEmpty()) ? bgHexColor : "#FFFFFF";
        String safeText = (textHexColor != null && !textHexColor.isEmpty()) ? textHexColor : "#000000";
        String safeSvg = svgMarkup != null ? svgMarkup : "";

        double[] dims = extractSvgDimensions(safeSvg);
        String viewportContent;
        String svgCss;
        if (dims != null) {
            if (dims[0] > COMPACT_VIEWPORT_MAX_WIDTH) {
                int viewportWidth = (int) Math.ceil(dims[0]) + 32;
                viewportContent = "width=" + viewportWidth + ", maximum-scale=10.0, user-scalable=yes";
            } else {
                viewportContent = "width=device-width, initial-scale=1.0, minimum-scale=0.5, maximum-scale=10.0, user-scalable=yes";
            }
            svgCss = ".mermaid-viewer svg { display: block; width: "
                    + formatCssNumber(dims[0]) + "px; height: "
                    + formatCssNumber(dims[1]) + "px; max-width: none !important; }";
        } else {
            viewportContent = "width=device-width, initial-scale=1.0, minimum-scale=0.5, maximum-scale=10.0, user-scalable=yes";
            svgCss = ".mermaid-viewer svg { display: block; max-width: none !important; }";
        }

        return "<!DOCTYPE html><html><head>"
                + "<meta charset=\"utf-8\">"
                + "<meta http-equiv=\"Content-Security-Policy\" "
                + "content=\"default-src 'none'; style-src 'unsafe-inline'; img-src data:;\">"
                + "<meta name=\"viewport\" content=\"" + viewportContent + "\" />"
                + "<style type=\"text/css\">"
                + "html, body { margin: 0; padding: 0; background-color: " + safeBg + "; color: " + safeText + "; }"
                + "body { padding: 16px; min-height: 100vh; box-sizing: border-box; "
                + "display: flex; align-items: center; justify-content: center; }"
                + ".mermaid-viewer { display: inline-block; }"
                + svgCss
                + "</style>"
                + "</head><body>"
                + "<div class=\"mermaid-viewer\">" + safeSvg + "</div>"
                + "</body></html>";
    }

    /**
     * 全画面 Mermaid ズームビューアのダイアログを生成・表示する。
     *
     * @param activity 親アクティビティ
     * @param svgMarkup 表示対象の SVG 文字列
     * @return 表示した Dialog。前提条件を満たさない場合は null
     */
    public static Dialog show(Activity activity, String svgMarkup) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return null;
        }
        if (svgMarkup == null || !svgMarkup.contains("<svg") || !svgMarkup.contains("</svg>")) {
            return null;
        }

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(R.layout.dialog_mermaid_fullscreen);

        int surfaceColor = resolveThemeColor(activity, R.attr.colorSurface, 0xFFFFFFFF);
        int onSurfaceColor = resolveThemeColor(activity, R.attr.colorOnSurface, 0xFF000000);

        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setBackgroundDrawable(new ColorDrawable(surfaceColor));
        }

        // targetSdkVersion 37 の Edge-to-Edge でステータスバー等にボタンが重ならないようインセットを適用する
        View root = dialog.findViewById(R.id.mermaid_fullscreen_root);
        if (root != null) {
            ViewCompat.setOnApplyWindowInsetsListener(root, (v, windowInsets) -> {
                Insets insets = windowInsets.getInsets(
                        WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(insets.left, insets.top, insets.right, insets.bottom);
                return WindowInsetsCompat.CONSUMED;
            });
            ViewCompat.requestApplyInsets(root);
        }

        WebView webView = dialog.findViewById(R.id.mermaid_fullscreen_webview);
        ImageButton closeButton = dialog.findViewById(R.id.mermaid_fullscreen_close);
        ImageButton resetButton = dialog.findViewById(R.id.mermaid_fullscreen_reset);

        String html = buildFullscreenHtml(svgMarkup, toHexColor(surfaceColor), toHexColor(onSurfaceColor));

        if (webView != null) {
            WebSettings ws = webView.getSettings();
            ws.setJavaScriptEnabled(false);
            ws.setAllowFileAccess(false);
            ws.setAllowContentAccess(false);
            ws.setSupportZoom(true);
            ws.setBuiltInZoomControls(true);
            ws.setDisplayZoomControls(false);
            ws.setUseWideViewPort(true);
            ws.setLoadWithOverviewMode(true);
            webView.setBackgroundColor(surfaceColor);
            webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);

            if (resetButton != null) {
                resetButton.setOnClickListener(v ->
                        webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null));
            }
            dialog.setOnDismissListener(d -> {
                webView.stopLoading();
                webView.loadUrl("about:blank");
                webView.destroy();
            });
        }

        if (closeButton != null) {
            closeButton.setOnClickListener(v -> dialog.dismiss());
        }

        dialog.show();
        return dialog;
    }

    private static int resolveThemeColor(Activity activity, int attrResId, int fallbackColor) {
        TypedValue tv = new TypedValue();
        if (activity.getTheme().resolveAttribute(attrResId, tv, true)) {
            return tv.data;
        }
        return fallbackColor;
    }

    private static String toHexColor(int color) {
        return String.format(Locale.ROOT, "#%06X", (0xFFFFFF & color));
    }

    private static String formatCssNumber(double value) {
        if (value == Math.rint(value)) {
            return String.format(Locale.ROOT, "%.0f", value);
        }
        return String.format(Locale.ROOT, "%s", value);
    }
}
