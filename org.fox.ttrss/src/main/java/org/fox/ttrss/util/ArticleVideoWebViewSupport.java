package org.fox.ttrss.util;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.util.Locale;

/**
 * 記事表示用 WebView に対して動画要素の検出・属性補完・Referrer ポリシーおよび CSS を提供する補助クラス。
 */
public final class ArticleVideoWebViewSupport {

	/**
	 * 動画前処理結果を保持する不変クラス。
	 */
	public static final class Result {
		private final String html;
		private final boolean hasVideo;

		/**
		 * 前処理結果を生成する。
		 *
		 * @param html 前処理後の記事 HTML
		 * @param hasVideo 動画要素（video）が存在する場合 true
		 */
		public Result(String html, boolean hasVideo) {
			this.html = html;
			this.hasVideo = hasVideo;
		}

		/**
		 * 前処理後の記事 HTML を返す。
		 */
		public String getHtml() {
			return html;
		}

		/**
		 * 記事内に動画要素（video）が存在するかを返す。
		 */
		public boolean hasVideo() {
			return hasVideo;
		}
	}

	private ArticleVideoWebViewSupport() {
	}

	/**
	 * 記事 HTML を走査し、video 要素の検出および再生・表示安定化のための属性補完を行う。
	 * 動画と同一記事内に混在する iframe に referrerpolicy が未指定の場合は、埋め込み再生保護のため補完する。
	 *
	 * @param articleHtml 元の記事 HTML
	 * @return 前処理結果
	 */
	public static Result process(String articleHtml) {
		if (articleHtml == null || articleHtml.isEmpty()) {
			return new Result(articleHtml == null ? "" : articleHtml, false);
		}

		// <video> を含まない通常記事は Jsoup パースを行わず高速スキップする
		if (!articleHtml.toLowerCase(Locale.ROOT).contains("<video")) {
			return new Result(articleHtml, false);
		}

		Document doc = Jsoup.parseBodyFragment(articleHtml);
		// <pre><code> 内の改行・インデントが自動整形で壊れるのを防ぐ
		doc.outputSettings().prettyPrint(false);
		Element body = doc.body();

		Elements videos = body.select("video");
		if (videos.isEmpty()) {
			return new Result(articleHtml, false);
		}

		boolean modified = false;
		for (Element video : videos) {
			if (!video.hasAttr("preload") || video.attr("preload").trim().isEmpty()) {
				video.attr("preload", "metadata");
				modified = true;
			}
			if (!video.hasAttr("playsinline")) {
				video.attr("playsinline", true);
				modified = true;
			}
		}

		// 記事単位で same-origin を指定する際、混在する外部埋め込み iframe の Referer 欠落エラーを防ぐ
		for (Element iframe : body.select("iframe")) {
			if (!iframe.hasAttr("referrerpolicy") || iframe.attr("referrerpolicy").trim().isEmpty()) {
				iframe.attr("referrerpolicy", "strict-origin-when-cross-origin");
				modified = true;
			}
		}

		return new Result(modified ? body.html() : articleHtml, true);
	}

	/**
	 * クロスオリジン動画 CDN への不要な Referer 送信を抑制するための meta タグを返す。
	 *
	 * @return referrer ポリシー指定の meta タグ文字列
	 */
	public static String buildReferrerMetaTag() {
		return "<meta name=\"referrer\" content=\"same-origin\">";
	}

	/**
	 * インライン固定高さによる縦長崩れ防止と背景視認性確保のための video 用 CSS を返す。
	 *
	 * @return video 要素向け CSS ルール文字列
	 */
	public static String getVideoCss() {
		return "video { max-width: 100% !important; height: auto !important; background-color: #000; }";
	}
}
