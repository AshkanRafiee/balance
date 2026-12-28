package com.ashkanrafiee.balance;

import static org.junit.Assert.*;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import org.junit.Test;

public class BalancePressureTest {
    private final LocalDate today = LocalDate.of(2026, 1, 1);
    private final ArrayList<Transaction> rows = new ArrayList<>();

    private void add(int age, long amount, Long left) {
        long date = today.minusDays(age).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        rows.add(new Transaction("", null, date, amount, left, null, null));
    }

    private BalancePressure fit() { return BalancePressure.fit(rows, today, ZoneOffset.UTC); }

    @Test public void fitsOnlyOlderRowsAndAbstainsWhenRelationshipReverses() {
        for (int i = 90; i > 30; i--) add(i, i % 3 == 0 ? -1000 : -20, 100L);
        for (int i = 30; i > 0; i--) add(i, i % 3 == 0 ? -2000 : -20, 100L);
        Collections.reverse(rows);
        var result = fit();
        var w = result.warning;
        assertEquals(today.minusDays(3), result.exampleDate);
        assertEquals(BigInteger.valueOf(2000), result.exampleDebit);
        assertEquals(BigInteger.valueOf(100), result.exampleLeft);
        assertEquals(BigInteger.valueOf(1000), w.threshold);
        assertEquals(10, w.largeHits);
        assertEquals(0, w.smallHits);
        rows.subList(0,30).clear();
        for (int i = 30; i > 0; i--) add(i, i % 3 == 0 ? -2000 : -20, i % 3 == 0 ? 3000L : 0L);
        assertNull(fit().warning);
    }

    @Test public void exactTailIncludesObservedTable() {
        assertEquals(1.0/6, BalancePressure.Warning.upperTail(2,2,2,0), 1e-12);
        assertEquals(5.0/6, BalancePressure.Warning.upperTail(2,2,1,1), 1e-12);
        assertEquals(1, BalancePressure.Warning.upperTail(12,10,2,10), 1e-12);
    }

    @Test public void exactBoundariesMissingBalancesAndRialExtremes() {
        for (int i = 0; i < 10; i++) add(1, -90, 90L);
        add(1, -90, 10L); // exactly ten percent remains
        add(2, Long.MIN_VALUE, 0L);
        add(3, -95, null);
        add(169, -1, 0L);
        add(0, -1, 0L);
        add(1, 1, 0L);
        var p = fit();
        assertEquals(13, p.withdrawals);
        assertEquals(12, p.observed);
        assertEquals(2, p.strained);
        assertEquals(1, p.nearEmpty);
        assertEquals(today.minusDays(2), p.lastNearEmpty);
        assertEquals(2, p.belowTypical);
        assertEquals(BigInteger.ONE.shiftLeft(63).add(BigInteger.valueOf(90)), p.strainedVolume);
        assertEquals(BigInteger.valueOf(95), p.singleBuffer);
        assertEquals(11, p.covered(BigInteger.valueOf(90)));
        assertEquals(0, p.covered(BigInteger.ZERO));
        assertNull(p.warning);
    }

    @Test public void snapshotContainsNoIdentityOrMessageData() throws Exception {
        var recent = Insights.recent(today, ZoneOffset.UTC, visitor -> visitor.accept(new Transaction(
            "test", "placeholder", today.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            -50, 20L, "signature", "digest")));
        var t = recent.get(0);
        assertTrue(t.bank.isEmpty());
        assertNull(t.account);
        assertNull(t.sig);
        assertNull(t.content);
        assertEquals(-50, t.amount);
        assertEquals(Long.valueOf(20), t.balance);
    }
}
