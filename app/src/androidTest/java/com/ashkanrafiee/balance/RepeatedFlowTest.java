package com.ashkanrafiee.balance;

import static org.junit.Assert.*;
import java.time.LocalDate;
import org.junit.Test;

public class RepeatedFlowTest {
    private final LocalDate today = LocalDate.of(2026, 2, 1);
    private final RepeatedFlow.Scan scan = new RepeatedFlow.Scan();

    private void add(String account, long amount, int... ages) {
        for (int age : ages) scan.add(new Transaction("A", account, 0, amount, null), age);
    }

    @Test public void variableMonthsAndWeeklyDebits() {
        add("one", 900, 62, 1, 31);
        add("one", -20, 2, 9, 23, 16);
        add("two", -70, 2, 15, 29, 44);
        var matches = scan.finish(today);
        assertEquals(3, matches.size());
        assertEquals(30, matches.get(2).minGap);
        assertEquals(31, matches.get(2).maxGap);
        assertEquals(today.minusDays(1), matches.get(2).latest);
        assertEquals(4, matches.get(0).count);
        assertEquals(7, matches.get(0).minGap);
        assertEquals(today.plusDays(5), matches.get(0).nextStart);
        assertEquals(today.plusDays(29), matches.get(2).nextStart);
        assertEquals(today.plusDays(30), matches.get(2).nextEnd);
    }

    @Test public void nextWindowNeverStartsInPast() {
        add(null, -90, 8, 14, 21, 29);
        var match = scan.finish(today).get(0);
        assertEquals(today, match.nextStart);
        assertEquals(today, match.nextEnd);
    }

    @Test public void ignoresIdentityAndKeepsDirectionsSeparate() {
        add("one", 10, 1, 8, 15);
        add("two", 10, 22);
        add("one", -10, 22);
        add(null, 20, 1, 8, 15, 22);
        assertEquals(2, scan.finish(today).size());
    }

    @Test public void rejectsDuplicatesAndStaleSeries() {
        add("one", 30, 1, 8, 15, 15, 22);
        add("one", 40, 10, 17, 24, 31);
        assertTrue(scan.finish(today).isEmpty());
    }
}
