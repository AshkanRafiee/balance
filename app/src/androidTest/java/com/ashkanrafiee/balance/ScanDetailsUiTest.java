package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;

@RunWith(AndroidJUnit4.class)
public class ScanDetailsUiTest {
    @Test public void reportScreenOffersCopyAfterReopeningWithOnlyAFailedScan() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences results = context.getSharedPreferences("scan_support_details", Context.MODE_PRIVATE);
        assertTrue(results.edit().clear().commit());
        try {
            try (ActivityScenario<ScanDiagnosticsActivity> screen =
                     ActivityScenario.launch(ScanDiagnosticsActivity.class)) {
                screen.onActivity(activity -> assertNull(copyAction(activity)));
            }

            new ScanSupportDetails.Attempt(context, ScanSupportDetails.Pass.BALANCE).finish(
                new BalanceData.ScanOutcome(BalanceData.ScanOutcome.Status.NO_ACCESS, 0));

            try (ActivityScenario<ScanDiagnosticsActivity> screen =
                     ActivityScenario.launch(ScanDiagnosticsActivity.class)) {
                screen.onActivity(activity -> assertNotNull(copyAction(activity)));
                screen.recreate();
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                screen.onActivity(activity -> {
                    View action = copyAction(activity);
                    assertNotNull(action);
                    assertTrue(action.performClick());
                    ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
                    assertNotNull(clipboard);
                    try {
                        ClipData clip = clipboard.getPrimaryClip();
                        assertNotNull(clip);
                        assertEquals(ScanSupportDetails.report(activity), clip.getItemAt(0).getText().toString());
                    } finally {
                        clipboard.setPrimaryClip(ClipData.newPlainText("", ""));
                    }
                });
            }
        } finally {
            assertTrue(results.edit().clear().commit());
        }
    }

    private static View copyAction(ScanDiagnosticsActivity activity) {
        ArrayList<View> matches = new ArrayList<>();
        activity.findViewById(android.R.id.content).findViewsWithText(matches,
            activity.getString(R.string.scan_diag_copy_details), View.FIND_VIEWS_WITH_TEXT);
        return matches.stream().filter(view -> view.isShown() && view.isClickable()).findFirst().orElse(null);
    }
}
