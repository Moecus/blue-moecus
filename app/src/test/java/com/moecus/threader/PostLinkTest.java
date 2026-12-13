package com.moecus.threader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PostLinkTest {
    @Test
    public void webLink() {
        PostLink l = PostLink.parse("Смотри: https://bsky.app/profile/Moecus.bsky.social/post/3lbxyzabc2k2 ну вот");
        assertEquals("moecus.bsky.social", l.actor);
        assertEquals("3lbxyzabc2k2", l.rkey);
        assertTrue(!l.byDid());
        assertEquals("at://did:plc:abc/app.bsky.feed.post/3lbxyzabc2k2", l.uri("did:plc:abc"));
    }

    @Test
    public void webLinkWithDid() {
        PostLink l = PostLink.parse("https://bsky.app/profile/did:plc:abc123/post/3lb?ref=x");
        assertEquals("did:plc:abc123", l.actor);
        assertEquals("3lb", l.rkey);
        assertTrue(l.byDid());
    }

    @Test
    public void atUri() {
        PostLink l = PostLink.parse("at://did:plc:abc/app.bsky.feed.post/3kk");
        assertEquals("did:plc:abc", l.actor);
        assertEquals("3kk", l.rkey);
    }

    @Test
    public void notALink() {
        assertEquals(null, PostLink.parse("https://bsky.app/profile/x"));
        assertEquals(null, PostLink.parse(""));
    }
}
