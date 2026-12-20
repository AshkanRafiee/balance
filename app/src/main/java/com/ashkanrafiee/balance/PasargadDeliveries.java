package com.ashkanrafiee.balance;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Match copies across the sender transition without changing stored fingerprints. Only
 * explicitly dated movements with the same full message (including references) qualify. */
final class PasargadDeliveries {
    private final Map<Long, List<Transaction>> byDate = new HashMap<>();
    private final Map<String, Transaction> byMessage = new HashMap<>();

    private static boolean eligible(Transaction t) {
        return "Pasargad".equals(t.bank) && t.account != null && t.balance != null
            && t.content != null && t.sig != null && t.sig.startsWith("e2:") && t.sig.contains(":d:");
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
            for (String alias : BankRules.otherPasargadSenders(sender)) {
                if (old.content.equals(BalanceData.contentHash(alias, body))) {
                    if (replacements != null) {
                        replacements.put(old, previous == null ? incoming : previous);
                        break;
                    }
                    byMessage.put(identity, old);
                    return old;
                }
            }
        }
        return previous;
    }

    private static boolean sameAmounts(Transaction a, Transaction b) {
        return a.account.equals(b.account) && a.amount == b.amount && a.balance.equals(b.balance);
    }
}
