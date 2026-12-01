package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.provider.Telephony;
import android.view.View;
import android.view.ViewGroup;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.InputStream;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import androidx.lifecycle.Lifecycle;

/** Verifies that a new SMS updates the visible dashboard without a manual refresh. */
@RunWith(AndroidJUnit4.class)
public final class DashboardSmsRefreshTest {
    private static final String SENDER = "500095";
    private static final String FIRST = "available balance 5,000,000";
    private static final String SECOND = "available balance 6,000,000";
    private static final String DEPOSIT =
        "مبلغ 200,000 ریال به حساب شما واریز شد، موجودی: 3,000,000 ریال";

    private Context context;
    private ActivityScenario<MainActivity> scenario;
    private LinkedHashMap<String, Bank> originalBalances;
    private java.util.Set<String> originalExcluded;
    private boolean originalOnboarding;
    private boolean originalShowCommitments;
    private boolean originalHidden;
    private boolean originalAutoHide;
    private String originalLanguage;
    private String originalCurrency;
    private int originalRegion;

    @Before public void setUp() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        originalBalances = BalanceData.read(context);
        originalExcluded = new HashSet<>(BalanceData.getExcluded(context));
        originalOnboarding = BalanceData.isOnboardingSeen(context);
        originalShowCommitments = BalanceData.getShowCommitments(context);
        originalHidden = BalanceData.isHidden(context);
        originalAutoHide = BalanceData.isAutoHide(context);
        originalLanguage = LocaleHelper.currentTag(context);
        originalCurrency = CurrencyHelper.currency(context);
        originalRegion = RegionHelper.region(context);

        LocaleHelper.setLanguage(context, "en");
        CurrencyHelper.setCurrency(context, CurrencyHelper.CURRENCY_RIAL);
        RegionHelper.setRegion(context, RegionHelper.REGION_INTERNATIONAL);
        BalanceData.setOnboardingSeen(context, true);
        BalanceData.setShowCommitments(context, false);
        setHidden(false);
        BalanceData.setAutoHide(context, false);
        BalanceData.setExcluded(context, new HashSet<>());
        BalanceData.reset(context, true);
        BalanceData.setOnboardingSeen(context, true);
        BalanceData.setShowCommitments(context, false);
        grantSms();
        exec("cmd appops set " + context.getPackageName()
            + " android:read_restricted_messages allow");
        clearInbox();
    }

    @After public void tearDown() throws Exception {
        MainActivity.setRefreshGateForTest(null, null);
        if (scenario != null) {
            try {
                scenario.close();
            } catch (AssertionError activityDidNotDestroy) {
                // A scan callback can leave the scenario paused while its worker unwinds. Finish
                // the activity explicitly so the following provider cleanup cannot race the UI.
                try { scenario.onActivity(Activity::finish); } catch (Exception ignored) { }
            }
        }
        OnboardingScan preparation = OnboardingScan.current();
        if (preparation != null) {
            preparation.awaitHistory();
            preparation.release();
        }
        clearInbox();
        BalanceData.reset(context, true);
        BalanceData.write(context, originalBalances);
        BalanceData.setExcluded(context, originalExcluded);
        BalanceData.setOnboardingSeen(context, originalOnboarding);
        BalanceData.setShowCommitments(context, originalShowCommitments);
        setHidden(originalHidden);
        BalanceData.setAutoHide(context, originalAutoHide);
        LocaleHelper.setLanguage(context, originalLanguage);
        CurrencyHelper.setCurrency(context, originalCurrency);
        RegionHelper.setRegion(context, originalRegion);
    }

    @Test public void newMessageUpdatesDashboardWithoutRefreshTap() throws Exception {
        scenario = ActivityScenario.launch(MainActivity.class);
        await(() -> hasView(R.id.dashboard_empty_state), 20_000);

        long base = System.currentTimeMillis();
        seed(FIRST, base);
        await(() -> bankAmount() == 5_000_000L && hasView(R.id.dashboard_bank_list), 45_000);
        scenario.onActivity(activity -> {
            assertNotNull("the new bank is rendered in the native dashboard",
                activity.findViewById(R.id.dashboard_bank_list));
            assertTrue("the dashboard exposes the refreshed bank name",
                hasText(activity.getWindow().getDecorView(), "Saman"));
        });

        seed(SECOND, base + 2_000L);
        await(() -> bankAmount() == 6_000_000L, 45_000);
        assertEquals(6_000_000L, bankAmount());
    }

    @Test public void preparedBalanceRendersWhileHistoryHoldsStoreLockWithoutAnotherScan()
            throws Exception {
        seed(DEPOSIT, System.currentTimeMillis() - 2_000L);
        CountDownLatch historyStarted = new CountDownLatch(1);
        CountDownLatch historyRelease = new CountDownLatch(1);
        CountDownLatch duplicateStarted = new CountDownLatch(1);
        CountDownLatch duplicateRelease = new CountDownLatch(1);
        MainActivity.setRefreshGateForTest(duplicateStarted, duplicateRelease);
        OnboardingScan.start(context.getApplicationContext(), new WorkProgress() {
            @Override public void stage(int resource) {
                if (resource != R.string.scan_stage_reading) return;
                historyStarted.countDown();
                try {
                    historyRelease.await(45, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            @Override public void progress(long done, long total) {}
        });
        OnboardingScan preparation = OnboardingScan.current();
        try {
            assertNotNull(preparation);
            assertTrue("history should be collecting messages", historyStarted.await(10, TimeUnit.SECONDS));
            OnboardingScan.start(context.getApplicationContext());
            assertSame(preparation, OnboardingScan.current());
            scenario = ActivityScenario.launch(MainActivity.class);
            await(() -> duplicateStarted.getCount() == 0 || dashboardIdle(), 20_000);
            assertEquals("the dashboard should reuse successful preparation", 1,
                duplicateStarted.getCount());
            assertTrue(hasView(R.id.dashboard_bank_list));
        } finally {
            historyRelease.countDown();
            duplicateRelease.countDown();
        }
        assertTrue(preparation.awaitHistory());
        assertEquals(3_000_000L, bankAmount());
        assertEquals(200_000L, BalanceData.readTransactions(context).get(0).amount);
    }

    @Test public void dashboardCatchesSmsArrivingBetweenPreparationAndHandoff() throws Exception {
        long base = System.currentTimeMillis() - 4_000L;
        seed(FIRST, base);
        OnboardingScan.start(context.getApplicationContext());
        OnboardingScan preparation = OnboardingScan.current();
        assertNotNull(preparation);
        OnboardingScan.PreparedBalances prepared = preparation.awaitBalances();
        assertNotNull(prepared);
        assertTrue(prepared.outcome.succeeded());
        assertTrue(preparation.inboxUnchanged(prepared));

        seed(SECOND, base + 2_000L);
        await(() -> !preparation.inboxUnchanged(prepared), 10_000);
        scenario = ActivityScenario.launch(MainActivity.class);
        await(() -> dashboardIdle() && bankAmount() == 6_000_000L, 20_000);
        assertTrue(hasView(R.id.dashboard_bank_list));
    }

    @Test public void savedBalancesStayVisibleAndQuietDuringLaunchAndUnchangedResume()
            throws Exception {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Saman", new Bank("Saman", 5_000_000L, System.currentTimeMillis(), SENDER));
        BalanceData.write(context, saved);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        MainActivity.setRefreshGateForTest(started, release);
        try {
            scenario = ActivityScenario.launch(MainActivity.class);
            assertTrue("dashboard must reach the background scan", started.await(10,
                TimeUnit.SECONDS));
            await(() -> hasView(R.id.dashboard_bank_list), 20_000);
            final View[] originalList = {null};
            scenario.onActivity(activity -> {
                assertFalse("saved balances must not get an automatic spinner",
                    hasVisibleProgress(activity.getWindow().getDecorView()));
            });
            release.countDown();
            await(this::dashboardIdle, 45_000);
            scenario.onActivity(activity ->
                originalList[0] = activity.findViewById(R.id.dashboard_bank_list));
            MainActivity.setRefreshGateForTest(null, null);
            scenario.moveToState(Lifecycle.State.CREATED);
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(this::dashboardIdle, 45_000);
            scenario.onActivity(activity -> {
                assertSame("unchanged resume must not rebuild the bank tree", originalList[0],
                    activity.findViewById(R.id.dashboard_bank_list));
                assertFalse("unchanged resume stays quiet",
                    hasVisibleProgress(activity.getWindow().getDecorView()));
            });
        } finally {
            MainActivity.setRefreshGateForTest(null, null);
            release.countDown();
        }
    }

    @Test public void explicitRefreshShowsProgressEvenWithSavedBalances() throws Exception {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        for (int i = 0; i < 24; i++) {
            String account = String.valueOf(1000 + i);
            saved.put("Saman|" + account, new Bank("Saman", 5_000_000L + i, now, SENDER, account));
        }
        BalanceData.write(context, saved);
        scenario = ActivityScenario.launch(MainActivity.class);
        await(this::dashboardIdle, 45_000);
        await(() -> {
            boolean[] laidOut = {false};
            scenario.onActivity(activity -> {
                ViewGroup banks = activity.findViewById(R.id.dashboard_bank_list);
                laidOut[0] = banks != null && banks.getChildCount() > 12
                    && banks.getChildAt(12).getTop() > 0;
            });
            return laidOut[0];
        }, 10_000);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        MainActivity.setRefreshGateForTest(started, release);
        ViewGroup[] list = {null};
        View[] row = {null};
        android.widget.ScrollView[] scroll = {null};
        android.graphics.drawable.Drawable[] refreshBackground = {null};
        int[] y = {0};
        try {
            scenario.onActivity(activity -> {
                list[0] = activity.findViewById(R.id.dashboard_bank_list);
                row[0] = list[0].getChildAt(12);
                View ancestor = list[0];
                while (!(ancestor instanceof android.widget.ScrollView))
                    ancestor = (View) ancestor.getParent();
                scroll[0] = (android.widget.ScrollView) ancestor;
                scroll[0].scrollTo(0, list[0].getTop() + row[0].getTop());
                row[0].setFocusableInTouchMode(true);
                assertTrue(row[0].requestFocus());
                y[0] = scroll[0].getScrollY();
                assertTrue("fixture must be scrolled", y[0] > 0);
                View refresh = activity.findViewById(R.id.dashboard_refresh_button);
                refreshBackground[0] = refresh.getBackground();
                refresh.performClick();
            });
            assertTrue("manual refresh must start the scan", started.await(10, TimeUnit.SECONDS));
            scenario.onActivity(activity -> {
                assertNotNull("saved content remains during manual refresh",
                    activity.findViewById(R.id.dashboard_bank_list));
                assertTrue("manual refresh must visibly acknowledge the action",
                    hasVisibleProgress(activity.getWindow().getDecorView()));
                assertFalse("the invisible canvas must not run a second animation",
                    findBalanceView(activity.getWindow().getDecorView()).spinnerRunning);
                assertTrue(hasText(activity.findViewById(R.id.dashboard_total_card),
                    activity.getString(R.string.status_refreshing)));
                assertSame(list[0], activity.findViewById(R.id.dashboard_bank_list));
                assertSame(row[0], activity.getCurrentFocus());
                assertEquals(y[0], scroll[0].getScrollY());
                assertSame(refreshBackground[0],
                    activity.findViewById(R.id.dashboard_refresh_button).getBackground());
            });
        } finally {
            MainActivity.setRefreshGateForTest(null, null);
            release.countDown();
        }
        await(this::dashboardIdle, 45_000);
        scenario.onActivity(activity -> {
            assertSame(list[0], activity.findViewById(R.id.dashboard_bank_list));
            assertSame(row[0], activity.getCurrentFocus());
            assertEquals(y[0], scroll[0].getScrollY());
        });
    }

    private boolean dashboardIdle() {
        final boolean[] idle = {false};
        scenario.onActivity(activity -> {
            MainActivity.BalanceView view = findBalanceView(activity.getWindow().getDecorView());
            idle[0] = view != null && !view.refreshing;
        });
        return idle[0];
    }

    @Test public void disabledCardSkipsWorkAndDropsAnInFlightResultUntilReenabled()
            throws Exception {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Saman", new Bank("Saman", 5_000_000L, System.currentTimeMillis(), SENDER));
        BalanceData.write(context, saved);
        View[] banks = {null};
        scenario = ActivityScenario.launch(MainActivity.class);
        await(this::dashboardIdle, 45_000);
        scenario.onActivity(activity -> {
            MainActivity.BalanceView view = findBalanceView(activity.getWindow().getDecorView());
            banks[0] = activity.findViewById(R.id.dashboard_bank_list);
            assertNotNull(banks[0]);
            view.invalidateCommitmentSummary();
            assertFalse("disabled at startup", view.commitmentSummaryLoaded);
            assertFalse("invalidation while disabled must not start a worker",
                view.commitmentSummaryLoading);
            BalanceData.setShowCommitments(context, true);
            view.updateSmsBanner();
            assertTrue(view.commitmentSummaryLoading);
            // Finish the toggle on this UI turn, before the worker can publish anything.
            BalanceData.setShowCommitments(context, false);
            view.updateSmsBanner();
        });
        await(() -> summarySettled(false), 20_000);
        scenario.onActivity(activity -> {
            BalanceData.setShowCommitments(context, true);
            findBalanceView(activity.getWindow().getDecorView()).updateSmsBanner();
        });
        await(() -> summarySettled(true), 20_000);
        scenario.onActivity(activity -> assertSame("a card summary change keeps bank controls",
            banks[0], activity.findViewById(R.id.dashboard_bank_list)));
    }

    private boolean summarySettled(boolean visible) {
        boolean[] settled = {false};
        scenario.onActivity(activity -> {
            MainActivity.BalanceView view = findBalanceView(activity.getWindow().getDecorView());
            settled[0] = !view.commitmentSummaryLoading && view.commitmentSummaryGood == visible
                && (view.commitmentSummary != null) == visible
                && (activity.findViewById(R.id.dashboard_commitments_card) != null) == visible;
        });
        return settled[0];
    }

    @Test public void manualRefreshQueuedDuringAutomaticScan_keepsItsVisibleFollowup()
            throws Exception {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Saman", new Bank("Saman", 5_000_000L, System.currentTimeMillis(), SENDER));
        BalanceData.write(context, saved);
        HistoryWarmup.invalidate();
        CountDownLatch automaticStarted = new CountDownLatch(1);
        CountDownLatch automaticRelease = new CountDownLatch(1);
        CountDownLatch manualStarted = new CountDownLatch(1);
        CountDownLatch manualRelease = new CountDownLatch(1);
        MainActivity.setRefreshGateForTest(automaticStarted, automaticRelease);
        try {
            scenario = ActivityScenario.launch(MainActivity.class);
            assertTrue(automaticStarted.await(10, TimeUnit.SECONDS));
            scenario.onActivity(activity -> activity.findViewById(R.id.dashboard_refresh_button)
                .performClick());
            MainActivity.setRefreshGateForTest(manualStarted, manualRelease);
            automaticRelease.countDown();
            assertTrue("the queued manual scan must run", manualStarted.await(10, TimeUnit.SECONDS));
            assertFalse("history warm-up must wait for the queued balance pass",
                hasWarmHistory());
            scenario.onActivity(activity -> {
                assertTrue("the queued manual pass must retain visible-refresh ownership",
                    findBalanceView(activity.getWindow().getDecorView()).refreshVisible);
                assertTrue(hasVisibleProgress(activity.getWindow().getDecorView()));
                assertNotNull(activity.findViewById(R.id.dashboard_bank_list));
            });
        } finally {
            MainActivity.setRefreshGateForTest(null, null);
            automaticRelease.countDown();
            manualRelease.countDown();
        }
        await(this::dashboardIdle, 45_000);
        await(this::hasWarmHistory, 20_000);
    }

    private boolean hasWarmHistory() throws Exception {
        HistoryReader.Result result = HistoryWarmup.take((String) null, null,
            HistoryActivity.Filter.ALL, "", java.util.Collections.emptyList(),
            RegionHelper.isIran(context), context);
        if (result == null) return false;
        result.close();
        return true;
    }

    private static MainActivity.BalanceView findBalanceView(View view) {
        if (view instanceof MainActivity.BalanceView) return (MainActivity.BalanceView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                MainActivity.BalanceView found = findBalanceView(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean hasVisibleProgress(View view) {
        if (view instanceof android.widget.ProgressBar && view.isShown()) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                if (hasVisibleProgress(group.getChildAt(i))) return true;
        }
        return false;
    }

    private long bankAmount() {
        LinkedHashMap<String, Bank> banks = BalanceData.read(context);
        for (Bank bank : banks.values()) {
            if ("Saman".equals(bank.name)) return bank.amount;
        }
        return Long.MIN_VALUE;
    }

    private boolean hasView(int id) {
        final boolean[] found = {false};
        scenario.onActivity(activity -> found[0] = activity.findViewById(id) != null);
        return found[0];
    }

    private static boolean hasText(View view, String wanted) {
        if (view instanceof android.widget.TextView
                && wanted.equals(((android.widget.TextView) view).getText().toString())) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (hasText(group.getChildAt(i), wanted)) return true;
            }
        }
        return false;
    }

    private void grantSms() {
        InstrumentationRegistry.getInstrumentation().getUiAutomation()
            .grantRuntimePermission(context.getPackageName(), Manifest.permission.READ_SMS);
    }

    private void setHidden(boolean hidden) {
        context.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(BalanceData.KEY_HIDDEN, hidden).commit();
    }

    private void seed(String body, long base) throws Exception {
        String body64 = android.util.Base64.encodeToString(
            body.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        exec("am broadcast -n com.ashkanrafiee.smsinject/.SeedReceiver"
            + " -a com.ashkanrafiee.smsinject.SEED -e sender " + SENDER
            + " -e body64 " + body64 + " -e base " + base);
        awaitSms(body);
    }

    private void awaitSms(String body) throws Exception {
        long deadline = System.currentTimeMillis() + 45_000L;
        while (System.currentTimeMillis() < deadline) {
            try (android.database.Cursor cursor = context.getContentResolver().query(
                    Telephony.Sms.Inbox.CONTENT_URI,
                    new String[]{Telephony.Sms.ADDRESS, Telephony.Sms.BODY},
                    null, null, null)) {
                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        if (SENDER.equals(cursor.getString(0)) && body.equals(cursor.getString(1))) return;
                    }
                }
            }
            Thread.sleep(150L);
        }
        fail("seeded SMS did not arrive in time");
    }

    private void clearInbox() throws Exception {
        exec("am broadcast -n com.ashkanrafiee.smsinject/.SeedReceiver"
            + " -a com.ashkanrafiee.smsinject.CLEAR");
        long deadline = System.currentTimeMillis() + 45_000L;
        while (System.currentTimeMillis() < deadline) {
            try (android.database.Cursor cursor = context.getContentResolver().query(
                    Telephony.Sms.Inbox.CONTENT_URI, new String[]{Telephony.Sms._ID},
                    null, null, null)) {
                if (cursor == null || !cursor.moveToFirst()) return;
            }
            Thread.sleep(150L);
        }
        fail("SMS inbox did not clear in time");
    }

    private void exec(String command) throws Exception {
        android.os.ParcelFileDescriptor descriptor = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation().executeShellCommand(command);
        try (InputStream input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            byte[] buffer = new byte[1024];
            while (input.read(buffer) >= 0) { }
        }
        Thread.sleep(200L);
    }

    private interface Check { boolean ok() throws Exception; }

    private void await(Check check, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (check.ok()) return;
            Thread.sleep(150L);
        }
        assertTrue("dashboard did not refresh in time", check.ok());
    }
}
