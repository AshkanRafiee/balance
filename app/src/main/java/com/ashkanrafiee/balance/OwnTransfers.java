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
            if (metadata != null && !compatible(a.amount < 0 ? a : b, a.amount < 0 ? b : a)) continue;
            long fee = a.amount + b.amount;
            group.set(i, new Transaction(a, a.amount < 0 ? fee : 0));
            group.set(j, new Transaction(b, b.amount < 0 ? fee : 0));
        }
        for (Transaction row : group) output.accept(row);
        group.clear();
    }

    private boolean compatible(Transaction debit, Transaction credit) throws Exception {
        String out = BalanceData.noteKey(debit), in = BalanceData.noteKey(credit);
        String channel = metadata.text(MetadataStore.CHANNELS, out);
        TransferFees.Route from = route(out, channel);
        TransferFees.Route to = route(in, metadata.text(MetadataStore.CHANNELS, in));
        if (from == null || to == null) return false;
        if (from == TransferFees.Route.UNKNOWN) from = to;
        if (to != TransferFees.Route.UNKNOWN && from != to) return false;
        return TransferFees.accepts(debit.date, credit.amount, -debit.amount - credit.amount,
            from, "همراه بانک".equals(channel));
    }

    // null vetoes the pair; UNKNOWN permits inference from the amounts.
    private TransferFees.Route route(String key, String channel) throws Exception {
        String reason = metadata.text(MetadataStore.REASONS, key);
        if (reason != null && !BankRules.isTransferReason(reason)) return null;
        if ("پایانه فروش".equals(channel) || metadata.text(MetadataStore.MERCHANTS, key) != null)
            return null;
        boolean pol = "دریافت پل".equals(reason) || "انتقال پل".equals(reason)
            || "حواله پل".equals(reason) || "سامانه پل (پرداخت لحظه ای)".equals(channel);
        if ("پایا".equals(channel)) return pol ? null : TransferFees.Route.PAYA;
        if ("ساتنا".equals(channel)) return pol ? null : TransferFees.Route.SATNA;
        if ("کارت به کارت".equals(channel)) return pol ? null : TransferFees.Route.CARD;
        return pol ? TransferFees.Route.POL : TransferFees.Route.UNKNOWN;
    }

    private static boolean candidate(Transaction a, Transaction b) {
        Transaction debit = a.amount < 0 ? a : b, credit = a.amount < 0 ? b : a;
        if (debit.amount >= 0 || debit.amount == Long.MIN_VALUE || credit.amount <= 0
                || CashStore.KEY.equals(a.bank) || CashStore.KEY.equals(b.bank)) return false;
        if (!TransferFees.accepts(debit.date, credit.amount, -debit.amount - credit.amount,
                TransferFees.Route.UNKNOWN)) return false;
        if (a.bank == null || b.bank == null || a.bank.isEmpty() || b.bank.isEmpty()) return false;
        String first = "Wepod".equals(a.bank) ? "Pasargad" : a.bank;
        String second = "Wepod".equals(b.bank) ? "Pasargad" : b.bank;
        return !first.equals(second) || (a.account != null && !a.account.isEmpty()
            && b.account != null && !b.account.isEmpty() && !a.account.equals(b.account));
    }
}
