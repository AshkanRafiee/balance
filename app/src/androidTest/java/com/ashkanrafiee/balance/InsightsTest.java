package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;

@RunWith(AndroidJUnit4.class)
public class InsightsTest {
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
        assertEquals(16, s.in.length);
        assertEquals(16, s.out.length);
        assertEquals(BigInteger.valueOf(2), s.in[0]);
        assertEquals(BigInteger.valueOf(3), s.out[11]);
        assertEquals(BigInteger.valueOf(4), s.in[12]);
        assertEquals(BigInteger.valueOf(5), s.out[14]);
        assertEquals(BigInteger.valueOf(6), s.out[15]);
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
        assertEquals(peak, s.peakAmount);
        assertEquals(peak.add(BigInteger.valueOf(3)), s.topThree);
        assertEquals(peak.add(BigInteger.valueOf(5)), s.withdrawals);
        assertEquals(peak.subtract(BigInteger.valueOf(2)), s.deposits);
    }

    @Test public void forecastRequiresBankHistoryBeforeFirstWeek() throws Exception {
        Transaction[] rows = new Transaction[17];
        for (int i = 0; i < 16; i++) rows[i] = new Transaction("A", midnight(7 * (i + 1)), -100);
        rows[16] = new Transaction(CashStore.KEY, midnight(113), -1, "cash:old");
        Insights truncated = read(rows);
        assertNull(truncated.forecast);
        assertNull(truncated.error);
        rows[16] = new Transaction("B", midnight(112) - 1, 1);
        Insights complete = read(rows);
        BigInteger[] prediction = WeeklyModel.predict(truncated.out);
        assertEquals(prediction[0], complete.forecast);
        assertEquals(prediction[1], complete.error);
        assertEquals(BigInteger.ZERO, complete.in[0]);
    }
}
