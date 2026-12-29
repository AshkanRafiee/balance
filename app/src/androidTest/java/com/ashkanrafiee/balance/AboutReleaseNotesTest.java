package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.AlertDialog;
import android.content.Context;
import android.os.LocaleList;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.stream.Collectors;

@RunWith(AndroidJUnit4.class)
public class AboutReleaseNotesTest {
    @Test public void onlyUpgradesShowNotes() {
        assertEquals(0, MainActivity.upgradeFrom(0, 38000, false, false));
        assertEquals(0, MainActivity.upgradeFrom(0, 38000, true, false));
        assertEquals(0, MainActivity.upgradeFrom(38000, 38000, true, true));
        assertEquals(0, MainActivity.upgradeFrom(38000, 37000, true, true));
        assertEquals(37000, MainActivity.upgradeFrom(37000, 38000, true, true));
        assertEquals(AboutActivity.UNKNOWN_PREVIOUS, MainActivity.upgradeFrom(0, 38000, true, true));
    }

    @Test public void opensInstalledVersionNotesInBothLanguagesAndCloses() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String originalLanguage = LocaleHelper.currentTag(context);
        LocaleList originalLocales = LocaleList.getDefault();
        try {
            for (String language : new String[]{"en", "fa"}) {
                LocaleHelper.setLanguage(context, language);
                try (ActivityScenario<AboutActivity> scenario =
                        ActivityScenario.launch(AboutActivity.class)) {
                    scenario.onActivity(activity -> {
                         View hero = activity.findViewById(R.id.about_hero);
                         String hint = activity.getString(R.string.about_whats_new_hint);
                         ArrayList<View> hintViews = new ArrayList<>();
                         hero.findViewsWithText(hintViews, hint, View.FIND_VIEWS_WITH_TEXT);
                         assertEquals(1, hintViews.size());
                         assertTrue(hintViews.get(0).isShown());
                         assertTrue(hero.isFocusable());
                         assertEquals(Button.class.getName(), hero.getAccessibilityClassName());
                         assertEquals(activity.getString(R.string.app_name) + "\n"
                                 + activity.getString(R.string.tagline_offline_bank_balance) + "\n" + hint,
                             hero.getContentDescription());
                         assertTrue(hero.performClick());
                        AlertDialog dialog = activity.activeDialogForTest();
                        assertNotNull(dialog);
                        assertTrue(dialog.isShowing());
                        View decor = dialog.getWindow().getDecorView();
                        int titleId = activity.getResources().getIdentifier("alertTitle", "id", "android");
                        TextView title = decor.findViewById(titleId);
                        assertNotNull(title);
                        assertEquals(activity.getString(R.string.about_whats_new), title.getText().toString());
                        TextView message = decor.findViewById(android.R.id.message);
                        assertNotNull(message);
                        View parent = (View) message.getParent();
                        while (parent != decor && !(parent instanceof ScrollView)) {
                            parent = (View) parent.getParent();
                        }
                        assertTrue("release notes should scroll when long", parent instanceof ScrollView);
                        String expected = bundledText(activity);
                        String shown = message.getText().toString();
                        if (expected.isEmpty()) {
                            assertEquals(activity.getString(R.string.about_whats_new_unavailable), shown);
                        } else {
                            String[] releases = expected.split("\n## ");
                            assertEquals(10, releases.length);
                            int last = shown.indexOf(activity.appVersion());
                            assertTrue(last >= 0);
                            assertFalse(shown.contains("## "));
                            String normalized = shown.replace("\n\n", "\n");
                            assertTrue(normalized.contains(releases[0]));
                            int previous = versionNumber(activity.appVersion());
                            for (int i = 1; i < releases.length; i++) {
                                String[] entry = releases[i].split("\n", 2);
                                int current = versionNumber(entry[0]);
                                assertTrue(current < previous);
                                previous = current;
                                int next = shown.indexOf(entry[0], last + 1);
                                assertTrue(next > last);
                                assertTrue(normalized.contains(entry[1]));
                                last = next;
                            }
                        }
                        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
                    });
                    scenario.onActivity(activity -> assertNull(activity.activeDialogForTest()));
                    scenario.onActivity(activity -> {
                         activity.findViewById(R.id.about_hero).performClick();
                        assertNotNull(activity.activeDialogForTest());
                    });
                    scenario.recreate();
                    scenario.onActivity(activity -> assertNull(activity.activeDialogForTest()));
                }
            }
        } finally {
            LocaleHelper.setLanguage(context, originalLanguage);
            LocaleList.setDefault(originalLocales);
        }
    }

    @Test public void stopsAtAppLockAndDismissesWhenBackgrounded() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LockManager.resetSessionForTest();
        LockManager.enable(context, "1234", true, false);
        try (ActivityScenario<AboutActivity> scenario = ActivityScenario.launch(AboutActivity.class)) {
            scenario.onActivity(activity -> {
                assertTrue(LockManager.isSessionLocked());
                 activity.findViewById(R.id.about_hero).performClick();
                assertNull(activity.activeDialogForTest());
            });
            AlertDialog[] opened = new AlertDialog[1];
            scenario.onActivity(activity -> {
                LockManager.unlockSession();
                 activity.findViewById(R.id.about_hero).performClick();
                opened[0] = activity.activeDialogForTest();
                assertNotNull(opened[0]);
                assertTrue((opened[0].getWindow().getAttributes().flags
                    & WindowManager.LayoutParams.FLAG_SECURE) != 0);
            });
            scenario.moveToState(Lifecycle.State.STARTED);
            scenario.onActivity(activity -> {
                assertFalse(opened[0].isShowing());
                assertNull(activity.activeDialogForTest());
            });
        } finally {
            LockManager.disable(context);
            LockManager.resetSessionForTest();
        }
    }

    private static int versionNumber(String name) {
        String[] parts = name.split("\\.");
        assertEquals(3, parts.length);
        return Integer.parseInt(parts[0]) * 1_000_000 + Integer.parseInt(parts[1]) * 1_000
            + Integer.parseInt(parts[2]);
    }

    private static String bundledText(Context context) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                context.getResources().openRawResource(R.raw.release_notes), StandardCharsets.UTF_8))) {
            return reader.lines().map(String::trim).filter(line -> !line.isEmpty())
                .map(line -> line.startsWith("• ") || line.startsWith("- ") ? line.substring(2) : line)
                .collect(Collectors.joining("\n"));
        } catch (IOException e) {
            throw new AssertionError("Could not read the release notes from the APK", e);
        }
    }
}
