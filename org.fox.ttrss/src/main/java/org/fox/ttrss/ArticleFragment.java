package org.fox.ttrss;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.ContextMenu;
import android.view.ContextMenu.ContextMenuInfo;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebBackForwardList;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebView.HitTestResult;
import android.webkit.WebViewClient;
import android.widget.TextView;

import androidx.core.text.HtmlCompat;
import androidx.preference.PreferenceManager;

import org.fox.ttrss.types.Article;
import org.fox.ttrss.types.Attachment;
import org.fox.ttrss.util.AndFactoryWebViewSupport;
import org.fox.ttrss.util.ArticleImageWebViewSupport;
import org.fox.ttrss.util.ArticleVideoWebChromeClient;
import org.fox.ttrss.util.ArticleVideoWebViewSupport;
import org.fox.ttrss.util.CodeBlockWebViewSupport;
import org.fox.ttrss.util.ComicFuzWebViewSupport;
import org.fox.ttrss.util.ComiciWebViewSupport;
import org.fox.ttrss.util.DocswellWebViewSupport;
import org.fox.ttrss.util.EmbedIframeWebViewSupport;
import org.fox.ttrss.util.FanboxWebViewSupport;
import org.fox.ttrss.util.GanganOnlineWebViewSupport;
import org.fox.ttrss.util.GigaViewerWebViewSupport;
import org.fox.ttrss.util.GorakuwebWebViewSupport;
import org.fox.ttrss.util.HatebuWebViewSupport;
import org.fox.ttrss.util.MathJaxArticleProcessor;
import org.fox.ttrss.util.MathJaxWebViewSupport;
import org.fox.ttrss.util.MermaidArticleProcessor;
import org.fox.ttrss.util.MermaidFullscreenDialog;
import org.fox.ttrss.util.MermaidWebViewSupport;
import org.fox.ttrss.util.NewsdigVideoWebViewSupport;
import org.fox.ttrss.util.NicoMangaWebViewSupport;
import org.fox.ttrss.util.NitterWebViewSupport;
import org.fox.ttrss.util.RedditEmbedWebViewSupport;
import org.fox.ttrss.util.RefererImageProxyWebViewSupport;
import org.fox.ttrss.util.ShincomiWebViewSupport;
import org.fox.ttrss.util.ShogakukanWebViewSupport;
import org.fox.ttrss.util.SiteSpecificCssWebViewSupport;
import org.fox.ttrss.util.SiteSvgCleanupWebViewSupport;
import org.fox.ttrss.util.SocialAndLinkCardWebViewSupport;
import org.fox.ttrss.util.SpeakerDeckWebViewSupport;
import org.fox.ttrss.util.TweetEmbedWebViewSupport;
import org.fox.ttrss.util.YahooVideoWebViewSupport;
import org.fox.ttrss.util.YanmagaWebViewSupport;
import org.fox.ttrss.util.YnjnWebViewSupport;
import org.fox.ttrss.util.ZennArticleWebViewSupport;
import org.fox.ttrss.util.ZennGitHubWebViewSupport;

import java.lang.ref.WeakReference;
import java.net.MalformedURLException;
import java.net.URL;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

// TODO: add ability to update already rendered contents from article somehow (to refresh note, etc)
public class ArticleFragment extends androidx.fragment.app.Fragment {
    private static final String TAG = ArticleFragment.class.getSimpleName();
    private static final Pattern IMAGE_TAG_PATTERN = Pattern.compile(".*?<img[^>+].*?");

    private SharedPreferences m_prefs;
    protected Article m_article;
    private DetailActivity m_activity;
    private WebView m_web;
    private ArticleVideoWebChromeClient m_webChromeClient;
    private Dialog m_mermaidFullscreenDialog;
    private final AtomicReference<ComiciWebViewSupport.Session> m_comiciSession = new AtomicReference<>();
    private final AtomicReference<AndFactoryWebViewSupport.Session> m_andFactorySession = new AtomicReference<>();
    private final AtomicReference<YanmagaWebViewSupport.Session> m_yanmagaSession = new AtomicReference<>();
    private final AtomicReference<ShogakukanWebViewSupport.Session> m_shogakukanSession = new AtomicReference<>();
    private final AtomicReference<GorakuwebWebViewSupport.Session> m_gorakuwebSession = new AtomicReference<>();
    private final AtomicReference<ComicFuzWebViewSupport.Session> m_comicFuzSession = new AtomicReference<>();
    private final AtomicReference<NicoMangaWebViewSupport.Session> m_nicoMangaSession = new AtomicReference<>();
    private final AtomicReference<NewsdigVideoWebViewSupport.Session> m_newsdigVideoSession = new AtomicReference<>();
    private final AtomicReference<RefererImageProxyWebViewSupport.Session> m_refererImageProxySession = new AtomicReference<>();
    //protected View m_fab;
    protected int m_articleFontSize;
    protected int m_articleSmallFontSize;

    public void initialize(Article article) {
        m_article = article;
    }

    @Override
    public void onCreateContextMenu(ContextMenu menu, View v,
                                    ContextMenuInfo menuInfo) {

        if (v.getId() == R.id.article_content) {
            HitTestResult result = ((WebView) v).getHitTestResult();

            if (result.getType() == HitTestResult.IMAGE_TYPE || result.getType() == HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                String imageUrl = RefererImageProxyWebViewSupport.resolveOriginalUrl(
                        m_refererImageProxySession.get(), result.getExtra());

                menu.setHeaderTitle(imageUrl);
                getActivity().getMenuInflater().inflate(R.menu.content_gallery_entry, menu);

                /* FIXME I have no idea how to do this correctly ;( */

                m_activity.setLastContentImageHitTestUrl(imageUrl);

            } else {
                menu.setHeaderTitle(m_article.title);
                getActivity().getMenuInflater().inflate(R.menu.context_article_link, menu);
            }
        } else {
            menu.setHeaderTitle(m_article.title);
            getActivity().getMenuInflater().inflate(R.menu.context_article_link, menu);
        }

        super.onCreateContextMenu(menu, v, menuInfo);

    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (savedInstanceState != null) {
            int articleId = savedInstanceState.getInt("m_articleId");

            m_article = Application.getArticlesModel().getById(articleId);
        }
    }

    @SuppressLint({"NewApi", "SimpleDateFormat"})
    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, final Bundle savedInstanceState) {

        final View view = inflater.inflate(R.layout.fragment_article, container, false);

        // couldn't reinitialize state properly, might as well bail out
        if (m_article == null) {
            m_activity.finish();
            return view;
        }

        m_articleFontSize = m_prefs.getInt("article_font_size_sp_int", 16);
        m_articleSmallFontSize = Math.max(10, Math.min(18, m_articleFontSize - 2));

        TextView title = view.findViewById(R.id.title);

        if (title != null) {

            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, Math.min(21, m_articleFontSize + 3));

            String titleStr;

            if (m_article.title.length() > 200)
                titleStr = m_article.title.substring(0, 200) + "...";
            else
                titleStr = m_article.title;

            title.setText(HtmlCompat.fromHtml(titleStr, HtmlCompat.FROM_HTML_MODE_LEGACY));
            //title.setPaintFlags(title.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
            title.setOnClickListener(v -> {
                try {
                    m_activity.openUri(Uri.parse(m_article.link));
                } catch (Exception e) {
                    e.printStackTrace();
                    m_activity.toast(R.string.error_other_error);
                }
            });

        }

        TextView comments = view.findViewById(R.id.comments);

        if (comments != null) {
            if (m_activity.getApiLevel() >= 4 && m_article.comments_count > 0) {
                comments.setTextSize(TypedValue.COMPLEX_UNIT_SP, m_articleSmallFontSize);

                String commentsTitle = getResources().getQuantityString(R.plurals.article_comments, m_article.comments_count, m_article.comments_count);
                comments.setText(commentsTitle);

                //comments.setPaintFlags(title.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
                comments.setOnClickListener(v -> {
                    try {
                        String url = (m_article.comments_link != null && !m_article.comments_link.isEmpty()) ?
                                m_article.comments_link : m_article.link;

                        m_activity.openUri(Uri.parse(url));
                    } catch (Exception e) {
                        e.printStackTrace();
                        m_activity.toast(R.string.error_other_error);
                    }
                });

            } else {
                comments.setVisibility(View.GONE);
            }
        }

        TextView linkHost = view.findViewById(R.id.link_host);

        if (linkHost != null) {
            if (m_article.isHostDistinct()) {
                linkHost.setText(m_article.getLinkHost());
                linkHost.setVisibility(View.VISIBLE);
            } else {
                linkHost.setVisibility(View.GONE);
            }
        }

        TextView note = view.findViewById(R.id.note);
        View noteContainer = view.findViewById(R.id.note_container);

        if (note != null && noteContainer != null) {
            if (!m_article.note.isEmpty()) {
                note.setTextSize(TypedValue.COMPLEX_UNIT_SP, m_articleSmallFontSize);
                note.setText(m_article.note);
                noteContainer.setVisibility(View.VISIBLE);
            } else {
                noteContainer.setVisibility(View.GONE);
            }

            note.setOnClickListener(view1 -> m_activity.editArticleNote(m_article));
        }

        TextView dv = view.findViewById(R.id.date);

        if (dv != null) {
            dv.setTextSize(TypedValue.COMPLEX_UNIT_SP, m_articleSmallFontSize);

            Date d = new Date(m_article.updated * 1000L);
            long half_a_year_ago = System.currentTimeMillis() / 1000L - 182 * 24 * 60 * 60;
            DateFormat df;
            if (m_article.updated < half_a_year_ago)
                df = new SimpleDateFormat("MMM dd, yyyy");
            else
                df = new SimpleDateFormat("MMM dd, HH:mm");
            dv.setText(df.format(d));
        }

        TextView tagv = view.findViewById(R.id.tags);

        if (tagv != null) {
            tagv.setTextSize(TypedValue.COMPLEX_UNIT_SP, m_articleSmallFontSize);

            if (m_article.feed_title != null) {
                String fTitle = m_article.feed_title;

                if (m_article.author != null && !m_article.author.isEmpty()) {
                    fTitle += " (" + getString(R.string.author_formatted, m_article.author) + ")";
                }

                tagv.setText(fTitle);
            } else if (m_article.tags != null) {
                tagv.setText(String.join(", ", m_article.tags));
            } else {
                tagv.setVisibility(View.GONE);
            }
        }

        m_web = view.findViewById(R.id.article_content);

        final Context appContext = requireContext().getApplicationContext();

        m_web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                WebResourceResponse response = MermaidWebViewSupport.interceptRequest(appContext, request);
                if (response != null) {
                    return response;
                }
                response = MathJaxWebViewSupport.interceptRequest(appContext, request);
                if (response != null) {
                    return response;
                }
                response = GigaViewerWebViewSupport.interceptRequest(appContext, request);
                if (response != null) {
                    return response;
                }
                response = YnjnWebViewSupport.interceptRequest(appContext, request);
                if (response != null) {
                    return response;
                }
                response = ComiciWebViewSupport.interceptRequest(appContext, m_comiciSession.get(), request);
                if (response != null) {
                    return response;
                }
                response = AndFactoryWebViewSupport.interceptRequest(appContext, m_andFactorySession.get(), request);
                if (response != null) {
                    return response;
                }
                response = YanmagaWebViewSupport.interceptRequest(appContext, m_yanmagaSession.get(), request);
                if (response != null) {
                    return response;
                }
                response = ShogakukanWebViewSupport.interceptRequest(appContext, m_shogakukanSession.get(), request);
                if (response != null) {
                    return response;
                }
                response = GorakuwebWebViewSupport.interceptRequest(appContext, m_gorakuwebSession.get(), request);
                if (response != null) {
                    return response;
                }
                response = ComicFuzWebViewSupport.interceptRequest(appContext, m_comicFuzSession.get(), request);
                if (response != null) {
                    return response;
                }
                response = NicoMangaWebViewSupport.interceptRequest(appContext, m_nicoMangaSession.get(), request);
                if (response != null) {
                    return response;
                }
                response = NewsdigVideoWebViewSupport.interceptRequest(appContext, m_newsdigVideoSession.get(), request);
                if (response != null) {
                    return response;
                }
                response = YahooVideoWebViewSupport.interceptRequest(appContext, request);
                if (response != null) {
                    return response;
                }
                response = ZennGitHubWebViewSupport.interceptRequest(appContext, request);
                if (response != null) {
                    return response;
                }
                response = CodeBlockWebViewSupport.interceptRequest(appContext, request);
                if (response != null) {
                    return response;
                }
                response = NitterWebViewSupport.interceptRequest(appContext, request);
                if (response != null) {
                    return response;
                }
                response = RefererImageProxyWebViewSupport.interceptRequest(m_refererImageProxySession.get(), request);
                if (response != null) {
                    return response;
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) {
                    return false;
                }

                try {
                    m_activity.openUri(request.getUrl());

                    return true;

                } catch (Exception e) {
                    e.printStackTrace();
                }

                return false;
            }

            @Override
            public void onScaleChanged(WebView view, float oldScale, float newScale) {
                super.onScaleChanged(view, oldScale, newScale);
                if (m_web instanceof ZoomableNestedScrollWebView) {
                    ((ZoomableNestedScrollWebView) m_web).setCurrentScale(newScale);
                }
            }
        });

        m_webChromeClient = new ArticleVideoWebChromeClient(this);
        m_web.setWebChromeClient(m_webChromeClient);

        m_web.setOnLongClickListener(v -> {
            HitTestResult result = ((WebView) v).getHitTestResult();

            if (result.getType() == HitTestResult.IMAGE_TYPE || result.getType() == HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                registerForContextMenu(m_web);
                m_activity.openContextMenu(m_web);
                unregisterForContextMenu(m_web);
                return true;
            } else {
                return false;
            }
        });

        renderContent(savedInstanceState);

        return view;
    }

    /**
     * Mermaid 図および横スクロール可能なコードブロックの横スクロール抑止・全画面ズーム表示を起動するための最小限の JS ブリッジ。
     */
    private static final class MermaidJsBridge {
        private final WeakReference<WebView> webViewRef;
        private final WeakReference<ArticleFragment> fragmentRef;
        private final boolean fullscreenEnabled;
        private final boolean codeCopyEnabled;

        MermaidJsBridge(WebView webView, ArticleFragment fragment, boolean fullscreenEnabled, boolean codeCopyEnabled) {
            this.webViewRef = new WeakReference<>(webView);
            this.fragmentRef = new WeakReference<>(fragment);
            this.fullscreenEnabled = fullscreenEnabled;
            this.codeCopyEnabled = codeCopyEnabled;
        }

        @JavascriptInterface
        public void setHorizontalScrollLocked(boolean locked) {
            WebView webView = webViewRef.get();
            if (webView != null) {
                webView.post(() -> {
                    WebView target = webViewRef.get();
                    if (target instanceof ZoomableNestedScrollWebView) {
                        ((ZoomableNestedScrollWebView) target).setHorizontalScrollLocked(locked);
                    }
                });
            }
        }

        @JavascriptInterface
        public void openFullscreen(String svgMarkup) {
            if (!fullscreenEnabled) {
                return;
            }
            WebView webView = webViewRef.get();
            if (webView != null) {
                webView.post(() -> {
                    ArticleFragment fragment = fragmentRef.get();
                    if (fragment != null && fragment.isAdded()) {
                        fragment.showMermaidFullscreen(svgMarkup);
                    }
                });
            }
        }

        @JavascriptInterface
        public boolean copyCodeText(String text) {
            if (!codeCopyEnabled
                    || text == null
                    || text.isEmpty()
                    || text.length() > CodeBlockWebViewSupport.MAX_CLIPBOARD_TEXT_LENGTH) {
                return false;
            }
            WebView webView = webViewRef.get();
            if (webView == null) {
                return false;
            }
            Context appContext = webView.getContext().getApplicationContext();
            return webView.post(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) appContext.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("code", text));
                    }
                } catch (RuntimeException e) {
                    Log.w(TAG, "Failed to copy code text to clipboard", e);
                }
            });
        }
    }

    private void showMermaidFullscreen(String svgMarkup) {
        if (m_mermaidFullscreenDialog != null && m_mermaidFullscreenDialog.isShowing()) {
            m_mermaidFullscreenDialog.dismiss();
        }
        m_mermaidFullscreenDialog = MermaidFullscreenDialog.show(getActivity(), svgMarkup);
    }

    @SuppressLint("SetJavaScriptEnabled")
    protected void renderContent(Bundle savedInstanceState) {
        if (!isAdded() || m_web == null) return;

        Log.d(TAG, "renderContent: " + m_article.title);

        WebSettings ws = m_web.getSettings();
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);

        TypedValue tvTextColor = new TypedValue();
        getActivity().getTheme().resolveAttribute(R.attr.colorOnSurface, tvTextColor, true);

        String textColor = String.format("#%06X", (0xFFFFFF & tvTextColor.data));

        String cssOverride = "body { color : " + textColor + "; }";

        TypedValue tvColorPrimary = new TypedValue();
        getActivity().getTheme().resolveAttribute(R.attr.colorPrimary, tvColorPrimary, true);

        String linkHexColor = String.format("#%06X", (0xFFFFFF & tvColorPrimary.data));
        cssOverride += " a:link {color: " + linkHexColor + ";} a:visited { color: " + linkHexColor + ";}";

        String articleContent = m_article.content;

        boolean mermaidPrefEnabled = m_prefs.getBoolean("article_mermaid_enabled", true);
        MermaidArticleProcessor.Result mermaidResult = mermaidPrefEnabled
                ? MermaidArticleProcessor.process(articleContent)
                : new MermaidArticleProcessor.Result(articleContent == null ? "" : articleContent, false);
        articleContent = mermaidResult.getHtml();
        boolean mermaidActive = mermaidResult.hasMermaid();

        boolean mathJaxPrefEnabled = m_prefs.getBoolean("article_mathjax_enabled", true);
        MathJaxArticleProcessor.Result mathJaxResult = mathJaxPrefEnabled
                ? MathJaxArticleProcessor.process(articleContent)
                : new MathJaxArticleProcessor.Result(articleContent == null ? "" : articleContent, false, false);
        articleContent = mathJaxResult.getHtml();
        boolean mathJaxActive = mathJaxResult.hasMath();
        boolean mathJaxDisplayActive = mathJaxResult.hasDisplayMath();

        GigaViewerWebViewSupport.Detection gigaViewerDetection =
                GigaViewerWebViewSupport.detect(articleContent);
        boolean gigaViewerEpisode = gigaViewerDetection.hasEpisodeMarkup();
        boolean gigaViewerScrambleActive = gigaViewerDetection.hasBakuScramble();

        YnjnWebViewSupport.Detection ynjnDetection =
                YnjnWebViewSupport.detect(articleContent);
        boolean ynjnEpisode = ynjnDetection.hasEpisodeMarkup();
        boolean ynjnScrambleActive = ynjnDetection.hasGrid4x4Scramble();

        ComiciWebViewSupport.Detection comiciDetection =
                ComiciWebViewSupport.detect(articleContent);
        boolean comiciEpisode = comiciDetection.hasEpisodeMarkup();
        boolean comiciActive = comiciDetection.hasViewerPlaceholder();
        ComiciWebViewSupport.Session nextComiciSession = comiciActive
                ? ComiciWebViewSupport.Session.create(comiciDetection)
                : null;
        ComiciWebViewSupport.Session prevComiciSession =
                m_comiciSession.getAndSet(nextComiciSession);
        if (prevComiciSession != null) {
            prevComiciSession.close();
        }

        AndFactoryWebViewSupport.Detection andFactoryDetection =
                AndFactoryWebViewSupport.detect(articleContent);
        boolean andFactoryEpisode = andFactoryDetection.hasEpisodeMarkup();
        boolean andFactoryActive = andFactoryDetection.hasViewerPlaceholder();
        AndFactoryWebViewSupport.Session nextAndFactorySession = andFactoryActive
                ? AndFactoryWebViewSupport.Session.create(andFactoryDetection)
                : null;
        AndFactoryWebViewSupport.Session prevAndFactorySession =
                m_andFactorySession.getAndSet(nextAndFactorySession);
        if (prevAndFactorySession != null) {
            prevAndFactorySession.close();
        }

        YanmagaWebViewSupport.Detection yanmagaDetection =
                YanmagaWebViewSupport.detect(articleContent);
        boolean yanmagaEpisode = yanmagaDetection.hasEpisodeMarkup();
        boolean yanmagaActive = yanmagaDetection.hasViewerPlaceholder();
        YanmagaWebViewSupport.Session nextYanmagaSession = yanmagaActive
                ? YanmagaWebViewSupport.Session.create(yanmagaDetection)
                : null;
        YanmagaWebViewSupport.Session prevYanmagaSession =
                m_yanmagaSession.getAndSet(nextYanmagaSession);
        if (prevYanmagaSession != null) {
            prevYanmagaSession.close();
        }

        ShogakukanWebViewSupport.Detection shogakukanDetection =
                ShogakukanWebViewSupport.detect(articleContent);
        boolean shogakukanEpisode = shogakukanDetection.hasEpisodeMarkup();
        boolean shogakukanActive = shogakukanDetection.hasViewerPlaceholder();
        ShogakukanWebViewSupport.Session nextShogakukanSession = shogakukanActive
                ? ShogakukanWebViewSupport.Session.create(shogakukanDetection)
                : null;
        ShogakukanWebViewSupport.Session prevShogakukanSession =
                m_shogakukanSession.getAndSet(nextShogakukanSession);
        if (prevShogakukanSession != null) {
            prevShogakukanSession.close();
        }

        GorakuwebWebViewSupport.Detection gorakuwebDetection =
                GorakuwebWebViewSupport.detect(articleContent);
        boolean gorakuwebEpisode = gorakuwebDetection.hasEpisodeMarkup();
        boolean gorakuwebActive = gorakuwebDetection.hasViewerPlaceholder();
        GorakuwebWebViewSupport.Session nextGorakuwebSession = gorakuwebActive
                ? GorakuwebWebViewSupport.Session.create(gorakuwebDetection)
                : null;
        GorakuwebWebViewSupport.Session prevGorakuwebSession =
                m_gorakuwebSession.getAndSet(nextGorakuwebSession);
        if (prevGorakuwebSession != null) {
            prevGorakuwebSession.close();
        }

        ComicFuzWebViewSupport.Detection comicFuzDetection =
                ComicFuzWebViewSupport.detect(articleContent);
        boolean comicFuzEpisode = comicFuzDetection.hasEpisodeMarkup();
        boolean comicFuzActive = comicFuzDetection.hasViewerPlaceholder();
        ComicFuzWebViewSupport.Session nextComicFuzSession = comicFuzActive
                ? ComicFuzWebViewSupport.Session.create(comicFuzDetection)
                : null;
        ComicFuzWebViewSupport.Session prevComicFuzSession =
                m_comicFuzSession.getAndSet(nextComicFuzSession);
        if (prevComicFuzSession != null) {
            prevComicFuzSession.close();
        }

        NicoMangaWebViewSupport.Detection nicoMangaDetection =
                NicoMangaWebViewSupport.detect(articleContent);
        boolean nicoMangaEpisode = nicoMangaDetection.hasEpisodeMarkup();
        boolean nicoMangaActive = nicoMangaDetection.hasViewerPlaceholder();
        NicoMangaWebViewSupport.Session nextNicoMangaSession = nicoMangaActive
                ? NicoMangaWebViewSupport.Session.create(nicoMangaDetection)
                : null;
        NicoMangaWebViewSupport.Session prevNicoMangaSession =
                m_nicoMangaSession.getAndSet(nextNicoMangaSession);
        if (prevNicoMangaSession != null) {
            prevNicoMangaSession.close();
        }

        NewsdigVideoWebViewSupport.ProcessResult newsdigResult =
                NewsdigVideoWebViewSupport.process(articleContent);
        articleContent = newsdigResult.getHtml();
        NewsdigVideoWebViewSupport.Detection newsdigDetection = newsdigResult.getDetection();
        boolean newsdigVideoMarkup = newsdigDetection.hasVideoMarkup();
        boolean newsdigVideoActive = newsdigDetection.hasActivePlayer();
        NewsdigVideoWebViewSupport.Session nextNewsdigVideoSession = newsdigVideoActive
                ? NewsdigVideoWebViewSupport.Session.create(newsdigDetection)
                : null;
        NewsdigVideoWebViewSupport.Session prevNewsdigVideoSession =
                m_newsdigVideoSession.getAndSet(nextNewsdigVideoSession);
        if (prevNewsdigVideoSession != null) {
            prevNewsdigVideoSession.close();
        }

        YahooVideoWebViewSupport.Detection yahooVideoDetection =
                YahooVideoWebViewSupport.detect(articleContent);
        boolean yahooVideoMarkup = yahooVideoDetection.hasVideoMarkup();
        boolean yahooVideoActive = yahooVideoDetection.hasActivePlayer();

        ArticleVideoWebViewSupport.Result videoResult =
                ArticleVideoWebViewSupport.process(articleContent);
        articleContent = videoResult.getHtml();
        boolean hasVideo = videoResult.hasVideo();
        boolean hasNitterContent = NitterWebViewSupport.hasNitterContent(articleContent);
        boolean hasFanboxPost = FanboxWebViewSupport.hasFanboxPost(articleContent);
        boolean hasSpeakerDeck = SpeakerDeckWebViewSupport.hasSpeakerDeck(articleContent);
        boolean hasDocswell = DocswellWebViewSupport.hasDocswellDeck(articleContent);
        boolean hasGanganOnlineEpisode = GanganOnlineWebViewSupport.hasGanganOnlineEpisode(articleContent);
        boolean hasShincomiEpisode = ShincomiWebViewSupport.hasShincomiEpisode(articleContent);

        ZennGitHubWebViewSupport.Result zennGitHubResult =
                ZennGitHubWebViewSupport.process(articleContent);
        articleContent = zennGitHubResult.getHtml();
        boolean hasZennGitHub = zennGitHubResult.hasZennGitHub();
        boolean zennGitHubScrollActive = zennGitHubResult.hasScrollableCode();

        boolean codeHighlightPrefEnabled = m_prefs.getBoolean("article_code_highlight_enabled", true);
        CodeBlockWebViewSupport.Detection codeBlockDetection = codeHighlightPrefEnabled
                ? CodeBlockWebViewSupport.detect(articleContent)
                : CodeBlockWebViewSupport.Detection.empty();
        boolean codeBlockActive = codeBlockDetection.hasAnyCode();
        boolean codeBlockHasBlock = codeBlockDetection.hasCodeBlock();

        RedditEmbedWebViewSupport.Result redditEmbedResult =
                RedditEmbedWebViewSupport.process(articleContent);
        articleContent = redditEmbedResult.getHtml();
        boolean hasRedditEmbed = redditEmbedResult.hasRedditEmbed();
        boolean hasTweetEmbed = TweetEmbedWebViewSupport.hasTweetEmbed(articleContent);

        boolean hasEmbedIframe = EmbedIframeWebViewSupport.hasEmbedIframe(articleContent);

        // 主要・個別サイトの移行スタイルは JS 設定 OFF のままオンデマンド注入する（internalJsActive には含めない）
        SiteSpecificCssWebViewSupport.Detection siteSpecificCssDetection =
                SiteSpecificCssWebViewSupport.detect(articleContent);
        SiteSvgCleanupWebViewSupport.Detection siteSvgCleanupDetection =
                SiteSvgCleanupWebViewSupport.detect(articleContent);
        SocialAndLinkCardWebViewSupport.Detection socialAndLinkCardDetection =
                SocialAndLinkCardWebViewSupport.detect(articleContent);
        // Zenn 記事のトピックタグ・Publication ヘッダ・著者カードは JS 設定 OFF のままオンデマンド注入する（internalJsActive には含めない）
        ZennArticleWebViewSupport.Detection zennArticleDetection =
                ZennArticleWebViewSupport.detect(articleContent);
        HatebuWebViewSupport.Detection hatebuDetection =
                HatebuWebViewSupport.detect(articleContent);

        // Referer 必須画像は JS 設定 OFF のまま仮想ホスト経由で中継する（internalJsActive には含めない）
        RefererImageProxyWebViewSupport.ProcessResult refererImageProxyResult =
                RefererImageProxyWebViewSupport.process(articleContent);
        articleContent = refererImageProxyResult.getHtml();
        boolean refererImageProxyActive = refererImageProxyResult.hasProxiedImages();
        RefererImageProxyWebViewSupport.Session nextRefererImageProxySession = refererImageProxyActive
                ? RefererImageProxyWebViewSupport.Session.create(refererImageProxyResult)
                : null;

        boolean userJsEnabled = m_prefs.getBoolean("article_javascript_enabled", false);
        boolean internalJsActive = mermaidActive || mathJaxActive || gigaViewerScrambleActive || ynjnScrambleActive || comiciActive || andFactoryActive || yanmagaActive || shogakukanActive || gorakuwebActive || comicFuzActive || nicoMangaActive || newsdigVideoActive || yahooVideoActive || zennGitHubScrollActive || codeBlockActive;
        ws.setJavaScriptEnabled(userJsEnabled || internalJsActive);

        if (mermaidActive || zennGitHubScrollActive || mathJaxDisplayActive || codeBlockHasBlock) {
            m_web.addJavascriptInterface(
                    new MermaidJsBridge(m_web, this, mermaidActive, codeBlockHasBlock),
                    MermaidWebViewSupport.JS_BRIDGE_NAME);
        } else {
            m_web.removeJavascriptInterface(MermaidWebViewSupport.JS_BRIDGE_NAME);
        }

        m_web.setBackgroundColor(Color.TRANSPARENT);

        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        ws.setMediaPlaybackRequiresUserGesture(true);

        if (m_prefs.getBoolean("justify_article_text", true)) {
            cssOverride += "body { text-align : justify; } ";
        }

        cssOverride += " blockquote { border-left: 5px solid gray; padding-left: 10px; margin-left: 0; margin-right: 0; }";

        boolean isDarkMode = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;

        if (mermaidActive) {
            cssOverride += " " + MermaidWebViewSupport.getMermaidCss();
        }
        if (mathJaxActive) {
            cssOverride += " " + MathJaxWebViewSupport.getMathJaxCss();
        }
        if (gigaViewerEpisode || gigaViewerScrambleActive) {
            cssOverride += " " + GigaViewerWebViewSupport.getGigaViewerCss();
        }
        if (ynjnEpisode || ynjnScrambleActive) {
            cssOverride += " " + YnjnWebViewSupport.getYnjnCss();
        }
        if (comiciEpisode || comiciActive) {
            cssOverride += " " + ComiciWebViewSupport.getComiciCss();
        }
        if (andFactoryEpisode || andFactoryActive) {
            cssOverride += " " + AndFactoryWebViewSupport.getAndFactoryCss();
        }
        if (yanmagaEpisode || yanmagaActive) {
            cssOverride += " " + YanmagaWebViewSupport.getYanmagaCss();
        }
        if (shogakukanEpisode || shogakukanActive) {
            cssOverride += " " + ShogakukanWebViewSupport.getShogakukanCss(isDarkMode);
        }
        if (gorakuwebEpisode || gorakuwebActive) {
            cssOverride += " " + GorakuwebWebViewSupport.getGorakuwebCss(isDarkMode);
        }
        if (comicFuzEpisode || comicFuzActive) {
            cssOverride += " " + ComicFuzWebViewSupport.getComicFuzCss(isDarkMode);
        }
        if (nicoMangaEpisode || nicoMangaActive) {
            cssOverride += " " + NicoMangaWebViewSupport.getNicoMangaCss(isDarkMode);
        }
        if (newsdigVideoMarkup || newsdigVideoActive) {
            cssOverride += " " + NewsdigVideoWebViewSupport.getNewsdigCss();
        }
        if (yahooVideoMarkup || yahooVideoActive) {
            cssOverride += " " + YahooVideoWebViewSupport.getYahooVideoCss();
        }
        if (hasVideo) {
            cssOverride += " " + ArticleVideoWebViewSupport.getVideoCss();
        }
        if (hasNitterContent) {
            cssOverride += " " + NitterWebViewSupport.getNitterCss();
        }
        if (hasZennGitHub) {
            cssOverride += " " + ZennGitHubWebViewSupport.getZennGitHubCss(isDarkMode);
        }
        if (codeBlockActive) {
            cssOverride += " " + CodeBlockWebViewSupport.getCodeBlockCss(isDarkMode);
        }
        if (hasFanboxPost) {
            cssOverride += " " + FanboxWebViewSupport.getFanboxCss(isDarkMode);
        }
        if (hasSpeakerDeck) {
            cssOverride += " " + SpeakerDeckWebViewSupport.getSpeakerDeckCss(isDarkMode);
        }
        if (hasDocswell) {
            cssOverride += " " + DocswellWebViewSupport.getDocswellCss(isDarkMode);
        }
        if (hasGanganOnlineEpisode) {
            cssOverride += " " + GanganOnlineWebViewSupport.getGanganOnlineCss(isDarkMode);
        }
        if (hasShincomiEpisode) {
            cssOverride += " " + ShincomiWebViewSupport.getShincomiCss();
        }
        if (hasRedditEmbed) {
            cssOverride += " " + RedditEmbedWebViewSupport.getRedditEmbedCss(isDarkMode);
        }
        if (hasTweetEmbed) {
            cssOverride += " " + TweetEmbedWebViewSupport.getTweetEmbedCss(isDarkMode);
        }
        if (hasEmbedIframe) {
            cssOverride += " " + EmbedIframeWebViewSupport.getEmbedIframeCss();
        }
        if (siteSpecificCssDetection.hasAny()) {
            cssOverride += " " + SiteSpecificCssWebViewSupport.buildCss(siteSpecificCssDetection, isDarkMode);
        }
        if (siteSvgCleanupDetection.hasAny()) {
            cssOverride += " " + SiteSvgCleanupWebViewSupport.getCss(siteSvgCleanupDetection, isDarkMode);
        }
        if (socialAndLinkCardDetection.hasAny()) {
            cssOverride += " " + SocialAndLinkCardWebViewSupport.getCss(socialAndLinkCardDetection, isDarkMode);
        }
        if (zennArticleDetection.hasAny()) {
            cssOverride += " " + ZennArticleWebViewSupport.buildCss(zennArticleDetection, isDarkMode);
        }
        if (hatebuDetection.hasAny()) {
            cssOverride += " " + HatebuWebViewSupport.buildCss(hatebuDetection, isDarkMode);
        }

        ws.setDefaultFontSize(m_articleFontSize);

        int margin8dp = CommonActivity.dpToPx(getContext(), 8);
        String cspMetaTag = internalJsActive ? MermaidWebViewSupport.buildCspMetaTag(userJsEnabled) : "";
        String referrerMetaTag = hasVideo ? ArticleVideoWebViewSupport.buildReferrerMetaTag() : "";

        StringBuilder content = new StringBuilder("<html>" +
                "<head>" +
                cspMetaTag +
                referrerMetaTag +
                "<meta content=\"text/html; charset=utf-8\" http-equiv=\"content-type\">" +
                "<meta name=\"viewport\" content=\"width=device-width\" />" +
                "<style type=\"text/css\">" +
                "body { padding : 0px; margin : " + margin8dp + "px; line-height : 1.3; word-wrap: break-word; }" +
                "h1, h2, h3, h4, h5, h6 { line-height: 1; text-align: initial; }" +
                "img, video, iframe { max-width : 100%; width : auto; height : auto; }" +
                "img, video { object-fit : contain }" +
                " table { width : 100%; }" +
                " " + ArticleImageWebViewSupport.buildImageCss(margin8dp) + " " +
                cssOverride +
                "</style>" +
                "</head>" +
                "<body dir='auto'>");

        content.append(articleContent);

        if (m_article.attachments != null && !m_article.attachments.isEmpty()) {
            String flatContent = articleContent.replaceAll("[\r\n]", "");
            boolean hasImages = IMAGE_TAG_PATTERN.matcher(flatContent).matches();

            for (Attachment a : m_article.attachments) {
                if (a.content_type != null && a.content_url != null) {
                    try {
                        if (a.content_type.contains("image") &&
                                (!hasImages || m_article.always_display_attachments)) {

                            URL url = new URL(a.content_url.trim());
                            String strUrl = url.toString().trim();

                            if (RefererImageProxyWebViewSupport.normalizeRefererProxyUrl(strUrl) != null) {
                                if (nextRefererImageProxySession == null) {
                                    nextRefererImageProxySession = RefererImageProxyWebViewSupport.Session.createEmpty();
                                }
                                String proxiedAttachmentUrl = nextRefererImageProxySession.registerImageUrl(strUrl);
                                if (proxiedAttachmentUrl != null) {
                                    strUrl = proxiedAttachmentUrl;
                                    refererImageProxyActive = true;
                                }
                            }

                            content.append("<p><img src=\"" + strUrl.replace("\"", "\\\"") + "\"></p>");
                        }

                    } catch (MalformedURLException e) {
                        //
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }
            }
        }

        if (mermaidActive) {
            content.append(MermaidWebViewSupport.buildScriptTags(isDarkMode));
        }
        if (mathJaxActive) {
            content.append(MathJaxWebViewSupport.buildScriptTag());
        }
        if (gigaViewerScrambleActive) {
            content.append(GigaViewerWebViewSupport.buildScriptTag());
        }
        if (ynjnScrambleActive) {
            content.append(YnjnWebViewSupport.buildScriptTag());
        }
        if (comiciActive && nextComiciSession != null) {
            content.append(ComiciWebViewSupport.buildScriptTag(nextComiciSession.getSessionToken()));
        }
        if (andFactoryActive && nextAndFactorySession != null) {
            content.append(AndFactoryWebViewSupport.buildScriptTag(nextAndFactorySession.getSessionToken()));
        }
        if (yanmagaActive && nextYanmagaSession != null) {
            content.append(YanmagaWebViewSupport.buildScriptTag(nextYanmagaSession.getSessionToken()));
        }
        if (shogakukanActive && nextShogakukanSession != null) {
            content.append(ShogakukanWebViewSupport.buildScriptTag(nextShogakukanSession.getSessionToken()));
        }
        if (gorakuwebActive && nextGorakuwebSession != null) {
            content.append(GorakuwebWebViewSupport.buildScriptTag(nextGorakuwebSession.getSessionToken()));
        }
        if (comicFuzActive && nextComicFuzSession != null) {
            content.append(ComicFuzWebViewSupport.buildScriptTag(nextComicFuzSession.getSessionToken()));
        }
        if (nicoMangaActive && nextNicoMangaSession != null) {
            content.append(NicoMangaWebViewSupport.buildScriptTag(nextNicoMangaSession.getSessionToken()));
        }
        if (newsdigVideoActive && nextNewsdigVideoSession != null) {
            content.append(NewsdigVideoWebViewSupport.buildScriptTag(nextNewsdigVideoSession.getSessionToken()));
        }
        if (yahooVideoActive) {
            content.append(YahooVideoWebViewSupport.buildScriptTag());
        }
        if (zennGitHubScrollActive) {
            content.append(ZennGitHubWebViewSupport.buildScriptTag());
        }
        if (codeBlockActive) {
            content.append(CodeBlockWebViewSupport.buildScriptTag(isDarkMode));
        }

        content.append("</body></html>");

        RefererImageProxyWebViewSupport.Session prevRefererImageProxySession =
                m_refererImageProxySession.getAndSet(nextRefererImageProxySession);
        if (prevRefererImageProxySession != null) {
            prevRefererImageProxySession.close();
        }

        try {
            String baseUrl = null;

            try {
                URL url = new URL(m_article.link);
                baseUrl = url.getProtocol() + "://" + url.getHost();
            } catch (MalformedURLException e) {
                //
            }

            if (savedInstanceState == null || comiciActive || andFactoryActive || yanmagaActive || shogakukanActive || gorakuwebActive || comicFuzActive || nicoMangaActive || newsdigVideoActive || yahooVideoActive || refererImageProxyActive) {
                m_web.loadDataWithBaseURL(baseUrl, content.toString(), "text/html", "utf-8", null);
            } else {
                WebBackForwardList rc = m_web.restoreState(savedInstanceState);

                if (rc == null) {
                    // restore failed...
                    m_web.loadDataWithBaseURL(baseUrl, content.toString(), "text/html", "utf-8", null);
                }
            }

        } catch (RuntimeException e) {
            e.printStackTrace();
        }

    }

    @Override
    public void onPause() {
        super.onPause();

        if (m_webChromeClient != null) m_webChromeClient.exitFullscreen();
        if (m_web != null) m_web.onPause();
    }

    @Override
    public void onResume() {
        super.onResume();

        if (m_web != null) m_web.onResume();
    }

    @Override
    public void onAttach(Context context) {
        super.onAttach(context);

        m_prefs = PreferenceManager.getDefaultSharedPreferences(getActivity().getApplicationContext());
        m_activity = (DetailActivity) context;

    }

    @Override
    public void onDestroyView() {
        if (m_webChromeClient != null) {
            m_webChromeClient.exitFullscreen();
            m_webChromeClient = null;
        }
        if (m_web != null) {
            m_web.setWebChromeClient(null);
        }
        if (m_mermaidFullscreenDialog != null && m_mermaidFullscreenDialog.isShowing()) {
            m_mermaidFullscreenDialog.dismiss();
        }
        m_mermaidFullscreenDialog = null;

        ComiciWebViewSupport.Session comiciSession = m_comiciSession.getAndSet(null);
        if (comiciSession != null) {
            comiciSession.close();
        }
        AndFactoryWebViewSupport.Session andFactorySession = m_andFactorySession.getAndSet(null);
        if (andFactorySession != null) {
            andFactorySession.close();
        }
        YanmagaWebViewSupport.Session yanmagaSession = m_yanmagaSession.getAndSet(null);
        if (yanmagaSession != null) {
            yanmagaSession.close();
        }
        ShogakukanWebViewSupport.Session shogakukanSession = m_shogakukanSession.getAndSet(null);
        if (shogakukanSession != null) {
            shogakukanSession.close();
        }
        GorakuwebWebViewSupport.Session gorakuwebSession = m_gorakuwebSession.getAndSet(null);
        if (gorakuwebSession != null) {
            gorakuwebSession.close();
        }
        ComicFuzWebViewSupport.Session comicFuzSession = m_comicFuzSession.getAndSet(null);
        if (comicFuzSession != null) {
            comicFuzSession.close();
        }
        NicoMangaWebViewSupport.Session nicoMangaSession = m_nicoMangaSession.getAndSet(null);
        if (nicoMangaSession != null) {
            nicoMangaSession.close();
        }
        NewsdigVideoWebViewSupport.Session newsdigVideoSession = m_newsdigVideoSession.getAndSet(null);
        if (newsdigVideoSession != null) {
            newsdigVideoSession.close();
        }
        RefererImageProxyWebViewSupport.Session refererImageProxySession = m_refererImageProxySession.getAndSet(null);
        if (refererImageProxySession != null) {
            refererImageProxySession.close();
        }

        super.onDestroyView();
    }

    @Override
    public void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);

        out.putInt("m_articleId", m_article.id);
    }
}
