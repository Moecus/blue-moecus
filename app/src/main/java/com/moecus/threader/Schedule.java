package com.moecus.threader;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * When the queued posts go out. Pure Java, tested in app/src/test.
 *
 * <p>Three ways: {@link #EVERY} — one post every {@link #everyMs}, from {@link #startAt} on;
 * {@link #SPREAD} — the posts spread evenly from {@link #startAt} to {@link #endAt} (over a
 * night, a week); {@link #RANDOM} — each post at a random moment of its own between
 * {@link #startAt} and {@link #endAt}. Either way posting may be kept to active hours ({@link #window}: from
 * {@link #fromMin} to {@link #toMin} minutes after midnight; 22:00–06:00 crosses midnight),
 * and each time may be moved a little at random ({@link #jitter}, percent of the gap).
 */
final class Schedule {
    static final String EVERY = "every", SPREAD = "spread", RANDOM = "random";
    static final long MINUTE = 60_000L, DAY = 24 * 60 * MINUTE;
    /** Two posts never go out closer than this. */
    static final long MIN_GAP = MINUTE;

    String mode = EVERY;
    long everyMs = 60 * MINUTE;
    /** Not before this time (0: now). */
    long startAt = 0;
    /** SPREAD: the last post at this time. */
    long endAt = 0;
    boolean window = false;
    int fromMin = 9 * 60, toMin = 23 * 60;
    /** 0–50: each time moves by up to this percent of the gap, earlier or later. */
    int jitter = 0;

    /**
     * Times for {@code n} waiting posts, in queue order.
     *
     * @param lastPosted when the last post of the queue went out (0: never); EVERY keeps the
     *     gap after it
     * @param notBefore per post: not earlier than this (a retry after a failure), or 0
     * @param seeds per post: a number of its own, so its random shift stays the same when
     *     the times are worked out again
     */
    long[] plan(int n, long now, long lastPosted, long[] notBefore, long[] seeds, ZoneId zone) {
        long[] t = new long[n];
        if (n == 0) return t;
        long start = Math.max(now, startAt);
        if (RANDOM.equals(mode)) {
            random(t, start, Math.max(endAt, start), seeds, zone);
            for (int i = 0; i < n; i++) {
                if (notBefore != null && i < notBefore.length && notBefore[i] > t[i]) t[i] = next(notBefore[i], zone);
            }
            return t; // not in queue order: each its own time (the queue keeps them apart)
        }
        if (SPREAD.equals(mode)) {
            long end = Math.max(endAt, start);
            long from = Math.max(lastPosted, startAt);
            if (lastPosted > now) {
                // Others already have their times, up to lastPosted: these go after them.
                after(t, lastPosted, end, now, seeds, zone);
            } else if (lastPosted > 0 && from <= now && begun(from, now, end, n, zone)) {
                // Some went out already: the rest share the time left, counted from the last one.
                after(t, from, end, now, seeds, zone);
            } else {
                spread(t, start, end, seeds, zone);
            }
        } else {
            long every = Math.max(MIN_GAP, everyMs);
            long base = lastPosted > 0 ? Math.max(start, lastPosted + every) : start;
            for (int i = 0; i < n; i++) {
                if (i > 0) base += every;
                base = next(base, zone);
                long shifted = base + shift(seeds, i, every);
                t[i] = next(Math.max(now, shifted), zone);
            }
        }
        for (int i = 0; i < n; i++) {
            if (notBefore != null && i < notBefore.length && notBefore[i] > t[i]) t[i] = next(notBefore[i], zone);
            if (i == 0 && lastPosted > 0 && t[0] < lastPosted + MIN_GAP) t[0] = next(lastPosted + MIN_GAP, zone);
            if (i > 0 && t[i] < t[i - 1] + MIN_GAP) t[i] = next(t[i - 1] + MIN_GAP, zone);
        }
        return t;
    }

    /**
     * Whether the posts are being spread right now: less time has passed since the last one
     * (active time only) than the gap the rest will have. If more has passed (the last post was
     * yesterday, say), this is a new spread that starts now.
     */
    private boolean begun(long from, long now, long end, int n, ZoneId zone) {
        long left = active(from, end, zone), passed = active(from, now, zone);
        return left > 0 && passed < left / n;
    }

    private long active(long a, long b, ZoneId zone) {
        long total = 0;
        for (long[] s : segments(a, b, zone)) total += s[1] - s[0];
        return total;
    }

    /** The {@code n} posts left, evenly over the active time after {@code from}, the last at {@code end}. */
    private void after(long[] t, long from, long end, long now, long[] seeds, ZoneId zone) {
        int n = t.length;
        List<long[]> segs = segments(from, end, zone);
        long total = 0;
        for (long[] s : segs) total += s[1] - s[0];
        long gap = total / n;
        for (int i = 0; i < n; i++) {
            long pos = total * (i + 1) / n;
            if (i < n - 1) pos += shift(seeds, i, gap); // the last stays at the end asked for
            pos = Math.max(0, Math.min(total, pos));
            t[i] = Math.max(now, at(segs, pos));
        }
    }

    private void spread(long[] t, long start, long end, long[] seeds, ZoneId zone) {
        int n = t.length;
        List<long[]> segs = segments(start, end, zone);
        long total = 0;
        for (long[] s : segs) total += s[1] - s[0];
        if (total <= 0) { // no active time in between: one after another from the first moment allowed
            long at = next(start, zone);
            for (int i = 0; i < n; i++) t[i] = at + i * MIN_GAP;
            return;
        }
        long gap = n > 1 ? total / (n - 1) : total;
        for (int i = 0; i < n; i++) {
            long pos = n > 1 ? total * i / (n - 1) : 0;
            // The first and the last stay where they were asked to be; the rest may move.
            if (i > 0 && i < n - 1) pos += shift(seeds, i, gap);
            pos = Math.max(0, Math.min(total, pos));
            t[i] = at(segs, pos);
        }
    }

    /** The moment {@code pos} milliseconds of active time into the segments. */
    private static long at(List<long[]> segs, long pos) {
        for (long[] s : segs) {
            long len = s[1] - s[0];
            if (pos <= len) return s[0] + pos;
            pos -= len;
        }
        long[] last = segs.get(segs.size() - 1);
        return last[1];
    }

    /** Each post at a random moment of the active time between {@code start} and {@code end}. */
    private void random(long[] t, long start, long end, long[] seeds, ZoneId zone) {
        List<long[]> segs = segments(start, end, zone);
        long total = 0;
        for (long[] s : segs) total += s[1] - s[0];
        for (int i = 0; i < t.length; i++) {
            if (total <= 0) {
                t[i] = next(start, zone) + i * MIN_GAP;
                continue;
            }
            double u = (unit(seeds == null || i >= seeds.length ? i : seeds[i]) + 1) / 2; // 0 … 1
            t[i] = at(segs, (long) (u * total));
        }
    }

    /** A number from -1 to 1, the same for the same seed. */
    static double unit(long seed) {
        long x = seed * 0x9E3779B97F4A7C15L;
        x ^= x >>> 31;
        x *= 0xBF58476D1CE4E5B9L;
        x ^= x >>> 29;
        return ((x >>> 11) / (double) (1L << 53)) * 2 - 1;
    }

    /** A random shift of up to {@link #jitter}% of {@code gap}, the same for the same seed. */
    private long shift(long[] seeds, int i, long gap) {
        if (jitter <= 0 || seeds == null || i >= seeds.length) return 0;
        return (long) (unit(seeds[i]) * gap * Math.min(50, jitter) / 100.0);
    }

    /** {@code t} if it is within active hours, otherwise the start of the next active hours. */
    long next(long t, ZoneId zone) {
        if (!activeWindow()) return t;
        for (long[] s : segments(t, t + 3 * DAY, zone)) {
            if (s[1] > t || s[0] >= t) return Math.max(t, s[0]);
        }
        return t;
    }

    boolean activeWindow() {
        return window && fromMin != toMin;
    }

    /** The active stretches of time between {@code a} and {@code b}, in order. */
    List<long[]> segments(long a, long b, ZoneId zone) {
        List<long[]> out = new ArrayList<>();
        if (b <= a) return out;
        if (!activeWindow()) {
            out.add(new long[] {a, b});
            return out;
        }
        LocalDate day = Instant.ofEpochMilli(a).atZone(zone).toLocalDate().minusDays(1);
        LocalDate last = Instant.ofEpochMilli(b).atZone(zone).toLocalDate().plusDays(1);
        for (; !day.isAfter(last); day = day.plusDays(1)) {
            long s = millis(day, fromMin, zone);
            long e = fromMin < toMin ? millis(day, toMin, zone) : millis(day.plusDays(1), toMin, zone);
            s = Math.max(s, a);
            e = Math.min(e, b);
            if (e > s) {
                if (!out.isEmpty() && out.get(out.size() - 1)[1] >= s) out.get(out.size() - 1)[1] = Math.max(e, out.get(out.size() - 1)[1]);
                else out.add(new long[] {s, e});
            }
        }
        return out;
    }

    private static long millis(LocalDate day, int minutes, ZoneId zone) {
        ZonedDateTime z = day.atStartOfDay(zone).plusMinutes(minutes);
        return z.toInstant().toEpochMilli();
    }
}
