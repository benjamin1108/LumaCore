package dev.luma.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import dev.luma.tv.ui.LumaTheme;
import dev.luma.tv.ui.TvFocusFrame;
import java.net.URI;
import java.util.Objects;
import net.membercrawler.MemberSite;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** User-controlled login and rendered-page fallback. No JavaScript bridge or account fields. */
final class MemberPageDialog extends Dialog {
    interface Reader {
        void read(MemberSite.LoadedPage page);
    }

    private final MemberSite.Source source;
    private final String target;
    private final Reader reader;
    private final WebView web;
    private final LumaTheme theme;
    private TextView status;

    MemberPageDialog(Activity host, MemberSite.Source source, String target, Reader reader) {
        super(host, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        if (!source.allows(target)) throw new IllegalArgumentException("请使用站内地址");
        this.source = source;
        this.target = target;
        this.reader = reader;
        theme = LumaTheme.resolve(host);
        web = new WebView(host);
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout page = new LinearLayout(getContext());
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(theme.bgPrimary);
        LinearLayout bar = new LinearLayout(getContext());
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int inset = LumaTheme.px(getContext(), 18);
        bar.setPadding(inset, inset, inset, inset);
        status = new TextView(getContext());
        status.setTextColor(theme.textPrimary);
        LumaTheme.applyTextPx(status, getContext(), 23);
        bar.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        bar.addView(button("返回目标页", () -> web.loadUrl(target)));
        bar.addView(button("读取本页", this::readPage));
        bar.addView(button("关闭", this::dismiss));
        page.addView(bar);
        page.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(page);

        WebSettings settings = web.getSettings();
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        web.setSaveEnabled(false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() && blocked(request.getUrl().toString());
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return blocked(url);
            }

            @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
                if (blocked(url)) view.stopLoading();
                else status.setText(getContext().getString(R.string.site_login_instructions, source.host));
            }
        });
        web.loadUrl(target);
        web.requestFocus();
    }

    private boolean blocked(String url) {
        if (source.allows(url)) return false;
        status.setText(getContext().getString(R.string.site_host_only, source.host));
        return true;
    }

    private View button(String text, Runnable action) {
        TvFocusFrame button = new TvFocusFrame(getContext(), theme, TvFocusFrame.Style.BUTTON, theme.buttonRadiusPx);
        TextView label = new TextView(getContext());
        int pad = LumaTheme.px(getContext(), 14);
        label.setPadding(2 * pad, pad, 2 * pad, pad);
        label.setText(text);
        LumaTheme.applyTextPx(label, getContext(), 23);
        button.bindText(label, theme.textPrimary);
        button.addView(label);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode != KeyEvent.KEYCODE_MENU) return super.onKeyUp(keyCode, event);
        readPage();
        return true;
    }

    private boolean isTarget(String url) {
        if (!source.allows(url)) return false;
        URI expected = URI.create(target);
        URI actual = URI.create(url);
        return expected.getRawPath().replaceFirst("/+$", "").equals(actual.getRawPath().replaceFirst("/+$", ""))
                && Objects.equals(expected.getRawQuery(), actual.getRawQuery());
    }

    private void readPage() {
        if (blocked(web.getUrl())) return;
        // Check the origin inside the same document that supplies the snapshot. Only collect a movie page.
        String marker = source == MemberSite.Source.JYHUI
                ? "#movie-grid,.movie-detail-container" : ".archive .posts-wrapper,article.article-content";
        String script = "(function(){if(location.origin!==" + JSONObject.quote("https://" + source.host)
                + "||document.readyState!=='complete'||!document.querySelector(" + JSONObject.quote(marker)
                + ")||document.querySelector('form#loginform,form#join-form'))return null;"
                + "var html=document.documentElement.outerHTML;"
                + "return html.length>2097152?null:[location.href,html];})()";
        web.evaluateJavascript(script, value -> {
            if (!isShowing()) return;
            try {
                Object parsed = value == null ? null : new JSONTokener(value).nextValue();
                if (parsed instanceof JSONArray) {
                    JSONArray pair = (JSONArray) parsed;
                    String url = pair.getString(0);
                    if (isTarget(url) && url.equals(web.getUrl())) {
                        MemberSite.LoadedPage snapshot = new MemberSite.LoadedPage(url, pair.getString(1));
                        dismiss();
                        reader.read(snapshot);
                        return;
                    }
                }
            } catch (JSONException ignored) {
                // Keep the visible page so the user can finish login or refresh.
            }
            status.setText(R.string.site_return_target);
        });
    }

    @Override protected void onStop() {
        if (web.getParent() instanceof ViewGroup parent) {
            web.stopLoading();
            parent.removeView(web);
            web.destroy();
            LumaApp.IO.execute(() -> CookieManager.getInstance().flush());
        }
        super.onStop();
    }
}
