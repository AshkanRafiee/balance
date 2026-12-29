package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Color;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;

@RunWith(AndroidJUnit4.class)
public final class InsightsUiTest {
    @Test public void readableAmountsAndPeriodControlsInBothDirections() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String language = LocaleHelper.currentTag(context), theme = ThemeHelper.theme(context);
        try {
            for (boolean rtl : new boolean[]{false, true}) {
                LocaleHelper.setLanguage(context, rtl ? "fa" : "en");
                ThemeHelper.setTheme(context, rtl ? ThemeHelper.THEME_DARK : ThemeHelper.THEME_LIGHT);
                try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
                    InsightsLoadingTest.awaitReport(screen);
                    screen.onActivity(a -> {
                        RadioButton option = period(a, 84);
                        assertEquals(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR,
                            option.getLayoutDirection());
                        assertTrue(option.getMinHeight() >= a.dp(48));
                        LinearLayout card = a.section(new LinearLayout(a), R.string.insights_month);
                        a.highlight(card, a.getString(R.string.weekly_deposits), 1, 17);
                        a.highlight(card, a.getString(R.string.weekly_withdrawals), -1, 17);
                        a.highlight(card, a.getString(R.string.insights_even), 0, 17);
                        int[] colors = {R.color.expressive_primary, R.color.history_dep_fg,
                            R.color.history_wit_fg, R.color.fg};
                        double panel = Color.luminance(a.color(R.color.panel)) + .05;
                        for (int i = 0; i < colors.length; i++) {
                            TextView text = (TextView) card.getChildAt(i);
                            assertEquals(a.color(colors[i]), text.getCurrentTextColor());
                            double ink = Color.luminance(text.getCurrentTextColor()) + .05;
                            assertTrue(Math.max(ink, panel) / Math.min(ink, panel) >= 4.5);
                        }
                    });
                }
            }
        } finally {
            LocaleHelper.setLanguage(context, language);
            ThemeHelper.setTheme(context, theme);
        }
    }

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
