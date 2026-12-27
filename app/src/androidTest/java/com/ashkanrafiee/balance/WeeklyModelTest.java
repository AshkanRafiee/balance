package com.ashkanrafiee.balance;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;

import java.math.BigInteger;
import java.util.Arrays;
import org.junit.Test;

public class WeeklyModelTest {
    @Test public void recognizesAlternatingWeeksAtLargeScales() {
        BigInteger low = BigInteger.ONE.shiftLeft(64);
        BigInteger[] weeks = new BigInteger[16];
        for (int i = 0; i < weeks.length; i++) weeks[i] = low.shiftLeft(i % 2);
        assertArrayEquals(new BigInteger[]{low, BigInteger.ZERO}, WeeklyModel.predict(weeks));
    }

    @Test public void recentShockCountsAgainstPastPredictions() {
        BigInteger[] weeks = new BigInteger[16];
        Arrays.fill(weeks, BigInteger.valueOf(100));
        weeks[15] = BigInteger.valueOf(160);
        assertArrayEquals(new BigInteger[]{weeks[0], BigInteger.TEN}, WeeklyModel.predict(weeks));
        weeks[0] = BigInteger.ZERO;
        assertNull(WeeklyModel.predict(weeks));
        weeks[0] = weeks[1];
        weeks[15] = BigInteger.valueOf(1000);
        assertNull(WeeklyModel.predict(weeks));
        weeks[15] = BigInteger.valueOf(300);
        assertNull(WeeklyModel.predict(weeks));
        weeks[14] = BigInteger.valueOf(300);
        assertNull(WeeklyModel.predict(weeks));
        weeks[15] = BigInteger.ZERO;
        assertNull(WeeklyModel.predict(weeks));
        Arrays.fill(weeks, BigInteger.ZERO);
        assertNull(WeeklyModel.predict(weeks));
    }
}
