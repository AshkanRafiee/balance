package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleCallback;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.LinkedHashMap;
import java.util.Set;
import java.util.HashSet;

/** Regression tests for the native dashboard composition.
 *
 * <p>These tests intentionally inspect semantic controls instead of pixels or canvas geometry. A
 * redesign must keep the dashboard understandable to a screen reader and keyboard user while the
 * balance store, masking rules and bank/account scope continue to come from the existing domain
 * layer.
 */
@RunWith(AndroidJUnit4.class)
public final class DashboardUiTest {
    private Context context;
    private ActivityScenario<MainActivity> scenario;
    private LinkedHashMap<String, Bank> originalBalances;
    private Set<String> originalExcluded;
    private boolean originalOnboarding;
    private boolean originalShowCommitments;
    private boolean originalHidden;
    private boolean originalAutoHide;
    private String originalLanguage;
    private String originalCurrency;
    private int originalRegion;
    private int originalStaleDays;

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
        originalStaleDays = BalanceData.getStaleDays(context);
        LocaleHelper.setLanguage(context, "en");
        CurrencyHelper.setCurrency(context, CurrencyHelper.CURRENCY_RIAL);
        RegionHelper.setRegion(context, RegionHelper.REGION_INTERNATIONAL);
        BalanceData.setOnboardingSeen(context, true);
        BalanceData.setShowCommitments(context, false);
        setHidden(false);
        BalanceData.setAutoHide(context, false);
        BalanceData.setExcluded(context, new HashSet<>());
        grantSms();
        BalanceData.write(context, new LinkedHashMap<>());
    }

    @After public void tearDown() {
        if (scenario != null) scenario.close();
        BalanceData.write(context, originalBalances);
        BalanceData.setExcluded(context, originalExcluded);
        BalanceData.setOnboardingSeen(context, originalOnboarding);
        BalanceData.setShowCommitments(context, originalShowCommitments);
        setHidden(originalHidden);
        BalanceData.setAutoHide(context, originalAutoHide);
        LocaleHelper.setLanguage(context, originalLanguage);
        CurrencyHelper.setCurrency(context, originalCurrency);
        RegionHelper.setRegion(context, originalRegion);
        BalanceData.setStaleDays(context, originalStaleDays);
    }

    @Test public void emptyDashboard_exposesNativeActionsAndGuidance() {
        launch();
        scenario.onActivity(activity -> {
            assertNotNull(activity.findViewById(R.id.dashboard_screen));
            assertNotNull(activity.findViewById(R.id.dashboard_total_card));
            assertNotNull(activity.findViewById(R.id.dashboard_mask_button));
            assertNotNull(activity.findViewById(R.id.dashboard_refresh_button));
            assertNotNull(activity.findViewById(R.id.dashboard_lock_button));
            assertNotNull(activity.findViewById(R.id.dashboard_action_dock));
            View empty = activity.findViewById(R.id.dashboard_empty_state);
            View bankList = activity.findViewById(R.id.dashboard_bank_list);
            assertTrue("dashboard exposes either its empty state or its native bank list",
                empty != null || bankList != null);
            if (empty != null) {
                assertTrue("empty state is actionable", empty.isClickable());
                assertNotNull(findText(activity.getWindow().getDecorView(),
                    activity.getString(R.string.dashboard_no_accounts_title)));
            }
        });
    }

    @Test public void commitmentsCardFollowsThemeColorInLightAndDarkMode() {
        String originalTheme = ThemeHelper.theme(context);
        String originalColor = ThemeColorHelper.themeColor(context);
        BalanceData.setShowCommitments(context, true);
        try {
            ThemeHelper.setTheme(context, ThemeHelper.THEME_LIGHT);
            ThemeColorHelper.setThemeColor(context, ThemeColorHelper.COLOR_OCEAN);
            launch();
            assertCommitmentsCardColor(0xFFA8EEF2);

            ThemeColorHelper.setThemeColor(context, ThemeColorHelper.COLOR_ROSE);
            scenario.recreate();
            assertCommitmentsCardColor(0xFFFFD9E2);

            ThemeHelper.setTheme(context, ThemeHelper.THEME_DARK);
            scenario.recreate();
            assertCommitmentsCardColor(0xFF7D2947);

            ThemeColorHelper.setThemeColor(context, ThemeColorHelper.COLOR_OCEAN);
            scenario.recreate();
            assertCommitmentsCardColor(0xFF004F55);
        } finally {
            ThemeColorHelper.setThemeColor(context, originalColor);
            ThemeHelper.setTheme(context, originalTheme);
        }
    }

    private void assertCommitmentsCardColor(int expected) {
        // The dashboard attaches this card when the asynchronous balance read completes.
        await(() -> currentRoot().findViewById(R.id.dashboard_commitments_card) != null, 10_000);
        scenario.onActivity(activity -> {
            View card = activity.findViewById(R.id.dashboard_commitments_card);
            assertNotNull(card);
            GradientDrawable background = (GradientDrawable) card.getBackground();
            assertEquals(expected, background.getColor().getDefaultColor());
        });
    }

    @Test public void coldLaunchBuildsOneTotalCardByTheEndOfResume() {
        int[] builds = {0};
        int[] atFirstResume = {-1};
        ActivityLifecycleCallback observer = (activity, stage) -> {
            if (!(activity instanceof MainActivity) || atFirstResume[0] != -1) return;
            if (stage != Stage.CREATED && stage != Stage.RESUMED) return;
            MainActivity.DashboardScreen screen = activity.findViewById(R.id.dashboard_screen);
            if (stage == Stage.CREATED) {
                if (screen.findViewById(R.id.dashboard_total_card) != null) builds[0]++;
                screen.content.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                    @Override public void onChildViewAdded(View parent, View child) {
                        if (child.getId() == R.id.dashboard_total_card) builds[0]++;
                    }
                    @Override public void onChildViewRemoved(View parent, View child) {}
                });
            } else {
                atFirstResume[0] = builds[0];
                screen.content.setOnHierarchyChangeListener(null);
            }
        };
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.runOnMainSync(() -> ActivityLifecycleMonitorRegistry.getInstance()
            .addLifecycleCallback(observer));
        try {
            launch();
            scenario.onActivity(activity -> assertEquals(
                "build exactly once before asynchronous scan results arrive", 1, atFirstResume[0]));
        } finally {
            instrumentation.runOnMainSync(() -> ActivityLifecycleMonitorRegistry.getInstance()
                .removeLifecycleCallback(observer));
        }
    }

    @Test public void savedBank_isRenderedAsSemanticRowAndMaskHidesPrivateFields() {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Tejarat|1234", new Bank("Tejarat", 987_000L, System.currentTimeMillis(),
            "5000", "1234"));
        BalanceData.write(context, saved);
        launch();
        await(() -> findText(currentRoot(), "Tejarat") != null
            && findText(currentRoot(), "••••••") == null, 10_000);

        scenario.onActivity(activity -> {
            View list = activity.findViewById(R.id.dashboard_bank_list);
            assertNotNull("saved accounts use the native bank list", list);
            assertTrue("bank rows remain actionable", list instanceof ViewGroup
                && ((ViewGroup) list).getChildCount() > 0);
            assertTrue(hasTextContaining(activity.getWindow().getDecorView(), "1234"));
            activity.findViewById(R.id.dashboard_mask_button).performClick();
        });
        await(() -> findText(currentRoot(), "••••••") != null, 5_000);
        scenario.onActivity(activity -> {
            assertNotNull("masked account is still represented", findText(
                activity.getWindow().getDecorView(), "••••••"));
            assertFalse("the readable account must disappear while masked",
                hasTextContaining(activity.getWindow().getDecorView(), "1234"));
        });
    }

    @Test public void dashboardControlsHaveLocalizedDescriptionsAndLargeTargets() {
        launch();
        scenario.onActivity(activity -> {
            View mask = activity.findViewById(R.id.dashboard_mask_button);
            View refresh = activity.findViewById(R.id.dashboard_refresh_button);
            View lock = activity.findViewById(R.id.dashboard_lock_button);
            assertNotNull(mask.getContentDescription());
            assertNotNull(refresh.getContentDescription());
            assertNotNull(lock.getContentDescription());
            int min = (int) (48 * activity.getResources().getDisplayMetrics().density + .5f);
            assertTrue(mask.getMinimumWidth() >= min);
            assertTrue(refresh.getMinimumWidth() >= min);
            assertTrue(lock.getMinimumWidth() >= min);
        });
    }

    @Test public void changingCurrencyImmediatelyUpdatesVisibleAmountAndUnit() {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Tejarat", new Bank("Tejarat", 1_000L, System.currentTimeMillis(), "5000"));
        BalanceData.write(context, saved);
        CurrencyHelper.setCurrency(context, CurrencyHelper.CURRENCY_TOMAN);
        launch();
        await(() -> hasText(currentRoot(), "100") && hasText(currentRoot(),
            context.getString(R.string.unit_toman)), 10_000);
        scenario.onActivity(activity -> {
            CurrencyHelper.setCurrency(activity, CurrencyHelper.CURRENCY_RIAL);
            activity.refreshCurrencyPresentation();
        });
        await(() -> hasText(currentRoot(), "1,000") && hasText(currentRoot(),
            context.getString(R.string.unit_rial)), 5_000);
    }

    @Test public void dataMenuKeepsActionOrderAndConfirmationFlows() {
        launch();
        scenario.onActivity(activity -> {
            AlertDialog data = openDashboardDialog(activity, R.string.footer_data);
            ListView list = data.getListView();
            assertNotNull(list);
            int[] actions = {R.string.backup_action_create, R.string.backup_action_restore,
                R.string.scan_reread_action, R.string.scan_reset_title};
            assertEquals(actions.length, list.getCount());
            for (int i = 0; i < actions.length; i++) {
                assertEquals(activity.getString(actions[i]), list.getItemAtPosition(i));
            }
            assertTrue(list.performItemClick(null, 0, list.getItemIdAtPosition(0)));
            assertTrue(hasText(activeDialog(activity).getWindow().getDecorView(),
                activity.getString(R.string.backup_password_info)));

            list = openDashboardDialog(activity, R.string.footer_data).getListView();
            assertTrue(list.performItemClick(null, 3, list.getItemIdAtPosition(3)));
            AlertDialog reset = activeDialog(activity);
            assertTrue(hasText(reset.getWindow().getDecorView(),
                activity.getString(R.string.cash_dashboard_scan_reset_warning)));
            TextView notes = findText(reset.getWindow().getDecorView(),
                activity.getString(R.string.dialog_hard_refresh_notes_label));
            assertTrue(notes instanceof CheckBox);
            assertFalse(((CheckBox) notes).isChecked());
            assertEquals(activity.getString(R.string.backup_action_create),
                reset.getButton(AlertDialog.BUTTON_NEUTRAL).getText().toString());

            list = openDashboardDialog(activity, R.string.footer_data).getListView();
            assertTrue(list.performItemClick(null, 2, list.getItemIdAtPosition(2)));
            AlertDialog reread = activeDialog(activity);
            assertTrue(hasText(reread.getWindow().getDecorView(),
                activity.getString(R.string.scan_reread_message)));
            assertEquals(activity.getString(R.string.scan_reread_action),
                reread.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        });
    }

    @Test public void insightsHiddenByDefaultAndDisplayChoiceSurvivesRecreation() {
        var prefs = context.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        String key = BalanceData.KEY_SHOW_INSIGHTS;
        Boolean original = prefs.contains(key) ? BalanceData.getShowInsights(context) : null;
        prefs.edit().remove(key).apply();
        try {
            launch();
            for (boolean enabled : new boolean[]{false, true}) {
                scenario.onActivity(activity -> {
                    String title = activity.getString(R.string.insights_title);
                    assertEquals(enabled, findText(activity.findViewById(R.id.dashboard_total_card), title) != null);
                    View root = openDashboardDialog(activity, R.string.footer_display).getWindow().getDecorView();
                    CheckBox toggle = (CheckBox) findText(root, activity.getString(R.string.settings_show_insights));
                    assertEquals(enabled, toggle.isChecked());
                    toggle.performClick();
                    assertEquals(!enabled, BalanceData.getShowInsights(activity));
                    View action = findText(activity.findViewById(R.id.dashboard_total_card), title);
                    assertEquals(!enabled, action != null && action.isClickable());
                });
                scenario.recreate();
            }
        } finally {
            if (original == null) prefs.edit().remove(key).apply();
            else BalanceData.setShowInsights(context, original);
        }
    }

    @Test public void upgradeShowsOnlyMissedReleasesOnce() {
        launch();
        scenario.onActivity(activity -> activity.getPreferences(Context.MODE_PRIVATE).edit()
            .putInt(MainActivity.LAST_OPENED_VERSION, 36003).apply());
        scenario.recreate();
        await(() -> {
            boolean[] showing = {false};
            scenario.onActivity(a -> showing[0] = activeDialog(a) != null);
            return showing[0];
        }, 5_000);
        scenario.onActivity(activity -> {
            AlertDialog dialog = activeDialog(activity);
            TextView notes = dialog.findViewById(android.R.id.message);
            String text = notes.getText().toString();
            assertTrue(text.contains(ScanDiagnostics.appVersion(activity)));
            assertTrue(text.contains("1.27.0"));
            assertTrue(text.contains("1.26.4"));
            assertFalse(text.contains("1.26.3"));
            assertEquals(ScanDiagnostics.appVersionCode(activity), activity.getPreferences(Context.MODE_PRIVATE)
                .getInt(MainActivity.LAST_OPENED_VERSION, 0));
            dialog.dismiss();
        });
        scenario.recreate();
        scenario.onActivity(activity -> assertTrue(activeDialog(activity) == null));
    }

    @Test public void transfersDefaultOnAndRequireConfirmationForBothChanges() {
        var prefs = context.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        String key = BalanceData.KEY_DETECT_INTERNAL_TRANSFERS;
        Boolean original = prefs.contains(key) ? BalanceData.getDetectInternalTransfers(context) : null;
        prefs.edit().remove(key).apply();
        try {
            launch();
            scenario.onActivity(activity -> openDashboardDialog(activity, R.string.footer_display));
            for (boolean enable : new boolean[]{false, true}) {
                int message = enable ? R.string.settings_detect_transfers_warning
                    : R.string.settings_detect_transfers_disable_warning;
                int action = enable ? R.string.settings_detect_transfers_enable
                    : R.string.settings_detect_transfers_disable;
                for (int button : new int[]{AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE}) {
                    scenario.onActivity(activity -> {
                        View root = activeDialog(activity).getWindow().getDecorView();
                        CheckBox toggle = (CheckBox) findText(root, activity.getString(R.string.settings_detect_transfers));
                        assertEquals(!enable, toggle.isChecked());
                        toggle.performClick();
                        assertEquals(!enable, toggle.isChecked());
                        assertEquals(!enable, BalanceData.getDetectInternalTransfers(activity));
                        AlertDialog warning = dialogField(activity, "transferConfirmation");
                        assertTrue(hasText(warning.getWindow().getDecorView(), activity.getString(message)));
                        assertEquals(activity.getString(action),
                            warning.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
                        warning.getButton(button).performClick();
                    });
                    InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                    boolean expected = button == AlertDialog.BUTTON_POSITIVE ? enable : !enable;
                    scenario.onActivity(activity -> {
                        View root = activeDialog(activity).getWindow().getDecorView();
                        CheckBox toggle = (CheckBox) findText(root, activity.getString(R.string.settings_detect_transfers));
                        assertEquals(expected, toggle.isChecked());
                        assertEquals(expected, BalanceData.getDetectInternalTransfers(activity));
                    });
                }
            }
        } finally {
            if (original == null) prefs.edit().remove(key).apply();
            else BalanceData.setDetectInternalTransfers(context, original);
        }
    }

    @Test public void displayKeepsImmediateChoicesAndSavesCustomCurrencyOnlyOnOk() {
        launch();
        scenario.onActivity(activity -> {
            AlertDialog display = openDashboardDialog(activity, R.string.footer_display);
            View root = display.getWindow().getDecorView();
            int[] labels = {R.string.settings_theme_label, R.string.settings_color_label,
                R.string.settings_widget_theme_label, R.string.settings_language_label,
                R.string.settings_calendar_label, R.string.settings_currency_label,
                R.string.settings_stale_label};
            for (int label : labels) assertNotNull(displayPicker(activity, root, label));
            TextView commitments = findText(root, activity.getString(
                R.string.settings_commitments_card_label));
            assertTrue(commitments instanceof CheckBox);
            commitments.performClick();
            assertTrue(((CheckBox) commitments).isChecked());
            assertTrue(BalanceData.getShowCommitments(activity));
        });
        android.content.res.Configuration config = context.getResources().getConfiguration();
        if (config.screenWidthDp >= 400 && config.screenHeightDp >= 800 && config.fontScale <= 1f) {
            await(() -> {
                boolean[] fullyVisible = {false};
                scenario.onActivity(activity -> {
                    View root = activeDialog(activity).getWindow().getDecorView();
                    TextView cash = findText(root, activity.getString(R.string.cash_dashboard_display));
                    assertNotNull(cash);
                    android.graphics.Rect visible = new android.graphics.Rect();
                    fullyVisible[0] = cash.getHeight() > 0 && cash.getGlobalVisibleRect(visible)
                        && visible.height() == cash.getHeight();
                });
                return fullyVisible[0];
            }, 5_000);
        }
        scenario.onActivity(activity -> {
            View root = activeDialog(activity).getWindow().getDecorView();
            displayPicker(activity, root, R.string.settings_currency_label).setSelection(0);
        });
        await(() -> CurrencyHelper.CURRENCY_TOMAN.equals(CurrencyHelper.currency(context)), 5_000);

        setCustomCurrencyDraft();
        scenario.onActivity(activity -> activeDialog(activity)
            .getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        assertEquals(CurrencyHelper.CURRENCY_TOMAN, CurrencyHelper.currency(context));

        scenario.onActivity(activity -> openDashboardDialog(activity, R.string.footer_display));
        setCustomCurrencyDraft();
        scenario.onActivity(activity -> activeDialog(activity)
            .getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        await(() -> (CurrencyHelper.CUSTOM_PREFIX + "Credits").equals(
            CurrencyHelper.currency(context)), 5_000);
    }

    private static AlertDialog openDashboardDialog(MainActivity activity, int actionLabel) {
        View action = findDescription(activity.getWindow().getDecorView(), activity.getString(actionLabel));
        assertNotNull(action);
        assertTrue(action.performClick());
        AlertDialog dialog = activeDialog(activity);
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        return dialog;
    }

    private static Spinner displayPicker(MainActivity activity, View root, int labelResource) {
        TextView label = findText(root, activity.getString(labelResource));
        assertNotNull(label);
        return root.findViewById(label.getLabelFor());
    }

    private void setCustomCurrencyDraft() {
        scenario.onActivity(activity -> {
            View root = activeDialog(activity).getWindow().getDecorView();
            displayPicker(activity, root, R.string.settings_currency_label).setSelection(2);
        });
        await(() -> {
            boolean[] edited = {false};
            scenario.onActivity(activity -> {
                View root = activeDialog(activity).getWindow().getDecorView();
                EditText input = findEditWithHint(root, activity.getString(R.string.amount_custom_name));
                if (input != null && input.getVisibility() == View.VISIBLE) {
                    input.setText(" Credits ");
                    edited[0] = true;
                }
            });
            return edited[0];
        }, 5_000);
    }

    private static EditText findEditWithHint(View view, String hint) {
        if (view instanceof EditText && hint.equals(((EditText) view).getHint())) return (EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText input = findEditWithHint(group.getChildAt(i), hint);
                if (input != null) return input;
            }
        }
        return null;
    }

    @Test public void persianDashboardPlacesBrandOnTheReadingSide() {
        LocaleHelper.setLanguage(context, "fa");
        launch();
        await(() -> {
            final boolean[] ready = {false};
            scenario.onActivity(activity -> {
                TextView title = findText(activity.getWindow().getDecorView(),
                    activity.getString(R.string.app_name));
                TextView subtitle = findText(activity.getWindow().getDecorView(),
                    activity.getString(R.string.subtitle_offline_bank_balances));
                if (title == null || subtitle == null) return;
                View brand = (View) title.getParent();
                View header = (View) brand.getParent();
                ready[0] = laidOut(title) && laidOut(subtitle) && laidOut(brand)
                    && laidOut(header) && header.getWidth() > 0;
            });
            return ready[0];
        }, 10_000);
        scenario.onActivity(activity -> {
            TextView title = findText(activity.getWindow().getDecorView(),
                activity.getString(R.string.app_name));
            TextView subtitle = findText(activity.getWindow().getDecorView(),
                activity.getString(R.string.subtitle_offline_bank_balances));
            assertNotNull("RTL dashboard keeps its brand title", title);
            assertNotNull("RTL dashboard keeps its brand subtitle", subtitle);
            assertEquals(View.LAYOUT_DIRECTION_RTL, title.getLayoutDirection());
            assertEquals(View.LAYOUT_DIRECTION_RTL, subtitle.getLayoutDirection());
            assertEquals(View.TEXT_ALIGNMENT_VIEW_START, title.getTextAlignment());
            assertEquals(View.TEXT_ALIGNMENT_VIEW_START, subtitle.getTextAlignment());
            assertEquals(Gravity.START,
                title.getGravity() & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK);
            assertEquals(Gravity.START,
                subtitle.getGravity() & Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK);
            ViewGroup brand = (ViewGroup) title.getParent();
            ViewGroup header = (ViewGroup) brand.getParent();
            assertEquals(View.LAYOUT_DIRECTION_RTL, brand.getLayoutDirection());
            assertEquals("the title fills the brand width", brand.getWidth(), title.getWidth());
            assertEquals("the subtitle fills the brand width", brand.getWidth(), subtitle.getWidth());
            assertTrue("the brand remains on the physical right in RTL; brand=" + geometry(brand)
                    + ", header=" + geometry(header),
                brand.getLeft() + brand.getWidth() / 2 > header.getWidth() / 2);
        });
    }

    private static boolean laidOut(View view) {
        return view.isLaidOut() && !view.isLayoutRequested();
    }

    private static String geometry(View view) {
        return "[" + view.getLeft() + "," + view.getTop() + " " + view.getWidth() + "x"
            + view.getHeight() + ", laidOut=" + view.isLaidOut() + ", layoutRequested="
            + view.isLayoutRequested() + ", fontScale="
            + view.getResources().getConfiguration().fontScale + "]";
    }

    @Test public void changingCalendarImmediatelyUpdatesCommitmentMonth() {
        BalanceData.setShowCommitments(context, true);
        RegionHelper.setRegion(context, RegionHelper.REGION_INTERNATIONAL);
        launch();
        String gregorian = "Commitments (" + monthLabel(false) + ")";
        await(() -> findText(currentRoot(), gregorian) != null, 10_000);

        scenario.onActivity(activity -> {
            RegionHelper.setRegion(activity, RegionHelper.REGION_IRAN);
            activity.refreshRegionPresentation();
        });
        String persianCalendar = "Commitments (" + monthLabel(true) + ")";
        await(() -> findText(currentRoot(), persianCalendar) != null, 10_000);
    }

    @Test public void lockedLaunchDefersCommitmentTotalsUntilPinUnlock() {
        org.junit.Assume.assumeFalse(LockManager.isEnabled(context));
        BalanceData.setShowCommitments(context, true);
        LockManager.resetSessionForTest();
        LockManager.enable(context, "1234", true, false);
        try (ActivityScenario<MainActivity> lockedScenario = ActivityScenario.launch(MainActivity.class)) {
            scenario = lockedScenario;
            await(() -> currentRoot().findViewById(R.id.dashboard_commitments_card) != null,
                20_000);
            scenario.onActivity(activity -> {
                View root = activity.getWindow().getDecorView();
                assertTrue(LockManager.isSessionLocked());
                View confirm = findDescription(root, activity.getString(R.string.lock_key_confirm));
                assertNotNull(confirm);
                assertTrue(confirm.isShown());
                View overlay = confirm;
                while (!(overlay instanceof LockOverlay)) overlay = (View) overlay.getParent();
                assertNotNull(findText(activity.findViewById(R.id.dashboard_commitments_card),
                    activity.getString(R.string.commitments_loading)));
                for (String digit : new String[]{"1", "2", "3", "4"})
                    findText(overlay, digit).performClick();
                confirm.performClick();
            });
            Context strings = LocaleHelper.wrap(context);
            await(() -> {
                View card = currentRoot().findViewById(R.id.dashboard_commitments_card);
                return !LockManager.isSessionLocked() && card != null
                    && (hasText(card, strings.getString(R.string.commitments_card_empty))
                        || hasText(card, strings.getString(R.string.commitments_remaining_payable)));
            }, 20_000);
        } finally {
            scenario = null;
            LockManager.disable(context);
            LockManager.resetSessionForTest();
        }
    }

    @Test public void totalCardKeepsHistoryWithoutExplanationOrStaleSummary() {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Tejarat|1234", new Bank("Tejarat", 987_000L,
            System.currentTimeMillis() - 8L * 86400000L, "TejaratBank", "1234"));
        BalanceData.setStaleDays(context, 3);
        BalanceData.write(context, saved);
        launch();
        await(() -> hasTextContaining(currentRoot(), "1234"), 10_000);
        scenario.onActivity(activity -> {
            ViewGroup total = activity.findViewById(R.id.dashboard_total_card);
            assertEquals("label, amount, check status, history and optional insights", BalanceData.getShowInsights(activity) ? 5 : 4,
                total.getChildCount());
            assertNotNull(findText(total, activity.getString(R.string.dashboard_open_history)));
            assertTrue(findText(total, activity.getString(R.string.figure_title)) == null);
            String age = activity.getResources().getQuantityString(R.plurals.stale_days, 8, 8);
            assertNotNull("individual account freshness warnings remain", findText(
                activity.findViewById(R.id.dashboard_bank_list), age));
        });
    }

    @Test public void accountExplanationRemainsAvailableAndRespectsDashboardMask() {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Tejarat|1234", new Bank("Tejarat", 987_000L,
            System.currentTimeMillis(), "TejaratBank", "1234"));
        BalanceData.write(context, saved);
        launch();
        await(() -> hasTextContaining(currentRoot(), "1234"), 10_000);
        scenario.onActivity(activity -> {
            activity.findViewById(R.id.dashboard_mask_button).performClick();
        });
        scenario.onActivity(activity -> {
            openAccountExplanation(activity);
            android.app.AlertDialog current = activeDialog(activity);
            assertTrue("mask must prevent opening financial details", current == null || !current.isShowing());
            activity.findViewById(R.id.dashboard_mask_button).performClick();
        });
        scenario.onActivity(activity -> {
            openAccountExplanation(activity);
            assertNotNull(activeDialog(activity));
            assertTrue(activeDialog(activity).isShowing());
        });
    }

    @Test public void autoHide_dismissesExplanationWhenBackgrounded() {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Tejarat", new Bank("Tejarat", 987_000L,
            System.currentTimeMillis(), "TejaratBank"));
        BalanceData.write(context, saved);
        BalanceData.setAutoHide(context, true);
        launch();
        await(() -> findText(currentRoot(), "Tejarat") != null, 10_000);
        android.app.AlertDialog[] explanation = {null};
        scenario.onActivity(activity -> {
            // Automatic masking may already have applied during a first permission transition.
            if (hasText(activity.getWindow().getDecorView(), "••••••"))
                activity.findViewById(R.id.dashboard_mask_button).performClick();
            openAccountExplanation(activity);
            explanation[0] = activeDialog(activity);
            assertNotNull(explanation[0]);
        });
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
        assertFalse("financial dialog must close even without app lock", explanation[0].isShowing());
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
        scenario.onActivity(activity -> assertTrue(hasText(activity.getWindow().getDecorView(),
            "••••••")));
    }

    @Test public void includingZaminAccountReevaluatesTheNewerUnassignedBalance() {
        String account = "200-809-0123456-1";
        String key = "Zamin|" + account;
        long now = System.currentTimeMillis();
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put(key, new Bank("Zamin", 548_461L, now - 1000, "IZBANK", account));
        saved.put("Zamin", new Bank("Zamin", 367_511L, now, "IZBANK", null));
        assertTrue(BalanceData.write(context, saved));
        BalanceData.setExcluded(context, java.util.Collections.singleton(key));
        launch();
        await(() -> hasTextContaining(currentRoot(), "548,461"), 10_000);
        scenario.onActivity(activity -> {
            View menu = findDescription(activity.getWindow().getDecorView(), activity.getString(
                R.string.dashboard_bank_actions, BankRules.displayName(activity, "Zamin")));
            assertNotNull(menu);
            menu.performClick();
            android.app.AlertDialog dialog = activeDialog(activity);
            assertNotNull(dialog);
            assertEquals(activity.getString(R.string.action_include),
                dialog.getListView().getAdapter().getItem(0));
            dialog.getListView().performItemClick(null, 0, 0);
        });
        await(() -> hasTextContaining(currentRoot(), "367,511"), 10_000);
        assertEquals(367_511L, BalanceWidgetProvider.widgetBalances(context).get("Zamin").amount);
    }

    private static void openAccountExplanation(MainActivity activity) {
        View menu = findDescription(activity.getWindow().getDecorView(), activity.getString(
            R.string.dashboard_bank_actions, BankRules.displayName(activity, "Tejarat")));
        assertNotNull(menu);
        menu.performClick();
        android.app.AlertDialog dialog = activeDialog(activity);
        assertNotNull(dialog);
        assertEquals(activity.getString(R.string.figure_title),
            dialog.getListView().getAdapter().getItem(2));
        dialog.getListView().performItemClick(null, 2, 2);
    }

    private static View findDescription(View view, String description) {
        if (description.contentEquals(view.getContentDescription() == null
                ? "" : view.getContentDescription())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findDescription(group.getChildAt(i), description);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static android.app.AlertDialog activeDialog(MainActivity activity) {
        return dialogField(activity, "activeDialog");
    }

    private static AlertDialog dialogField(MainActivity activity, String name) {
        try {
            java.lang.reflect.Field field = MainActivity.class.getDeclaredField(name);
            field.setAccessible(true);
            return (android.app.AlertDialog) field.get(activity);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private String monthLabel(boolean iran) {
        int[] civil = Commitment.civilDay(System.currentTimeMillis(),
            iran ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN);
        return CalDate.monthName(civil[1], iran, false) + " " + civil[0];
    }

    private void launch() {
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    private void grantSms() {
        try {
            InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .grantRuntimePermission(context.getPackageName(), Manifest.permission.READ_SMS);
        } catch (Exception ignored) {
            // A platform image may grant or restrict SMS outside the normal runtime-permission path.
        }
    }

    private void setHidden(boolean hidden) {
        context.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(BalanceData.KEY_HIDDEN, hidden).commit();
    }

    private View currentRoot() {
        final View[] root = {null};
        if (scenario != null) scenario.onActivity(a -> root[0] = a.getWindow().getDecorView());
        return root[0];
    }

    private static void await(Check check, long timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            if (check.ok()) return;
            try { Thread.sleep(40); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        assertTrue("dashboard did not settle", check.ok());
    }

    private interface Check { boolean ok(); }

    private static TextView findText(View view, String value) {
        if (view instanceof TextView && value.equals(((TextView) view).getText().toString()))
            return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), value);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean hasText(View view, String value) {
        return findText(view, value) != null;
    }

    private static boolean hasTextContaining(View view, String value) {
        if (view instanceof TextView && ((TextView) view).getText().toString().contains(value))
            return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                if (hasTextContaining(group.getChildAt(i), value)) return true;
        }
        return false;
    }
}
