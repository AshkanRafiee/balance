package com.ashkanrafiee.balance;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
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
    private int days = 28;
    private LockOverlay lock;
    private boolean resumed, loading, scanNeeded, scanning;
    private int generation, scanWarning;
    Context historyContextForTest;
    private Insights.Report summaries;
    private final Runnable changed = () -> runOnUiThread(() -> {
        // A scan can notify on failure too. Its completion always reads the latest store.
        if (scanning || !resumed) return;
        generation++;
        summaries = null;
        refresh();
    });

    private final BroadcastReceiver clockChanged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            changed.run();
        }
    };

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
        root.addView(bar, ExpressiveUi.widthMatch(this, 0, 12));
        ScrollView scroll = new ScrollView(this);
        if (state != null) days = state.getInt("days", 28);
        body = ExpressiveUi.column(this);
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        host.addView(root);
        lock = new LockOverlay(this);
        lock.setVisibility(View.GONE);
        lock.setUnlockListener(this::refresh);
        lock.setCancelListener(this::finish);
        host.addView(lock);
        setContentView(host);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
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
        lock.setAutoFingerprintEnabled(true);
        IntentFilter clock = new IntentFilter(Intent.ACTION_DATE_CHANGED);
        clock.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        clock.addAction(Intent.ACTION_TIME_CHANGED);
        registerReceiver(clockChanged, clock);
        scanNeeded = true;
        BalanceData.addHistoryListener(changed);
        if (locked()) lock.showLock();
        else {
            lock.hide();
            refresh();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        lock.setAutoFingerprintEnabled(false);
        unregisterReceiver(clockChanged);
        summaries = null;
        generation++;
        BalanceData.removeHistoryListener(changed);
        body.removeAllViews();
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
        if (scanning || scanNeeded) {
            showProgress(R.string.insights_updating_history);
            if (!scanning && !loading) startHistoryScan();
            return;
        }
        if (summaries != null && summaries.periods[0].today.equals(LocalDate.now())) {
            render();
            if (scanWarning == R.string.insights_saved_only) {
                body.addView(ExpressiveUi.label(this, getString(scanWarning), 16, color(R.color.warn)),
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
                if (!resumed || isFinishing() || locked()) return;
                if (request == generation) {
                    if (result == null) {
                        scanNeeded = true;
                        body.removeAllViews();
                        render();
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

    LinearLayout section(LinearLayout parent, int title, Object... args) {
        LinearLayout card = ExpressiveUi.card(this, color(R.color.panel), ExpressiveUi.RADIUS_CARD, 18);
        TextView heading = ExpressiveUi.heading(this, getString(title, args), 20);
        heading.setTextColor(color(R.color.expressive_primary));
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        card.addView(heading);
        parent.addView(card, ExpressiveUi.widthMatch(this, 0, 16));
        return card;
    }

    void line(LinearLayout parent, String text) {
        TextView label = ExpressiveUi.label(this, text, 16, color(R.color.fg));
        label.setLineSpacing(0, 1.1f);
        parent.addView(label, ExpressiveUi.widthMatch(this, 8, 0));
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

    void highlight(LinearLayout card, String text, int direction, int size) {
        TextView value = ExpressiveUi.heading(this, text, size);
        value.setTextColor(color(direction > 0 ? R.color.history_dep_fg
            : direction < 0 ? R.color.history_wit_fg : R.color.fg));
        card.addView(value, ExpressiveUi.widthMatch(this, 12, 0));
    }

    private void note(LinearLayout card, int text) {
        TextView note = ExpressiveUi.label(this, getString(text), 15, color(R.color.muted));
        note.setLineSpacing(0, 1.1f);
        card.addView(note, ExpressiveUi.widthMatch(this, 10, 0));
    }

    private void partial(LinearLayout card) {
        card.addView(ExpressiveUi.label(this, getString(R.string.insights_partial), 16, color(R.color.warn)),
            ExpressiveUi.widthMatch(this, 8, 0));
    }

    private void monthOverview() {
        MonthComparison months = summaries.months;
        MonthComparison.Period current = months.throughYesterday;
        LinearLayout card = section(body, R.string.insights_month);
        if (current.days == 0) {
            line(card, getString(R.string.insights_first_day));
        } else {
            line(card, range(current.start, current.days));
            if (current.count == 0) line(card, getString(R.string.insights_empty));
            else highlight(card, money(current.withdrawals), -current.withdrawals.signum(), 24);
            MonthComparison.Pair pair = months.toDate;
            if (!current.covered) partial(card);
            else if (pair.previous.covered && pair.previous.count > 0 && pair.current.count > 0) {
                if (pair.current.days < current.days) {
                    line(card, getString(R.string.insights_short_month, range(pair.current.start, pair.current.days),
                        money(pair.current.withdrawals)));
                }
                line(card, getString(R.string.insights_then, range(pair.previous.start, pair.previous.days),
                    money(pair.previous.withdrawals)));
                difference(card, pair);
            }
        }
        note(card, R.string.insights_scope);
    }

    private String monthName(LocalDate first) {
        boolean iran = RegionHelper.isIran(this);
        CalDate d = CalDate.fromGregorian(first.getYear(), first.getMonthValue(), first.getDayOfMonth(), iran);
        return CalDate.monthName(d.month, iran, LocaleHelper.isPersian(this));
    }

    private void difference(LinearLayout card, MonthComparison.Pair months) {
        BigInteger change = months.current.withdrawals.subtract(months.previous.withdrawals);
        int label = change.signum() == 0 ? R.string.insights_same
            : change.signum() > 0 ? R.string.insights_more : R.string.insights_less;
        highlight(card, getString(label, monthName(months.current.start), monthName(months.previous.start),
            money(change.abs())), -change.signum(), 18);
    }

    private void completedMonths() {
        MonthComparison.Pair months = summaries.months.complete;
        LinearLayout card = section(body, R.string.insights_months);
        boolean compare = months.previous.covered && months.previous.count > 0 && months.current.count > 0;
        if (compare) difference(card, months);
        BigInteger max = months.current.withdrawals.max(months.previous.withdrawals)
            .max(months.current.deposits).max(months.previous.deposits).max(BigInteger.ONE);
        for (MonthComparison.Period m : new MonthComparison.Period[]{months.current, months.previous}) {
            card.addView(ExpressiveUi.heading(this, range(m.start, m.days), 17),
                ExpressiveUi.widthMatch(this, 16, 0));
            if (m.count == 0) {
                line(card, getString(R.string.insights_empty));
                continue;
            }
            if (!m.covered) partial(card);
            highlight(card, amount(R.string.insights_out, m.withdrawals), -m.withdrawals.signum(), 17);
            bar(card, (float) (m.withdrawals.doubleValue() / max.doubleValue()), R.color.history_wit_fg);
            highlight(card, amount(R.string.insights_in, m.deposits), m.deposits.signum(), 17);
            bar(card, (float) (m.deposits.doubleValue() / max.doubleValue()), R.color.history_dep_fg);
            highlight(card, balanceChange(m.deposits, m.withdrawals), m.deposits.compareTo(m.withdrawals), 17);
        }
    }

    String balanceChange(BigInteger in, BigInteger out) {
        int sign = in.compareTo(out);
        return sign == 0 ? getString(R.string.insights_even) : amount(
            sign > 0 ? R.string.insights_surplus : R.string.insights_deficit, in.subtract(out).abs());
    }

    private void render() {
        if (summaries == null) {
            TextView retry = ExpressiveUi.button(this, getString(R.string.insights_retry), true);
            retry.setOnClickListener(v -> refresh());
            body.addView(retry);
            return;
        }
        monthOverview();
        if (summaries.review != null) summaries.review.add(this, body);
        if (summaries.replay != null) ReplayCard.add(this, section(body, R.string.replay_title),
            summaries.replay, summaries.periods[0].today);
        else line(body, getString(R.string.replay_short));
        if (summaries.dues != null) summaries.dues.add(this, body);
        if (summaries.duesFailed) line(body, getString(R.string.replay_due_error));
        repeats(summaries.periods[2]);
        if (summaries.shift != null) summaries.shift.add(this, body);
        if (summaries.effect != null) summaries.effect.add(this, body);
        completedMonths();
        weeks();
    }

    private void weeks() {
        LinearLayout card = section(body, R.string.insights_weeks);
        RadioGroup periods = new RadioGroup(this);
        LinearLayout total = ExpressiveUi.column(this);
        LinearLayout weekly = ExpressiveUi.column(this);
        card.addView(periods, ExpressiveUi.widthMatch(this, 8, 0));
        card.addView(total);
        body.addView(weekly);
        int widest = 0;
        for (int length : new int[]{28, 56, 84}) {
            RadioButton option = new RadioButton(this);
            option.setId(View.generateViewId());
            option.setText(getString(R.string.insights_weeks_count, length / 7));
            option.setTextColor(color(R.color.fg));
            option.setMinHeight(dp(48));
            option.measure(0, 0);
            widest = Math.max(widest, option.getMeasuredWidth());
            periods.addView(option, new RadioGroup.LayoutParams(-1, -2));
            option.setChecked(days == length);
            option.setOnCheckedChangeListener((button, checked) -> {
                if (checked && days != length && summaries != null) {
                    days = length;
                    renderWeeks(total, weekly);
                }
            });
        }
        int rowWidth = widest * periods.getChildCount();
        periods.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            boolean fits = r - l >= rowWidth;
            int orientation = fits ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL;
            if (periods.getOrientation() == orientation) return;
            periods.setOrientation(orientation);
            for (int i = 0; i < periods.getChildCount(); i++) {
                periods.getChildAt(i).setLayoutParams(new RadioGroup.LayoutParams(fits ? 0 : -1, -2, fits ? 1 : 0));
            }
        });
        renderWeeks(total, weekly);
    }

    private void renderWeeks(LinearLayout total, LinearLayout weekly) {
        total.removeAllViews();
        weekly.removeAllViews();
        Insights data = summaries.periods[days / 28 - 1];
        LocalDate start = data.today.minusDays(data.days);
        line(total, range(start, data.days));
        if (!data.currentCovered) partial(total);
        if (data.count == 0) {
            line(total, getString(R.string.insights_empty));
        } else {
            note(total, R.string.insights_tap_week);
            WeeklyChart.add(this, total, data);
            LinearLayout patterns = section(weekly, R.string.insights_patterns, data.days / 7);
            if (data.withdrawalCount > 3 && data.withdrawals.signum() > 0) {
                if (!data.patternTotal.equals(data.withdrawals)) note(patterns, R.string.insights_outliers);
                Locale locale = getResources().getConfiguration().getLocales().get(0);
                NumberFormat share = NumberFormat.getPercentInstance(locale);
                share.setMaximumFractionDigits(1);
                line(total, getString(R.string.insights_three,
                    share.format(data.topThree.doubleValue() / data.withdrawals.doubleValue())));
                if (data.peakDay >= 1 && data.peakDay <= 7) {
                    line(patterns, getString(R.string.insights_peak,
                        DayOfWeek.of(data.peakDay).getDisplayName(TextStyle.FULL, locale),
                        share.format(data.peakAmount.doubleValue() / data.patternTotal.doubleValue())));
                }
                int firstDay = RegionHelper.isIran(this) ? 5 : java.time.temporal.WeekFields.of(locale).getFirstDayOfWeek().getValue() - 1;
                for (int i = 0; i < 7; i++) {
                    int day = (firstDay + i) % 7;
                    BigInteger value = data.weekdays[day];
                    String name = DayOfWeek.of(day + 1).getDisplayName(TextStyle.FULL, locale);
                    line(patterns, getString(R.string.insights_weekday, name, CurrencyHelper.amountExact(this, value),
                        CurrencyHelper.label(this), share.format(value.doubleValue() / data.patternTotal.doubleValue())));
                    bar(patterns, (float) (value.doubleValue() / data.peakAmount.doubleValue()), R.color.history_wit_fg);
                }
            } else line(patterns, getString(R.string.insights_sparse));
        }
        BehaviorCards.add(this, weekly, data);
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

    private void repeats(Insights data) {
        if (!data.repeats.isEmpty()) {
            LinearLayout repeats = section(body, R.string.insights_repeats);
            for (RepeatedFlow f : data.repeats.subList(0, Math.min(3, data.repeats.size()))) {
                int timing = f.maxGap <= 8 ? R.string.insights_weekly : f.maxGap <= 15
                    ? R.string.insights_fortnight : R.string.insights_monthly;
                highlight(repeats, amount(f.amount.signum() > 0 ? R.string.insights_credit : R.string.insights_debit,
                    f.amount.abs()), f.amount.signum(), 19);
                line(repeats, getString(R.string.insights_seen, getString(timing), f.count, date(f.latest)));
                String next = f.nextStart.equals(f.nextEnd) ? date(f.nextStart)
                    : getString(R.string.insights_range, date(f.nextStart), date(f.nextEnd));
                line(repeats, getString(R.string.insights_next, next));
            }
            note(repeats, R.string.insights_repeats_note);
        }
    }
}
