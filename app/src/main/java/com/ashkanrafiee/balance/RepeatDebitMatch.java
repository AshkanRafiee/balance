package com.ashkanrafiee.balance;

/** Shared rules for live alerts and history review. */
final class RepeatDebitMatch {
    private RepeatDebitMatch() {}

    static boolean matches(Transaction a, Transaction b) {
        if (!candidate(a, b)) return false;
        if (a.balance == null || b.balance == null) {
            // Delivery times alone cannot distinguish a resent SMS from a second debit.
            return known(a) == known(b) && present(a.content) && present(b.content)
                && !a.content.equals(b.content);
        }
        if (a.balance.equals(b.balance)) return false;
        if (known(a) == known(b)) return true;
        // A missing account needs corroboration. Equal bank timestamps allow either order.
        Transaction high = a.balance > b.balance ? a : b;
        Transaction low = high == a ? b : a;
        return high.date <= low.date && low.balance - high.balance == a.amount;
    }

    static boolean duplicate(Transaction a, Transaction b) {
        if (!candidate(a, b)) return false;
        if (a.balance != null && b.balance != null) return a.balance.equals(b.balance);
        return present(a.content) && a.content.equals(b.content);
    }

    private static boolean candidate(Transaction a, Transaction b) {
        return a.amount < 0 && a.amount == b.amount && present(a.bank) && a.bank.equals(b.bank)
            && BalanceData.dateDistance(a.date, b.date) <= DebitReview.WINDOW
            && (!known(a) || !known(b) || a.account.equals(b.account));
    }

    private static boolean known(Transaction t) { return present(t.account); }
    private static boolean present(String value) { return value != null && !value.isEmpty(); }
}
