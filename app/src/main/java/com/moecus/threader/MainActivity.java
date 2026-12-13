package com.moecus.threader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.window.OnBackInvokedDispatcher;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The app's window: the page in assets/index.html, served from {@code https://threader.local/}
 * by the app itself, which talks to {@link Bridge}. Only the app goes online: to Bluesky, and to
 * api.github.com for updates ({@link Updater}).
 */
public class MainActivity extends Activity {
    static final String HOST = "threader.local";
    private WebView web;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean stop;
    private volatile String shared;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        setContentView(edgeToEdge(web));
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true); // the draft and an unfinished thread are kept in localStorage
        s.setAllowFileAccess(false);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this).setMessage(message)
                        .setPositiveButton("OK", (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.confirm()).show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this).setMessage(message)
                        .setPositiveButton("Да", (d, w) -> result.confirm())
                        .setNegativeButton("Нет", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel()).show();
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (HOST.equals(uri.getHost()) && "/index.html".equals(uri.getPath())) {
                    try {
                        return new WebResourceResponse("text/html", "utf-8", getAssets().open("index.html"));
                    } catch (IOException e) {
                        // falls through to "not found"
                    }
                }
                return new WebResourceResponse("text/plain", "utf-8", 404, "Not found", null, null);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (HOST.equals(uri.getHost())) return false;
                openOutside(uri.toString()); // links open in the browser or the Bluesky app
                return true;
            }
        });
        receive(getIntent());
        web.loadUrl("https://" + HOST + "/index.html");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        receive(intent);
        if (shared != null) js("app.onShared()");
    }

    /** Text shared to the app from another one ("Поделиться" → Треды для Bluesky). */
    private void receive(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (text != null && !text.trim().isEmpty()) shared = text;
        intent.setAction(null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Updater.checkQuietly(this);
        js("window.app && app.onResume && app.onResume()");
    }

    @Override
    protected void onDestroy() {
        stop = true;
        worker.shutdown();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        back();
    }

    private void back() {
        moveTaskToBack(true);
    }

    private void openOutside(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            // nothing can open it: nothing to do
        }
    }

    /** Runs a line of the page's script (from any thread). */
    private void js(String code) {
        web.post(() -> web.evaluateJavascript(code, null));
    }

    private View edgeToEdge(View page) {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(0x0d, 0x14, 0x1c)); // --bg in index.html
        root.addView(page, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            getWindow().setStatusBarColor(Color.TRANSPARENT);
            getWindow().setNavigationBarColor(Color.TRANSPARENT);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        return root;
    }

    /** What the page may ask of the app (window.Android in index.html). */
    final class Bridge {
        @JavascriptInterface
        public String split(String text, boolean numbered) {
            return new JSONArray(Splitter.split(text, numbered)).toString();
        }

        @JavascriptInterface
        public int length(String text) {
            return Splitter.length(text);
        }

        @JavascriptInterface
        public int limit() {
            return Splitter.LIMIT;
        }

        /** The signed-in account's name, or "" (none, or its password can no longer be read). */
        @JavascriptInterface
        public String account() {
            return Creds.password(MainActivity.this) == null ? "" : Creds.handle(MainActivity.this);
        }

        /** Checks the name and app password with Bluesky; keeps them if they work. Answers app.onLogin. */
        @JavascriptInterface
        public void login(String identifier, String password) {
            worker.execute(() -> {
                try {
                    Bsky.Session s = Bsky.login(identifier, password);
                    Creds.save(MainActivity.this, s.handle, password.trim());
                    js("app.onLogin(true," + JSONObject.quote(s.handle) + ")");
                } catch (Exception e) {
                    js("app.onLogin(false," + JSONObject.quote(message(e)) + ")");
                }
            });
        }

        @JavascriptInterface
        public void logout() {
            Creds.forget(MainActivity.this);
        }

        /**
         * Posts {@code posts} from number {@code from} on (0-based), each a reply to the one
         * before. {@code root} and {@code parent} (JSON {uri, cid} or "") continue a thread that
         * stopped half-way. Answers app.onPosted(i, ref, link) after each post, then
         * app.onPublishDone(link), or app.onPublishError(i, message) where it stops.
         */
        @JavascriptInterface
        public void publish(String posts, int from, String root, String parent, String lang) {
            stop = false;
            worker.execute(() -> {
                int i = from;
                try {
                    JSONArray list = new JSONArray(posts);
                    String password = Creds.password(MainActivity.this);
                    if (password == null) throw new IOException("Сначала войдите в аккаунт Bluesky.");
                    Bsky.Session s = Bsky.login(Creds.handle(MainActivity.this), password);
                    Bsky.Ref first = root.isEmpty() ? null : Bsky.Ref.of(new JSONObject(root));
                    Bsky.Ref last = parent.isEmpty() ? null : Bsky.Ref.of(new JSONObject(parent));
                    for (; i < list.length(); i++) {
                        if (stop) throw new IOException("Остановлено.");
                        if (i > from) Thread.sleep(1200); // keeps the posts apart in time and in order
                        Bsky.Ref ref = Bsky.post(s, list.getString(i), lang, first, last);
                        if (first == null) first = ref;
                        last = ref;
                        js("app.onPosted(" + i + "," + JSONObject.quote(ref.json().toString()) + ","
                                + JSONObject.quote(first.web(s.handle)) + ")");
                    }
                    js("app.onPublishDone(" + JSONObject.quote(first == null ? "" : first.web(s.handle)) + ")");
                } catch (Exception e) {
                    js("app.onPublishError(" + i + "," + JSONObject.quote(message(e)) + ")");
                }
            });
        }

        /**
         * Finds the user's own posts of the thread {@code link} points into. Answers
         * app.onThreadFound([{uri, text}]) or app.onDeleteError(-1, message).
         */
        @JavascriptInterface
        public void findThread(String link) {
            worker.execute(() -> {
                try {
                    Bsky.Session s = session();
                    JSONArray out = new JSONArray();
                    for (Bsky.Found f : Bsky.findThread(s, link)) out.put(new JSONObject().put("uri", f.uri).put("text", f.text));
                    js("app.onThreadFound(" + JSONObject.quote(out.toString()) + ")");
                } catch (Exception e) {
                    js("app.onDeleteError(-1," + JSONObject.quote(message(e)) + ")");
                }
            });
        }

        /**
         * Deletes the posts at these at:// addresses, the last one first. Answers app.onDeleted(i)
         * after each, then app.onDeleteDone(count), or app.onDeleteError(i, message).
         */
        @JavascriptInterface
        public void deleteThread(String uris) {
            stop = false;
            worker.execute(() -> {
                int i = -1;
                try {
                    JSONArray list = new JSONArray(uris);
                    Bsky.Session s = session();
                    for (i = list.length() - 1; i >= 0; i--) {
                        if (stop) throw new IOException("Остановлено.");
                        Bsky.delete(s, list.getString(i));
                        js("app.onDeleted(" + i + ")");
                        Thread.sleep(300);
                    }
                    js("app.onDeleteDone(" + list.length() + ")");
                } catch (Exception e) {
                    js("app.onDeleteError(" + i + "," + JSONObject.quote(message(e)) + ")");
                }
            });
        }

        private Bsky.Session session() throws IOException {
            String password = Creds.password(MainActivity.this);
            if (password == null) throw new IOException("Сначала войдите в аккаунт Bluesky.");
            return Bsky.login(Creds.handle(MainActivity.this), password);
        }

        // -- updates ---------------------------------------------------------------------

        @JavascriptInterface
        public String updateState() throws JSONException {
            return new JSONObject().put("current", Updater.currentVersion(MainActivity.this))
                    .put("token", !Updater.token(MainActivity.this).isEmpty())
                    .put("state", Updater.state).put("message", Updater.message).put("progress", Updater.progress)
                    .put("available", Updater.available).toString();
        }

        @JavascriptInterface
        public void saveToken(String token) {
            Updater.saveToken(MainActivity.this, token);
            Updater.state = "";
            Updater.message = "";
            Updater.check(MainActivity.this);
        }

        @JavascriptInterface
        public void forgetToken() {
            Updater.saveToken(MainActivity.this, "");
            Updater.state = "";
            Updater.message = "";
        }

        /** Looks for a newer build now; without a token, opens the download page. */
        @JavascriptInterface
        public void checkUpdate() {
            if (Updater.token(MainActivity.this).isEmpty()) runOnUiThread(() -> openOutside(Updater.PAGE));
            else Updater.check(MainActivity.this);
        }

        /** Downloads and installs the newer build found. */
        @JavascriptInterface
        public void installUpdate() {
            runOnUiThread(() -> {
                if (!getPackageManager().canRequestPackageInstalls()) {
                    // Once: Android asks to allow this app to install updates of itself.
                    startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())));
                } else {
                    Updater.install(MainActivity.this);
                }
            });
        }

        @JavascriptInterface
        public void stop() {
            stop = true;
        }

        @JavascriptInterface
        public void open(String url) {
            runOnUiThread(() -> openOutside(url));
        }

        /** Text shared to the app, once (then ""). */
        @JavascriptInterface
        public String takeShared() {
            String t = shared;
            shared = null;
            return t == null ? "" : t;
        }
    }

    private static String message(Exception e) {
        if (e instanceof InterruptedException) return "Остановлено.";
        if (e instanceof JSONException) return "Ошибка в данных треда: " + e.getMessage();
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }
}
