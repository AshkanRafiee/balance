package com.ashkanrafiee.balance;

import android.content.Context;
import android.os.CancellationSignal;
import com.ashkanrafiee.balance.TransferReview.Status;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/** Read-only estimate over the complete bank ledger, before any report or user filters. */
final class OwnTransfers {
    private static final long WINDOW = 120_000L;
    private static final long SETTLEMENT = 72 * 60 * 60_000L;
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final HashMap<Long, Integer> frequency = new HashMap<>();
    private TransferDecisions decisions;
    private boolean frequencyFull;
    private long overflowAt = Long.MIN_VALUE;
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
        scan.decisions = TransferDecisions.load(context);
        if (TransactionStore.estimateCount(context) <= HistoryReader.MEMORY_RESIDUAL_LIMIT) {
            List<Transaction> rows = new ArrayList<>();
            TransactionStore.forEach(context, pageSize, t -> {
                if (cancel != null) cancel.throwIfCanceled();
                if (rows.size() >= HistoryReader.MEMORY_RESIDUAL_LIMIT)
                    throw new IllegalStateException("transfer scope outgrew its bound");
                scan.observe(t);
                rows.add(t);
            });
            scan.decisions.resolvePartners();
            rows.sort(Comparator.comparingLong(t -> t.date));
            for (Transaction t : rows) {
                if (cancel != null) cancel.throwIfCanceled();
                scan.add(t);
            }
        } else {
            try (HistoryResidualReader.Staging stage = HistoryResidualReader.Staging.open(context)) {
                TransactionStore.forEach(context, pageSize, t -> {
                    if (cancel != null) cancel.throwIfCanceled();
                    scan.observe(t);
                    stage.add(t);
                });
                scan.decisions.resolvePartners();
                stage.chronological(scan::add, cancel);
            }
        }
        scan.flush();
    }

    private void observe(Transaction t) {
        decisions.observe(t);
        if (frequencyFull || t.amount == 0 || CashStore.isCash(t)) return;
        if (frequency.size() >= HistoryReader.MEMORY_RESIDUAL_LIMIT) {
            frequencyFull = true;
            frequency.clear();
        } else frequency.merge(t.amount, 1, Integer::sum);
    }

    void add(Transaction t) throws Exception {
        if (BalanceData.dateDistance(t.date, previous) > WINDOW) {
            finishBurst();
            crowded = false;
        }
        previous = t.date;
        // A burst without a two-minute gap must never split into falsely unique pairs.
        if (group.size() == 256) {
            crowded = true;
            for (Transaction row : group) enqueue(row, false);
            group.clear();
        }
        if (crowded) enqueue(t, false);
        else group.add(t);
    }

    void flush() throws Exception {
        finishBurst();
        while (!pending.isEmpty()) emit();
    }

    private void finishBurst() throws Exception {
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
            if (metadata != null && feeScore(a.amount < 0 ? a : b, a.amount < 0 ? b : a) < 0) continue;
            if (decisions != null && (confirmed(a) || confirmed(b)
                    || decisions.get(a, b) == Status.REJECTED)) continue;
            group.set(i, project(a, b, Status.AUTOMATIC));
            group.set(j, project(b, a, Status.AUTOMATIC));
        }
        for (int i = 0; i < n; i++) enqueue(group.get(i), partner[i] == -1);
        group.clear();
    }

    private boolean confirmed(Transaction t) {
        if (!decisions.hasDecision(t)) return false;
        Transaction other = decisions.partner(t);
        return other != null && decisions.get(t, other) == Status.CONFIRMED;
    }

    private static Transaction project(Transaction row, Transaction other, Status status) {
        long counted = row.amount;
        if (status == Status.AUTOMATIC || status == Status.CONFIRMED)
            counted = row.amount < 0 ? row.amount + other.amount : 0;
        return new Transaction(row, counted, new TransferReview(other, status));
    }

    private static final class Pending {
        Transaction row;
        final boolean eligible;
        Pending credit;
        int matches;

        Pending(Transaction row, boolean eligible) {
            this.row = row;
            this.eligible = eligible;
        }
    }

    // Keep the existing two-minute classification independent of slower settlements. Hold
    // output in date order until every possible credit for the oldest debit has arrived.
    private void enqueue(Transaction row, boolean unmatched) throws Exception {
        while (!pending.isEmpty() && BalanceData.dateDistance(row.date, pending.peek().row.date) > SETTLEMENT)
            emit();
        // A truncated search must never turn an ambiguous match into a unique one.
        if (pending.size() == 2048) {
            overflowAt = pending.getLast().row.date;
            while (!pending.isEmpty()) output.accept(pending.remove().row);
        }
        if (row.transferReview == null && decisions != null && decisions.hasDecision(row)) {
            Transaction other = decisions.partner(row);
            if (other != null && candidate(row, other)) row = project(row, other, decisions.get(row, other));
        }
        boolean eligible = unmatched && row.transferReview == null && row.account != null && !row.account.isEmpty()
            && BalanceData.dateDistance(row.date, overflowAt) > SETTLEMENT;
        Pending next = new Pending(row, eligible);
        if (eligible && row.amount > 0) {
            for (Pending earlier : pending) {
                Transaction a = earlier.row;
                if (!earlier.eligible || a.amount >= 0 || BalanceData.dateDistance(a.date, row.date) <= WINDOW
                        || !candidate(a, row)) continue;
                earlier.credit = next;
                earlier.matches++;
                next.matches++;
            }
        }
        pending.add(next);
    }

    private void emit() throws Exception {
        Pending first = pending.remove();
        Pending other = first.credit;
        if (other != null && first.matches == 1 && other.matches == 1) {
            Transaction debit = first.row, credit = other.row;
            if (suggest(debit, credit)) {
                first.row = project(debit, credit, Status.POSSIBLE);
                other.row = project(credit, debit, Status.POSSIBLE);
            }
        }
        output.accept(first.row);
    }

    private boolean suggest(Transaction debit, Transaction credit) throws Exception {
        int feeScore = feeScore(debit, credit);
        if (feeScore < 0) return false;
        long principal = credit.amount, fee = -debit.amount - principal;
        long gap = BalanceData.dateDistance(debit.date, credit.date);
        // Both accounts known, mutually unique, fee-compatible principal. A score can
        // only surface a suggestion; it can never remove money from totals.
        int score = 30 + 15 + 20 + feeScore;
        score += gap <= 30 * 60_000L ? 25 : gap <= 6 * 3600_000L ? 15 : gap <= 24 * 3600_000L ? 10 : 5;
        boolean repeated = frequency.getOrDefault(principal, 0) > 1
            || frequency.getOrDefault(debit.amount, 0) > 1
            || (fee != 0 && frequency.containsKey(-principal));
        if (principal % 1_000_000 == 0 || repeated || frequencyFull) score -= 15;
        else score += 15;
        return score >= 70;
    }

    private int feeScore(Transaction debit, Transaction credit) throws Exception {
        long fee = -debit.amount - credit.amount;
        if (metadata == null) return TransferFees.exact(debit.date, credit.amount, fee,
            TransferFees.Route.UNKNOWN, false) ? 25 : 0;
        String out = BalanceData.noteKey(debit), in = BalanceData.noteKey(credit);
        String channel = metadata.text(MetadataStore.CHANNELS, out);
        TransferFees.Route from = route(out, channel);
        TransferFees.Route to = route(in, metadata.text(MetadataStore.CHANNELS, in));
        if (from == null || to == null) return -1;
        if (from == TransferFees.Route.UNKNOWN) from = to;
        if (to != TransferFees.Route.UNKNOWN && from != to) return -1;
        boolean mobile = "همراه بانک".equals(channel);
        if (!TransferFees.accepts(debit.date, credit.amount, fee, from, mobile)) return -1;
        return TransferFees.exact(debit.date, credit.amount, fee, from, mobile) ? 25 : 0;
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
