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
        add(age, 0, amount);
    }

    private void add(int age, int hour, long amount) {
        history.add(new Transaction("A", today.minusDays(age).atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), amount));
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
        assertEquals(5, r.typicalCovered);
        assertEquals(5, r.reserveCovered);
        assertEquals(5, r.delayedCovered);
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
        assertEquals(BigInteger.ZERO, r.typical);
        assertEquals(6, r.typicalCovered);
        assertEquals(BigInteger.valueOf(100), r.reserve);
        assertEquals(12, r.reserveCovered);
        assertEquals(BigInteger.ZERO, r.matchedReserve);
        assertEquals(5, r.matchedCovered);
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

    @Test public void exactTimeTiesDebitFirstAndSingleSpikeDoesNotSetReserve() {
        add(36, 1);
        for (int i = 0; i < 5; i++) {
            add(i * 7 + 1, 100);
            add(i * 7 + 1, i == 0 ? Long.MIN_VALUE : -50);
        }
        assertEquals(BigInteger.valueOf(50), replay().reserve);
    }

    @Test public void earlierSameDayCreditCanBeReusedButNotForOpeningPurchase() {
        add(36, 1);
        for (int i = 0; i < 5; i++) {
            int day = i * 7 + 6;
            add(day, 15, -90);
            add(day, 10, 100);
            add(day, 9, -100); // Outgoing leg still needs funding.
            add(day, 8, 80);
        }
        ArrayList<Transaction> original = new ArrayList<>(history);
        WeekReplay r = replay();
        assertEquals(original, history);
        assertEquals(BigInteger.valueOf(20), r.typical);
        assertEquals(r.typical, r.reserve);
        assertEquals(BigInteger.valueOf(190), r.delayedReserve);
        BigInteger funds = BigInteger.valueOf(20), cost = BigInteger.TEN;
        assertEquals(0, r.covered(funds, cost, 1));
        assertEquals(5, r.covered(funds, cost, 2));
    }

    @Test public void excludeEmptyWeeksKeepZeroNeedsAndCountTies() {
        add(169, 0); // Snapshot marker, not evidence of an active week.
        add(57, 0);
        add(50, 40); // Deposit only.
        add(42, 40);
        add(38, -40);
        for (int age : new int[]{35, 28, 21, 14, 7, 1}) {
            // Two withdrawals in the most recent week, one in each other week.
            add(age, age <= 7 ? -500 : age <= 21 ? -50 : -10);
        }
        WeekReplay r = replay();
        assertEquals(7, r.count);
        assertEquals(BigInteger.TEN, r.typical);
        assertEquals(4, r.typicalCovered);
        assertEquals(BigInteger.valueOf(50), r.reserve);
        assertEquals(6, r.reserveCovered);
        assertEquals(r.reserveCovered, r.covered(r.reserve, BigInteger.ZERO, 0));
    }

    @Test public void purchasePrecedesFirstDepositEvenWhenNoOpeningFundsWereNeeded() {
        add(29, 1);
        for (int i = 0; i < 4; i++) {
            add(i * 7 + 7, 9, 100);
            add(i * 7 + 7, 10, -90);
        }
        WeekReplay r = replay();
        assertEquals(BigInteger.ZERO, r.reserve);
        assertEquals(0, r.covered(BigInteger.ZERO, BigInteger.TEN, 0));
        assertEquals(4, r.covered(BigInteger.ZERO, BigInteger.TEN, 1));
    }
}
