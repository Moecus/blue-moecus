package com.moecus.threader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Links, #tags and @mentions in a post's text. Bluesky shows them as links only if the post
 * says where they are ("facets"), counted in bytes of the text's UTF-8. Pure Java, tested.
 */
final class Facets {
    static final String LINK = "link", TAG = "tag", MENTION = "mention";

    static final class Facet {
        final String type;
        final int byteStart, byteEnd;
        /** The address of a link, the tag without "#", the handle without "@". */
        final String value;

        Facet(String type, int byteStart, int byteEnd, String value) {
            this.type = type;
            this.byteStart = byteStart;
            this.byteEnd = byteEnd;
            this.value = value;
        }
    }

    private static final Pattern URL = Pattern.compile("https?://[^\\s<>\"«»]+");
    private static final Pattern TAGS = Pattern.compile("(?<![\\p{L}\\p{N}_#])#([\\p{L}\\p{N}_]+)");
    private static final Pattern MENTIONS = Pattern.compile(
            "(?<![\\p{L}\\p{N}_@.])@([a-zA-Z0-9]([a-zA-Z0-9-]*[a-zA-Z0-9])?(\\.[a-zA-Z0-9]([a-zA-Z0-9-]*[a-zA-Z0-9])?)+)");
    /** Punctuation that ends a sentence rather than the link: "см. https://x.ru/a." */
    private static final String TRAIL = ".,;:!?…)»\"'";

    private Facets() {}

    static List<Facet> find(String text) {
        List<Facet> out = new ArrayList<>();
        List<int[]> links = new ArrayList<>();
        Matcher m = URL.matcher(text);
        while (m.find()) {
            int end = m.end();
            while (end > m.start() && TRAIL.indexOf(text.charAt(end - 1)) >= 0) {
                // A closing bracket that belongs to the link (wikipedia/Foo_(bar)) stays.
                if (text.charAt(end - 1) == ')' && balanced(text.substring(m.start(), end))) break;
                end--;
            }
            String url = text.substring(m.start(), end);
            if (url.length() <= "https://".length()) continue;
            out.add(new Facet(LINK, bytes(text, m.start()), bytes(text, end), url));
            links.add(new int[] {m.start(), end});
        }
        m = TAGS.matcher(text);
        while (m.find()) {
            String tag = m.group(1);
            if (tag.chars().allMatch(Character::isDigit) || inside(links, m.start())) continue;
            out.add(new Facet(TAG, bytes(text, m.start()), bytes(text, m.end()), tag));
        }
        m = MENTIONS.matcher(text);
        while (m.find()) {
            if (inside(links, m.start())) continue;
            out.add(new Facet(MENTION, bytes(text, m.start()), bytes(text, m.end()), m.group(1).toLowerCase()));
        }
        return out;
    }

    private static boolean balanced(String s) {
        int open = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '(') open++;
            else if (s.charAt(i) == ')') open--;
        }
        return open >= 0;
    }

    private static boolean inside(List<int[]> ranges, int at) {
        for (int[] r : ranges) if (at >= r[0] && at < r[1]) return true;
        return false;
    }

    /** The UTF-8 byte offset of char offset {@code i}. */
    static int bytes(String text, int i) {
        return text.substring(0, i).getBytes(StandardCharsets.UTF_8).length;
    }
}
