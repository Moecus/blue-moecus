package com.moecus.threader;

import android.content.Context;
import java.io.IOException;
import org.json.JSONObject;

/**
 * A signed-in session to post with. Signing in with the password is limited by Bluesky (a few
 * dozen times in five minutes, a few hundred a day), so the session is kept (encrypted, see
 * {@link Creds}) and renewed with its refresh token; the password is used only when that fails.
 */
final class Sessions {
    /** Bluesky's access token lasts about two hours; renewed well before. */
    private static final long FRESH_MS = 90 * 60 * 1000L;

    private Sessions() {}

    static synchronized Bsky.Session get(Context c) throws IOException {
        String password = Creds.password(c);
        if (password == null) throw new IOException("Сначала войдите в аккаунт Bluesky.");
        try {
            String saved = Creds.session(c);
            if (saved != null) {
                JSONObject o = new JSONObject(saved);
                Bsky.Session s = new Bsky.Session(o.getString("pds"), o.getString("did"), o.getString("handle"),
                        o.getString("access"), o.optString("refresh"));
                if (System.currentTimeMillis() - o.getLong("at") < FRESH_MS) return s;
                if (!s.refreshJwt.isEmpty()) {
                    try {
                        return keep(c, Bsky.refresh(s.pds, s.refreshJwt));
                    } catch (Bsky.Failure f) {
                        // refresh token expired or revoked: sign in again below
                    }
                }
            }
        } catch (org.json.JSONException e) {
            // unreadable: sign in again
        }
        return fresh(c);
    }

    /** Signs in with the password (when the kept session was refused). */
    static synchronized Bsky.Session fresh(Context c) throws IOException {
        String password = Creds.password(c);
        if (password == null) throw new IOException("Сначала войдите в аккаунт Bluesky.");
        return keep(c, Bsky.login(Creds.handle(c), password));
    }

    /** Posts with the session, signing in afresh once if Bluesky no longer takes it. */
    static Bsky.Ref post(Context c, Bsky.Session[] s, String text, String lang, Bsky.Ref root, Bsky.Ref parent) throws IOException {
        return post(c, s, text, lang, root, parent, null);
    }

    /**
     * The same with pictures: {@code media} [{f, w, h, alt}…] (files of {@link Images}), each
     * uploaded first. The files are not deleted here: the caller does it once the post is out.
     */
    static Bsky.Ref post(Context c, Bsky.Session[] s, String text, String lang, Bsky.Ref root, Bsky.Ref parent,
                         org.json.JSONArray media) throws IOException {
        try {
            return Bsky.post(s[0], text, lang, root, parent, upload(c, s[0], media));
        } catch (Bsky.Failure f) {
            if (!f.expired()) throw f;
            s[0] = fresh(c);
            return Bsky.post(s[0], text, lang, root, parent, upload(c, s[0], media));
        }
    }

    private static org.json.JSONArray upload(Context c, Bsky.Session s, org.json.JSONArray media) throws IOException {
        if (media == null || media.length() == 0) return null;
        org.json.JSONArray out = new org.json.JSONArray();
        try {
            for (int i = 0; i < media.length() && i < Images.PER_POST; i++) {
                JSONObject m = media.getJSONObject(i);
                JSONObject blob = Bsky.uploadBlob(s, Images.read(c, m.getString("f")));
                out.put(new JSONObject().put("blob", blob).put("alt", m.optString("alt", ""))
                        .put("w", m.optInt("w")).put("h", m.optInt("h")));
            }
        } catch (org.json.JSONException e) {
            throw new IOException("Ошибка в данных картинки: " + e.getMessage(), e);
        }
        return out;
    }

    /** Deletes the picture files of one post (after it is out). */
    static void dropFiles(Context c, org.json.JSONArray media) {
        if (media == null) return;
        for (int i = 0; i < media.length(); i++) {
            JSONObject m = media.optJSONObject(i);
            if (m != null) Images.delete(c, m.optString("f"));
        }
    }

    static Bsky.Session keep(Context c, Bsky.Session s) {
        try {
            Creds.saveSession(c, new JSONObject().put("pds", s.pds).put("did", s.did).put("handle", s.handle)
                    .put("access", s.accessJwt).put("refresh", s.refreshJwt).put("at", System.currentTimeMillis()).toString());
        } catch (org.json.JSONException e) {
            // not kept
        }
        return s;
    }
}
