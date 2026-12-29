package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public final class InsightsLoadingTest {
    private Context context;
    private volatile Context inboxContext;
    private final Application.ActivityLifecycleCallbacks fixture = new Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityCreated(Activity activity, Bundle state) {
            if (activity instanceof InsightsActivity insights) insights.historyContextForTest = inboxContext;
        }
        @Override public void onActivityStarted(Activity activity) {}
        @Override public void onActivityResumed(Activity activity) {}
        @Override public void onActivityPaused(Activity activity) {}
        @Override public void onActivityStopped(Activity activity) {}
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
        @Override public void onActivityDestroyed(Activity activity) {}
    };
    private boolean autoHide;
    private long yesterday;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ((Application) context.getApplicationContext()).registerActivityLifecycleCallbacks(fixture);
        autoHide = BalanceData.isAutoHide(context);
        DataGeneration.clearForTests(context);
        BalanceData.reset(context, true);
        BalanceData.setAutoHide(context, true);
        yesterday = LocalDate.now().minusDays(1).atTime(12, 0).atZone(ZoneId.systemDefault())
            .toInstant().toEpochMilli();
    }

    @After public void tearDown() {
        ((Application) context.getApplicationContext()).unregisterActivityLifecycleCallbacks(fixture);
        BalanceData.reset(context, true);
        DataGeneration.clearForTests(context);
        BalanceData.setAutoHide(context, autoHide);
    }

    @Test public void openingScansOnlyHistoryAndDoesNotRescanOnStoreNotification() {
        ScanOutcomeRepairTest.FixtureProvider inbox = new ScanOutcomeRepairTest.FixtureProvider(3);
        inbox.messageDate = yesterday;
        inbox.newerNoiseRows = 2;
        Context provider = ScanOutcomeRepairTest.withProvider(context, inbox);
        inboxContext = provider;
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            awaitReport(screen);
            screen.onActivity(activity -> {
                assertNotNull(find(activity, R.string.insights_tap_week));
                assertNull(find(activity, R.string.insights_update_failed));
                BalanceData.notifyHistoryChanged();
                assertNotNull(find(activity, R.string.insights_preparing));
            });
            awaitReport(screen);
            assertEquals(1, BalanceData.readTransactions(context).size());
            assertEquals(1, inbox.fullQueries);
            assertEquals(0, inbox.emptyIncrementalQueries);
            assertEquals(0, context.getSharedPreferences(BalanceData.PREFS_PREF, 0)
                .getLong(BalanceData.KEY_SCANNED_THROUGH, 0));
        }
    }

    @Test public void failedScanOffersRetryAndUnchangedEmptyScanSettles() {
        Context broken = ScanOutcomeRepairTest.withProvider(context, new ScanOutcomeRepairTest.FixtureProvider(2));
        Context empty = ScanOutcomeRepairTest.withProvider(context, new ScanOutcomeRepairTest.FixtureProvider(0));
        inboxContext = broken;
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            awaitReport(screen);
            screen.onActivity(activity -> {
                activity.historyContextForTest = empty;
                assertTrue(find(activity, R.string.insights_update_failed).performClick());
                assertNotNull(find(activity, R.string.insights_updating_history));
            });
            awaitReport(screen);
            screen.onActivity(activity -> {
                assertNull(find(activity, R.string.insights_update_failed));
                assertNotNull(find(activity, CalDate.today(RegionHelper.isIran(activity)).day == 1
                    ? R.string.insights_first_day : R.string.insights_empty));
            });
        }
    }

    @Test public void deniedSmsPermissionKeepsSavedReportAvailable() {
        assertTrue(BalanceData.writeTransactions(context, Collections.singletonList(
            new Transaction("Saman", yesterday, -1000))));
        ScanOutcomeRepairTest.FixtureProvider inbox = new ScanOutcomeRepairTest.FixtureProvider(3);
        Context denied = new ContextWrapper(ScanOutcomeRepairTest.withProvider(context, inbox)) {
            @Override public int checkSelfPermission(String permission) {
                return PackageManager.PERMISSION_DENIED;
            }
        };
        inboxContext = denied;
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            awaitReport(screen);
            screen.onActivity(activity -> {
                assertNotNull(find(activity, R.string.insights_saved_only));
                assertNotNull(find(activity, R.string.insights_tap_week));
            });
            assertEquals(0, inbox.fullQueries);
        }
    }

    @Test public void allInsightsAppearTogetherWithoutNavigation() {
        ArrayList<Transaction> rows = new ArrayList<>();
        LocalDate today = LocalDate.now();
        for (int i = 0; i < 17; i++) {
            long date = today.minusDays(1).minusWeeks(i).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
            rows.add(new Transaction("Saman", date, i == 0 ? -500_000L : -10_000L));
        }
        assertTrue(BalanceData.writeTransactions(context, rows));
        Context denied = new ContextWrapper(context) {
            @Override public int checkSelfPermission(String permission) {
                return PackageManager.PERMISSION_DENIED;
            }
        };
        inboxContext = denied;
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            awaitReport(screen);
            screen.onActivity(activity -> {
                assertNotNull(find(activity, R.string.insights_month));
                assertNotNull(find(activity, R.string.replay_title));
                assertNotNull(find(activity, R.string.insights_months));
                assertNotNull(find(activity, R.string.insights_weeks));
            });
            BalanceData.toggleExcluded(context, "Saman");
            try {
                awaitReport(screen);
                screen.onActivity(activity -> assertNull(find(activity, R.string.replay_title)));
            } finally {
                BalanceData.toggleExcluded(context, "Saman");
            }
            awaitReport(screen);
            screen.onActivity(activity -> assertNotNull(find(activity, R.string.replay_title)));
        }
    }

    @Test public void excludedSiblingNeverChangesChartsOrPurchaseEstimates() throws Exception {
        ArrayList<Transaction> rows = new ArrayList<>();
        LocalDate today = LocalDate.now();
        ZoneId zone = ZoneId.systemDefault();
        for (int i = 0; i < 13; i++) {
            long time = today.minusDays(1).minusWeeks(i).atStartOfDay(zone).toInstant().toEpochMilli();
            rows.add(new Transaction("Melli", "111", time, -900_000L, null));
            rows.add(new Transaction("Melli", "222", time, -50_000L, null));
            rows.add(new Transaction("Saman", "111", time, -20_000L, null));
        }
        assertTrue(BalanceData.writeTransactions(context, rows));
        String key = BalanceData.storageKey("Melli", "111");
        BalanceData.toggleExcluded(context, key);
        try {
            Insights.Report report = Insights.load(context);
            assertEquals(70_000L, report.replay.typical.longValueExact());
            assertEquals(70_000L, report.replay.reserve.longValueExact());
            assertEquals(26, report.replay.withdrawalCount());
            assertEquals(13, report.replay.individuallyCovered(java.math.BigInteger.valueOf(20_000)));
            assertEquals(50_000L, report.replay.singleBuffer().longValueExact());
            assertEquals(2, report.periods[2].repeats.size());
            for (Insights period : report.periods) {
                for (var week : period.out) assertEquals(70_000L, week.longValueExact());
            }
            var month = report.months.complete.current;
            assertEquals(month.withdrawalCount / 2 * 70_000L, month.withdrawals.longValueExact());
            assertEquals(39, BalanceData.readTransactions(context).size());
        } finally {
            BalanceData.toggleExcluded(context, key);
        }
        assertEquals(970_000L, Insights.load(context).replay.typical.longValueExact());
    }

    static void awaitReport(ActivityScenario<InsightsActivity> screen) {
        AtomicBoolean ready = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            screen.onActivity(activity -> {
                assertNull(find(activity, R.string.insights_retry));
                ready.set(find(activity, R.string.insights_month) != null
                    && find(activity, R.string.insights_updating_history) == null
                    && find(activity, R.string.insights_preparing) == null);
            });
            if (ready.get()) return;
            SystemClock.sleep(20);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Insights did not finish loading");
    }

    private static View find(InsightsActivity activity, int label) {
        ArrayList<View> views = new ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(views, activity.getString(label),
            View.FIND_VIEWS_WITH_TEXT);
        for (View view : views) if (view.isShown()) return view;
        return null;
    }
}
