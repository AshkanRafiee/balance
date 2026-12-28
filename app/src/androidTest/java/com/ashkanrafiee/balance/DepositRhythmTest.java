package com.ashkanrafiee.balance;

import static org.junit.Assert.*;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class DepositRhythmTest {
    private final LocalDate today = LocalDate.of(2026, 3, 10);
    private final ZoneId zone = ZoneId.of("America/New_York");
    private final List<Transaction> rows = new ArrayList<>();

    private void add(int age, long amount) {
        long start = today.minusDays(age).atStartOfDay(zone).toInstant().toEpochMilli();
        rows.add(new Transaction("A", start, amount));
    }

    private DepositRhythm detect() { return DepositRhythm.detect(rows, today, zone); }

    @Test public void localMidnightSameDayAndWindowEdges() {
        for (int age : new int[]{2, 4, 6, 8, 10, 168, 169}) {
            add(age, 1);
            long end = today.minusDays(age - 1).atStartOfDay(zone).toInstant().toEpochMilli() - 1;
            rows.add(new Transaction("B", end, 2));
            rows.add(new Transaction("B", end, -5));
        }
        add(1, -999);
        add(0, 1);
        add(-1, 1);
        DepositRhythm r = detect();
        assertEquals(2, r.elapsed);
        assertEquals(5, r.matches);
        assertEquals(0, r.waitDays);
        assertEquals(BigInteger.valueOf(5), r.buffer);
        assertEquals(5, r.covered);
    }

    @Test public void includeZeroTotalsAndBothEndpointsExcludeShorterGaps() {
        int age = 3;
        add(age, 1);
        for (int total : new int[]{0, 0, 10, 20, 30, 999}) {
            add(age, -total / 2);
            add(age + 2, -(total - total / 2));
            add(age + 3, -9999);
            age += 5;
            add(age, 1);
        }
        add(age + 2, 1);
        DepositRhythm r = detect();
        assertEquals(6, r.matches);
        assertEquals(2, r.waitDays);
        assertEquals(BigInteger.valueOf(30), r.buffer);
        assertEquals(5, r.covered);
    }

    @Test public void yesterdayDepositKeepsTransfersAndCountsTiesThroughEndOfDepositDay() {
        for (int age = 1; age <= 11; age += 2) {
            add(age, 100);
            long noon = today.minusDays(age).atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
            rows.add(new Transaction("B", noon, -100));
            add(age + 1, -10);
        }
        add(0, -1000);
        DepositRhythm r = detect();
        assertEquals(1, r.elapsed);
        assertEquals(1, r.waitDays);
        assertEquals(BigInteger.valueOf(110), r.buffer);
        assertEquals(5, r.matches);
        assertEquals(5, r.covered);
    }

    @Test public void requireRepeatedEvidenceAndSumBeyondLongRange() {
        assertNull(detect());
        for (int age = 1; age <= 5; age++) {
            add(age, 1);
            add(age, Long.MIN_VALUE);
            add(age, -1);
        }
        assertNull(detect());
        add(6, 1);
        assertEquals(BigInteger.ONE.shiftLeft(63).add(BigInteger.ONE), detect().buffer);
    }

    @Test public void suppressSparseWithdrawalsAndUnprecedentedWait() {
        for (int age = 3; age <= 21; age += 3) add(age, 1);
        add(3, -1);
        add(6, -1);
        assertNull(detect());
        add(9, -1);
        assertNotNull(detect());
        assertNull(DepositRhythm.detect(rows, today.plusDays(1), zone));
    }
}
