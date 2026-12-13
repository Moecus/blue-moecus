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
}
