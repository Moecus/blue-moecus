package com.moecus.threader;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The queue of posts to publish later, kept in queue.json in the app's private files. Each
 * item is one post or a whole thread (several posts, published together as a reply chain).
 * {@link Schedule} works out when each waiting item goes; an alarm wakes the app then
 * ({@link QueueReceiver}), even when it is closed, and {@link #runDue} publishes it.
 *
 * <p>An item: id, posts [text…], lang, status (wait, posting, done, error), at (planned time),
 * notBefore (retry after a failure), tries, error, refs [{uri, cid}…] (posts of a thread
 * already out), link, postedAt.
 */
final class Queue {
    static final String WAIT = "wait", POSTING = "posting", DONE = "done", ERROR = "error";
    static final String ACTION = "com.moecus.threader.QUEUE";
    private static final Object LOCK = new Object();
    /** Tries before an item is given up (with growing pauses: 5, 10, 20, 40, 60 minutes). */
    private static final int TRIES = 6;
    /** A thread posted from an alarm stops after this long and goes on a minute later. */
    private static final long BUDGET_MS = 40_000;

    private Queue() {}

    // ---- storage ----

    private static File file(Context c) {
        return new File(c.getFilesDir(), "queue.json");
    }

    static JSONObject load(Context c) {
        synchronized (LOCK) {
            try (FileInputStream in = new FileInputStream(file(c))) {
                byte[] b = new byte[(int) file(c).length()];
                int n = 0;
                while (n < b.length) {
                    int r = in.read(b, n, b.length - n);
                    if (r < 0) break;
                    n += r;
                }
                return normal(new JSONObject(new String(b, 0, n, StandardCharsets.UTF_8)));
            } catch (IOException | JSONException e) {
                return normal(new JSONObject());
            }
        }
    }

    private static JSONObject normal(JSONObject q) {
        try {
            if (!q.has("items")) q.put("items", new JSONArray());
            if (!q.has("settings")) q.put("settings", new JSONObject());
            if (!q.has("nextId")) q.put("nextId", 1);
        } catch (JSONException e) {
            // cannot happen with these values
        }
        return q;
    }

    static void save(Context c, JSONObject q) {
        synchronized (LOCK) {
            File f = file(c), tmp = new File(c.getFilesDir(), "queue.json.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(q.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            } catch (IOException e) {
                return;
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(f);
        }
    }

    interface Change {
        void apply(JSONObject q) throws JSONException;
    }

    /** Changes the queue, works out the times again and sets the alarm. */
    static JSONObject change(Context c, Change change) throws JSONException {
        synchronized (LOCK) {
            JSONObject q = load(c);
            change.apply(q);
            plan(q);
            save(c, q);
            alarm(c, q);
            return q;
        }
    }

    // ---- edits from the page ----

    /**
     * Adds items: each element of {@code groups} is the posts of one item; {@code media}, if
     * not null, the pictures of each item, per post ([[[{f, w, h, alt}…] per post] per item]).
     * The picture files belong to the queue from then on.
     */
    static void add(Context c, JSONArray groups, JSONArray media, String lang) throws JSONException {
        change(c, q -> {
            JSONArray items = q.getJSONArray("items");
            long id = q.getLong("nextId");
            for (int i = 0; i < groups.length(); i++) {
                JSONArray posts = groups.getJSONArray(i);
                if (posts.length() == 0) continue;
                JSONObject it = new JSONObject().put("id", id++).put("posts", posts).put("lang", lang)
                        .put("status", WAIT).put("at", 0).put("added", System.currentTimeMillis());
                JSONArray m = media == null ? null : media.optJSONArray(i);
                if (m != null) it.put("media", m);
                items.put(it);
            }
            q.put("nextId", id);
        });
    }

    static void remove(Context c, long id) throws JSONException {
        change(c, q -> {
            JSONArray items = q.getJSONArray("items"), out = new JSONArray();
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                if (it.getLong("id") != id || POSTING.equals(it.optString("status"))) out.put(it);
                else dropAll(c, it); // its pictures go with it
            }
            q.put("items", out);
        });
    }

    /** Deletes the picture files of all posts of an item. */
    static void dropAll(Context c, JSONObject it) {
        JSONArray media = it.optJSONArray("media");
        for (int i = 0; media != null && i < media.length(); i++) Sessions.dropFiles(c, media.optJSONArray(i));
    }

    /** Replaces an item's pictures; files no longer used are deleted. */
    static void setMedia(Context c, long id, JSONArray media) throws JSONException {
        change(c, q -> {
            JSONObject it = find(q, id);
            if (it == null || !WAIT.equals(it.optString("status"))) return;
            java.util.Set<String> keep = names(media);
            JSONArray old = it.optJSONArray("media");
            for (int i = 0; old != null && i < old.length(); i++) {
                JSONArray post = old.optJSONArray(i);
                for (int k = 0; post != null && k < post.length(); k++) {
                    String f = post.getJSONObject(k).optString("f");
                    if (!keep.contains(f)) Images.delete(c, f);
                }
            }
            it.put("media", media);
        });
    }

    /** The picture files named in per-post media. */
    static java.util.Set<String> names(JSONArray media) throws JSONException {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (int i = 0; media != null && i < media.length(); i++) {
            JSONArray post = media.optJSONArray(i);
            for (int k = 0; post != null && k < post.length(); k++) out.add(post.getJSONObject(k).optString("f"));
        }
        return out;
    }

    /** Every picture file the queue still needs. */
    static java.util.Set<String> allNames(Context c) {
        java.util.Set<String> out = new java.util.HashSet<>();
        try {
            JSONArray items = load(c).getJSONArray("items");
            for (int i = 0; i < items.length(); i++) out.addAll(names(items.getJSONObject(i).optJSONArray("media")));
        } catch (JSONException e) {
            // unreadable queue: nothing kept by it
        }
        return out;
    }

    /** Moves a waiting item one place up (-1) or down (+1) among the waiting ones. */
    static void move(Context c, long id, int dir) throws JSONException {
        change(c, q -> {
            JSONArray items = q.getJSONArray("items");
            List<Integer> waiting = new ArrayList<>();
            for (int i = 0; i < items.length(); i++) if (WAIT.equals(items.getJSONObject(i).optString("status"))) waiting.add(i);
            for (int k = 0; k < waiting.size(); k++) {
                if (items.getJSONObject(waiting.get(k)).getLong("id") != id) continue;
                int j = k + dir;
                if (j < 0 || j >= waiting.size()) return;
                int a = waiting.get(k), b = waiting.get(j);
                JSONObject x = items.getJSONObject(a);
                items.put(a, items.getJSONObject(b));
                items.put(b, x);
                return;
            }
        });
    }

    /** Replaces the text of a waiting item. */
    static void edit(Context c, long id, JSONArray posts) throws JSONException {
        change(c, q -> {
            JSONObject it = find(q, id);
            if (it != null && WAIT.equals(it.optString("status")) && it.optJSONArray("refs") == null && posts.length() > 0) {
                it.put("posts", posts);
                // Pictures stay with their post number; those of posts that are gone go too.
                JSONArray media = it.optJSONArray("media");
                if (media != null) {
                    JSONArray kept = new JSONArray();
                    for (int i = 0; i < media.length(); i++) {
                        if (i < posts.length()) kept.put(media.optJSONArray(i) == null ? new JSONArray() : media.getJSONArray(i));
                        else Sessions.dropFiles(c, media.optJSONArray(i));
                    }
                    it.put("media", kept);
                }
            }
        });
    }

    /** An item that failed goes back into the queue. */
    static void retry(Context c, long id) throws JSONException {
        change(c, q -> {
            JSONObject it = find(q, id);
            if (it != null && ERROR.equals(it.optString("status"))) {
                it.put("status", WAIT).put("tries", 0).put("notBefore", 0).remove("error");
            }
        });
    }

    /** Puts a waiting item first and due now (the page then runs it at once). */
    static void now(Context c, long id) throws JSONException {
        change(c, q -> {
            JSONArray items = q.getJSONArray("items"), out = new JSONArray();
            JSONObject chosen = null;
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                if (it.getLong("id") == id && WAIT.equals(it.optString("status"))) chosen = it;
            }
            if (chosen == null) return;
            chosen.put("notBefore", 0).put("now", true);
            // done/error items stay where they are; the chosen one goes before the other waiting ones
            boolean placed = false;
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                if (it == chosen) continue;
                if (!placed && WAIT.equals(it.optString("status"))) {
                    out.put(chosen);
                    placed = true;
                }
                out.put(it);
            }
            if (!placed) out.put(chosen);
            q.put("items", out);
        });
    }

    static void clearDone(Context c) throws JSONException {
        change(c, q -> {
            JSONArray items = q.getJSONArray("items"), out = new JSONArray();
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.getJSONObject(i);
                if (!DONE.equals(it.optString("status"))) out.put(it);
            }
            q.put("items", out);
        });
    }

    static void settings(Context c, JSONObject settings) throws JSONException {
        change(c, q -> q.put("settings", settings));
    }

    static void pause(Context c, boolean paused) throws JSONException {
        change(c, q -> q.put("paused", paused));
    }

    private static JSONObject find(JSONObject q, long id) throws JSONException {
        JSONArray items = q.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) if (items.getJSONObject(i).getLong("id") == id) return items.getJSONObject(i);
        return null;
    }

    // ---- times and the alarm ----

    static Schedule schedule(JSONObject settings) {
        Schedule s = new Schedule();
        s.mode = settings.optString("mode", Schedule.EVERY);
        s.everyMs = settings.optLong("everyMs", 60 * Schedule.MINUTE);
        s.startAt = settings.optLong("startAt", 0);
        s.endAt = settings.optLong("endAt", 0);
        s.window = settings.optBoolean("window", false);
        s.fromMin = settings.optInt("fromMin", 9 * 60);
        s.toMin = settings.optInt("toMin", 23 * 60);
        s.jitter = settings.optInt("jitter", 0);
        return s;
    }

    /** Works out the planned time of every waiting item, in queue order. */
    static void plan(JSONObject q) throws JSONException {
        long now = System.currentTimeMillis();
        JSONArray items = q.getJSONArray("items");
        List<JSONObject> waiting = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            // A post left "posting" by a stopped app (killed, phone off) goes back to waiting.
            if (POSTING.equals(it.optString("status")) && now - it.optLong("since") > 5 * Schedule.MINUTE) it.put("status", WAIT);
            if (WAIT.equals(it.optString("status"))) waiting.add(it);
        }
        int n = waiting.size();
        long[] notBefore = new long[n], seeds = new long[n];
        int urgent = 0;
        for (int i = 0; i < n; i++) {
            notBefore[i] = waiting.get(i).optLong("notBefore");
            seeds[i] = waiting.get(i).getLong("id");
            if (urgent == i && waiting.get(i).optBoolean("now")) urgent++;
        }
        // "Сейчас": those go out at once and the rest keep their places after them.
        for (int i = 0; i < urgent; i++) waiting.get(i).put("at", now);
        int rest = n - urgent;
        long[] rn = new long[rest], rs = new long[rest];
        System.arraycopy(notBefore, urgent, rn, 0, rest);
        System.arraycopy(seeds, urgent, rs, 0, rest);
        long[] t = schedule(q.getJSONObject("settings")).plan(rest, now, q.optLong("lastPosted"), rn, rs, ZoneId.systemDefault());
        for (int i = 0; i < rest; i++) waiting.get(urgent + i).put("at", t[i]);
    }

    /** The planned time of the next waiting item, or 0. */
    static long next(JSONObject q) throws JSONException {
        JSONArray items = q.getJSONArray("items");
        long best = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.getJSONObject(i);
            if (!WAIT.equals(it.optString("status"))) continue;
            long at = it.optLong("at");
            if (best == 0 || at < best) best = at;
        }
        return best;
    }

    private static PendingIntent intent(Context c) {
        Intent i = new Intent(c, QueueReceiver.class).setAction(ACTION);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Sets the one alarm for the next waiting item (or cancels it: none, or paused). */
    static void alarm(Context c, JSONObject q) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long at;
        try {
            at = q.optBoolean("paused") ? 0 : next(q);
        } catch (JSONException e) {
            at = 0;
        }
        if (at == 0) {
            am.cancel(intent(c));
            return;
        }
        at = Math.max(at, System.currentTimeMillis() + 2000);
        if (exact(c)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(c));
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(c));
    }

    /** Whether alarms may go off at the exact minute (Android 12+ asks the user once). */
    static boolean exact(Context c) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    /** After a restart of the phone, an update, a change of time zone: times and alarm again. */
    static void refresh(Context c) {
        try {
            change(c, q -> { });
        } catch (JSONException e) {
            // the queue file is unreadable: nothing to plan
        }
    }

    // ---- publishing ----

    /**
     * Publishes the first item that is due, if any, then plans the rest and sets the next
     * alarm. Runs on a background thread (from the alarm or from the page's "Сейчас").
     */
    static void runDue(Context c) {
        long now = System.currentTimeMillis();
        JSONObject item;
        synchronized (LOCK) {
            JSONObject q = load(c);
            try {
                plan(q);
                item = null;
                if (!q.optBoolean("paused") || anyNow(q)) {
                    JSONArray items = q.getJSONArray("items");
                    for (int i = 0; i < items.length(); i++) {
                        JSONObject it = items.getJSONObject(i);
                        if (!WAIT.equals(it.optString("status"))) continue;
                        if (q.optBoolean("paused") && !it.optBoolean("now")) continue;
                        if (it.optLong("at") <= now + 30_000 && (item == null || it.optLong("at") < item.optLong("at"))) item = it;
                    }
                }
                if (item != null) item.put("status", POSTING).put("since", now);
                save(c, q);
                if (item == null) {
                    alarm(c, q);
                    return;
                }
                item = new JSONObject(item.toString()); // a copy to work on outside the lock
            } catch (JSONException e) {
                return;
            }
        }
        String error = null;
        boolean retry = false, more = false;
        JSONArray refs = item.optJSONArray("refs");
        if (refs == null) refs = new JSONArray();
        String link = item.optString("link");
        try {
            JSONArray posts = item.getJSONArray("posts");
            Bsky.Session[] s = {Sessions.get(c)};
            Bsky.Ref root = refs.length() > 0 ? Bsky.Ref.of(refs.getJSONObject(0)) : null;
            Bsky.Ref parent = refs.length() > 0 ? Bsky.Ref.of(refs.getJSONObject(refs.length() - 1)) : null;
            long started = System.currentTimeMillis();
            int from = refs.length();
            for (int i = from; i < posts.length(); i++) {
                if (i > from) {
                    if (System.currentTimeMillis() - started > BUDGET_MS) {
                        more = true; // the rest of the thread a minute later
                        break;
                    }
                    Thread.sleep(1200); // keeps the posts of a thread apart and in order
                }
                JSONArray media = item.optJSONArray("media");
                JSONArray pics = media == null ? null : media.optJSONArray(i);
                Bsky.Ref ref = Sessions.post(c, s, posts.getString(i), item.optString("lang", "ru"), root, parent, pics);
                Sessions.dropFiles(c, pics); // the post is out: its pictures are no longer needed
                if (root == null) {
                    root = ref;
                    link = ref.web(s[0].handle);
                }
                parent = ref;
                refs.put(ref.json());
            }
        } catch (Bsky.Failure f) {
            error = f.getMessage();
            retry = f.status >= 500 || f.status == 429 || f.expired();
        } catch (IOException e) {
            error = e.getMessage();
            retry = true; // no network, or not signed in yet: try again later
        } catch (InterruptedException | JSONException e) {
            error = String.valueOf(e.getMessage());
            retry = true;
        }

        int left;
        int tries = item.optInt("tries") + 1;
        synchronized (LOCK) {
            JSONObject q = load(c);
            try {
                JSONObject it = find(q, item.getLong("id"));
                if (it == null) return; // removed meanwhile (cannot be while posting; just in case)
                it.remove("now");
                it.put("refs", refs);
                if (!link.isEmpty()) it.put("link", link);
                if (refs.length() > 0) q.put("lastPosted", System.currentTimeMillis());
                if (error == null && !more) {
                    it.put("status", DONE).put("postedAt", System.currentTimeMillis()).remove("error");
                } else if (error == null) {
                    it.put("status", WAIT).put("notBefore", System.currentTimeMillis() + Schedule.MINUTE);
                } else if (retry && tries < TRIES) {
                    long pause = Math.min(60, 5L << (tries - 1)) * Schedule.MINUTE;
                    it.put("status", WAIT).put("tries", tries).put("error", error)
                            .put("notBefore", System.currentTimeMillis() + pause);
                } else {
                    it.put("status", ERROR).put("tries", tries).put("error", error);
                }
                plan(q);
                save(c, q);
                alarm(c, q);
                left = waiting(q);
            } catch (JSONException e) {
                return;
            }
        }
        if (error == null && !more) {
            Notifier.posted(c, first(item), item.optJSONArray("posts").length(), link, left);
        } else if (error != null) {
            Notifier.failed(c, first(item), error, retry && tries < TRIES);
        }
    }

    private static boolean anyNow(JSONObject q) throws JSONException {
        JSONArray items = q.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) if (items.getJSONObject(i).optBoolean("now")) return true;
        return false;
    }

    static int waiting(JSONObject q) throws JSONException {
        JSONArray items = q.getJSONArray("items");
        int n = 0;
        for (int i = 0; i < items.length(); i++) if (WAIT.equals(items.getJSONObject(i).optString("status"))) n++;
        return n;
    }

    private static String first(JSONObject item) {
        JSONArray posts = item.optJSONArray("posts");
        return posts == null || posts.length() == 0 ? "" : posts.optString(0);
    }
}
