package com.moecus.threader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The little of Bluesky's API (AT Protocol, XRPC over HTTPS) the app needs: sign in with an
 * app password, and create posts, each one a reply to the one before.
 */
final class Bsky {
    /** Where accounts on Bluesky's own servers sign in; it also finds accounts elsewhere. */
    static final String ENTRYWAY = "https://bsky.social";

    static final class Session {
        final String pds, did, handle, accessJwt, refreshJwt;

        Session(String pds, String did, String handle, String accessJwt, String refreshJwt) {
            this.pds = pds;
            this.did = did;
            this.handle = handle;
            this.accessJwt = accessJwt;
            this.refreshJwt = refreshJwt;
        }
    }

    /** What a reply points at: a post's address (at://…) and the hash of its content. */
    static final class Ref {
        final String uri, cid;

        Ref(String uri, String cid) {
            this.uri = uri;
            this.cid = cid;
        }

        JSONObject json() throws JSONException {
            return new JSONObject().put("uri", uri).put("cid", cid);
        }

        static Ref of(JSONObject o) {
            return o == null ? null : new Ref(o.optString("uri"), o.optString("cid"));
        }

        /** The post's page on bsky.app. */
        String web(String handle) {
            return "https://bsky.app/profile/" + handle + "/post/" + uri.substring(uri.lastIndexOf('/') + 1);
        }
    }

    /** An error Bluesky answered with, put in words for the user. */
    static final class Failure extends IOException {
        final int status;
        /** Bluesky's own name for the error, such as ExpiredToken. */
        final String error;

        Failure(int status, String error, String message) {
            super(message);
            this.status = status;
            this.error = error;
        }

        /** The session's token is no longer taken: sign in again. */
        boolean expired() {
            return status == 401 || error.equals("ExpiredToken") || error.equals("InvalidToken");
        }
    }

    private Bsky() {}

    static Session login(String identifier, String appPassword) throws IOException {
        identifier = identifier.trim();
        if (identifier.startsWith("@")) identifier = identifier.substring(1);
        try {
            JSONObject body = new JSONObject().put("identifier", identifier).put("password", appPassword.trim());
            JSONObject r = call("POST", ENTRYWAY + "/xrpc/com.atproto.server.createSession", null, body);
            return session(r, ENTRYWAY);
        } catch (JSONException e) {
            throw new IOException("Bluesky ответил непонятно: " + e.getMessage(), e);
        }
    }

    /**
     * A new pair of tokens for a session, without the password (the refresh token lasts about
     * two months; signing in with the password each time is limited by Bluesky).
     */
    static Session refresh(String pds, String refreshJwt) throws IOException {
        try {
            JSONObject r = call("POST", pds + "/xrpc/com.atproto.server.refreshSession", refreshJwt, null);
            return session(r, pds);
        } catch (JSONException e) {
            throw new IOException("Bluesky ответил непонятно: " + e.getMessage(), e);
        }
    }

    private static Session session(JSONObject r, String fallbackPds) throws JSONException {
        String pds = fallbackPds;
        JSONArray services = r.optJSONObject("didDoc") == null ? null : r.getJSONObject("didDoc").optJSONArray("service");
        if (services != null) {
            for (int i = 0; i < services.length(); i++) {
                JSONObject s = services.getJSONObject(i);
                if (s.optString("id").endsWith("#atproto_pds") && s.optString("serviceEndpoint").startsWith("https://")) {
                    pds = s.getString("serviceEndpoint");
                }
            }
        }
        return new Session(pds, r.getString("did"), r.getString("handle"), r.getString("accessJwt"),
                r.optString("refreshJwt", ""));
    }

    /** Posts {@code text}; as a reply when {@code root} and {@code parent} are given. */
    static Ref post(Session s, String text, String lang, Ref root, Ref parent) throws IOException {
        return post(s, text, lang, root, parent, null);
    }

    /**
     * Uploads a picture (JPEG bytes); the answer is the "blob" a post's images refer to. A
     * blob no post refers to is dropped by the server after a while.
     */
    static JSONObject uploadBlob(Session s, byte[] jpeg) throws IOException {
        try {
            return send("POST", s.pds + "/xrpc/com.atproto.repo.uploadBlob", s.accessJwt, jpeg, "image/jpeg").getJSONObject("blob");
        } catch (JSONException e) {
            throw new IOException("Bluesky ответил непонятно: " + e.getMessage(), e);
        }
    }

    /**
     * Posts {@code text} with pictures: {@code images} [{blob, alt, w, h}…] (blobs from
     * {@link #uploadBlob}), or null.
     */
    static Ref post(Session s, String text, String lang, Ref root, Ref parent, JSONArray images) throws IOException {
        try {
            JSONObject record = new JSONObject()
                    .put("$type", "app.bsky.feed.post")
                    .put("text", text)
                    .put("createdAt", now());
            if (lang != null && !lang.isEmpty()) record.put("langs", new JSONArray().put(lang));
            if (root != null && parent != null) {
                record.put("reply", new JSONObject().put("root", root.json()).put("parent", parent.json()));
            }
            JSONArray facets = facets(s, text);
            if (facets.length() > 0) record.put("facets", facets);
            if (images != null && images.length() > 0) {
                JSONArray list = new JSONArray();
                for (int i = 0; i < images.length(); i++) {
                    JSONObject im = images.getJSONObject(i);
                    JSONObject one = new JSONObject().put("image", im.getJSONObject("blob")).put("alt", im.optString("alt", ""));
                    if (im.optInt("w") > 0 && im.optInt("h") > 0) {
                        one.put("aspectRatio", new JSONObject().put("width", im.getInt("w")).put("height", im.getInt("h")));
                    }
                    list.put(one);
                }
                record.put("embed", new JSONObject().put("$type", "app.bsky.embed.images").put("images", list));
            }
            JSONObject body = new JSONObject()
                    .put("repo", s.did)
                    .put("collection", "app.bsky.feed.post")
                    .put("record", record);
            JSONObject r = call("POST", s.pds + "/xrpc/com.atproto.repo.createRecord", s.accessJwt, body);
            return new Ref(r.getString("uri"), r.getString("cid"));
        } catch (JSONException e) {
            throw new IOException("Bluesky ответил непонятно: " + e.getMessage(), e);
        }
    }

    /** Bluesky's public reading service: threads as everyone sees them, no sign-in needed. */
    static final String APPVIEW = "https://public.api.bsky.app";

    /** One post of a thread found for deletion. */
    static final class Found {
        final String uri, text;

        Found(String uri, String text) {
            this.uri = uri;
            this.text = text;
        }
    }

    /**
     * The user's own posts of the thread that {@code link} points into: its first post and the
     * chain of the user's replies under it (replies of other people are not the user's to
     * delete and are left out; so is anything under them). If the link points to a post in the
     * middle of the user's own thread, the whole thread from its first post is found.
     */
    static java.util.List<Found> findThread(Session s, String link) throws IOException {
        PostLink l = PostLink.parse(link);
        if (l == null) throw new IOException("Это не похоже на ссылку на пост Bluesky. Нужна ссылка вида https://bsky.app/profile/…/post/…");
        String did = l.byDid() ? l.actor : resolvePublic(l.actor);
        if (!did.equals(s.did)) throw new IOException("Это пост другого аккаунта. Удалять можно только свои посты (@" + s.handle + ").");
        try {
            JSONObject thread = getThread(l.uri(did));
            // A post in the middle: start from the thread's first post if it is the user's too.
            JSONObject record = thread.getJSONObject("post").optJSONObject("record");
            JSONObject reply = record == null ? null : record.optJSONObject("reply");
            if (reply != null && reply.optJSONObject("root") != null) {
                String root = reply.getJSONObject("root").optString("uri");
                if (root.startsWith("at://" + s.did + "/")) thread = getThread(root);
            }
            java.util.List<Found> out = new java.util.ArrayList<>();
            collect(thread, s.did, out);
            if (out.isEmpty()) throw new IOException("В этом треде нет ваших постов.");
            return out;
        } catch (JSONException e) {
            throw new IOException("Bluesky ответил непонятно: " + e.getMessage(), e);
        }
    }

    private static JSONObject getThread(String uri) throws IOException, JSONException {
        JSONObject r = call("GET", APPVIEW + "/xrpc/app.bsky.feed.getPostThread?depth=1000&parentHeight=0&uri="
                + URLEncoder.encode(uri, "UTF-8"), null, null);
        JSONObject t = r.getJSONObject("thread");
        if (!t.has("post")) throw new IOException("Пост не найден: возможно, он уже удалён.");
        return t;
    }

    private static void collect(JSONObject view, String did, java.util.List<Found> out) throws JSONException {
        JSONObject post = view.optJSONObject("post");
        if (post == null) return;
        JSONObject author = post.optJSONObject("author");
        if (author == null || !did.equals(author.optString("did"))) return;
        JSONObject record = post.optJSONObject("record");
        out.add(new Found(post.getString("uri"), record == null ? "" : record.optString("text")));
        JSONArray replies = view.optJSONArray("replies");
        if (replies == null) return;
        for (int i = 0; i < replies.length(); i++) {
            JSONObject r = replies.optJSONObject(i);
            if (r != null) collect(r, did, out);
        }
    }

    private static String resolvePublic(String handle) throws IOException {
        try {
            JSONObject r = call("GET", APPVIEW + "/xrpc/com.atproto.identity.resolveHandle?handle="
                    + URLEncoder.encode(handle, "UTF-8"), null, null);
            return r.getString("did");
        } catch (JSONException | Failure e) {
            throw new IOException("Не нашёл аккаунт @" + handle + ".");
        }
    }

    /** Deletes one of the user's posts by its at:// address. */
    static void delete(Session s, String uri) throws IOException {
        if (!uri.startsWith("at://" + s.did + "/app.bsky.feed.post/")) {
            throw new IOException("Это не ваш пост: " + uri);
        }
        try {
            JSONObject body = new JSONObject()
                    .put("repo", s.did)
                    .put("collection", "app.bsky.feed.post")
                    .put("rkey", uri.substring(uri.lastIndexOf('/') + 1));
            call("POST", s.pds + "/xrpc/com.atproto.repo.deleteRecord", s.accessJwt, body);
        } catch (JSONException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private static final Map<String, String> dids = new HashMap<>();

    private static JSONArray facets(Session s, String text) throws JSONException {
        JSONArray out = new JSONArray();
        for (Facets.Facet f : Facets.find(text)) {
            JSONObject feature = new JSONObject();
            switch (f.type) {
                case Facets.LINK:
                    feature.put("$type", "app.bsky.richtext.facet#link").put("uri", f.value);
                    break;
                case Facets.TAG:
                    feature.put("$type", "app.bsky.richtext.facet#tag").put("tag", f.value);
                    break;
                default: {
                    String did = resolve(s, f.value);
                    if (did == null) continue; // no such account: stays plain text
                    feature.put("$type", "app.bsky.richtext.facet#mention").put("did", did);
                }
            }
            out.put(new JSONObject()
                    .put("index", new JSONObject().put("byteStart", f.byteStart).put("byteEnd", f.byteEnd))
                    .put("features", new JSONArray().put(feature)));
        }
        return out;
    }

    private static String resolve(Session s, String handle) {
        synchronized (dids) {
            if (dids.containsKey(handle)) return dids.get(handle);
        }
        String did = null;
        try {
            String url = s.pds + "/xrpc/com.atproto.identity.resolveHandle?handle=" + URLEncoder.encode(handle, "UTF-8");
            did = call("GET", url, s.accessJwt, null).optString("did", null);
        } catch (IOException e) {
            // unknown handle or no network: the mention is posted as plain text
        }
        synchronized (dids) {
            dids.put(handle, did);
        }
        return did;
    }

    private static String now() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static JSONObject call(String method, String url, String token, JSONObject body) throws IOException {
        return send(method, url, token, body == null ? null : body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json; charset=utf-8");
    }

    private static JSONObject send(String method, String url, String token, byte[] bytes, String type) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "blue-moecus (Android)");
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            if (bytes != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", type);
                c.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int code = c.getResponseCode();
            String text = read(code < 400 ? c.getInputStream() : c.getErrorStream());
            if (code >= 400) throw failure(code, text);
            try {
                return new JSONObject(text.isEmpty() ? "{}" : text);
            } catch (JSONException e) {
                throw new IOException("Bluesky ответил непонятно (код " + code + ")");
            }
        } catch (java.net.UnknownHostException | java.net.SocketTimeoutException | java.net.ConnectException e) {
            throw new IOException("Нет связи с Bluesky. Проверьте интернет и попробуйте ещё раз.", e);
        } finally {
            c.disconnect();
        }
    }

    private static Failure failure(int code, String text) {
        String error = "", message = "";
        try {
            JSONObject o = new JSONObject(text);
            error = o.optString("error");
            message = o.optString("message");
        } catch (JSONException e) {
            // not JSON: the code says enough
        }
        String words;
        if (code == 401 && error.equals("AuthenticationRequired")) {
            words = "Bluesky не принял имя или пароль приложения. Проверьте, что это пароль приложения (вида xxxx-xxxx-xxxx-xxxx), а не основной пароль.";
        } else if (code == 401) {
            words = "Вход больше не действует. Войдите заново.";
        } else if (code == 429 || error.equals("RateLimitExceeded")) {
            words = "Bluesky просит подождать: слишком много действий подряд. Попробуйте через несколько минут.";
        } else if (error.equals("AccountTakedown") || error.equals("AccountDeactivated")) {
            words = "Аккаунт заблокирован или отключён: " + message;
        } else if (code >= 500) {
            words = "У Bluesky сейчас сбой (код " + code + "). Попробуйте чуть позже.";
        } else {
            words = "Bluesky ответил ошибкой " + code + (message.isEmpty() ? (error.isEmpty() ? "" : ": " + error) : ": " + message);
        }
        return new Failure(code, error, words);
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }
}
