package com.ashkanrafiee.balance;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.math.BigInteger;
import java.text.NumberFormat;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.Locale;

public final class InsightsActivity extends Activity {
    private LinearLayout body;
    private RadioGroup periods;
    private int days = 28;
    private LockOverlay lock;
    private View hide;
    private boolean resumed, masked, loading;
    private int generation;
    private final Runnable changed = () -> runOnUiThread(this::refresh);

    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(ThemeHelper.wrap(base)));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ThemeColorHelper.apply(this);
        LargeScreenOrientation.apply(this);
        FrameLayout host = new FrameLayout(this);
        host.setBackgroundColor(color(R.color.bg));
        LinearLayout root = ExpressiveUi.column(this);
        root.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft() + dp(16), i.getSystemWindowInsetTop() + dp(8),
                i.getSystemWindowInsetRight() + dp(16), i.getSystemWindowInsetBottom());
            return i;
        });
        LinearLayout bar = ExpressiveUi.row(this);
        boolean rtl = getResources().getConfiguration().getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        TextView back = ExpressiveUi.button(this, rtl ? "›" : "‹", false);
        back.setTextDirection(View.TEXT_DIRECTION_LTR);
        back.setTextSize(26);
        back.setPadding(0, 0, 0, 0);
        back.setContentDescription(getString(R.string.history_back));
        back.setOnClickListener(v -> finish());
        bar.addView(back, dp(48), dp(48));
        TextView title = ExpressiveUi.heading(this, getString(R.string.insights_title), 22);
        title.setPadding(dp(10), 0, dp(10), 0);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        hide = ExpressiveUi.iconButton(this, getDrawable(R.drawable.ic_visibility),
            getString(R.string.insights_hide), false);
        hide.setVisibility(View.GONE);
        hide.setOnClickListener(v -> { masked = true; refresh(); });
        bar.addView(hide, dp(48), dp(48));
        root.addView(bar, ExpressiveUi.widthMatch(this, 0, 12));
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = ExpressiveUi.column(this);
        if (state != null) days = state.getInt("days", 28);
        periods = new RadioGroup(this);
        periods.setOrientation(LinearLayout.HORIZONTAL);
        for (int length : new int[]{28, 56, 84}) {
            RadioButton option = new RadioButton(this);
            option.setId(View.generateViewId());
            option.setText(getString(R.string.insights_days, length));
            option.setTextColor(color(R.color.fg));
            option.setMinHeight(dp(48));
            periods.addView(option, new RadioGroup.LayoutParams(0, -2, 1));
            option.setChecked(days == length);
            option.setOnCheckedChangeListener((button, checked) -> {
                if (checked && days != length) {
                    days = length;
                    refresh();
                }
            });
        }
        content.addView(periods, ExpressiveUi.widthMatch(this, 0, 8));
        body = ExpressiveUi.column(this);
        content.addView(body);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        host.addView(root);
        lock = new LockOverlay(this);
        lock.setVisibility(View.GONE);
        lock.setUnlockListener(this::refresh);
        lock.setCancelListener(this::finish);
        host.addView(lock);
        masked = state != null && state.getBoolean("masked");
        setContentView(host);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("masked", masked);
        state.putInt("days", days);
        super.onSaveInstanceState(state);
    }

    @Override protected void onStart() {
        super.onStart();
        LockManager.registerActivityStart(this);
    }

    private boolean locked() {
        return LockManager.isEnabled(this) && LockManager.isSessionLocked();
    }

    @Override protected void onResume() {
        super.onResume();
        LockManager.cancelPendingLock();
        if (LockManager.isEnabled(this)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        resumed = true;
        masked = masked || BalanceData.isHidden(this) || BalanceData.isAutoHide(this);
        BalanceData.addHistoryListener(changed);
        if (locked()) lock.showLock();
        else {
            lock.hide();
            refresh();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        generation++;
        BalanceData.removeHistoryListener(changed);
        body.removeAllViews();
        hide.setVisibility(View.GONE);
        periods.setVisibility(View.GONE);
        if (LockManager.isEnabled(this)) LockManager.scheduleLock(this);
        super.onPause();
    }

    @Override protected void onStop() {
        LockManager.registerActivityStop();
        lock.hide();
        super.onStop();
    }

    private void refresh() {
        if (!resumed || isFinishing() || locked()) return;
        int request = ++generation;
        body.removeAllViews();
        hide.setVisibility(masked ? View.GONE : View.VISIBLE);
        periods.setVisibility(hide.getVisibility());
        if (masked) {
            TextView show = ExpressiveUi.button(this, getString(R.string.insights_show), true);
            show.setOnClickListener(v -> { masked = false; refresh(); });
            body.addView(show);
            return;
        }
        line(body, getString(R.string.history_stage_loading));
        if (loading) return;
        loading = true;
        int selectedDays = days;
        new Thread(() -> {
            Insights data;
            try {
                data = Insights.load(getApplicationContext(), selectedDays);
            } catch (Exception e) {
                data = null;
            }
            Insights result = data;
            runOnUiThread(() -> {
                loading = false;
                if (!resumed || isFinishing() || masked || locked()) return;
                if (request != generation) refresh();
                else render(result);
            });
        }, "BankInsights").start();
    }

    private int dp(int value) { return ExpressiveUi.dp(this, value); }
    private int color(int res) { return ExpressiveUi.color(this, res); }

    private LinearLayout section(int title, Object... args) {
        LinearLayout card = ExpressiveUi.card(this, color(R.color.panel), ExpressiveUi.RADIUS_CARD, 18);
        TextView heading = ExpressiveUi.heading(this, getString(title, args), 20);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        card.addView(heading);
        body.addView(card, ExpressiveUi.widthMatch(this, 0, 12));
        return card;
    }

    private void line(LinearLayout parent, String text) {
        parent.addView(ExpressiveUi.label(this, text, 15, color(R.color.fg)),
            ExpressiveUi.widthMatch(this, 8, 0));
    }

    private String date(LocalDate date) {
        boolean iran = RegionHelper.isIran(this), fa = LocaleHelper.isPersian(this);
        CalDate d = CalDate.fromGregorian(date.getYear(), date.getMonthValue(), date.getDayOfMonth(), iran);
        String s = d.day + " " + CalDate.monthName(d.month, iran, fa) + " " + d.year;
        return fa ? HistoryActivity.faDigitsString(s) : s;
    }

    private String range(LocalDate start, int days) {
        return getString(R.string.insights_range, date(start), date(start.plusDays(days - 1)));
    }

    private String amount(int label, BigInteger value) {
        return getString(label, "\u2066" + CurrencyHelper.amountExact(this, value) + "\u2069 "
            + CurrencyHelper.label(this));
    }

    private void flow(LinearLayout parent, boolean deposit, BigInteger value, BigInteger max) {
        line(parent, amount(deposit ? R.string.insights_in : R.string.insights_out, value));
        LinearLayout track = ExpressiveUi.row(this);
        track.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        track.setBackground(ExpressiveUi.shape(this, color(R.color.expressive_surface_container_high), 5));
        track.setWeightSum(1);
        if (value.signum() > 0) {
            View fill = new View(this);
            fill.setBackground(ExpressiveUi.shape(this,
                color(deposit ? R.color.history_dep_fg : R.color.history_wit_fg), 5));
            track.addView(fill, new LinearLayout.LayoutParams(0, -1,
                (float) (value.doubleValue() / max.doubleValue())));
        }
        LinearLayout.LayoutParams p = ExpressiveUi.widthMatch(this, 5, 2);
        p.height = dp(9);
        parent.addView(track, p);
    }

    private void render(Insights data) {
        body.removeAllViews();
        if (data == null) {
            TextView retry = ExpressiveUi.button(this, getString(R.string.insights_retry), true);
            retry.setOnClickListener(v -> refresh());
            body.addView(retry);
            return;
        }
        LinearLayout total = section(R.string.insights_total);
        LocalDate start = data.today.minusDays(data.days);
        line(total, range(start, data.days));
        if (!data.currentCovered) line(total, getString(R.string.insights_partial));
        if (data.count == 0) {
            line(total, getString(R.string.insights_empty));
        } else {
            total.addView(ExpressiveUi.heading(this, amount(R.string.insights_net,
                data.deposits.subtract(data.withdrawals)), 23), ExpressiveUi.widthMatch(this, 12, 0));
            line(total, amount(R.string.insights_in, data.deposits));
            line(total, amount(R.string.insights_out, data.withdrawals));
        }
        if (data.priorCovered) {
            LinearLayout prior = section(R.string.insights_prior, data.days);
            line(prior, range(start.minusDays(data.days), data.days));
            line(prior, amount(R.string.insights_in, data.previousDeposits));
            line(prior, amount(R.string.insights_out, data.previousWithdrawals));
            BigInteger change = data.withdrawals.subtract(data.previousWithdrawals);
            line(prior, change.signum() == 0 ? getString(R.string.insights_same)
                : amount(change.signum() > 0 ? R.string.insights_more : R.string.insights_less, change.abs()));
        }
        if (data.count > 0) {
            LinearLayout weeks = section(R.string.insights_weeks);
            BigInteger max = BigInteger.ZERO;
            int first = data.in.length - data.days / 7;
            for (int i = first; i < data.in.length; i++) max = max.max(data.in[i]).max(data.out[i]);
            for (int i = data.in.length - 1; i >= first; i--) {
                weeks.addView(ExpressiveUi.heading(this, range(data.today.minusWeeks(data.in.length - i), 7), 16),
                    ExpressiveUi.widthMatch(this, 18, 0));
                flow(weeks, true, data.in[i], max);
                flow(weeks, false, data.out[i], max);
            }
            LinearLayout patterns = section(R.string.insights_patterns, data.days);
            if (data.withdrawalCount > 3 && data.withdrawals.signum() > 0) {
                Locale locale = getResources().getConfiguration().getLocales().get(0);
                NumberFormat share = NumberFormat.getPercentInstance(locale);
                share.setMaximumFractionDigits(1);
                if (data.peakDay >= 1 && data.peakDay <= 7) {
                    line(patterns, getString(R.string.insights_peak,
                        DayOfWeek.of(data.peakDay).getDisplayName(TextStyle.FULL, locale),
                        share.format(data.peakAmount.doubleValue() / data.withdrawals.doubleValue())));
                }
                line(patterns, getString(R.string.insights_three,
                    share.format(data.topThree.doubleValue() / data.withdrawals.doubleValue())));
            } else line(patterns, getString(R.string.insights_sparse));
        }
        BehaviorCards.add(this, body, data);
        LinearLayout forecast = section(R.string.insights_forecast);
        if (data.forecast != null && data.error != null) {
            line(forecast, range(data.today, 7));
            line(forecast, amount(R.string.insights_estimate, data.forecast));
            line(forecast, amount(R.string.insights_error, data.error));
        } else line(forecast, getString(data.forecastHistory
            ? R.string.insights_unstable : R.string.insights_unavailable));
        body.addView(ExpressiveUi.label(this, getString(R.string.insights_scope), 14, color(R.color.muted)),
            ExpressiveUi.widthMatch(this, 0, 20));
    }
}
