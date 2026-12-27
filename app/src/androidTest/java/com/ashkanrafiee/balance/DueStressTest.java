package com.ashkanrafiee.balance;

import static org.junit.Assert.*;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public class DueStressTest {
    private final LocalDate today = LocalDate.of(2026, 1, 31);
    private final ZoneId zone = ZoneId.of("Pacific/Kiritimati");

    private long at(int day) {
        return today.plusDays(day).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private Commitment once(int day, long amount) {
        return Commitment.create("due", amount, Commitment.ONCE, at(day), null, false, 0,
            CalendarSystem.GREGORIAN, zone);
    }

    private DueStress plan(Commitment... dues) {
        return DueStress.calculate(Arrays.asList(dues), today, CalendarSystem.GREGORIAN);
    }

    @Test public void paymentsPrecedeBothOnTimeAndDelayedReceipts() {
        DueStress result = plan(once(0, 100), once(0, -20), once(7, -50), once(8, -40));
        assertEquals(BigInteger.valueOf(20), result.onTime.amount);
        assertEquals(today, result.onTime.peak);
        assertEquals(BigInteger.valueOf(70), result.late.amount);
        assertEquals(today.plusDays(7), result.late.peak);
        assertEquals(BigInteger.valueOf(110), result.none.amount);
        assertEquals(today.plusDays(8), result.none.peak);
    }

    @Test public void overduePaymentsCountTodayAndTiesKeepFirstPeak() {
        DueStress result = plan(once(-400, -30), once(-1, 900), once(0, 50), once(29, -50), once(30, -1));
        assertEquals(BigInteger.valueOf(30), result.onTime.amount);
        assertEquals(today, result.onTime.peak);
        assertEquals(BigInteger.valueOf(80), result.none.amount);
        assertEquals(today.plusDays(29), result.none.peak);
    }

    @Test public void settledDuesExcludedAndFullyFundedPlanHasNoReserveDate() {
        Commitment paid = once(0, -50).withSettlements(true, null, null);
        Commitment received = once(0, 50).withSettlements(true, null, null);
        assertNull(plan(paid, once(30, -1), once(0, 50)));
        DueStress result = plan(received, once(0, 50), once(1, -50));
        assertEquals(BigInteger.ZERO, result.onTime.amount);
        assertNull(result.onTime.peak);
        assertEquals(BigInteger.valueOf(50), result.late.amount);
        assertEquals(BigInteger.valueOf(50), plan(received, once(1, -50)).onTime.amount);
    }

    @Test public void reopenedOverdueAndEditedFebruaryDueUseHomeDates() {
        Commitment rent = new Commitment("id", "rent", -10, Commitment.MONTHLY, at(-92), null,
            false, Collections.singletonList(at(0)), at(-31), Collections.singletonList(at(-31)),
            false, 0).freezeSchedule(CalendarSystem.GREGORIAN, zone)
            .withOccurrenceAmounts(Collections.singletonMap(at(28), -45L));
        DueStress result = plan(rent);
        assertEquals(BigInteger.valueOf(55), result.none.amount);
        assertEquals(today.plusDays(28), result.none.peak);
    }

    @Test public void totalsBeyondLongRangeStayExact() {
        assertEquals(BigInteger.ONE.shiftLeft(64), plan(once(-1, Long.MIN_VALUE),
            once(0, Long.MIN_VALUE)).onTime.amount);
    }
}
