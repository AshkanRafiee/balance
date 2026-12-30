package com.ashkanrafiee.balance;

/**
 * A single signed money movement (deposit or withdrawal), reported in a bank SMS or recorded
 * manually in Cash. Unlike a {@link Bank} balance (which is a point-in-time remaining amount),
 * a transaction records the movement itself, so history can sum them over a day, month or year.
 */
final class Transaction {
    /** Canonical bank name (the storage/lookup key used by {@link BankRules}). */
    final String bank;
    /** Account number this transaction belongs to, or null when the bank message did not state one. */
    final String account;
    /** Epoch millis of the event. */
    final long date;
    /** Signed amount in rials: positive for a deposit, negative for a withdrawal. */
    final long amount;
    /** Display projection only. Never used for reconciliation, identity or persisted bank data. */
    final long countedAmount;
    final TransferReview transferReview;
    /** The account balance the same message reported after this movement settled, in rials, or null
     *  when the message stated none (or the entry predates balance capture). Two balance statements
     *  of one account bracket the movements between them, so a movement whose message never arrived
     *  shows up as the difference between the balance change and the movements we did parse — see
     *  {@link Residual}. This is reported state, never an estimate: it is read straight off the
     *  message by the same {@code extract} the balance screen itself trusts. */
    final Long balance;
    /** Fingerprint of the source SMS, or the unique identity of a manual cash entry. */
    final String sig;
    /** Parse-independent digest of the source message (sender + normalized body). Unlike {@link #sig}
     *  it folds no parsed values, so it stays identical however the parsing rules change; the history
     *  scan uses it to reconcile stored entries with their re-parsed messages after a rules update.
     *  Null for entries written before this identity existed. */
    final String content;

    Transaction(String bank, long date, long amount) {
        this(bank, date, amount, null);
    }

    Transaction(String bank, long date, long amount, String sig) {
        this(bank, null, date, amount, sig);
    }

    Transaction(String bank, String account, long date, long amount, String sig) {
        this(bank, account, date, amount, sig, null);
    }

    Transaction(String bank, String account, long date, long amount, String sig, String content) {
        this(bank, account, date, amount, null, sig, content);
    }

    Transaction(String bank, String account, long date, long amount, Long balance, String sig,
            String content) {
        this.bank = bank;
        this.account = account;
        this.date = date;
        this.amount = amount;
        this.countedAmount = amount;
        this.transferReview = null;
        this.balance = balance;
        this.sig = sig;
        this.content = content;
    }

    Transaction(Transaction source, long countedAmount) {
        this(source, countedAmount, null);
    }

    Transaction(Transaction source, long countedAmount, TransferReview review) {
        bank = source.bank;
        account = source.account;
        date = source.date;
        amount = source.amount;
        balance = source.balance;
        sig = source.sig;
        content = source.content;
        this.countedAmount = countedAmount;
        this.transferReview = review;
    }

    boolean ownTransfer() { return countedAmount != amount; }
}
