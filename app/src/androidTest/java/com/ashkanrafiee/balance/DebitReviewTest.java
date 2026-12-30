package com.ashkanrafiee.balance;

import static org.junit.Assert.*;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class DebitReviewTest {
    private final LocalDate today = LocalDate.of(2026, 3, 10);
    private final ZoneId zone = ZoneId.of("America/New_York");
    private final long end = midnight(0);

    private long midnight(int age) {
        return today.minusDays(age).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private Transaction row(long time, long amount, Long balance) {
        return new Transaction("Blu", null, time, amount, balance, null, null);
    }

    private DebitReview detect(Transaction... rows) {
        return DebitReview.detect(Arrays.asList(rows), today, zone);
    }

    @Test public void unknownAccountsAllowDistinctBalancesWithinTenMinutes() {
        Transaction first = row(end - 700_000, -100, 500L);
        assertNull(detect(first, first));
        assertNull(detect(first, row(first.date + 1, -100, 500L)));
        assertEquals(0, detect(first, row(first.date, -100, 401L)).examples.get(0).gap());
        assertNotNull(detect(first, row(first.date + 1, -100, 600L)));
        assertNull(detect(first, row(first.date + 1, -99, 400L)));
        assertNull(detect(first, row(first.date + 600_001, -100, 400L)));
        assertNull(detect(row(end - 2, 1, 1L), row(end - 1, 1, 2L)));
        var pair = detect(row(first.date + 600_000, -100, 400L), first).examples.get(0);
        assertEquals(600_000, pair.gap());
        assertEquals(today.minusDays(1), pair.date());
    }

    @Test public void onlyMixedAccountVisibilityRequiresExactDirectionalDrop() {
        Transaction known = new Transaction("Blu", "111", end, -100, 500L, null, null);
        assertNotNull(detect(known, new Transaction("Blu", "111", end + 1, -100, 399L, null, null)));
        assertNull(detect(known, new Transaction("Blu", "222", end + 1, -100, 400L, null, null)));
        assertNull(detect(known, new Transaction("Melli", "111", end + 1, -100, 400L, null, null)));
        assertNull(detect(known, row(end + 1, -100, 600L)));
        assertNull(detect(known, row(end + 1, -100, 399L)));
        assertNull(detect(known, row(end + 1, -100, null)));
        assertNotNull(detect(known, row(end + 1, -100, 400L)));
        assertNotNull(detect(known, row(end - 1, -100, 600L)));
        assertNotNull(detect(known, row(end, -100, 600L)));
    }

    @Test public void localWindowIncludesDay168AndToday() {
        long start = midnight(168);
        assertNull(detect(row(start - 1, -1, 5L), row(start, -1, 4L)));
        assertNotNull(detect(row(start, -1, 5L), row(start + 1, -1, 4L)));
        assertEquals(today, detect(row(end - 1, -1, 5L), row(end, -1, 4L)).examples.get(0).date());
        assertNull(detect(row(midnight(-1) - 1, -1, 5L), row(midnight(-1), -1, 4L)));
    }

    @Test public void todaysPairSurvivesProjectionAndRanksFirstWithoutChangingTotals() throws Exception {
        var rows = Insights.recent(today, zone, visitor -> {
            for (long amount : new long[]{100, 200, 300}) {
                visitor.accept(row(end - 2, -amount, amount));
                visitor.accept(row(end - 1, -amount, 0L));
            }
            visitor.accept(row(end + 1, -1, 5L));
            visitor.accept(row(end + 2, -1, 4L));
        });
        assertEquals(today, DebitReview.detect(rows, today, zone).examples.get(0).date());
        assertEquals(6, Insights.summarize(today, zone, rows)[0].withdrawalCount);
    }

    @Test public void handlesLongExtremesWithoutWrapping() {
        Transaction known = new Transaction("Blu", "111", end - 2, -1, Long.MIN_VALUE, null, null);
        assertNull(detect(known, row(end - 1, -1, Long.MAX_VALUE)));
        var review = detect(row(end - 2, Long.MIN_VALUE, 0L), row(end - 1, Long.MIN_VALUE, Long.MIN_VALUE));
        assertEquals(BigInteger.ONE.shiftLeft(63), review.examples.get(0).amount());
    }

    @Test public void repeatedReportsAndChainsShowOnlyOnce() {
        var review = detect(row(end - 4, -10, 30L), row(end - 3, -10, 20L),
            row(end - 2, -10, 20L), row(end - 1, -10, 10L));
        assertEquals(1, review.examples.size());
        assertEquals(2, review.examples.get(0).gap());
    }

    @Test public void favorsRecentLargeUncommonAmountsAndCapsExamples() {
        List<Transaction> rows = new ArrayList<>();
        for (long amount : new long[]{1, 100, 110, 120, 200}) {
            long time = midnight(amount == 200 ? 120 : 1);
            rows.add(row(time, -amount, amount));
            rows.add(row(time + 1, -amount, 0L));
        }
        rows.add(row(end - 1, -120, 700L));
        var examples = DebitReview.detect(rows, today, zone).examples;
        assertEquals(3, examples.size());
        assertEquals(BigInteger.valueOf(110), examples.get(0).amount());
        assertEquals(BigInteger.valueOf(100), examples.get(1).amount());
        assertEquals(BigInteger.valueOf(120), examples.get(2).amount());
    }
}
