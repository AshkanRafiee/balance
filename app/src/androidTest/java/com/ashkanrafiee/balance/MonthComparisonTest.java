package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;

@RunWith(AndroidJUnit4.class)
public class MonthComparisonTest {
    private static final ZoneId ZONE = ZoneId.of("America/New_York");

    private static long midnight(LocalDate date) {
        return date.atStartOfDay(ZONE).toInstant().toEpochMilli();
    }

    private static Transaction at(LocalDate date, long amount) {
        return new Transaction("", midnight(date), amount);
    }

    @Test public void localMidnightsAcrossDstAndStrictCoverage() {
        LocalDate today = LocalDate.of(2024, 3, 12);
        LocalDate feb = LocalDate.of(2024, 2, 1);
        MonthComparison m = MonthComparison.build(Arrays.asList(
            at(today, -999), at(feb.plusDays(11), 17), at(feb, -4), at(today.plusDays(1), 999),
            at(today.withDayOfMonth(1), Long.MIN_VALUE), new Transaction("", midnight(today) - 1, -1),
            at(today.minusDays(1), 10)), today, ZONE, false);
        assertEquals(11, m.toDate.current.days);
        assertEquals(today, m.toDate.current.endExclusive);
        assertEquals(3, m.toDate.current.count);
        assertEquals(2, m.toDate.current.withdrawalCount);
        assertEquals(BigInteger.ONE.shiftLeft(63).add(BigInteger.ONE), m.toDate.current.withdrawals);
        assertEquals(BigInteger.TEN, m.toDate.current.deposits);
        assertTrue(m.toDate.current.covered);
        assertFalse(m.toDate.previous.covered);
        assertEquals(feb.plusDays(11), m.toDate.previous.endExclusive);
        assertEquals(BigInteger.valueOf(4), m.toDate.previous.withdrawals);
        assertEquals(BigInteger.ZERO, m.toDate.previous.deposits);
        assertEquals(BigInteger.valueOf(17), m.complete.current.deposits);
    }

    @Test public void shorterFebruaryCapsBothPrefixesButPreservesFullTotals() {
        for (int year : new int[]{2023, 2024}) {
            LocalDate today = LocalDate.of(year, 3, 31);
            int days = year == 2024 ? 29 : 28;
            MonthComparison m = MonthComparison.build(Arrays.asList(
                at(today.minusDays(1), -9), at(today.withDayOfMonth(days), -3),
                at(today.withDayOfMonth(1).minusDays(1), 7)), today, ZONE, false);
            assertEquals(days, m.toDate.current.days);
            assertEquals(days, m.toDate.previous.days);
            assertEquals(BigInteger.valueOf(3), m.toDate.current.withdrawals);
            assertEquals(BigInteger.valueOf(7), m.toDate.previous.deposits);
            assertEquals(BigInteger.valueOf(12), m.throughYesterday.withdrawals);
            assertEquals(days, m.complete.current.days);
            assertEquals(31, m.complete.previous.days);
        }
    }

    @Test public void januaryFirstHasOnlyCompleteMonthsAndOlderMarkerCountsForCoverage() throws Exception {
        LocalDate today = LocalDate.of(2025, 1, 1);
        MonthComparison m = MonthComparison.build(Insights.recent(today, ZONE, visitor -> {
            visitor.accept(at(today.minusDays(1), 7));
            visitor.accept(at(today.minusDays(200), -100));
            visitor.accept(at(today.minusMonths(2), -8));
        }), today, ZONE, false);
        assertEquals(0, m.toDate.current.days);
        assertEquals(0, m.toDate.previous.days);
        assertEquals(0, m.toDate.previous.count);
        assertEquals(LocalDate.of(2024, 12, 1), m.complete.current.start);
        assertEquals(BigInteger.valueOf(7), m.complete.current.deposits);
        assertTrue(m.complete.previous.covered);
        assertEquals(1, m.complete.previous.count);
        assertEquals(BigInteger.valueOf(8), m.complete.previous.withdrawals);
    }

    @Test public void nowruzFollowsSolarHijriYearAndLeapEsfand() {
        for (LocalDate nowruz : new LocalDate[]{LocalDate.of(2024, 3, 20), LocalDate.of(2025, 3, 21)}) {
            int esfand = nowruz.getYear() == 2024 ? 29 : 30;
            MonthComparison m = MonthComparison.build(Arrays.asList(at(nowruz, 5),
                at(nowruz.minusDays(1), -1), at(nowruz.minusDays(esfand), -2),
                at(nowruz.minusDays(esfand + 1), -4)), nowruz.plusDays(1), ZONE, true);
            assertEquals(nowruz, m.toDate.current.start);
            assertEquals(BigInteger.valueOf(5), m.toDate.current.deposits);
            assertEquals(BigInteger.valueOf(2), m.toDate.previous.withdrawals);
            assertEquals(esfand, m.complete.current.days);
            assertEquals(BigInteger.valueOf(3), m.complete.current.withdrawals);
            assertEquals(30, m.complete.previous.days);
            assertEquals(BigInteger.valueOf(4), m.complete.previous.withdrawals);
        }
    }
}
