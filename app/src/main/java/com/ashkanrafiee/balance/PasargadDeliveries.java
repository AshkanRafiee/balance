package com.ashkanrafiee.balance;

import android.content.Context;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Match copies across the sender transition without changing stored fingerprints. Only
 * explicitly dated movements with the same full message (including references) qualify. */
final class PasargadDeliveries {
    private final Map<Long, List<Transaction>> byDate = new HashMap<>();
    private final Map<String, Transaction> byMessage = new HashMap<>();
    private final Context context;
    private Map<String, String> sourceDigests;
    private final BackupEvidence backup;

    interface BackupEvidence {
        void visit(PasargadDeliveries deliveries) throws Exception;
    }

    PasargadDeliveries(Context context) {
        this(context, null);
    }

    PasargadDeliveries(Context context, BackupEvidence backup) {
        this.context = context;
        this.backup = backup;
    }

    static boolean eligible(Transaction t) {
        return "Pasargad".equals(t.bank) && t.account != null && t.balance != null
            && t.content != null && t.sig != null && t.sig.startsWith("e2:") && t.sig.contains(":d:");
    }

    void remember(String sender, String body) {
        if (body == null || !"Pasargad".equals(BankRules.resolve(sender))
                || BankRules.extractAccount("Pasargad", body) == null) return;
        sourceDigests.put(BalanceData.contentHash(sender, body), BalanceData.contentHash("", body));
    }

    // Load only on an actual collision. Retain digests, never message bodies. This handles
    // historical address spellings (case, punctuation, numeric prefixes) without guessing.
    private String digest(String content) throws Exception {
        if (sourceDigests == null) {
            sourceDigests = new HashMap<>();
            SourceStore.forEachSource(context, 256, source -> remember(source.sender, source.rawBody));
            if (backup != null) backup.visit(this);
        }
        return sourceDigests.get(content);
    }

    boolean sameDelivery(Transaction a, Transaction b) throws Exception {
        if (!eligible(a) || !eligible(b) || a.date != b.date || !sameAmounts(a, b)) return false;
        String identity = digest(a.content);
        return identity != null && identity.equals(digest(b.content));
    }

    void index(Transaction t) {
        if (eligible(t)) byDate.computeIfAbsent(t.date, ignored -> new ArrayList<>()).add(t);
    }

    Transaction match(Transaction incoming, String sender, String body,
            Map<Transaction, Transaction> replacements) {
        if (!eligible(incoming)) return null;
        String identity = incoming.date + "|" + BalanceData.contentHash("", body);
        Transaction previous = byMessage.putIfAbsent(identity, incoming);
        if (previous != null && !sameAmounts(previous, incoming)) return null;
        List<Transaction> candidates = byDate.get(incoming.date);
        if (candidates == null) return previous;
        // A previous scan retained only the sender-bound fingerprint. Check the original
        // alias against the new text rather than inferring a match from amount/time alone.
        for (Transaction old : candidates) {
            if (!sameAmounts(old, incoming)) continue;
            if (old.content.equals(incoming.content)) {
                if (previous != null && replacements != null) replacements.put(old, previous);
                continue;
            }
            boolean matched = false;
            for (String alias : BankRules.otherPasargadSenders(sender)) {
                if (old.content.equals(BalanceData.contentHash(alias, body))) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                try { matched = BalanceData.contentHash("", body).equals(digest(old.content)); }
                catch (Exception unavailable) { sourceDigests = new HashMap<>(); }
            }
            if (!matched) continue;
            if (replacements != null) {
                replacements.put(old, previous == null ? incoming : previous);
                continue;
            }
            byMessage.put(identity, old);
            return old;
        }
        return previous;
    }

    private static boolean sameAmounts(Transaction a, Transaction b) {
        return a.account.equals(b.account) && a.amount == b.amount && a.balance.equals(b.balance);
    }
}
