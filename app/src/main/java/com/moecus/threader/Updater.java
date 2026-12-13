package com.moecus.threader;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Updates from the "latest" release of the repository. On start the app looks quietly (at most
 * every few hours) whether a newer build is out, and the page offers it; downloading and
 * installing start only when the user presses "Обновить". Android asks to confirm the first
 * update; from then on (Android 12+) the app installs its own updates without asking. The repository is public: no sign-in to GitHub is needed. The version is the build number in the release title ("сборка N"), the app's versionCode.
 */
final class Updater {
    static final String REPO = "Moecus/blue-moecus", TAG = "latest";
    static final String PAGE = "https://github.com/" + REPO + "/releases/tag/" + TAG;
    private static final Pattern BUILD = Pattern.compile("сборка (\\d+)");
    private static final long QUIET_EVERY = 6 * 60 * 60 * 1000L;

    /** "", checking, latest, available, downloading, installing, done, error. */
    static volatile String state = "", message = "";
    static volatile int progress = -1;
    static volatile long available = -1;
    private static volatile long asset = -1, assetSize = 0;
    private static volatile boolean quiet;

    private Updater() {}

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static long currentVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    static boolean busy() {
        String s = state;
        return s.equals("checking") || s.equals("downloading") || s.equals("installing");
    }

    /** On start: a quiet look for a newer build, if the last look is old. */
    static void checkQuietly(Context context) {
        Context app = context.getApplicationContext();
        if (busy() || state.equals("available")) return;
        long last = prefs(app).getLong("last_check", 0);
        if (System.currentTimeMillis() - last < QUIET_EVERY) return;
        quiet = true;
        check(app);
    }

    /** Looks for a newer build; "available" if there is one. */
    static void check(Context context) {
        Context app = context.getApplicationContext();
        if (busy()) return;
        state = "checking";
        message = "Проверяю…";
        progress = -1;
        new Thread(() -> {
            try {
                HttpURLConnection c = open("https://api.github.com/repos/" + REPO + "/releases/tags/" + TAG,
                        "application/vnd.github+json");
                c.setInstanceFollowRedirects(true); // GitHub sends a renamed repository's old address on
                if (c.getResponseCode() != 200) throw new IOException(explain(c.getResponseCode()));
                JSONObject release = new JSONObject(read(c.getInputStream()));
                prefs(app).edit().putLong("last_check", System.currentTimeMillis()).apply();
                long latest = buildOf(release.optString("name")), current = currentVersion(app);
                long id = -1, size = 0;
                JSONArray assets = release.optJSONArray("assets");
                for (int i = 0; assets != null && i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if (a.optString("name").endsWith(".apk")) {
                        id = a.getLong("id");
                        size = a.optLong("size");
                    }
                }
                if (latest < 0) throw new IOException("Не удалось узнать номер сборки в релизе: «" + release.optString("name") + "».");
                if (latest <= current || id < 0) {
                    state = "latest";
                    message = "Установлена последняя версия (сборка " + current + ").";
                    return;
                }
                asset = id;
                assetSize = size;
                available = latest;
                state = "available";
                message = "Вышла новая версия: сборка " + latest + " (у вас " + current + ").";
            } catch (Exception e) {
                // A quiet look that failed (no network, say) says nothing; a pressed button does.
                state = quiet ? "" : "error";
                message = quiet ? "" : (e.getMessage() != null ? e.getMessage() : String.valueOf(e));
            } finally {
                quiet = false;
            }
        }, "update-check").start();
    }

    /** Downloads the build found by {@link #check} and hands it to Android's installer. */
    static void install(Context context) {
        Context app = context.getApplicationContext();
        if (busy() || !state.equals("available") || asset < 0) return;
        state = "downloading";
        message = "Скачиваю сборку " + available + "…";
        progress = 0;
        new Thread(() -> {
            try {
                byte[] apk = download(asset, assetSize);
                state = "installing";
                message = "Android спросит, установить ли обновление.";
                hand(app, apk);
            } catch (Exception e) {
                state = "error";
                message = e.getMessage() != null ? e.getMessage() : String.valueOf(e);
            }
        }, "update").start();
    }

    /** The build number in a release title, or -1. */
    static long buildOf(String title) {
        Matcher m = BUILD.matcher(title == null ? "" : title);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    private static HttpURLConnection open(String url, String accept) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(false);
        c.setRequestProperty("User-Agent", "blue-moecus (Android)");
        c.setRequestProperty("Accept", accept);
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        return c;
    }

    private static String explain(int code) {
        if (code == 403 || code == 429) return "GitHub просит подождать: слишком много проверок с этой сети. Попробуйте через час.";
        if (code == 404) return "GitHub не нашёл релиз с новой версией. Страница загрузки: " + PAGE;
        return "GitHub ответил ошибкой " + code + ".";
    }

    private static byte[] download(long asset, long size) throws IOException {
        HttpURLConnection c = open("https://api.github.com/repos/" + REPO + "/releases/assets/" + asset,
                "application/octet-stream");
        int code = c.getResponseCode();
        for (int hops = 0; hops < 5 && (code == 301 || code == 302 || code == 307); hops++) { // to the file itself
            String location = c.getHeaderField("Location");
            c.disconnect();
            c = open(location, "application/octet-stream");
            code = c.getResponseCode();
        }
        if (code != 200) throw new IOException(explain(code));
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[1 << 16];
            long got = 0;
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                got += n;
                progress = size > 0 ? (int) (100 * got / size) : -1;
            }
            return out.toByteArray();
        }
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = stream.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static void hand(Context app, byte[] apk) throws IOException {
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        // Android 12+: an app updating itself may do it without asking the user each time
        // (Android still asks the first time, while the app is not yet its own installer).
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        }
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (OutputStream out = session.openWrite("update.apk", 0, apk.length)) {
                out.write(apk);
                session.fsync(out);
            }
            Intent done = new Intent(app, InstallReceiver.class);
            PendingIntent pending = PendingIntent.getBroadcast(app, id, done,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
            session.commit(pending.getIntentSender());
        }
    }
}
