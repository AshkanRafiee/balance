package com.ashkanrafiee.balance;

import static org.junit.Assert.*;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import org.junit.Test;

public class WeekReplayTest {
    private final LocalDate today = LocalDate.of(2026, 1, 15);
    private final ArrayList<Transaction> history = new ArrayList<>();

    private void add(int age, long amount) {
        history.add(new Transaction("A", today.minusDays(age).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), amount));
    }

    private WeekReplay replay() { return WeekReplay.build(history, today, ZoneOffset.UTC); }

    @Test public void delayedDepositsAndPurchaseTimingChangeTheBuffer() {
        add(36, 1);
        for (int i = 0; i < 5; i++) {
            add(i * 7 + 7, -60);
            add(i * 7 + 6, 100);
            add(i * 7 + 5, -90);
        }
        WeekReplay r = replay();
        assertEquals(5, r.count);
        assertEquals(4, r.target);
        assertEquals(BigInteger.valueOf(60), r.reserve);
        assertEquals(BigInteger.valueOf(150), r.delayedReserve);
        assertNull(r.matchedReserve);
        BigInteger opening = BigInteger.valueOf(100), price = BigInteger.valueOf(50);
        assertEquals(0, r.covered(opening, price, 0));
        assertEquals(0, r.covered(opening, price, 1));
        assertEquals(5, r.covered(opening, price, 2));
        assertEquals(0, r.covered(price, price, 6)); // Already negative before purchase.
    }

    @Test public void identicalTotalsCanNeedDifferentBuffers() {
        add(85, 1);
        for (int i = 0; i < 12; i++) {
            add(i * 7 + 6, (i % 2 == 0) ? -100 : 100);
            add(i * 7 + 4, (i % 2 == 0) ? 100 : -100);
        }
        WeekReplay r = replay();
        assertEquals(BigInteger.valueOf(100), r.reserve);
        assertEquals(BigInteger.ZERO, r.matchedReserve);
        assertEquals(BigInteger.valueOf(100), r.delayedReserve);
    }

    @Test public void insufficientOrMissingLatestWeekAndPartialHistory() {
        for (int i = 1; i < 5; i++) add(i * 7, -100);
        assertNull(replay());
        add(29, -1);
        assertEquals(4, replay().count);
        history.remove(0);
        add(36, -100);
        assertNull(replay());
    }

    @Test public void sameDayCreditsDoNotMaskDebitAndSingleSpikeDoesNotSetReserve() {
        add(36, 1);
        for (int i = 0; i < 5; i++) {
            add(i * 7 + 1, 100);
            add(i * 7 + 1, i == 0 ? Long.MIN_VALUE : -50);
        }
        assertEquals(BigInteger.valueOf(50), replay().reserve);
    }
}
