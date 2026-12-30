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
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Only live deliveries enter this window. Scans, restores and imports never send alerts. */
public final class RepeatDebitReceiver extends BroadcastReceiver {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor();
    static final String KEY = "repeat_debit_window";
    private static final int MAX_ROWS = 64;

    @Override public void onReceive(Context context, Intent intent) {
        if (!Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction())) return;
        Context app = context.getApplicationContext();
        long now = System.currentTimeMillis();
        dispatch(8_000, goAsync()::finish, finished -> {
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
            if (debit != null && record(app, debit, now, finished)
                    && RepeatAlertSettings.enabled(app) && !finished.getAsBoolean())
                RepeatDebitNotification.post(app);
        });
    }

    interface Check { void run(BooleanSupplier finished) throws Exception; }

    // A restore can block the serial worker past Android's broadcast deadline.
    static void dispatch(long timeoutMs, Runnable finish, Check check) {
        AtomicBoolean finished = new AtomicBoolean();
        Runnable once = () -> {
            if (finished.compareAndSet(false, true)) finish.run();
        };
        try {
            var timeout = TIMER.schedule(once, timeoutMs, TimeUnit.MILLISECONDS);
            WORKER.execute(() -> {
                try {
                    if (!finished.get()) check.run(finished::get);
                } catch (Exception unavailable) {
                    Log.w("RepeatDebitReceiver", "Could not check incoming withdrawal");
                } finally {
                    once.run();
                    timeout.cancel(false);
                }
            });
        } catch (RuntimeException unavailable) {
            once.run();
            Log.w("RepeatDebitReceiver", "Could not schedule withdrawal check");
        }
    }

    static Transaction parse(String sender, String body, long now) {
        String bank = BankRules.resolve(sender);
        if (bank == null) return null;
        bank = BankIdentity.messageBank(bank, sender, body);
        long event = MessageDate.eventTime(body, now, BankRules.calendar(bank));
        if (event < now - DebitReview.WINDOW || event > now + DebitReview.WINDOW) return null;
        Transaction t = BalanceData.parseMovement(bank, sender, body, event, false, 0);
        if (t == null || t.amount >= 0) return null;
        return new Transaction(t.bank, t.account, event, t.amount, t.balance, null, t.content);
    }

    static boolean record(Context context, Transaction debit, long now) throws Exception {
        return record(context, debit, now, () -> false);
    }

    static boolean record(Context context, Transaction debit, long now, BooleanSupplier finished) throws Exception {
        synchronized (BalanceData.class) {
            if (finished.getAsBoolean()) return false;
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
            if (RepeatDebitMatch.duplicate(t, debit)) return false; // Even after a match.
            if (RepeatDebitMatch.matches(t, debit)) match = true;
        }
        if (rows.size() == MAX_ROWS) rows.remove(0);
        rows.add(debit);
        String encrypted = BalanceData.encryptStorePayload(BalanceData.serializeTransactions(rows));
        return prefs.edit().putString(KEY, encrypted).commit() && match;
    }

    // Reset already removed the window durably. Serialize dismissal with pending deliveries
    // without calling notification services under the data lock, including during recovery.
    static void dismissAfterReset(Context context) {
        clear(context, false);
    }

    static void clear(Context context) {
        clear(context, true);
    }

    private static void clear(Context context, boolean removeWindow) {
        Context app = context.getApplicationContext();
        WORKER.execute(() -> {
            try {
                if (removeWindow) {
                    synchronized (BalanceData.class) {
                        DataGeneration.dataPrefs(app).edit().remove(KEY).apply();
                    }
                }
                RepeatDebitNotification.cancel(app);
            } catch (RuntimeException unavailable) {
                Log.w("RepeatDebitReceiver", "Could not clear recent withdrawals");
            }
        });
    }
}
