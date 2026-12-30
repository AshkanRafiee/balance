package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashSet;

@RunWith(AndroidJUnit4.class)
public class InsightsTest {
    @Test public void unassignedRowsCannotBypassExclusionsInOverlappingBankGroups() throws Exception {
        var excluded = new HashSet<>(Arrays.asList("Zamin|111", "Pasargad|111"));
        var recent = Insights.recent(TODAY, ZONE, excluded, visitor -> {
            for (String bank : new String[]{"Zamin", "Pasargad", "Wepod"}) {
                visitor.accept(new Transaction(bank, midnight(180), -500));
                visitor.accept(new Transaction(bank, midnight(2), -500));
                visitor.accept(new Transaction(bank, "222", midnight(2), -10, null));
            }
            visitor.accept(new Transaction("Saman", midnight(2), -20));
        });
        assertEquals(4, recent.size());
        assertEquals(BigInteger.valueOf(50), Insights.summarize(TODAY, ZONE, recent)[0].withdrawals);
    }

    @Test public void dashboardExclusionsApplyBeforeProjectionAcrossBanksAndPeriods() throws Exception {
        var excluded = new HashSet<>(Arrays.asList("Melli|111", "Saman", "Pasargad|1.2.123456.3"));
        var recent = Insights.recent(TODAY, ZONE, excluded, visitor -> {
            visitor.accept(new Transaction("Melli", "111", midnight(180), -800, "old"));
            visitor.accept(new Transaction("Melli", "111", midnight(2), -900, 999L, "ignored", null));
            visitor.accept(new Transaction("Saman", midnight(2), 500));
            visitor.accept(new Transaction("Wepod", "1.2.123456.3 ", midnight(2), 700, null));
            visitor.accept(new Transaction("Melli", "222", midnight(2), -20, 80L, "sig", "digest"));
            visitor.accept(new Transaction("Saman", "111", midnight(1), 30, "sig"));
            visitor.accept(new Transaction("Melli", midnight(1), -5));
        });
        assertEquals(3, recent.size());
        assertEquals(Long.valueOf(80), recent.get(0).balance);
        Transaction known = recent.get(0);
        assertFalse(known.bank.isEmpty());
        assertFalse("Melli".equals(known.bank));
        assertFalse(known.account.isEmpty());
        assertFalse("222".equals(known.account));
        assertAnonymous(recent.get(1));
        assertEquals(known.bank, recent.get(2).bank);
        assertNull(recent.get(2).account);
        for (Transaction row : recent) {
            assertNull(row.sig);
            assertFalse("digest".equals(row.content));
            assertNull(row.transferReview);
        }
        for (Insights period : Insights.summarize(TODAY, ZONE, recent)) {
            assertEquals(BigInteger.valueOf(25), period.withdrawals);
            assertEquals(BigInteger.valueOf(30), period.deposits);
            assertFalse(period.priorCovered);
            assertFalse(period.currentCovered);
        }
    }

    @Test public void projectionPreservesWithdrawalGroupsAndLeavesTransferFeesAnonymous() throws Exception {
        long time = midnight(1);
        var recent = Insights.recent(TODAY, ZONE, visitor -> {
            visitor.accept(new Transaction("Melli", "111", time, -100, 500L, null, null));
            visitor.accept(new Transaction("Melli", "222", time + 1, -100, 400L, null, null));
            visitor.accept(new Transaction("Saman", "111", time + 2, -100, 400L, null, null));
            visitor.accept(new Transaction("Melli", "111", time + 3, -100, 399L, null, null));
            visitor.accept(new Transaction(new Transaction("Melli", "111", time + 4, -1100, 299L, "sig", "digest"), -100));
        });
        assertNull(DebitReview.detect(recent.subList(0, 3), TODAY, ZONE));
        assertEquals(3, DebitReview.detect(recent, TODAY, ZONE).examples.get(0).gap());
        Transaction fee = recent.get(4);
        assertEquals(-100, fee.amount);
        assertAnonymous(fee);
        assertNull(fee.balance);
    }

    @Test public void onlyIncludedHistoryCanSupplyAnonymousCoverageMarker() throws Exception {
        var recent = Insights.recent(TODAY, ZONE, java.util.Collections.singleton("Melli|111"), visitor -> {
            visitor.accept(new Transaction("Melli", "111", midnight(200), -50, "ignored"));
            visitor.accept(new Transaction("Melli", "222", midnight(190), -60, 70L, "sig", "digest"));
        });
        assertEquals(1, recent.size());
        Transaction marker = recent.get(0);
        assertAnonymous(marker);
        assertEquals(midnight(190), marker.date);
        assertEquals(0, marker.amount);
        assertNull(marker.balance);
    }

    @Test public void excludingEveryAccountLeavesNoDataForEstimates() throws Exception {
        var excluded = new HashSet<>(Arrays.asList("Melli|111", "Saman|111"));
        var recent = Insights.recent(TODAY, ZONE, excluded, visitor -> {
            for (int age = 1; age <= 200; age += 7) {
                visitor.accept(new Transaction("Melli", "111", midnight(age), -100, null));
                visitor.accept(new Transaction("Saman", "111", midnight(age), 200, null));
            }
        });
        assertTrue(recent.isEmpty());
        assertNull(WeekReplay.build(recent, TODAY, ZONE));
        assertTrue(Insights.summarize(TODAY, ZONE, recent)[2].repeats.isEmpty());
    }

    private static void assertAnonymous(Transaction row) {
        assertEquals("", row.bank);
        assertNull(row.account);
        assertNull(row.sig);
        assertNull(row.content);
    }

    @Test public void weeklyChartKeepsChronologicalOrder() throws Exception {
        Insights s = read(new Transaction("A", midnight(1), -1000), new Transaction("A", midnight(8), -20),
            new Transaction("A", midnight(15), -12), new Transaction("A", midnight(22), -5));
        assertEquals(BigInteger.valueOf(1000), s.out[3]);
        assertEquals(BigInteger.valueOf(37), s.weekdays[6]);
    }

    @Test public void extremePaymentChangesTotalsButNotDayRankings() throws Exception {
        Insights s = read(new Transaction("A", midnight(1), Long.MIN_VALUE),
            new Transaction("A", midnight(2), -10), new Transaction("A", midnight(2), -10),
            new Transaction("A", midnight(3), -10), new Transaction("A", midnight(4), -10),
            new Transaction("A", midnight(5), -10), new Transaction("A", midnight(6), -10),
            new Transaction("A", midnight(7), -10));
        assertEquals(6, s.peakDay);
        assertEquals(TODAY.minusDays(2), s.busiestDay);
        assertEquals(BigInteger.valueOf(20), s.busiestDayAmount);
        assertEquals(BigInteger.valueOf(70), s.patternTotal);
        assertEquals(BigInteger.ONE.shiftLeft(63).add(s.patternTotal), s.withdrawals);
        assertEquals(7, s.activeDays);
        assertEquals(8, s.withdrawalCount);
    }
    @Test public void periodsReadOneSnapshotAndKeepOlderCoverageEvidence() throws Exception {
        int[] reads = {0};
        Insights[] results = Insights.summarize(TODAY, ZONE, Insights.recent(TODAY, ZONE, visitor -> {
            reads[0]++;
            for (int day : new int[]{2, 55, 170, 82, 200, 1})
                visitor.accept(new Transaction("A", midnight(day), -10));
        }));
        assertEquals(1, reads[0]);
        for (int i = 0; i < results.length; i++) {
            assertEquals(28 * (i + 1), results[i].days);
            assertEquals(i + 2, results[i].withdrawalCount);
            assertEquals(true, results[i].priorCovered);
        }
    }
    private static final ZoneId ZONE = ZoneId.of("America/New_York");
    private static final LocalDate TODAY = LocalDate.of(2024, 3, 18); // Monday after DST change

    private static long midnight(int daysAgo) {
        return TODAY.minusDays(daysAgo).atStartOfDay(ZONE).toInstant().toEpochMilli();
    }

    private static Insights read(Transaction... rows) throws Exception {
        return new Insights(TODAY, ZONE, visitor -> {
            for (Transaction row : rows) visitor.accept(row);
        });
    }

    private static Insights read(int days, Transaction... rows) throws Exception {
        return new Insights(TODAY, ZONE, days, visitor -> {
            for (Transaction row : rows) visitor.accept(row);
        });
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnsupportedPeriod() throws Exception {
        read(42);
    }

    @Test public void coverageRequiresEarlierBankRowAndUsesLocalMidnight() throws Exception {
        for (int days : new int[]{28, 56, 84}) {
            Transaction first = new Transaction("A", midnight(days), -7);
            Transaction prior = new Transaction("A", midnight(2 * days), -8);
            assertFalse(read(days, first).currentCovered);
            Insights s = read(days, first, prior, new Transaction("B", midnight(days) - 1, 4),
                new Transaction(CashStore.KEY, midnight(200), -1, "cash:old"));
            assertEquals(days, s.days);
            assertTrue(s.currentCovered);
            assertFalse(s.priorCovered);
            assertEquals(BigInteger.valueOf(7), s.withdrawals);
            assertEquals(BigInteger.valueOf(8), s.previousWithdrawals);
            assertEquals(BigInteger.valueOf(4), s.previousDeposits);
            assertEquals(BigInteger.valueOf(7), s.out[0]);
            Insights covered = read(days, prior, new Transaction("B", midnight(2 * days) - 1, 1));
            assertTrue(covered.priorCovered);
            assertEquals(BigInteger.ZERO, covered.previousDeposits);
        }
    }

    @Test public void lowerMediansInclusiveSmallPaymentsAndDailyTotals() throws Exception {
        Insights s = read(84, new Transaction("A", midnight(120), -10),
            new Transaction("A", midnight(1), -5), new Transaction("A", midnight(168), -5),
            new Transaction("A", midnight(1), -4), new Transaction("A", midnight(2), -8),
            new Transaction("A", midnight(3), 9), new Transaction("A", midnight(84), -5));
        assertEquals(2, s.previousWithdrawalCount);
        assertEquals(BigInteger.valueOf(5), s.previousMedian);
        assertEquals(BigInteger.valueOf(5), s.medianWithdrawal);
        assertEquals(3, s.smallCount);
        assertEquals(BigInteger.valueOf(14), s.smallTotal);
        assertEquals(BigInteger.valueOf(8), s.largestWithdrawal);
        assertEquals(3, s.activeDays);
        assertEquals(TODAY.minusDays(1), s.busiestDay);
        assertEquals(BigInteger.valueOf(9), s.busiestDayAmount);
    }

    @Test public void tiedDaysAndMissingBaseline() throws Exception {
        Insights s = read(new Transaction("A", midnight(1), -4), new Transaction("B", midnight(2), -4));
        assertEquals(28, s.days);
        assertEquals(0, s.peakDay);
        assertNull(s.busiestDay);
        assertEquals(BigInteger.valueOf(4), s.peakAmount);
        assertEquals(s.peakAmount, s.busiestDayAmount);
        assertEquals(BigInteger.ZERO, s.previousMedian);
        assertEquals(0, s.smallCount);
        assertEquals(BigInteger.ZERO, s.smallTotal);
        Insights empty = read();
        assertEquals(0, empty.peakDay);
        assertNull(empty.busiestDay);
        assertEquals(BigInteger.ZERO, empty.medianWithdrawal);
        assertEquals(BigInteger.ZERO, empty.largestWithdrawal);
    }

    @Test public void signedMinimumAndGrowingMedianBuffer() throws Exception {
        Transaction[] rows = new Transaction[34];
        rows[0] = new Transaction("A", midnight(29), Long.MIN_VALUE);
        for (int i = 1; i < rows.length; i++) rows[i] = new Transaction("A", midnight(1), -i);
        rows[33] = new Transaction("A", midnight(1), Long.MIN_VALUE);
        Insights s = read(rows);
        assertEquals(BigInteger.ONE.shiftLeft(63), s.previousMedian);
        assertEquals(s.previousMedian, s.largestWithdrawal);
        assertEquals(BigInteger.valueOf(17), s.medianWithdrawal);
        assertEquals(33, s.smallCount);
        assertEquals(s.previousMedian.add(BigInteger.valueOf(528)), s.smallTotal);
        assertEquals(BigInteger.valueOf(528), s.busiestDayAmount);
    }

    @Test public void localCalendarBoundariesAndManualCash() throws Exception {
        Insights s = read(new Transaction("A", midnight(0), -900),
            new Transaction("A", midnight(-1), 900),
            new Transaction("A", midnight(0) - 1, -6),
            new Transaction("B", midnight(7) - 1, -5),
            new Transaction("B", midnight(28), 4),
            new Transaction("A", midnight(28) - 1, -3),
            new Transaction("B", midnight(112), 2),
            new Transaction(CashStore.KEY, midnight(2), -100, "cash:1"));
        assertEquals(TODAY, s.today);
        assertEquals(4, s.in.length);
        assertEquals(4, s.out.length);
        assertEquals(BigInteger.valueOf(4), s.in[0]);
        assertEquals(BigInteger.valueOf(5), s.out[2]);
        assertEquals(BigInteger.valueOf(6), s.out[3]);
        assertEquals(3, s.count);
        assertEquals(2, s.withdrawalCount);
        assertEquals(BigInteger.valueOf(4), s.deposits);
        assertEquals(BigInteger.valueOf(11), s.withdrawals);
        assertEquals(s.withdrawals, s.topThree);
        assertEquals(7, s.peakDay);
        assertEquals(s.withdrawals, s.peakAmount);
    }

    @Test public void exactAmountsAndRepeatedLargestWithdrawals() throws Exception {
        Insights s = read(new Transaction("A", midnight(7), Long.MIN_VALUE),
            new Transaction("B", midnight(14), Long.MIN_VALUE),
            new Transaction("B", midnight(2), -2), new Transaction("A", midnight(1), -3),
            new Transaction("B", midnight(3), Long.MAX_VALUE),
            new Transaction("A", midnight(4), Long.MAX_VALUE));
        BigInteger peak = BigInteger.ONE.shiftLeft(64);
        assertEquals(1, s.peakDay);
        assertEquals(BigInteger.valueOf(3), s.medianWithdrawal);
        assertEquals(peak, s.peakAmount);
        assertEquals(peak.add(BigInteger.valueOf(3)), s.topThree);
        assertEquals(peak.add(BigInteger.valueOf(5)), s.withdrawals);
        assertEquals(peak.subtract(BigInteger.valueOf(2)), s.deposits);
    }
}
