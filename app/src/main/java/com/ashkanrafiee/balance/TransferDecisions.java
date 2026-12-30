package com.ashkanrafiee.balance;

import android.content.Context;
import com.ashkanrafiee.balance.TransferReview.Status;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;

/** Snapshot for one ledger pass. Only an exact debit/credit pair inherits a choice. */
final class TransferDecisions {
    private final Map<String, String> decisions;
    private final Set<String> reviewed = new HashSet<>();

    private TransferDecisions(Map<String, String> decisions) throws JSONException {
        this.decisions = decisions;
        for (String key : decisions.keySet()) {
            JSONArray pair = new JSONArray(key);
            reviewed.add(pair.getJSONArray(0).toString());
            reviewed.add(pair.getJSONArray(1).toString());
        }
    }

    boolean hasDecision(Transaction t) {
        return !reviewed.isEmpty() && t != null && reviewed.contains(identity(t).toString());
    }

    static TransferDecisions load(Context context) throws Exception {
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            return new TransferDecisions(MetadataStore.transferDecisions(context));
        }
    }

    Status get(Transaction a, Transaction b) {
        if (decisions.isEmpty()) return null;
        String value = decisions.get(pair(a, b));
        return value == null ? null : Status.valueOf(value);
    }

    static void set(Context context, Transaction a, Transaction b, Status status) throws Exception {
        if (status != null && status != Status.CONFIRMED && status != Status.REJECTED)
            throw new IllegalArgumentException("invalid transfer decision");
        String key = pair(a, b);
        if (key == null || !matchesReview(a, b) || !matchesReview(b, a))
            throw new IllegalArgumentException("invalid transfer pair");
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            MetadataStore.setTransferDecision(context, key, status == null ? null : status.name());
            HistoryWarmup.invalidate();
        }
        BalanceData.notifyHistoryChanged();
    }

    private static boolean matchesReview(Transaction t, Transaction other) {
        return t.transferReview == null || (t.transferReview.other() != null
            && identity(t.transferReview.other()).toString().equals(identity(other).toString()));
    }

    private static String pair(Transaction a, Transaction b) {
        if (a == null || b == null) return null;
        Transaction debit = a.amount < 0 ? a : b, credit = debit == a ? b : a;
        if (debit.amount >= 0 || debit.amount == Long.MIN_VALUE || credit.amount <= 0
                || credit.amount > -debit.amount || a.bank == null || b.bank == null
                || a.bank.isEmpty() || b.bank.isEmpty() || CashStore.KEY.equals(a.bank)
                || CashStore.KEY.equals(b.bank) || (a.bank.equals(b.bank)
                && (a.account == null || b.account == null || a.account.equals(b.account)))) return null;
        return new JSONArray().put(identity(debit)).put(identity(credit)).toString();
    }

    // Qualify legacy signatures that can recur. Balance, enrichment and display projections
    // may change independently of the underlying movement.
    private static JSONArray identity(Transaction t) {
        return new JSONArray().put(t.bank).put(t.account).put(t.date).put(t.amount).put(t.sig);
    }
}
