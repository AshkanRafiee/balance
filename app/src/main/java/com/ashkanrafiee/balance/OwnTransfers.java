package com.ashkanrafiee.balance;

import android.content.Context;
import android.os.CancellationSignal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Read-only estimate over the complete bank ledger, before any report or user filters. */
final class OwnTransfers {
    private static final long WINDOW = 120_000L;
    private final MetadataStore.LookupSession metadata;
    private final TransactionStore.Visitor output;
    private final List<Transaction> group = new ArrayList<>();
    private long previous;
    private boolean crowded;

    OwnTransfers(MetadataStore.LookupSession metadata, TransactionStore.Visitor output) {
        this.metadata = metadata;
        this.output = output;
    }

    static void read(Context context, int pageSize, MetadataStore.LookupSession metadata,
            CancellationSignal cancel, TransactionStore.Visitor visitor) throws Exception {
        OwnTransfers scan = new OwnTransfers(metadata, visitor);
        if (TransactionStore.estimateCount(context) <= HistoryReader.MEMORY_RESIDUAL_LIMIT) {
            List<Transaction> rows = new ArrayList<>();
            TransactionStore.forEach(context, pageSize, t -> {
                if (cancel != null) cancel.throwIfCanceled();
                if (rows.size() >= HistoryReader.MEMORY_RESIDUAL_LIMIT)
                    throw new IllegalStateException("transfer scope outgrew its bound");
                rows.add(t);
            });
            rows.sort(Comparator.comparingLong(t -> t.date));
            for (Transaction t : rows) {
                if (cancel != null) cancel.throwIfCanceled();
                scan.add(t);
            }
        } else {
            try (HistoryResidualReader.Staging stage = HistoryResidualReader.Staging.open(context)) {
                TransactionStore.forEach(context, pageSize, t -> {
                    if (cancel != null) cancel.throwIfCanceled();
                    stage.add(t);
                });
                stage.chronological(scan::add, cancel);
            }
        }
        scan.flush();
    }

    void add(Transaction t) throws Exception {
        if (BalanceData.dateDistance(t.date, previous) > WINDOW) {
            flush();
            crowded = false;
        }
        previous = t.date;
        // A burst without a two-minute gap must never split into falsely unique pairs.
        if (group.size() == 256) {
            crowded = true;
            for (Transaction row : group) output.accept(row);
            group.clear();
        }
        if (crowded) output.accept(t);
        else group.add(t);
    }

    void flush() throws Exception {
        int n = group.size();
        if (n == 0) return;
        int[] partner = new int[n];
        Arrays.fill(partner, -1);
        for (int i = 0; i < n; i++) {
            Transaction a = group.get(i);
            for (int j = i + 1; j < n; j++) {
                Transaction b = group.get(j);
                if (BalanceData.dateDistance(a.date, b.date) > WINDOW) break;
                if (!candidate(a, b)) continue;
                partner[i] = partner[i] == -1 ? j : -2;
                partner[j] = partner[j] == -1 ? i : -2;
            }
        }
        for (int i = 0; i < n; i++) {
            int j = partner[i];
            if (j <= i || partner[j] != i) continue;
            Transaction a = group.get(i), b = group.get(j);
            if (incompatible(a) || incompatible(b)) continue;
            long fee = a.amount + b.amount; // Opposite signs; zero or a small debit.
            group.set(i, new Transaction(a, a.amount < 0 ? fee : 0));
            group.set(j, new Transaction(b, b.amount < 0 ? fee : 0));
        }
        for (Transaction row : group) output.accept(row);
        group.clear();
    }

    private boolean incompatible(Transaction t) throws Exception {
        if (metadata == null) return false;
        String key = BalanceData.noteKey(t);
        String reason = metadata.text(MetadataStore.REASONS, key);
        if (reason != null && !BankRules.isTransferReason(reason)) return true;
        return "پایانه فروش".equals(metadata.text(MetadataStore.CHANNELS, key))
            || metadata.text(MetadataStore.MERCHANTS, key) != null;
    }

    private static boolean candidate(Transaction a, Transaction b) {
        Transaction debit = a.amount < 0 ? a : b, credit = a.amount < 0 ? b : a;
        if (debit.amount >= 0 || debit.amount == Long.MIN_VALUE || credit.amount <= 0
                || CashStore.KEY.equals(a.bank) || CashStore.KEY.equals(b.bank)) return false;
        long fee = -debit.amount - credit.amount;
        // Rials. Bound both relative and absolute error; never infer a fee on the credit.
        if (fee != 0 && (fee < 1_000 || fee > 50_000 || fee > credit.amount / 50)) return false;
        if (a.bank == null || b.bank == null || a.bank.isEmpty() || b.bank.isEmpty()) return false;
        String first = "Wepod".equals(a.bank) ? "Pasargad" : a.bank;
        String second = "Wepod".equals(b.bank) ? "Pasargad" : b.bank;
        return !first.equals(second) || (a.account != null && !a.account.isEmpty()
            && b.account != null && !b.account.isEmpty() && !a.account.equals(b.account));
    }
}
