package com.ashkanrafiee.balance;

import com.ashkanrafiee.balance.ScanFailure.Operation;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.provider.Telephony;
import android.util.Log;

import java.util.LinkedHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;

/** First-run inbox preparation, shared across activity recreation and dashboard handoff. */
final class OnboardingScan {
    private static OnboardingScan current;

    private final Context app;
    private final AtomicInteger inboxChanges = new AtomicInteger();
    private final ContentObserver observer = new ContentObserver(null) {
        @Override public void onChange(boolean selfChange) { inboxChanges.incrementAndGet(); }
        @Override public void onChange(boolean selfChange, Uri uri) { onChange(selfChange); }
    };
    private final boolean observing;
    private final FutureTask<PreparedBalances> balances;
    private final FutureTask<Boolean> history;
    private boolean dashboardReleased;

    private OnboardingScan(Context app, WorkProgress historyProgress) {
        this.app = app;
        boolean registered = false;
        try {
            app.getContentResolver().registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer);
            registered = true;
        } catch (RuntimeException e) {
            Log.w("Balance", "could not observe SMS during onboarding", e);
        }
        observing = registered;
        balances = preparation(ScanSupportDetails.Pass.BALANCE, () -> {
            int before = inboxChanges.get();
            LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
            BalanceData.ScanOutcome outcome = BalanceData.scanSmsOutcome(app, saved, null);
            return new PreparedBalances(before, saved, outcome);
        });
        history = preparation(ScanSupportDetails.Pass.HISTORY, () ->
            BalanceData.scanHistoryOutcome(app, historyProgress).succeeded());
    }

    // Record unexpected task failures once on the worker, even if nobody awaits the result.
    // Normal scan outcomes are already recorded by the individual passes.
    private <T> FutureTask<T> preparation(ScanSupportDetails.Pass pass, Callable<T> work) {
        return new FutureTask<>(() -> {
            ScanFailure.begin();
            try {
                ScanFailure.at(pass == ScanSupportDetails.Pass.BALANCE
                    ? Operation.ONBOARDING_PREPARE_BALANCES : Operation.ONBOARDING_PREPARE_HISTORY);
                return work.call();
            } catch (Exception | Error failure) {
                ScanFailure.caught(failure);
                new ScanSupportDetails.Attempt(app, pass).finish(
                    new BalanceData.ScanOutcome(BalanceData.ScanOutcome.Status.SAVE_ERROR, 0));
                throw failure;
            } finally {
                ScanFailure.clear();
            }
        });
    }

    static void start(Context context) { start(context, null); }

    static synchronized void start(Context context, WorkProgress historyProgress) {
        if (current != null || context.checkSelfPermission(Manifest.permission.READ_SMS)
                != PackageManager.PERMISSION_GRANTED) return;
        current = new OnboardingScan(context.getApplicationContext(), historyProgress);
        new Thread(current::run, "onboarding-scan").start();
    }

    static synchronized OnboardingScan current() { return current; }

    private void run() {
        balances.run();
        history.run();
        clearIfFinished(false);
    }

    /** Called only on a worker. The snapshot is available before history takes the store lock. */
    PreparedBalances awaitBalances() throws InterruptedException {
        try {
            return balances.get();
        } catch (ExecutionException e) {
            Log.w("Balance", "first-run balance preparation failed", e);
            return null;
        }
    }

    boolean awaitHistory() throws InterruptedException {
        try {
            return history.get();
        } catch (ExecutionException e) {
            Log.w("Balance", "first-run history preparation failed", e);
            return false;
        }
    }

    boolean inboxUnchanged(PreparedBalances result) {
        return observing && result.inboxChanges == inboxChanges.get();
    }

    /** The dashboard is now observing SMS itself. It can release the completed preparation. */
    void release() { clearIfFinished(true); }

    private void clearIfFinished(boolean releaseDashboard) {
        synchronized (OnboardingScan.class) {
            dashboardReleased |= releaseDashboard;
            if (current != this || !dashboardReleased || !history.isDone()) return;
            current = null;
        }
        if (observing) app.getContentResolver().unregisterContentObserver(observer);
    }

    static final class PreparedBalances {
        final int inboxChanges;
        final LinkedHashMap<String, Bank> saved;
        final BalanceData.ScanOutcome outcome;

        PreparedBalances(int inboxChanges, LinkedHashMap<String, Bank> saved,
                BalanceData.ScanOutcome outcome) {
            this.inboxChanges = inboxChanges;
            this.saved = saved;
            this.outcome = outcome;
        }
    }
}
