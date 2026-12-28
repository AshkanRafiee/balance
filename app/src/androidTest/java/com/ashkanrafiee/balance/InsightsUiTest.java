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
            screen.onActivity(activity -> {
                reveal(activity);
                assertTrue(((RadioButton) action(activity, R.string.insights_overview)).isChecked());
                action(activity, R.string.insights_plan).performClick();
                assertTrue(((RadioButton) action(activity, R.string.insights_plan)).isChecked());
                assertTrue(matches(activity, R.string.insights_months).isEmpty());
                action(activity, R.string.replay_details).performClick();
            });
            InsightsLoadingTest.awaitReport(screen);
            screen.onActivity(activity -> {
                assertPeriod(activity, 28);
                period(activity, 56).performClick();
                assertPeriod(activity, 56);
                period(activity, 84).performClick();
                assertPeriod(activity, 84);
                RadioButton selected = period(activity, 84);
                action(activity, R.string.insights_overview).performClick();
                assertTrue(!selected.isShown());
                action(activity, R.string.replay_details).performClick();
                assertPeriod(activity, 84);
            });
            screen.recreate();
            screen.onActivity(InsightsUiTest::reveal);
            InsightsLoadingTest.awaitReport(screen);
            screen.onActivity(activity -> assertPeriod(activity, 84));
        }
    }

    private static void reveal(InsightsActivity activity) {
        if (!matches(activity, R.string.insights_show).isEmpty()) {
            assertTrue(action(activity, R.string.insights_show).performClick());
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

    @Test public void autoHideRemovesInsightsAndResetsLocalRevealAfterRecreation() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        boolean original = BalanceData.isAutoHide(context);
        BalanceData.setAutoHide(context, true);
        try (ActivityScenario<InsightsActivity> screen = ActivityScenario.launch(InsightsActivity.class)) {
            screen.onActivity(activity -> {
                assertTrue(action(activity, R.string.insights_show).performClick());
                assertTrue(action(activity, R.string.insights_hide).performClick());
            });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            screen.onActivity(activity -> {
                assertMasked(activity);
                assertTrue(action(activity, R.string.insights_show).performClick());
            });
            screen.recreate();
            screen.onActivity(InsightsUiTest::assertMasked);
        } finally {
            BalanceData.setAutoHide(context, original);
        }
    }

    private static void assertMasked(InsightsActivity activity) {
        assertTrue(action(activity, R.string.insights_show).isShown());
        for (View tab : matches(activity, R.string.insights_plan)) assertTrue(!tab.isShown());
        assertTrue(matches(activity, R.string.insights_months).isEmpty());
        assertTrue(matches(activity, R.string.insights_weeks).isEmpty());
        assertTrue(matches(activity, R.string.insights_forecast).isEmpty());
        assertTrue(matches(activity, R.string.replay_title).isEmpty());
    }

    private static View action(InsightsActivity activity, int label) {
        ArrayList<View> views = matches(activity, label);
        assertEquals(1, views.size());
        return views.get(0);
    }

    private static ArrayList<View> matches(InsightsActivity activity, int label) {
        ArrayList<View> views = new ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(views, activity.getString(label),
            View.FIND_VIEWS_WITH_TEXT | View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        return views;
    }
}
