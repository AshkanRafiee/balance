package com.ashkanrafiee.balance;

import static org.junit.Assert.*;
import static com.ashkanrafiee.balance.TransferFees.Route.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class OwnTransfersTest {
    private static final long RATES = Instant.parse("2026-08-14T20:30:00Z").toEpochMilli();
    private static final long LIMITS = Instant.parse("2026-11-08T20:30:00Z").toEpochMilli();

    private static void ceiling(TransferFees.Route route, long principal, long maximum) {
        assertTrue(TransferFees.accepts(LIMITS, principal, maximum, route));
        assertFalse(TransferFees.accepts(LIMITS, principal, maximum + 1, route));
    }

    @Test public void singleTransferTariffsInRials() {
        ceiling(CARD, 10_000_000, 11_000);
        ceiling(CARD, 10_000_001, 14_500);
        ceiling(CARD, 150_000_000, 60_000);
        assertFalse(TransferFees.accepts(LIMITS, 150_000_001, 60_000, CARD));
        ceiling(PAYA, 100_000, 4_000);
        ceiling(PAYA, 500_000_000, 50_000);
        ceiling(PAYA, 2_000_000_000, 120_000);
        ceiling(PAYA, 5_000_000_000L, 160_000);
        ceiling(POL, 1_000_000, 8_000);
        ceiling(POL, 2_000_000_000, 400_000);
        ceiling(POL, 3_000_000_000L, 640_000);
        ceiling(SATNA, 2_000_000_000, 440_000);
        ceiling(SATNA, Long.MAX_VALUE, 540_000);
        assertTrue(TransferFees.accepts(RATES - 1, 2_000_000_000, 375_000, SATNA));
        assertFalse(TransferFees.accepts(LIMITS, 2_000_000_001, 0, POL, true));
        assertFalse(TransferFees.accepts(LIMITS, 2_000_000_000, 440_000, UNKNOWN, true));
        assertFalse(TransferFees.accepts(LIMITS, 3_000_000_001L, 0, PAYA, true));
        assertFalse(TransferFees.accepts(LIMITS, 1_999_999_999, 300_000, SATNA));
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
