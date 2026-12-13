package com.moecus.threader;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Cuts a long text into posts of at most {@link #LIMIT} characters (graphemes, as Bluesky
 * counts them). Pure Java, tested in app/src/test.
 *
 * <p>Where a post may end, best first: a paragraph end, a sentence end, after a comma or
 * before a dash, between two words. A post that is nearly full ends at the best of these
 * places that still fills it well enough. When a post ends in the middle of a sentence it
 * ends with "…" and the next post starts with "…". A line holding only {@link #BREAK}
 * forces a new post there (the line itself is not posted).
 */
final class Splitter {
    static final int LIMIT = 300;
    static final String ELLIPSIS = "…";
    static final String BREAK = "===";

    // Where a post may end after a word; higher is better.
    static final int WORD = 0, CLAUSE = 1, SENTENCE = 2, PARAGRAPH = 3;
    // How full a post must be before a place of this kind is taken (share of the room).
    private static final double[] MIN_FILL = {0, 0.70, 0.50, 0.35};

    private static final Pattern FORCED = Pattern.compile("(?m)^[ \\t]*" + BREAK + "[ \\t]*$");
    private static final Pattern WS = Pattern.compile("\\s+");

    private Splitter() {}

    /** The posts for {@code text}; numbered "1/N" on a line of their own if asked (and N > 1). */
    static List<String> split(String text, boolean numbered) {
        return split(text, numbered, LIMIT);
    }

    static List<String> split(String text, boolean numbered, int limit) {
        if (!numbered) return pack(text, limit);
        // The number's room depends on how many posts there are: repeat until it settles.
        int digits = 1;
        List<String> posts = pack(text, limit - suffix(digits, digits));
        for (int i = 0; i < 4; i++) {
            int d = String.valueOf(posts.size()).length();
            if (d <= digits) break;
            digits = d;
            posts = pack(text, limit - suffix(digits, digits));
        }
        if (posts.size() < 2) return posts;
        List<String> out = new ArrayList<>(posts.size());
        for (int i = 0; i < posts.size(); i++) out.add(posts.get(i) + "\n" + (i + 1) + "/" + posts.size());
        return out;
    }

    /**
     * For the queue: the text cut at lines of {@link #BREAK} into separate items, each one
     * a post or (if longer than a post) a thread of its own.
     */
    static List<List<String>> splitMany(String text, boolean numbered) {
        List<List<String>> out = new ArrayList<>();
        if (text == null) return out;
        for (String piece : FORCED.split(text.replace("\r\n", "\n").replace('\r', '\n'))) {
            List<String> posts = split(piece, numbered);
            if (!posts.isEmpty()) out.add(posts);
        }
        return out;
    }

    /** "\n" + "12/34": the room the number takes. */
    private static int suffix(int digitsI, int digitsN) {
        return 1 + digitsI + 1 + digitsN;
    }

    /**
     * Graphemes: what a person sees as one character, as Bluesky counts them (an emoji with a
     * skin tone, a flag, a family emoji, a letter with an accent mark: one each). Done by hand
     * rather than with BreakIterator, which counts these differently from one Java to another.
     */
    static int length(String s) {
        int n = 0, i = 0, regional = 0;
        boolean join = false;
        while (i < s.length()) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            if (c == 0x200D) { // zero-width joiner: the next character joins this one
                join = true;
                continue;
            }
            if (join || extends_(c)) {
                join = false;
                continue;
            }
            if (c >= 0x1F1E6 && c <= 0x1F1FF) { // flags: two regional letters make one
                if (regional++ % 2 == 1) continue;
            } else {
                regional = 0;
            }
            if (c == '\n' && n > 0 && i >= 2 && s.charAt(i - 2) == '\r') continue; // \r\n is one
            n++;
        }
        return n;
    }

    /** A character that belongs to the one before it. */
    private static boolean extends_(int c) {
        int t = Character.getType(c);
        return t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK || t == Character.COMBINING_SPACING_MARK
                || (c >= 0xFE00 && c <= 0xFE0F) // variation selectors (emoji style)
                || (c >= 0x1F3FB && c <= 0x1F3FF) // skin tones
                || (c >= 0xE0020 && c <= 0xE007F); // tag letters (flags of England, Scotland)
    }

    private static List<String> pack(String text, int limit) {
        List<String> posts = new ArrayList<>();
        if (text == null) return posts;
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        for (String chunk : FORCED.split(text)) {
            chunk = chunk.trim();
            if (!chunk.isEmpty()) packChunk(chunk, limit, posts);
        }
        return posts;
    }

    /** One piece of text between forced breaks. */
    private static void packChunk(String chunk, int limit, List<String> posts) {
        // Words and the whitespace after each (kept as it is, so line breaks survive).
        List<String> words = new ArrayList<>(), gaps = new ArrayList<>();
        java.util.regex.Matcher m = WS.matcher(chunk);
        int at = 0;
        while (m.find()) {
            words.add(chunk.substring(at, m.start()));
            gaps.add(m.group());
            at = m.end();
        }
        words.add(chunk.substring(at));
        gaps.add("");

        boolean continued = false; // this post goes on with a sentence the last one broke
        int a = 0;
        while (a < words.size()) {
            String head = continued && !startsWithEllipsis(words.get(a)) ? ELLIPSIS : "";
            // The farthest word that still fits, and the text of each candidate end.
            int last = words.size() - 1, maxB = -1;
            StringBuilder body = new StringBuilder(head);
            List<String> texts = new ArrayList<>();
            for (int b = a; b <= last; b++) {
                if (b > a) body.append(gaps.get(b - 1));
                body.append(words.get(b));
                String t = b == last ? body.toString() : close(body.toString(), quality(words, gaps, b));
                if (length(t) > limit) break;
                texts.add(t);
                maxB = b;
            }
            if (maxB < a) {
                // One word longer than a post (a very long link): cut it where it must be cut.
                String w = words.get(a);
                int room = limit - length(head) - ELLIPSIS.length();
                int cut = graphemeOffset(w, Math.max(1, room));
                posts.add(head + w.substring(0, cut) + ELLIPSIS);
                words.set(a, w.substring(cut));
                continued = true;
                continue;
            }
            int b = maxB;
            if (maxB < last) {
                b = choose(words, gaps, a, maxB, texts, limit);
            }
            posts.add(texts.get(b - a).trim());
            continued = b < last && quality(words, gaps, b) < SENTENCE;
            a = b + 1;
        }
    }

    /** The best place to end a post that cannot hold the rest of the text. */
    private static int choose(List<String> words, List<String> gaps, int a, int maxB, List<String> texts, int limit) {
        for (int q = PARAGRAPH; q > WORD; q--) {
            for (int b = maxB; b >= a; b--) {
                if (quality(words, gaps, b) < q) continue;
                if (length(texts.get(b - a)) < MIN_FILL[q] * limit) break; // only shorter ones further back
                return b;
            }
        }
        return maxB;
    }

    /** How good a place the gap after word {@code i} is to end a post. */
    static int quality(List<String> words, List<String> gaps, int i) {
        if (i >= words.size() - 1) return PARAGRAPH;
        if (gaps.get(i).indexOf('\n') >= 0) return PARAGRAPH;
        String w = words.get(i), next = words.get(i + 1);
        if (endsSentence(w) && startsSentence(next)) return SENTENCE;
        char end = lastChar(w);
        if (end == ',' || end == ';' || end == ':' || isDash(next)) return CLAUSE;
        return WORD;
    }

    private static boolean endsSentence(String w) {
        int i = w.length() - 1;
        while (i >= 0 && "»\"”'’)]".indexOf(w.charAt(i)) >= 0) i--;
        return i >= 0 && ".!?…".indexOf(w.charAt(i)) >= 0;
    }

    private static boolean startsSentence(String w) {
        if (w.isEmpty()) return true;
        int c = w.codePointAt(0);
        return Character.isUpperCase(c) || Character.isDigit(c) || "«\"“„'(—–-".indexOf(c) >= 0;
    }

    private static boolean isDash(String w) {
        return w.startsWith("—") || w.startsWith("–") || w.equals("-");
    }

    private static char lastChar(String w) {
        return w.isEmpty() ? ' ' : w.charAt(w.length() - 1);
    }

    private static boolean startsWithEllipsis(String w) {
        return w.startsWith(ELLIPSIS) || w.startsWith("...");
    }

    /** The post's text if it ends here: "…" added when it ends inside a sentence. */
    private static String close(String body, int quality) {
        if (quality >= SENTENCE) return body;
        String t = trimEnd(body);
        if (t.endsWith(ELLIPSIS) || t.endsWith("...")) return t;
        // "дверь," + "…" reads badly: the comma (or colon, dash) gives way to the dots.
        int i = t.length();
        while (i > 0 && ",;:—–- ".indexOf(t.charAt(i - 1)) >= 0) i--;
        return t.substring(0, i) + ELLIPSIS;
    }

    /** String.stripTrailing() needs Android 13; the app runs from Android 10. */
    private static String trimEnd(String s) {
        int i = s.length();
        while (i > 0 && Character.isWhitespace(s.charAt(i - 1))) i--;
        return s.substring(0, i);
    }

    /** The char offset of the first {@code n} graphemes of {@code s}. */
    private static int graphemeOffset(String s, int n) {
        int off = 0;
        while (off < s.length()) {
            int next = off + Character.charCount(s.codePointAt(off));
            while (next < s.length() && length(s.substring(0, next + Character.charCount(s.codePointAt(next)))) == length(s.substring(0, next))) {
                next += Character.charCount(s.codePointAt(next));
            }
            if (length(s.substring(0, next)) > n) break;
            off = next;
        }
        return Math.max(off, Math.min(1, s.length()));
    }
}
