package com.ashkanrafiee.balance;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.List;

@RunWith(AndroidJUnit4.class)
public class ScanDetailsUiTest {
    @Test public void reportScreenOffersCopyAfterReopeningWithOnlyAFailedScan() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences results = context.getSharedPreferences("scan_support_details", Context.MODE_PRIVATE);
        assertTrue(results.edit().clear().commit());
        try {
            try (ActivityScenario<ScanDiagnosticsActivity> screen =
                     ActivityScenario.launch(ScanDiagnosticsActivity.class)) {
                screen.onActivity(activity -> assertFalse(hasCopyAction(activity)));
            }

            new ScanSupportDetails.Attempt(context, ScanSupportDetails.Pass.BALANCE).finish(
                new BalanceData.ScanOutcome(BalanceData.ScanOutcome.Status.NO_ACCESS, 0));

            try (ActivityScenario<ScanDiagnosticsActivity> screen =
                     ActivityScenario.launch(ScanDiagnosticsActivity.class)) {
                screen.onActivity(activity -> assertTrue(hasCopyAction(activity)));
                screen.recreate();
                screen.onActivity(activity -> assertTrue(hasCopyAction(activity)));
            }
        } finally {
            assertTrue(results.edit().clear().commit());
        }
    }

    private static boolean hasCopyAction(ScanDiagnosticsActivity activity) {
        List<View> matches = new ArrayList<>();
        activity.findViewById(android.R.id.content).findViewsWithText(matches,
            activity.getString(R.string.scan_diag_copy_details), View.FIND_VIEWS_WITH_TEXT);
        return matches.stream().anyMatch(view -> view.isShown() && view.isClickable());
    }
}
