package com.ashkanrafiee.balance;

import static org.junit.Assert.*;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class DepositEffectTest {
    private final LocalDate today = LocalDate.of(2026, 3, 15);
    private final ZoneId zone = ZoneId.of("America/New_York");
    private final List<Transaction> rows = new ArrayList<>();

    private void add(int age, int minutes, long amount) {
        long date = today.minusDays(age).atTime(10, 0).atZone(zone).toInstant().toEpochMilli();
        rows.add(new Transaction("A", date + minutes * 60_000L, amount));
    }

    private void study(int n, long after, long usual) {
        add(n * 14 + 2, 0, -1);
        for (int i = 1; i <= n; i++) {
            add(i * 14, 0, 5000);
            add(i * 14, 60, -after);
            add(i * 14 - 7, 1, -usual);
        }
    }

    private DepositEffect detect() { return DepositEffect.detect(rows, today, zone); }

    @Test public void matchesLocalClockAcrossDstAndCountsEachWindowOnce() {
        study(8, 200, 100);
        for (int i = 1; i <= 8; i++) {
            add(i * 14, 1440, -900);
            add(i * 14 - 7, -1, -900);
        }
        add(14, 100, Long.MIN_VALUE);
        Collections.reverse(rows);
        DepositEffect result = detect();
        assertEquals(8, result.pairs);
        assertEquals(8, result.consistent);
        assertEquals(BigInteger.valueOf(200), result.after);
        assertEquals(BigInteger.valueOf(100), result.usual);
    }

    @Test public void supportsDecreaseAndRequiresEnoughPairs() {
        study(7, 50, 100);
        assertNull(detect());
        rows.clear();
        study(8, 50, 100);
        assertEquals(BigInteger.valueOf(50), detect().after);
        add(14, 90, -100);
        assertNull(detect()); // Seven of eight: two-sided p = 0.0703125.
    }

    @Test public void ignoresSmallChangesAndSingleSpikes() {
        study(10, 110, 100);
        assertNull(detect());
        rows.clear();
        study(10, 100, 100);
        add(14, 300, -1000000);
        assertNull(detect());
    }

    @Test public void excludesOffsetsAndPriorOrConcurrentControlExposure() {
        study(8, 200, 100);
        add(14, -5, -5000);
        assertNull(detect());
        for (int minutes : new int[]{-60, 60}) {
            rows.clear();
            study(8, 200, 100);
            add(7, minutes, 700);
            add(7, minutes + 1, 100); // Cannot become a new isolated case.
            assertNull(detect());
        }
    }

    @Test public void requiresCompleteHistoryAndFollowUp() {
        study(8, 200, 100);
        rows.remove(0);
        add(169, 0, -100);
        add(1, 600, 5000);
        add(1, 620, -200);
        add(0, 0, -200);
        assertNull(detect());
    }

    @Test public void cannotReuseOneControlForTwoDeposits() {
        study(8, 200, 100);
        add(7, 0, 1000);
        add(7, 5, -1000);
        assertNull(detect());
    }
}
