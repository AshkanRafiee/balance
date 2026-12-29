package com.ashkanrafiee.balance;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class OwnTransfersTest {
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
