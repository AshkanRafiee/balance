package com.ashkanrafiee.balance;

import android.content.Context;
import android.util.JsonWriter;
import com.ashkanrafiee.balance.TransferReview.Status;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;

/** Snapshot for one ledger pass. Only an exact debit/credit pair inherits a choice. */
final class TransferDecisions {
    private record Link(String debit, String credit) {}

    private final Map<String, String> decisions;
    private final ArrayDeque<Link> links = new ArrayDeque<>();
    private final Map<String, String> partners = new HashMap<>();
    private final Map<String, Transaction> present = new HashMap<>();

    private TransferDecisions(Map<String, String> decisions) throws JSONException {
        this.decisions = decisions;
        for (Map.Entry<String, String> entry : decisions.entrySet()) {
            JSONArray pair = new JSONArray(entry.getKey());
            String debit = pair.getJSONArray(0).toString(), credit = pair.getJSONArray(1).toString();
            partners.put(debit, null);
            partners.put(credit, null);
            Link link = new Link(debit, credit);
            if (Status.CONFIRMED.name().equals(entry.getValue())) links.addFirst(link);
            else links.addLast(link);
        }
    }

    boolean hasDecision(Transaction t) {
        return !partners.isEmpty() && t != null && partners.containsKey(identity(t).toString());
    }

    // Resolve explicit choices against the whole ledger, independent of suggestion limits.
    // A missing or duplicated identity must never adjust just one side of a transfer.
    void observe(Transaction t) {
        if (partners.isEmpty()) return;
        String id = identity(t).toString();
        if (partners.containsKey(id)) present.put(id, present.containsKey(id) ? null
            : new Transaction(t.bank, t.account, t.date, t.amount, t.sig));
    }

    // Assign both review rows together after observation. Only live confirmations take priority.
    void resolvePartners() {
        for (Link link : links) {
            if (present.get(link.debit) == null || present.get(link.credit) == null
                    || partners.get(link.debit) != null || partners.get(link.credit) != null) continue;
            partners.put(link.debit, link.credit);
            partners.put(link.credit, link.debit);
        }
        links.clear();
    }

    Transaction partner(Transaction t) {
        return present.get(partners.get(identity(t).toString()));
    }

    void writeBackup(JsonWriter json) throws Exception {
        boolean started = false;
        for (Map.Entry<String, String> entry : decisions.entrySet()) {
            JSONArray pair = new JSONArray(entry.getKey());
            Transaction debit = present.get(pair.getJSONArray(0).toString());
            Transaction credit = present.get(pair.getJSONArray(1).toString());
            if (debit == null || credit == null) continue;
            if (!started) {
                json.name("transferDecisions").beginArray();
                started = true;
            }
            json.beginArray();
            writeIdentity(json, debit);
            writeIdentity(json, credit);
            json.value(entry.getValue()).endArray();
        }
        if (started) json.endArray();
    }

    private static void writeIdentity(JsonWriter json, Transaction t) throws java.io.IOException {
        json.beginArray().value(t.bank).value(t.account).value(t.date).value(t.amount).value(t.sig).endArray();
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

    static String pair(Transaction a, Transaction b) {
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
    static JSONArray identity(Transaction t) {
        return new JSONArray().put(t.bank).put(t.account).put(t.date).put(t.amount).put(t.sig);
    }
}
