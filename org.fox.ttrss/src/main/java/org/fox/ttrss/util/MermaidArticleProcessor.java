package org.fox.ttrss.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 記事 HTML 内の Mermaid コードブロックおよび未変換埋め込み iframe（Zenn / Qiita）を前処理するクラス。
 */
public final class MermaidArticleProcessor {

    /**
     * 前処理結果を保持する不変クラス。
     */
    public static final class Result {
        private final String html;
        private final boolean hasMermaid;

        /**
         * 前処理結果を生成する。
         *
         * @param html 前処理後の記事 HTML
         * @param hasMermaid Mermaid 描画対象が存在する場合 true
         */
        public Result(String html, boolean hasMermaid) {
            this.html = html;
            this.hasMermaid = hasMermaid;
        }

        /**
         * 前処理後の記事 HTML を返す。
         */
        public String getHtml() {
            return html;
        }

        /**
         * Mermaid 描画対象（code.language-mermaid）が存在するかを返す。
         */
        public boolean hasMermaid() {
            return hasMermaid;
        }
    }

    private MermaidArticleProcessor() {
    }

    /**
     * 記事 HTML を走査し、未変換の Zenn / Qiita Mermaid iframe をコードブロックへ変換して
     * Mermaid 描画対象の有無を判定する。
     *
     * @param articleHtml 元の記事 HTML
     * @return 前処理結果
     */
    public static Result process(String articleHtml) {
        if (articleHtml == null || articleHtml.isEmpty()) {
            return new Result(articleHtml == null ? "" : articleHtml, false);
        }

        // Mermaid 関連キーワードが含まれない通常記事は Jsoup パースを行わず高速スキップする
        String lower = articleHtml.toLowerCase(Locale.ROOT);
        boolean maybeCodeBlock = lower.contains("language-mermaid");
        boolean maybeZenn = lower.contains("embed.zenn.studio");
        boolean maybeQiita = lower.contains("embed-contents/mermaid");

        if (!maybeCodeBlock && !maybeZenn && !maybeQiita) {
            return new Result(articleHtml, false);
        }

        Document doc = Jsoup.parseBodyFragment(articleHtml);
        // <pre><code> 内の改行・インデントが自動整形で壊れるのを防ぐ
        doc.outputSettings().prettyPrint(false);
        Element body = doc.body();

        boolean modified = false;
        if (maybeZenn && convertZennMermaidIframes(body)) {
            modified = true;
        }
        if (maybeQiita && convertQiitaMermaidIframes(body)) {
            modified = true;
        }

        boolean hasMermaid = !body.select("code.language-mermaid").isEmpty();
        String outHtml = modified ? body.html() : articleHtml;
        return new Result(outHtml, hasMermaid);
    }

    /**
     * Zenn の embed.zenn.studio/mermaid iframe を code.language-mermaid ブロックへ変換する。
     */
    private static boolean convertZennMermaidIframes(Element body) {
        List<Element> iframes = new ArrayList<>(
                body.select("iframe[id^=zenn-embedded__], iframe[src*=embed.zenn.studio/]"));
        boolean modified = false;

        for (Element iframe : iframes) {
            if (iframe.parent() == null) {
                continue;
            }
            String src = iframe.attr("src").trim();
            if (!isZennMermaidSrc(src)) {
                continue;
            }

            String mermaidSource = rawUrlDecode(iframe.attr("data-content"));
            if (mermaidSource.trim().isEmpty()) {
                continue;
            }

            Element target = resolveZennEmbedTarget(iframe);
            if (target.parent() == null) {
                continue;
            }
            target.replaceWith(createMermaidBlock(mermaidSource));
            modified = true;
        }
        return modified;
    }

    private static boolean isZennMermaidSrc(String src) {
        if (src.isEmpty()) {
            return false;
        }
        try {
            URI uri = new URI(src);
            return "embed.zenn.studio".equalsIgnoreCase(uri.getHost())
                    && "/mermaid".equals(uri.getPath());
        } catch (URISyntaxException e) {
            return false;
        }
    }

    private static Element resolveZennEmbedTarget(Element iframe) {
        Element parent = iframe.parent();
        if (parent != null
                && "span".equalsIgnoreCase(parent.tagName())
                && parent.hasClass("zenn-embedded")) {
            return parent;
        }
        return iframe;
    }

    /**
     * Qiita の embed-contents/mermaid iframe を code.language-mermaid ブロックへ変換する。
     */
    private static boolean convertQiitaMermaidIframes(Element body) {
        List<Element> iframes = new ArrayList<>(body.select("iframe[id^=qiita-embed-content__]"));
        boolean modified = false;

        for (Element iframe : iframes) {
            if (iframe.parent() == null) {
                continue;
            }
            String src = iframe.attr("src");
            if (!src.contains("embed-contents/mermaid")) {
                continue;
            }

            String dataContent = iframe.attr("data-content");
            if (dataContent.isEmpty()) {
                continue;
            }

            String mermaidSource = extractQiitaMermaidSource(dataContent);
            if (mermaidSource == null) {
                continue;
            }

            iframe.replaceWith(createMermaidBlock(mermaidSource));
            modified = true;
        }
        return modified;
    }

    private static String extractQiitaMermaidSource(String dataContent) {
        try {
            JsonElement parsed = JsonParser.parseString(dataContent);
            if (!parsed.isJsonObject()) {
                return null;
            }
            JsonObject obj = parsed.getAsJsonObject();
            JsonElement dataElement = obj.get("data");
            if (dataElement == null || !dataElement.isJsonPrimitive()) {
                return null;
            }
            String trimmed = dataElement.getAsString().trim();
            return trimmed.isEmpty() ? null : trimmed;
        } catch (JsonParseException | IllegalStateException e) {
            return null;
        }
    }

    private static Element createMermaidBlock(String mermaidSource) {
        Element wrapper = new Element("div");
        Element pre = wrapper.appendElement("pre");
        Element code = pre.appendElement("code").addClass("language-mermaid");
        code.text(mermaidSource);
        return wrapper;
    }

    /**
     * PHP の rawurldecode() と同様に '+' を空白へ変換せず UTF-8 パーセントデコードを行う。
     * 不正な '%' シーケンスはリテラル文字として保持する。
     */
    static String rawUrlDecode(String encoded) {
        if (encoded == null || encoded.isEmpty() || encoded.indexOf('%') == -1) {
            return encoded == null ? "" : encoded;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(encoded.length());
        int len = encoded.length();
        int chunkStart = 0;

        for (int i = 0; i < len; i++) {
            if (encoded.charAt(i) == '%' && i + 2 < len) {
                int hi = Character.digit(encoded.charAt(i + 1), 16);
                int lo = Character.digit(encoded.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    if (i > chunkStart) {
                        byte[] raw = encoded.substring(chunkStart, i).getBytes(StandardCharsets.UTF_8);
                        out.write(raw, 0, raw.length);
                    }
                    out.write((hi << 4) | lo);
                    i += 2;
                    chunkStart = i + 1;
                }
            }
        }

        if (chunkStart < len) {
            byte[] tail = encoded.substring(chunkStart, len).getBytes(StandardCharsets.UTF_8);
            out.write(tail, 0, tail.length);
        }

        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
