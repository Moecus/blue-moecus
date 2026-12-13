package com.moecus.threader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A post's address as the user pastes it: a bsky.app link
 * (https://bsky.app/profile/name.bsky.social/post/3kxyz…) or an at:// address. Pure Java, tested.
 */
final class PostLink {
    /** The account: a handle (name.bsky.social) or a DID (did:plc:…). */
    final String actor;
    /** The post's record key, the last part of its address. */
    final String rkey;

    private PostLink(String actor, String rkey) {
        this.actor = actor;
        this.rkey = rkey;
    }

    private static final Pattern WEB = Pattern.compile(
            "https?://(?:www\\.)?bsky\\.app/profile/([^/?#\\s]+)/post/([A-Za-z0-9._~:-]+)");
    private static final Pattern AT = Pattern.compile(
            "at://([^/\\s]+)/app\\.bsky\\.feed\\.post/([A-Za-z0-9._~:-]+)");

    /** The link found in {@code text}, or null. */
    static PostLink parse(String text) {
        if (text == null) return null;
        Matcher m = WEB.matcher(text);
        if (m.find()) return new PostLink(m.group(1).toLowerCase().replaceFirst("^@", ""), m.group(2));
        m = AT.matcher(text);
        if (m.find()) return new PostLink(m.group(1), m.group(2));
        return null;
    }

    boolean byDid() {
        return actor.startsWith("did:");
    }

    String uri(String did) {
        return "at://" + did + "/app.bsky.feed.post/" + rkey;
    }
}
