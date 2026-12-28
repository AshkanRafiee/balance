package com.ashkanrafiee.balance;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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
    private RadioGroup pages;
    private static final int OVERVIEW = 0, PLAN = 1, CHARTS = 2;
    private int page;
    private int days = 28;
    private LockOverlay lock;
    private View hide;
    private boolean resumed, masked, loading, scanNeeded, scanning;
    private int generation, scanWarning;
    Context historyContextForTest;
    private Insights.Report summaries;
    private final Runnable changed = () -> runOnUiThread(() -> {
        // A scan can notify on failure too. Its completion always reads the latest store.
        if (scanning || !resumed || masked) return;
        generation++;
        summaries = null;
        refresh();
    });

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
        if (state != null) {
            days = state.getInt("days", 28);
            page = state.getInt("page");
        }
        pages = new RadioGroup(this);
        pages.setOrientation(LinearLayout.HORIZONTAL);
        pages.setBackground(ExpressiveUi.shape(this, color(R.color.panel), 24));
        for (int label : new int[]{R.string.insights_overview, R.string.insights_plan, R.string.replay_details}) {
            RadioButton tab = new RadioButton(this);
            tab.setId(View.generateViewId());
            tab.setButtonDrawable(null);
            tab.setGravity(android.view.Gravity.CENTER);
            tab.setPadding(dp(4), dp(6), dp(4), dp(6));
            tab.setMinHeight(dp(48));
            tab.setTypeface(Fonts.medium(this));
            tab.setTextSize(15);
            tab.setText(label);
            tab.setOnCheckedChangeListener((v, checked) -> styleTab(tab));
            pages.addView(tab, new RadioGroup.LayoutParams(0, -1, 1));
            tab.setChecked(pages.getChildCount() - 1 == page);
            styleTab(tab);
        }
        pages.setOnCheckedChangeListener((group, id) -> {
            page = group.indexOfChild(group.findViewById(id));
            scroll.scrollTo(0, 0);
            refresh();
        });
        root.addView(pages, ExpressiveUi.widthMatch(this, 0, 12));
        periods = new RadioGroup(this);
        periods.setOrientation(LinearLayout.HORIZONTAL);
        for (int length : new int[]{28, 56, 84}) {
            RadioButton option = new RadioButton(this);
            option.setId(View.generateViewId());
            option.setText(getString(R.string.insights_weeks_count, length / 7));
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
        state.putInt("page", page);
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
        scanNeeded = true;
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
        summaries = null;
        generation++;
        BalanceData.removeHistoryListener(changed);
        body.removeAllViews();
        hide.setVisibility(View.GONE);
        periods.setVisibility(View.GONE);
        pages.setVisibility(View.GONE);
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
        body.removeAllViews();
        hide.setVisibility(masked ? View.GONE : View.VISIBLE);
        pages.setVisibility(hide.getVisibility());
        periods.setVisibility(!masked && page == CHARTS ? View.VISIBLE : View.GONE);
        if (masked) {
            generation++;
            scanNeeded = true;
            summaries = null;
            TextView show = ExpressiveUi.button(this, getString(R.string.insights_show), true);
            show.setOnClickListener(v -> { masked = false; refresh(); });
            body.addView(show);
            return;
        }
        if (scanning || scanNeeded) {
            showProgress(R.string.insights_updating_history);
            if (!scanning && !loading) startHistoryScan();
            return;
        }
        if (summaries != null && summaries.periods[0].today.equals(LocalDate.now())) {
            render(summaries.periods[days / 28 - 1]);
            if (scanWarning == R.string.insights_saved_only) {
                body.addView(ExpressiveUi.label(this, getString(scanWarning), 15, color(R.color.fg)),
                    0, ExpressiveUi.widthMatch(this, 0, 12));
            } else if (scanWarning != 0) {
                TextView retry = ExpressiveUi.button(this, getString(scanWarning), false);
                retry.setOnClickListener(v -> {
                    scanNeeded = true;
                    summaries = null;
                    refresh();
                });
                body.addView(retry, 0, ExpressiveUi.widthMatch(this, 0, 12));
            }
            return;
        }
        showProgress(R.string.insights_preparing);
        if (loading) return;
        loading = true;
        int request = generation;
        new Thread(() -> {
            Insights.Report data;
            try {
                data = Insights.load(getApplicationContext());
            } catch (Exception e) {
                data = null;
            }
            Insights.Report result = data;
            runOnUiThread(() -> {
                loading = false;
                if (!resumed || isFinishing() || masked || locked()) return;
                if (request == generation) {
                    if (result == null) {
                        scanNeeded = true;
                        render(null);
                        return;
                    }
                    summaries = result;
                }
                refresh();
            });
        }, "BankInsights").start();
    }

    private void showProgress(int message) {
        LinearLayout row = ExpressiveUi.row(this);
        row.addView(new ProgressBar(this), dp(32), dp(32));
        TextView label = ExpressiveUi.label(this, getString(message), 15, color(R.color.fg));
        label.setPaddingRelative(dp(12), 0, 0, 0);
        row.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        body.addView(row, ExpressiveUi.widthMatch(this, 12, 12));
    }

    private void startHistoryScan() {
        scanning = true;
        scanNeeded = false;
        Context app = historyContextForTest != null ? historyContextForTest : getApplicationContext();
        OnboardingScan preparation = OnboardingScan.current();
        new Thread(() -> {
            int warning = updateHistory(app, preparation);
            runOnUiThread(() -> {
                scanning = false;
                scanWarning = warning;
                refresh();
            });
        }, "InsightsHistory").start();
    }

    private static int updateHistory(Context app, OnboardingScan preparation) {
        try {
            if (app.checkSelfPermission(android.Manifest.permission.READ_SMS)
                    != PackageManager.PERMISSION_GRANTED) return R.string.insights_saved_only;
            if (preparation != null && preparation.awaitHistory()) {
                OnboardingScan.PreparedBalances prepared = preparation.awaitBalances();
                if (prepared != null && prepared.outcome.succeeded()
                        && preparation.inboxUnchanged(prepared)) return 0;
            }
            // Dashboard balance scans have a separate checkpoint. Only history feeds Insights.
            if (BalanceData.scanHistoryOutcome(app, null).succeeded()) return 0;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException unavailable) {
            // Keep saved transactions available even when the provider fails.
        }
        return R.string.insights_update_failed;
    }

    int dp(int value) { return ExpressiveUi.dp(this, value); }
    int color(int res) { return ExpressiveUi.color(this, res); }

    private void styleTab(RadioButton tab) {
        tab.setTextColor(color(tab.isChecked() ? R.color.expressive_on_primary : R.color.fg));
        tab.setBackground(ExpressiveUi.ripple(this, ExpressiveUi.shape(this,
            tab.isChecked() ? color(R.color.expressive_primary) : android.graphics.Color.TRANSPARENT, 24)));
    }

    LinearLayout explanation(LinearLayout card) {
        TextView button = ExpressiveUi.button(this, getString(R.string.insights_more_info), false);
        LinearLayout info = ExpressiveUi.column(this);
        info.setVisibility(View.GONE);
        button.setOnClickListener(v -> {
            boolean open = info.getVisibility() == View.GONE;
            info.setVisibility(open ? View.VISIBLE : View.GONE);
            button.setText(open ? R.string.insights_less_info : R.string.insights_more_info);
        });
        card.addView(button, ExpressiveUi.widthMatch(this, 12, 0));
        card.addView(info);
        return info;
    }

    private LinearLayout section(int title, Object... args) {
        LinearLayout card = ExpressiveUi.card(this, color(R.color.panel), ExpressiveUi.RADIUS_CARD, 18);
        TextView heading = ExpressiveUi.heading(this, getString(title, args), 20);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        card.addView(heading);
        body.addView(card, ExpressiveUi.widthMatch(this, 0, 12));
        return card;
    }

    void line(LinearLayout parent, String text) {
        parent.addView(ExpressiveUi.label(this, text, 15, color(R.color.fg)),
            ExpressiveUi.widthMatch(this, 8, 0));
    }

    String date(LocalDate date) {
        boolean iran = RegionHelper.isIran(this), fa = LocaleHelper.isPersian(this);
        CalDate d = CalDate.fromGregorian(date.getYear(), date.getMonthValue(), date.getDayOfMonth(), iran);
        String s = d.day + " " + CalDate.monthName(d.month, iran, fa) + " " + d.year;
        return fa ? HistoryActivity.faDigitsString(s) : s;
    }

    String range(LocalDate start, int days) {
        return getString(R.string.insights_range, date(start), date(start.plusDays(days - 1)));
    }

    String amount(int label, BigInteger value) {
        return getString(label, "\u2066" + CurrencyHelper.amountExact(this, value) + "\u2069 "
            + CurrencyHelper.label(this));
    }

    private String money(BigInteger value) { return amount(R.string.insights_value, value); }

    private void highlight(LinearLayout card, String text) {
        TextView value = ExpressiveUi.heading(this, text, 23);
        value.setTextColor(color(R.color.expressive_primary));
        card.addView(value, ExpressiveUi.widthMatch(this, 8, 0));
    }

    private void note(LinearLayout card, int text) {
        card.addView(ExpressiveUi.label(this, getString(text), 14, color(R.color.muted)),
            ExpressiveUi.widthMatch(this, 10, 0));
    }

    private void monthOverview() {
        MonthComparison months = summaries.months;
        MonthComparison.Period current = months.throughYesterday;
        LinearLayout card = section(R.string.insights_month);
        if (current.days == 0) {
            line(card, getString(R.string.insights_first_day));
        } else {
            line(card, range(current.start, current.days));
            if (current.count == 0) line(card, getString(R.string.insights_empty));
            else highlight(card, money(current.withdrawals));
            MonthComparison.Pair pair = months.toDate;
            if (!current.covered) line(card, getString(R.string.insights_partial));
            else if (pair.previous.covered && pair.previous.count > 0 && pair.current.count > 0) {
                if (pair.current.days < current.days) {
                    line(card, getString(R.string.insights_short_month, range(pair.current.start, pair.current.days),
                        money(pair.current.withdrawals)));
                }
                line(card, getString(R.string.insights_then, range(pair.previous.start, pair.previous.days),
                    money(pair.previous.withdrawals)));
                line(card, difference(pair));
            }
        }
        note(card, R.string.insights_scope);
    }

    private String monthName(LocalDate first) {
        boolean iran = RegionHelper.isIran(this);
        CalDate d = CalDate.fromGregorian(first.getYear(), first.getMonthValue(), first.getDayOfMonth(), iran);
        return CalDate.monthName(d.month, iran, LocaleHelper.isPersian(this));
    }

    private String difference(MonthComparison.Pair months) {
        BigInteger change = months.current.withdrawals.subtract(months.previous.withdrawals);
        int label = change.signum() == 0 ? R.string.insights_same
            : change.signum() > 0 ? R.string.insights_more : R.string.insights_less;
        return getString(label, monthName(months.current.start), monthName(months.previous.start), money(change.abs()));
    }

    private void completedMonths() {
        MonthComparison.Pair months = summaries.months.complete;
        LinearLayout card = section(R.string.insights_months);
        boolean compare = months.previous.covered && months.previous.count > 0 && months.current.count > 0;
        if (compare) highlight(card, difference(months));
        BigInteger max = months.current.withdrawals.max(months.previous.withdrawals)
            .max(months.current.deposits).max(months.previous.deposits).max(BigInteger.ONE);
        for (MonthComparison.Period m : new MonthComparison.Period[]{months.current, months.previous}) {
            card.addView(ExpressiveUi.heading(this, range(m.start, m.days), 17),
                ExpressiveUi.widthMatch(this, 16, 0));
            if (m.count == 0) {
                line(card, getString(R.string.insights_empty));
                continue;
            }
            if (!m.covered) line(card, getString(R.string.insights_partial));
            line(card, amount(R.string.insights_out, m.withdrawals));
            bar(card, (float) (m.withdrawals.doubleValue() / max.doubleValue()), R.color.history_wit_fg);
            line(card, amount(R.string.insights_in, m.deposits));
            bar(card, (float) (m.deposits.doubleValue() / max.doubleValue()), R.color.history_dep_fg);
            line(card, balanceChange(m.deposits, m.withdrawals));
        }
    }

    String balanceChange(BigInteger in, BigInteger out) {
        int sign = in.compareTo(out);
        return sign == 0 ? getString(R.string.insights_even) : amount(
            sign > 0 ? R.string.insights_surplus : R.string.insights_deficit, in.subtract(out).abs());
    }

    private void render(Insights data) {
        body.removeAllViews();
        if (data == null) {
            TextView retry = ExpressiveUi.button(this, getString(R.string.insights_retry), true);
            retry.setOnClickListener(v -> refresh());
            body.addView(retry);
            return;
        }
        if (page == OVERVIEW) {
            monthOverview();
            if (summaries.review != null) summaries.review.add(this, body);
            if (summaries.pressure != null) pressure(summaries.pressure);
            if (summaries.shift != null) summaries.shift.add(this, body);
            if (summaries.effect != null) summaries.effect.add(this, body);
            repeats(summaries.periods[2]);
            return;
        }
        if (page == PLAN) {
            if (summaries.replay != null) ReplayCard.add(this, section(R.string.replay_title), summaries.replay,
                summaries.pressure, data.today);
            else line(body, getString(R.string.replay_short));
            forecast(summaries.periods[1]);
            if (summaries.dues != null) summaries.dues.add(this, body);
            if (summaries.duesFailed) line(body, getString(R.string.replay_due_error));
            if (summaries.rhythm != null) summaries.rhythm.add(this, body);
            return;
        }
        completedMonths();
        body.addView(periods, ExpressiveUi.widthMatch(this, 0, 8));
        LinearLayout total = section(R.string.insights_weeks);
        LocalDate start = data.today.minusDays(data.days);
        line(total, range(start, data.days));
        if (!data.currentCovered) line(total, getString(R.string.insights_partial));
        if (data.count == 0) {
            line(total, getString(R.string.insights_empty));
        } else {
            note(total, R.string.insights_tap_week);
            WeeklyChart.add(this, total, data);
            LinearLayout patterns = section(R.string.insights_patterns, data.days / 7);
            if (data.withdrawalCount > 3 && data.withdrawals.signum() > 0) {
                Locale locale = getResources().getConfiguration().getLocales().get(0);
                NumberFormat share = NumberFormat.getPercentInstance(locale);
                share.setMaximumFractionDigits(1);
                if (data.peakDay >= 1 && data.peakDay <= 7) {
                    line(patterns, getString(R.string.insights_peak,
                        DayOfWeek.of(data.peakDay).getDisplayName(TextStyle.FULL, locale),
                        share.format(data.peakAmount.doubleValue() / data.withdrawals.doubleValue())));
                }
                int firstDay = RegionHelper.isIran(this) ? 5 : java.time.temporal.WeekFields.of(locale).getFirstDayOfWeek().getValue() - 1;
                for (int i = 0; i < 7; i++) {
                    int day = (firstDay + i) % 7;
                    BigInteger value = data.weekdays[day];
                    String name = DayOfWeek.of(day + 1).getDisplayName(TextStyle.FULL, locale);
                    line(patterns, getString(R.string.insights_weekday, name, CurrencyHelper.amountExact(this, value),
                        CurrencyHelper.label(this), share.format(value.doubleValue() / data.withdrawals.doubleValue())));
                    bar(patterns, (float) (value.doubleValue() / data.peakAmount.doubleValue()), R.color.history_wit_fg);
                }
                line(patterns, getString(R.string.insights_three,
                    share.format(data.topThree.doubleValue() / data.withdrawals.doubleValue())));
            } else line(patterns, getString(R.string.insights_sparse));
        }
        BehaviorCards.add(this, body, data);
        body.addView(ExpressiveUi.label(this, getString(R.string.insights_scope), 14, color(R.color.muted)),
            ExpressiveUi.widthMatch(this, 0, 20));
    }

    private void bar(LinearLayout card, float fraction, int fillColor) {
        LinearLayout track = ExpressiveUi.row(this);
        track.setBackground(ExpressiveUi.shape(this, color(R.color.expressive_surface_container_high), 4));
        track.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        track.setWeightSum(1);
        View fill = new View(this);
        fill.setBackground(ExpressiveUi.shape(this, color(fillColor), 4));
        track.addView(fill, new LinearLayout.LayoutParams(0, -1, fraction));
        LinearLayout.LayoutParams p = ExpressiveUi.widthMatch(this, 4, 2);
        p.height = dp(7);
        card.addView(track, p);
    }

    private void pressure(BalancePressure p) {
        if (p.observed < 12 || p.strained == 0 && p.belowTypical == 0) return;
        LinearLayout card = section(R.string.pressure_title);
        BalancePressure.Warning w = p.warning;
        if (w != null) {
            highlight(card, amount(R.string.pressure_threshold, w.threshold));
        }
        if (p.exampleDate != null) {
            line(card, getString(R.string.pressure_example, date(p.exampleDate), money(p.exampleDebit),
                money(p.exampleLeft)));
            note(card, R.string.pressure_advice);
        } else {
            line(card, getString(R.string.pressure_low, p.belowTypical,
                CurrencyHelper.amountExact(this, p.typical), CurrencyHelper.label(this)));
        }
        card = explanation(card);
        if (w != null) {
            line(card, getString(R.string.pressure_test));
            NumberFormat share = NumberFormat.getPercentInstance(getResources().getConfiguration().getLocales().get(0));
            line(card, getString(R.string.pressure_large, money(w.threshold), share.format((double) w.largeHits / w.large), w.large));
            line(card, getString(R.string.pressure_small, money(w.threshold), share.format((double) w.smallHits / w.small), w.small));
        }
        if (p.nearEmpty > 0) line(card, getString(R.string.pressure_severe, p.nearEmpty, date(p.lastNearEmpty)));
        line(card, getString(R.string.pressure_limits, p.observed, p.withdrawals));
    }

    private void repeats(Insights data) {
        if (!data.repeats.isEmpty()) {
            LinearLayout repeats = section(R.string.insights_repeats);
            for (RepeatedFlow f : data.repeats.subList(0, Math.min(3, data.repeats.size()))) {
                int timing = f.maxGap <= 8 ? R.string.insights_weekly : f.maxGap <= 15
                    ? R.string.insights_fortnight : R.string.insights_monthly;
                highlight(repeats, amount(f.amount.signum() > 0 ? R.string.insights_credit : R.string.insights_debit,
                    f.amount.abs()));
                line(repeats, getString(R.string.insights_seen, getString(timing), f.count, date(f.latest)));
                String next = f.nextStart.equals(f.nextEnd) ? date(f.nextStart)
                    : getString(R.string.insights_range, date(f.nextStart), date(f.nextEnd));
                line(repeats, getString(R.string.insights_next, next));
            }
            note(repeats, R.string.insights_repeats_note);
        }
    }

    private void forecast(Insights data) {
        LinearLayout forecast = section(R.string.insights_forecast);
        line(forecast, range(data.today, 7));
        if (data.forecast != null && data.error != null) {
            highlight(forecast, amount(R.string.insights_estimate, data.forecast));
            line(forecast, amount(R.string.insights_error, data.error));
        } else {
            line(forecast, getString(data.forecastHistory ? R.string.insights_unstable : R.string.insights_unavailable));
            if (data.currentCovered && data.middleLow.signum() > 0) {
                line(forecast, data.middleLow.equals(data.middleHigh)
                    ? amount(R.string.insights_recent_same, data.middleLow)
                    : getString(R.string.insights_recent_range, money(data.middleLow), money(data.middleHigh)));
            }
            if (summaries.periods[0].currentCovered) {
                line(forecast, amount(R.string.insights_last_week, data.out[data.out.length - 1]));
            }
        }
        for (RepeatedFlow f : summaries.periods[2].repeats) {
            if (f.amount.signum() < 0 && f.nextStart.isBefore(data.today.plusDays(7))) {
                line(forecast, getString(R.string.insights_check_repeat, money(f.amount.abs()), date(f.nextStart)));
                break;
            }
        }
        note(forecast, R.string.insights_scope);
    }
}
