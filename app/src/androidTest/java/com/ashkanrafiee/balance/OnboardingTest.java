package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** First-run setup and the informational guide opened from About. */
@RunWith(AndroidJUnit4.class)
public class OnboardingTest {

    private Context ctx;

    @Before public void setUp() throws Exception {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit().clear().commit();
        LocaleHelper.setLanguage(ctx, "");
    }

    @After public void tearDown() throws Exception {
        OnboardingScan preparation = OnboardingScan.current();
        if (preparation != null) {
            preparation.awaitHistory();
            preparation.release();
        }
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit().clear().commit();
        LocaleHelper.setLanguage(ctx, "");
        finishAll();
    }

    @Test public void firstLaunch_opensOnboardingFromMain() throws Exception {
        launch(MainActivity.class);
        assertTrue("the introduction must be foreground on a fresh install",
            waitUntil(() -> isResumed(OnboardingActivity.class), 20_000));
        assertOnScreen(OnboardingActivity.class, ctx.getString(R.string.onboarding_welcome_title));
    }

    @Test public void seenFlag_skipsOnboardingFromMain() throws Exception {
        BalanceData.setOnboardingSeen(ctx, true);
        grantReadSms();
        launch(MainActivity.class);
        sleep(2_000);
        assertFalse("a returning user must not see the introduction",
            isResumed(OnboardingActivity.class));
        assertTrue("the dashboard must be foreground for a returning user",
            isResumed(MainActivity.class));
    }

    @Test public void firstRunWalksAllPagesWithPermissionBeforeTheTutorial() throws Exception {
        grantReadSms();
        launchFirstRunGuide();
        assertOnScreen(OnboardingActivity.class, ctx.getString(R.string.onboarding_welcome_title));
        clickText(ctx.getString(R.string.onboarding_next));
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_sms_granted);
        clickText(ctx.getString(R.string.onboarding_next));
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_banks_title);
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_history_title);
        clickText(ctx.getString(R.string.onboarding_next));
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_cash_title);
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_commitments_title);
        assertFalse("Setup is not complete until the last page is confirmed",
            BalanceData.isOnboardingSeen(ctx));
        clickText(ctx.getString(R.string.onboarding_continue));
        assertTrue(waitUntil(() -> BalanceData.isOnboardingSeen(ctx), 5_000));
        assertTrue(waitUntil(() -> finished(OnboardingActivity.class), 5_000));
    }

    @Test public void firstRunCanDisableRepeatAlertsBeforeGrantingAccess() throws Exception {
        launchFirstRunGuide();
        clickText(ctx.getString(R.string.onboarding_next));
        assertOnScreenLiteral(OnboardingActivity.class, R.string.repeat_alerts_access);
        assertTrue(RepeatAlertSettings.enabled(ctx));
        clickText(ctx.getString(R.string.repeat_alerts_label));
        assertFalse(RepeatAlertSettings.enabled(ctx));
        clickText(ctx.getString(R.string.onboarding_back));
        clickText(ctx.getString(R.string.onboarding_next));
        clickText(ctx.getString(R.string.repeat_alerts_label));
        assertTrue(RepeatAlertSettings.enabled(ctx));
    }

    @Test public void swipeLeft_advancesThroughPages() throws Exception {
        launch(OnboardingActivity.class);
        assertOnScreen(OnboardingActivity.class, ctx.getString(R.string.onboarding_welcome_title));

        swipeLeft();
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_banks_title);

        swipeLeft();
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_cash_title);
    }

    @Test public void swipeRight_goesBackAPage() throws Exception {
        launch(OnboardingActivity.class);
        clickText(ctx.getString(R.string.onboarding_next));
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_banks_title);

        swipeRight();
        assertOnScreen(OnboardingActivity.class, ctx.getString(R.string.onboarding_welcome_title));
    }

    @Test public void swipeCannotBypassFirstRunPermissionPage() throws Exception {
        grantReadSms();
        launchFirstRunGuide();
        swipeLeft();
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_sms_title);
        swipeLeft();
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_sms_title);
        assertFalse(BalanceData.isOnboardingSeen(ctx));
    }

    @Test public void smsPermissionRequestIsInterruptedOnlyWithoutAResultOrAccess() {
        // Revoking READ_SMS in the running instrumentation can terminate the test process.
        assertTrue(OnboardingActivity.isSmsRequestInterrupted(new int[0], false));
        assertFalse(OnboardingActivity.isSmsRequestInterrupted(
            new int[]{PackageManager.PERMISSION_DENIED}, false));
        assertFalse(OnboardingActivity.isSmsRequestInterrupted(new int[0], true));
    }

    @Test public void replayDoesNotShowPermissionPageOrChangeFirstRunState() throws Exception {
        launch(OnboardingActivity.class);
        clickText(ctx.getString(R.string.onboarding_next));
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_banks_title);
        clickText(ctx.getString(R.string.onboarding_next));
        clickText(ctx.getString(R.string.onboarding_done));
        assertTrue(waitUntil(() -> finished(OnboardingActivity.class), 5_000));
        assertFalse(BalanceData.isOnboardingSeen(ctx));
    }

    @Test public void rtlParagraphFlowsRightToLeft() throws Exception {
        LocaleHelper.setLanguage(ctx, "fa");
        launch(OnboardingActivity.class);
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_welcome_body);
        AtomicBoolean rtl = new AtomicBoolean();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity a : ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)) {
                if (!(a instanceof OnboardingActivity)) continue;
                TextView tv = (TextView) findText(a.getWindow().getDecorView(),
                        a.getString(R.string.onboarding_welcome_body));
                if (tv != null && tv.getLayout() != null) {
                    rtl.set(tv.getLayout().getParagraphDirection(0)
                            == android.text.Layout.DIR_RIGHT_TO_LEFT);
                    return;
                }
            }
        });
        assertTrue("a Persian paragraph must flow right-to-left", rtl.get());
    }

    @Test public void rtlSwipeForwardIsToTheRight() throws Exception {
        LocaleHelper.setLanguage(ctx, "fa");
        launch(OnboardingActivity.class);
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_welcome_title);

        swipeRight();
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_banks_title);

        swipeLeft();
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_welcome_title);
    }

    @Test public void topBarPlacesBrandOnTheReadingSide() throws Exception {
        int[] faRtl = topBarCenters("fa");
        assertTrue("brand must align to the right in Persian",
                faRtl[0] > faRtl[1]);
        finishAll();
        LocaleHelper.setLanguage(ctx, "");
        int[] enLtr = topBarCenters("");
        assertTrue("brand must align to the left in English",
                enLtr[0] < enLtr[1]);
    }

    /** Center-screen X of the rendered brand text and the full-width brand view. */
    private int[] topBarCenters(String tag) throws Exception {
        LocaleHelper.setLanguage(ctx, tag);
        launch(OnboardingActivity.class);
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_welcome_title);
        AtomicBoolean found = new AtomicBoolean();
        int[] result = new int[2];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity a : ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)) {
                if (!(a instanceof OnboardingActivity)) continue;
                TextView brand = (TextView) findText(a.getWindow().getDecorView(),
                    a.getString(R.string.app_name));
                if (brand != null && brand.getLayout() != null) {
                    found.set(true);
                    android.text.Layout layout = brand.getLayout();
                    result[0] = Math.round((layout.getLineLeft(0) + layout.getLineRight(0)) / 2);
                    result[1] = brand.getWidth() / 2;
                    return;
                }
            }
        });
        assertTrue("top-bar brand not found for language '" + tag + "'", found.get());
        return result;
    }

    @Test public void replayFromAboutShowsLocalizedDoneAndReturnsToAbout() throws Exception {
        BalanceData.setOnboardingSeen(ctx, true);
        LocaleHelper.setLanguage(ctx, "fa");
        Context localized = LocaleHelper.wrap(ctx);
        launch(AboutActivity.class);
        String intro = localized.getString(R.string.about_show_intro_label);
        assertOnScreen(AboutActivity.class, intro);
        clickText(intro);

        assertOnScreen(OnboardingActivity.class, localized.getString(R.string.onboarding_welcome_title));
        clickText(localized.getString(R.string.onboarding_next));
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_banks_title);
        clickText(localized.getString(R.string.onboarding_next));
        assertOnScreenLiteral(OnboardingActivity.class, R.string.onboarding_tools_title);
        clickText("پایان");

        assertOnScreen(AboutActivity.class, intro);
        assertTrue(BalanceData.isOnboardingSeen(ctx));
    }

    // ---- helpers ----

    private void launch(Class<?> type) throws Exception {
        Intent i = new Intent(ctx, type)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        InstrumentationRegistry.getInstrumentation().startActivitySync(i);
    }

    private void launchFirstRunGuide() {
        Intent intent = new Intent(ctx, OnboardingActivity.class)
            .putExtra(OnboardingActivity.EXTRA_FIRST_RUN, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        InstrumentationRegistry.getInstrumentation().startActivitySync(intent);
    }

    private void grantReadSms() throws Exception {
        exec("pm grant " + ctx.getPackageName() + " android.permission.READ_SMS");
    }

    private void swipeLeft() throws Exception {
        swipe(0.8f, 0.2f);
    }

    private void swipeRight() throws Exception {
        swipe(0.2f, 0.8f);
    }

    /** Drives the guide's touch handling without targeting a global emulator window. */
    private void swipe(float fromFrac, float toFrac) throws Exception {
        android.app.Instrumentation inst = InstrumentationRegistry.getInstrumentation();
        AtomicReference<ScrollView> content = new AtomicReference<>();
        assertTrue("Onboarding did not lay out its visible swipe content",
            waitUntil(() -> {
                inst.runOnMainSync(() -> {
                    for (Activity a : ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(Stage.RESUMED)) {
                        if (!(a instanceof OnboardingActivity) || a.isFinishing()) continue;
                        ScrollView scroll = findVisibleScrollView(a.getWindow().getDecorView());
                        if (scroll != null && scroll.isLaidOut() && scroll.getWidth() > 0
                                && scroll.getHeight() > 0) {
                            content.set(scroll);
                            return;
                        }
                    }
                });
                return content.get() != null;
            }, 15_000));

        inst.runOnMainSync(() -> {
            ScrollView scroll = content.get();
            float from = scroll.getWidth() * fromFrac;
            float to = scroll.getWidth() * toFrac;
            float y = scroll.getHeight() / 2f;
            long start = android.os.SystemClock.uptimeMillis();
            dispatchTouch(scroll, start, start, MotionEvent.ACTION_DOWN, from, y);
            for (int step = 1; step <= 12; step++) {
                dispatchTouch(scroll, start, start + step * 16L, MotionEvent.ACTION_MOVE,
                    from + (to - from) * step / 12, y);
            }
            dispatchTouch(scroll, start, start + 13 * 16L, MotionEvent.ACTION_UP, to, y);
        });
    }

    private static void dispatchTouch(View view, long start, long time, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(start, time, action, x, y, 0);
        try {
            view.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private ScrollView findVisibleScrollView(View view) {
        if (!view.isShown()) return null;
        if (view instanceof ScrollView scroll) return scroll;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                ScrollView scroll = findVisibleScrollView(group.getChildAt(i));
                if (scroll != null) return scroll;
            }
        }
        return null;
    }

    private void exec(String cmd) throws Exception {
        android.os.ParcelFileDescriptor fd = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation().executeShellCommand(cmd);
        try (java.io.FileInputStream in = new java.io.FileInputStream(fd.getFileDescriptor())) {
            byte[] buf = new byte[4096];
            while (in.read(buf) > 0) { /* drain */ }
        }
        sleep(200);
    }

    private boolean isResumed(Class<?> type) {
        AtomicBoolean found = new AtomicBoolean();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity a : ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED))
                if (type.isInstance(a)) { found.set(true); return; }
        });
        return found.get();
    }

    private boolean finished(Class<?> type) {
        AtomicBoolean found = new AtomicBoolean();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity a : ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.DESTROYED))
                if (type.isInstance(a)) { found.set(true); return; }
        });
        return found.get();
    }

    private boolean waitUntil(java.util.function.BooleanSupplier probe, long deadlineMs) throws Exception {
        long deadline = System.currentTimeMillis() + deadlineMs;
        while (System.currentTimeMillis() < deadline) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            if (probe.getAsBoolean()) return true;
            sleep(100);
        }
        return probe.getAsBoolean();
    }

    private void assertOnScreen(Class<?> activityType, String text) throws Exception {
        assertTrue("expected '" + text + "' to be on screen (activity "
                + activityType.getSimpleName() + ")", waitUntil(() -> {
            if (!isResumed(activityType)) return false;
            AtomicBoolean found = new AtomicBoolean();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                for (Activity a : ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)) {
                    if (activityType.isInstance(a) && hasText(a.getWindow().getDecorView(), text)) {
                        found.set(true);
                        break;
                    }
                }
            });
            return found.get();
        }, 15_000));
    }

    /** Resolves a string through the live activity (whose wrapped context honours the app's
     *  language override) and asserts it is on screen. */
    private void assertOnScreenLiteral(Class<?> activityType, int res) throws Exception {
        AtomicReference<String> resolved = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity a : ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED))
                if (activityType.isInstance(a)) { resolved.set(a.getString(res)); return; }
        });
        String text = resolved.get();
        assertNotNull("activity " + activityType.getSimpleName() + " not resumed for string lookup", text);
        assertOnScreen(activityType, text);
    }

    private void clickText(String text) throws Exception {
        AtomicBoolean done = new AtomicBoolean();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity a : ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(Stage.RESUMED)) {
                View v = findText(a.getWindow().getDecorView(), text);
                while (v != null && !v.isClickable() && v.getParent() instanceof View parent) {
                    v = parent;
                }
                // CompoundButton toggles even when no OnClickListener consumes the click.
                if (v != null && v.isEnabled() && (v.performClick() || v instanceof android.widget.CompoundButton)) {
                    done.set(true);
                    return;
                }
            }
            throw new IllegalStateException("clickable text not found: " + text);
        });
        assertTrue("clickable text not found: " + text, done.get());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private boolean hasText(View root, String text) {
        return findText(root, text) != null;
    }

    private View findText(View root, String text) {
        if (root instanceof TextView) {
            TextView tv = (TextView) root;
            if (tv.getVisibility() == View.VISIBLE && text.equals(tv.getText().toString())) return root;
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View hit = findText(g.getChildAt(i), text);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    private void finishAll() throws Exception {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Stage s : new Stage[]{
                    Stage.RESUMED, Stage.PAUSED, Stage.STOPPED, Stage.CREATED, Stage.STARTED}) {
                for (Activity a : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(s)) {
                    try {
                        a.finish();
                    } catch (Exception ignored) { }
                }
            }
        });
    }

    private static void sleep(long ms) throws Exception {
        Thread.sleep(ms);
    }
}
