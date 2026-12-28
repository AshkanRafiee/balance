package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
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
    private boolean autoHide;
    private long yesterday;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        autoHide = BalanceData.isAutoHide(context);
        DataGeneration.clearForTests(context);
        BalanceData.reset(context, true);
        // Keep the screen masked until the synthetic inbox is installed.
        BalanceData.setAutoHide(context, true);
        yesterday = LocalDate.now().minusDays(1).atTime(12, 0).atZone(ZoneId.systemDefault())
            .toInstant().toEpochMilli();
    }

    @After public void tearDown() {
        BalanceData.reset(context, true);
        DataGeneration.clearForTests(context);
        BalanceData.setAutoHide(context, autoHide);
    }

    @Test public void firstRevealScansOnlyHistoryAndDoesNotRescanOnStoreNotification() {
        ScanOutcomeRepairTest.FixtureProvider inbox = new ScanOutcomeRepairTest.FixtureProvider(3);
        inbox.messageDate = yesterday;
        inbox.newerNoiseRows = 2;
        Context provider = ScanOutcomeRepairTest.withProvider(context, inbox);
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            screen.onActivity(activity -> reveal(activity, provider));
            awaitReport(screen);
            screen.onActivity(activity -> {
                assertNull(find(activity, R.string.insights_empty));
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
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            screen.onActivity(activity -> reveal(activity, broken));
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
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            screen.onActivity(activity -> reveal(activity, denied));
            awaitReport(screen);
            screen.onActivity(activity -> {
                assertNotNull(find(activity, R.string.insights_saved_only));
                assertNull(find(activity, R.string.insights_empty));
            });
            assertEquals(0, inbox.fullQueries);
        }
    }

    @Test public void irregularHistoryShowsWeeklyContextWithoutInventingForecast() {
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
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            screen.onActivity(activity -> reveal(activity, denied));
            awaitReport(screen);
            screen.onActivity(activity -> {
                assertNotNull(find(activity, R.string.insights_month));
                find(activity, R.string.insights_plan).performClick();
                assertNotNull(find(activity, R.string.insights_forecast));
                assertNotNull(find(activity, R.string.insights_unstable));
                assertNull(find(activity, R.string.insights_unavailable));
                find(activity, R.string.replay_details).performClick();
                assertNotNull(find(activity, R.string.insights_months));
                assertNotNull(find(activity, R.string.insights_weeks));
            });
        }
    }

    private static void reveal(InsightsActivity activity, Context provider) {
        activity.historyContextForTest = provider;
        assertTrue(find(activity, R.string.insights_show).performClick());
        assertNotNull(find(activity, R.string.insights_updating_history));
        assertNull(find(activity, R.string.insights_empty));
    }

    static void awaitReport(ActivityScenario<InsightsActivity> screen) {
        AtomicBoolean ready = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        do {
            screen.onActivity(activity -> {
                assertNull(find(activity, R.string.insights_retry));
                ready.set(find(activity, R.string.insights_updating_history) == null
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
