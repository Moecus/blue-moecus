package com.moecus.threader;

import static org.junit.Assert.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;

public class FacetsTest {
    private static String slice(String text, Facets.Facet f) {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        return new String(b, f.byteStart, f.byteEnd - f.byteStart, StandardCharsets.UTF_8);
    }

    @Test
    public void linkAfterCyrillicCountsBytes() {
        String t = "Читай тут: https://example.com/a?b=1.";
        List<Facets.Facet> f = Facets.find(t);
        assertEquals(1, f.size());
        assertEquals(Facets.LINK, f.get(0).type);
        assertEquals("https://example.com/a?b=1", f.get(0).value);
        assertEquals("https://example.com/a?b=1", slice(t, f.get(0)));
    }

    @Test
    public void tagsAndMentions() {
        String t = "Привет @Alice.bsky.social! #рассказ #2024 и #ночь_1";
        List<Facets.Facet> f = Facets.find(t);
        assertEquals(3, f.size());
        int tags = 0;
        for (Facets.Facet x : f) {
            if (x.type.equals(Facets.TAG)) {
                tags++;
                assertEquals("#" + x.value, slice(t, x));
            } else {
                assertEquals(Facets.MENTION, x.type);
                assertEquals("alice.bsky.social", x.value);
                assertEquals("@Alice.bsky.social", slice(t, x));
            }
        }
        assertEquals(2, tags);
    }

    @Test
    public void anchorInLinkIsNotTag() {
        List<Facets.Facet> f = Facets.find("https://x.org/page#part");
        assertEquals(1, f.size());
        assertEquals(Facets.LINK, f.get(0).type);
    }

    @Test
    public void emailIsNotMention() {
        assertEquals(0, Facets.find("пиши на me@mail.ru").size());
    }

    @Test
    public void bracketInLinkKept() {
        List<Facets.Facet> f = Facets.find("(см. https://en.wikipedia.org/wiki/Foo_(bar))");
        assertEquals("https://en.wikipedia.org/wiki/Foo_(bar)", f.get(0).value);
    }
}
