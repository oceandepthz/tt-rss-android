package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 記事 HTML 内の MathJax 数式（正規化済み code.language-math*）の検出、および
 * 既存 DB 保存済み Qiita 記事（.it-MdContent / .mdContent-inner）の未変換数式正規化を行うクラス。
 */
public final class MathJaxArticleProcessor {

	/** スキップ対象のタグ名（Qiita 本家の options.skipHtmlTags および af_feedmod と一致）。 */
	private static final Set<String> SKIP_TAGS = new HashSet<>(Arrays.asList(
			"script",
			"noscript",
			"style",
			"textarea",
			"pre",
			"code",
			"a",
			"h1",
			"h2",
			"h3",
			"h4",
			"h5",
			"h6"
	));

	/** スキップ対象の CSS クラス名。 */
	private static final Set<String> SKIP_CLASSES = new HashSet<>(Arrays.asList(
			"tex2jax_ignore",
			"fm-math"
	));

	/**
	 * 前処理結果を保持する不変クラス。
	 */
	public static final class Result {
		private final String html;
		private final boolean hasMath;
		private final boolean hasDisplayMath;

		/**
		 * 前処理結果を生成する。
		 *
		 * @param html 前処理後の記事 HTML
		 * @param hasMath 数式描画対象（ブロックまたはインライン）が存在する場合 true
		 * @param hasDisplayMath ブロック数式（code.language-math）が存在する場合 true
		 */
		public Result(String html, boolean hasMath, boolean hasDisplayMath) {
			this.html = html;
			this.hasMath = hasMath;
			this.hasDisplayMath = hasDisplayMath;
		}

		/**
		 * 前処理後の記事 HTML を返す。
		 */
		public String getHtml() {
			return html;
		}

		/**
		 * MathJax 描画対象が存在するかを返す。
		 */
		public boolean hasMath() {
			return hasMath;
		}

		/**
		 * 横スクロールロック連携が必要なブロック数式（code.language-math）が存在するかを返す。
		 */
		public boolean hasDisplayMath() {
			return hasDisplayMath;
		}
	}

	private enum SegmentType {
		TEXT,
		BR
	}

	private static final class Segment {
		private final SegmentType type;
		private final String value;

		private Segment(SegmentType type, String value) {
			this.type = type;
			this.value = value;
		}

		private static Segment text(String value) {
			return new Segment(SegmentType.TEXT, value);
		}

		private static Segment br() {
			return new Segment(SegmentType.BR, "");
		}
	}

	private enum TokenType {
		TEXT,
		BR,
		DISPLAY,
		INLINE
	}

	private static final class Token {
		private final TokenType type;
		private final String value;

		private Token(TokenType type, String value) {
			this.type = type;
			this.value = value;
		}

		private static Token text(String value) {
			return new Token(TokenType.TEXT, value);
		}

		private static Token br() {
			return new Token(TokenType.BR, "");
		}

		private static Token display(String source) {
			return new Token(TokenType.DISPLAY, source);
		}

		private static Token inline(String source) {
			return new Token(TokenType.INLINE, source);
		}
	}

	private static final class Position {
		private final int seg;
		private final int pos;

		private Position(int seg, int pos) {
			this.seg = seg;
			this.pos = pos;
		}
	}

	private MathJaxArticleProcessor() {
	}

	/**
	 * 記事 HTML を検査し、既存 DB 保存済み Qiita 記事の未変換数式を正規化したうえで
	 * MathJax 描画対象（およびブロック数式）の有無を判定する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 前処理結果
	 */
	public static Result process(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return new Result(articleHtml == null ? "" : articleHtml, false, false);
		}

		// MathJax 関連キーワードが含まれない通常記事は Jsoup パースを行わず高速スキップする
		String lower = articleHtml.toLowerCase(Locale.ROOT);
		boolean maybeNormalized = lower.contains("language-math");
		boolean maybeLegacyQiita = lower.contains("it-mdcontent") || lower.contains("mdcontent-inner");

		if (!maybeNormalized && !maybeLegacyQiita) {
			return new Result(articleHtml, false, false);
		}
		if (!maybeNormalized && maybeLegacyQiita
				&& articleHtml.indexOf('$') == -1
				&& !lower.contains("data-lang")) {
			return new Result(articleHtml, false, false);
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		// <pre><code> 内の改行・インデントが自動整形で壊れるのを防ぐ
		doc.outputSettings().prettyPrint(false);
		Element body = doc.body();

		boolean modified = maybeLegacyQiita && normalizeLegacyQiitaMath(body);
		boolean hasDisplayMath = hasNonEmptyCode(body, "code.language-math");
		boolean hasInlineMath = hasNonEmptyCode(body, "code.language-math-inline");
		boolean hasMath = hasDisplayMath || hasInlineMath;

		String outHtml = modified ? body.html() : articleHtml;
		return new Result(outHtml, hasMath, hasDisplayMath);
	}

	/**
	 * 指定セレクタに一致する code 要素のうち、空白を除いた内容が非空のものが存在するか判定する。
	 */
	private static boolean hasNonEmptyCode(Element body, String selector) {
		for (Element el : body.select(selector)) {
			if (!el.wholeText().trim().isEmpty()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Qiita 記事コンテナ（.it-MdContent / .mdContent-inner）配下の未変換数式を正規化する。
	 */
	private static boolean normalizeLegacyQiitaMath(Element body) {
		List<Element> matched = new ArrayList<>(body.select(".it-MdContent, .mdContent-inner"));
		if (matched.isEmpty()) {
			return false;
		}

		// ネストしたコンテナ（例: .it-MdContent > .mdContent-inner）の重複走査を避ける
		Set<Element> matchedSet = new HashSet<>(matched);
		List<Element> roots = new ArrayList<>();
		for (Element candidate : matched) {
			if (!hasAncestorInSet(candidate, matchedSet)) {
				roots.add(candidate);
			}
		}

		boolean changed = false;
		for (Element root : roots) {
			if (normalizeCodeFrames(root)) {
				changed = true;
			}
			if (walkElement(root)) {
				changed = true;
			}
		}
		return changed;
	}

	private static boolean hasAncestorInSet(Element el, Set<Element> targets) {
		Element cur = el.parent();
		while (cur != null) {
			if (targets.contains(cur)) {
				return true;
			}
			cur = cur.parent();
		}
		return false;
	}

	/**
	 * <div class="code-frame" data-lang="math"> を .fm-math-display ブロックへ置換する。
	 */
	private static boolean normalizeCodeFrames(Element root) {
		List<Element> frames = new ArrayList<>(root.select("div.code-frame[data-lang=math]"));
		if (frames.isEmpty()) {
			return false;
		}

		boolean changed = false;
		for (Element frame : frames) {
			if (frame.parent() == null || hasSkippedAncestor(frame, root)) {
				continue;
			}
			Element sourceNode = frame.selectFirst("pre");
			if (sourceNode == null) {
				sourceNode = frame.selectFirst("code");
			}
			if (sourceNode == null) {
				continue;
			}
			String source = sourceNode.wholeText().trim();
			if (source.isEmpty()) {
				continue;
			}
			frame.replaceWith(createCodeFrameDisplayNode(source));
			changed = true;
		}
		return changed;
	}

	/**
	 * 要素を再帰走査し、連続する TextNode / <br> ランの数式デリミタを置換する。
	 */
	private static boolean walkElement(Element element) {
		if (shouldSkipElement(element)) {
			return false;
		}

		boolean changed = false;
		List<Node> children = new ArrayList<>(element.childNodes());
		int count = children.size();
		int i = 0;

		while (i < count) {
			Node node = children.get(i);
			if (isRunNode(node)) {
				List<Node> run = new ArrayList<>();
				while (i < count && isRunNode(children.get(i))) {
					run.add(children.get(i));
					i++;
				}
				boolean isFullContent = (run.size() == count);
				if (processRun(element, run, isFullContent)) {
					changed = true;
				}
				continue;
			}

			if (node instanceof Element && walkElement((Element) node)) {
				changed = true;
			}
			i++;
		}
		return changed;
	}

	/**
	 * 連続する TextNode / <br> ラン内の $$...$$ および $...$ を解析・置換する。
	 */
	private static boolean processRun(Element parent, List<Node> run, boolean isFullContent) {
		boolean hasDollar = false;
		List<Segment> segments = new ArrayList<>(run.size());

		for (Node node : run) {
			if (node instanceof TextNode) {
				String val = ((TextNode) node).getWholeText();
				if (!hasDollar && val.indexOf('$') != -1) {
					hasDollar = true;
				}
				segments.add(Segment.text(val));
			} else {
				segments.add(Segment.br());
			}
		}

		if (!hasDollar) {
			return false;
		}

		List<Token> tokens = tokenizeSegments(segments);
		int mathCount = 0;
		boolean hasDisplay = false;
		boolean hasInline = false;
		for (Token tok : tokens) {
			if (tok.type == TokenType.DISPLAY) {
				mathCount++;
				hasDisplay = true;
			} else if (tok.type == TokenType.INLINE) {
				mathCount++;
				hasInline = true;
			}
		}

		if (mathCount == 0) {
			return false;
		}

		// Qiita の $`...`$ 由来の属性なし <span>$...$</span> は二重 <span> を避ける
		if (isFullContent
				&& !hasDisplay
				&& hasInline
				&& mathCount == 1
				&& "span".equalsIgnoreCase(parent.tagName())
				&& parent.attributes().isEmpty()
				&& parent.parent() != null
				&& containsOnlySingleInlineMathAndWhitespace(tokens)) {
			String inlineSource = "";
			for (Token tok : tokens) {
				if (tok.type == TokenType.INLINE) {
					inlineSource = tok.value;
					break;
				}
			}
			parent.replaceWith(createInlineMathNode(inlineSource));
			return true;
		}

		// ブロック数式直前・直後の余分な単独 <br>（および空白のみテキスト）を整理する
		if (hasDisplay) {
			tokens = trimBrAroundDisplayMath(tokens);
		}

		Node anchor = run.get(0);
		if (anchor.parentNode() == null) {
			return false;
		}

		for (Token tok : tokens) {
			if (tok.type == TokenType.TEXT) {
				if (!tok.value.isEmpty()) {
					anchor.before(new TextNode(tok.value));
				}
			} else if (tok.type == TokenType.BR) {
				anchor.before(new Element("br"));
			} else if (tok.type == TokenType.DISPLAY) {
				anchor.before(createDisplayMathNode(tok.value));
			} else if (tok.type == TokenType.INLINE) {
				anchor.before(createInlineMathNode(tok.value));
			}
		}

		for (Node oldNode : run) {
			if (oldNode.parentNode() == parent) {
				oldNode.remove();
			}
		}

		return true;
	}

	/**
	 * テキスト / <br> セグメント列を通常テキスト・<br>・display・inline トークンへ分解する。
	 */
	private static List<Token> tokenizeSegments(List<Segment> segments) {
		List<Token> tokens = new ArrayList<>();
		int segCount = segments.size();
		int s = 0;
		int pos = 0;
		StringBuilder textBuf = new StringBuilder();

		while (s < segCount) {
			Segment seg = segments.get(s);
			if (seg.type == SegmentType.BR) {
				flushText(tokens, textBuf);
				tokens.add(Token.br());
				s++;
				pos = 0;
				continue;
			}

			String val = seg.value;
			int len = val.length();
			if (pos >= len) {
				s++;
				pos = 0;
				continue;
			}

			int dollarPos = val.indexOf('$', pos);
			if (dollarPos == -1) {
				textBuf.append(val, pos, len);
				s++;
				pos = 0;
				continue;
			}

			if (dollarPos > pos) {
				textBuf.append(val, pos, dollarPos);
				pos = dollarPos;
			}

			// 直前の連続バックスラッシュが奇数個ならエスケープされた $ として扱う
			if (isEscapedAt(val, pos)) {
				textBuf.append('$');
				pos++;
				continue;
			}

			// $$ ... $$（ブロック数式、<br> またぎ可）
			if (pos + 1 < len && val.charAt(pos + 1) == '$') {
				Position close = findClosingDisplayMath(segments, s, pos + 2);
				if (close == null) {
					// 閉じ $$ が無ければ 2 文字そのまま通常テキストとし、単一 $ 誤解釈を防ぐ
					textBuf.append("$$");
					pos += 2;
					continue;
				}

				String rawInner = extractRangeAsLatex(segments, s, pos + 2, close.seg, close.pos);
				String source = rawInner.trim();
				if (source.isEmpty()) {
					// 空白のみの $$ $$ は元のテキスト / <br> をそのまま残す
					flushText(tokens, textBuf);
					appendRawRangeAsTokens(tokens, segments, s, pos, close.seg, close.pos + 2);
				} else {
					flushText(tokens, textBuf);
					tokens.add(Token.display(source));
				}

				s = close.seg;
				pos = close.pos + 2;
				continue;
			}

			// $ ... $（インライン数式、同一テキストノード内かつ改行をまたがない）
			int closeInline = findClosingInlineMath(val, pos + 1);
			if (closeInline == -1) {
				textBuf.append('$');
				pos++;
				continue;
			}

			String rawInline = val.substring(pos + 1, closeInline);
			String sourceInline = rawInline.trim();
			if (sourceInline.isEmpty()) {
				textBuf.append(val, pos, closeInline + 1);
			} else {
				flushText(tokens, textBuf);
				tokens.add(Token.inline(sourceInline));
			}
			pos = closeInline + 1;
		}

		flushText(tokens, textBuf);
		return tokens;
	}

	private static void flushText(List<Token> tokens, StringBuilder textBuf) {
		if (textBuf.length() > 0) {
			tokens.add(Token.text(textBuf.toString()));
			textBuf.setLength(0);
		}
	}

	/**
	 * 同じラン内で閉じ $$ の位置（<br> またぎ可）を探す。
	 */
	private static Position findClosingDisplayMath(List<Segment> segments, int startSeg, int startPos) {
		int segCount = segments.size();
		int pos = startPos;

		for (int s = startSeg; s < segCount; s++) {
			Segment seg = segments.get(s);
			if (seg.type != SegmentType.TEXT) {
				pos = 0;
				continue;
			}

			String val = seg.value;
			int len = val.length();
			int search = pos;
			while (search < len) {
				int found = val.indexOf("$$", search);
				if (found == -1) {
					break;
				}
				if (!isEscapedAt(val, found)) {
					return new Position(s, found);
				}
				search = found + 1;
			}
			pos = 0;
		}
		return null;
	}

	/**
	 * 同一テキストノード内かつ改行をまたがない閉じ単一 $ を探す。
	 */
	private static int findClosingInlineMath(String val, int startPos) {
		int len = val.length();
		int i = startPos;
		while (i < len) {
			char ch = val.charAt(i);
			if (ch == '\n' || ch == '\r') {
				return -1;
			}
			if (ch == '$' && !isEscapedAt(val, i)) {
				// $$ が来た場合は単一インライン数式の終端とみなさずスキップ
				if (i + 1 < len && val.charAt(i + 1) == '$') {
					i += 2;
					continue;
				}
				return i;
			}
			i++;
		}
		return -1;
	}

	/**
	 * セグメント範囲を LaTeX ソース文字列へ変換する（<br> は \n に置換）。
	 */
	private static String extractRangeAsLatex(List<Segment> segments, int startSeg, int startPos, int endSeg, int endPos) {
		if (startSeg == endSeg) {
			return normalizeNewlines(segments.get(startSeg).value.substring(startPos, endPos));
		}

		StringBuilder out = new StringBuilder();
		boolean prevWasBr = false;
		for (int s = startSeg; s <= endSeg; s++) {
			Segment seg = segments.get(s);
			if (seg.type == SegmentType.BR) {
				out.append('\n');
				prevWasBr = true;
				continue;
			}

			String val = seg.value;
			String chunk;
			if (s == startSeg) {
				chunk = val.substring(startPos);
			} else if (s == endSeg) {
				chunk = val.substring(0, endPos);
			} else {
				chunk = val;
			}
			chunk = normalizeNewlines(chunk);
			// <br> 直後の HTML 整形用改行 1 つは重複させない
			if (prevWasBr && chunk.startsWith("\n")) {
				chunk = chunk.substring(1);
			}
			out.append(chunk);
			prevWasBr = false;
		}
		return out.toString();
	}

	private static String normalizeNewlines(String input) {
		if (input.indexOf('\r') == -1) {
			return input;
		}
		return input.replace("\r\n", "\n").replace('\r', '\n');
	}

	/**
	 * 空の $$ $$ 等を元のテキスト・<br> トークンのまま復元する。
	 */
	private static void appendRawRangeAsTokens(List<Token> tokens, List<Segment> segments,
			int startSeg, int startPos, int endSeg, int endPos) {
		if (startSeg == endSeg) {
			String val = segments.get(startSeg).value.substring(startPos, endPos);
			if (!val.isEmpty()) {
				tokens.add(Token.text(val));
			}
			return;
		}

		for (int s = startSeg; s <= endSeg; s++) {
			Segment seg = segments.get(s);
			if (seg.type == SegmentType.BR) {
				tokens.add(Token.br());
				continue;
			}
			String val;
			if (s == startSeg) {
				val = seg.value.substring(startPos);
			} else if (s == endSeg) {
				val = seg.value.substring(0, endPos);
			} else {
				val = seg.value;
			}
			if (!val.isEmpty()) {
				tokens.add(Token.text(val));
			}
		}
	}

	/**
	 * ブロック数式の直前・直後にある単独 <br>（および空白のみテキスト）を除去する。
	 */
	private static List<Token> trimBrAroundDisplayMath(List<Token> tokens) {
		int n = tokens.size();
		boolean[] removed = new boolean[n];

		for (int i = 0; i < n; i++) {
			if (tokens.get(i).type != TokenType.DISPLAY) {
				continue;
			}

			// 直前: 空白のみテキストを飛ばした先に <br> があれば 1 つだけ除去
			int prev = i - 1;
			while (prev >= 0 && tokens.get(prev).type == TokenType.TEXT
					&& isWhitespaceOnly(tokens.get(prev).value)) {
				prev--;
			}
			if (prev >= 0 && tokens.get(prev).type == TokenType.BR && !removed[prev]) {
				removed[prev] = true;
				for (int k = prev + 1; k < i; k++) {
					removed[k] = true;
				}
			}

			// 直後: 空白のみテキストを飛ばした先に <br> があれば 1 つだけ除去
			int next = i + 1;
			while (next < n && tokens.get(next).type == TokenType.TEXT
					&& isWhitespaceOnly(tokens.get(next).value)) {
				next++;
			}
			if (next < n && tokens.get(next).type == TokenType.BR && !removed[next]) {
				removed[next] = true;
				for (int k = i + 1; k < next; k++) {
					removed[k] = true;
				}
			}
		}

		List<Token> out = new ArrayList<>(n);
		for (int i = 0; i < n; i++) {
			if (!removed[i]) {
				out.add(tokens.get(i));
			}
		}
		return out;
	}

	private static boolean containsOnlySingleInlineMathAndWhitespace(List<Token> tokens) {
		int inlineCount = 0;
		for (Token tok : tokens) {
			if (tok.type == TokenType.INLINE) {
				inlineCount++;
				continue;
			}
			if (tok.type == TokenType.TEXT && isWhitespaceOnly(tok.value)) {
				continue;
			}
			return false;
		}
		return inlineCount == 1;
	}

	/**
	 * 指定位置の文字が直前の奇数個バックスラッシュでエスケープされているか判定する。
	 */
	private static boolean isEscapedAt(String text, int pos) {
		int bs = 0;
		int k = pos - 1;
		while (k >= 0 && text.charAt(k) == '\\') {
			bs++;
			k--;
		}
		return (bs % 2) == 1;
	}

	private static boolean isWhitespaceOnly(String text) {
		return text.trim().isEmpty();
	}

	private static boolean isRunNode(Node node) {
		if (node instanceof TextNode) {
			return true;
		}
		return node instanceof Element && "br".equalsIgnoreCase(((Element) node).tagName());
	}

	private static boolean shouldSkipElement(Element element) {
		String tag = element.tagName().toLowerCase(Locale.ROOT);
		if (SKIP_TAGS.contains(tag)) {
			return true;
		}
		return hasSkippedClass(element);
	}

	private static boolean hasSkippedAncestor(Element element, Element root) {
		Element cur = element.parent();
		while (cur != null) {
			if (shouldSkipElement(cur)) {
				return true;
			}
			if (cur == root) {
				break;
			}
			cur = cur.parent();
		}
		return false;
	}

	private static boolean hasSkippedClass(Element element) {
		for (String cls : element.classNames()) {
			if (SKIP_CLASSES.contains(cls)) {
				return true;
			}
		}
		return false;
	}

	private static Element createCodeFrameDisplayNode(String source) {
		Element wrapper = new Element("div").addClass("fm-math").addClass("fm-math-display");
		Element pre = wrapper.appendElement("pre");
		Element code = pre.appendElement("code").addClass("language-math");
		code.text(source);
		return wrapper;
	}

	private static Element createDisplayMathNode(String source) {
		Element wrapper = new Element("span").addClass("fm-math").addClass("fm-math-display");
		Element code = wrapper.appendElement("code").addClass("language-math");
		code.text(source);
		return wrapper;
	}

	private static Element createInlineMathNode(String source) {
		Element wrapper = new Element("span").addClass("fm-math").addClass("fm-math-inline");
		Element code = wrapper.appendElement("code").addClass("language-math-inline");
		code.text(source);
		return wrapper;
	}
}
