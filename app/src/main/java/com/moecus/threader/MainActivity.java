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
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.widget.EditText;
import android.webkit.JsPromptResult;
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
    /** Copying picked pictures: apart from {@link #worker}, so a long publish does not hold it up. */
    private final ExecutorService pictures = Executors.newSingleThreadExecutor();
    private static final int PICK = 7;
    private String pickTag = "";
    private int pickMax = 1;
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
            public boolean onJsPrompt(WebView view, String url, String message, String value, JsPromptResult result) {
                EditText input = new EditText(MainActivity.this);
                input.setText(value);
                input.setSelection(input.getText().length());
                new AlertDialog.Builder(MainActivity.this).setMessage(message).setView(input)
                        .setPositiveButton("OK", (d, w) -> result.confirm(input.getText().toString()))
                        .setNegativeButton("Отмена", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel()).show();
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
                String path = uri.getPath() == null ? "" : uri.getPath();
                if (HOST.equals(uri.getHost()) && path.startsWith("/img/")) {
                    // A picture added to a post: from the app's private folder.
                    java.io.File f = Images.file(MainActivity.this, path.substring(5));
                    try {
                        if (f != null && f.isFile()) return new WebResourceResponse("image/jpeg", null, new java.io.FileInputStream(f));
                    } catch (IOException e) {
                        // gone: "not found" below
                    }
                }
                if (HOST.equals(uri.getHost()) && "/index.html".equals(path)) {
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

    /** Text shared to the app from another one ("Поделиться" → Blue Moecus). */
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
        worker.execute(() -> Queue.refresh(this)); // e.g. after the phone restarted
        js("window.app && app.onResume && app.onResume()");
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK) return;
        String tag = pickTag;
        java.util.List<Uri> uris = new java.util.ArrayList<>();
        if (result == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
        }
        int max = pickMax;
        pictures.execute(() -> {
            JSONArray out = new JSONArray();
            String error = "";
            for (Uri u : uris) {
                if (out.length() >= max) {
                    error = "Можно не больше " + Images.PER_POST + " картинок в посте: лишние не добавлены.";
                    break;
                }
                try {
                    out.put(Images.importUri(MainActivity.this, u));
                } catch (Exception e) {
                    error = "Не удалось добавить картинку: " + message(e);
                }
            }
            js("app.onImages(" + JSONObject.quote(tag) + "," + JSONObject.quote(out.toString()) + "," + JSONObject.quote(error) + ")");
        });
    }

    @Override
    protected void onDestroy() {
        stop = true;
        worker.shutdown();
        pictures.shutdown();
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
                    Sessions.keep(MainActivity.this, s);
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
        public void publish(String posts, String media, int from, String root, String parent, String lang) {
            stop = false;
            worker.execute(() -> {
                int i = from;
                try {
                    JSONArray list = new JSONArray(posts);
                    JSONArray pics = media.isEmpty() ? new JSONArray() : new JSONArray(media);
                    Bsky.Session[] s = {Sessions.get(MainActivity.this)};
                    Bsky.Ref first = root.isEmpty() ? null : Bsky.Ref.of(new JSONObject(root));
                    Bsky.Ref last = parent.isEmpty() ? null : Bsky.Ref.of(new JSONObject(parent));
                    for (; i < list.length(); i++) {
                        if (stop) throw new IOException("Остановлено.");
                        if (i > from) Thread.sleep(1200); // keeps the posts apart in time and in order
                        JSONArray p = pics.optJSONArray(i);
                        Bsky.Ref ref = Sessions.post(MainActivity.this, s, list.getString(i), lang, first, last, p);
                        Sessions.dropFiles(MainActivity.this, p); // out: its pictures are no longer needed
                        if (first == null) first = ref;
                        last = ref;
                        js("app.onPosted(" + i + "," + JSONObject.quote(ref.json().toString()) + ","
                                + JSONObject.quote(first.web(s[0].handle)) + ")");
                    }
                    js("app.onPublishDone(" + JSONObject.quote(first == null ? "" : first.web(s[0].handle)) + ")");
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
                        try {
                            Bsky.delete(s, list.getString(i));
                        } catch (Bsky.Failure f) {
                            if (!f.expired()) throw f;
                            s = Sessions.fresh(MainActivity.this);
                            Bsky.delete(s, list.getString(i));
                        }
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
            return Sessions.get(MainActivity.this);
        }

        // -- the queue (Queue.java) -------------------------------------------------------

        /** The queue and what may keep it from posting on time. */
        @JavascriptInterface
        public String queueState() throws JSONException {
            JSONObject q = Queue.load(MainActivity.this);
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return new JSONObject().put("queue", q).put("now", System.currentTimeMillis())
                    .put("exact", Queue.exact(MainActivity.this))
                    .put("battery", pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()))
                    .put("notify", Notifier.allowed(MainActivity.this)).toString();
        }

        /** The text cut at "===" lines into items, each one post or a thread. */
        @JavascriptInterface
        public String splitMany(String text, boolean numbered) {
            JSONArray out = new JSONArray();
            for (java.util.List<String> posts : Splitter.splitMany(text, numbered)) out.put(new JSONArray(posts));
            return out.toString();
        }

        @JavascriptInterface
        public void queueAdd(String groups, String lang) throws JSONException {
            Queue.add(MainActivity.this, new JSONArray(groups), null, lang);
        }

        /** A thread from the "Тред" tab into the queue, with its pictures. */
        @JavascriptInterface
        public void queueAddThread(String posts, String media, String lang) throws JSONException {
            JSONArray groups = new JSONArray().put(new JSONArray(posts));
            JSONArray m = media.isEmpty() ? null : new JSONArray().put(new JSONArray(media));
            Queue.add(MainActivity.this, groups, m, lang);
        }

        @JavascriptInterface
        public void queueSetMedia(long id, String media) throws JSONException {
            Queue.setMedia(MainActivity.this, id, new JSONArray(media));
        }

        // -- pictures (Images.java) ----------------------------------------------------------

        /** Android's picture picker; answers app.onImages(tag, [{f, w, h, alt}…], error). */
        @JavascriptInterface
        public void pickImages(String tag, int max) {
            runOnUiThread(() -> {
                pickTag = tag;
                pickMax = Math.max(1, Math.min(Images.PER_POST, max));
                Intent i;
                if (Build.VERSION.SDK_INT >= 33) {
                    i = new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*");
                    if (pickMax > 1) i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, pickMax);
                } else {
                    i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
                            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, pickMax > 1);
                }
                try {
                    startActivityForResult(i, PICK);
                } catch (ActivityNotFoundException e) {
                    js("app.onImages(" + JSONObject.quote(tag) + ",'[]','На телефоне нет приложения для выбора картинок.')");
                }
            });
        }

        @JavascriptInterface
        public void deleteImages(String names) throws JSONException {
            JSONArray a = new JSONArray(names);
            for (int i = 0; i < a.length(); i++) Images.delete(MainActivity.this, a.optString(i));
        }

        /** Deletes pictures nothing refers to: neither the "Тред" tab's ({@code names}) nor the queue. */
        @JavascriptInterface
        public void cleanImages(String names) throws JSONException {
            java.util.Set<String> keep = new java.util.HashSet<>();
            JSONArray a = new JSONArray(names);
            for (int i = 0; i < a.length(); i++) keep.add(a.optString(i));
            pictures.execute(() -> {
                keep.addAll(Queue.allNames(MainActivity.this));
                Images.clean(MainActivity.this, keep);
            });
        }

        @JavascriptInterface
        public void queueRemove(long id) throws JSONException {
            Queue.remove(MainActivity.this, id);
        }

        @JavascriptInterface
        public void queueMove(long id, int dir) throws JSONException {
            Queue.move(MainActivity.this, id, dir);
        }

        @JavascriptInterface
        public void queueEdit(long id, String posts) throws JSONException {
            Queue.edit(MainActivity.this, id, new JSONArray(posts));
        }

        @JavascriptInterface
        public void queueSetTime(long id, long at) throws JSONException {
            Queue.setTime(MainActivity.this, id, at);
        }

        @JavascriptInterface
        public void queueReroll(long id) throws JSONException {
            Queue.reroll(MainActivity.this, id);
        }

        @JavascriptInterface
        public void queueRetry(long id) throws JSONException {
            Queue.retry(MainActivity.this, id);
        }

        /** Publishes this item now; answers app.onQueue() when done. */
        @JavascriptInterface
        public void queueNow(long id) throws JSONException {
            Queue.now(MainActivity.this, id);
            worker.execute(() -> {
                Queue.runDue(MainActivity.this);
                js("app.onQueue && app.onQueue()");
            });
        }

        @JavascriptInterface
        public void queueSettings(String settings) throws JSONException {
            Queue.settings(MainActivity.this, new JSONObject(settings));
        }

        @JavascriptInterface
        public void queuePause(boolean paused) throws JSONException {
            Queue.pause(MainActivity.this, paused);
        }

        @JavascriptInterface
        public void queueClearDone() throws JSONException {
            Queue.clearDone(MainActivity.this);
        }

        /** Android 12+: the settings page "Будильники и напоминания" for this app. */
        @JavascriptInterface
        public void askExact() {
            if (Build.VERSION.SDK_INT >= 31) {
                runOnUiThread(() -> openSettings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM));
            }
        }

        /** Android asks whether the app may work without battery saving. */
        @JavascriptInterface
        public void askBattery() {
            runOnUiThread(() -> openSettings(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS));
        }

        /** For the "Настройка" screen: what is allowed already, and the phone's maker. */
        @JavascriptInterface
        public String setupState() throws JSONException {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return new JSONObject()
                    .put("notify", Notifier.allowed(MainActivity.this))
                    .put("battery", pm != null && pm.isIgnoringBatteryOptimizations(getPackageName()))
                    .put("exact", Queue.exact(MainActivity.this))
                    .put("exactAsk", Build.VERSION.SDK_INT >= 31)
                    .put("installs", getPackageManager().canRequestPackageInstalls())
                    .put("maker", Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT))
                    .toString();
        }

        /** Android's page that lets this app install its own updates. */
        @JavascriptInterface
        public void askInstalls() {
            runOnUiThread(() -> openSettings(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
        }

        /**
         * The maker's own battery or autostart page (Xiaomi, Huawei, Samsung… keep apps asleep
         * on top of Android); if the phone has none of those known, the app's own settings page.
         */
        @JavascriptInterface
        public void openMakerSettings() {
            runOnUiThread(() -> {
                String[][] pages = {
                        {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                        {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                        {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"},
                        {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                        {"com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"},
                        {"com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"},
                        {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                        {"com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"},
                        {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                        {"com.asus.mobilemanager", "com.asus.mobilemanager.entry.FunctionActivity"},
                };
                String maker = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT);
                if (maker.contains("samsung")) {
                    // Samsung's own link straight to "Приложения, которые никогда не спят".
                    try {
                        startActivity(new Intent("com.samsung.android.sm.ACTION_OPEN_CHECKABLE_LISTACTIVITY")
                                .setPackage("com.samsung.android.lool").putExtra("activity_type", 2)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        return;
                    } catch (ActivityNotFoundException | SecurityException e) {
                        // an older One UI: the battery page below
                    }
                }
                for (String[] page : pages) {
                    if (!matches(maker, page[0])) continue;
                    try {
                        startActivity(new Intent().setClassName(page[0], page[1]).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        return;
                    } catch (ActivityNotFoundException | SecurityException e) {
                        // this model has it elsewhere: try the next one
                    }
                }
                openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            });
        }

        @JavascriptInterface
        public void askNotify() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
                        && shouldAskNotify()) {
                    requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 1);
                } else {
                    // Asked before and refused, or turned off: the app's notification settings.
                    try {
                        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                    } catch (ActivityNotFoundException e) {
                        // no such page
                    }
                }
            });
        }

        // -- updates ---------------------------------------------------------------------

        @JavascriptInterface
        public String updateState() throws JSONException {
            return new JSONObject().put("current", Updater.currentVersion(MainActivity.this))
                    .put("state", Updater.state).put("message", Updater.message).put("progress", Updater.progress)
                    .put("available", Updater.available).toString();
        }

        /** Looks for a newer build now. */
        @JavascriptInterface
        public void checkUpdate() {
            Updater.check(MainActivity.this);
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

    /** Whether a settings app of {@code pkg} belongs to the phone's maker. */
    private static boolean matches(String maker, String pkg) {
        if (pkg.contains("miui")) return maker.contains("xiaomi") || maker.contains("redmi") || maker.contains("poco");
        if (pkg.contains("huawei")) return maker.contains("huawei");
        if (pkg.contains("hihonor")) return maker.contains("honor");
        if (pkg.contains("samsung")) return maker.contains("samsung");
        if (pkg.contains("coloros") || pkg.contains("oplus")) return maker.contains("oppo") || maker.contains("realme") || maker.contains("oneplus");
        if (pkg.contains("vivo")) return maker.contains("vivo") || maker.contains("iqoo");
        if (pkg.contains("asus")) return maker.contains("asus");
        return false;
    }

    private void openSettings(String action) {
        try {
            startActivity(new Intent(action, Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException e) {
            // no such page on this phone
        }
    }

    /** The first request, or Android still lets the app ask (not refused twice). */
    private boolean shouldAskNotify() {
        android.content.SharedPreferences p = getSharedPreferences("settings", MODE_PRIVATE);
        if (!p.getBoolean("asked_notify", false)) {
            p.edit().putBoolean("asked_notify", true).apply();
            return true;
        }
        return shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        js("app.onQueue && app.onQueue()");
    }

    private static String message(Exception e) {
        if (e instanceof InterruptedException) return "Остановлено.";
        if (e instanceof JSONException) return "Ошибка в данных треда: " + e.getMessage();
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }
}
