package com.ashkanrafiee.balance;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.BidiFormatter;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.TextDirectionHeuristics;
import android.text.TextUtils;
import android.text.style.BulletSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

public final class AboutActivity extends Activity {
    private static final String TAG = "About";
    private static final int CONTENT_INSET_DP = 16;
    static final String APP_WEBSITE = "https://balance.ashkanrafiee.com/";
    static final String ISSUES_URL = "https://github.com/AshkanRafiee/balance/issues";
    static final String DONATION_URL = "https://balance.ashkanrafiee.com/#donate";
    int bg, card, muted, accent, link, footerColor, fg;
    private LockOverlay lockOverlay;
    /** About dialogs belong to this activity and must not remain above its lock overlay. */
    private AlertDialog activeDialog;
    /** Version taps towards the hidden debug menu; reset once it unlocks. */
    int versionTaps;

    int color(int res) {
        return ThemeColorHelper.color(this, res);
    }

    int dp(float n) {
        return (int) (n * getResources().getDisplayMetrics().density + .5f);
    }

    TextView text(String s, float size, int color) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        return v;
    }

    GradientDrawable rounded(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }

    LinearLayout.LayoutParams margin(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    /** Shows the one About dialog and remembers it across the activity lifecycle. */
    private void showDialog(AlertDialog dialog) {
        if (activeDialog != null && activeDialog.isShowing()) activeDialog.dismiss();
        activeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == d) activeDialog = null;
        });
        if (LockManager.isEnabled(this)) {
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        dialog.show();
    }

    private void dismissDialog() {
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(ThemeHelper.wrap(base)));
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        ThemeColorHelper.apply(this);
        LargeScreenOrientation.apply(this);
        bg = color(R.color.expressive_surface);
        card = color(R.color.panel);
        muted = color(R.color.expressive_on_surface_variant);
        accent = color(R.color.expressive_primary);
        link = color(R.color.link);
        footerColor = color(R.color.footer);
        fg = color(R.color.fg);
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bg));
        boolean rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(10), dp(20), dp(14));
        root.setOnApplyWindowInsetsListener((v, i) -> {
            int top, bottom, left, right;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets x = i.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout());
                top = x.top;
                bottom = x.bottom;
                left = x.left;
                right = x.right;
            } else {
                top = i.getSystemWindowInsetTop();
                bottom = i.getSystemWindowInsetBottom();
                left = i.getSystemWindowInsetLeft();
                right = i.getSystemWindowInsetRight();
            }
            v.setPadding(left + dp(20), top + dp(14), right + dp(20), bottom + dp(14));
            return i;
        });
        FrameLayout host = new FrameLayout(this);
        host.setBackgroundColor(bg);
        setContentView(host);
        int width = getResources().getConfiguration().screenWidthDp > 600 ? dp(600) : -1;
        host.addView(root, new FrameLayout.LayoutParams(width, -1, Gravity.CENTER_HORIZONTAL));

        lockOverlay = new LockOverlay(this);
        lockOverlay.setUnlockListener(this::updateSecureFlag);
        lockOverlay.setCancelListener(() -> lockOverlay.hide());
        host.addView(lockOverlay, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        lockOverlay.setVisibility(View.GONE);
        updateSecureFlag();

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text(rtl ? "›" : "‹", 28, fg);
        back.setGravity(Gravity.CENTER);
        back.setTextDirection(View.TEXT_DIRECTION_LTR);
        back.setContentDescription(getString(R.string.about_back));
        back.setBackground(ExpressiveUi.ripple(this,
            ExpressiveUi.shape(this, color(R.color.expressive_surface_container_high),
                ExpressiveUi.RADIUS_PILL)));
        back.setOnClickListener(v -> finish());
        bar.addView(back, new LinearLayout.LayoutParams(
            dp(ExpressiveUi.MIN_TOUCH_DP), dp(ExpressiveUi.MIN_TOUCH_DP)));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-2, -2);
        titleParams.setMarginStart(dp(10));
        TextView aboutTitle = text(getString(R.string.about_title), 27, fg);
        aboutTitle.setTypeface(Fonts.medium(this));
        bar.addView(aboutTitle, titleParams);
        root.addView(bar, margin(0, 0, 0, 16));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new ScrollView.LayoutParams(-1, -1));
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        body.addView(appHeader(), margin(0, 0, 0, 16));
        body.addView(actionRow(rtl, R.string.about_show_intro_label, R.string.about_show_intro_value,
            v -> startActivity(new Intent(this, OnboardingActivity.class))), margin(0, 0, 0, 16));
        body.addView(section(getString(R.string.about_section_heading), getString(R.string.about_section_body)), margin(0, 0, 0, 10));
        body.addView(info(getString(R.string.about_created_by_label), "Ashkan Rafiee", "https://AshkanRafiee.com/"), margin(0, 0, 0, 8));
        body.addView(info(getString(R.string.about_license_label), "GNU General Public License v3.0",
            "https://github.com/AshkanRafiee/balance/blob/main/LICENSE"), margin(0, 0, 0, 8));
        body.addView(info(getString(R.string.about_source_label), "github.com/ashkanrafiee/balance",
            "https://github.com/AshkanRafiee/balance"), margin(0, 0, 0, 8));
        body.addView(info(getString(R.string.about_website_label), "balance.ashkanrafiee.com", APP_WEBSITE), margin(0, 0, 0, 8));
        body.addView(info(getString(R.string.about_suggestions_label), "github.com/ashkanrafiee/balance/issues", ISSUES_URL), margin(0, 0, 0, 8));
        body.addView(info(getString(R.string.about_donate_label), "balance.ashkanrafiee.com/#donate", DONATION_URL), margin(0, 0, 0, 20));

        TextView footerView = text(getString(R.string.about_footer, appVersion()), 11, footerColor);
        footerView.setGravity(Gravity.CENTER);
        // Seven taps on the version unlock the hidden debug menu; afterwards tapping it
        // opens the menu directly.
        footerView.setOnClickListener(v -> {
            if (BalanceData.isDebugMenuUnlocked(this)) { debugDialog(); return; }
            if (++versionTaps >= 7) {
                versionTaps = 0;
                BalanceData.setDebugMenuUnlocked(this);
                android.widget.Toast.makeText(this, getString(R.string.debug_menu_unlocked),
                    android.widget.Toast.LENGTH_SHORT).show();
                debugDialog();
            }
        });
        body.addView(footerView);
    }

    private View appHeader() {
        Configuration config = getResources().getConfiguration();
        boolean stacked = config.screenWidthDp < 340 || config.fontScale >= 1.5f;
        LinearLayout hero = new LinearLayout(this) {
            @Override public CharSequence getAccessibilityClassName() {
                return Button.class.getName();
            }
        };
        hero.setId(R.id.about_hero);
        hero.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        hero.setGravity(stacked ? Gravity.CENTER_HORIZONTAL : Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(20), dp(22), dp(20), dp(22));
        hero.setBackground(ExpressiveUi.ripple(this,
            ExpressiveUi.shape(this, color(R.color.expressive_surface_container_high),
                ExpressiveUi.RADIUS_CARD)));
        hero.setFocusable(true);
        hero.setOnClickListener(v -> showReleaseNotes());

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(logo, new LinearLayout.LayoutParams(dp(68), dp(68)));

        int alignment = stacked ? Gravity.CENTER_HORIZONTAL : Gravity.START;
        LinearLayout labels = ExpressiveUi.column(this);
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        TextView name = ExpressiveUi.heading(this, getString(R.string.app_name), 30);
        name.setGravity(alignment);
        labels.addView(name, new LinearLayout.LayoutParams(-1, -2));
        TextView tagline = ExpressiveUi.label(this, getString(R.string.tagline_offline_bank_balance),
            15, muted);
        tagline.setGravity(alignment);
        labels.addView(tagline, margin(0, 6, 0, 0));
        String hintText = getString(R.string.about_whats_new_hint);
        TextView hint = ExpressiveUi.label(this, hintText, 14, accent);
        hint.setGravity(alignment);
        labels.addView(hint, margin(0, 8, 0, 0));
        hero.setContentDescription(name.getText() + "\n" + tagline.getText() + "\n" + hintText);
        LinearLayout.LayoutParams labelsParams = stacked
            ? margin(0, 12, 0, 0) : new LinearLayout.LayoutParams(0, -2, 1);
        if (!stacked) labelsParams.setMarginStart(dp(16));
        hero.addView(labels, labelsParams);
        return hero;
    }

    private View actionRow(boolean rtl, int titleRes, int subtitleRes, View.OnClickListener onClick) {
        String title = getString(titleRes);
        String subtitle = getString(subtitleRes);
        LinearLayout row = new LinearLayout(this) {
            @Override public CharSequence getAccessibilityClassName() {
                return Button.class.getName();
            }
        };
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(ExpressiveUi.MIN_TOUCH_DP));
        row.setPaddingRelative(dp(CONTENT_INSET_DP), dp(13), dp(CONTENT_INSET_DP), dp(13));
        row.setBackground(ExpressiveUi.ripple(this,
            ExpressiveUi.shape(this, card, ExpressiveUi.RADIUS_CONTROL)));
        row.setFocusable(true);
        row.setContentDescription(title + "\n" + subtitle);
        row.setOnClickListener(onClick);

        LinearLayout labels = ExpressiveUi.column(this);
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        labels.addView(ExpressiveUi.heading(this, title, 16));
        TextView summary = text(subtitle, 14, muted);
        summary.setPadding(0, dp(3), 0, 0);
        labels.addView(summary);
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));

        TextView chevron = text(rtl ? "‹" : "›", 24, accent);
        chevron.setTextDirection(View.TEXT_DIRECTION_LTR);
        chevron.setPaddingRelative(dp(12), 0, 0, 0);
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(chevron, new LinearLayout.LayoutParams(-2, -2));
        return row;
    }

    private void showReleaseNotes() {
        if (isFinishing() || isDestroyed()
                || (LockManager.isEnabled(this) && LockManager.isSessionLocked())) return;
        showDialog(releaseNotesDialog(this, 0));
    }

    static AlertDialog releaseNotesDialog(Activity activity, int previous) {
        return new AlertDialog.Builder(activity)
            .setTitle(R.string.about_whats_new)
            .setMessage(readReleaseNotes(activity, previous))
            .setPositiveButton(R.string.about_whats_new_close, null).create();
    }

    AlertDialog activeDialogForTest() {
        return activeDialog;
    }

    static final int UNKNOWN_PREVIOUS = -1;

    private static CharSequence readReleaseNotes(Activity activity, int previous) {
        Resources resources = activity.getResources();
        SpannableStringBuilder notes = new SpannableStringBuilder();
        BidiFormatter bidi = BidiFormatter.getInstance(
            resources.getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                resources.openRawResource(R.raw.release_notes), StandardCharsets.UTF_8))) {
            String line;
            boolean paragraphBreak = false;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) {
                    paragraphBreak = true;
                    continue;
                }
                if (notes.length() == 0 || line.startsWith("## ")) {
                    boolean installed = notes.length() == 0;
                    String version = installed ? ScanDiagnostics.appVersion(activity) : line.substring(3);
                    if (!installed) {
                        if (previous == UNKNOWN_PREVIOUS || version.equals(previousVersion(previous))) break;
                        notes.append("\n\n");
                    }
                    notes.append(activity.getString(R.string.about_whats_new_in_version,
                        bidi.unicodeWrap(version, TextDirectionHeuristics.LTR)),
                        new StyleSpan(Typeface.BOLD), Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    paragraphBreak = false;
                    if (!installed) continue;
                }
                boolean bullet = line.startsWith("• ") || line.startsWith("- ");
                if (notes.length() > 0) notes.append(bullet || paragraphBreak ? "\n\n" : "\n");
                int start = notes.length();
                notes.append(bullet ? line.substring(2) : line);
                if (bullet) {
                    notes.setSpan(new BulletSpan(ExpressiveUi.dp(activity, 8)), start, notes.length(),
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                paragraphBreak = false;
            }
        } catch (IOException | Resources.NotFoundException e) {
            Log.w(TAG, "Could not read bundled release notes", e);
            notes.clear();
        }
        return notes.length() > 0 ? notes : activity.getString(R.string.about_whats_new_unavailable);
    }

    // Same 1.x version codes as GenerateReleaseNotes.
    private static String previousVersion(int code) {
        return "1." + (code / 1000 - 10) + "." + (code % 1000);
    }

    /** Hidden diagnostics menu: currently only the expand-everything history switch, which is
     *  slow by design and therefore kept out of the Display menu. */
    void debugDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), dp(0));
        android.widget.CheckBox expandAll = new android.widget.CheckBox(this);
        expandAll.setText(getString(R.string.settings_history_expand_all_label));
        expandAll.setChecked(BalanceData.getExpandAllHistory(this));
        expandAll.setOnCheckedChangeListener((b, on) -> BalanceData.setExpandAllHistory(this, on));
        box.addView(expandAll, new LinearLayout.LayoutParams(-1, -2));
        showDialog(new AlertDialog.Builder(this)
            .setTitle(getString(R.string.debug_menu_title))
            .setView(box)
            .setPositiveButton(android.R.string.ok, null)
            .create());
    }

    @Override
    protected void onStart() {
        super.onStart();
        LockManager.registerActivityStart(this);
        if (LockManager.isEnabled(this) && LockManager.isSessionLocked()) {
            lockOverlay.showLock();
        } else {
            lockOverlay.hide();
        }
        updateSecureFlag();
    }

    @Override
    protected void onResume() {
        super.onResume();
        LockManager.cancelPendingLock();
        // The delayed lock may have engaged while we were paused on a ROM that skipped onStop;
        // reflect it now that we are back in the foreground.
        if (LockManager.isEnabled(this) && LockManager.isSessionLocked()
                && lockOverlay != null && !lockOverlay.isShowing()) {
            lockOverlay.showLock();
        }
    }

    @Override
    protected void onPause() {
        dismissDialog();
        if (LockManager.isEnabled(this)) {
            // Arm the lock now so it engages even on ROMs that delay or skip onStop; the next
            // screen's start cancels it, so navigating between our own screens never locks.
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
    protected void onDestroy() {
        dismissDialog();
        super.onDestroy();
    }

    @Override
    protected void onStop() {
        if (LockManager.isEnabled(this) && LockManager.registerActivityStop()) {
            lockOverlay.showLock();
            lockOverlay.setAutoFingerprintEnabled(false);
        } else {
            lockOverlay.hide();
        }
        updateSecureFlag();
        super.onStop();
    }

    /** For as long as the lock is enabled the screen content stays hidden from recents and
     *  screenshots, regardless of the current unlock state — see {@link MainActivity}. */
    private void updateSecureFlag() {
        if (LockManager.isEnabled(this)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private View section(String title, String body) {
        LinearLayout section = ExpressiveUi.column(this);
        section.setPaddingRelative(dp(CONTENT_INSET_DP), 0, dp(CONTENT_INSET_DP), 0);
        TextView heading = ExpressiveUi.heading(this, title, 16);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        section.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        TextView description = ExpressiveUi.label(this, body, 14, muted);
        description.setLineSpacing(dp(2), 1.05f);
        section.addView(description, margin(0, 6, 0, 0));
        return section;
    }

    String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "unknown";
        }
    }

    LinearLayout info(String h, String value) {
        return info(h, value, (View.OnClickListener) null);
    }

    LinearLayout info(String h, String value, String url) {
        return info(h, value, url != null ? view -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception e) {
                Log.w(TAG, "no app can open " + url);
            }
        } : null);
    }

    LinearLayout info(String h, String value, View.OnClickListener onClick) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPaddingRelative(dp(CONTENT_INSET_DP), dp(13), dp(CONTENT_INSET_DP), dp(13));
        box.setBackground(ExpressiveUi.ripple(this,
            ExpressiveUi.shape(this, card, ExpressiveUi.RADIUS_CONTROL)));
        box.addView(text(h, 12, muted));
        TextView v = text(value, 14, onClick != null ? link : fg);
        v.setPadding(0, dp(5), 0, 0);
        v.setMaxLines(2);
        v.setEllipsize(TextUtils.TruncateAt.END);
        if (onClick != null) {
            box.setClickable(true);
            box.setFocusable(true);
            box.setContentDescription(h + ": " + value);
            box.setOnClickListener(onClick);
            v.setOnClickListener(onClick);
        }
        box.addView(v);
        return box;
    }
}
