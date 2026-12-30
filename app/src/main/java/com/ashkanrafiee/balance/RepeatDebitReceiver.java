package com.ashkanrafiee.balance;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Telephony;
import android.telephony.SmsMessage;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Only live deliveries enter this window. Scans, restores and imports never send alerts. */
public final class RepeatDebitReceiver extends BroadcastReceiver {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final String KEY = "repeat_debit_window";
    private static final int MAX_ROWS = 64;

    @Override public void onReceive(Context context, Intent intent) {
        if (!Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction())) return;
        Context app = context.getApplicationContext();
        long now = System.currentTimeMillis();
        PendingResult pending = goAsync();
        WORKER.execute(() -> {
            try {
                if (!RepeatAlertSettings.enabled(app) || RepeatAlertSettings.needsAccess(app)) return;
                SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
                if (parts == null || parts.length == 0 || parts[0] == null) return;
                String sender = parts[0].getOriginatingAddress();
                if (sender == null || BankRules.resolve(sender) == null) return;
                StringBuilder body = new StringBuilder();
                for (SmsMessage part : parts) {
                    if (part == null || !sender.equals(part.getOriginatingAddress())
                            || part.getMessageBody() == null) return;
                    body.append(part.getMessageBody());
                }
                Transaction debit = parse(sender, body.toString(), now);
                if (debit != null && record(app, debit, now) && RepeatAlertSettings.enabled(app))
                    RepeatDebitNotification.post(app);
            } catch (Exception unavailable) {
                Log.w("RepeatDebitReceiver", "Could not check incoming withdrawal");
            } finally {
                pending.finish();
            }
        });
    }

    static Transaction parse(String sender, String body, long now) {
        String bank = BankRules.resolve(sender);
        if (bank == null) return null;
        bank = BankIdentity.messageBank(bank, sender, body);
        long event = MessageDate.eventTime(body, now, BankRules.calendar(bank));
        if (event < now - DebitReview.WINDOW || event > now + DebitReview.WINDOW) return null;
        Transaction t = BalanceData.parseMovement(bank, sender, body, event, false, 0);
        if (t == null || t.amount >= 0 || t.account == null || t.account.isEmpty() || t.balance == null)
            return null;
        return new Transaction(t.bank, t.account, event, t.amount, t.balance, null, null);
    }

    static boolean record(Context context, Transaction debit, long now) throws Exception {
        synchronized (BalanceData.class) {
            return record(DataGeneration.dataPrefs(context), debit, now);
        }
    }

    private static boolean record(SharedPreferences prefs, Transaction debit, long now) throws Exception {
        String saved = prefs.getString(KEY, null);
        List<Transaction> rows = saved == null ? new ArrayList<>() : BalanceData.deserializeTransactions(
            BalanceData.decryptStorePayload(saved), MAX_ROWS);
        rows.removeIf(t -> t.date < now - DebitReview.WINDOW || t.date > now + DebitReview.WINDOW);
        boolean match = false;
        for (Transaction t : rows) {
            if (!debit.bank.equals(t.bank) || !debit.account.equals(t.account) || debit.amount != t.amount
                    || Math.abs(t.date - debit.date) > DebitReview.WINDOW) continue;
            if (debit.balance.equals(t.balance)) return false; // Redelivery, even after a match.
            // Bank timestamps can have minute precision. Two different balances can prove
            // two withdrawals even within that minute, or when texts arrive out of order.
            if ((t.date <= debit.date && debit.balance - t.balance == debit.amount)
                    || (t.date >= debit.date && t.balance - debit.balance == debit.amount))
                match = true;
        }
        if (rows.size() == MAX_ROWS) rows.remove(0);
        rows.add(debit);
        String encrypted = BalanceData.encryptStorePayload(BalanceData.serializeTransactions(rows));
        return prefs.edit().putString(KEY, encrypted).commit() && match;
    }

    static void clear(Context context) {
        Context app = context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                synchronized (BalanceData.class) {
                    DataGeneration.dataPrefs(app).edit().remove(KEY).apply();
                }
                RepeatDebitNotification.cancel(app);
            } catch (RuntimeException unavailable) {
                Log.w("RepeatDebitReceiver", "Could not clear recent withdrawals");
            }
        });
    }
}
