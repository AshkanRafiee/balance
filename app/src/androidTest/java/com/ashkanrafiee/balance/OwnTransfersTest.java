package com.ashkanrafiee.balance;

import static org.junit.Assert.*;
import static com.ashkanrafiee.balance.TransferFees.Route.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class OwnTransfersTest {
    private static final long START = Instant.parse("2026-03-20T20:30:00Z").toEpochMilli();
    private static final long RATES = Instant.parse("2026-08-14T20:30:00Z").toEpochMilli();
    private static final long LIMITS = Instant.parse("2026-11-08T20:30:00Z").toEpochMilli();

    private static void tariff(long date, TransferFees.Route route, long principal, long base, long extra) {
        String label = route + " principal=" + principal + " date=" + date;
        assertTrue(label, TransferFees.exact(date, principal, base, route, true));
        assertFalse(label, TransferFees.accepts(date, principal, base + 1, route, true));
        assertTrue(label, TransferFees.exact(date, principal, base + extra, route, false));
        assertFalse(label, TransferFees.accepts(date, principal, base + extra + 1, route));
        if (extra > 0) assertFalse(label, TransferFees.accepts(date, principal, base + extra, route, true));
    }

    @Test public void firstScheduleReplacesLegacyFeeGuardAtTehranMidnight() {
        assertTrue(TransferFees.accepts(START - 1, 10_000_000, 50_000, UNKNOWN));
        assertFalse(TransferFees.accepts(START - 1, 10_000_000, 50_001, UNKNOWN));
        assertFalse(TransferFees.accepts(START, 10_000_000, 50_000, UNKNOWN));
        assertFalse(TransferFees.exact(START - 1, 10_000_000, 9_000, CARD, true));
        assertTrue(TransferFees.exact(START, 10_000_000, 9_000, CARD, true));
    }

    @Test public void cardTiersChargeEachStartedTenMillionRials() {
        for (int tier = 0; tier < 15; tier++) {
            long end = (tier + 1) * 10_000_000L;
            for (long principal : new long[]{tier * 10_000_000L + 1, end}) {
                tariff(RATES - 1, CARD, principal, 9_000 + tier * 3_200, 0);
                tariff(RATES, CARD, principal, 11_000 + tier * 3_500, 0);
            }
        }
    }

    @Test public void percentageFeesRespectFloorsCapsAndBranchSurcharges() {
        // One rial below each principal threshold; one full fee increment above it.
        tariff(RATES - 1, PAYA, 29_999_999, 3_000, 25_000);
        tariff(RATES - 1, PAYA, 30_010_000, 3_001, 25_000);
        tariff(RATES - 1, PAYA, 749_999_999, 74_999, 25_000);
        tariff(RATES - 1, PAYA, 750_010_000, 75_000, 25_000);
        tariff(RATES - 1, POL, 24_999_999, 5_000, 0);
        tariff(RATES - 1, POL, 25_005_000, 5_001, 0);
        tariff(RATES - 1, SATNA, 1_749_999_999, 349_999, 25_000);
        tariff(RATES - 1, SATNA, 1_750_005_000, 350_000, 25_000);

        tariff(RATES, PAYA, 39_999_999, 4_000, 40_000);
        tariff(RATES, PAYA, 40_010_000, 4_001, 40_000);
        tariff(RATES, PAYA, 1_199_999_999, 119_999, 40_000);
        tariff(RATES, PAYA, 1_200_010_000, 120_000, 40_000);
        tariff(RATES, POL, 39_999_999, 8_000, 40_000);
        tariff(RATES, POL, 40_005_000, 8_001, 40_000);
        tariff(RATES, SATNA, 2_499_999_999L, 499_999, 40_000);
        tariff(RATES, SATNA, 2_500_005_000L, 500_000, 40_000);
        tariff(LIMITS, SATNA, Long.MAX_VALUE, 500_000, 40_000);
    }

    @Test public void onlyExactFeesCanExceedTwoPercent() {
        tariff(LIMITS, PAYA, 100_000, 4_000, 40_000);
        assertTrue(TransferFees.accepts(LIMITS, 100_000, 2_000, PAYA));
        assertFalse(TransferFees.exact(LIMITS, 100_000, 2_000, PAYA, false));
        assertFalse(TransferFees.accepts(LIMITS, 100_000, 2_001, PAYA));
    }

    private static void limit(long date, TransferFees.Route route, boolean mobile, long maximum, long fee) {
        assertTrue(TransferFees.exact(date, maximum, fee, route, mobile));
        assertFalse(TransferFees.accepts(date, maximum + 1, 0, route, mobile));
    }

    @Test public void routeLimitsChangeIndependentlyOfTariffs() {
        for (boolean mobile : new boolean[]{false, true}) {
            limit(RATES - 1, CARD, mobile, 150_000_000, 53_800);
            limit(LIMITS, CARD, mobile, 150_000_000, 60_000);
            limit(LIMITS - 1, PAYA, mobile, 2_000_000_000, 120_000);
            limit(LIMITS - 1, POL, mobile, 1_000_000_000, 200_000);
            assertFalse(TransferFees.accepts(LIMITS - 1, 999_999_999, 0, SATNA, mobile));
            assertTrue(TransferFees.exact(LIMITS - 1, 1_000_000_000, 200_000, SATNA, mobile));
            assertFalse(TransferFees.accepts(LIMITS, 1_999_999_999, 0, SATNA, mobile));
            assertTrue(TransferFees.exact(LIMITS, 2_000_000_000, 400_000, SATNA, mobile));
        }
        limit(LIMITS, PAYA, true, 3_000_000_000L, 120_000);
        limit(LIMITS, PAYA, false, 5_000_000_000L, 160_000);
        limit(LIMITS, POL, true, 2_000_000_000, 400_000);
        limit(LIMITS, POL, false, 3_000_000_000L, 640_000);
        assertFalse(TransferFees.accepts(LIMITS, 2_000_000_000, 440_000, UNKNOWN, true));
        assertFalse(TransferFees.accepts(LIMITS, 3_000_000_001L, 600_000, UNKNOWN));
    }

    @Test public void tariffChangesFollowDebitMidnightInTehran() throws Exception {
        long principal = 2_000_000_000L;
        Transaction credit = row("Melli", "1", RATES - 1, principal);
        unchanged(credit, row("Blu", "2", RATES - 1, -principal - 400_000));
        assertEquals(-400_000, scan(credit, row("Blu", "2", RATES, -principal - 400_000))
            .get(1).countedAmount);
        assertFalse(TransferFees.accepts(LIMITS - 1, principal, 400_000, POL));
        assertTrue(TransferFees.accepts(LIMITS, principal, 400_000, POL));
        unchanged(row("Melli", "1", LIMITS, principal), row("Blu", "2", LIMITS, -principal - 600_000));
        assertEquals(-600_000, scan(row("Melli", "1", LIMITS, 3_000_000_000L),
            row("Blu", "2", LIMITS, -3_000_600_000L)).get(1).countedAmount);
    }

    private static Transaction row(String bank, String account, long date, long amount) {
        return new Transaction(bank, account, date, amount, null);
    }

    private static List<Transaction> scan(Transaction... rows) throws Exception {
        List<Transaction> result = new ArrayList<>();
        OwnTransfers scan = new OwnTransfers(null, result::add);
        for (Transaction row : rows) scan.add(row);
        scan.flush();
        assertEquals(rows.length, result.size());
        return result;
    }

    private static void unchanged(Transaction... rows) throws Exception {
        for (Transaction t : scan(rows)) assertFalse(t.ownTransfer());
    }

    @Test public void delayedMatchesUsePrincipalAndExactTariffWithoutChangingTotals() throws Exception {
        long amount = 500_000_000L;
        long end = LIMITS + 72 * 3600_000L;
        Transaction debit = row("Melli", "1", LIMITS, -amount - 50_000);
        Transaction credit = row("Blu", "2", end, amount);
        List<Transaction> rows = scan(debit, credit);
        assertEquals(TransferReview.Status.POSSIBLE, rows.get(0).transferReview.status());
        assertSame(debit, rows.get(1).transferReview.other());
        for (Transaction t : rows) assertEquals(t.amount, t.countedAmount);
        // An odd-looking gross amount must not earn rarity points for a round principal.
        assertNull(scan(row("Melli", "1", LIMITS, -amount - 4_321), credit).get(0).transferReview);
        assertNull(scan(debit, row("Blu", "2", end + 1, amount)).get(0).transferReview);
        assertNull(scan(debit, credit, row("Other", "3", end, amount)).get(0).transferReview);
        assertNull(scan(debit, row("Other", "3", LIMITS + 1, debit.amount), credit).get(2).transferReview);
        assertNull(scan(row("Melli", null, LIMITS, debit.amount), credit).get(0).transferReview);
        assertNull(scan(row("Blu", "2", LIMITS, amount), row("Melli", "1", end, debit.amount)).get(1).transferReview);
    }

    @Test public void slowCandidateCannotDisplaceExistingFastMatch() throws Exception {
        Transaction sent = row("Melli", "1", LIMITS, -12345678);
        Transaction later = row("Blu", "2", LIMITS + 12 * 3600_000L, 12345678);
        assertEquals(TransferReview.Status.POSSIBLE, scan(sent, later).get(0).transferReview.status());
        var rows = scan(sent, row("Other", "3", LIMITS + 30_000, 12345678), later);
        assertEquals(TransferReview.Status.AUTOMATIC, rows.get(0).transferReview.status());
        assertTrue(rows.get(1).ownTransfer());
        assertNull(rows.get(2).transferReview);
    }

    @Test public void reverseOrderAndSeparateFee() throws Exception {
        List<Transaction> rows = scan(row("Melli", "1", 1, 1_000_000),
            row("Melli", "2", 2, -9_000), row("Melli", "2", 120001, -1_000_000));
        assertEquals(0, rows.get(0).countedAmount);
        assertEquals(-9_000, rows.get(1).countedAmount);
        assertEquals(0, rows.get(2).countedAmount);
    }

    @Test public void feeLimitsAndOverflow() throws Exception {
        Transaction credit = row("Melli", "1", 0, 1_000_000);
        assertEquals(-20_000, scan(credit, row("Blu", "1", 1, -1_020_000)).get(1).countedAmount);
        for (long amount : new long[]{0, 1_000_000, -999_999, -1_000_001, -1_020_001, Long.MIN_VALUE})
            unchanged(credit, row("Blu", "1", 1, amount));
        unchanged(row("Blu", "1", 0, -100_050_001), row("Melli", "2", 1, 100_000_000));
        unchanged(row("Blu", "1", Long.MIN_VALUE, -1), row("Melli", "2", Long.MAX_VALUE, 1));
    }

    @Test public void ambiguousAndUnrelatedRowsStayCounted() throws Exception {
        Transaction a = row("Pasargad", "1", 0, -1_000_000);
        Transaction b = row("Blu", "1", 1, 1_000_000);
        unchanged(a, b, row("Melli", "2", 2, -1_009_000));
        unchanged(a, b, row("Melli", "2", 2, 1_000_000));
        unchanged(a, row("Wepod", "1", 1, 1_000_000));
        unchanged(a, row("Pasargad", null, 1, 1_000_000));
        unchanged(a, row(CashStore.KEY, null, 1, 1_000_000));
        unchanged(a, row("Blu", "2", 120001, 1_000_000));
        Transaction[] burst = new Transaction[257];
        java.util.Arrays.fill(burst, row("Melli", "1", 0, 42));
        burst[0] = a;
        burst[256] = b;
        unchanged(burst);
    }
}
