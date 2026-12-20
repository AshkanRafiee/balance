package com.ashkanrafiee.balance;

/** Sender provenance can outlive a change of bank name. Only a stated account joins
 * the two streams; an unidentified Wepod balance must not replace a Pasargad one. */
final class BankIdentity {
    private BankIdentity() {}

    static String bank(String bank, String account) {
        return "Wepod".equals(bank) && account != null && !account.isEmpty() ? "Pasargad" : bank;
    }

    static String messageBank(String bank, String sender, String body) {
        if ("Pasargad".equals(bank) && "Wepod".equals(BankRules.senderBank(sender))
                && BankRules.extractAccount(bank, body) == null) return "Wepod";
        return bank;
    }
}
