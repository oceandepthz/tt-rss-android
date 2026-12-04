package org.fox.ttrss.util;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.webkit.WebChromeClient;
import android.widget.FrameLayout;

import androidx.activity.OnBackPressedCallback;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;

import java.lang.ref.WeakReference;

/**
 * 記事表示用 WebView に対して動画のデフォルトポスター置換と全画面再生を提供する WebChromeClient。
 */
public class ArticleVideoWebChromeClient extends WebChromeClient {
	private final WeakReference<Fragment> m_fragmentRef;
	private View m_customView;
	private FrameLayout m_fullscreenContainer;
	private CustomViewCallback m_customViewCallback;
	private OnBackPressedCallback m_backPressedCallback;

	/**
	 * フラグメント参照を弱参照で保持してインスタンスを生成する。
	 *
	 * @param fragment 呼び出し元の記事フラグメント
	 */
	public ArticleVideoWebChromeClient(Fragment fragment) {
		this.m_fragmentRef = new WeakReference<>(fragment);
	}

	@Override
	public Bitmap getDefaultVideoPoster() {
		// poster 未指定動画で WebView 既定の粗い巨大再生アイコンが描画されるのを防ぐため 1x1 透明ビットマップを返す
		return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
	}

	@Override
	public void onShowCustomView(View view, CustomViewCallback callback) {
		if (view == null || m_customView != null || m_fullscreenContainer != null) {
			if (callback != null) {
				callback.onCustomViewHidden();
			}
			return;
		}

		Fragment fragment = m_fragmentRef.get();
		FragmentActivity activity = (fragment != null && fragment.isAdded()) ? fragment.getActivity() : null;
		if (activity == null || activity.isFinishing() || activity.getWindow() == null) {
			if (callback != null) {
				callback.onCustomViewHidden();
			}
			return;
		}

		View decorRaw = activity.getWindow().getDecorView();
		if (!(decorRaw instanceof ViewGroup)) {
			if (callback != null) {
				callback.onCustomViewHidden();
			}
			return;
		}
		ViewGroup decorView = (ViewGroup) decorRaw;

		FrameLayout container = new FrameLayout(activity);
		container.setBackgroundColor(Color.BLACK);
		container.setClickable(true);
		container.addView(view, new FrameLayout.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT));

		decorView.addView(container, new ViewGroup.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT,
				ViewGroup.LayoutParams.MATCH_PARENT));

		Window window = activity.getWindow();
		WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, decorView);
		controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
		controller.hide(WindowInsetsCompat.Type.systemBars());

		m_customView = view;
		m_fullscreenContainer = container;
		m_customViewCallback = callback;

		OnBackPressedCallback backCallback = new OnBackPressedCallback(true) {
			@Override
			public void handleOnBackPressed() {
				exitFullscreen();
			}
		};
		m_backPressedCallback = backCallback;
		activity.getOnBackPressedDispatcher().addCallback(backCallback);
	}

	@Override
	public void onHideCustomView() {
		if (m_fullscreenContainer == null
				&& m_customView == null
				&& m_customViewCallback == null
				&& m_backPressedCallback == null) {
			return;
		}

		// コールバックからの再入を防ぐため、先にローカルへ退避してフィールドをクリアする
		FrameLayout container = m_fullscreenContainer;
		CustomViewCallback callback = m_customViewCallback;
		OnBackPressedCallback backCallback = m_backPressedCallback;

		m_customView = null;
		m_fullscreenContainer = null;
		m_customViewCallback = null;
		m_backPressedCallback = null;

		if (backCallback != null) {
			backCallback.remove();
		}

		if (container != null) {
			ViewParent parent = container.getParent();
			if (parent instanceof ViewGroup) {
				((ViewGroup) parent).removeView(container);
			}
			container.removeAllViews();
		}

		Fragment fragment = m_fragmentRef.get();
		FragmentActivity activity = (fragment != null) ? fragment.getActivity() : null;
		if (activity != null && activity.getWindow() != null) {
			Window window = activity.getWindow();
			WindowInsetsControllerCompat controller =
					WindowCompat.getInsetsController(window, window.getDecorView());
			controller.show(WindowInsetsCompat.Type.systemBars());
		}

		if (callback != null) {
			callback.onCustomViewHidden();
		}
	}

	/**
	 * 現在動画の全画面表示中かどうかを返す。
	 */
	public boolean isFullscreen() {
		return m_fullscreenContainer != null || m_customView != null;
	}

	/**
	 * 全画面表示中であれば解除して記事画面へ戻す。
	 */
	public void exitFullscreen() {
		if (isFullscreen()) {
			onHideCustomView();
		}
	}
}
