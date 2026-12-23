package org.fox.ttrss.util;

import android.content.Context;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 記事表示用 WebView に対してコードブロック統一デザイン（.fm-code-block / .fm-inline-code）および
 * highlight.js（@highlightjs/cdn-assets@11.13.0）のアセット配信・CSS・スクリプトタグを提供する補助クラス。
 */
public final class CodeBlockWebViewSupport {
	private static final String TAG = CodeBlockWebViewSupport.class.getSimpleName();

	public static final String ASSET_HOST = MermaidWebViewSupport.ASSET_HOST;
	public static final String HIGHLIGHT_BASE_URL = "https://" + ASSET_HOST + "/assets/highlight";
	public static final String HIGHLIGHT_JS_URL = HIGHLIGHT_BASE_URL + "/highlight.min.js";
	public static final String RENDERER_JS_URL = HIGHLIGHT_BASE_URL + "/code-block-renderer.js";
	/** Binder 上限（TransactionTooLargeException）および DoS 対策のクリップボードコピー文字数上限（256K 文字 ≒ UTF-16 約 512 KB）。 */
	public static final int MAX_CLIPBOARD_TEXT_LENGTH = 262144;

	private static final String ASSET_HIGHLIGHT_JS = "highlight/highlight.min.js";
	private static final String ASSET_RENDERER_JS = "highlight/code-block-renderer.js";

	private static final Detection EMPTY_DETECTION = new Detection(false, false, false);

	/**
	 * 記事 HTML 内のコード要素検出結果を保持する不変クラス。
	 */
	public static final class Detection {
		private final boolean hasCodeBlock;
		private final boolean hasZennGitHubCode;
		private final boolean hasInlineCode;

		/**
		 * 検出結果を生成する。
		 *
		 * @param hasCodeBlock 通常コードブロック（&lt;pre&gt; 系、Mermaid/MathJax/ZennGitHub 除外）が存在する場合 true
		 * @param hasZennGitHubCode 非空の .fm-zenn-github-code が存在する場合 true
		 * @param hasInlineCode 除外対象外のインライン &lt;code&gt; が存在する場合 true
		 */
		public Detection(boolean hasCodeBlock, boolean hasZennGitHubCode, boolean hasInlineCode) {
			this.hasCodeBlock = hasCodeBlock;
			this.hasZennGitHubCode = hasZennGitHubCode;
			this.hasInlineCode = hasInlineCode;
		}

		/**
		 * 対象要素が存在しない空の検出結果を返す。
		 */
		public static Detection empty() {
			return EMPTY_DETECTION;
		}

		/**
		 * 統一整形対象の通常コードブロックが存在するかを返す。
		 */
		public boolean hasCodeBlock() {
			return hasCodeBlock;
		}

		/**
		 * ハイライト対象の .fm-zenn-github-code が存在するかを返す。
		 */
		public boolean hasZennGitHubCode() {
			return hasZennGitHubCode;
		}

		/**
		 * 装飾対象のインライン &lt;code&gt; が存在するかを返す。
		 */
		public boolean hasInlineCode() {
			return hasInlineCode;
		}

		/**
		 * コードブロック・Zenn GitHub コード・インラインコードのいずれかが存在するかを返す。
		 */
		public boolean hasAnyCode() {
			return hasCodeBlock || hasZennGitHubCode || hasInlineCode;
		}
	}

	private CodeBlockWebViewSupport() {
	}

	/**
	 * 記事 HTML を読み取り専用で検査し、コードブロック・Zenn GitHub コード・インラインコードの有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 検出結果
	 */
	public static Detection detect(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return EMPTY_DETECTION;
		}

		// 関連タグ・クラスが含まれない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		boolean maybePre = lower.contains("<pre");
		boolean maybeCode = lower.contains("<code");
		boolean maybeZennGithub = lower.contains("fm-zenn-github");
		if (!maybePre && !maybeCode && !maybeZennGithub) {
			return EMPTY_DETECTION;
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		Element body = doc.body();

		boolean hasZennGitHubCode = maybeZennGithub && detectZennGitHubCode(body);
		boolean hasCodeBlock = maybePre && detectCodeBlock(body);
		boolean hasInlineCode = maybeCode && detectInlineCode(body);

		if (!hasCodeBlock && !hasZennGitHubCode && !hasInlineCode) {
			return EMPTY_DETECTION;
		}
		return new Detection(hasCodeBlock, hasZennGitHubCode, hasInlineCode);
	}

	private static boolean detectZennGitHubCode(Element body) {
		for (Element el : body.select(".fm-zenn-github .fm-zenn-github-code")) {
			if (!el.wholeText().trim().isEmpty()) {
				return true;
			}
		}
		return false;
	}

	private static boolean detectCodeBlock(Element body) {
		for (Element pre : body.select("pre")) {
			if (shouldSkipPre(pre)) {
				continue;
			}
			Elements codes = pre.select("code");
			Element source = (codes.size() == 1) ? codes.get(0) : pre;
			String text = extractTextExcludingButtons(source);
			if (hasNonWhitespace(text)) {
				return true;
			}
		}
		return false;
	}

	private static boolean detectInlineCode(Element body) {
		for (Element code : body.select("code")) {
			if (code.hasClass("fm-code-code")
					|| code.hasClass("fm-zenn-github-code")
					|| isSpecialLanguageEl(code)) {
				continue;
			}
			if (code.hasClass("fm-inline-code")) {
				return true;
			}
			if (hasExcludedInlineAncestor(code)) {
				continue;
			}
			return true;
		}
		return false;
	}

	private static boolean shouldSkipPre(Element pre) {
		Element cur = pre.parent();
		int depth = 0;
		while (cur != null && depth < 64) {
			if (isExcludedClass(cur)) {
				return true;
			}
			if (cur.hasClass("code-frame") && isExcludedDataLang(cur.attr("data-lang"))) {
				return true;
			}
			cur = cur.parent();
			depth++;
		}

		if (isSpecialLanguageEl(pre)) {
			return true;
		}
		for (Element code : pre.select("code")) {
			if (isSpecialLanguageEl(code)) {
				return true;
			}
		}
		return false;
	}

	private static boolean hasExcludedInlineAncestor(Element code) {
		Element cur = code.parent();
		int depth = 0;
		while (cur != null && depth < 64) {
			if ("pre".equalsIgnoreCase(cur.tagName()) || isExcludedClass(cur)) {
				return true;
			}
			cur = cur.parent();
			depth++;
		}
		return false;
	}

	private static boolean isExcludedClass(Element el) {
		return el.hasClass("fm-code-block")
				|| el.hasClass("fm-mermaid")
				|| el.hasClass("fm-math")
				|| el.hasClass("fm-math-display")
				|| el.hasClass("fm-math-inline")
				|| el.hasClass("fm-mathjax")
				|| el.hasClass("fm-zenn-github");
	}

	private static boolean isSpecialLanguageEl(Element el) {
		return el.hasClass("language-mermaid")
				|| el.hasClass("language-math")
				|| el.hasClass("language-math-inline");
	}

	private static boolean isExcludedDataLang(String dataLang) {
		if (dataLang == null || dataLang.isEmpty()) {
			return false;
		}
		String dl = dataLang.trim().toLowerCase(Locale.ROOT);
		return "math".equals(dl)
				|| dl.startsWith("math:")
				|| "mermaid".equals(dl)
				|| dl.startsWith("mermaid:");
	}

	private static String extractTextExcludingButtons(Node node) {
		if (node instanceof TextNode) {
			return ((TextNode) node).getWholeText();
		}
		if (node instanceof Element) {
			Element el = (Element) node;
			String tag = el.tagName().toLowerCase(Locale.ROOT);
			if ("button".equals(tag)) {
				return "";
			}
			if ("br".equals(tag)) {
				return "\n";
			}
			StringBuilder buf = new StringBuilder();
			for (Node child : el.childNodes()) {
				buf.append(extractTextExcludingButtons(child));
			}
			return buf.toString();
		}
		return "";
	}

	private static boolean hasNonWhitespace(String text) {
		int len = text.length();
		for (int i = 0; i < len; i++) {
			if (!Character.isWhitespace(text.charAt(i))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * 許可された仮想アセット URL と完全一致する場合のみ APK 内アセットパスを返す。
	 *
	 * @param url リクエスト URL 文字列
	 * @return APK 内アセット相対パス。許可対象外の場合は null
	 */
	public static String resolveAssetPath(String url) {
		if (HIGHLIGHT_JS_URL.equals(url)) {
			return ASSET_HIGHLIGHT_JS;
		}
		if (RENDERER_JS_URL.equals(url)) {
			return ASSET_RENDERER_JS;
		}
		return null;
	}

	/**
	 * WebView からのリクエストをインターセプトし、highlight.js 関連アセットを APK 内から返却する。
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
			Log.w(TAG, "Failed to load highlight.js asset: " + assetPath, e);
			return null;
		}
	}

	private static String getThemeVariables(boolean isDarkMode) {
		if (isDarkMode) {
			return "--fm-code-bg: #0d1117; "
					+ "--fm-code-header-bg: #161b22; "
					+ "--fm-code-border: #30363d; "
					+ "--fm-code-gutter-border: #21262d; "
					+ "--fm-code-fg: #e6edf3; "
					+ "--fm-code-muted: #8b949e; "
					+ "--fm-code-line-color: #6e7681; "
					+ "--fm-code-badge-bg: #21262d; "
					+ "--fm-code-badge-fg: #8b949e; "
					+ "--fm-code-btn-bg: #21262d; "
					+ "--fm-code-btn-hover: #30363d; "
					+ "--fm-code-btn-copied: #3fb950; "
					+ "--fm-code-btn-failed: #f85149; "
					+ "--fm-hljs-keyword: #ff7b72; "
					+ "--fm-hljs-title: #d2a8ff; "
					+ "--fm-hljs-attr: #79c0ff; "
					+ "--fm-hljs-string: #a5d6ff; "
					+ "--fm-hljs-builtin: #ffa657; "
					+ "--fm-hljs-comment: #8b949e; "
					+ "--fm-hljs-name: #7ee787; "
					+ "--fm-hljs-addition-fg: #aff5b4; "
					+ "--fm-hljs-addition-bg: #033a16; "
					+ "--fm-hljs-deletion-fg: #ffdcd7; "
					+ "--fm-hljs-deletion-bg: #67060c; "
					+ "--fm-hljs-section: #1f6feb;";
		}
		return "--fm-code-bg: #ffffff; "
				+ "--fm-code-header-bg: #f6f8fa; "
				+ "--fm-code-border: #d1d9e0; "
				+ "--fm-code-gutter-border: #eaeef2; "
				+ "--fm-code-fg: #1f2328; "
				+ "--fm-code-muted: #59636e; "
				+ "--fm-code-line-color: #656d76; "
				+ "--fm-code-badge-bg: #eaeef2; "
				+ "--fm-code-badge-fg: #59636e; "
				+ "--fm-code-btn-bg: #ffffff; "
				+ "--fm-code-btn-hover: #f3f4f6; "
				+ "--fm-code-btn-copied: #1a7f37; "
				+ "--fm-code-btn-failed: #cf222e; "
				+ "--fm-hljs-keyword: #cf222e; "
				+ "--fm-hljs-title: #8250df; "
				+ "--fm-hljs-attr: #0550ae; "
				+ "--fm-hljs-string: #0a3069; "
				+ "--fm-hljs-builtin: #953800; "
				+ "--fm-hljs-comment: #57606a; "
				+ "--fm-hljs-name: #116329; "
				+ "--fm-hljs-addition-fg: #116329; "
				+ "--fm-hljs-addition-bg: #dafbe1; "
				+ "--fm-hljs-deletion-fg: #82071e; "
				+ "--fm-hljs-deletion-bg: #ffebe9; "
				+ "--fm-hljs-section: #0550ae;";
	}

	/**
	 * コードブロック統一デザイン・インラインコード・GitHub Light/Dark シンタックス配色 CSS を返す。
	 *
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return 専用 CSS ルール文字列
	 */
	public static String getCodeBlockCss(boolean isDarkMode) {
		return ".fm-code-block, .fm-zenn-github { " + getThemeVariables(isDarkMode) + " } "
				+ ".fm-code-block.fm-code-theme-light, .fm-zenn-github.fm-code-theme-light { "
				+ getThemeVariables(false) + " } "
				+ ".fm-code-block.fm-code-theme-dark, .fm-zenn-github.fm-code-theme-dark { "
				+ getThemeVariables(true) + " } "
				+ ".fm-code-block { "
				+ "display: block !important; max-width: 100% !important; margin: 1.25em 0 !important; "
				+ "padding: 0 !important; border: 1px solid var(--fm-code-border) !important; "
				+ "border-radius: 8px !important; background: var(--fm-code-bg) !important; "
				+ "color: var(--fm-code-fg) !important; overflow: hidden !important; "
				+ "text-align: left !important; direction: ltr !important; "
				+ "box-sizing: border-box !important; box-shadow: 0 1px 2px rgba(0, 0, 0, 0.04) !important; } "
				+ ".fm-code-block .fm-code-header { "
				+ "display: flex !important; flex-direction: row !important; align-items: center !important; "
				+ "justify-content: space-between !important; gap: 8px !important; margin: 0 !important; "
				+ "padding: 7px 12px !important; background: var(--fm-code-header-bg) !important; "
				+ "border: 0 !important; border-bottom: 1px solid var(--fm-code-border) !important; "
				+ "text-align: left !important; box-sizing: border-box !important; min-height: 36px !important; } "
				+ ".fm-code-block .fm-code-meta { "
				+ "display: flex !important; flex-direction: row !important; align-items: center !important; "
				+ "gap: 8px !important; min-width: 0 !important; flex: 1 1 auto !important; } "
				+ ".fm-code-block .fm-code-filename { "
				+ "display: inline-block !important; min-width: 0 !important; overflow: hidden !important; "
				+ "text-overflow: ellipsis !important; white-space: nowrap !important; "
				+ "font-family: ui-monospace, SFMono-Regular, \"SF Mono\", Menlo, Consolas, \"Liberation Mono\", monospace !important; "
				+ "font-size: 12px !important; font-weight: 600 !important; line-height: 1.4 !important; "
				+ "color: var(--fm-code-fg) !important; } "
				+ ".fm-code-block .fm-code-lang { "
				+ "display: inline-block !important; flex: 0 0 auto !important; padding: 2px 8px !important; "
				+ "border-radius: 999px !important; background: var(--fm-code-badge-bg) !important; "
				+ "color: var(--fm-code-badge-fg) !important; "
				+ "font-family: system-ui, -apple-system, BlinkMacSystemFont, \"Segoe UI\", Roboto, sans-serif !important; "
				+ "font-size: 11px !important; font-weight: 600 !important; line-height: 1.3 !important; "
				+ "letter-spacing: 0.02em !important; } "
				+ ".fm-code-block .fm-code-lang:empty { display: none !important; } "
				+ ".fm-code-block .fm-code-copy { "
				+ "display: inline-flex !important; flex: 0 0 auto !important; align-items: center !important; "
				+ "gap: 5px !important; min-height: 28px !important; margin: 0 !important; padding: 4px 10px !important; "
				+ "border: 1px solid var(--fm-code-border) !important; border-radius: 6px !important; "
				+ "background: var(--fm-code-btn-bg) !important; color: var(--fm-code-muted) !important; "
				+ "font-family: system-ui, -apple-system, BlinkMacSystemFont, \"Segoe UI\", Roboto, sans-serif !important; "
				+ "font-size: 11px !important; font-weight: 600 !important; line-height: 1.2 !important; "
				+ "cursor: pointer !important; touch-action: manipulation !important; "
				+ "-webkit-tap-highlight-color: transparent !important; box-sizing: border-box !important; "
				+ "transition: background-color 0.15s ease, color 0.15s ease, border-color 0.15s ease !important; } "
				+ ".fm-code-block .fm-code-copy:hover { "
				+ "background: var(--fm-code-btn-hover) !important; color: var(--fm-code-fg) !important; } "
				+ ".fm-code-block .fm-code-copy.fm-code-copy--copied { "
				+ "color: var(--fm-code-btn-copied) !important; border-color: var(--fm-code-btn-copied) !important; } "
				+ ".fm-code-block .fm-code-copy.fm-code-copy--failed { "
				+ "color: var(--fm-code-btn-failed) !important; border-color: var(--fm-code-btn-failed) !important; } "
				+ ".fm-code-block .fm-code-copy-icon { "
				+ "display: inline-flex !important; align-items: center !important; justify-content: center !important; "
				+ "width: 14px !important; height: 14px !important; } "
				+ ".fm-code-block .fm-code-copy svg { "
				+ "width: 14px !important; height: 14px !important; display: block !important; flex: 0 0 auto !important; } "
				+ ".fm-code-block .fm-code-copy svg :empty { display: initial !important; } "
				+ ".fm-code-block .fm-code-copy-label { display: inline-block !important; } "
				+ ".fm-code-block .fm-code-body { "
				+ "display: block !important; margin: 0 !important; padding: 0 !important; "
				+ "background: var(--fm-code-bg) !important; } "
				+ ".fm-code-block .fm-code-pre { "
				+ "display: flex !important; flex-direction: row !important; flex-wrap: nowrap !important; "
				+ "align-items: flex-start !important; max-width: 100% !important; margin: 0 !important; "
				+ "padding: 12px 0 !important; border: 0 !important; border-radius: 0 !important; "
				+ "background: transparent !important; color: var(--fm-code-fg) !important; "
				+ "overflow-x: auto !important; overflow-y: hidden !important; -webkit-overflow-scrolling: touch !important; "
				+ "font-size: 13px !important; line-height: 21px !important; white-space: pre !important; "
				+ "word-break: normal !important; overflow-wrap: normal !important; word-wrap: normal !important; "
				+ "text-align: left !important; tab-size: 4 !important; box-sizing: border-box !important; } "
				+ ".fm-code-block .fm-code-lines { "
				+ "display: block !important; flex: 0 0 auto !important; width: auto !important; "
				+ "min-width: 2.8em !important; margin: 0 !important; padding: 0 12px !important; "
				+ "border: 0 !important; border-right: 1px solid var(--fm-code-gutter-border) !important; "
				+ "background: transparent !important; text-align: right !important; "
				+ "color: var(--fm-code-line-color) !important; "
				+ "font-family: ui-monospace, SFMono-Regular, \"SF Mono\", Menlo, Consolas, \"Liberation Mono\", monospace !important; "
				+ "font-size: 13px !important; line-height: 21px !important; white-space: normal !important; "
				+ "user-select: none !important; -webkit-user-select: none !important; pointer-events: none !important; "
				+ "box-sizing: border-box !important; } "
				+ ".fm-code-block .fm-code-lines > span { "
				+ "display: block !important; margin: 0 !important; padding: 0 !important; border: 0 !important; "
				+ "font-size: 13px !important; line-height: 21px !important; height: 21px !important; } "
				+ ".fm-code-block .fm-code-code { "
				+ "display: block !important; flex: 1 0 auto !important; min-width: 0 !important; "
				+ "margin: 0 !important; padding: 0 16px !important; border: 0 !important; border-radius: 0 !important; "
				+ "background: transparent !important; color: var(--fm-code-fg) !important; "
				+ "font-family: ui-monospace, SFMono-Regular, \"SF Mono\", Menlo, Consolas, \"Liberation Mono\", monospace !important; "
				+ "font-size: 13px !important; line-height: 21px !important; white-space: pre !important; "
				+ "word-break: normal !important; overflow-wrap: normal !important; word-wrap: normal !important; "
				+ "text-align: left !important; box-sizing: border-box !important; } "
				+ ".fm-code-block .hljs, .fm-zenn-github .hljs { "
				+ "color: var(--fm-code-fg) !important; background: transparent !important; } "
				+ ".fm-code-block .hljs-doctag, .fm-code-block .hljs-keyword, "
				+ ".fm-code-block .hljs-meta .hljs-keyword, .fm-code-block .hljs-template-tag, "
				+ ".fm-code-block .hljs-template-variable, .fm-code-block .hljs-type, "
				+ ".fm-code-block .hljs-variable.language_, "
				+ ".fm-zenn-github .hljs-doctag, .fm-zenn-github .hljs-keyword, "
				+ ".fm-zenn-github .hljs-meta .hljs-keyword, .fm-zenn-github .hljs-template-tag, "
				+ ".fm-zenn-github .hljs-template-variable, .fm-zenn-github .hljs-type, "
				+ ".fm-zenn-github .hljs-variable.language_ { color: var(--fm-hljs-keyword) !important; } "
				+ ".fm-code-block .hljs-title, .fm-code-block .hljs-title.class_, "
				+ ".fm-code-block .hljs-title.class_.inherited__, .fm-code-block .hljs-title.function_, "
				+ ".fm-zenn-github .hljs-title, .fm-zenn-github .hljs-title.class_, "
				+ ".fm-zenn-github .hljs-title.class_.inherited__, .fm-zenn-github .hljs-title.function_ { "
				+ "color: var(--fm-hljs-title) !important; } "
				+ ".fm-code-block .hljs-attr, .fm-code-block .hljs-attribute, .fm-code-block .hljs-literal, "
				+ ".fm-code-block .hljs-meta, .fm-code-block .hljs-number, .fm-code-block .hljs-operator, "
				+ ".fm-code-block .hljs-variable, .fm-code-block .hljs-selector-attr, "
				+ ".fm-code-block .hljs-selector-class, .fm-code-block .hljs-selector-id, "
				+ ".fm-zenn-github .hljs-attr, .fm-zenn-github .hljs-attribute, .fm-zenn-github .hljs-literal, "
				+ ".fm-zenn-github .hljs-meta, .fm-zenn-github .hljs-number, .fm-zenn-github .hljs-operator, "
				+ ".fm-zenn-github .hljs-variable, .fm-zenn-github .hljs-selector-attr, "
				+ ".fm-zenn-github .hljs-selector-class, .fm-zenn-github .hljs-selector-id { "
				+ "color: var(--fm-hljs-attr) !important; } "
				+ ".fm-code-block .hljs-regexp, .fm-code-block .hljs-string, .fm-code-block .hljs-meta .hljs-string, "
				+ ".fm-zenn-github .hljs-regexp, .fm-zenn-github .hljs-string, .fm-zenn-github .hljs-meta .hljs-string { "
				+ "color: var(--fm-hljs-string) !important; } "
				+ ".fm-code-block .hljs-built_in, .fm-code-block .hljs-symbol, "
				+ ".fm-zenn-github .hljs-built_in, .fm-zenn-github .hljs-symbol { "
				+ "color: var(--fm-hljs-builtin) !important; } "
				+ ".fm-code-block .hljs-comment, .fm-code-block .hljs-code, .fm-code-block .hljs-formula, "
				+ ".fm-zenn-github .hljs-comment, .fm-zenn-github .hljs-code, .fm-zenn-github .hljs-formula { "
				+ "color: var(--fm-hljs-comment) !important; } "
				+ ".fm-code-block .hljs-name, .fm-code-block .hljs-quote, "
				+ ".fm-code-block .hljs-selector-tag, .fm-code-block .hljs-selector-pseudo, "
				+ ".fm-zenn-github .hljs-name, .fm-zenn-github .hljs-quote, "
				+ ".fm-zenn-github .hljs-selector-tag, .fm-zenn-github .hljs-selector-pseudo { "
				+ "color: var(--fm-hljs-name) !important; } "
				+ ".fm-code-block .hljs-subst, .fm-zenn-github .hljs-subst { "
				+ "color: var(--fm-code-fg) !important; } "
				+ ".fm-code-block .hljs-section, .fm-zenn-github .hljs-section { "
				+ "color: var(--fm-hljs-section) !important; font-weight: 700 !important; } "
				+ ".fm-code-block .hljs-bullet, .fm-zenn-github .hljs-bullet { "
				+ "color: var(--fm-hljs-builtin) !important; } "
				+ ".fm-code-block .hljs-emphasis, .fm-zenn-github .hljs-emphasis { font-style: italic !important; } "
				+ ".fm-code-block .hljs-strong, .fm-zenn-github .hljs-strong { font-weight: 700 !important; } "
				+ ".fm-code-block .hljs-addition, .fm-zenn-github .hljs-addition { "
				+ "color: var(--fm-hljs-addition-fg) !important; background-color: var(--fm-hljs-addition-bg) !important; } "
				+ ".fm-code-block .hljs-deletion, .fm-zenn-github .hljs-deletion { "
				+ "color: var(--fm-hljs-deletion-fg) !important; background-color: var(--fm-hljs-deletion-bg) !important; } "
				+ ".fm-inline-code { "
				+ "padding: 0.15em 0.4em !important; margin: 0 0.08em !important; border-radius: 5px !important; "
				+ "font-family: ui-monospace, SFMono-Regular, \"SF Mono\", Menlo, Consolas, \"Liberation Mono\", monospace !important; "
				+ "font-size: 0.875em !important; line-height: 1.4 !important; "
				+ "overflow-wrap: anywhere !important; word-break: break-word !important; box-sizing: border-box !important; } "
				+ ".fm-inline-code.fm-code-theme-light { "
				+ "background: rgba(175, 184, 193, 0.22) !important; "
				+ "border: 1px solid rgba(209, 217, 224, 0.7) !important; color: #1f2328 !important; } "
				+ ".fm-inline-code.fm-code-theme-dark { "
				+ "background: rgba(110, 118, 129, 0.28) !important; "
				+ "border: 1px solid rgba(48, 54, 61, 0.9) !important; color: #e6edf3 !important; }";
	}

	/**
	 * コードブロック整形・highlight.js 遅延ロードスクリプトを読み込む script タグを返す。
	 *
	 * @param isDarkMode ダークモード表示の場合 true
	 * @return defer 属性付き script タグ文字列
	 */
	public static String buildScriptTag(boolean isDarkMode) {
		String theme = isDarkMode ? "dark" : "light";
		return "<script src=\"" + RENDERER_JS_URL + "\" data-code-theme=\"" + theme + "\" defer></script>";
	}
}
