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
        final String pds, did, handle, accessJwt;

        Session(String pds, String did, String handle, String accessJwt) {
            this.pds = pds;
            this.did = did;
            this.handle = handle;
            this.accessJwt = accessJwt;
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

        Failure(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private Bsky() {}

    static Session login(String identifier, String appPassword) throws IOException {
        identifier = identifier.trim();
        if (identifier.startsWith("@")) identifier = identifier.substring(1);
        try {
            JSONObject body = new JSONObject().put("identifier", identifier).put("password", appPassword.trim());
            JSONObject r = call("POST", ENTRYWAY + "/xrpc/com.atproto.server.createSession", null, body);
            String pds = ENTRYWAY;
            JSONArray services = r.optJSONObject("didDoc") == null ? null : r.getJSONObject("didDoc").optJSONArray("service");
            if (services != null) {
                for (int i = 0; i < services.length(); i++) {
                    JSONObject s = services.getJSONObject(i);
                    if (s.optString("id").endsWith("#atproto_pds") && s.optString("serviceEndpoint").startsWith("https://")) {
                        pds = s.getString("serviceEndpoint");
                    }
                }
            }
            return new Session(pds, r.getString("did"), r.getString("handle"), r.getString("accessJwt"));
        } catch (JSONException e) {
            throw new IOException("Bluesky ответил непонятно: " + e.getMessage(), e);
        }
    }

    /** Posts {@code text}; as a reply when {@code root} and {@code parent} are given. */
    static Ref post(Session s, String text, String lang, Ref root, Ref parent) throws IOException {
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
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "bluesky-threader (Android)");
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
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
        return new Failure(code, words);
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
