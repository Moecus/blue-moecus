package com.moecus.threader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.Test;

public class ScheduleTest {
    private static final ZoneId Z = ZoneId.of("Europe/Moscow");
    private static final long M = Schedule.MINUTE, H = 60 * M;

    private static long at(int d, int h, int m) {
        return LocalDateTime.of(2026, 12, d, h, m).atZone(Z).toInstant().toEpochMilli();
    }

    private static int hour(long t) {
        return java.time.Instant.ofEpochMilli(t).atZone(Z).getHour();
    }

    @Test
    public void everyHourFromNow() {
        Schedule s = new Schedule();
        s.everyMs = H;
        long now = at(13, 10, 0);
        long[] t = s.plan(3, now, 0, null, null, Z);
        assertEquals(now, t[0]);
        assertEquals(now + H, t[1]);
        assertEquals(now + 2 * H, t[2]);
    }

    @Test
    public void everyKeepsGapAfterLastPosted() {
        Schedule s = new Schedule();
        s.everyMs = 2 * H;
        long now = at(13, 10, 0);
        long[] t = s.plan(1, now, now - 30 * M, null, null, Z);
        assertEquals(now + 90 * M, t[0]);
    }

    @Test
    public void windowSkipsNight() {
        Schedule s = new Schedule();
        s.everyMs = 2 * H;
        s.window = true;
        s.fromMin = 9 * 60;
        s.toMin = 23 * 60;
        long now = at(13, 20, 0);
        long[] t = s.plan(3, now, 0, null, null, Z);
        assertEquals(at(13, 20, 0), t[0]);
        assertEquals(at(13, 22, 0), t[1]);
        assertEquals(at(14, 9, 0), t[2]); // 00:00 is outside: the next morning
    }

    @Test
    public void windowAcrossMidnight() {
        Schedule s = new Schedule();
        s.everyMs = 3 * H;
        s.window = true;
        s.fromMin = 22 * 60;
        s.toMin = 6 * 60;
        long now = at(13, 15, 0);
        long[] t = s.plan(4, now, 0, null, null, Z);
        assertEquals(at(13, 22, 0), t[0]);
        assertEquals(at(14, 1, 0), t[1]);
        assertEquals(at(14, 4, 0), t[2]);
        assertEquals(at(14, 22, 0), t[3]); // 07:00 is outside: the next night
    }

    @Test
    public void spreadOverNight() {
        Schedule s = new Schedule();
        s.mode = Schedule.SPREAD;
        s.startAt = at(13, 23, 0);
        s.endAt = at(14, 7, 0);
        long[] t = s.plan(5, at(13, 12, 0), 0, null, null, Z);
        assertEquals(at(13, 23, 0), t[0]);
        assertEquals(at(14, 1, 0), t[1]);
        assertEquals(at(14, 7, 0), t[4]);
    }

    @Test
    public void spreadOverWeekOnlyDaytime() {
        Schedule s = new Schedule();
        s.mode = Schedule.SPREAD;
        s.startAt = at(14, 0, 0);
        s.endAt = at(21, 0, 0);
        s.window = true;
        s.fromMin = 10 * 60;
        s.toMin = 20 * 60;
        long[] t = s.plan(15, at(13, 12, 0), 0, null, null, Z);
        for (long x : t) assertTrue("" + hour(x), hour(x) >= 10 && (hour(x) < 20 || x % H == 0));
        assertEquals(at(14, 10, 0), t[0]);
        assertEquals(at(20, 20, 0), t[14]);
        for (int i = 1; i < t.length; i++) assertTrue(t[i] > t[i - 1]);
    }

    @Test
    public void jitterStaysCloseAndStable() {
        Schedule s = new Schedule();
        s.everyMs = H;
        s.jitter = 20;
        long now = at(13, 10, 0);
        long[] seeds = {11, 22, 33, 44};
        long[] a = s.plan(4, now, 0, null, seeds, Z), b = s.plan(4, now, 0, null, seeds, Z);
        boolean moved = false;
        for (int i = 0; i < 4; i++) {
            assertEquals(a[i], b[i]);
            long ideal = now + i * H;
            assertTrue(Math.abs(Math.max(a[i], now) - ideal) <= 12 * M + 1);
            if (a[i] != ideal) moved = true;
        }
        assertTrue(moved);
    }

    @Test
    public void retryAndGaps() {
        Schedule s = new Schedule();
        s.everyMs = M; // as often as allowed
        long now = at(13, 10, 0);
        long[] t = s.plan(3, now, 0, new long[] {now + 10 * M, 0, 0}, null, Z);
        assertEquals(now + 10 * M, t[0]);
        assertEquals(now + 11 * M, t[1]);
        assertEquals(now + 12 * M, t[2]);
    }

    @Test
    public void spreadEndInPastPostsOneByOne() {
        Schedule s = new Schedule();
        s.mode = Schedule.SPREAD;
        s.endAt = at(13, 9, 0);
        long now = at(13, 10, 0);
        long[] t = s.plan(3, now, 0, null, null, Z);
        assertEquals(now, t[0]);
        assertEquals(now + M, t[1]);
    }

    /** The queue works the times out again after each post: the rest must not go at once. */
    private static long[] simulate(Schedule s, int n, long now) {
        long[] out = new long[n];
        long last = 0;
        for (int done = 0; done < n; done++) {
            long[] seeds = new long[n - done];
            for (int i = 0; i < seeds.length; i++) seeds[i] = 100 + done + i;
            long[] t = s.plan(n - done, now, last, null, seeds, Z);
            now = Math.max(now, t[0]) + 3000; // the alarm, then about 3 s to post
            out[done] = now;
            last = now;
        }
        return out;
    }

    @Test
    public void spreadStaysSpreadWhilePosting() {
        Schedule s = new Schedule();
        s.mode = Schedule.SPREAD;
        long now = at(13, 22, 0);
        s.endAt = at(14, 6, 0); // 8 hours
        long[] posted = simulate(s, 5, now);
        for (int i = 1; i < 5; i++) {
            long gap = posted[i] - posted[i - 1];
            assertTrue("gap " + i + ": " + gap / M + " min", gap > 90 * M && gap < 150 * M);
        }
        assertTrue(posted[4] <= s.endAt + M);
    }

    @Test
    public void spreadWithJitterStaysApart() {
        Schedule s = new Schedule();
        s.mode = Schedule.SPREAD;
        s.jitter = 25;
        long now = at(13, 22, 0);
        s.endAt = at(14, 6, 0);
        long[] posted = simulate(s, 6, now);
        for (int i = 1; i < 6; i++) assertTrue("gap " + i, posted[i] - posted[i - 1] > 30 * M);
        assertTrue(posted[5] <= s.endAt + M);
    }

    @Test
    public void everyStaysApartWhilePosting() {
        Schedule s = new Schedule();
        s.everyMs = 30 * M;
        s.jitter = 25;
        long[] posted = simulate(s, 5, at(13, 10, 0));
        for (int i = 1; i < 5; i++) assertTrue("gap " + i, posted[i] - posted[i - 1] > 20 * M);
    }

    @Test
    public void spreadFromFutureStartBeginsThere() {
        Schedule s = new Schedule();
        s.mode = Schedule.SPREAD;
        s.startAt = at(13, 23, 0);
        s.endAt = at(14, 3, 0);
        long[] t = s.plan(5, at(13, 12, 0), at(13, 11, 0), null, null, Z);
        assertEquals(at(13, 23, 0), t[0]);
        assertEquals(at(14, 3, 0), t[4]);
    }

    @Test
    public void randomStaysInsideAndDiffers() {
        Schedule s = new Schedule();
        s.mode = Schedule.RANDOM;
        s.startAt = at(14, 0, 0);
        s.endAt = at(21, 0, 0);
        s.window = true;
        s.fromMin = 10 * 60;
        s.toMin = 20 * 60;
        long[] seeds = {1, 2, 3, 4, 5, 6, 7, 8};
        long[] t = s.plan(8, at(13, 12, 0), 0, null, seeds, Z), again = s.plan(8, at(13, 12, 0), 0, null, seeds, Z);
        java.util.Set<Long> days = new java.util.HashSet<>();
        for (int i = 0; i < 8; i++) {
            assertEquals(t[i], again[i]);
            assertTrue(t[i] >= s.startAt && t[i] <= s.endAt);
            assertTrue("" + hour(t[i]), hour(t[i]) >= 10 && hour(t[i]) < 20 || t[i] % H == 0);
            days.add(t[i] / Schedule.DAY);
        }
        assertTrue(days.size() > 2); // spread over the week, not bunched
    }

    @Test
    public void spreadAfterTimesAlreadyGiven() {
        Schedule s = new Schedule();
        s.mode = Schedule.SPREAD;
        s.endAt = at(14, 6, 0);
        long now = at(13, 22, 0);
        // Posts already planned up to 02:00: two new ones share 02:00–06:00.
        long[] t = s.plan(2, now, at(14, 2, 0), null, null, Z);
        assertEquals(at(14, 4, 0), t[0]);
        assertEquals(at(14, 6, 0), t[1]);
    }
}
