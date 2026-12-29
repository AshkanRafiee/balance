package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;
import android.widget.RadioButton;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;

@RunWith(AndroidJUnit4.class)
public final class InsightsUiTest {
    @Test public void periodIsExclusiveAndSurvivesRecreation() {
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            InsightsLoadingTest.awaitReport(screen);
            screen.onActivity(activity -> {
                assertPeriod(activity, 28);
                period(activity, 56).performClick();
                assertPeriod(activity, 56);
                period(activity, 84).performClick();
                assertPeriod(activity, 84);
            });
            screen.recreate();
            InsightsLoadingTest.awaitReport(screen);
            screen.onActivity(activity -> assertPeriod(activity, 84));
        }
    }

    private static RadioButton period(InsightsActivity activity, int days) {
        ArrayList<View> views = new ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(views,
            activity.getString(R.string.insights_weeks_count, days / 7), View.FIND_VIEWS_WITH_TEXT);
        for (View view : views) if (view instanceof RadioButton) return (RadioButton) view;
        throw new AssertionError("Missing period: " + days);
    }

    private static void assertPeriod(InsightsActivity activity, int selected) {
        for (int days : new int[]{28, 56, 84}) {
            RadioButton button = period(activity, days);
            assertTrue(button.isShown());
            assertEquals(days == selected, button.isChecked());
        }
    }

    @Test public void dashboardAutoHideDoesNotBlockInsights() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        boolean original = BalanceData.isAutoHide(context);
        boolean hidden = BalanceData.isHidden(context);
        var prefs = context.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        prefs.edit().putBoolean(BalanceData.KEY_HIDDEN, true).apply();
        BalanceData.setAutoHide(context, true);
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            InsightsLoadingTest.awaitReport(screen);
            screen.recreate();
            InsightsLoadingTest.awaitReport(screen);
            screen.onActivity(activity -> assertPeriod(activity, 28));
        } finally {
            BalanceData.setAutoHide(context, original);
            prefs.edit().putBoolean(BalanceData.KEY_HIDDEN, hidden).apply();
        }
    }

    @Test public void lockedSessionDoesNotStartInsights() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        org.junit.Assume.assumeFalse(LockManager.isEnabled(context));
        LockManager.enable(context, "482951", true, false);
        LockManager.lockSession();
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            screen.onActivity(activity -> {
                assertTrue(LockManager.isSessionLocked());
                assertTrue((activity.getWindow().getAttributes().flags
                    & android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0);
                ArrayList<View> views = new ArrayList<>();
                for (int label : new int[]{R.string.insights_updating_history, R.string.insights_preparing,
                        R.string.insights_month}) {
                    activity.getWindow().getDecorView().findViewsWithText(views,
                        activity.getString(label), View.FIND_VIEWS_WITH_TEXT);
                    assertTrue(views.isEmpty());
                }
            });
        } finally {
            LockManager.disable(context);
            LockManager.resetSessionForTest();
        }
    }
}
