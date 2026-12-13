package com.moecus.threader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class SplitterTest {
    private static final String STORY =
            "Она открыла дверь и увидела пустую комнату. На полу лежал старый ковёр, "
            + "на подоконнике стояла чашка с остывшим чаем, а в углу тикали часы, которые "
            + "никто не заводил уже много лет. Она подошла ближе, прислушалась и вдруг поняла, "
            + "что часы идут назад.\n\n"
            + "— Кто здесь? — спросила она, но никто не ответил. Только ветер за окном "
            + "шевелил ветки старой яблони, и тени от них ползали по стенам, словно "
            + "пытались что-то сказать. Она сделала ещё шаг, и половица скрипнула так "
            + "громко, что она вздрогнула и замерла на месте, не решаясь двинуться дальше.\n\n"
            + "Утром соседи нашли дверь открытой, а комнату — пустой.";

    @Test
    public void shortTextIsOnePostWithoutNumber() {
        List<String> p = Splitter.split("Привет, мир!", true);
        assertEquals(1, p.size());
        assertEquals("Привет, мир!", p.get(0));
    }

    @Test
    public void everyPostFits() {
        for (boolean numbered : new boolean[] {false, true}) {
            for (String post : Splitter.split(STORY, numbered)) {
                assertTrue(post, Splitter.length(post) <= Splitter.LIMIT);
                assertFalse(post.isEmpty());
            }
        }
    }

    @Test
    public void nothingIsLost() {
        List<String> p = Splitter.split(STORY, false);
        assertTrue(p.size() > 1);
        StringBuilder all = new StringBuilder();
        for (String s : p) all.append(s.replace("…", " ")).append(' ');
        assertEquals(words(STORY.replace("…", " ")), words(all.toString()));
    }

    @Test
    public void midSentenceBreakGetsEllipsisOnBothSides() {
        // One long sentence: it has to be cut inside.
        StringBuilder sb = new StringBuilder("Она шла");
        for (int i = 0; i < 80; i++) sb.append(" дальше");
        sb.append(".");
        List<String> p = Splitter.split(sb.toString(), false);
        assertTrue(p.size() > 1);
        assertTrue(p.get(0), p.get(0).endsWith("…"));
        assertTrue(p.get(1), p.get(1).startsWith("…"));
        assertFalse(p.get(p.size() - 1).endsWith("…"));
    }

    @Test
    public void sentenceBreakHasNoEllipsis() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) sb.append("Это предложение номер ").append(i).append(" в длинной истории. ");
        List<String> p = Splitter.split(sb.toString(), false);
        assertTrue(p.size() > 1);
        for (String s : p) {
            assertTrue(s, s.endsWith("."));
            assertTrue(s, s.startsWith("Это"));
        }
    }

    @Test
    public void commaGivesWayToEllipsis() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) sb.append("слово, ");
        sb.append("конец.");
        for (String s : Splitter.split(sb.toString(), false)) assertFalse(s, s.contains(",…"));
    }

    @Test
    public void paragraphsArePreferred() {
        String a = "Первый абзац довольно короткий, но законченный и вполне самостоятельный, "
                + "с парой подробностей, чтобы занять место в посте.";
        String b = "Второй абзац. " + "Он длиннее первого и продолжается дальше. ".repeat(8);
        List<String> p = Splitter.split(a + "\n\n" + b, false);
        assertEquals(a, p.get(0));
    }

    @Test
    public void forcedBreak() {
        List<String> p = Splitter.split("Один.\n===\nДва.", false);
        assertEquals(List.of("Один.", "Два."), p);
    }

    @Test
    public void numbering() {
        List<String> p = Splitter.split(STORY, true);
        assertTrue(p.size() > 1);
        for (int i = 0; i < p.size(); i++) assertTrue(p.get(i), p.get(i).endsWith("\n" + (i + 1) + "/" + p.size()));
    }

    @Test
    public void numberingWithTwoDigitsStillFits() {
        String s = "Короткое предложение здесь стоит. ".repeat(200);
        List<String> p = Splitter.split(s, true);
        assertTrue(p.size() >= 10);
        for (String post : p) assertTrue(post, Splitter.length(post) <= Splitter.LIMIT);
    }

    @Test
    public void hugeWordIsCut() {
        String url = "https://example.com/" + "a".repeat(700);
        List<String> p = Splitter.split(url, false);
        assertTrue(p.size() >= 3);
        for (String post : p) assertTrue(Splitter.length(post) <= Splitter.LIMIT);
    }

    @Test
    public void emojiCountAsOne() {
        assertEquals(1, Splitter.length("👍🏽"));
        assertEquals(3, Splitter.length("а…б"));
        assertEquals(2, Splitter.length("🇷🇺🇺🇦"));
        assertEquals(1, Splitter.length("👨‍👩‍👧"));
        assertEquals(1, Splitter.length("❤️"));
        assertEquals(1, Splitter.length("й")); // и + combining breve
        assertEquals(4, Splitter.length("ёжик"));
    }

    @Test
    public void lineBreaksInsidePostKept() {
        List<String> p = Splitter.split("— Да?\n— Нет.", false);
        assertEquals("— Да?\n— Нет.", p.get(0));
    }

    @Test
    public void existingEllipsisNotDoubled() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 60; i++) sb.append("и тут… ");
        for (String s : Splitter.split(sb.toString(), false)) {
            assertFalse(s, s.contains("……"));
        }
    }

    @Test
    public void splitManyMakesItems() {
        String longOne = "Длинное предложение для треда. ".repeat(15);
        List<List<String>> items = Splitter.splitMany("Первый пост.\n===\n" + longOne + "\n===\n\n===\nТретий.", false);
        assertEquals(3, items.size());
        assertEquals(List.of("Первый пост."), items.get(0));
        assertTrue(items.get(1).size() > 1);
        assertEquals(List.of("Третий."), items.get(2));
    }

    private static String words(String s) {
        return String.join(" ", s.trim().split("\\s+"));
    }
}
