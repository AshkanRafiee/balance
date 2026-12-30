package com.ashkanrafiee.balance;

import com.ashkanrafiee.balance.ScanFailure.Operation;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Telephony;
import android.provider.Settings;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Path;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.OverScroller;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import java.math.BigInteger;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class MainActivity extends Activity {
    private static volatile java.util.concurrent.CountDownLatch refreshGateStarted;
    private static volatile java.util.concurrent.CountDownLatch refreshGateRelease;
    private static final ExecutorService CASH_WORKER = Executors.newSingleThreadExecutor(task ->
        new Thread(task, "cash-dashboard"));

    static void setRefreshGateForTest(java.util.concurrent.CountDownLatch started,
            java.util.concurrent.CountDownLatch release) {
        refreshGateStarted = started;
        refreshGateRelease = release;
    }
    private static final int SMS_REQUEST = 10;
    private static final int ONBOARDING_REQUEST = 12;
    private static final int REPEAT_ALERT_REQUEST = 13;
    private static final String REPEAT_ALERT_OFFERED = "repeat_alert_offered";
    private static final String STATE_ONBOARDING_PENDING = "onboarding_pending";
    private static final String STATE_SMS_REQUESTED = "sms_requested";
    private static final String KEY_SMS_PERMISSION_HANDLED = "sms_permission_handled";
    private static final int REQ_CREATE_BACKUP = 20;
    private static final int REQ_PICK_RESTORE = 21;
    /** How long a copied balance stays in the system clipboard before it is cleared (see
     *  {@code BalanceView.copyBalance}). */
    private static final long CLIP_CLEAR_MS = 15_000L;
    /** Shortest acceptable backup password: the backup is an off-device ciphertext that brute force
     *  can grind at, so a very short code would nullify the 600k-iteration KDF. */
    private static final int MIN_BACKUP_PASSWORD_LENGTH = 8;
    private BalanceView view;
    /** Native dashboard composition. BalanceView remains as a compatibility façade for the mature
     * scan, store, widget and test contracts, but it is no longer the production renderer. */
    private DashboardScreen dashboard;
    private boolean smsRequested;
    private boolean onboardingPending;
    static final String LAST_OPENED_VERSION = "last_opened_version";
    private int upgradeFrom;
    private boolean mainResumed;
    private boolean batchingInitialDashboard;
    private boolean historyWarmPending;
    private String pendingBackupPassword;
    private LockOverlay lockOverlay;
    private Runnable pendingLockAction;
    /** The last non-progress dialog shown, so it can be dismissed when the app leaves the
     *  foreground. A dialog is its own window and would otherwise float - still interactive -
     *  above the lock on return. */
    private android.app.AlertDialog activeDialog;
    private android.app.AlertDialog transferConfirmation;
    /** True while a lock enable/change/disable or fingerprint toggle is running in the background,
     *  so re-tapping the lock button or options can not open a second flow over the first. */
    private boolean lockChangeBusy = false;
    private boolean cashBusy;
    private CashTransactionEditor cashEditor;
    private volatile int cashUiEpoch;
    private ContentObserver smsObserver;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(ThemeHelper.wrap(base)));
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        upgradeFrom = pendingUpgrade();
        if (state != null) {
            onboardingPending = state.getBoolean(STATE_ONBOARDING_PENDING);
            smsRequested = state.getBoolean(STATE_SMS_REQUESTED);
        }
        ThemeColorHelper.apply(this);
        LargeScreenOrientation.apply(this);
        BalanceData.migrateExpandAllToDebugMenu(this);
        if (android.os.Build.VERSION.SDK_INT >= 30)
            getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(resColor(R.color.status_bar));
        getWindow().setNavigationBarColor(resColor(R.color.nav_bar));
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(resColor(R.color.bg)));
        view = new BalanceView();
        view.setVisibility(View.INVISIBLE);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout host = new FrameLayout(this);
        setContentView(host);
        host.addView(view, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            view.insetsTop = insets.getSystemWindowInsetTop();
            view.insetsBottom = insets.getSystemWindowInsetBottom();
            view.invalidate();
            return insets;
        });
        dashboard = new DashboardScreen(this);
        host.addView(dashboard, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        lockOverlay = new LockOverlay(this);
        lockOverlay.setUnlockListener(() -> {
            Runnable action = pendingLockAction;
            pendingLockAction = null;
            updateSecureFlag();
            if (action != null) action.run();
            showStartupDialog();
            view.ensureCommitmentSummary();
            warmHistoryWhenIdle();
        });
        lockOverlay.setCancelListener(() -> {
            pendingLockAction = null;
            lockOverlay.hide();
        });
        host.addView(lockOverlay, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        lockOverlay.setVisibility(View.GONE);
        updateSecureFlag();
        startOnboardingIfFirstRun();
    }

    private int pendingUpgrade() {
        var prefs = getPreferences(MODE_PRIVATE);
        try {
            var info = getPackageManager().getPackageInfo(getPackageName(), 0);
            int previous = prefs.getInt(LAST_OPENED_VERSION, 0);
            int from = upgradeFrom(previous, info.versionCode, info.lastUpdateTime > info.firstInstallTime,
                BalanceData.isOnboardingSeen(this));
            if (previous == 0 && from == 0) prefs.edit().putInt(LAST_OPENED_VERSION, info.versionCode).apply();
            return from;
        } catch (PackageManager.NameNotFoundException ignored) {
            // Leave the marker untouched when the installed version is unavailable.
        }
        return 0;
    }

    static int upgradeFrom(int previous, int current, boolean updated, boolean onboarded) {
        if (previous > 0) return previous < current ? previous : 0;
        // Versions before 1.28 did not record their version. Never interrupt first-run setup.
        return updated && onboarded ? AboutActivity.UNKNOWN_PREVIOUS : 0;
    }

    private void showStartupDialog() {
        if (!hasWindowFocus() || activeDialog != null || !isResumedAndUnlocked()) return;
        if (upgradeFrom == 0) {
            offerRepeatAlerts(false);
            return;
        }
        int version = ScanDiagnostics.appVersionCode(this);
        var prefs = getPreferences(MODE_PRIVATE);
        if (version <= 0 || prefs.getInt(LAST_OPENED_VERSION, 0) >= version) return;
        var dialog = AboutActivity.releaseNotesDialog(this, upgradeFrom);
        if (upgradeFrom == AboutActivity.UNKNOWN_PREVIOUS) {
            dialog.setButton(android.app.AlertDialog.BUTTON_NEUTRAL, getString(R.string.about_earlier_releases),
                (d, which) -> {
                    if (activeDialog == d && isResumedAndUnlocked())
                        showDialog(AboutActivity.releaseNotesDialog(this, 0));
                });
        }
        showDialog(dialog);
        upgradeFrom = 0;
        prefs.edit().putInt(LAST_OPENED_VERSION, version).apply();
    }

    private void offerRepeatAlerts(boolean userInitiated) {
        var prefs = getPreferences(MODE_PRIVATE);
        if (!RepeatAlertSettings.enabled(this) || !isResumedAndUnlocked()) return;
        if (!userInitiated && (prefs.getBoolean(REPEAT_ALERT_OFFERED, false)
                || checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED)) return;
        // Remember even pre-granted access: revoking it later must not trigger another prompt.
        prefs.edit().putBoolean(REPEAT_ALERT_OFFERED, true).apply();
        String[] missing = RepeatAlertSettings.missingPermissions(this);
        if (missing.length == 0) return;
        if (userInitiated) {
            // Display already explains both permissions. Keep unsaved currency edits visible.
            requestPermissions(missing, REPEAT_ALERT_REQUEST);
            return;
        }
        showDialog(new android.app.AlertDialog.Builder(this)
            .setTitle(R.string.repeat_alerts_label)
            .setMessage(R.string.repeat_alerts_access)
            .setPositiveButton(R.string.lock_continue, (d, w) -> {
                if (activeDialog == d && isResumedAndUnlocked() && RepeatAlertSettings.enabled(this))
                    requestPermissions(missing, REPEAT_ALERT_REQUEST);
            })
            .setNegativeButton(R.string.repeat_alerts_off, (d, w) -> {
                if (activeDialog == d && isResumedAndUnlocked()) RepeatAlertSettings.setEnabled(this, false);
            })
            .create());
    }

    /** On a fresh install, let the guide handle SMS permission before the dashboard refreshes. */
    private void startOnboardingIfFirstRun() {
        if (!onboardingPending && !BalanceData.isOnboardingSeen(this)) {
            onboardingPending = true;
            startActivityForResult(new Intent(this, OnboardingActivity.class)
                .putExtra(OnboardingActivity.EXTRA_FIRST_RUN, true), ONBOARDING_REQUEST);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putBoolean(STATE_ONBOARDING_PENDING, onboardingPending);
        outState.putBoolean(STATE_SMS_REQUESTED, smsRequested);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onStart() {
        super.onStart();
        LockManager.registerActivityStart(this);
        showLockOverlay();
        updateSecureFlag();
    }

    @Override
    protected void onPause() {
        mainResumed = false;
        cashUiEpoch++;
        if (cashEditor != null) cashEditor.dismiss();
        unregisterSmsObserver();
        if (view != null && BalanceData.isAutoHide(this)) {
            // Explanations have their own window: masking only the dashboard leaves their
            // already-rendered financial details visible when the user returns.
            dismissDialogs();
            view.hidden = true;
            view.invalidate();
            if (dashboard != null) dashboard.render();
        }
        if (view != null) view.stopMonthRefresh();
        if (LockManager.isEnabled(this)) {
            // A dialog is a separate window and would otherwise stay on top of the lock, still
            // clickable, when the app is re-opened; drop whatever is up as we leave the foreground.
            dismissDialogs();
            // Arm the lock now so it engages even on ROMs that delay or skip onStop. The arm is
            // cancelled by the next screen's start, so navigating between our own screens (or
            // returning quickly) never locks; a genuine end-of-foreground does.
            LockManager.scheduleLock(this);
            if (LockManager.isSessionLocked()) {
                lockOverlay.showLock();
                lockOverlay.setAutoFingerprintEnabled(false);
            }
        }
        updateSecureFlag();
        super.onPause();
    }

    @Override
    protected void onStop() {
        // The last screen leaving the foreground locks the session; flip the overlay to the
        // entrance then, so the exit frame and the next resume show the lock rather than the data.
        if (LockManager.isEnabled(this) && LockManager.registerActivityStop()) {
            lockOverlay.showLock();
            lockOverlay.setAutoFingerprintEnabled(false);
        } else {
            lockOverlay.hide();
        }
        updateSecureFlag();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        // Drop a tracked dialog so a finishing activity does not leave one floating on the task.
        dismissDialogs();
        // Drop pending canvas callbacks so a finishing activity is not held (or an auto-field refired)
        // after destruction; the copy-clear in particular would otherwise linger a minute on a finished
        // screen while still holding the clipboard target.
        if (view != null) {
            view.handler.removeCallbacks(view.clearClipRunnable);
            view.handler.removeCallbacks(view.refreshTicker);
            view.stopMonthRefresh();
            if (view.clearClipRunnable != null) view.clearClipRunnable.run();
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        LockManager.cancelPendingLock();
        if (onboardingPending) return;
        mainResumed = true;
        // Observe before accepting the prepared scan, so an incoming SMS can queue a follow-up.
        registerSmsObserver();
        // Re-arm commitment reminders from the stored series: edits, a restored backup or a
        // newly granted notification permission all land here before the next due.
        scheduleReminders();
        if (view != null) {
            // Build the first dashboard with its mask and refresh state already applied.
            batchingInitialDashboard = dashboard != null && dashboard.renderedContent == null;
            try {
                view.enforceAutoHide();
                view.invalidateCommitmentSummary();
                historyWarmPending = true;
                reloadCashBalance();
                view.refresh(false, false, true, false, true);
                view.scheduleMonthRefresh();
            } finally {
                batchingInitialDashboard = false;
                if (dashboard != null) dashboard.render();
            }
        }
        // Keep the fallback for existing installations. After a decision, the dashboard's
        // permission button and banner let the user request access explicitly.
        if (!smsRequested && BalanceData.isOnboardingSeen(this) && !getSharedPreferences(
                BalanceData.PREFS_PREF, MODE_PRIVATE).getBoolean(KEY_SMS_PERMISSION_HANDLED, false)) {
            smsRequested = true;
            if (checkSelfPermission(Manifest.permission.READ_SMS)
                    != PackageManager.PERMISSION_GRANTED) requestSms();
        }
        // The delayed lock may have engaged while we were paused on a ROM that skipped onStop;
        // reflect it now that we are back in the foreground.
        if (LockManager.isEnabled(this) && LockManager.isSessionLocked()
                && lockOverlay != null && !lockOverlay.isShowing()) {
            pendingLockAction = null;
            lockOverlay.showLock();
        }
        showStartupDialog();
    }

    private String commitmentMagnitude(BigInteger amount) {
        return CommitmentsActivity.displayMagnitude(this, LocaleHelper.isPersian(this),
            amount.abs());
    }

    private void scheduleReminders() {
        CommitmentReminders.scheduleAll(getApplicationContext());
    }

    /** A speculative history read shares the balance scan's store monitor. Give the visible
     *  dashboard and any queued refresh first use of it, including after a calendar change. */
    private void warmHistoryWhenIdle() {
        if (!historyWarmPending || !mainResumed || isFinishing() || isDestroyed()
                || view == null || view.refreshing
                || (LockManager.isSessionLocked() && LockManager.isEnabled(this))) return;
        historyWarmPending = false;
        HistoryWarmup.warm(this);
    }

    /**
     * Forces a full redraw when the window regains focus. Without this, a frame
     * drawn around an Activity recreation can leave the bottom strip (below the
     * footer) showing the dark window background until something triggers a
     * redraw (e.g. tapping the eye). Repainting here clears that stale frame.
     */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && view != null) view.invalidate();
        if (hasFocus) showStartupDialog();
    }

    private void requestSms() {
        if (android.os.Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.READ_SMS}, SMS_REQUEST);
        else view.refresh();
    }

    private void rememberSmsDecision() {
        smsRequested = true;
        getSharedPreferences(BalanceData.PREFS_PREF, MODE_PRIVATE).edit()
            .putBoolean(KEY_SMS_PERMISSION_HANDLED, true).apply();
    }

    /** Opens this app's settings page so the user can re-grant SMS permission after a permanent
     *  denial, which the runtime permission dialog can no longer revoke. */
    private void openSmsSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
            startActivity(i);
        } catch (Exception e) {
            requestSms();
        }
    }

    @Override
    public void onRequestPermissionsResult(int r, String[] p, int[] g) {
        super.onRequestPermissionsResult(r, p, g);
        if (r == REPEAT_ALERT_REQUEST && RepeatAlertSettings.needsAccess(this))
            toast(R.string.repeat_alerts_blocked);
        if (r == SMS_REQUEST) {
            if (g.length > 0) rememberSmsDecision();
            boolean granted = g.length > 0
                && g[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted && shouldShowRequestPermissionRationale(Manifest.permission.READ_SMS)) {
                // A casual first denial: explain briefly and offer to re-ask right here, instead of
                // silently doing nothing or burying the fix in the system settings.
                showDialog(new android.app.AlertDialog.Builder(this)
                    .setTitle(getString(R.string.permission_rationale_title))
                    .setMessage(getString(R.string.permission_rationale_message))
                    .setPositiveButton(getString(R.string.permission_ask_again), (d, w) -> requestSms())
                    .setNegativeButton(android.R.string.cancel, null)
                    .create());
            } else if (!granted) {
                // A permanent denial (check "don't ask again") can no longer be lifted by re-requesting;
                // point the user at the app's settings screen instead of silently ignoring the result.
                showDialog(new android.app.AlertDialog.Builder(this)
                    .setTitle(getString(R.string.permission_title))
                    .setMessage(getString(R.string.permission_settings_message))
                    .setPositiveButton(getString(R.string.permission_open_settings), (d, w) -> openSmsSettings())
                    .setNegativeButton(android.R.string.cancel, null)
                    .create());
            }
            // A permission result is an automatic update, not a manual refresh. If the dialog
            // paused us, the upcoming resume owns the reload instead of launching it twice.
            if (mainResumed) {
                view.refreshSilent();
                registerSmsObserver();
            }
        }
    }

    private void registerSmsObserver() {
        if (smsObserver != null) return;
        if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return;
        smsObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
            @Override public void onChange(boolean selfChange) { onChange(selfChange, null); }
            @Override public void onChange(boolean selfChange, Uri uri) {
                if (mainResumed && view != null) view.refreshSilent();
            }
        };
        getContentResolver().registerContentObserver(
            // SmsProvider notifies the collection URI for newly inserted messages; observing only
            // the Inbox child URI misses provider writes on some Android releases.
            Telephony.Sms.CONTENT_URI, true, smsObserver);
    }

    private void unregisterSmsObserver() {
        if (smsObserver != null) {
            getContentResolver().unregisterContentObserver(smsObserver);
            smsObserver = null;
        }
    }

    /** Display selections apply immediately; only a typed custom currency name needs OK. */
    private void displayDialog() {
        LinearLayout box = ExpressiveUi.column(this);
        box.setPaddingRelative(dp(16), dp(4), dp(16), dp(8));

        String[] themeLabels = {
            getString(R.string.theme_system), getString(R.string.theme_dark), getString(R.string.theme_light)
        };
        String[] widgetThemeLabels = {
            getString(R.string.theme_follow_app), getString(R.string.theme_system),
            getString(R.string.theme_dark), getString(R.string.theme_light)
        };
        String[] langTags = LocaleHelper.SUPPORTED;
        String[] langLabels = new String[langTags.length];
        for (int i = 0; i < langTags.length; i++)
            langLabels[i] = langTags[i].isEmpty()
                ? getString(R.string.language_system_default) : LocaleHelper.displayName(langTags[i]);
        String[] calendarLabels = {getString(R.string.calendar_persian), getString(R.string.calendar_gregorian)};
        String[] currencyLabels = {
            getString(R.string.currency_toman), getString(R.string.currency_rial),
            getString(R.string.currency_custom)
        };

        Spinner themeSpin = new Spinner(this);
        ArrayAdapter<String> themeAdapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, themeLabels);
        themeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        themeSpin.setAdapter(themeAdapter);
        String storedTheme = ThemeHelper.theme(this);
        for (int i = 0; i < ThemeHelper.CHOICES.length; i++)
            if (ThemeHelper.CHOICES[i].equals(storedTheme)) { themeSpin.setSelection(i); break; }
        themeSpin.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                String chosen = ThemeHelper.CHOICES[Math.min(pos, ThemeHelper.CHOICES.length - 1)];
                if (!chosen.equals(ThemeHelper.theme(MainActivity.this))) {
                    ThemeHelper.setTheme(MainActivity.this, chosen);
                    // The widget picks the theme up when it is rebuilt, so a placed widget would
                    // otherwise keep the old palette until its next ten-minute refresh.
                    BalanceWidgetProvider.push(MainActivity.this);
                    recreate();
                }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }

        });

        String[] colorChoices = ThemeColorHelper.CHOICES;
        String[] colorLabels = {
            getString(R.string.theme_color_ocean), getString(R.string.theme_color_violet),
            getString(R.string.theme_color_rose), getString(R.string.theme_color_forest),
            getString(R.string.theme_color_sunset), getString(R.string.theme_color_indigo),
            getString(R.string.theme_color_coral), getString(R.string.theme_color_berry)
        };
        Spinner colorSpin = new Spinner(this);
        ArrayAdapter<String> colorAdapter = new ArrayAdapter<String>(this,
                android.R.layout.simple_spinner_item, colorLabels) {
            private View paletteRow(int position, boolean dropDown) {
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int horizontal = dp(dropDown ? 10 : 4);
                row.setPadding(horizontal, dp(4), horizontal, dp(4));
                row.setMinimumHeight(dp(48));

                TextView swatch = new TextView(MainActivity.this);
                swatch.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                swatch.setBackground(ExpressiveUi.outline(MainActivity.this,
                    ThemeColorHelper.swatch(MainActivity.this, colorChoices[position]), 50,
                    resColor(R.color.outline)));
                row.addView(swatch, new LinearLayout.LayoutParams(dp(28), dp(28)));

                TextView label = ExpressiveUi.label(MainActivity.this, colorLabels[position], 14,
                    resColor(R.color.fg));
                label.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0, -2, 1);
                labelLp.setMarginStart(dp(10));
                row.addView(label, labelLp);
                return row;
            }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                return paletteRow(position, false);
            }

            @Override public View getDropDownView(int position, View convertView, ViewGroup parent) {
                return paletteRow(position, true);
            }
        };
        colorAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        colorSpin.setAdapter(colorAdapter);
        String storedColor = ThemeColorHelper.themeColor(this);
        for (int i = 0; i < colorChoices.length; i++)
            if (colorChoices[i].equals(storedColor)) { colorSpin.setSelection(i); break; }
        colorSpin.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                String chosen = colorChoices[Math.min(pos, colorChoices.length - 1)];
                if (!chosen.equals(ThemeColorHelper.themeColor(MainActivity.this))) {
                    ThemeColorHelper.setThemeColor(MainActivity.this, chosen);
                    // The widget receives literal color values, so rebuild it immediately just like
                    // the app's own screens rather than waiting for its periodic refresh.
                    BalanceWidgetProvider.push(MainActivity.this);
                    recreate();
                }
            }

            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });

        // The widget's own theme, for the times the app and the home screen want to disagree — a dark
        // app with a light widget on a light wallpaper. It changes nothing inside the app, so unlike
        // the theme above it does not recreate the screen, it just repaints the widget.
        Spinner widgetThemeSpin = new Spinner(this);
        ArrayAdapter<String> widgetThemeAdapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, widgetThemeLabels);
        widgetThemeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        widgetThemeSpin.setAdapter(widgetThemeAdapter);
        String storedWidgetTheme = ThemeHelper.widgetTheme(this);
        for (int i = 0; i < ThemeHelper.WIDGET_CHOICES.length; i++)
            if (ThemeHelper.WIDGET_CHOICES[i].equals(storedWidgetTheme)) {
                widgetThemeSpin.setSelection(i); break;
            }
        widgetThemeSpin.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                String chosen = ThemeHelper.WIDGET_CHOICES[
                    Math.min(pos, ThemeHelper.WIDGET_CHOICES.length - 1)];
                if (!chosen.equals(ThemeHelper.widgetTheme(MainActivity.this))) {
                    ThemeHelper.setWidgetTheme(MainActivity.this, chosen);
                    BalanceWidgetProvider.push(MainActivity.this);
                }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }

        });
        Spinner langSpin = new Spinner(this);
        ArrayAdapter<String> langAdapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, langLabels);
        langAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        langSpin.setAdapter(langAdapter);
        String current = LocaleHelper.currentTag(this);
        for (int i = 0; i < langTags.length; i++)
            if (langTags[i].equals(current)) { langSpin.setSelection(i); break; }
        langSpin.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                String tag = langTags[Math.min(pos, langTags.length - 1)];
                if (!tag.equals(LocaleHelper.currentTag(MainActivity.this))) {
                    LocaleHelper.setLanguage(MainActivity.this, tag);
                    recreate();
                }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }

        });
        Spinner calendarSpin = new Spinner(this);
        ArrayAdapter<String> calendarAdapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, calendarLabels);
        calendarAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        calendarSpin.setAdapter(calendarAdapter);
        calendarSpin.setSelection(RegionHelper.region(this) == RegionHelper.REGION_INTERNATIONAL ? 1 : 0);
        calendarSpin.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                int chosen = pos == 1 ? RegionHelper.REGION_INTERNATIONAL : RegionHelper.REGION_IRAN;
                if (chosen != RegionHelper.region(MainActivity.this)) {
                    RegionHelper.setRegion(MainActivity.this, chosen);
                    scheduleReminders();
                    refreshRegionPresentation();
                }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }

        });
        String storedCurrency = CurrencyHelper.currency(this);
        final EditText customInput = new EditText(this);
        customInput.setSingleLine(true);
        customInput.setHint(R.string.amount_custom_name);
        TextView customHelp = ExpressiveUi.label(this, getString(R.string.amount_custom_explanation),
            13, resColor(R.color.expressive_on_surface_variant));
        customInput.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        if (storedCurrency.startsWith(CurrencyHelper.CUSTOM_PREFIX))
            customInput.setText(storedCurrency.substring(CurrencyHelper.CUSTOM_PREFIX.length()));
        Spinner currencySpin = new Spinner(this);
        ArrayAdapter<String> currencyAdapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, currencyLabels);
        currencyAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        currencySpin.setAdapter(currencyAdapter);
        int curIdx = CurrencyHelper.fixedIndex(storedCurrency);
        currencySpin.setSelection(curIdx);
        customInput.setVisibility(curIdx == 2 ? View.VISIBLE : View.GONE);
        customHelp.setVisibility(curIdx == 2 ? View.VISIBLE : View.GONE);
        currencySpin.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                customInput.setVisibility(pos == 2 ? View.VISIBLE : View.GONE);
                customHelp.setVisibility(pos == 2 ? View.VISIBLE : View.GONE);
                if (pos != 2) {
                    String chosen = CurrencyHelper.fixedCurrency(pos);
                    if (!chosen.equals(CurrencyHelper.currency(MainActivity.this))) {
                        CurrencyHelper.setCurrency(MainActivity.this, chosen);
                        refreshCurrencyPresentation();
                    }
                }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }

        });
        Spinner staleSpin = new Spinner(this);
        final int[] staleChoices = {0, 3, 7, 14, 30};
        String[] staleLabels = new String[staleChoices.length];
        for (int i = 0; i < staleChoices.length; i++)
            staleLabels[i] = staleChoices[i] == 0
                ? getString(R.string.stale_option_off)
                : getResources().getQuantityString(R.plurals.stale_days, staleChoices[i], staleChoices[i]);
        ArrayAdapter<String> staleAdapter = new ArrayAdapter<>(this,
            android.R.layout.simple_spinner_item, staleLabels);
        staleAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        staleSpin.setAdapter(staleAdapter);
        int storedStale = BalanceData.getStaleDays(MainActivity.this);
        for (int i = 0; i < staleChoices.length; i++)
            if (staleChoices[i] == storedStale) { staleSpin.setSelection(i); break; }
        staleSpin.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                int chosen = staleChoices[Math.min(pos, staleChoices.length - 1)];
                if (chosen != BalanceData.getStaleDays(MainActivity.this)) {
                    BalanceData.setStaleDays(MainActivity.this, chosen);
                    view.invalidate();
                    if (dashboard != null) dashboard.render();
                    BalanceWidgetProvider.push(MainActivity.this);
                }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p) { }
        });

        LinearLayout appearance = displaySection(box, R.string.display_section_appearance, 0);
        addDisplayPicker(appearance, R.string.settings_theme_label, themeSpin);
        addDisplayPicker(appearance, R.string.settings_color_label, colorSpin);
        addDisplayPicker(appearance, R.string.settings_widget_theme_label, widgetThemeSpin);

        LinearLayout formats = displaySection(box, R.string.display_section_formats, 12);
        addDisplayPicker(formats, R.string.settings_language_label, langSpin);
        addDisplayPicker(formats, R.string.settings_calendar_label, calendarSpin);
        addDisplayPicker(formats, R.string.settings_currency_label, currencySpin);
        customInput.setMinHeight(dp(ExpressiveUi.MIN_TOUCH_DP));
        formats.addView(customInput, ExpressiveUi.widthMatch(this, 4, 0));
        formats.addView(customHelp, ExpressiveUi.widthMatch(this, 4, 0));

        LinearLayout dashboardSettings = displaySection(box, R.string.display_section_dashboard, 12);
        addDisplayPicker(dashboardSettings, R.string.settings_stale_label, staleSpin);

        CheckBox showCommitments = new CheckBox(this);
        showCommitments.setText(getString(R.string.settings_commitments_card_label));
        showCommitments.setMinHeight(dp(ExpressiveUi.MIN_TOUCH_DP));
        showCommitments.setChecked(BalanceData.getShowCommitments(MainActivity.this));
        showCommitments.setOnCheckedChangeListener((b, on) -> {
            BalanceData.setShowCommitments(MainActivity.this, on);
            if (view != null) view.updateSmsBanner();
            if (view != null) view.invalidate();
            if (dashboard != null && mainResumed) dashboard.render();
        });
        dashboardSettings.addView(showCommitments, ExpressiveUi.widthMatch(this, 4, 0));

        CheckBox showCash = new CheckBox(this);
        showCash.setText(R.string.cash_dashboard_display);
        showCash.setMinHeight(dp(ExpressiveUi.MIN_TOUCH_DP));
        showCash.setEnabled(false);
        dashboardSettings.addView(showCash, ExpressiveUi.widthMatch(this, 0, 0));

        CheckBox showInsights = new CheckBox(this);
        showInsights.setText(R.string.settings_show_insights);
        showInsights.setMinHeight(dp(ExpressiveUi.MIN_TOUCH_DP));
        showInsights.setChecked(BalanceData.getShowInsights(this));
        showInsights.setOnCheckedChangeListener((button, on) -> {
            BalanceData.setShowInsights(this, on);
            if (dashboard != null && mainResumed) dashboard.render();
        });
        dashboardSettings.addView(showInsights, ExpressiveUi.widthMatch(this, 0, 0));

        LinearLayout historySettings = displaySection(box, R.string.history_title, 12);
        CheckBox detectTransfers = new CheckBox(this);
        detectTransfers.setText(R.string.settings_detect_transfers);
        detectTransfers.setMinHeight(dp(ExpressiveUi.MIN_TOUCH_DP));
        detectTransfers.setChecked(BalanceData.getDetectInternalTransfers(this));
        detectTransfers.setOnClickListener(v -> confirmTransferDetection(detectTransfers));
        historySettings.addView(detectTransfers, ExpressiveUi.widthMatch(this, 0, 0));

        CheckBox repeatAlerts = RepeatAlertSettings.toggle(this);
        historySettings.addView(repeatAlerts, ExpressiveUi.widthMatch(this, 0, 0));
        if (RepeatAlertSettings.needsAccess(this)) {
            TextView explanation = new TextView(this);
            explanation.setText(R.string.repeat_alerts_access);
            historySettings.addView(explanation);
            android.widget.Button access = new android.widget.Button(this);
            access.setText(R.string.permission_open_settings);
            access.setEnabled(repeatAlerts.isChecked());
            repeatAlerts.setOnClickListener(v -> {
                access.setEnabled(repeatAlerts.isChecked());
                if (repeatAlerts.isChecked()) offerRepeatAlerts(true);
            });
            access.setOnClickListener(v -> {
                if (!isResumedAndUnlocked()) return;
                if (RepeatAlertSettings.missingPermissions(this).length == 0) {
                    Intent settings = new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())
                        .putExtra(Settings.EXTRA_CHANNEL_ID, RepeatDebitNotification.CHANNEL_ID);
                    if (getSystemService(android.app.NotificationManager.class)
                            .getNotificationChannel(RepeatDebitNotification.CHANNEL_ID) != null
                            && settings.resolveActivity(getPackageManager()) != null) {
                        startActivity(settings);
                        return;
                    }
                }
                openSmsSettings();
            });
            historySettings.addView(access);
        }

        ScrollView displayScroll = new ScrollView(this);
        displayScroll.setFillViewport(true);
        displayScroll.addView(box, new ScrollView.LayoutParams(-1, -2));
        android.app.AlertDialog display = showDialog(new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.footer_display))
            .setView(displayScroll)
            .setPositiveButton(android.R.string.ok, (d, w) -> {
                if (currencySpin.getSelectedItemPosition() == 2) {
                    String typed = customInput.getText().toString().trim();
                    if (!typed.isEmpty()) {
                        String chosen = CurrencyHelper.CUSTOM_PREFIX + typed;
                        if (!chosen.equals(CurrencyHelper.currency(this))) {
                            CurrencyHelper.setCurrency(this, chosen);
                            refreshCurrencyPresentation();
                        }
                    }
                }
            })
            .setNegativeButton(getString(R.string.lock_cancel), null)
            .create());
        prepareCashToggle(display, showCash);
    }

    // Keep Display open so pending custom currency edits survive cancellation.
    private void confirmTransferDetection(CheckBox check) {
        boolean enable = check.isChecked();
        check.setChecked(!enable);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
            .setTitle(R.string.settings_detect_transfers)
            .setMessage(enable ? R.string.settings_detect_transfers_warning
                : R.string.settings_detect_transfers_disable_warning)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(enable ? R.string.settings_detect_transfers_enable
                : R.string.settings_detect_transfers_disable, (d, w) -> {
                if (transferConfirmation != d || !check.isAttachedToWindow()) return;
                BalanceData.setDetectInternalTransfers(this, enable);
                check.setChecked(enable);
            }).create();
        transferConfirmation = dialog;
        dialog.setOnDismissListener(d -> {
            if (transferConfirmation == d) transferConfirmation = null;
        });
        if (LockManager.isEnabled(this))
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private LinearLayout displaySection(LinearLayout parent, int title, int topMargin) {
        TextView heading = ExpressiveUi.heading(this, getString(title), 15);
        heading.setPaddingRelative(dp(4), 0, dp(4), 0);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        parent.addView(heading, ExpressiveUi.widthMatch(this, topMargin, 6));
        LinearLayout card = outlinedDialogCard();
        card.setPaddingRelative(dp(12), dp(6), dp(12), dp(6));
        parent.addView(card, ExpressiveUi.widthMatch(this, 0, 0));
        return card;
    }

    private LinearLayout outlinedDialogCard() {
        LinearLayout card = ExpressiveUi.column(this);
        card.setBackground(ExpressiveUi.outline(this, resColor(R.color.expressive_surface_container),
            ExpressiveUi.RADIUS_CONTROL, resColor(R.color.section_outline)));
        int padding = dp(12);
        card.setPaddingRelative(padding, padding, padding, padding);
        return card;
    }

    private void addDisplayPicker(LinearLayout section, int labelResource, Spinner picker) {
        picker.setId(View.generateViewId());
        picker.setMinimumHeight(dp(ExpressiveUi.MIN_TOUCH_DP));
        TextView label = ExpressiveUi.label(this, getString(labelResource), 14,
            resColor(R.color.expressive_on_surface_variant));
        label.setLabelFor(picker.getId());
        android.content.res.Configuration config = getResources().getConfiguration();
        boolean inline = config.screenWidthDp >= 360 && config.fontScale < 1.25f;
        LinearLayout row = ExpressiveUi.column(this);
        if (inline) {
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 2));
            LinearLayout.LayoutParams pickerParams = new LinearLayout.LayoutParams(0, -2, 3);
            pickerParams.setMarginStart(dp(8));
            row.addView(picker, pickerParams);
        } else {
            row.addView(label, ExpressiveUi.widthMatch(this, 0, 0));
            row.addView(picker, ExpressiveUi.widthMatch(this, 0, 0));
        }
        section.addView(row, ExpressiveUi.widthMatch(this, section.getChildCount() == 0 ? 0 : 4, 0));
    }

    private boolean isResumedAndUnlocked() {
        return mainResumed && !isFinishing() && !isDestroyed()
            && !lockOverlay.isShowing()
            && (!LockManager.isEnabled(this) || !LockManager.isSessionLocked());
    }

    private void reloadCashBalance() {
        Context app = getApplicationContext();
        CASH_WORKER.execute(() -> {
            try {
                Bank cash = CashStore.visibleBalance(app);
                runOnUiThread(() -> applyCashBalance(cash, false));
            } catch (RuntimeException e) {
                android.util.Log.w("Balance", "cash balance unavailable");
                runOnUiThread(() -> applyCashBalance(null, true));
            }
        });
    }

    private void applyCashBalance(Bank cash, boolean unavailable) {
        if (isFinishing() || isDestroyed()) return;
        view.cash = cash;
        view.cashUnavailable = unavailable;
        view.recalcTotal();
        view.invalidate();
        dashboard.render();
    }

    private void prepareCashToggle(android.app.AlertDialog display, CheckBox check) {
        Context app = getApplicationContext();
        CASH_WORKER.execute(() -> {
            try {
                boolean enabled = CashStore.isEnabled(app);
                runOnUiThread(() -> {
                    if (activeDialog != display) return;
                    check.setChecked(enabled);
                    check.setEnabled(true);
                });
            } catch (RuntimeException e) {
                runOnUiThread(() -> {
                    if (activeDialog == display && isResumedAndUnlocked())
                        toast(R.string.cash_dashboard_load_failed);
                });
            }
        });
        check.setOnClickListener(v -> {
            boolean target = check.isChecked();
            check.setChecked(!target);
            if (cashBusy || !isResumedAndUnlocked()) return;
            cashBusy = true;
            check.setEnabled(false);
            CASH_WORKER.execute(() -> {
                try {
                    boolean hasData = CashStore.read(app).hasData();
                    runOnUiThread(() -> {
                        cashBusy = false;
                        if (activeDialog != display) return;
                        if (!isResumedAndUnlocked()) {
                            check.setEnabled(true);
                            return;
                        }
                        if (hasData) {
                            confirmCashVisibility(target);
                        } else {
                            changeCash(() -> CashStore.setEnabled(app, target), success -> {
                                if (activeDialog != display) return;
                                if (success) check.setChecked(target);
                                check.setEnabled(true);
                            });
                        }
                    });
                } catch (RuntimeException e) {
                    runOnUiThread(() -> {
                        cashBusy = false;
                        if (activeDialog != display) return;
                        check.setEnabled(true);
                        if (isResumedAndUnlocked()) toast(R.string.cash_dashboard_load_failed);
                    });
                }
            });
        });
    }

    private void confirmCashVisibility(boolean enable) {
        Context app = getApplicationContext();
        Runnable write = () -> CashStore.setEnabled(app, enable);
        showDialog(new android.app.AlertDialog.Builder(this)
            .setTitle(enable ? R.string.cash_dashboard_enable_title : R.string.cash_dashboard_disable_title)
            .setMessage(enable ? R.string.cash_dashboard_enable_message
                : R.string.cash_dashboard_disable_message)
            .setPositiveButton(enable ? R.string.cash_dashboard_enable : R.string.cash_dashboard_disable,
                (d, w) -> changeCash(write, null))
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(enable ? R.string.cash_dashboard_show_review
                : R.string.cash_dashboard_review_cash, (d, w) -> {
                    if (enable) {
                        changeCash(write, success -> {
                            if (success) openCashRelatedHistory(false);
                        });
                    } else {
                        openCashRelatedHistory(true);
                    }
                })
            .create());
    }

    private void openCashRelatedHistory(boolean cashOnly) {
        if (!isResumedAndUnlocked()) return;
        Intent history = new Intent(this, HistoryActivity.class);
        if (cashOnly) {
            // The all-accounts warmup cannot satisfy a Cash-only request and shares its store lock.
            HistoryWarmup.cancelWarm();
            history.putExtra(HistoryActivity.EXTRA_BANK, CashStore.KEY);
        }
        startActivity(history);
    }

    private void addCashTransaction() {
        if (cashBusy || view.cash == null || !isResumedAndUnlocked()) return;
        HistoryWarmup.cancelWarm();
        if (cashEditor == null) {
            cashEditor = new CashTransactionEditor(this, () -> {
                if (isResumedAndUnlocked()) reloadCashBalance();
            }, () -> {}, () -> view.hidden);
        }
        cashEditor.showNew();
    }

    android.app.AlertDialog cashEditorDialogForTest() {
        if (cashEditor == null) return null;
        List<android.app.AlertDialog> dialogs = cashEditor.shownDialogsForTest();
        for (int i = dialogs.size() - 1; i >= 0; i--) {
            if (dialogs.get(i).isShowing()) return dialogs.get(i);
        }
        return null;
    }

    private void adjustCashBalanceDialog() {
        if (cashBusy || view.cash == null || !isResumedAndUnlocked()) return;
        LinearLayout body = ExpressiveUi.column(this);
        body.setPadding(dp(24), dp(12), dp(24), 0);
        body.addView(ExpressiveUi.label(this, getString(R.string.cash_dashboard_adjust_message),
            14, resColor(R.color.fg)), ExpressiveUi.widthMatch(this, 0, 8));
        EditText amount = new EditText(this);
        amount.setSingleLine(true);
        // Keep the numeric keyboard without rewriting pasted or localized digits before validation.
        amount.setKeyListener(android.text.method.TextKeyListener.getInstance());
        boolean toman = CurrencyHelper.CURRENCY_TOMAN.equals(CurrencyHelper.currency(this));
        amount.setRawInputType(InputType.TYPE_CLASS_NUMBER
            | (toman ? InputType.TYPE_NUMBER_FLAG_DECIMAL : 0));
        amount.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        amount.setHint(getString(R.string.cash_dashboard_adjust_amount, CurrencyHelper.label(this)));
        if (!view.hidden && view.cash.date > 0) {
            amount.setText(CashStore.formatAmountForInput(this, view.cash.amount));
            amount.setSelectAllOnFocus(true);
        }
        amount.setSaveEnabled(false);
        if (android.os.Build.VERSION.SDK_INT >= 26)
            amount.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        body.addView(amount, new LinearLayout.LayoutParams(-1, -2));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
            .setTitle(R.string.cash_dashboard_adjust)
            .setView(scroll)
            .setPositiveButton(R.string.cash_dashboard_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.cash_dashboard_history, (d, w) -> openCashRelatedHistory(true))
            .create();
        if (LockManager.isEnabled(this))
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        showDialog(dialog);
        View save = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE);
        save.setOnClickListener(v -> {
            if (cashBusy || !isResumedAndUnlocked()) return;
            Long parsed = CashStore.parseAmount(this, amount.getText().toString());
            if (parsed == null) {
                amount.setError(getString(R.string.cash_dashboard_amount_error));
                return;
            }
            Context app = getApplicationContext();
            amount.setEnabled(false);
            save.setEnabled(false);
            changeCash(() -> CashStore.setBalance(app, parsed), success -> {
                if (activeDialog != dialog) return;
                if (success) {
                    dialog.dismiss();
                } else {
                    amount.setEnabled(true);
                    save.setEnabled(true);
                }
            });
        });
    }

    private void changeCash(Runnable write, Consumer<Boolean> onComplete) {
        if (cashBusy || !isResumedAndUnlocked()) return;
        cashBusy = true;
        int epoch = cashUiEpoch;
        Context app = getApplicationContext();
        CASH_WORKER.execute(() -> {
            boolean saved = false;
            boolean cancelled = false;
            try {
                synchronized (BalanceData.class) {
                    cancelled = epoch != cashUiEpoch
                        || (LockManager.isEnabled(app) && LockManager.isSessionLocked());
                    if (!cancelled) {
                        write.run();
                        saved = true;
                        Bank cash = CashStore.visibleBalance(app);
                        runOnUiThread(() -> applyCashBalance(cash, false));
                    }
                }
            } catch (RuntimeException e) {
                android.util.Log.w("Balance", "cash update unavailable");
                if (saved) runOnUiThread(() -> applyCashBalance(null, true));
            }
            boolean success = saved;
            boolean showFailure = !success && !cancelled;
            runOnUiThread(() -> {
                cashBusy = false;
                if (isFinishing() || isDestroyed()) return;
                if (showFailure && isResumedAndUnlocked()) toast(R.string.cash_dashboard_save_failed);
                if (onComplete != null) onComplete.accept(success);
            });
            if (saved) BalanceWidgetProvider.push(app);
        });
    }

    void hardRefreshDialog() {
        // One custom body: the notes-deletion checkbox is the destructive option. The description and
        // the checkbox share the same indented column, and both lines get the identical symmetric
        // padding on the right and left, so the whole block sits centred under its title — exactly
        // like the checkbox, the text runs in one shared column indented from both sides. The
        // checkbox keeps its warning amber tint and its notes label with the description's subtitle
        // colour above it.
        TextView message = new TextView(this);
        message.setTextSize(14);
        message.setTextColor(resColor(R.color.subtitle));
        message.setText(getString(R.string.cash_dashboard_scan_reset_warning));
        LinearLayout.LayoutParams messageLp = new LinearLayout.LayoutParams(-1, -2);
        messageLp.bottomMargin = dp(12);
        message.setLayoutParams(messageLp);

        final android.widget.CheckBox deleteNotes = new android.widget.CheckBox(this);
        deleteNotes.setText(getString(R.string.dialog_hard_refresh_notes_label));
        deleteNotes.setTextColor(resColor(R.color.warn));
        LinearLayout notesRow = new LinearLayout(this);
        notesRow.setOrientation(LinearLayout.HORIZONTAL);
        notesRow.addView(deleteNotes);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        // A tiny gap below the title plus an equal margin on BOTH sides, so the description and its
        // checkbox run as one block in a single indented column, centred under the title instead of
        // running flush against the dialog's right and left edges.
        body.setPadding(dp(18), dp(8), dp(18), 0);
        body.addView(message);
        body.addView(notesRow);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);

        showDialog(new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.scan_reset_title))
            .setView(scroll)
            .setNegativeButton(getString(R.string.dialog_hard_refresh_cancel), null)
            .setNeutralButton(getString(R.string.backup_action_create),
                (d, w) -> askPassword(true, null))
            .setPositiveButton(getString(R.string.dialog_hard_refresh_confirm),
                (d, w) -> confirmHardRefresh(deleteNotes.isChecked()))
            .create());
    }

    /** The last gate before the irreversible reset runs: the first dialog already explained the
     *  consequences and offered the opt-in notes deletion, so this one only restates what is about
     *  to be destroyed and that it cannot be undone — a single accidental tap can still be stopped.
     *  Confirming here runs the real reset ({@code alsoNotes} deleting the notes it carries). */
    private void confirmHardRefresh(final boolean alsoNotes) {
        String message = getString(R.string.cash_dashboard_scan_reset_final_warning);
        if (alsoNotes) message += "\n\n" + getString(R.string.dialog_hard_refresh_confirm2_notes);
        TextView body = new TextView(this);
        body.setTextSize(14);
        body.setTextColor(resColor(R.color.subtitle));
        body.setText(message);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(18), dp(8), dp(18), 0);
        wrap.addView(body);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap);

        showDialog(new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_hard_refresh_confirm2_title))
            .setView(scroll)
            .setNegativeButton(getString(R.string.dialog_hard_refresh_cancel), null)
            .setPositiveButton(getString(R.string.dialog_hard_refresh_confirm),
                (d, w) -> view.refresh(true, alsoNotes))
            .create());
    }

    // ====================================================================
    // App lock
    // ====================================================================

    /** While the lock is enabled the window is flagged SECURE, so recents thumbnails, live
     *  snapshots and screenshots never show a frame of the data — even when the session is
     *  temporarily unlocked. The flag is dropped the moment the lock is disabled. */
    private void updateSecureFlag() {
        if (LockManager.isEnabled(this)) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    }

    /** Shows {@code dlg} and remembers it, so {@link #dismissDialogs()} can drop whatever is on
     *  screen the moment the app leaves the foreground. Any dialog it replaces is dismissed, so a
     *  chained dialog can never leave an orphan floating above the lock. */
    private android.app.AlertDialog showDialog(android.app.AlertDialog dlg) {
        dismissTransferConfirmation();
        if (activeDialog != null && activeDialog.isShowing()) {
            activeDialog.dismiss();
        }
        activeDialog = dlg;
        dlg.setOnDismissListener(d -> {
            if (activeDialog == d) activeDialog = null;
        });
        if (LockManager.isEnabled(this))
            dlg.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dlg.show();
        return dlg;
    }

    private void dismissTransferConfirmation() {
        if (transferConfirmation == null) return;
        transferConfirmation.dismiss();
        transferConfirmation = null;
    }

    /** Dismisses the tracked dialog and any progress dialog. Safe to call when nothing is up. */
    private void dismissDialogs() {
        dismissTransferConfirmation();
        if (cashEditor != null) cashEditor.dismiss();
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
        dismissProgress();
    }

    /** Tapping the lock button engages the lock right away; a first tap on a fresh install opens the
     *  enable dialog instead (long-press always ends up in the lock settings). */
    void onLockTap() {
        if (lockChangeBusy || lockOverlay.isShowing()) return;
        if (!LockManager.isEnabled(this)) {
            enableLockFlow();
            return;
        }
        LockManager.lockSession();
        updateSecureFlag();
        showLockOverlay();
    }

    /** Long-pressing the eye toggles auto-mask: when on, every app start and every return from the
     *  background re-hides the balances so prying eyes never catch them off-screen. */
    void setAutoHideToggle() {
        if (view == null) return;
        boolean on = !BalanceData.isAutoHide(this);
        BalanceData.setAutoHide(this, on);
        view.autoHide = on;
        view.enforceAutoHide();
        view.invalidate();
        toast(on ? R.string.toast_auto_hide_on : R.string.toast_auto_hide_off);
    }

    /** Shows the lock entrance whenever the session is locked; hides it otherwise. */
    void showLockOverlay() {
        if (LockManager.isEnabled(this) && LockManager.isSessionLocked()) {
            pendingLockAction = null;
            if (lockOverlay != null) lockOverlay.showLock();
        } else if (lockOverlay != null) {
            lockOverlay.hide();
        }
    }

    private void enableLockFlow() {
        if (lockChangeBusy || lockOverlay.isShowing()) return;
        showDialog(new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.lock_enable_title))
            .setMessage(getString(R.string.lock_enable_message))
            .setNegativeButton(getString(R.string.lock_cancel), null)
            .setPositiveButton(getString(R.string.lock_continue), (d, w) -> setupCodeDialog(false))
            .create());
    }

    /** Long-pressing the lock button asks for the current code first (verify mode), then opens the
     *  settings; on a fresh install it simply jumps to the enable flow. */
    void lockSettingsFlow() {
        if (lockChangeBusy || lockOverlay.isShowing()) return;
        if (!LockManager.isEnabled(this)) {
            enableLockFlow();
            return;
        }
        pendingLockAction = () -> lockSettingsDialog();
        lockOverlay.showVerify();
    }

    private void lockSettingsDialog() {
        String[] options = {
            getString(R.string.lock_settings_change),
            getString(LockManager.isFingerprintEnabled(this)
                ? R.string.lock_settings_fp_on : R.string.lock_settings_fp_off),
            getString(R.string.lock_settings_disable)
        };
        showDialog(new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.lock_settings_title))
            .setItems(options, (d, which) -> {
                if (which == 0) setupCodeDialog(true);
                else if (which == 1) toggleFingerprint();
                else confirmDisableLock();
            })
            .setNegativeButton(getString(R.string.lock_cancel), null)
            .create());
    }

    private void toggleFingerprint() {
        if (lockChangeBusy) return;
        if (LockManager.isFingerprintEnabled(this)) {
            LockManager.setFingerprintEnabled(this, false);
            toast(R.string.lock_fp_off_toast);
            BalanceWidgetProvider.push(this);
            return;
        }
        if (!LockManager.fingerprintCapable(this)) {
            Toast.makeText(this, getString(R.string.lock_fp_no_enroll), Toast.LENGTH_LONG).show();
            return;
        }
        lockChangeBusy = true;
        new Thread(() -> {
            boolean ok = LockManager.setFingerprintEnabled(this, true);
            final boolean result = ok;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                lockChangeBusy = false;
                toast(result ? R.string.lock_fp_on_toast : R.string.lock_fingerprint_unavailable);
            });
        }).start();
    }

    private void confirmDisableLock() {
        if (lockChangeBusy) return;
        showDialog(new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.lock_disable_title))
            .setMessage(getString(R.string.lock_disable_message))
            .setNegativeButton(getString(R.string.lock_cancel), null)
            .setPositiveButton(getString(R.string.lock_disable_action), (d, w) -> {
                lockChangeBusy = true;
                showProgress(getString(R.string.lock_progress_saving));
                new Thread(() -> {
                    LockManager.disable(this);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        dismissProgress();
                        lockChangeBusy = false;
                        updateSecureFlag();
                        showLockOverlay();
                        toast(R.string.lock_toast_disabled);
                        BalanceWidgetProvider.push(this);
                    });
                }).start();
            })
            .create());
    }

    /** The shared PIN/password entry form used by the enable (fresh) and the change-code flows. The
     *  hash derivation is deliberately slow, so it runs off the UI thread before the dialog closes. */
    private void setupCodeDialog(final boolean changing) {
        if (lockChangeBusy || lockOverlay.isShowing()) return;
        final boolean[] pin = {LockManager.isPinMode(this)};
        final EditText code = new EditText(this);
        final EditText confirm = new EditText(this);
        android.widget.CheckBox fpCheck = null;

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(24), dp(8), dp(24), 0);

        final TextView pinOpt = segOption(getString(R.string.lock_pin_label));
        final TextView passOpt = segOption(getString(R.string.lock_password_label));
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.addView(pinOpt, new LinearLayout.LayoutParams(0, -2, 1));
        seg.addView(passOpt, new LinearLayout.LayoutParams(0, -2, 1));
        wrap.addView(seg);

        final Runnable styleSeg = () -> {
            styleSeg(pinOpt, pin[0]);
            styleSeg(passOpt, !pin[0]);
            boolean isPin = pin[0];
            // Both fields are masked identically in both modes, so the code can never be read off
            // the screen while it is typed.
            code.setInputType(isPin
                ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            code.setTransformationMethod(new android.text.method.PasswordTransformationMethod());
            confirm.setInputType(isPin
                ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            confirm.setTransformationMethod(new android.text.method.PasswordTransformationMethod());
            // Both fields follow the locale direction (right-aligned hints in Persian, left in
            // English).  The layout direction is pinned from the configuration rather than taken
            // from TEXT_DIRECTION_LOCALE, which would read the process-wide default locale — stale
            // for the whole process the moment the user returns to "follow the system" — and which
            // in any case does not keep Gravity.START aligned after setInputType(). Text direction
            // then inherits that pinned direction, and explicit gravity resolves immediately.
            boolean rtl = getResources().getConfiguration().getLayoutDirection()
                == View.LAYOUT_DIRECTION_RTL;
            int hGrav = rtl ? Gravity.RIGHT : Gravity.LEFT;
            code.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
            code.setGravity(hGrav | Gravity.CENTER_VERTICAL);
            confirm.setLayoutDirection(rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
            confirm.setGravity(hGrav | Gravity.CENTER_VERTICAL);
            code.setHint(getString(isPin ? R.string.lock_pin_hint : R.string.lock_password_hint));
        };
        pinOpt.setOnClickListener(v -> { pin[0] = true; styleSeg.run(); });
        passOpt.setOnClickListener(v -> { pin[0] = false; styleSeg.run(); });

        applyLockInput(code);
        applyLockInput(confirm);
        confirm.setHint(getString(R.string.lock_confirm_hint));
        LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(-1, -2);
        codeLp.topMargin = dp(12);
        wrap.addView(code, codeLp);
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(-1, -2);
        inputLp.topMargin = dp(10);
        confirm.setLayoutParams(inputLp);
        wrap.addView(confirm);

        if (!changing && LockManager.fingerprintCapable(this)) {
            fpCheck = new android.widget.CheckBox(this);
            fpCheck.setChecked(true);
            fpCheck.setText(getString(R.string.lock_fingerprint_option));
            fpCheck.setTextSize(14);
            fpCheck.setTextColor(resColor(R.color.fg));
            LinearLayout.LayoutParams fpLp = new LinearLayout.LayoutParams(-1, -2);
            fpLp.topMargin = dp(14);
            wrap.addView(fpCheck, fpLp);
        } else if (!changing) {
            TextView note = new TextView(this);
            note.setText(getString(R.string.lock_fingerprint_unavailable));
            note.setTextSize(12);
            note.setTextColor(resColor(R.color.negative));
            LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(-1, -2);
            noteLp.topMargin = dp(14);
            wrap.addView(note, noteLp);
        }

        styleSeg.run();
        final android.widget.CheckBox fp = fpCheck;
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setTitle(getString(changing ? R.string.lock_change_title : R.string.lock_setup_title))
            .setView(wrap)
            .setNegativeButton(getString(R.string.lock_cancel), null)
            .setPositiveButton(getString(changing
                ? R.string.lock_save_action : R.string.lock_enable_action), null)
            .create();
        dlg.setOnShowListener(d -> dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(v -> {
                final boolean isPin = pin[0];
                String a = code.getText().toString().trim();
                String b = confirm.getText().toString().trim();
                if (a.isEmpty() || b.isEmpty()) {
                    toast(R.string.lock_validate_empty);
                    return;
                }
                if (!LockManager.validCode(a, isPin)) {
                    toast(isPin ? R.string.lock_validate_pin_length
                        : R.string.lock_validate_password_length);
                    return;
                }
                if (!a.equals(b)) {
                    toast(R.string.lock_validate_mismatch);
                    return;
                }
                final boolean wantFp = fp != null && fp.isChecked();
                final String value = a;
                dlg.dismiss();
                lockChangeBusy = true;
                showProgress(getString(R.string.lock_progress_saving));
                new Thread(() -> {
                    try {
                        if (changing) LockManager.changeCode(this, value, isPin);
                        else LockManager.enable(this, value, isPin, wantFp);
                        // Publish the locked widget before touching the Activity UI. The activity
                        // may be destroyed while PBKDF2 runs, but an existing widget must not keep
                        // an unlocked RemoteViews snapshot until the next periodic update.
                        BalanceWidgetProvider.updateAll(getApplicationContext());
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            dismissProgress();
                            lockChangeBusy = false;
                            updateSecureFlag();
                            toast(changing ? R.string.lock_toast_code_changed : R.string.lock_toast_enabled);
                        });
                    } catch (Exception e) {
                        android.util.Log.w("BalanceLock", "setup failed", e);
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            dismissProgress();
                            lockChangeBusy = false;
                            toast(R.string.lock_error_generic);
                        });
                    }
                }).start();
            }));
        showDialog(dlg);
    }

    private TextView segOption(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(15);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(16), dp(10), dp(16), dp(10));
        return t;
    }

    private void styleSeg(TextView t, boolean selected) {
        t.setBackground(rounded(selected ? resColor(R.color.accent) : resColor(R.color.panel), 12));
        t.setTextColor(selected ? resColor(R.color.expressive_on_primary)
            : resColor(R.color.muted));
    }

    private void applyLockInput(EditText e) {
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        e.setTextSize(16);
        e.setTextColor(resColor(R.color.fg));
        e.setHintTextColor(resColor(R.color.muted));
    }

    private GradientDrawable rounded(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    private void toast(int res) {
        Toast.makeText(this, getString(res), Toast.LENGTH_SHORT).show();
    }

    // ====================================================================
    // Encrypted backup / restore
    // ====================================================================

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + .5f);
    }

    /** [top, bottom] system-bar insets in px across every supported API level. */
    private int[] systemBarInsets(android.view.WindowInsets ins) {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            return new int[]{
                ins.getInsets(android.view.WindowInsets.Type.statusBars()).top,
                ins.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom,
            };
        }
        return new int[]{ins.getSystemWindowInsetTop(), ins.getSystemWindowInsetBottom()};
    }

    private void dataDialog() {
        String[] options = {
            getString(R.string.backup_action_create),
            getString(R.string.backup_action_restore),
            getString(R.string.scan_reread_action),
            getString(R.string.scan_reset_title)
        };
        int[] summaries = {
            R.string.data_create_summary,
            R.string.data_restore_summary,
            R.string.data_reread_summary,
            R.string.data_reset_summary
        };
        ArrayAdapter<String> actions = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, options) {
            @Override public boolean hasStableIds() {
                return true;
            }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                boolean reset = position == options.length - 1;
                LinearLayout row = ExpressiveUi.column(MainActivity.this);
                row.setPaddingRelative(dp(16), dp(reset ? 12 : 4), dp(16), dp(4));
                LinearLayout card = outlinedDialogCard();
                card.setMinimumHeight(dp(ExpressiveUi.MIN_TOUCH_DP));
                TextView title = ExpressiveUi.heading(MainActivity.this, getItem(position), 16);
                title.setId(android.R.id.text1);
                if (reset) title.setTextColor(resColor(R.color.negative));
                card.addView(title);
                TextView summary = ExpressiveUi.label(MainActivity.this,
                    getString(summaries[position]), 13, resColor(R.color.expressive_on_surface_variant));
                card.addView(summary, ExpressiveUi.widthMatch(MainActivity.this, 4, 0));
                row.addView(card, ExpressiveUi.widthMatch(MainActivity.this, 0, 0));
                return row;
            }
        };
        android.app.AlertDialog data = showDialog(new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.data_title))
            .setAdapter(actions, (d, which) -> {
                switch (which) {
                    case 0 -> askPassword(true, null);
                    case 1 -> pickRestoreSource();
                    case 2 -> showDialog(new android.app.AlertDialog.Builder(this)
                        .setTitle(R.string.scan_reread_action)
                        .setMessage(R.string.scan_reread_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.scan_reread_action,
                            (confirm, button) -> view.refresh(false, false, false, true))
                        .create());
                    case 3 -> hardRefreshDialog();
                }
            })
            .create());
        ListView list = data.getListView();
        list.setDivider(null);
        list.setDrawSelectorOnTop(true);
        list.setPaddingRelative(0, dp(4), 0, dp(12));
    }

    private void pickBackupTarget() {
        LockManager.holdUnlock();
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        create.addCategory(Intent.CATEGORY_OPENABLE);
        create.setType("application/octet-stream");
        create.putExtra(Intent.EXTRA_TITLE, backupFileName());
        try {
            startActivityForResult(create, REQ_CREATE_BACKUP);
        } catch (android.content.ActivityNotFoundException | SecurityException e) {
            pendingBackupPassword = null;
            LockManager.cancelUnlockHold();
            Toast.makeText(this, getString(R.string.backup_create_failed), Toast.LENGTH_LONG).show();
        }
    }

    private void pickRestoreSource() {
        LockManager.holdUnlock();
        Intent open = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        open.addCategory(Intent.CATEGORY_OPENABLE);
        open.setType("*/*");
        try {
            startActivityForResult(open, REQ_PICK_RESTORE);
        } catch (android.content.ActivityNotFoundException | SecurityException e) {
            LockManager.cancelUnlockHold();
            Toast.makeText(this, getString(R.string.backup_restore_failed), Toast.LENGTH_LONG).show();
        }
    }

    private String backupFileName() {
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
            .format(new java.util.Date());
        return "balance-backup-" + stamp + ".balance";
    }

    /** Re-checks the session at every backup boundary; a picker or password dialog can outlive the
     * temporary foreground unlock hold. */
    private boolean requireBackupUnlocked() {
        if (LockManager.isEnabled(this) && LockManager.isSessionLocked()) {
            pendingLockAction = null;
            if (lockOverlay != null) lockOverlay.showLock();
            return false;
        }
        return true;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CREATE_BACKUP) {
            LockManager.cancelUnlockHold();
            String password = pendingBackupPassword;
            pendingBackupPassword = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null || password == null) return;
            if (!requireBackupUnlocked()) return;
            createBackup(data.getData(), password);
        } else if (requestCode == REQ_PICK_RESTORE) {
            LockManager.cancelUnlockHold();
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                if (!requireBackupUnlocked()) {
                    // The SAF picker can outlive the temporary unlock hold (LockManager.holdUnlock
                    // lasts only while the app is in the foreground), so the session may be locked
                    // again by the time the pick returns. Never raise a password dialog over the
                    // lock; re-cover the screen and let the user restart the restore after unlocking.
                    pendingLockAction = null;
                    if (lockOverlay != null) lockOverlay.showLock();
                } else askPassword(false, data.getData());
            }
        } else if (requestCode == ONBOARDING_REQUEST) {
            onboardingPending = false;
            if (resultCode == RESULT_OK && data != null
                    && data.getBooleanExtra(OnboardingActivity.EXTRA_ASKED_SMS, false))
                rememberSmsDecision();
        }
    }

    private void askPassword(boolean forBackup, Uri restoreUri) {
        askPassword(forBackup, restoreUri, null);
    }

    private void askPassword(boolean forBackup, Uri restoreUri, String warning) {
        EditText password = new EditText(this);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        password.setHint(getString(R.string.backup_password_hint));
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(24), dp(8), dp(24), 0);
        if (warning != null) {
            TextView error = new TextView(this);
            error.setText(warning);
            error.setTextColor(resColor(R.color.negative));
            error.setTextSize(13);
            error.setPadding(0, 0, 0, dp(10));
            layout.addView(error);
        }
        TextView info = new TextView(this);
        info.setTextSize(13);
        info.setText(forBackup ? getString(R.string.backup_password_info) : getString(R.string.backup_restore_info));
        info.setPadding(0, 0, 0, dp(10));
        layout.addView(info);
        layout.addView(password);
        EditText[] confirm = {null};
        if (forBackup) {
            confirm[0] = new EditText(this);
            confirm[0].setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            confirm[0].setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            confirm[0].setHint(getString(R.string.backup_password_confirm_hint));
            layout.addView(confirm[0]);
        }
        EditText pw = password;
        EditText cf = confirm[0];
        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
            .setTitle(forBackup
                ? getString(R.string.backup_create_title)
                : getString(R.string.backup_restore_title))
            .setView(layout)
            .setNegativeButton(getString(R.string.dialog_hard_refresh_cancel), null)
            .setPositiveButton(forBackup
                ? getString(R.string.backup_action_create)
                : getString(R.string.backup_restore_confirm), null)
            .create();
        dlg.setOnShowListener(d -> dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(v -> {
                String value = pw.getText().toString();
                if (value.isEmpty()) {
                    Toast.makeText(MainActivity.this, getString(R.string.backup_validate_empty), Toast.LENGTH_SHORT).show();
                    return;
                }
                if (forBackup && value.length() < MIN_BACKUP_PASSWORD_LENGTH) {
                    Toast.makeText(MainActivity.this, getString(R.string.backup_validate_short), Toast.LENGTH_SHORT).show();
                    return;
                }
                if (forBackup && !value.equals(cf.getText().toString())) {
                    Toast.makeText(MainActivity.this, getString(R.string.backup_validate_mismatch), Toast.LENGTH_SHORT).show();
                    return;
                }
                dlg.dismiss();
                if (!requireBackupUnlocked()) return;
                if (forBackup) {
                    pendingBackupPassword = value;
                    pickBackupTarget();
                } else {
                    askRestoreSections(restoreUri, value);
                }
            }));
        showDialog(dlg);
    }

    private void createBackup(Uri uri, String password) {
        showProgress(getString(R.string.backup_progress_creating));
        final WorkProgress progress = dialogProgress();
        new Thread(() -> {
            final int[] error = {0};
            try {
                BackupManager.createFramed(getApplicationContext(), uri, password, progress);
            } catch (BackupManager.BackupException e) {
                error[0] = e.resId;
            } catch (Exception e) {
                android.util.Log.w("BalanceBackup", "create failed", e);
                error[0] = R.string.backup_error_generic;
            }
            int err = error[0];
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                dismissProgress();
                if (err != 0) {
                    Toast.makeText(MainActivity.this,
                        getString(R.string.backup_create_failed) + "\n" + getString(err),
                        Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(MainActivity.this, getString(R.string.backup_created), Toast.LENGTH_SHORT).show();
                }
            });
        }).start();
    }

    /** Lets the user pick which backup sections to merge; the file always carries all of
     *  them. Everything starts checked, so accepting untouched restores the whole backup. */
    private void askRestoreSections(Uri uri, String password) {
        final BackupManager.Section[] sections = BackupManager.Section.values();
        final String[] labels = {
            getString(R.string.restore_section_balances),
            getString(R.string.restore_section_transactions),
            getString(R.string.restore_section_notes),
            getString(R.string.restore_section_reasons),
            getString(R.string.restore_section_channels),
            getString(R.string.restore_section_tags),
            getString(R.string.restore_section_merchants),
            getString(R.string.restore_section_commitments),
            getString(R.string.restore_section_sources),
            getString(R.string.restore_section_cash),
            getString(R.string.restore_include_deleted)};
        final boolean[] checked = new boolean[sections.length + 1];
        java.util.Arrays.fill(checked, true);
        // Bringing back deleted commitments is opt-in: it starts unchecked.
        checked[sections.length] = false;
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.restore_sections_title))
            .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
            .setNegativeButton(getString(R.string.dialog_hard_refresh_cancel), null)
            .setPositiveButton(getString(R.string.backup_restore_confirm), (d, which) -> {
                EnumSet<BackupManager.Section> selection =
                    EnumSet.noneOf(BackupManager.Section.class);
                for (int i = 0; i < sections.length; i++) {
                    if (checked[i]) selection.add(sections[i]);
                }
                restoreBackup(uri, password, selection, checked[sections.length]);
            })
            .create();
        showDialog(dialog);
    }

    private void restoreBackup(Uri uri, String password, Set<BackupManager.Section> selection,
            boolean includeDeleted) {
        if (!requireBackupUnlocked()) return;
        showProgress(getString(R.string.backup_progress_restoring));
        final WorkProgress progress = dialogProgress();
        new Thread(() -> {
            final int[] error = {0};
            final BackupManager.RestoreResult[] result = {null};
            try {
                result[0] = BackupManager.restore(getApplicationContext(), uri, password,
                    progress, selection, includeDeleted);
            } catch (BackupManager.BackupException e) {
                error[0] = e.resId;
            } catch (Exception e) {
                android.util.Log.w("BalanceBackup", "restore failed", e);
                error[0] = R.string.backup_error_generic;
            }
            int err = error[0];
            BackupManager.RestoreResult res = result[0];
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                dismissProgress();
                if (err != 0) {
                    if (err == R.string.backup_error_password) {
                        // Wrong password (or a corrupted backup): let the user retry the
                        // password for the same file instead of forcing a new file pick.
                        if (requireBackupUnlocked())
                            askPassword(false, uri, getString(R.string.backup_error_password));
                    } else {
                        Toast.makeText(MainActivity.this,
                            getString(R.string.backup_restore_failed) + "\n" + getString(err),
                            Toast.LENGTH_LONG).show();
                    }
                } else {
                    view.loadSaved();
                    boolean countsChanged = res.added > 0 || res.updated > 0
                        || res.transactionsAdded > 0 || res.commitmentsAdded > 0;
                    String summary;
                    if (countsChanged) {
                        summary = getString(R.string.backup_restore_summary, res.added, res.updated,
                            res.commitmentsAdded, res.transactionsAdded);
                    } else if (res.metadataChanged) {
                        summary = getString(R.string.backup_restore_summary_metadata);
                    } else {
                        summary = "";
                    }
                    if (res.cashImported || res.cashConflict) {
                        if (!summary.isEmpty()) summary += "\n";
                        summary += getString(res.cashImported ? R.string.backup_restore_cash_imported
                            : R.string.backup_restore_cash_conflict);
                    }
                    if (summary.isEmpty()) summary = getString(R.string.backup_restore_summary_none);
                    Toast.makeText(MainActivity.this,
                        getString(R.string.backup_restored) + "\n" + summary,
                        Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private android.app.AlertDialog progressDialog;
    private TextView progressMessage;
    private android.widget.ProgressBar progressBar;

    /** Progress callbacks for the backup/restore worker: stage labels replace the dialog text,
     *  and row counts drive the bar. The bar starts indeterminate (key derivation and small
     *  sections report no counts) and turns determinate on the first counted batch, so a long
     *  sources section reads as movement instead of a stuck screen. Posts are throttled: the
     *  worker can emit thousands per second. */
    private WorkProgress dialogProgress() {
        final long[] lastPost = {0};
        return new WorkProgress() {
            @Override public void stage(final int stageResId) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    updateProgressText(getString(stageResId));
                });
            }

            @Override public void progress(final long done, final long total) {
                if (total <= 0) return;
                long now = android.os.SystemClock.uptimeMillis();
                if (done < total && now - lastPost[0] < 150) return;
                lastPost[0] = now;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    android.widget.ProgressBar bar = progressBar;
                    android.app.AlertDialog dialog = progressDialog;
                    if (bar == null || dialog == null || !dialog.isShowing()) return;
                    bar.setIndeterminate(false);
                    bar.setMax((int) Math.min(total, Integer.MAX_VALUE));
                    bar.setProgress((int) Math.min(done, Integer.MAX_VALUE));
                });
            }
        };
    }

    private void showProgress(String message) {
        // A finishing activity has no valid window token: showing here would crash with
        // BadTokenException on some ROMs, so the worker below runs headless instead (its
        // progress callbacks and completion both tolerate a missing dialog).
        if (isFinishing() || isDestroyed()) return;
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        int margin = dp(24);
        wrap.setPadding(margin, dp(18), margin, dp(14));
        TextView tv = new TextView(this);
        tv.setText(message);
        progressMessage = tv;
        tv.setTextSize(15);
        tv.setTextColor(resColor(R.color.fg));
        wrap.addView(tv);
        // An indeterminate frame animation that stays visibly moving on every
        // supported Android version and theme, which matters while the decrypt
        // work is running in the background.
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setIndeterminateDrawable(getResources().getDrawable(
            android.R.drawable.progress_indeterminate_horizontal, getTheme()));
        bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(resColor(R.color.accent)));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(6));
        barLp.topMargin = dp(14);
        bar.setLayoutParams(barLp);
        wrap.addView(bar);
        progressBar = bar;
        progressDialog = new android.app.AlertDialog.Builder(this)
            .setView(wrap).setCancelable(false).create();
        try {
            progressDialog.show();
        } catch (Exception e) {
            // The window token went away between the check above and the show (e.g. the
            // activity finished while the picker result was landing): drop the dialog and
            // let the worker finish headless rather than crashing.
            android.util.Log.w("BalanceBackup", "progress show failed", e);
            progressDialog = null;
            progressBar = null;
            progressMessage = null;
        }
        // The old password dialog was just dismissed with its soft keyboard still
        // animating away. Pin this dialog to the exact middle of the screen:
        // the window manager centers dialogs inside the area that excludes the
        // status and navigation bars, so without a correction the card sits
        // (statusBarHeight - navBarHeight) / 2 px off the true middle of the
        // display. The a.y offset below (positive moves down from the center)
        // restores an equal margin above and below the card on the full screen.
        android.view.Window win = progressDialog.getWindow();
        if (win != null) {
            win.setLayout(dp(300), android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setGravity(Gravity.CENTER);
            win.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
            android.view.WindowInsets ins = getWindow().getDecorView().getRootWindowInsets();
            if (ins != null) {
                int[] sb = systemBarInsets(ins);
                android.view.WindowManager.LayoutParams a = win.getAttributes();
                a.y = (sb[1] - sb[0]) / 2;
                win.setAttributes(a);
            }
        }
    }

    private void dismissProgress() {
        if (progressDialog != null) {
            try { progressDialog.dismiss(); } catch (Exception e) {
                android.util.Log.w("BalanceBackup", "progress dismiss failed", e);
            }
            progressDialog = null;
        }
        progressBar = null;
        progressMessage = null;
    }

    /** Replaces the progress dialog text, e.g. when a restore moves from decrypting to merging. */
    private void updateProgressText(String message) {
        if (progressDialog != null && progressMessage != null) progressMessage.setText(message);
    }

    private int resColor(int res) {
        return ThemeColorHelper.color(this, res);
    }

    /** Repaints every visible amount immediately after the display currency preference changes. */
    void refreshCurrencyPresentation() {
        if (view != null) view.invalidate();
        if (dashboard != null) dashboard.render();
        BalanceWidgetProvider.push(this);
    }

    /** Repaints calendar-dependent dashboard content immediately after the region/calendar changes. */
    void refreshRegionPresentation() {
        HistoryWarmup.invalidate();
        if (view != null) {
            view.invalidateCommitmentSummary(true);
            view.invalidate();
        }
        if (dashboard != null) dashboard.render();
        historyWarmPending = true;
        warmHistoryWhenIdle();
        BalanceWidgetProvider.push(this);
    }

    /**
     * The production dashboard composition. It deliberately uses native Views instead of a
     * screenshot-like canvas: every action is a real focusable node, responsive text can wrap, and
     * the layout naturally adapts to RTL and large font scales. BalanceView below remains the
     * compatibility façade for the existing scan/store/widget machinery.
     */
    final class DashboardScreen extends FrameLayout {
        final LinearLayout content;
        private final PullContainer pull;
        private final ImageButton maskButton;
        private final ImageButton refreshButton;
        private final ImageButton lockButton;
        private boolean rtl;
        private List<Object> renderedContent;
        private List<Object> renderedCommitments;
        private boolean renderedMaskIcon, renderedLockIcon;
        private TextView heroStatus;
        private View commitmentsView;

        DashboardScreen(Context context) {
            super(context);
            setId(R.id.dashboard_screen);
            rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            setBackgroundColor(ExpressiveUi.color(context, R.color.expressive_surface));
            setFocusable(true);
            setOnApplyWindowInsetsListener((v, insets) -> {
                int top = 0, bottom = 0;
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Insets system = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars());
                    top = system.top;
                    bottom = system.bottom;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                setPadding(0, top, 0, bottom);
                return insets;
            });

            LinearLayout shell = ExpressiveUi.column(context);
            shell.setPadding(ExpressiveUi.dp(context, 20), ExpressiveUi.dp(context, 12),
                ExpressiveUi.dp(context, 20), ExpressiveUi.dp(context, 10));
            addView(shell, new FrameLayout.LayoutParams(-1, -1));

            boolean largeText = getResources().getConfiguration().fontScale >= 1.3f;
            LinearLayout header = largeText ? ExpressiveUi.column(context) : ExpressiveUi.row(context);
            LinearLayout brand = ExpressiveUi.column(context);
            TextView title = ExpressiveUi.heading(context, getString(R.string.app_name), 27);
            TextView subtitle = ExpressiveUi.label(context,
                getString(R.string.subtitle_offline_bank_balances), 13,
                ExpressiveUi.color(context, R.color.muted));
            int layoutDirection = rtl ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR;
            header.setLayoutDirection(layoutDirection);
            brand.setLayoutDirection(layoutDirection);
            // Logical start is the reading side: physical left in LTR and physical right in RTL.
            brand.setGravity(Gravity.START);
            title.setGravity(Gravity.START);
            subtitle.setGravity(Gravity.START);
            ExpressiveUi.setTextDirection(title, rtl);
            ExpressiveUi.setTextDirection(subtitle, rtl);
            title.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            subtitle.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            brand.addView(title, new LinearLayout.LayoutParams(-1, -2));
            brand.addView(subtitle, new LinearLayout.LayoutParams(-1, -2));
            header.addView(brand, largeText
                ? ExpressiveUi.widthMatch(context, 0, 0)
                : new LinearLayout.LayoutParams(0, -2, 1));

            maskButton = ExpressiveUi.iconButton(context, null,
                getString(R.string.dashboard_mask_action), false);
            refreshButton = ExpressiveUi.iconButton(context,
                getDrawable(R.drawable.ic_refresh), getString(R.string.dashboard_refresh), false);
            lockButton = ExpressiveUi.iconButton(context,
                getDrawable(R.drawable.ic_lock), getString(R.string.dashboard_lock_action), false);
            maskButton.setId(R.id.dashboard_mask_button);
            refreshButton.setId(R.id.dashboard_refresh_button);
            lockButton.setId(R.id.dashboard_lock_button);
            LinearLayout controls = largeText ? ExpressiveUi.row(context) : header;
            if (largeText) {
                controls.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                controls.setLayoutDirection(layoutDirection);
            }
            controls.addView(maskButton, new LinearLayout.LayoutParams(
                ExpressiveUi.dp(context, 48), ExpressiveUi.dp(context, 48)));
            LinearLayout.LayoutParams refreshLp = new LinearLayout.LayoutParams(
                ExpressiveUi.dp(context, 48), ExpressiveUi.dp(context, 48));
            refreshLp.setMarginStart(ExpressiveUi.dp(context, 6));
            controls.addView(refreshButton, refreshLp);
            LinearLayout.LayoutParams lockLp = new LinearLayout.LayoutParams(
                ExpressiveUi.dp(context, 48), ExpressiveUi.dp(context, 48));
            lockLp.setMarginStart(ExpressiveUi.dp(context, 6));
            controls.addView(lockButton, lockLp);
            if (largeText) header.addView(controls, ExpressiveUi.widthMatch(context, 8, 0));
            shell.addView(header, ExpressiveUi.widthMatch(context, 0, 12));

            maskButton.setOnClickListener(v -> {
                view.hidden = !view.hidden;
                getSharedPreferences(BalanceData.PREFS_PREF, MODE_PRIVATE).edit()
                    .putBoolean(BalanceData.KEY_HIDDEN, view.hidden).apply();
                render();
            });
            maskButton.setOnLongClickListener(v -> {
                setAutoHideToggle();
                render();
                return true;
            });
            refreshButton.setOnClickListener(v -> {
                view.refresh();
                render();
            });
            lockButton.setOnClickListener(v -> onLockTap());
            lockButton.setOnLongClickListener(v -> {
                lockSettingsFlow();
                return true;
            });

            content = ExpressiveUi.column(context);
            content.setPadding(0, 0, 0, ExpressiveUi.dp(context, 24));
            ScrollView scroll = new ScrollView(context);
            scroll.setFillViewport(true);
            scroll.setClipToPadding(false);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
            pull = new PullContainer(context, scroll);
            shell.addView(pull, new LinearLayout.LayoutParams(-1, 0, 1));
            shell.addView(buildActionDock(context), ExpressiveUi.widthMatch(context, 10, 0));
        }

        private LinearLayout buildActionDock(Context context) {
            LinearLayout dock = ExpressiveUi.row(context);
            dock.setId(R.id.dashboard_action_dock);
            dock.setGravity(Gravity.CENTER);
            dock.setPadding(ExpressiveUi.dp(context, 4), ExpressiveUi.dp(context, 4),
                ExpressiveUi.dp(context, 4), ExpressiveUi.dp(context, 4));
            dock.setBackground(ExpressiveUi.shape(context,
                ExpressiveUi.color(context, R.color.expressive_surface_container_high),
                ExpressiveUi.RADIUS_PILL));
            addDockAction(dock, getString(R.string.footer_report),
                getString(R.string.footer_report), () -> startActivity(
                    new Intent(MainActivity.this, ScanDiagnosticsActivity.class)));
            addDockAction(dock, getString(R.string.footer_data),
                getString(R.string.footer_data), MainActivity.this::dataDialog);
            addDockAction(dock, getString(R.string.footer_display),
                getString(R.string.footer_display), MainActivity.this::displayDialog);
            addDockAction(dock, getString(R.string.footer_about),
                getString(R.string.footer_about), () -> startActivity(
                    new Intent(MainActivity.this, AboutActivity.class)));
            return dock;
        }

        private void addDockAction(LinearLayout dock, String label, String description,
                Runnable action) {
            TextView item = ExpressiveUi.label(MainActivity.this, label, 12,
                ExpressiveUi.color(MainActivity.this, R.color.expressive_on_surface_variant));
            item.setGravity(Gravity.CENTER);
            if (getResources().getConfiguration().fontScale >= 1.3f) {
                item.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10);
                item.setSingleLine(true);
                item.setEllipsize(android.text.TextUtils.TruncateAt.END);
                fitSingleLineToWidth(item, 10, 8);
            }
            item.setContentDescription(description);
            item.setMinHeight(ExpressiveUi.dp(MainActivity.this, 48));
            item.setPadding(ExpressiveUi.dp(MainActivity.this, 8), 0,
                ExpressiveUi.dp(MainActivity.this, 8), 0);
            item.setClickable(true);
            item.setFocusable(true);
            item.setBackground(ExpressiveUi.ripple(MainActivity.this,
                ExpressiveUi.shape(MainActivity.this,
                    ExpressiveUi.color(MainActivity.this, R.color.expressive_surface_container_high),
                    ExpressiveUi.RADIUS_PILL)));
            item.setOnClickListener(v -> action.run());
            dock.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        }

        void render() {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                post(this::render);
                return;
            }
            if (view == null || batchingInitialDashboard) return;
            rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
            boolean initial = renderedContent == null;
            if (initial || renderedMaskIcon != view.hidden) {
                renderedMaskIcon = view.hidden;
                setButtonIcon(maskButton, view.hidden ? R.drawable.ic_visibility_off
                    : R.drawable.ic_visibility, view.hidden);
            }
            if (initial) setButtonIcon(refreshButton, R.drawable.ic_refresh, false);
            boolean locked = LockManager.isEnabled(MainActivity.this);
            if (initial || renderedLockIcon != locked) {
                renderedLockIcon = locked;
                setButtonIcon(lockButton, R.drawable.ic_lock, locked);
            }
            pull.setRefreshing(view.refreshVisible);
            List<Object> state = contentState();
            List<Object> commitments = commitmentState();
            if (state.equals(renderedContent)) {
                if (!view.totalStatus().contentEquals(heroStatus.getText()))
                    heroStatus.setText(view.totalStatus());
                if (!java.util.Objects.equals(commitments, renderedCommitments)) {
                    // This card sits between the hero and banks. Updating it here keeps focused
                    // bank controls attached to the same ScrollView during a summary reload.
                    if (commitmentsView != null) content.removeView(commitmentsView);
                    addCommitments(commitments);
                }
                return;
            }
            renderedContent = state;
            content.removeAllViews();
            content.addView(buildOverviewLabel(), ExpressiveUi.widthMatch(this, 4, 12));
            content.addView(buildHeroCard(), ExpressiveUi.widthMatch(this, 0, 14));
            addCommitments(commitments);
            if (view.smsBanner) content.addView(buildSmsBanner(),
                ExpressiveUi.widthMatch(this, 0, 14));
            if (view.cash != null) content.addView(buildCashCard(view.cash),
                ExpressiveUi.widthMatch(this, 0, 14));
            content.addView(buildBanksHeader(), ExpressiveUi.widthMatch(this, 4, 8));
            content.addView(buildBanks(), ExpressiveUi.widthMatch(this, 0, 0));
        }

        private void addCommitments(List<Object> state) {
            renderedCommitments = state;
            commitmentsView = state == null ? null : buildCommitmentsCard();
            if (commitmentsView != null) content.addView(commitmentsView, 2,
                ExpressiveUi.widthMatch(this, 0, 14));
        }

        /** Compare what is actually drawn, not mutable Bank identities or scan activity. */
        private List<Object> contentState() {
            List<Object> state = new java.util.ArrayList<>();
            boolean empty = view.banks.isEmpty();
            java.util.Collections.addAll(state, view.hidden, empty ? view.totalStatus() : null,
                view.total, view.totalUnavailable(), BalanceData.getShowInsights(MainActivity.this),
                view.sortMode, view.smsBanner, empty && view.refreshing,
                CurrencyHelper.currency(MainActivity.this), RegionHelper.region(MainActivity.this),
                getResources().getConfiguration().getLocales(),
                new java.util.HashSet<>(view.excluded));
            Bank cash = view.cash;
            state.add(cash != null);
            if (cash != null) java.util.Collections.addAll(state, cash.amount, cash.date,
                BalanceData.isStale(MainActivity.this, cash.date),
                BalanceData.staleDays(MainActivity.this, cash.date));
            for (java.util.Map.Entry<String, Bank> entry : view.banks.entrySet()) {
                Bank bank = entry.getValue();
                java.util.Collections.addAll(state, entry.getKey(), bank.name, bank.account,
                    bank.sender, bank.amount, bank.date,
                    BalanceData.isStale(MainActivity.this, bank.date),
                    BalanceData.staleDays(MainActivity.this, bank.date));
            }
            return state;
        }

        private List<Object> commitmentState() {
            if (!view.commitmentsCard) return null;
            DashboardCommitments summary = view.commitmentSummary;
            return java.util.Arrays.asList(commitmentMonthLabel(), view.commitmentSummaryLoaded,
                view.commitmentSummaryFailed, view.commitmentSummaryGood, view.hasCommitments,
                summary == null ? null : summary.remainingPay(),
                summary == null ? null : summary.remainingReceive());
        }

        private void setButtonIcon(ImageButton button, int drawableRes, boolean selected) {
            Drawable drawable = getDrawable(drawableRes);
            if (drawable != null) {
                drawable = drawable.mutate();
                drawable.setTint(ExpressiveUi.color(this, selected
                    ? R.color.expressive_on_primary_container
                    : R.color.expressive_on_surface_variant));
                button.setImageDrawable(drawable);
            }
            int fill = ExpressiveUi.color(this, selected
                ? R.color.expressive_primary_container
                : R.color.expressive_surface_container_high);
            button.setBackground(ExpressiveUi.ripple(this,
                ExpressiveUi.shape(this, fill, ExpressiveUi.RADIUS_PILL)));
        }

        private TextView buildOverviewLabel() {
            TextView label = ExpressiveUi.heading(this,
                getString(R.string.dashboard_overview_label), 18);
            label.setTextColor(ExpressiveUi.color(this, R.color.expressive_on_surface_variant));
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            fitSingleLineToWidth(label, 18, 12);
            return label;
        }

        private LinearLayout buildHeroCard() {
            LinearLayout hero = ExpressiveUi.card(this,
                ExpressiveUi.color(this, R.color.expressive_primary_container),
                ExpressiveUi.RADIUS_HERO, 22);
            hero.setId(R.id.dashboard_total_card);
            TextView label = ExpressiveUi.label(this, getString(R.string.total_balance_label), 12,
                ExpressiveUi.color(this, R.color.expressive_on_primary_container));
            label.setLetterSpacing(.08f);
            hero.addView(label);
            boolean veryLargeText = getResources().getConfiguration().fontScale >= 2.5f;
            LinearLayout amountRow = veryLargeText ? ExpressiveUi.column(this) : ExpressiveUi.row(this);
            if (veryLargeText) amountRow.setGravity(Gravity.END);
            boolean emptyTotal = view.totalIsEmpty();
            String amountText = emptyTotal ? getString(R.string.total_empty_value)
                : view.hidden ? "••••••" : view.totalAmountText();
            TextView amount = ExpressiveUi.heading(this, amountText, 42);
            // Keep the total a single readable figure. A weighted TextView can otherwise wrap a
            // longer total at a large system font scale, splitting the number at an arbitrary comma
            // while the unit remains on the first line. Auto-sizing down within the hero preserves
            // the user's larger typography where there is room and only yields size when the number
            // genuinely needs it.
            amount.setSingleLine(true);
            amount.setEllipsize(android.text.TextUtils.TruncateAt.END);
            fitSingleLineToWidth(amount, 42, 10);
            amount.setTextColor(ExpressiveUi.color(this, R.color.expressive_on_primary_container));
            amount.setContentDescription(emptyTotal ? getString(R.string.total_empty_value)
                : view.hidden
                ? getString(R.string.accessibility_total_masked)
                : getString(R.string.accessibility_total_balance,
                    view.totalAmountText() + " "
                        + CurrencyHelper.label(MainActivity.this)));
            if (veryLargeText) {
                amount.setGravity(rtl ? Gravity.END : Gravity.START);
                amountRow.addView(amount, ExpressiveUi.widthMatch(this, 0, 0));
            } else {
                amountRow.addView(amount, new LinearLayout.LayoutParams(0, -2, 1));
            }
            TextView unit = ExpressiveUi.label(this, CurrencyHelper.label(MainActivity.this), 14,
                ExpressiveUi.color(this, R.color.expressive_on_primary_container));
            unit.setGravity(veryLargeText ? Gravity.END : Gravity.BOTTOM);
            unit.setSingleLine(true);
            unit.setEllipsize(android.text.TextUtils.TruncateAt.END);
            unit.setMaxWidth(ExpressiveUi.dp(this, 120));
            unit.setPadding(0, 0, 0, ExpressiveUi.dp(this, 8));
            fitSingleLineToWidth(unit, 14, 10);
            LinearLayout.LayoutParams unitLp = new LinearLayout.LayoutParams(-2, -2);
            if (veryLargeText) unitLp.topMargin = ExpressiveUi.dp(this, 4);
            else unitLp.setMarginStart(ExpressiveUi.dp(this, 10));
            amountRow.addView(unit, unitLp);
            hero.addView(amountRow, new LinearLayout.LayoutParams(-1, -2));
            heroStatus = ExpressiveUi.label(this, view.totalStatus(), 12,
                ExpressiveUi.color(this, R.color.expressive_on_primary_container));
            heroStatus.setAlpha(.82f);
            heroStatus.setMaxLines(2);
            hero.addView(heroStatus, ExpressiveUi.widthMatch(this, 4, 16));
            TextView history = ExpressiveUi.button(this,
                getString(R.string.dashboard_open_history), true);
            history.setSingleLine(true);
            history.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (getResources().getConfiguration().fontScale >= 1.3f) {
                history.setPadding(ExpressiveUi.dp(this, 8), ExpressiveUi.dp(this, 11),
                    ExpressiveUi.dp(this, 8), ExpressiveUi.dp(this, 11));
                fitSingleLineToWidth(history, 10, 8);
            } else {
                fitSingleLineToWidth(history, 14, 10);
            }
            history.setContentDescription(getString(R.string.dashboard_open_history));
            history.setOnClickListener(v -> startActivity(new Intent(MainActivity.this,
                HistoryActivity.class)));
            hero.addView(history, new LinearLayout.LayoutParams(-1, -2));
            if (BalanceData.getShowInsights(MainActivity.this)) {
                TextView insights = ExpressiveUi.button(this, getString(R.string.insights_title), false);
                insights.setOnClickListener(v -> startActivity(new Intent(MainActivity.this,
                    InsightsActivity.class)));
                hero.addView(insights, ExpressiveUi.widthMatch(this, 8, 0));
            }
            hero.setClickable(true);
            hero.setFocusable(true);
            hero.setContentDescription(getString(R.string.dashboard_open_history));
            hero.setOnClickListener(v -> startActivity(new Intent(MainActivity.this,
                HistoryActivity.class)));
            hero.setOnLongClickListener(v -> {
                view.copyTotal();
                return true;
            });
            return hero;
        }

        private LinearLayout buildSmsBanner() {
            LinearLayout banner = ExpressiveUi.card(this,
                ExpressiveUi.color(this, R.color.warn_bg), ExpressiveUi.RADIUS_CONTROL, 16);
            TextView title = ExpressiveUi.heading(this,
                getString(R.string.cash_dashboard_bank_stale), 14);
            title.setTextColor(ExpressiveUi.color(this, R.color.warn));
            banner.addView(title);
            TextView action = ExpressiveUi.label(this, getString(R.string.banner_stale_action), 12,
                ExpressiveUi.color(this, R.color.warn));
            action.setPadding(0, ExpressiveUi.dp(this, 4), 0, 0);
            banner.addView(action);
            banner.setClickable(true);
            banner.setFocusable(true);
            banner.setOnClickListener(v -> requestSms());
            return banner;
        }

        private LinearLayout buildCashCard(Bank cash) {
            LinearLayout card = ExpressiveUi.card(this, ExpressiveUi.color(this, R.color.panel),
                ExpressiveUi.RADIUS_CARD, 18);
            card.setId(R.id.dashboard_cash_card);
            card.setBackground(ExpressiveUi.ripple(this, card.getBackground()));
            boolean largeText = getResources().getConfiguration().fontScale >= 1.3f;
            LinearLayout header = largeText ? ExpressiveUi.column(this) : ExpressiveUi.row(this);
            TextView title = ExpressiveUi.heading(this, getString(R.string.cash_label), 20);
            if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
            header.addView(title, largeText ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1));
            boolean stale = BalanceData.isStale(MainActivity.this, cash.date);
            TextView amount = ExpressiveUi.heading(this, view.hidden ? "••••••"
                : getString(R.string.cash_dashboard_value, CurrencyHelper.amountExact(MainActivity.this,
                    cash.amount), CurrencyHelper.label(MainActivity.this)), 19);
            amount.setId(R.id.dashboard_cash_amount);
            amount.setTextColor(ExpressiveUi.color(this, stale ? R.color.muted : R.color.accent));
            if (view.hidden)
                amount.setContentDescription(getString(R.string.accessibility_total_masked));
            header.addView(amount, new LinearLayout.LayoutParams(largeText ? -1 : -2, -2));
            card.addView(header);

            String updated = cash.date <= 0 ? getString(R.string.cash_dashboard_not_counted)
                : view.hidden ? null : getString(R.string.cash_dashboard_last_updated,
                    cashUpdateDate(cash.date));
            if (updated != null) card.addView(ExpressiveUi.label(this, updated, 12,
                ExpressiveUi.color(this, R.color.muted)), ExpressiveUi.widthMatch(this, 4, 0));
            TextView badge = staleBadge(cash.date);
            if (badge != null) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.topMargin = ExpressiveUi.dp(this, 6);
                card.addView(badge, lp);
            }
            String historyLabel = getString(R.string.cash_dashboard_history_action);
            TextView hint = ExpressiveUi.label(this, getString(R.string.cash_dashboard_open_history), 12,
                ExpressiveUi.color(this, R.color.muted));
            hint.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            card.addView(hint, ExpressiveUi.widthMatch(this, 6, 0));

            boolean stackActions = largeText || getResources().getConfiguration().screenWidthDp < 360;
            LinearLayout actions = stackActions ? ExpressiveUi.column(this) : ExpressiveUi.row(this);
            TextView add = ExpressiveUi.button(this, getString(R.string.cash_dashboard_add), true);
            add.setOnClickListener(v -> addCashTransaction());
            TextView adjust = ExpressiveUi.button(this, getString(R.string.cash_dashboard_adjust),
                false);
            adjust.setOnClickListener(v -> adjustCashBalanceDialog());
            if (stackActions) {
                actions.addView(add, ExpressiveUi.widthMatch(this, 0, 8));
                actions.addView(adjust, ExpressiveUi.widthMatch(this, 0, 0));
            } else {
                int padding = ExpressiveUi.dp(this, 8);
                add.setPaddingRelative(padding, add.getPaddingTop(), padding, add.getPaddingBottom());
                adjust.setPaddingRelative(padding, adjust.getPaddingTop(), padding,
                    adjust.getPaddingBottom());
                LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(0, -1, 1);
                addLp.setMarginEnd(padding);
                actions.addView(add, addLp);
                actions.addView(adjust, new LinearLayout.LayoutParams(0, -1, 1));
            }
            card.addView(actions, ExpressiveUi.widthMatch(this, 10, 0));
            card.setFocusable(true);
            if (android.os.Build.VERSION.SDK_INT >= 28) card.setScreenReaderFocusable(true);
            card.setOnClickListener(v -> openCashRelatedHistory(true));
            card.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host,
                        AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                        AccessibilityNodeInfo.ACTION_CLICK, historyLabel));
                }
            });
            card.setOnLongClickListener(v -> {
                if (isResumedAndUnlocked()) view.copyBalance(getString(R.string.cash_label),
                    BigInteger.valueOf(cash.amount), true);
                return true;
            });
            return card;
        }

        private String cashUpdateDate(long millis) {
            boolean iran = RegionHelper.isIran(MainActivity.this);
            boolean fa = LocaleHelper.isPersian(MainActivity.this);
            int[] date = Commitment.civilDay(millis,
                iran ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN);
            String month = CalDate.monthName(date[1], iran, fa);
            return fa ? view.faDigits(Integer.toString(date[2])) + " " + month + " "
                + view.faDigits(Integer.toString(date[0])) : month + " " + date[2] + " " + date[0];
        }

        private LinearLayout buildCommitmentsCard() {
            int onContainer = ExpressiveUi.color(this, R.color.expressive_on_primary_container);
            LinearLayout card = ExpressiveUi.card(this,
                ExpressiveUi.color(this, R.color.expressive_primary_container),
                ExpressiveUi.RADIUS_CARD, 18);
            card.setId(R.id.dashboard_commitments_card);
            LinearLayout titleRow = ExpressiveUi.row(this);
            TextView title = ExpressiveUi.heading(this,
                getString(R.string.commitments_card_title, commitmentMonthLabel()), 16);
            title.setTextColor(onContainer);
            titleRow.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            TextView open = ExpressiveUi.label(this, rtl ? "←" : "→", 22, onContainer);
            open.setGravity(Gravity.CENTER);
            titleRow.addView(open, new LinearLayout.LayoutParams(48, 48));
            card.addView(titleRow);
            if (!view.commitmentSummaryLoaded) {
                view.ensureCommitmentSummary();
                card.addView(ExpressiveUi.label(this, getString(R.string.commitments_loading), 13,
                    onContainer), ExpressiveUi.widthMatch(this, 8, 0));
            } else if (view.commitmentSummaryFailed && !view.commitmentSummaryGood) {
                addCommitmentRetry(card, onContainer);
            } else if (!view.hasCommitments) {
                card.addView(ExpressiveUi.label(this, getString(R.string.commitments_card_empty), 13,
                    onContainer), ExpressiveUi.widthMatch(this, 8, 0));
                card.addView(ExpressiveUi.label(this, getString(R.string.commitments_card_empty_action), 12,
                    onContainer), ExpressiveUi.widthMatch(this, 4, 0));
            } else {
                DashboardCommitments summary = view.commitmentSummary;
                LinearLayout values = ExpressiveUi.row(this);
                values.addView(commitmentValue(R.string.commitments_remaining_payable,
                    summary.remainingPay(), R.color.negative, onContainer),
                    new LinearLayout.LayoutParams(0, -2, 1));
                values.addView(commitmentValue(R.string.commitments_remaining_receivable,
                    summary.remainingReceive(), R.color.accent, onContainer),
                    new LinearLayout.LayoutParams(0, -2, 1));
                card.addView(values, ExpressiveUi.widthMatch(this, 12, 0));
            }
            if (view.commitmentSummaryFailed && view.commitmentSummaryGood)
                addCommitmentRetry(card, onContainer);
            card.setClickable(true);
            card.setFocusable(true);
            card.setContentDescription(getString(R.string.dashboard_open_commitments));
            card.setOnClickListener(v -> startActivity(new Intent(MainActivity.this,
                CommitmentsActivity.class)));
            return card;
        }

        private void addCommitmentRetry(LinearLayout card, int onContainer) {
            card.addView(ExpressiveUi.label(this, getString(R.string.commitments_load_failed), 13,
                onContainer), ExpressiveUi.widthMatch(this, 8, 0));
            TextView retry = ExpressiveUi.button(this, getString(R.string.commitments_retry), false);
            retry.setOnClickListener(v -> view.invalidateCommitmentSummary());
            card.addView(retry, ExpressiveUi.widthMatch(this, 6, 0));
        }

        private LinearLayout commitmentValue(int labelRes, BigInteger amount, int colorRes,
                int onContainer) {
            LinearLayout column = ExpressiveUi.column(this);
            TextView label = ExpressiveUi.label(this, getString(labelRes), 11, onContainer);
            TextView value = ExpressiveUi.heading(this, view.hidden ? "••••••"
                : commitmentMagnitude(amount), 19);
            value.setTextColor(ExpressiveUi.color(this, colorRes));
            column.addView(label);
            column.addView(value, ExpressiveUi.widthMatch(this, 4, 0));
            return column;
        }

        private String commitmentMonthLabel() {
            boolean iran = RegionHelper.isIran(MainActivity.this);
            boolean persian = LocaleHelper.isPersian(MainActivity.this);
            int[] civil = Commitment.civilDay(System.currentTimeMillis(),
                iran ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN);
            String year = persian ? HistoryActivity.faDigitsString(String.valueOf(civil[0]))
                : String.valueOf(civil[0]);
            return CalDate.monthName(civil[1], iran, persian) + " " + year;
        }

        private LinearLayout buildBanksHeader() {
            LinearLayout header = ExpressiveUi.row(this);
            TextView title = ExpressiveUi.heading(this, getString(R.string.section_banks), 24);
            header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            TextView sort = ExpressiveUi.button(this, view.sortLabel(), false);
            sort.setContentDescription(view.sortLabel());
            sort.setMinHeight(ExpressiveUi.dp(this, 44));
            sort.setOnClickListener(v -> view.showSortDialog());
            header.addView(sort, new LinearLayout.LayoutParams(-2, -2));
            return header;
        }

        private View buildBanks() {
            if (view.banks.isEmpty()) return buildEmptyBanks();
            LinearLayout list = ExpressiveUi.column(this);
            list.setId(R.id.dashboard_bank_list);
            for (BalanceView.BankRow row : view.rows()) {
                list.addView(buildBankRow(row), ExpressiveUi.widthMatch(this, 0, 10));
            }
            return list;
        }

        private LinearLayout buildEmptyBanks() {
            LinearLayout empty = ExpressiveUi.card(this,
                ExpressiveUi.color(this, R.color.expressive_surface_container),
                ExpressiveUi.RADIUS_CARD, 22);
            empty.setId(R.id.dashboard_empty_state);
            TextView title = ExpressiveUi.heading(this, getString(R.string.dashboard_no_accounts_title), 19);
            empty.addView(title);
            boolean loading = view.refreshing;
            TextView body = ExpressiveUi.label(this, loading
                ? getString(R.string.status_reading_sms)
                : view.status.equals(getString(R.string.cash_dashboard_bank_permission))
                ? view.status
                : getString(R.string.dashboard_no_accounts_body), 14,
                ExpressiveUi.color(this, R.color.muted));
            body.setPadding(0, ExpressiveUi.dp(this, 8), 0, ExpressiveUi.dp(this, 16));
            empty.addView(body);
            TextView scan = ExpressiveUi.button(this,
                loading ? getString(R.string.status_refreshing)
                    : getString(R.string.dashboard_scan_action), true);
            Runnable scanAction = () -> {
                if (checkSelfPermission(Manifest.permission.READ_SMS)
                        != PackageManager.PERMISSION_GRANTED) requestSms();
                else view.refresh();
            };
            scan.setOnClickListener(v -> scanAction.run());
            scan.setEnabled(!loading);
            empty.addView(scan, new LinearLayout.LayoutParams(-1, -2));
            empty.setClickable(!loading);
            empty.setFocusable(true);
            if (!loading) empty.setOnClickListener(v -> scanAction.run());
            return empty;
        }

        private LinearLayout buildBankRow(BalanceView.BankRow row) {
            int surface = row.excluded
                ? ExpressiveUi.color(this, R.color.expressive_surface_container)
                : ExpressiveUi.color(this, R.color.panel);
            LinearLayout card = ExpressiveUi.card(this, surface, ExpressiveUi.RADIUS_CARD, 14);
            boolean largeText = getResources().getConfiguration().fontScale >= 1.3f;
            LinearLayout body = largeText ? ExpressiveUi.column(this) : ExpressiveUi.row(this);
            LinearLayout top = largeText ? ExpressiveUi.row(this) : body;
            top.setMinimumHeight(ExpressiveUi.dp(this, 58));
            top.addView(bankBadge(row.bankName), new LinearLayout.LayoutParams(
                ExpressiveUi.dp(this, 44), ExpressiveUi.dp(this, 44)));
            LinearLayout identity = ExpressiveUi.column(this);
            TextView name = ExpressiveUi.heading(this,
                BankRules.displayName(MainActivity.this, row.bankName), 16);
            name.setMaxLines(1);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView stale = row.excluded ? null : staleBadge(row.bank.date);
            // At the normal size the age stays beside the bank name. Once the user's text is large,
            // keeping both in one horizontal measurement pass can give the badge a few pixels of
            // width, which makes a short "181 days" pill wrap into a tall vertical border. Stack
            // the metadata instead: the card is allowed to grow, while both labels retain their
            // readable size and the amount column keeps its own space.
            if (largeText) {
                identity.addView(name, ExpressiveUi.widthMatch(this, 0, 0));
                if (stale != null) {
                    LinearLayout.LayoutParams staleLp = new LinearLayout.LayoutParams(-2, -2);
                    staleLp.topMargin = ExpressiveUi.dp(this, 4);
                    identity.addView(stale, staleLp);
                }
            } else {
                LinearLayout nameLine = ExpressiveUi.row(this);
                nameLine.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
                if (stale != null) {
                    LinearLayout.LayoutParams staleLp = new LinearLayout.LayoutParams(-2, -2);
                    staleLp.setMarginStart(ExpressiveUi.dp(this, 8));
                    nameLine.addView(stale, staleLp);
                }
                identity.addView(nameLine, ExpressiveUi.widthMatch(this, 0, 0));
            }
            TextView accountView = null;
            if (row.bank.account != null) {
                String account = view.hidden ? "••••••" : getString(R.string.account_label) + " "
                    + view.faDigits(row.bank.account);
                accountView = ExpressiveUi.label(this, account, 12,
                    ExpressiveUi.color(this, R.color.muted));
                accountView.setMaxLines(2);
                accountView.setEllipsize(android.text.TextUtils.TruncateAt.END);
                if (!largeText) identity.addView(accountView, ExpressiveUi.widthMatch(this, 4, 0));
            }
            if (row.excluded && !largeText) {
                identity.addView(ExpressiveUi.label(this, getString(R.string.excluded_label), 11,
                    ExpressiveUi.color(this, R.color.muted)), ExpressiveUi.widthMatch(this, 4, 0));
            }
            LinearLayout.LayoutParams identityLp = new LinearLayout.LayoutParams(0, -2, 1);
            identityLp.setMarginStart(ExpressiveUi.dp(this, 12));
            top.addView(identity, identityLp);
            LinearLayout amountColumn = ExpressiveUi.column(this);
            amountColumn.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            TextView amount = ExpressiveUi.heading(this, view.hidden ? "••••••"
                : CurrencyHelper.amount(MainActivity.this, row.amount), 19);
            amount.setSingleLine(true);
            amount.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if (largeText) {
                amount.setGravity(Gravity.END);
                fitSingleLineToWidth(amount, 19, 12);
            }
            amount.setTextColor(row.excluded || BalanceData.isStale(MainActivity.this, row.bank.date)
                ? ExpressiveUi.color(this, R.color.muted)
                : ExpressiveUi.color(this, R.color.accent));
            if (row.excluded) amount.setPaintFlags(amount.getPaintFlags()
                | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            amountColumn.addView(amount, new LinearLayout.LayoutParams(largeText ? -1 : -2, -2));
            TextView unit = ExpressiveUi.label(this, CurrencyHelper.label(MainActivity.this), 11,
                ExpressiveUi.color(this, R.color.muted));
            unit.setGravity(Gravity.END);
            unit.setSingleLine(true);
            LinearLayout.LayoutParams unitLp = new LinearLayout.LayoutParams(largeText ? -1 : -2, -2);
            unitLp.topMargin = ExpressiveUi.dp(this, 3);
            amountColumn.addView(unit, unitLp);
            if (!largeText) {
                LinearLayout.LayoutParams amountLp = new LinearLayout.LayoutParams(-2, -2);
                amountLp.setMarginStart(ExpressiveUi.dp(this, 8));
                top.addView(amountColumn, amountLp);
            }
            TextView menu = ExpressiveUi.label(this, "⋮", 25,
                ExpressiveUi.color(this, R.color.muted));
            menu.setGravity(Gravity.CENTER);
            menu.setContentDescription(getString(R.string.dashboard_bank_actions,
                BankRules.displayName(MainActivity.this, row.bankName)));
            menu.setMinWidth(ExpressiveUi.dp(this, 48));
            menu.setMinHeight(ExpressiveUi.dp(this, 48));
            menu.setClickable(true);
            menu.setFocusable(true);
            menu.setOnClickListener(v -> view.showBankMenu(row.key, row.bankName, row.amount));
            top.addView(menu);
            if (largeText) {
                body.addView(top, ExpressiveUi.widthMatch(this, 0, 0));
                if (accountView != null) {
                    LinearLayout.LayoutParams accountLp = ExpressiveUi.widthMatch(this, 4, 0);
                    accountLp.setMarginStart(ExpressiveUi.dp(this, 56));
                    body.addView(accountView, accountLp);
                }
                if (row.excluded) {
                    LinearLayout.LayoutParams excludedLp = ExpressiveUi.widthMatch(this, 4, 0);
                    excludedLp.setMarginStart(ExpressiveUi.dp(this, 56));
                    body.addView(ExpressiveUi.label(this, getString(R.string.excluded_label), 11,
                        ExpressiveUi.color(this, R.color.muted)), excludedLp);
                }
                body.addView(amountColumn, ExpressiveUi.widthMatch(this, 4, 0));
            }
            card.addView(body);
            String displayName = BankRules.displayName(MainActivity.this, row.bankName);
            StringBuilder description = new StringBuilder(getString(
                R.string.dashboard_bank_history, displayName));
            if (row.bank.account != null) {
                description.append(", ").append(getString(R.string.account_label)).append(" ")
                    .append(view.hidden ? getString(R.string.accessibility_total_masked)
                        : view.faDigits(row.bank.account));
            }
            if (!view.hidden) description.append(", ")
                .append(CurrencyHelper.amount(MainActivity.this, row.amount)).append(" ")
                .append(CurrencyHelper.label(MainActivity.this));
            if (row.excluded) description.append(", ")
                .append(getString(R.string.excluded_label));
            if (!row.excluded && BalanceData.isStale(MainActivity.this, row.bank.date))
                description.append(", ").append(getResources().getQuantityString(
                    R.plurals.stale_days, BalanceData.staleDays(MainActivity.this, row.bank.date),
                    BalanceData.staleDays(MainActivity.this, row.bank.date)));
            card.setContentDescription(description.toString());
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(v -> openBankHistory(row));
            card.setOnLongClickListener(v -> {
                view.copyBalance(BankRules.displayName(MainActivity.this, row.bankName), row.amount);
                return true;
            });
            return card;
        }

        /** Reduces a large amount only after its weighted slot has a real width. TextView's
         * built-in auto-size can measure a weighted, single-line child before that width settles and
         * leave the number ellipsized even though a smaller readable size would fit. Measuring once
         * after layout keeps the whole grouped number visible without allowing a comma split. */
        private void fitSingleLineToWidth(TextView text, float largestSp, float smallestSp) {
            Runnable fit = () -> {
                int available = text.getWidth() - text.getPaddingLeft() - text.getPaddingRight();
                if (available <= 0) return;
                float size = largestSp;
                while (size > smallestSp) {
                    text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, size);
                    if (text.getPaint().measureText(text.getText().toString()) <= available) return;
                    size -= 1;
                }
                text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, smallestSp);
            };
            if (text.getWidth() > 0) {
                fit.run();
                return;
            }
            text.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int left, int top, int right, int bottom,
                        int oldLeft, int oldTop, int oldRight, int oldBottom) {
                    if (right <= left) return;
                    text.removeOnLayoutChangeListener(this);
                    fit.run();
                }
            });
        }

        private TextView staleBadge(long date) {
            if (!BalanceData.isStale(MainActivity.this, date)) return null;
            TextView badge = ExpressiveUi.label(this, getResources().getQuantityString(
                R.plurals.stale_days, BalanceData.staleDays(MainActivity.this, date),
                BalanceData.staleDays(MainActivity.this, date)), 11,
                ExpressiveUi.color(this, R.color.muted));
            badge.setSingleLine(true);
            badge.setMaxLines(1);
            badge.setPadding(ExpressiveUi.dp(this, 10), ExpressiveUi.dp(this, 6),
                ExpressiveUi.dp(this, 10), ExpressiveUi.dp(this, 6));
            badge.setBackground(ExpressiveUi.outline(this,
                ExpressiveUi.color(this, R.color.expressive_surface_container_high),
                ExpressiveUi.RADIUS_PILL, ExpressiveUi.color(this, R.color.outline)));
            return badge;
        }

        private View bankBadge(String canonicalName) {
            int icon = BankIcon.iconFor(canonicalName);
            if (icon != 0) {
                ImageView image = new ImageView(MainActivity.this);
                image.setImageDrawable(getDrawable(icon));
                image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                image.setPadding(ExpressiveUi.dp(this, 4), ExpressiveUi.dp(this, 4),
                    ExpressiveUi.dp(this, 4), ExpressiveUi.dp(this, 4));
                image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                return image;
            }
            TextView badge = ExpressiveUi.label(this, BankBadge.initials(canonicalName), 12,
                Color.WHITE);
            badge.setGravity(Gravity.CENTER);
            badge.setTypeface(Fonts.medium(MainActivity.this));
            badge.setBackground(ExpressiveUi.shape(this, BankBadge.colorFor(canonicalName), 16));
            badge.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            return badge;
        }

        private void openBankHistory(BalanceView.BankRow row) {
            Intent history = new Intent(MainActivity.this, HistoryActivity.class);
            history.putExtra(HistoryActivity.EXTRA_BANK, row.bankName);
            if (row.bank.account != null)
                history.putExtra(HistoryActivity.EXTRA_ACCOUNT, row.bank.account);
            startActivity(history);
        }

        /** A small platform-only pull gesture. The explicit refresh button remains available to
         * keyboard and accessibility users, while the familiar downward gesture is preserved. */
        final class PullContainer extends FrameLayout {
            private final ScrollView scroll;
            private final ProgressBar indicator;
            private float downY;
            private boolean pulling;
            private boolean showingRefresh;
            private long visibleUntil;
            private final Runnable hideProgress = this::hideProgressWhenIdle;

            private void hideProgressWhenIdle() {
                if (!showingRefresh) indicator.setVisibility(View.GONE);
            }

            PullContainer(Context context, ScrollView scrollView) {
                super(context);
                scroll = scrollView;
                addView(scroll, new FrameLayout.LayoutParams(-1, -1));
                indicator = new ProgressBar(context);
                indicator.setIndeterminate(true);
                indicator.setVisibility(View.GONE);
                FrameLayout.LayoutParams indicatorLp = new FrameLayout.LayoutParams(
                    ExpressiveUi.dp(context, 28), ExpressiveUi.dp(context, 28), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                indicatorLp.topMargin = ExpressiveUi.dp(context, 6);
                addView(indicator, indicatorLp);
            }

            void setRefreshing(boolean refreshing) {
                removeCallbacks(hideProgress);
                if (refreshing) {
                    if (!showingRefresh)
                        visibleUntil = android.os.SystemClock.uptimeMillis() + 400;
                    showingRefresh = true;
                    indicator.setVisibility(View.VISIBLE);
                } else {
                    showingRefresh = false;
                    long remaining = visibleUntil - android.os.SystemClock.uptimeMillis();
                    if (remaining > 0) postDelayed(hideProgress, remaining);
                    else indicator.setVisibility(View.GONE);
                }
            }

            @Override public boolean onInterceptTouchEvent(MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = event.getY();
                        pulling = false;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        float delta = event.getY() - downY;
                        if (!pulling && delta > ViewConfiguration.get(MainActivity.this)
                                .getScaledTouchSlop() && scroll.getScrollY() == 0) {
                            pulling = true;
                            return true;
                        }
                        break;
                }
                return pulling;
            }

            @Override public boolean onTouchEvent(MotionEvent event) {
                float delta = Math.max(0, event.getY() - downY);
                if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    scroll.setTranslationY(Math.min(ExpressiveUi.dp(MainActivity.this, 72), delta * .35f));
                    indicator.setVisibility(delta > ExpressiveUi.dp(MainActivity.this, 36)
                        ? View.VISIBLE : View.GONE);
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_UP
                        || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                    boolean trigger = event.getActionMasked() == MotionEvent.ACTION_UP
                        && delta >= ExpressiveUi.dp(MainActivity.this, 60);
                    scroll.animate().translationY(0).setDuration(180).start();
                    indicator.setVisibility(View.GONE);
                    pulling = false;
                    if (trigger) {
                        view.refresh();
                        render();
                    }
                    return true;
                }
                return true;
            }
        }
    }

    /** Package-visible for the stale-badge geometry tests. */
    final class BalanceView extends View {
        static final int ICON_NONE = 0, ICON_LOCK = 1, ICON_EYE = 2;
        final Paint p = new Paint(3);
        /** The amount-figure paint: the same look as {@link #p} in English, Vazirmatn Bold in
         *  Persian, so figures gain weight exactly where the digits needed it. Created once and
         *  reused like {@link #p}, so drawing frames never fabricate a font. */
        final Paint a = new Paint(3);
        final LinkedHashMap<String, Bank> banks = new LinkedHashMap<>();
        private final LinkedHashMap<String, Bank> savedBanks = new LinkedHashMap<>();
        final java.util.Set<String> excluded = new java.util.HashSet<>();
        final float d = getResources().getDisplayMetrics().density;
        /** System font scale, applied to every text the canvas draws (the canvas otherwise renders in
         *  density-scaled px and would silently ignore the user's chosen font size). Layout positions
         *  stay density-scaled; only the glyph sizes scale, matching how system-wide font scaling
         *  works in normal view hierarchies. */
        final float fs = getResources().getConfiguration().fontScale;
        Drawable lockIcon;
        boolean hidden, refreshing, refreshAgain, pendingHard, pendingNotes, pendingReRead;
        Bank cash;
        boolean cashUnavailable;
        boolean refreshVisible, pendingVisible;
        boolean autoHide;
        /** Whether the "balances may be out of date" strip is up. It exists only while saved data is
         *  on screen and SMS access is gone, and it shifts the banks section down by its height, so
         *  every geometry question is asked of {@link DashboardLayout} against this flag. */
        boolean smsBanner;
        boolean commitmentsCard;
        boolean commitmentSummaryLoaded;
        boolean commitmentSummaryGood;
        /** A summary load already running; the draw path never starts a second one. */
        boolean commitmentSummaryLoading;
        /** Set while the shown summary may lag the store; the last summary keeps drawing
         *  meanwhile, the way saved balances stay on screen during a refresh. */
        boolean commitmentSummaryStale = true;
        /** A failed reload keeps the last-good card up instead of retrying every frame; the
         *  next explicit invalidation clears it and tries again. */
        boolean commitmentSummaryFailed;
        /** Bumps on every invalidation so a late worker cannot install a stale summary. */
        volatile int commitmentSummaryGen;
        boolean hasCommitments;
        DashboardCommitments commitmentSummary;
        int insetsTop, insetsBottom;
        int sortMode;
        float scrollY = 0, lastY, downY;
        float bankListHeight;
        /** Kinetic scrolling, so the bank list coasts the way the system ScrollView in the history
         *  screen does instead of stopping dead when the finger lifts. */
        final OverScroller scroller;
        VelocityTracker velocityTracker;
        boolean dragging;
        /** Pull-to-refresh indicator: {@code pullShift/pullFrac} track the finger while it drags down
         *  at the top; once released past {@link #PULL_TRIGGER} the arrow spins (ticker) until the
         *  SMS scan settles, then glides back up. All values are dp in the canvas' scaled space. */
        static final float PULL_TRIGGER = 55f, PULL_CAP = 44f;
        /** Full revolutions per second while the arrow spins, so the motion reads the same on any
         *  device and frame rate; the old fixed per-frame step turned jittery when frames spread. */
        static final float SPIN_PER_SEC = 360f;
        float pullShift, pullFrac, pullFade, spinAngle;
        boolean indicatorVisible, spinnerRunning, retracting;
        long spinDeadline;
        boolean lockArmed;
        boolean lockProbeFired;
        boolean eyeArmed;
        boolean eyeProbeFired;
        boolean totalArmed;
        boolean totalProbeFired;
        boolean bankArmed;
        boolean bankProbeFired;
        BankRow bankProbeRow;
        int downIcon = ICON_NONE;
        /** Clears a copied balance from the system clipboard shortly after it was copied (see
         *  {@link #copyBalance}); while set, the clipboard holds sensitive data we placed there. */
        Runnable clearClipRunnable;
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable monthRefresh = () -> {
            invalidateCommitmentSummary();
            scheduleMonthRefresh();
        };
        final Runnable lockLongProbe = () -> {
            lockProbeFired = true;
            if (MainActivity.this.isFinishing() || MainActivity.this.isDestroyed()) return;
            MainActivity.this.lockSettingsFlow();
        };
        final Runnable eyeLongProbe = () -> {
            eyeProbeFired = true;
            if (MainActivity.this.isFinishing() || MainActivity.this.isDestroyed()) return;
            MainActivity.this.setAutoHideToggle();
        };
        final Runnable totalLongProbe = () -> {
            totalProbeFired = true;
            if (MainActivity.this.isFinishing() || MainActivity.this.isDestroyed()) return;
            copyTotal();
        };
        final Runnable bankLongProbe = () -> {
            bankProbeFired = true;
            if (MainActivity.this.isFinishing() || MainActivity.this.isDestroyed()) return;
            BankRow row = bankProbeRow;
            if (row == null) return;
            String label = BankRules.displayName(MainActivity.this, row.bankName);
            if (row.bank != null && row.bank.account != null)
                label += " " + faDigits(row.bank.account);
            copyBalance(label, row.amount);
        };
        final Runnable refreshTicker = new Runnable() {
            long lastTick;
            @Override public void run() {
                if (MainActivity.this.isFinishing() || MainActivity.this.isDestroyed()) return;
                // Frame-time-based motion: every step is scaled by the real elapsed time, so the
                // spin and the glides stay perfectly smooth — and identical — whatever the frame
                // rate, instead of stepping by a fixed amount per tick and then jerking when a
                // frame arrives late (which the old fixed-per-frame decrements did).
                long now = android.os.SystemClock.uptimeMillis();
                float dt = lastTick == 0 ? 0.016f : Math.min(0.05f, (now - lastTick) / 1000f);
                lastTick = now;
                if (spinnerRunning) {
                    spinAngle += SPIN_PER_SEC * dt;
                    // Settle the chip down onto its cap with an eased glide instead of snapping it.
                    pullShift += (PULL_CAP - pullShift) * (1f - (float) Math.exp(-dt / 0.08f));
                    // Stop the moment the scan settles; only a short beat (a fraction of a turn) is kept
                    // so an almost-instant refresh still reads as a completed spin, not a flicker.
                    if (System.currentTimeMillis() >= spinDeadline && !refreshing) {
                        spinnerRunning = false;
                        retracting = true;
                    }
                    invalidate();
                    handler.postDelayed(this, 16);
                } else if (retracting || pullFade > 0.02f) {
                    // Glide home with exponential ease-out: fast at first, gently decelerating, so the
                    // chip melts away instead of being yanked up by a constant per-frame step.
                    float glide = (float) Math.exp(-dt / 0.16f);
                    pullShift *= glide;
                    pullFrac *= glide;
                    pullFade *= (float) Math.exp(-dt / 0.14f);
                    if (pullFade <= 0.02f) {
                        pullFade = 0;
                        indicatorVisible = false;
                        retracting = false;
                        invalidate();
                    } else {
                        invalidate();
                        handler.postDelayed(this, 16);
                    }
                }
            }
        };
        String status = getString(R.string.status_reading_sms);
        BigInteger total = BigInteger.ZERO;
        float footerAboutStart, footerAboutEnd, footerLangStart, footerLangEnd,
            footerBackupStart, footerBackupEnd, footerReportStart, footerReportEnd, footerY;
        final int fg = resColor(R.color.fg);
        final int muted = resColor(R.color.muted);
        final int accent = resColor(R.color.accent);
        final int active = resColor(R.color.active);
        final int purple = resColor(R.color.purple);
        final int panel = resColor(R.color.panel);
        final int bg = resColor(R.color.bg);
        final int warn = resColor(R.color.warn);
        final int warn_bg = resColor(R.color.warn_bg);
        BalanceView() {
            super(MainActivity.this);
            hidden = BalanceData.isHidden(MainActivity.this);
            autoHide = BalanceData.isAutoHide(MainActivity.this);
            if (autoHide) hidden = true;
            sortMode = BalanceData.getSort(MainActivity.this);
            p.setTypeface(Fonts.paint(MainActivity.this));
            a.setTypeface(Fonts.amount(MainActivity.this));
            scroller = new OverScroller(MainActivity.this);
        }

        /** The list's visible height after the system bars (dp), mirroring the touch calculation. */
        float listViewH() {
            int top = insetsTop, bottom = insetsBottom;
            if (top == 0 && bottom == 0 && android.os.Build.VERSION.SDK_INT >= 23
                    && getRootWindowInsets() != null) {
                top = getRootWindowInsets().getSystemWindowInsetTop();
                bottom = getRootWindowInsets().getSystemWindowInsetBottom();
            }
            return (getHeight() - top - bottom) / d;
        }

        /** The farthest the list can be scrolled (dp), i.e. its content height minus the viewport
         *  minus the fixed non-list chrome; never below zero. */
        float maxScroll() {
            return Math.max(0, bankListHeight - (listViewH()
                - DashboardLayout.chromeH(smsBanner, commitmentsCard)));
        }

        /** Advances the inertia of a finished drag, redrawing each frame until it settles at a
         *  hard-bounded resting position exactly like a native scroller. */
        @Override
        public void computeScroll() {
            if (scroller.computeScrollOffset()) {
                scrollY = Math.max(0, Math.min(maxScroll(), scroller.getCurrY()));
                invalidate();
            }
        }

        /** Ends a drag: a released finger with enough velocity coasts the list the way the history
         *  screen does, while a slow deliberate pull spent at the very top keeps the pull-to-refresh.
         *  A downward release at the top cannot scroll (nothing above the viewport), so it falls
         *  through to the refresh gesture wherever the pull started. An upward release that instead
         *  flings the list was never a refresh: the indicator retracts so a scroll never leaves it
         *  stuck on screen. */
        private void handleDragRelease(float downY, float y) {
            float vy = 0;
            if (velocityTracker != null) {
                velocityTracker.computeCurrentVelocity(1000, 20000f);
                vy = velocityTracker.getYVelocity() / d;
                velocityTracker.recycle();
                velocityTracker = null;
            }
            float minFling = ViewConfiguration.get(MainActivity.this).getScaledMinimumFlingVelocity() / d;
            boolean roomy = (vy < 0 && scrollY < maxScroll()) || (vy > 0 && scrollY > 0);
            if (roomy && Math.abs(vy) >= minFling) {
                rows();
                scroller.fling(0, Math.round(scrollY), 0, -Math.round(vy),
                    0, 0, 0, Math.round(maxScroll()), 0, 0);
                invalidate();
                retractIndicator();
            } else if (y - downY > PULL_TRIGGER && scrollY == 0) {
                beginSpin();
                refresh();
            } else if (indicatorVisible) {
                retractIndicator();
            }
        }

        /** Starts (or resumes) the finger-following phase of the indicator for a downward pull. */
        void startPull(float delta, float trigger) {
            indicatorVisible = true;
            spinnerRunning = false;
            retracting = false;
            // The chip follows the finger one to one up to its cap, then keeps travelling with a
            // growing resistance instead of stopping dead against a hard ceiling while the finger
            // keeps pulling — the drag always stays "alive" feeling.
            float pull = Math.max(0, delta);
            pullShift = pull <= PULL_CAP ? pull : PULL_CAP + (pull - PULL_CAP) * 0.35f;
            pullFrac = Math.min(1, pull / trigger);
            pullFade = Math.min(1, pull / 14f);
            spinAngle = pullFrac * 180f;
            invalidate();
        }

        /** Release past the trigger: the arrow goes fully down and spins while the scan runs. */
        void beginSpin() {
            if (getVisibility() != VISIBLE) return; // The native dashboard draws its own progress.
            spinnerRunning = true;
            retracting = false;
            indicatorVisible = true;
            pullFade = 1;
            pullFrac = 1;
            spinDeadline = System.currentTimeMillis() + 400;
            handler.removeCallbacks(refreshTicker);
            handler.postDelayed(refreshTicker, 16);
            invalidate();
        }

        /** Spins for an explicit refresh or a confirmed cold load, never a saved-content resume. */
        void spinForAutoRefresh() {
            if (getVisibility() != VISIBLE || indicatorVisible) return;
            spinnerRunning = true;
            retracting = false;
            indicatorVisible = true;
            pullFade = 1;
            pullFrac = 1;
            pullShift = PULL_CAP;
            spinDeadline = System.currentTimeMillis() + 400;
            handler.removeCallbacks(refreshTicker);
            handler.postDelayed(refreshTicker, 16);
            invalidate();
        }

        /** Lift short of the trigger (or a cancelled gesture): glide the arrow back up. */
        void retractIndicator() {
            if (!indicatorVisible) {
                pullShift = pullFrac = pullFade = 0;
                return;
            }
            spinnerRunning = false;
            retracting = true;
            handler.removeCallbacks(refreshTicker);
            handler.postDelayed(refreshTicker, 16);
        }

        /** A new finger put down: drop whatever indicator state is current so the next pull restarts. */
        void hideIndicator() {
            handler.removeCallbacks(refreshTicker);
            indicatorVisible = false;
            spinnerRunning = false;
            retracting = false;
            pullShift = pullFrac = pullFade = 0;
            invalidate();
        }

        boolean isRtl() {
            return getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        }

        void refresh() { refresh(false, false, false); }

        void scheduleMonthRefresh() {
            handler.removeCallbacks(monthRefresh);
            java.util.Calendar next = java.util.Calendar.getInstance();
            next.set(java.util.Calendar.HOUR_OF_DAY, 0);
            next.set(java.util.Calendar.MINUTE, 0);
            next.set(java.util.Calendar.SECOND, 0);
            next.set(java.util.Calendar.MILLISECOND, 0);
            next.add(java.util.Calendar.DAY_OF_MONTH, 1);
            handler.postDelayed(monthRefresh,
                Math.max(1000L, next.getTimeInMillis() - System.currentTimeMillis()));
        }

        void stopMonthRefresh() {
            handler.removeCallbacks(monthRefresh);
        }
        void refreshSilent() { refresh(false, false, true); }

        /** When auto-mask is on, the balances must start (and stay) masked; call this from the
         *  lifecycle so every app open or return from the background re-hides them. */
        void enforceAutoHide() {
            hidden = BalanceData.isHidden(MainActivity.this);
            autoHide = BalanceData.isAutoHide(MainActivity.this);
            if (autoHide) hidden = true;
            invalidate();
        }

        /** Recomputes the total from included entries only. Exclusion is per account, matched on the
         *  entry's own {@code bank|account} storage key. */
        void recalcTotal() {
            BigInteger sum = cash == null ? BigInteger.ZERO : BigInteger.valueOf(cash.amount);
            for (java.util.Map.Entry<String, Bank> e : banks.entrySet())
                if (!BalanceData.isExcluded(excluded, e.getKey()))
                    sum = sum.add(BigInteger.valueOf(e.getValue().amount));
            total = sum;
        }

        boolean totalIsEmpty() {
            return totalUnavailable() || (!hasRecordedCash() && excluded.containsAll(banks.keySet()));
        }

        private boolean hasRecordedCash() {
            return cash != null && cash.date > 0;
        }

        boolean totalUnavailable() {
            return cashUnavailable || (banks.isEmpty()
                && getString(R.string.status_sms_unreadable).equals(status));
        }

        String totalStatus() {
            return cashUnavailable ? getString(R.string.cash_dashboard_load_failed) : status;
        }

        String totalAmountText() {
            return hasRecordedCash() ? CurrencyHelper.amountExact(MainActivity.this, total)
                : CurrencyHelper.amount(MainActivity.this, total);
        }

        void copyTotal() {
            if (!totalUnavailable())
                copyBalance(getString(R.string.total_label), total, hasRecordedCash());
        }

        /** A short live summary of the dashboard for screen readers: the total (or its mask state)
         *  followed by the status line. Rebuilt every frame, but only announced on change. */
        String announce() {
            String totalText = totalUnavailable() ? getString(R.string.total_empty_value)
                : hidden ? getString(R.string.accessibility_total_masked)
                : totalAmountText() + " "
                    + CurrencyHelper.label(MainActivity.this);
            int staleCount = cash != null && BalanceData.isStale(MainActivity.this, cash.date) ? 1 : 0;
            for (java.util.Map.Entry<String, Bank> e : banks.entrySet())
                if (!BalanceData.isExcluded(excluded, e.getKey()) && BalanceData.isStale(MainActivity.this, e.getValue().date))
                    staleCount++;
            String note = staleCount > 0
                ? " " + getResources().getQuantityString(
                    R.plurals.accessibility_stale_note, staleCount, staleCount)
                : "";
            return getString(R.string.accessibility_total_balance, totalText)
                + " " + totalStatus() + "." + note;
        }

        /** Publishes a set of balances into the view and redraws. Every path that ends up showing
         *  saved data goes through here — a scan, a failed scan, a restore, and the dashboard's
         *  SMS-denied path — so the store, the total, the strip and the widget never drift apart.
         *
         *  <p>The widget repaint is handed to a worker: it decrypts the store again, asks the
         *  launcher for its widget ids and writes back to it, none of which the dashboard needs in
         *  order to be usable, and all of which used to happen inside the frame that painted the
         *  balances the user came to see. */
        private void applySaved(LinkedHashMap<String, Bank> saved, Context app, String statusText) {
            savedBanks.clear();
            savedBanks.putAll(saved);
            updateDisplayedBanks(app);
            recalcTotal();
            status = statusText;
            refreshing = false;
            refreshVisible = false;
            updateSmsBanner();
            invalidate();
            if (dashboard != null) dashboard.render();
            BalanceWidgetProvider.push(app);
        }

        private void updateDisplayedBanks(Context context) {
            excluded.clear();
            excluded.addAll(BalanceData.getExcluded(context));
            banks.clear();
            banks.putAll(savedBanks);
            BalanceData.prepareBalancesForDisplay(banks, excluded);
        }

        /** Recomputes whether the stale-data strip belongs on screen and keeps the scroll position
         *  inside the list's new extent. Both depend on how much room the banks section has, so they
         *  are re-derived only when the strip actually appears or goes away. */
        void updateSmsBanner() {
            boolean visible = DashboardLayout.smsBannerVisible(!banks.isEmpty(),
                checkSelfPermission(Manifest.permission.READ_SMS));
            boolean showCommitments = BalanceData.getShowCommitments(MainActivity.this);
            boolean layoutChanged = visible != smsBanner || showCommitments != commitmentsCard;
            if (!layoutChanged) return;
            smsBanner = visible;
            boolean cardChanged = commitmentsCard != showCommitments;
            commitmentsCard = showCommitments;
            rows();
            scrollY = Math.max(0, Math.min(scrollY, maxScroll()));
            if (cardChanged && !showCommitments) invalidateCommitmentSummary(true);
            else {
                if (cardChanged) ensureCommitmentSummary();
                invalidate();
                if (dashboard != null) dashboard.render();
            }
        }

        /** Reloads the saved balances (e.g. after a restore) without re-scanning SMS.
         *  A corrupt store must show the unreadable state, never crash the screen. */
        void loadSaved() {
            invalidateCommitmentSummary();
            reloadCashBalance();
            LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
            String status = getString(R.string.status_loaded_from_saved);
            try {
                saved = BalanceData.read(MainActivity.this);
            } catch (Exception e) {
                android.util.Log.w("Balance", "saved balances unreadable", e);
                status = getString(R.string.status_sms_unreadable);
            }
            applySaved(saved, MainActivity.this, status);
        }

        void invalidateCommitmentSummary() {
            invalidateCommitmentSummary(false);
        }

        private void invalidateCommitmentSummary(boolean discard) {
            if (discard) {
                commitmentSummary = null;
                commitmentSummaryLoaded = commitmentSummaryGood = hasCommitments = false;
            }
            commitmentSummaryStale = true;
            commitmentSummaryFailed = false;
            commitmentSummaryGen++;
            ensureCommitmentSummary();
            invalidate();
            if (dashboard != null) dashboard.render();
        }

        private boolean canLoadCommitmentSummary() {
            return mainResumed && !isFinishing() && !isDestroyed()
                && BalanceData.getShowCommitments(MainActivity.this)
                && !(LockManager.isSessionLocked() && LockManager.isEnabled(MainActivity.this));
        }

        /** Loads the commitments summary off the UI thread: the store read can wait behind a
         *  backup, restore or scan holding the store lock, and the draw path must never wait.
         *  Reloads keep drawing the last summary until the fresh one arrives, so returning to
         *  the dashboard never flashes the card empty. */
        void ensureCommitmentSummary() {
            if (commitmentSummaryLoading || !canLoadCommitmentSummary()) return;
            if (commitmentSummaryLoaded && (!commitmentSummaryStale || commitmentSummaryFailed))
                return;
            commitmentSummaryLoading = true;
            final int gen = commitmentSummaryGen;
            new Thread(() -> {
                DashboardCommitments result = null;
                boolean any = false;
                boolean attempted = false;
                try {
                    Context app = getApplicationContext();
                    List<Commitment> commitments = null;
                    synchronized (BalanceData.class) {
                        // A scan may have held the store while the user hid the card or changed
                        // calendars. Don't decrypt a snapshot nobody can use after that wait.
                        if (gen == commitmentSummaryGen && BalanceData.getShowCommitments(app)
                                && !(LockManager.isSessionLocked() && LockManager.isEnabled(app))) {
                            attempted = true;
                            commitments = BalanceData.readCommitments(app);
                        }
                    }
                    if (commitments != null) {
                        result = DashboardCommitments.summarize(commitments,
                            RegionHelper.isIran(app) ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN,
                            System.currentTimeMillis());
                        any = !commitments.isEmpty();
                    }
                } catch (Exception e) {
                    android.util.Log.w("Balance", "commitment summary unavailable", e);
                }
                final DashboardCommitments summary = result;
                final boolean hasDefinitions = any;
                final boolean skipped = !attempted;
                post(() -> {
                    commitmentSummaryLoading = false;
                    if (!canLoadCommitmentSummary()) return;
                    if (skipped || gen != commitmentSummaryGen) {
                        ensureCommitmentSummary();
                        return;
                    }
                    commitmentSummaryFailed = summary == null;
                    if (summary != null || !commitmentSummaryLoaded) {
                        commitmentSummary = summary;
                        hasCommitments = hasDefinitions;
                        commitmentSummaryLoaded = true;
                        commitmentSummaryGood = summary != null;
                        commitmentSummaryStale = false;
                    }
                    invalidate();
                    if (dashboard != null) dashboard.render();
                });
            }, "commitment-summary").start();
        }

        void refresh(boolean hard, boolean alsoNotes) { refresh(hard, alsoNotes, false); }

        /** Refreshes from the SMS inbox. With {@code hard} set, saved balances are discarded first and
         *  only the messages currently in the inbox are re-read, so banks whose SMS are no longer
         *  available disappear; {@code alsoNotes} additionally deletes the saved transaction notes,
         *  the only step the reset dialog offers separately. Callers must already have shown the
         *  consequence dialog. When {@code silent} is true the "Refreshing…" status is suppressed —
         *  used by the background ContentObserver so incoming-SMS updates don't flash status. */
        void refresh(boolean hard, boolean alsoNotes, boolean silent) {
            refresh(hard, alsoNotes, silent, false);
        }

        void refresh(boolean hard, boolean alsoNotes, boolean silent, boolean reRead) {
            refresh(hard, alsoNotes, silent, reRead, false);
        }

        private void refresh(boolean hard, boolean alsoNotes, boolean silent, boolean reRead,
                boolean usePreparedBalances) {
            if (!silent) {
                HistoryWarmup.cancelWarm();
                historyWarmPending = true;
            }
            if (refreshing) {
                // A scan is already running: remember the request so the moment it completes we
                // scan again and pick up whatever arrived while the first pass was in flight. A
                // queued hard reset — and the notes deletion it offers — must not fold into a
                // soft pass, so its own flags are kept and replayed together.
                refreshAgain = true;
                pendingHard |= hard;
                pendingNotes |= alsoNotes;
                pendingReRead |= reRead;
                pendingVisible |= !silent && !hard;
                if (!silent && !hard) {
                    refreshVisible = true;
                    beginSpin();
                    if (dashboard != null) dashboard.render();
                }
                return;
            }
            pendingHard = pendingNotes = pendingReRead = false;
            pendingVisible = false;
            // Cleared here rather than only on the granted path below: a request that arrived while
            // this one was in flight has now been folded into it, so leaving the flag set would make
            // the first refresh after permission is granted run the whole inbox a second time.
            refreshAgain = false;
            // Explicit refreshes own the indicator. Automatic reloads keep usable saved content
            // quiet; a cold start may show progress once the worker confirms there is no saved data.
            refreshVisible = !silent && !hard;
            if (refreshVisible) spinForAutoRefresh();
            if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
                // Without SMS access the saved store is all that is left, and it is the app's only
                // remaining record of the user's balances — so show it rather than an empty
                // dashboard, and let the strip say the numbers are as of their last scan. Read off
                // the main thread like every other load: it decrypts and parses the whole store.
                refreshing = true;
                if (dashboard != null) dashboard.render();
                if (hard) showProgress(getString(R.string.reset_progress));
                new Thread(() -> {
                    final Context app = MainActivity.this.getApplicationContext();
                    // Never discard data when the promised inbox rebuild cannot even start.
                    final LinkedHashMap<String, Bank> saved;
                    try {
                        saved = BalanceData.read(app);
                    } catch (Exception e) {
                        android.util.Log.w("Balance", "saved balances unreadable", e);
                        post(() -> {
                            dismissProgress();
                            applySaved(!banks.isEmpty() ? new LinkedHashMap<>(banks)
                                : new LinkedHashMap<>(), app,
                                getString(R.string.status_sms_unreadable));
                            finishQueuedRefresh(silent);
                        });
                        return;
                    }
                    // Nothing stored yet (a fresh install, or a reset): the empty card wants the
                    // plain "permission is needed" wording, and there is no strip to explain it.
                    post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        dismissProgress();
                        if (hard) toast(R.string.toast_reset_failed);
                        applySaved(saved, app, saved.isEmpty()
                            ? getString(R.string.cash_dashboard_bank_permission)
                            : getString(R.string.cash_dashboard_bank_saved));
                        finishQueuedRefresh(silent);
                    });
                }).start();
                return;
            }
            refreshing = true;
            if (!silent) {
                status = getString(R.string.status_refreshing);
                invalidate();
            }
            if (dashboard != null) dashboard.render();
            String statusNoSms = getString(R.string.status_no_sms_found);
            String updatedNow = getString(R.string.scan_inbox_checked);
            final WorkProgress refreshProgress = hard || reRead ? dialogProgress() : null;
            final boolean hydrateInitial = !hard && banks.isEmpty();
            final OnboardingScan preparation = OnboardingScan.current();
            if (hard) showProgress(getString(R.string.reset_progress));
            else if (reRead) showProgress(getString(R.string.scan_reread_action));
            new Thread(() -> {
                final Context app = MainActivity.this.getApplicationContext();
                ScanSupportDetails.Stage preparationStage = ScanSupportDetails.Stage.PREPARING;
                ScanFailure.begin();
                try {
                    ScanFailure.at(Operation.DASHBOARD_AWAIT_BALANCES);
                    OnboardingScan.PreparedBalances prepared = preparation != null
                        && usePreparedBalances ? preparation.awaitBalances() : null;
                    boolean alreadyScanned = prepared != null && prepared.outcome.succeeded();
                    // A prepared dashboard snapshot can display while history holds the store.
                    // Finish both passes before doing anything that writes or resets the store.
                    ScanFailure.at(Operation.DASHBOARD_AWAIT_HISTORY);
                    if (!alreadyScanned && preparation != null) preparation.awaitHistory();
                    if (hard) {
                        preparationStage = ScanSupportDetails.Stage.WRITING_DATA;
                        ScanFailure.at(Operation.DASHBOARD_RESET_PROGRESS);
                        if (refreshProgress != null)
                            refreshProgress.stage(R.string.reset_progress);
                        ScanFailure.at(Operation.DASHBOARD_RESET);
                        BalanceData.reset(app, alsoNotes);
                    }
                    preparationStage = ScanSupportDetails.Stage.READING_DATA;
                    ScanFailure.at(Operation.DASHBOARD_READ_BALANCES);
                    LinkedHashMap<String, Bank> saved = alreadyScanned ? prepared.saved
                        : BalanceData.read(app);
                    // Finish any one-time exclusion lookup on this worker before posting the
                    // saved dashboard. The scan below may hold the generation lock for seconds.
                    if (!alreadyScanned) BalanceData.prepareExclusions(app);
                    if (hydrateInitial && !alreadyScanned) {
                        ScanFailure.at(Operation.DASHBOARD_POST_SAVED);
                        final LinkedHashMap<String, Bank> initial = new LinkedHashMap<>(saved);
                        post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (!initial.isEmpty()) {
                                savedBanks.clear();
                                savedBanks.putAll(initial);
                                updateDisplayedBanks(app);
                                recalcTotal();
                                status = getString(R.string.status_loaded_from_saved);
                                updateSmsBanner();
                            } else if (silent) {
                                refreshVisible = true;
                                spinForAutoRefresh();
                            }
                            if (dashboard != null) dashboard.render();
                        });
                    }
                    preparationStage = ScanSupportDetails.Stage.PREPARING;
                    BalanceData.ScanOutcome outcome;
                    if (alreadyScanned) {
                        outcome = prepared.outcome;
                    } else {
                        ScanFailure.at(Operation.DASHBOARD_WAIT_REFRESH);
                        java.util.concurrent.CountDownLatch started = refreshGateStarted;
                        java.util.concurrent.CountDownLatch release = refreshGateRelease;
                        if (started != null && release != null) {
                            started.countDown();
                            release.await();
                        }
                        ScanFailure.at(reRead ? Operation.DASHBOARD_REREAD : Operation.DASHBOARD_SCAN_BALANCES);
                        outcome = reRead
                            ? BalanceData.reReadBankMessages(app, saved, refreshProgress)
                            : BalanceData.scanSmsOutcome(app, saved, refreshProgress);
                    }
                    // Completion covers both projections promised by reset, not just balances.
                    if (hard && outcome.succeeded()) {
                        ScanFailure.at(Operation.DASHBOARD_SCAN_HISTORY);
                        outcome = BalanceData.scanHistoryOutcome(app, refreshProgress)
                            .fromHistoryPass(outcome.changed);
                    }
                    ScanFailure.at(Operation.DASHBOARD_POST_RESULT);
                    final BalanceData.ScanOutcome finished = outcome;
                    post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (alreadyScanned && !preparation.inboxUnchanged(prepared))
                            refreshAgain = true;
                        if (preparation != null) preparation.release();
                        dismissProgress();
                        // A reset also wipes commitments: drop the cached card summary so the next
                        // frame reloads it instead of showing the deleted series until reopen.
                        if (hard) invalidateCommitmentSummary(true);
                        applySaved(saved, app, finished.succeeded()
                            ? (saved.isEmpty() ? statusNoSms + " · " + updatedNow : updatedNow)
                            : scanFailureStatus(finished, !saved.isEmpty()));
                        if (hard) toast(finished.succeeded()
                            ? R.string.toast_reset_done : R.string.toast_reset_failed);
                        else if (reRead && finished.succeeded()) toast(R.string.scan_reread_done);
                        finishQueuedRefresh(silent);
                    });
                } catch (Exception e) {
                    ScanFailure.caught(e);
                    android.util.Log.w("Balance", "refresh failed", e);
                    ScanSupportDetails.Attempt failure = new ScanSupportDetails.Attempt(
                        app, ScanSupportDetails.Pass.BALANCE);
                    if (hard || reRead) failure.mode(true);
                    failure.stage(preparationStage);
                    failure.finish(new BalanceData.ScanOutcome(BalanceData.ScanOutcome.Status.SAVE_ERROR, 0));
                    LinkedHashMap<String, Bank> fallback = new LinkedHashMap<>();
                    try {
                        ScanFailure.at(Operation.DASHBOARD_READ_FALLBACK);
                        fallback = BalanceData.read(app);
                    } catch (Exception unreadable) {
                        ScanFailure.caught(unreadable);
                        android.util.Log.w("Balance", "saved balances unreadable", unreadable);
                    }
                    final LinkedHashMap<String, Bank> saved2 = fallback;
                    post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (preparation != null) preparation.release();
                        dismissProgress();
                        if (hard) invalidateCommitmentSummary(true);
                        // A transient read failure must not discard already usable balances.
                        LinkedHashMap<String, Bank> visible = saved2.isEmpty() && !hard
                            && !banks.isEmpty() ? new LinkedHashMap<>(banks) : saved2;
                        applySaved(visible, app, withSavedBalanceStatus(
                            getString(R.string.scan_failed_balances), !visible.isEmpty()));
                        if (hard) toast(R.string.toast_reset_failed);
                        finishQueuedRefresh(silent);
                    });
                } finally {
                    ScanFailure.clear();
                }
            }).start();
        }

        private String scanFailureStatus(BalanceData.ScanOutcome outcome, boolean hasBalances) {
            String pass = getString(outcome.historyPass
                ? R.string.scan_failed_history : R.string.scan_failed_balances);
            int reason = switch (outcome.status) {
                case NO_ACCESS -> R.string.scan_failure_access;
                case PROVIDER_ERROR -> R.string.scan_failure_read_or_process;
                case SAVE_ERROR -> R.string.scan_failure_local_data;
                case SOURCE_ERROR -> R.string.scan_failure_source_messages;
                case SCRATCH_ERROR -> R.string.scan_failure_scratch;
                case BUSY -> R.string.scan_failure_busy;
                case SUCCESS -> throw new IllegalArgumentException("Successful scan");
            };
            String message = pass + " · " + getString(reason);
            return withSavedBalanceStatus(message, hasBalances && !outcome.historyPass);
        }

        private String withSavedBalanceStatus(String message, boolean hasBalances) {
            return hasBalances ? message + " · " + getString(R.string.scan_showing_saved_balances)
                : message;
        }

        private void finishQueuedRefresh(boolean silent) {
            if (refreshAgain && !isFinishing() && !isDestroyed())
                refresh(pendingHard, pendingNotes, silent && !pendingVisible,
                    pendingReRead && !pendingHard);
            else warmHistoryWhenIdle();
        }

        void value(Canvas c, long n, float x, float baseline, float width,
                   float size, Paint.Align align, boolean strikethrough) {
            if (hidden) {
                text(c, "\u2022\u2022\u2022\u2022\u2022\u2022", x, baseline, size, fg, align);
                return;
            }
            String number = CurrencyHelper.amount(MainActivity.this, n);
            float current = size;
            while (current > 10 && measureAmount(number, current) > width) current -= 1;
            amountText(c, number, x, baseline, current, accent, align);
            text(c, CurrencyHelper.label(MainActivity.this), x, baseline + 19, 11, muted, align);
            if (strikethrough) {
                float numW = measureAmount(number, current);
                float lineX1 = align == Paint.Align.RIGHT ? x - numW : x;
                float lineX2 = align == Paint.Align.RIGHT ? x : x + numW;
                p.setColor(muted);
                p.setStrokeWidth(2f);
                c.drawLine(lineX1, baseline - 5, lineX2, baseline - 5, p);
            }
        }

        void value(Canvas c, long n, float x, float baseline, float width,
                   float size, Paint.Align align) {
            value(c, n, x, baseline, width, size, align, accent);
        }

        /** Same as {@link #value(Canvas, long, float, float, float, float, Paint.Align)} but with the
         *  amount in a chosen color (used to dim stale balances in muted). */
        void value(Canvas c, long n, float x, float baseline, float width,
                   float size, Paint.Align align, int color) {
            if (hidden) {
                text(c, "\u2022\u2022\u2022\u2022\u2022\u2022", x, baseline, size, fg, align);
                return;
            }
            String number = CurrencyHelper.amount(MainActivity.this, n);
            float current = size;
            while (current > 10 && measureAmount(number, current) > width) current -= 1;
            amountText(c, number, x, baseline, current, color, align);
            text(c, CurrencyHelper.label(MainActivity.this), x, baseline + 19, 11, muted, align);
        }

        void totalValue(Canvas c, float x, float baseline, float width, boolean rtl) {
            Paint.Align anchor = rtl ? Paint.Align.RIGHT : Paint.Align.LEFT;
            if (hidden) {
                text(c, "\u2022\u2022\u2022\u2022\u2022\u2022", x, baseline, 34, fg, anchor);
                return;
            }
            String number = totalAmountText();
            String unit = CurrencyHelper.label(MainActivity.this);
            float unitSize = 13, unitGap = 10, unitWidth = measure(unit, unitSize);
            float current = 34;
            while (current > 16 && measureAmount(number, current) + unitGap + unitWidth > width) current -= 1;
            float numberWidth = measureAmount(number, current);
            amountText(c, number, x, baseline, current, fg, anchor);
            float unitX = rtl ? x - numberWidth - unitGap : x + numberWidth + unitGap;
            text(c, unit, unitX, baseline - 2, unitSize, muted, anchor);
        }

        float measure(String value, float size) {
            p.setTextSize(size * fs);
            return p.measureText(value);
        }

        /** Measures an amount figure in the amount paint, which is the paint that draws it. */
        float measureAmount(String value, float size) {
            a.setTextSize(size * fs);
            return a.measureText(value);
        }

        /** Which card line the stale pill goes on: 1 after the name, 2 below it, 0 when even
         *  the second line would crowd the amount column. Pure geometry, so tests pin it. */
        static int staleBadgeLine(boolean ltr, float nameEdge, float nameWidth, float pillWidth,
                                  float guardX, boolean secondLineFree) {
            if (ltr) {
                if (nameEdge + nameWidth + 8 + pillWidth <= guardX) return 1;
                if (secondLineFree && nameEdge + pillWidth <= guardX) return 2;
            } else {
                if (nameEdge - nameWidth - 8 - pillWidth >= guardX) return 1;
                if (secondLineFree && nameEdge - pillWidth >= guardX) return 2;
            }
            return 0;
        }

        /** A small muted pill showing how many days old the balance is: after the bank name
         *  when it fits, otherwise on the free second line below it. Skipped only when even
         *  that would crowd the amount column; the muted amount still carries the freshness
         *  on its own. Muted, not amber: staleness is metadata, while amber stays reserved
         *  for things needing action. */
        void drawStaleBadge(Canvas c, String nameShown, float nameX, float yy,
                            Paint.Align nameAlign, int staleDays, float guardX,
                            boolean secondLineFree) {
            String txt = getResources().getQuantityString(R.plurals.stale_days, staleDays, staleDays);
            float tx = 11, h = 18, pw = measure(txt, tx) + 12;
            float nameWidth = measure(nameShown, 17);
            int line = staleBadgeLine(nameAlign == Paint.Align.LEFT, nameX, nameWidth, pw, guardX,
                secondLineFree);
            if (line == 0) return;
            float x;
            if (nameAlign == Paint.Align.LEFT) {
                x = line == 1 ? nameX + nameWidth + 8 : nameX;
            } else {
                x = line == 1 ? nameX - nameWidth - 8 - pw : nameX - pw;
            }
            float y = yy + (line == 1 ? 21 : 45);
            roundStroke(c, x, y, x + pw, y + h, h / 2, 1f, muted);
            text(c, txt, x + 6, y + 12, tx, muted, Paint.Align.LEFT);
        }

        String fit(String value, float size, float max) {
            p.setTextSize(size * fs);
            if (p.measureText(value) <= max) return value;
            String s = value;
            while (s.length() > 1 && p.measureText(s + "\u2026") > max)
                s = s.substring(0, s.length() - 1);
            return s + "\u2026";
        }

        void text(Canvas c, String s, float x, float y, float size,
                  int color, Paint.Align align) {
            p.setTextSize(size * fs);
            p.setColor(color);
            p.setTextAlign(align);
            c.drawText(s, x, y, p);
        }

        /** Same as {@link #text} but in the amount-figure paint. */
        void amountText(Canvas c, String s, float x, float y, float size,
                        int color, Paint.Align align) {
            a.setTextSize(size * fs);
            a.setColor(color);
            a.setTextAlign(align);
            c.drawText(s, x, y, a);
        }

        void round(Canvas c, float l, float t, float r, float b,
                   float rad, int color) {
            p.setColor(color);
            c.drawRoundRect(new RectF(l, t, r, b), rad, rad, p);
        }

        /** A thin outline around a rounded rect; restores the shared paint to fill afterwards. */
        void roundStroke(Canvas c, float l, float t, float r, float b,
                         float rad, float width, int color) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(width);
            p.setColor(color);
            c.drawRoundRect(new RectF(l, t, r, b), rad, rad, p);
            p.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            boolean rtl = isRtl();
            int top = insetsTop, bottom = insetsBottom;
            if (top == 0 && bottom == 0 && android.os.Build.VERSION.SDK_INT >= 23
                    && getRootWindowInsets() != null) {
                top = getRootWindowInsets().getSystemWindowInsetTop();
                bottom = getRootWindowInsets().getSystemWindowInsetBottom();
            }
            c.save();
            c.translate(0, top);
            c.scale(d, d);
            int w = (int) (getWidth() / d);
            c.drawColor(bg);

            Paint.Align edgeAlign = rtl ? Paint.Align.RIGHT : Paint.Align.LEFT;
            float edgeX = rtl ? w - 32 : 32;
            text(c, getString(R.string.app_name), edgeX, 58, 25, fg, edgeAlign);
            text(c, fit(getString(R.string.subtitle_offline_bank_balances), 14, w - 64), edgeX, 86, 14, muted, edgeAlign);

            drawLockIcon(c, LockManager.isEnabled(MainActivity.this) ? active : accent);

            round(c, 24, DashboardLayout.TOTAL_TOP, w - 24, DashboardLayout.TOTAL_BOTTOM, 28, panel);
            float totalLabelX = rtl ? w - 48 : 48;
            text(c, getString(R.string.total_balance_label), totalLabelX, 156, 13, muted, edgeAlign);
            if (totalIsEmpty()) {
                // No counts yet — or nothing counts anymore (every account excluded): a dash, not
                // a literal zero, so a fresh install or an all-excluded state never reads as a
                // real zero-rial balance.
                text(c, getString(R.string.total_empty_value), totalLabelX, 208, 34, fg, edgeAlign);
            } else {
                totalValue(c, totalLabelX, 208, w - 150, rtl);
            }
            text(c, getString(R.string.total_history_hint), w / 2f, 253, 11, muted, Paint.Align.CENTER);
            RectF eyeRect = rtl ? new RectF(45, 147, 75, 165) : new RectF(w - 75, 147, w - 45, 165);
            float eyeCenterX = rtl ? 60 : w - 60;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.5f);
            p.setColor(autoHide ? active : accent);
            c.drawOval(eyeRect, p);
            p.setStyle(Paint.Style.FILL);
            p.setColor(autoHide ? active : accent);
            c.drawCircle(eyeCenterX, 156, 5, p);
            if (hidden) {
                p.setColor(autoHide ? active : accent);
                p.setStrokeWidth(2.5f);
                if (rtl) c.drawLine(43, 142, 77, 170, p);
                else c.drawLine(w - 77, 142, w - 43, 170, p);
            }

            if (commitmentsCard) drawCommitmentsCard(c, w, rtl);
            if (smsBanner) drawSmsBanner(c, w, rtl);

            float sectionHeaderY = DashboardLayout.sectionHeaderY(smsBanner, commitmentsCard);
            float banksHeaderX = rtl ? w - 28 : 28;
            text(c, getString(R.string.section_banks), banksHeaderX, sectionHeaderY, 22, fg, edgeAlign);
            float sortX = rtl ? 28 : w - 28;
            Paint.Align sortAlign = rtl ? Paint.Align.LEFT : Paint.Align.RIGHT;
            text(c, sortLabel(), sortX, sectionHeaderY, 14, accent, sortAlign);

            float by = (getHeight() - top - bottom) / d - 32;
            float listTop = DashboardLayout.listTop(smsBanner, commitmentsCard);
            c.save();
            c.clipRect(0, listTop, w, by - 42);
            float y = listTop - scrollY;
            if (banks.isEmpty()) {
                round(c, 24, y, w - 24, y + 96, 22, panel);
                float statusX = rtl ? w - 48 : 48;
                text(c, fit(status, 15, w - 96), statusX, y + 56, 15, muted, edgeAlign);
            } else {
                float valueWidth = Math.min(150, Math.max(115, w * .38f));
                float valueLeft = w - 60 - valueWidth;
                float badgeX = rtl ? w - 55 : 55;
                float nameX = rtl ? w - 88 : 88;
                float valueX = rtl ? 60 : w - 60;
                float menuX = rtl ? 36 : w - 36;
                Paint.Align nameAlign = rtl ? Paint.Align.RIGHT : Paint.Align.LEFT;
                Paint.Align valueAlign = rtl ? Paint.Align.LEFT : Paint.Align.RIGHT;
                for (BankRow row : rows()) {
                    float yy = row.top - scrollY;
                    String displayName = BankRules.displayName(MainActivity.this, row.bankName);
                    String nameShown = fit(displayName, 17, Math.max(40, valueLeft - 100));
                    boolean stale = !row.excluded
                        && BalanceData.isStale(MainActivity.this, row.bank.date);
                    round(c, 24, yy, w - 24, yy + 82, 20, row.excluded ? bg : panel);
                    bankBadge(c, row.bankName, badgeX, yy + 41);
                    p.setColor(muted);
                    for (int dot = -1; dot <= 1; dot++)
                        c.drawCircle(menuX, yy + 41 + dot * 4.5f, 1.8f, p);
                    text(c, nameShown, nameX, yy + 36, 17, row.excluded ? muted : fg, nameAlign);
                    if (stale)
                        drawStaleBadge(c, nameShown, nameX, yy, nameAlign,
                            BalanceData.staleDays(MainActivity.this, row.bank.date),
                            rtl ? w - valueLeft + 4 : valueLeft - 4,
                            // The second card line carries the account number when there is one;
                            // without it the badge drops down there instead of disappearing.
                            row.bank.account == null);
                    if (row.excluded) {
                        value(c, row.amount, valueX, yy + 35, valueWidth, 17, valueAlign, true);
                        String exLabel = getString(R.string.excluded_label);
                        text(c, exLabel, nameX, yy + 68, 11, muted, nameAlign);
                    } else {
                        value(c, row.amount, valueX, yy + 35, valueWidth, 17, valueAlign,
                            stale ? muted : accent);
                        if (row.bank.account != null) {
                            // The mask hides the account number too: it is as identifiable as the
                            // balance itself, so a shoulder-surf must not see either.
                            String accountText = hidden
                                ? "\u2022\u2022\u2022\u2022\u2022\u2022"
                                : getString(R.string.account_label) + " " + faDigits(row.bank.account);
                            text(c, fit(accountText, 12, Math.max(40, valueLeft - 100)), nameX, yy + 60, 12,
                                muted, nameAlign);
                        }
                    }
                }
            }
            c.restore();

            p.setTextSize(13);
            String aboutText = getString(R.string.footer_about);
            String langText = getString(R.string.footer_display);
            String backupText = getString(R.string.footer_data);
            String reportText = getString(R.string.footer_report);
            String sep = "  \u00b7  ";
            float aboutW = measure(aboutText, 13), langW = measure(langText, 13),
                backupW = measure(backupText, 13), reportW = measure(reportText, 13),
                sepW = measure(sep, 13);
            float totalW = aboutW + langW + backupW + reportW + sepW * 3;
            float scale = Math.min(1, (w - 64) / totalW);
            float x0 = (w - totalW * scale) / 2;
            if (!rtl) {
                footerReportStart = x0; text(c, reportText, x0, by + 4, 13 * scale, accent, Paint.Align.LEFT); x0 += reportW * scale; footerReportEnd = x0;
                text(c, sep, x0, by + 4, 13 * scale, muted, Paint.Align.LEFT); x0 += sepW * scale;
                footerBackupStart = x0; text(c, backupText, x0, by + 4, 13 * scale, purple, Paint.Align.LEFT); x0 += backupW * scale; footerBackupEnd = x0;
                text(c, sep, x0, by + 4, 13 * scale, muted, Paint.Align.LEFT); x0 += sepW * scale;
                footerLangStart = x0; text(c, langText, x0, by + 4, 13 * scale, purple, Paint.Align.LEFT); x0 += langW * scale; footerLangEnd = x0;
                text(c, sep, x0, by + 4, 13 * scale, muted, Paint.Align.LEFT); x0 += sepW * scale;
                footerAboutStart = x0; text(c, aboutText, x0, by + 4, 13 * scale, purple, Paint.Align.LEFT); x0 += aboutW * scale; footerAboutEnd = x0;
            } else {
                footerAboutStart = x0; text(c, aboutText, x0, by + 4, 13 * scale, purple, Paint.Align.LEFT); x0 += aboutW * scale; footerAboutEnd = x0;
                text(c, sep, x0, by + 4, 13 * scale, muted, Paint.Align.LEFT); x0 += sepW * scale;
                footerLangStart = x0; text(c, langText, x0, by + 4, 13 * scale, purple, Paint.Align.LEFT); x0 += langW * scale; footerLangEnd = x0;
                text(c, sep, x0, by + 4, 13 * scale, muted, Paint.Align.LEFT); x0 += sepW * scale;
                footerBackupStart = x0; text(c, backupText, x0, by + 4, 13 * scale, purple, Paint.Align.LEFT); x0 += backupW * scale; footerBackupEnd = x0;
                text(c, sep, x0, by + 4, 13 * scale, muted, Paint.Align.LEFT); x0 += sepW * scale;
                footerReportStart = x0; text(c, reportText, x0, by + 4, 13 * scale, accent, Paint.Align.LEFT); x0 += reportW * scale; footerReportEnd = x0;
            }
            footerY = by;
            if (indicatorVisible) drawPullIndicator(c, w);
            String summary = announce();
            if (!summary.equals(getContentDescription())) setContentDescription(summary);
            c.restore();
        }

        /** The strip that explains why the balances on screen may be old. It is drawn in the gap
         *  between the total card and the banks section, in the same warning colours as the per-row
         *  stale badge, and the text carries the action because the whole strip is the tap target. */
        void drawSmsBanner(Canvas c, int w, boolean rtl) {
            float top = DashboardLayout.bannerTop(commitmentsCard);
            float bottom = top + DashboardLayout.BANNER_H;
            round(c, 24, top, w - 24, bottom, 16, warn_bg);
            roundStroke(c, 24, top, w - 24, bottom, 16, 1.2f, warn);
            float textX = rtl ? w - 40 : 40;
            Paint.Align align = rtl ? Paint.Align.RIGHT : Paint.Align.LEFT;
            float max = w - 80;
            text(c, fit(getString(R.string.banner_stale_title), 13, max), textX, top + 22, 13, warn, align);
            text(c, fit(getString(R.string.banner_stale_action), 12, max), textX, top + 40, 12, warn, align);
        }

        /** Optional, compact commitment summary below the balance card. It is deliberately a
         *  separate card and keeps payable/receivable separate: those are obligations in opposite
         *  directions and must never look like one net balance. */
        void drawCommitmentsCard(Canvas c, int w, boolean rtl) {
            float top = DashboardLayout.COMMITMENTS_TOP;
            round(c, 24, top, w - 24, top + DashboardLayout.COMMITMENTS_H, 18, panel);
            float left = 48;
            float right = w - 48;
            float middle = w / 2f;
            float gutter = 10;
            float leftWidth = middle - gutter - left;
            float rightWidth = right - middle - gutter;
            float leftCenter = left + leftWidth / 2f;
            float rightCenter = middle + gutter + rightWidth / 2f;
            float payCenter = rtl ? rightCenter : leftCenter;
            float receiveCenter = rtl ? leftCenter : rightCenter;
            float columnWidth = Math.min(leftWidth, rightWidth);
            text(c, getString(R.string.commitments_card_title, commitmentMonthLabel()),
                middle, top + 22, 14, fg, Paint.Align.CENTER);
            if (!commitmentSummaryLoaded) {
                // The summary may still be loading on a worker (see ensureCommitmentSummary):
                // draw the empty state meanwhile rather than blocking the frame on the store.
                ensureCommitmentSummary();
                if (!commitmentSummaryLoaded) {
                    Paint.Align align = rtl ? Paint.Align.RIGHT : Paint.Align.LEFT;
                    float x = rtl ? right : left;
                    text(c, fit(getString(R.string.commitments_card_empty), 11, w - 96),
                        x, top + 43, 11, muted, align);
                    text(c, fit(getString(R.string.commitments_card_empty_action), 10, w - 96),
                        x, top + 61, 10, muted, align);
                    return;
                }
            } else if (commitmentSummaryStale) {
                // A reload is due (resume, edit, restore): kick it off but keep drawing the
                // last summary, so the card never flashes empty on the way back.
                ensureCommitmentSummary();
            }
            DashboardCommitments summary = commitmentSummary;
            if (!hasCommitments) {
                Paint.Align emptyAlign = rtl ? Paint.Align.RIGHT : Paint.Align.LEFT;
                float emptyX = rtl ? right : left;
                text(c, fit(getString(R.string.commitments_card_empty), 11, w - 96),
                    emptyX, top + 43, 11, muted, emptyAlign);
                text(c, fit(getString(R.string.commitments_card_empty_action), 10, w - 96),
                    emptyX, top + 61, 11, muted, emptyAlign);
                return;
            }
            p.setColor(muted);
            p.setStrokeWidth(1);
            c.drawLine(middle, top + 31, middle, top + DashboardLayout.COMMITMENTS_H - 11, p);
            text(c, fit(getString(R.string.commitments_remaining_payable), 10, columnWidth),
                payCenter, top + 41, 10, muted, Paint.Align.CENTER);
            text(c, fit(getString(R.string.commitments_remaining_receivable), 10, columnWidth),
                receiveCenter, top + 41, 10, muted, Paint.Align.CENTER);
            text(c, fit(hidden ? "••••••" : displayAmount(summary.remainingPay()), 11, columnWidth),
                payCenter, top + 60, 11, resColor(R.color.negative), Paint.Align.CENTER);
            text(c, fit(hidden ? "••••••" : displayAmount(summary.remainingReceive()), 11, columnWidth),
                receiveCenter, top + 60, 11, accent, Paint.Align.CENTER);
        }

        String commitmentMonthLabel() {
            boolean iran = RegionHelper.isIran(MainActivity.this);
            boolean persian = LocaleHelper.isPersian(MainActivity.this);
            int[] civil = Commitment.civilDay(System.currentTimeMillis(),
                iran ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN);
            String year = persian ? faDigits(String.valueOf(civil[0])) : String.valueOf(civil[0]);
            return CalDate.monthName(civil[1], iran, persian) + " " + year;
        }

        String displayAmount(BigInteger rial) {
            return commitmentMagnitude(rial) + " "
                + CurrencyHelper.label(MainActivity.this);
        }

        /** The pull-to-refresh arrow: a small chip with a circular arrow that follows the finger down
         *  while rotated by how far the pull has gone, then spins on release. Drawn last, on top.
         *  It scales in softly with the fade so it swells out of the background instead of popping in
         *  at full size the instant the finger first moves. */
        void drawPullIndicator(Canvas c, int w) {
            if (pullFade <= 0.02f) return;
            float cx = w / 2f, cy = 58f + pullShift;
            float pop = 0.62f + 0.38f * Math.min(1, pullFade);
            int alpha = (int) (255 * Math.min(1, pullFade));
            p.setStyle(Paint.Style.FILL);
            p.setColor(bg);
            p.setAlpha(alpha);
            c.drawCircle(cx, cy, 17 * pop, p);
            p.setColor(accent);
            c.save();
            c.translate(cx, cy);
            c.scale(pop, pop);
            c.rotate(spinAngle);
            float g = 8.5f;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2.2f);
            p.setStrokeCap(Paint.Cap.ROUND);
            Path ring = new Path();
            ring.addArc(new RectF(-g, -g, g, g), -90, 300);
            c.drawPath(ring, p);
            // Arrowhead at the open end of the ring: a filled triangle whose base straddles the ring
            // end and whose apex points along the direction of travel, big enough to cover the round
            // stroke cap so the head reads as a crisp arrow instead of a lumpy dot.
            float endAng = 210f;                             // the ring's open end
            float ta = (float) Math.toRadians(endAng);
            float dir = (float) Math.toRadians(endAng + 90f);
            float perp = (float) Math.toRadians(endAng + 180f);
            float bx = g * (float) Math.cos(ta), by = g * (float) Math.sin(ta);
            float px = bx * 0.86f, py = by * 0.86f;
            float len = 5.2f, halfW = 3.4f;
            Path head = new Path();
            head.moveTo((float) (px + len * Math.cos(dir)), (float) (py + len * Math.sin(dir)));
            head.lineTo((float) (bx + halfW * Math.cos(perp)), (float) (by + halfW * Math.sin(perp)));
            head.lineTo((float) (bx - halfW * Math.cos(perp)), (float) (by - halfW * Math.sin(perp)));
            head.close();
            p.setStyle(Paint.Style.FILL);
            p.setStrokeWidth(0);
            c.drawPath(head, p);
            c.restore();
            p.setAlpha(255);
            p.setStrokeCap(Paint.Cap.BUTT);
        }

        /** Uses the canonical (English) name so a bank's badge stays stable across languages: the bank's
         *  brand icon when one is available, otherwise the colored square with the bank's initials. */
        void bankBadge(Canvas c, String canonicalName, float x, float centerY) {
            int iconRes = BankIcon.iconFor(canonicalName);
            if (iconRes != 0) {
                Drawable icon = getResources().getDrawable(iconRes, getTheme());
                icon.setBounds((int) (x - 16), (int) (centerY - 16), (int) (x + 16), (int) (centerY + 16));
                icon.draw(c);
                return;
            }
            int color = BankBadge.colorFor(canonicalName);
            round(c, x - 18, centerY - 18, x + 18, centerY + 18, 12, color);
            text(c, BankBadge.initials(canonicalName), x, centerY + 5, 11, Color.WHITE, Paint.Align.CENTER);
        }

        /** Account numbers and other plain numerals follow the app language's digit rules, matching
         *  how {@link BalanceData#toman} formats amounts. */
        String faDigits(String s) {
            return LocaleHelper.isPersian(MainActivity.this)
                ? HistoryActivity.faDigitsString(s) : s;
        }

        /** One card row in the bank list. Every bank entry — whether a one-account bank or a single
         *  account of a multi-account bank — is its own flat card, so accounts read exactly like
         *  separate banks. Geometry is in dp measured from the top of the dashboard, offset by the
         *  scroll, so a row's screen position is {@code row.top - scrollY}. */
        private static final class BankRow {
            static final int SINGLE = 0;
            final int kind;
            final Bank bank;
            final String bankName;
            final String key;
            final long amount;
            final boolean excluded;
            final float top, height;
            BankRow(int kind, Bank bank, String bankName, String key, long amount, boolean excluded,
                    float top, float height) {
                this.kind = kind;
                this.bank = bank;
                this.bankName = bankName;
                this.key = key;
                this.amount = amount;
                this.excluded = excluded;
                this.top = top;
                this.height = height;
            }
        }

        /** Lays out the bank cards: one full card per bank entry — a one-account bank contributes a
         *  single card, a multi-account bank one card per account, with no aggregate header. Every
         *  card is drawn and hit-tested identically, so an account behaves like a bank of its own.
         *  Re-derived on every call (the lists are tiny) so drawing and touch always agree. */
        java.util.List<BankRow> rows() {
            java.util.List<BankRow> out = new java.util.ArrayList<>();
            float top = DashboardLayout.listTop(smsBanner, commitmentsCard);
            float cursor = top;
            for (java.util.List<Bank> block : BalanceData.groupedForDisplay(banks, excluded, sortMode)) {
                for (Bank b : block) {
                    String key = BalanceData.storageKey(b.name, b.account);
                    out.add(new BankRow(BankRow.SINGLE, b, b.name, key, b.amount,
                        BalanceData.isExcluded(excluded, key), cursor, 82));
                    cursor += 96;
                }
            }
            bankListHeight = cursor - top;
            return out;
        }

        /** Maps a y position in bank-section space (already including any scroll offset) to the card
         *  row it lands on, or {@code null} when it falls into the gap between cards. */
        BankRow rowAt(float y) {
            for (BankRow r : rows())
                if (y >= r.top && y < r.top + r.height) return r;
            return null;
        }

        /** The compact sort button label shown next to the "Banks" header; the arrow shows direction,
         *  so re-tapping the sort dialog's matching option reads as reversing that direction. */
        String sortLabel() {
            switch (sortMode) {
                case BalanceData.SORT_BALANCE_HIGH:
                    return getString(R.string.sort_label_balance) + " \u2193";
                case BalanceData.SORT_BALANCE_LOW:
                    return getString(R.string.sort_label_balance) + " \u2191";
                case BalanceData.SORT_DATE_RECENT:
                    return getString(R.string.sort_label_date) + " \u2193";
                case BalanceData.SORT_DATE_OLDEST:
                    return getString(R.string.sort_label_date) + " \u2191";
                default:
                    return getString(R.string.action_sort);
            }
        }

        /** Draws the lock icon at the top-right corner of the app bar. */
        void drawLockIcon(Canvas c, int color) {
            float cx = lockCx();
            float cy = 54;
            if (lockIcon == null) {
                lockIcon = getContext().getDrawable(R.drawable.ic_lock).mutate();
            }
            lockIcon.setTint(color);
            int half = 12;
            lockIcon.setBounds((int) (cx - half), (int) (cy - half), (int) (cx + half), (int) (cy + half));
            lockIcon.draw(c);
        }

        float lockCx() {
            return isRtl() ? 40 : getWidth() / d - 40;
        }

        /** The centre of the eye/mask toggle in the balance card (top-right, mirrored in RTL). */
        float eyeCx() {
            return isRtl() ? 60 : getWidth() / d - 60;
        }

        private boolean iconHit(float x, float y, float cx) {
            return y >= 28 && y <= 80 && Math.abs(x - cx) <= 24;
        }

        /** A generous target around the eye: the glyph itself is small, so allow a wider band
         *  inside the balance card and a little slack on the inner (non-edge) side. */
        boolean eyeHit(float x, float y) {
            boolean rtl = isRtl();
            if (y < 135 || y > 185) return false;
            float cx = eyeCx();
            return rtl ? (x >= cx - 15 && x <= cx + 30) : (x >= cx - 30 && x <= cx + 15);
        }

        /** The app-bar control under a tap: lock, eye (mask), or nothing, each with its own 24dp
         *  hit radius so the two never overlap. */
        int iconId(float x, float y) {
            if (iconHit(x, y, lockCx())) return ICON_LOCK;
            if (eyeHit(x, y)) return ICON_EYE;
            return ICON_NONE;
        }

        /** Picks a sort. Selecting the active category again reverses its direction, which the dialog
         *  rows communicate explicitly ("… — tap again to reverse"). Excluded banks stay at the bottom
         *  of the list in every mode. */
        void showSortDialog() {
            boolean balHigh = sortMode == BalanceData.SORT_BALANCE_HIGH;
            boolean balLow = sortMode == BalanceData.SORT_BALANCE_LOW;
            boolean dateRecent = sortMode == BalanceData.SORT_DATE_RECENT;
            boolean dateOldest = sortMode == BalanceData.SORT_DATE_OLDEST;
            String balanceLabel = balHigh ? getString(R.string.sort_balance_high_reverse)
                : balLow ? getString(R.string.sort_balance_low_reverse)
                : getString(R.string.sort_balance_prompt);
            String dateLabel = dateRecent ? getString(R.string.sort_date_recent_reverse)
                : dateOldest ? getString(R.string.sort_date_oldest_reverse)
                : getString(R.string.sort_date_prompt);
            String[] options = { balanceLabel, dateLabel };
            showDialog(new android.app.AlertDialog.Builder(MainActivity.this)
                .setTitle(getString(R.string.sort_dialog_title))
                .setItems(options, (dialogInterface, which) -> {
                    if (which == 0) sortMode = balHigh ? BalanceData.SORT_BALANCE_LOW
                        : BalanceData.SORT_BALANCE_HIGH;
                    else sortMode = dateRecent ? BalanceData.SORT_DATE_OLDEST
                        : BalanceData.SORT_DATE_RECENT;
                    BalanceData.setSort(MainActivity.this, sortMode);
                    invalidate();
                    if (dashboard != null) dashboard.render();
                })
                .create());
        }

        void copyBalance(String label, long value) {
            copyBalance(label, BigInteger.valueOf(value), false);
        }

        void copyBalance(String label, BigInteger value, boolean exact) {
            if (hidden) {
                Toast.makeText(MainActivity.this, getString(R.string.toast_unmask_to_copy), Toast.LENGTH_SHORT).show();
                return;
            }
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard == null) {
                Toast.makeText(MainActivity.this, getString(R.string.toast_copied_balance, label), Toast.LENGTH_SHORT).show();
                return;
            }
            BigInteger shown = CurrencyHelper.CURRENCY_TOMAN.equals(CurrencyHelper.currency(MainActivity.this))
                ? value.divide(BigInteger.TEN) : value;
            String amount = exact ? CurrencyHelper.exactDisplayValue(MainActivity.this, value)
                .stripTrailingZeros().toPlainString() : shown.toString();
            ClipData clip = ClipData.newPlainText(label, amount);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                android.os.PersistableBundle clipExtras = new android.os.PersistableBundle();
                clipExtras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
                clip.getDescription().setExtras(clipExtras);
            }
            clipboard.setPrimaryClip(clip);
            Toast.makeText(MainActivity.this, getString(R.string.toast_copied_balance, label), Toast.LENGTH_SHORT).show();
            // Sensitive numbers must not linger in the system clipboard (other apps can read it):
            // clear it again once the paste window has passed, unless the user copied something else
            // in the meantime (then that newer clip is left alone).
            if (clearClipRunnable != null) handler.removeCallbacks(clearClipRunnable);
            clearClipRunnable = () -> {
                clearClipRunnable = null;
                try {
                    CharSequence current = clipboard.hasPrimaryClip()
                        && clipboard.getPrimaryClip() != null
                        && clipboard.getPrimaryClip().getItemCount() > 0
                        ? clipboard.getPrimaryClip().getItemAt(0).getText() : null;
                    if (amount.equals(String.valueOf(current))) {
                        if (android.os.Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip();
                        else clipboard.setPrimaryClip(ClipData.newPlainText("", ""));
                    }
                } catch (Exception e) {
                    // On Android 10+ a background process may be denied reading a clip another app
                    // has taken; fail the clear silently rather than crashing.
                    android.util.Log.w("BalanceClip", "clipboard read failed", e);
                }
            };
            handler.postDelayed(clearClipRunnable, CLIP_CLEAR_MS);
        }

        /** Opens the row menu for one entry. {@code key} is that entry's {@code bank|account} storage
         *  key, so exclude/include affects only the tapped account, never its siblings. */
        void showBankMenu(String key, String bankName, long amount) {
            String displayName = BankRules.displayName(MainActivity.this, bankName);
            boolean isExcluded = BalanceData.isExcluded(excluded, key);
            String[] options = {
                getString(isExcluded ? R.string.action_include : R.string.action_exclude),
                getString(R.string.action_copy_balance),
                getString(R.string.figure_title)
            };
            showDialog(new android.app.AlertDialog.Builder(MainActivity.this)
                .setTitle(displayName)
                .setItems(options, (d, which) -> {
                    if (which == 0) {
                        BalanceData.toggleExcluded(MainActivity.this, key);
                        updateDisplayedBanks(MainActivity.this);
                        recalcTotal();
                        invalidate();
                        if (dashboard != null) dashboard.render();
                        BalanceWidgetProvider.push(MainActivity.this);
                        Toast.makeText(MainActivity.this,
                            getString(BalanceData.isExcluded(excluded, key)
                                ? R.string.toast_excluded : R.string.toast_included),
                            Toast.LENGTH_SHORT).show();
                    } else if (which == 1) {
                        copyBalance(displayName, amount);
                    } else {
                        if (hidden || !mainResumed || LockManager.isSessionLocked()) return;
                        Bank bank = banks.get(key);
                        if (bank != null) FigureExplanation.showBalance(MainActivity.this, bank,
                            dialog -> showDialog(dialog), () -> mainResumed && !hidden);
                    }
                })
                .create());
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            boolean rtl = isRtl();
            int top = insetsTop, bottom = insetsBottom;
            if (top == 0 && bottom == 0 && android.os.Build.VERSION.SDK_INT >= 23
                    && getRootWindowInsets() != null) {
                top = getRootWindowInsets().getSystemWindowInsetTop();
                bottom = getRootWindowInsets().getSystemWindowInsetBottom();
            }
            float x = e.getX() / d, y = (e.getY() - top) / d,
                h = (getHeight() - top - bottom) / d;
            if (velocityTracker == null) velocityTracker = VelocityTracker.obtain();
            velocityTracker.addMovement(e);
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                hideIndicator();
                scroller.forceFinished(true);
                velocityTracker.clear();
                lastY = y; downY = y; dragging = false;
                downIcon = iconId(x, y);
                lockArmed = downIcon == ICON_LOCK;
                eyeArmed = downIcon == ICON_EYE;
                totalArmed = downIcon == ICON_NONE
                    && y >= DashboardLayout.TOTAL_TOP && y <= DashboardLayout.TOTAL_BOTTOM;
                lockProbeFired = false;
                eyeProbeFired = false;
                totalProbeFired = false;
                bankArmed = false;
                bankProbeFired = false;
                bankProbeRow = null;
                handler.removeCallbacks(lockLongProbe);
                handler.removeCallbacks(eyeLongProbe);
                handler.removeCallbacks(totalLongProbe);
                handler.removeCallbacks(bankLongProbe);
                if (lockArmed) handler.postDelayed(lockLongProbe, 480);
                else if (eyeArmed) handler.postDelayed(eyeLongProbe, 500);
                else if (totalArmed) handler.postDelayed(totalLongProbe, 500);
                else if (y >= DashboardLayout.listTop(smsBanner, commitmentsCard) && y < byForTouch(h)
                        && (rtl ? x >= 56 : x <= getWidth() / d - 56)) {
                    // On a bank or account row, off the 3-dot menu: a long-press copies that row's
                    // balance, mirroring the total card.
                    BankRow row = rowAt(y + scrollY);
                    if (row != null) {
                        bankProbeRow = row;
                        bankArmed = true;
                        handler.postDelayed(bankLongProbe, 500);
                    }
                }
                return true;
            }
            if (e.getAction() == MotionEvent.ACTION_MOVE) {
                if (scrollY == 0 && y > downY)
                    startPull(y - downY, PULL_TRIGGER);
                if (Math.abs(y - lastY) > 3) {
                    dragging = true;
                    scroller.forceFinished(true);
                    handler.removeCallbacks(lockLongProbe);
                    handler.removeCallbacks(eyeLongProbe);
                    handler.removeCallbacks(totalLongProbe);
                    handler.removeCallbacks(bankLongProbe);
                    lockArmed = false;
                    eyeArmed = false;
                    totalArmed = false;
                    bankArmed = false;
                    bankProbeRow = null;
                    downIcon = ICON_NONE;
                    rows();
                    scrollY = Math.max(0, Math.min(
                        maxScroll(),
                        scrollY + lastY - y));
                    lastY = y;
                    invalidate();
                }
                return true;
            }
            if (e.getAction() == MotionEvent.ACTION_CANCEL) {
                hideIndicator();
                velocityTracker.recycle();
                velocityTracker = null;
                scroller.forceFinished(true);
                // A cancelled gesture must behave like a lift that triggers nothing: drop every
                // pending long-press probe and disarm so nothing fires after the touch is gone.
                handler.removeCallbacks(lockLongProbe);
                handler.removeCallbacks(eyeLongProbe);
                handler.removeCallbacks(totalLongProbe);
                handler.removeCallbacks(bankLongProbe);
                lockProbeFired = false;
                eyeProbeFired = false;
                totalProbeFired = false;
                bankProbeFired = false;
                lockArmed = false;
                eyeArmed = false;
                totalArmed = false;
                bankArmed = false;
                bankProbeRow = null;
                return true;
            }
            if (e.getAction() != MotionEvent.ACTION_UP) return true;
            handler.removeCallbacks(lockLongProbe);
            handler.removeCallbacks(eyeLongProbe);
            handler.removeCallbacks(totalLongProbe);
            handler.removeCallbacks(bankLongProbe);
            if (lockProbeFired) { lockProbeFired = false; lockArmed = false; return true; }
            if (eyeProbeFired) { eyeProbeFired = false; eyeArmed = false; return true; }
            if (totalProbeFired) { totalProbeFired = false; totalArmed = false; return true; }
            if (bankProbeFired) {
                bankProbeFired = false;
                bankArmed = false;
                bankProbeRow = null;
                return true;
            }
            if (dragging) {
                handleDragRelease(downY, y);
                return true;
            }
            if (y > footerY - 20 && y < footerY + 24) {
                if (x >= footerAboutStart - 10 && x <= footerAboutEnd + 10) {
                    startActivity(new Intent(MainActivity.this, AboutActivity.class));
                } else if (x >= footerLangStart - 10 && x <= footerLangEnd + 10) {
                    MainActivity.this.displayDialog();
                } else if (x >= footerBackupStart - 10 && x <= footerBackupEnd + 10) {
                    MainActivity.this.dataDialog();
                } else if (x >= footerReportStart - 10 && x <= footerReportEnd + 10) {
                    startActivity(new Intent(MainActivity.this, ScanDiagnosticsActivity.class));
                }
            } else if (downIcon == ICON_LOCK) {
                MainActivity.this.onLockTap();
            } else if (downIcon == ICON_EYE) {
                hidden = !hidden;
                MainActivity.this.getSharedPreferences(BalanceData.PREFS_PREF, MODE_PRIVATE)
                    .edit().putBoolean(BalanceData.KEY_HIDDEN, hidden).apply();
                invalidate();
            } else if (DashboardLayout.inCommitments(y, commitmentsCard)) {
                startActivity(new Intent(MainActivity.this, CommitmentsActivity.class));
            } else if (DashboardLayout.inBanner(y, smsBanner, commitmentsCard)) {
                // Re-ask rather than jumping straight to settings: a first-time denial can still be
                // granted by the system dialog in one tap, and onRequestPermissionsResult already
                // falls back to the settings deep link when the denial is permanent.
                requestSms();
            } else if (y >= DashboardLayout.TOTAL_TOP && y <= DashboardLayout.TOTAL_BOTTOM) {
                startActivity(new Intent(MainActivity.this, HistoryActivity.class));
            } else if (DashboardLayout.inSortBand(y, smsBanner, commitmentsCard)
                    && (rtl ? x < 150 : x > getWidth() / d - 150)) {
                showSortDialog();
            } else if (y >= DashboardLayout.listTop(smsBanner, commitmentsCard) && y < byForTouch(h)) {
                if (banks.isEmpty()) {
                    // No balances at all: the empty card is the app's main entry point again. Without
                    // SMS permission (e.g. after a permanent denial, which no runtime re-request can
                    // lift) it deep-links into the app's system settings; otherwise it retries the scan.
                    if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED)
                        openSmsSettings();
                    else refresh();
                    return true;
                }
                BankRow row = rowAt(y + scrollY);
                if (row != null) {
                    boolean onMenu = rtl
                        ? x >= 16 && x <= 56
                        : x >= getWidth() / d - 56 && x <= getWidth() / d - 16;
                    if (onMenu) {
                        showBankMenu(row.key, row.bankName, row.amount);
                    } else {
                        Intent history = new Intent(MainActivity.this, HistoryActivity.class);
                        history.putExtra(HistoryActivity.EXTRA_BANK, row.bankName);
                        if (row.bank != null && row.bank.account != null)
                            history.putExtra(HistoryActivity.EXTRA_ACCOUNT, row.bank.account);
                        startActivity(history);
                    }
                }
            }
            performClick();
            return true;
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }

        float byForTouch(float h) { return h - 74; }
    }
}
