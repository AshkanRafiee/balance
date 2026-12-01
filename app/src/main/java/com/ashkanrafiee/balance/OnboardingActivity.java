package com.ashkanrafiee.balance;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** First-run setup and a replayable tour of the dashboard. */
public final class OnboardingActivity extends Activity {
    private static final int SMS_REQUEST = 11;
    private static final String STATE_STEP = "onboarding_step";
    private static final String STATE_SMS_HANDLED = "onboarding_sms_handled";
    private static final String STATE_SMS_PENDING = "onboarding_sms_pending";
    static final String EXTRA_FIRST_RUN = "first_run";
    /** First-run setup already handled SMS access, so the dashboard shouldn't ask again. */
    public static final String EXTRA_ASKED_SMS = "asked_sms";
    private static final int PAGE_WELCOME = 0, PAGE_SMS = 1, PAGE_BANKS = 2, PAGE_TOOLS = 3;

    int bg, panel, fg, muted, subtitle;
    private LockOverlay lockOverlay;
    private LinearLayout content;
    private TextView primary, skip, back, progress;
    private ScrollView scroll;
    private float downX, downY;
    private int step;
    private boolean firstRun, smsHandled, smsPending;

    int color(int res) { return ThemeColorHelper.color(this, res); }

    int dp(float n) { return (int) (n * getResources().getDisplayMetrics().density + .5f); }

    TextView text(String s, float size, int color) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setTypeface(Fonts.text(this));
        return v;
    }

    /** Paragraph text. Forces the base direction to the interface direction so a paragraph that
     *  happens to start with a Latin word (like a brand name) still flows right-to-left on RTL
     *  locales instead of hijacking the whole block to left-to-right. */
    TextView paragraph(String s, float size, int color) {
        TextView v = text(s, size, color);
        v.setTextDirection(getResources().getConfiguration().getLayoutDirection()
            == View.LAYOUT_DIRECTION_RTL ? View.TEXT_DIRECTION_RTL : View.TEXT_DIRECTION_LTR);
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

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(ThemeHelper.wrap(base)));
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        ThemeColorHelper.apply(this);
        LargeScreenOrientation.apply(this);
        firstRun = getIntent().getBooleanExtra(EXTRA_FIRST_RUN, false);
        if (state != null) {
            step = state.getInt(STATE_STEP, PAGE_WELCOME);
            smsHandled = state.getBoolean(STATE_SMS_HANDLED);
            smsPending = state.getBoolean(STATE_SMS_PENDING);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::navigateBack);
        }
        bg = color(R.color.bg);
        panel = color(R.color.panel);
        fg = color(R.color.fg);
        muted = color(R.color.muted);
        subtitle = color(R.color.subtitle);
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(bg));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(10), dp(20), dp(14));
        root.setBackgroundColor(bg);
        root.setOnApplyWindowInsetsListener((v, i) -> {
            int top = 0, bottom = 0;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets x = i.getInsets(android.view.WindowInsets.Type.systemBars());
                top = x.top;
                bottom = x.bottom;
            } else {
                top = i.getSystemWindowInsetTop();
                bottom = i.getSystemWindowInsetBottom();
            }
            v.setPadding(dp(20), top + dp(14), dp(20), bottom + dp(14));
            return i;
        });

        FrameLayout host = new FrameLayout(this);
        setContentView(host);
        host.addView(root, new FrameLayout.LayoutParams(-1, -1));

        lockOverlay = new LockOverlay(this);
        lockOverlay.setUnlockListener(this::updateSecureFlag);
        lockOverlay.setCancelListener(() -> lockOverlay.hide());
        host.addView(lockOverlay, new FrameLayout.LayoutParams(-1, -1));
        lockOverlay.setVisibility(View.GONE);
        updateSecureFlag();

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text(getString(R.string.app_name), 18, fg);
        name.setTypeface(Fonts.text(name.getContext()), Typeface.BOLD);
        name.setGravity(Gravity.CENTER_VERTICAL
            | (getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                ? Gravity.RIGHT : Gravity.LEFT));
        bar.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        skip = navigationButton(R.string.onboarding_skip, this::finishGuide);
        bar.addView(skip);
        root.addView(bar);

        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -1));
        this.scroll = scroll;
        attachSwipe();
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        progress = text("", 13, muted);
        progress.setGravity(Gravity.CENTER);
        progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        progress.setPadding(0, dp(6), 0, dp(8));
        root.addView(progress);

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        back = navigationButton(R.string.onboarding_back, this::navigateBack);
        actions.addView(back);
        primary = navigationButton(R.string.onboarding_next, this::advance);
        primary.setTypeface(Fonts.text(primary.getContext()), Typeface.BOLD);
        primary.setTextColor(ExpressiveUi.color(this, R.color.expressive_on_primary));
        primary.setGravity(Gravity.CENTER);
        primary.setPadding(dp(16), dp(14), dp(16), dp(14));
        primary.setBackground(ExpressiveUi.ripple(this,
            ExpressiveUi.shape(this, ExpressiveUi.color(this, R.color.expressive_primary),
                ExpressiveUi.RADIUS_CONTROL)));
        LinearLayout.LayoutParams primaryParams = new LinearLayout.LayoutParams(0, -2, 1);
        back.setPaddingRelative(0, 0, dp(8), 0);
        actions.addView(primary, primaryParams);
        root.addView(actions);

        showStep(step);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putInt(STATE_STEP, step);
        outState.putBoolean(STATE_SMS_HANDLED, smsHandled);
        outState.putBoolean(STATE_SMS_PENDING, smsPending);
        super.onSaveInstanceState(outState);
    }

    private void showStep(int s) {
        step = s;
        content.removeAllViews();
        switch (step) {
            case PAGE_WELCOME: buildWelcome(); break;
            case PAGE_SMS: buildSms(); break;
            case PAGE_BANKS: buildBanks(); break;
            case PAGE_TOOLS: buildTools(); break;
        }
        scroll.scrollTo(0, 0);
        int pageNumber = firstRun || step == PAGE_WELCOME ? step + 1 : step;
        progress.setText(getString(R.string.onboarding_progress, pageNumber, firstRun ? 4 : 3));
        int topic = switch (step) {
            case PAGE_SMS -> R.string.onboarding_sms_title;
            case PAGE_BANKS -> R.string.onboarding_banks_title;
            case PAGE_TOOLS -> R.string.onboarding_tools_title;
            default -> R.string.onboarding_welcome_title;
        };
        progress.setContentDescription(getString(R.string.onboarding_progress_topic,
            progress.getText(), getString(topic)));
        skip.setVisibility(!firstRun || step >= PAGE_BANKS ? View.VISIBLE : View.INVISIBLE);
        back.setVisibility(step == PAGE_WELCOME ? View.GONE : View.VISIBLE);
        primary.setEnabled(!smsPending);
        primary.setText(step == PAGE_TOOLS ? R.string.onboarding_continue
            : step == PAGE_SMS && !smsHandled && !hasSmsAccess() ? R.string.onboarding_allow_sms
            : R.string.onboarding_next);
    }

    private TextView navigationButton(int label, Runnable action) {
        TextView button = new android.widget.Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(14);
        button.setTextColor(fg);
        button.setTypeface(Fonts.text(this));
        button.setMinHeight(dp(48));
        button.setOnClickListener(v -> {
            if (!lockOverlay.isShowing()
                    && !(LockManager.isEnabled(this) && LockManager.isSessionLocked())) action.run();
        });
        return button;
    }

    private boolean hasSmsAccess() {
        return checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED;
    }

    private void advance() {
        switch (step) {
            case PAGE_WELCOME: showStep(firstRun ? PAGE_SMS : PAGE_BANKS); break;
            case PAGE_SMS:
                if (smsPending) return;
                if (!smsHandled && !hasSmsAccess()) {
                    smsPending = true;
                    primary.setEnabled(false);
                    requestPermissions(new String[]{Manifest.permission.READ_SMS}, SMS_REQUEST);
                } else {
                    finishSmsStep();
                }
                break;
            case PAGE_BANKS: showStep(PAGE_TOOLS); break;
            case PAGE_TOOLS: finishGuide(); break;
        }
    }

    private void finishSmsStep() {
        if (!smsHandled && hasSmsAccess()) OnboardingScan.start(getApplicationContext());
        smsHandled = true;
        showStep(PAGE_BANKS);
    }

    /** A horizontal swipe on the content area steps between the pages in the reading direction:
     *  forward is left in LTR and right in RTL, with the backward swipe the opposite way. A vertical
     *  drag keeps scrolling the content. */
    private void attachSwipe() {
        scroll.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getX();
                    downY = e.getY();
                    break;
                case MotionEvent.ACTION_UP: {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    int slop = ViewConfiguration.get(this).getScaledTouchSlop();
                    if (Math.abs(dx) > Math.abs(dy) * 2 && Math.abs(dx) >= slop * 2) {
                        boolean rtl = getResources().getConfiguration().getLayoutDirection()
                            == View.LAYOUT_DIRECTION_RTL;
                        int forward = rtl ? -1 : 1;
                        if (lockOverlay.isShowing() || smsPending) return true;
                        if ((dx < 0 ? forward : -forward) < 0) {
                            if (step > PAGE_WELCOME) navigateBack();
                        } else if (step == PAGE_WELCOME || step == PAGE_BANKS
                                || (step == PAGE_SMS && smsHandled)) {
                            advance();
                        }
                        return true;
                    }
                    break;
                }
            }
            return false;
        });
    }

    private void buildWelcome() {
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setGravity(Gravity.CENTER_HORIZONTAL);
        hero.setPadding(dp(20), dp(24), dp(20), dp(24));
        hero.setBackground(ExpressiveUi.shape(this,
            ExpressiveUi.color(this, R.color.expressive_primary_container),
            ExpressiveUi.RADIUS_HERO));
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.mipmap.ic_launcher);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(mark, new LinearLayout.LayoutParams(dp(80), dp(80)));
        TextView title = text(getString(R.string.app_name), 22, fg);
        title.setTypeface(Fonts.text(title.getContext()), Typeface.BOLD);
        title.setPadding(0, dp(14), 0, dp(2));
        hero.addView(title);
        hero.addView(text(getString(R.string.tagline_offline_bank_balance), 13, subtitle));
        content.addView(hero, margin(0, dp(10), 0, dp(18)));

        addHeading(R.string.onboarding_welcome_title);
        addParagraph(content, R.string.onboarding_welcome_body, muted);
    }

    private void buildSms() {
        addHeading(R.string.onboarding_sms_title);
        addParagraph(content, R.string.onboarding_sms_body, muted);
        if (hasSmsAccess()) addParagraph(content, R.string.onboarding_sms_granted, fg);
        else if (smsHandled) addParagraph(content, R.string.onboarding_sms_denied, fg);
    }

    private void buildBanks() {
        addHeading(R.string.onboarding_banks_title);
        addParagraph(content, R.string.onboarding_banks_body, muted);
        if (firstRun && !hasSmsAccess()) addParagraph(content, R.string.onboarding_sms_denied, fg);
        addBalancePreview();
        addGuideCard(R.drawable.ic_history_empty, null, R.string.onboarding_history_title,
            R.string.onboarding_history_body);
        addGuideCard(R.drawable.ic_visibility, null, R.string.onboarding_mask_title,
            R.string.onboarding_mask_body);
        addGuideCard(0, "⋮", R.string.onboarding_exclude_title, R.string.onboarding_exclude_body);
    }

    private void buildTools() {
        addHeading(R.string.onboarding_tools_title);
        addGuideCard(R.drawable.ic_cash, null, R.string.onboarding_cash_title,
            R.string.onboarding_cash_body, R.string.onboarding_cash_visibility);
        addGuideCard(0, "✓", R.string.onboarding_commitments_title,
            R.string.onboarding_commitments_body, R.string.onboarding_commitments_visibility);
    }

    private void addBalancePreview() {
        LinearLayout preview = new LinearLayout(this);
        preview.setOrientation(LinearLayout.VERTICAL);
        preview.setPadding(dp(16), dp(12), dp(16), dp(12));
        preview.setBackground(rounded(color(R.color.expressive_primary_container), 20));
        int ink = color(R.color.expressive_on_primary_container);
        preview.addView(paragraph(getString(R.string.onboarding_balance_example), 13, ink));
        TextView amount = paragraph(CurrencyHelper.display(this, 2_450_000L), 25, ink);
        amount.setTypeface(Fonts.text(this), Typeface.BOLD);
        preview.addView(amount, margin(0, dp(4), 0, dp(4)));
        preview.addView(paragraph(getString(R.string.dashboard_open_history), 14, ink));
        content.addView(preview, margin(0, dp(8), 0, 0));
    }

    private void addHeading(int label) {
        content.addView(guideHeading(label, 23), margin(0, dp(14), 0, dp(8)));
    }

    private TextView guideHeading(int label, int size) {
        TextView heading = ExpressiveUi.heading(this, getString(label), size);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        return heading;
    }

    private void addParagraph(LinearLayout parent, int label, int color) {
        TextView body = paragraph(getString(label), 15, color);
        body.setLineSpacing(dp(3), 1.05f);
        parent.addView(body, margin(0, dp(4), 0, dp(8)));
    }

    private void addGuideCard(int icon, String symbol, int title, int... descriptions) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(6));
        box.setBackground(rounded(panel, 20));
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        View mark;
        int ink = color(R.color.expressive_on_primary_container);
        if (icon != 0) {
            ImageView image = new ImageView(this);
            image.setImageResource(icon);
            image.setImageTintList(ColorStateList.valueOf(ink));
            image.setPadding(dp(9), dp(9), dp(9), dp(9));
            mark = image;
        } else {
            TextView glyph = text(symbol, 21, ink);
            glyph.setGravity(Gravity.CENTER);
            mark = glyph;
        }
        mark.setBackground(rounded(color(R.color.expressive_primary_container), 12));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(mark, new LinearLayout.LayoutParams(dp(38), dp(38)));
        LinearLayout.LayoutParams label = new LinearLayout.LayoutParams(0, -2, 1);
        label.setMarginStart(dp(12));
        header.addView(guideHeading(title, 17), label);
        box.addView(header);
        for (int description : descriptions) addParagraph(box, description, muted);
        content.addView(box, margin(0, dp(10), 0, 0));
    }

    private void finishGuide() {
        if (firstRun) {
            if (!smsHandled) return;
            BalanceData.setOnboardingSeen(this, true);
            setResult(RESULT_OK, new Intent().putExtra(EXTRA_ASKED_SMS, true));
        }
        finish();
    }

    @Override
    public void onRequestPermissionsResult(int r, String[] p, int[] g) {
        super.onRequestPermissionsResult(r, p, g);
        if (r == SMS_REQUEST) {
            smsPending = false;
            finishSmsStep();
        }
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
        if (LockManager.isEnabled(this) && LockManager.isSessionLocked()
                && lockOverlay != null && !lockOverlay.isShowing()) {
            lockOverlay.showLock();
        }
    }

    @Override
    protected void onPause() {
        if (LockManager.isEnabled(this)) {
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
        if (LockManager.isEnabled(this) && LockManager.registerActivityStop()) {
            lockOverlay.showLock();
            lockOverlay.setAutoFingerprintEnabled(false);
        } else {
            lockOverlay.hide();
        }
        updateSecureFlag();
        super.onStop();
    }

    private void navigateBack() {
        if (smsPending) return;
        if (lockOverlay.isShowing()) {
            moveTaskToBack(true);
        } else if (step == PAGE_WELCOME) {
            if (firstRun) moveTaskToBack(true);
            else finish();
        } else {
            showStep(!firstRun && step == PAGE_BANKS ? PAGE_WELCOME : step - 1);
        }
    }

    @Override
    @android.annotation.SuppressLint("GestureBackNavigation") // API 33+ uses the dispatcher.
    public void onBackPressed() {
        navigateBack();
    }

    /** While the lock is enabled, keep the intro (and recents/screenshots) as private as the rest of
     *  the app. */
    private void updateSecureFlag() {
        if (LockManager.isEnabled(this)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
}
