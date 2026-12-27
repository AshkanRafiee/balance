package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.View;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;

@RunWith(AndroidJUnit4.class)
public final class InsightsUiTest {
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
        assertTrue(matches(activity, R.string.insights_total).isEmpty());
        assertTrue(matches(activity, R.string.insights_weeks).isEmpty());
        assertTrue(matches(activity, R.string.insights_forecast).isEmpty());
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
