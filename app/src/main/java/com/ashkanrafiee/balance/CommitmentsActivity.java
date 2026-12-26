package com.ashkanrafiee.balance;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.TextKeyListener;
import android.view.Gravity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/** User-defined commitments: loans, debts, subscriptions and anything else the user names.
 *
 *  <p>The app never categorizes — the name is the user's own words and the grounding is
 *  technical: the schedule below, the per-month and total figures, and (when enabled) the
 *  reminders. Amounts are signed: paying out is negative, receiving is positive. The screen
 *  shows every overdue due plus the coming twelve months grouped under their years, so an
 *  open-ended commitment reads as a continuing series rather than an infinite sum, and the
 *  totals say exactly which window they cover. */
public final class CommitmentsActivity extends Activity {

    /** How many upcoming months the screen covers, starting with the current one. */
    static final int WINDOW_MONTHS = 12;
    /** How many overdue rows render before the rest collapse into a "+N older" line. */
    static final int MAX_OVERDUE_ROWS = 50;
    /** Row budget for older paid history and overdue reminder planning, never a monetary limit. */
    static final int MAX_OVERDUE_OCCURRENCES = 2048;

    /** One due day of one commitment on screen. */
    static final class Row {
        final Commitment commitment;
        final long date;
        final boolean settled;
        final long amount;
        Row(Commitment commitment, long date, boolean settled) {
            this.commitment = commitment;
            this.date = date;
            this.settled = settled;
            this.amount = commitment.amountAt(date);
        }
    }

    /** One calendar month of dues, with its own totals. */
    static final class MonthGroup {
        final int year;
        final int month;
        BigInteger pay = BigInteger.ZERO;
        BigInteger receive = BigInteger.ZERO;
        final List<Row> rows = new ArrayList<>();
        MonthGroup(int year, int month) {
            this.year = year;
            this.month = month;
        }
    }

    /** Everything the screen renders: the overdue dues and the windowed months, with the
     *  totals over exactly what is shown (settled dues are displayed but never summed), plus
     *  the current month's share the hero reports together with the overdue dues. */
    static final class Summary {
        final List<Row> overdue = new ArrayList<>();
        final List<MonthGroup> settledMonths = new ArrayList<>();
        final List<MonthGroup> months = new ArrayList<>();
        BigInteger overduePay = BigInteger.ZERO;
        BigInteger overdueReceive = BigInteger.ZERO;
        long overdueCount;
        BigInteger payTotal = BigInteger.ZERO;
        BigInteger receiveTotal = BigInteger.ZERO;
        BigInteger thisMonthPay = BigInteger.ZERO;
        BigInteger thisMonthReceive = BigInteger.ZERO;

        BigInteger remainingPay() {
            return overduePay.add(thisMonthPay);
        }

        BigInteger remainingReceive() {
            return overdueReceive.add(thisMonthReceive);
        }
    }

    /** Groups commitments into the screen's window: every unsettled-or-not overdue due, then the
     *  next {@code upcomingMonths} calendar months with their dues. Pure and headless, so the
     *  instrumented tests pin the grouping without touching a view. */
    static Summary summarize(List<Commitment> commitments, CalendarSystem cal, long nowMs,
            int upcomingMonths) {
        Summary summary = new Summary();
        if (commitments == null || cal == null) return summary;
        int[] currentCivil = Commitment.civilDay(nowMs, cal);
        java.time.LocalDate firstDay = CommitmentSchedule.civilDate(cal, currentCivil[0],
            currentCivil[1], 1);
        java.time.LocalDate lastOverdueDay = firstDay.minusDays(1);
        for (Commitment c : commitments) {
            if (c == null) continue;
            CommitmentOutstanding overdue = new CommitmentOutstanding(c, cal, lastOverdueDay);
            summary.overdueCount += overdue.count;
            if (c.isPayment()) summary.overduePay = summary.overduePay.add(overdue.amount);
            else summary.overdueReceive = summary.overdueReceive.add(overdue.amount);
            overdue.visitLatest(false, MAX_OVERDUE_ROWS,
                at -> addOverdueRow(summary, new Row(c, at, false)));
            overdue.visitLatest(true, MAX_OVERDUE_OCCURRENCES, at -> {
                int[] civil = c.dueCivil(at, cal);
                MonthGroup group = null;
                for (MonthGroup candidate : summary.settledMonths) {
                    if (candidate.year == civil[0] && candidate.month == civil[1]) {
                        group = candidate;
                        break;
                    }
                }
                if (group == null) {
                    group = new MonthGroup(civil[0], civil[1]);
                    summary.settledMonths.add(group);
                }
                for (Row existing : group.rows)
                    if (existing.date == at && existing.commitment.id.equals(c.id)) return;
                group.rows.add(new Row(c, at, true));
            });
        }
        summary.overdue.sort((x, y) -> {
            int byDate = Long.compare(y.date, x.date);
            return byDate != 0 ? byDate : x.commitment.name.compareTo(y.commitment.name);
        });
        for (MonthGroup group : summary.settledMonths) {
            group.rows.sort((x, y) -> {
                int byDate = Long.compare(x.date, y.date);
                return byDate != 0 ? byDate : x.commitment.name.compareTo(y.commitment.name);
            });
        }
        summary.settledMonths.sort((x, y) -> {
            if (x.year != y.year) return Integer.compare(y.year, x.year);
            return Integer.compare(y.month, x.month);
        });
        int year = currentCivil[0];
        int month = currentCivil[1];
        List<MonthGroup> windowMonths = new ArrayList<>();
        for (int i = 0; i < upcomingMonths; i++) {
            windowMonths.add(new MonthGroup(year, month));
            month++;
            if (month > 12) {
                month = 1;
                year++;
            }
        }
        if (!windowMonths.isEmpty()) {
            MonthGroup last = windowMonths.get(windowMonths.size() - 1);
            java.time.LocalDate afterWindow = CommitmentSchedule.civilDate(cal, last.year,
                last.month, cal.daysInMonth(last.year, last.month)).plusDays(1);
            for (Commitment c : commitments) {
                if (c == null) continue;
                CommitmentSchedule schedule = c.scheduleForDisplay(cal);
                long from = schedule.instant(firstDay), through = schedule.instant(afterWindow) - 1;
                schedule.visit(c.frequency, from, through, at -> {
                    int[] dueCivil = c.dueCivil(at, cal);
                    MonthGroup group = null;
                    for (MonthGroup candidate : windowMonths) {
                        if (candidate.year == dueCivil[0] && candidate.month == dueCivil[1]) {
                            group = candidate;
                            break;
                        }
                    }
                    if (group == null) return;
                    Row row = new Row(c, at, c.isSettled(at));
                    group.rows.add(row);
                    if (!row.settled) {
                        BigInteger amount = BigInteger.valueOf(row.amount);
                        if (c.isPayment()) group.pay = group.pay.add(amount);
                        else group.receive = group.receive.add(amount);
                    }
                }, -1);
            }
        }
        for (MonthGroup group : windowMonths) {
            group.rows.sort((x, y) -> {
                int byDate = Long.compare(x.date, y.date);
                return byDate != 0 ? byDate : x.commitment.name.compareTo(y.commitment.name);
            });
            if (!group.rows.isEmpty()) summary.months.add(group);
        }
        summary.payTotal = summary.overduePay;
        summary.receiveTotal = summary.overdueReceive;
        for (MonthGroup group : summary.months) {
            summary.payTotal = summary.payTotal.add(group.pay);
            summary.receiveTotal = summary.receiveTotal.add(group.receive);
        }
        for (MonthGroup group : summary.months) {
            if (group.year == currentCivil[0] && group.month == currentCivil[1]) {
                summary.thisMonthPay = group.pay;
                summary.thisMonthReceive = group.receive;
                break;
            }
        }
        return summary;
    }

    private static void addOverdueRow(Summary summary, Row row) {
        if (summary.overdue.size() < MAX_OVERDUE_ROWS) {
            summary.overdue.add(row);
            return;
        }
        int oldest = 0;
        for (int i = 1; i < summary.overdue.size(); i++)
            if (summary.overdue.get(i).date < summary.overdue.get(oldest).date) oldest = i;
        if (row.date > summary.overdue.get(oldest).date) summary.overdue.set(oldest, row);
    }

    private int fg, muted, accent, card, chipBg, depBg, warnBg, warnFg, negativeColor,
        positiveColor;
    private boolean iran;
    private boolean persian;
    private LinearLayout root;
    private AlertDialog manageDialogWindow;
    private AlertDialog activeDialog;
    private volatile int overviewGeneration;
    private boolean overviewLoading;
    private boolean overviewRefreshPending;
    /** Snapshots the open editor's typed input, while it is open. A pause inventories the form
     *  before the editor is dismissed, so the data survives the round-trip. */
    private java.util.function.Supplier<Draft> editorSnapshotter;
    /** Unfinished editor input from an editor dismissed by a pause (permission prompt, screen
     *  off, Home, settings link) instead of by save/cancel. Reopened on the next unlocked
     *  resume; never reopened over the lock. */
    private Draft pendingEditorDraft;
    /** Workers check admission again after waiting for the store, before reading or writing. */
    private volatile boolean pausing = true;
    private volatile boolean finishing;
    private LockOverlay lockOverlay;
    private ReminderTarget reminderTarget;
    private boolean reminderRevealPending;
    private View reminderCard;
    private boolean olderPaidExpanded;

    /** Keep the exact due across the lock and recreation, not a mutable 'next due' lookup. */
    static final class ReminderTarget {
        final String id;
        final long due;
        ReminderTarget(String id, long due) { this.id = id; this.due = due; }

        static ReminderTarget fromIntent(Intent intent) {
            if (intent == null) return null;
            String id = intent.getStringExtra(CommitmentReminders.EXTRA_ID);
            long due = intent.getLongExtra(CommitmentReminders.EXTRA_DUE, 0);
            if (id == null || id.isEmpty() || due <= 0) return null;
            // Match immutable PendingIntent identity as well as extras. Old id-only reminders
            // safely open the overview instead of guessing which installment they once meant.
            android.net.Uri uri = intent.getData();
            if (uri == null || !"balance".equals(uri.getScheme())
                    || !"commitment".equals(uri.getAuthority())) return null;
            List<String> path = uri.getPathSegments();
            if (path.size() != 2 || !id.equals(path.get(0))
                    || !Long.toString(due).equals(path.get(1))) return null;
            return new ReminderTarget(id, due);
        }

        Row resolve(List<Commitment> commitments) {
            for (Commitment c : commitments)
                if (id.equals(c.id) && c.hasOccurrence(due))
                    return new Row(c, due, c.isSettled(due));
            return null;
        }
    }
    private final Handler monthHandler = new Handler(Looper.getMainLooper());
    private final Runnable monthRefresh = () -> {
        render();
        scheduleMonthRefresh();
    };

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LocaleHelper.wrap(ThemeHelper.wrap(base)));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        ThemeColorHelper.apply(this);
        LargeScreenOrientation.apply(this);
        // A draft snapshotted before rotation or process death comes back with the screen; the
        // next unlocked resume reopens it, exactly like a plain pause round-trip.
        if (state != null) pendingEditorDraft = Draft.readFrom(state);
        if (state != null && state.getBoolean("reminder_navigation_saved", false)) {
            String id = state.getString("reminder_target_id");
            long due = state.getLong("reminder_target_due", 0);
            if (id != null && !id.isEmpty() && due > 0) reminderTarget = new ReminderTarget(id, due);
        } else reminderTarget = ReminderTarget.fromIntent(getIntent());
        reminderRevealPending = reminderTarget != null && (state == null
            || state.getBoolean("reminder_reveal_pending", true));
        iran = RegionHelper.isIran(this);
        persian = LocaleHelper.isPersian(this);
        fg = color(R.color.fg);
        muted = color(R.color.expressive_on_surface_variant);
        accent = color(R.color.expressive_primary);
        card = color(R.color.panel);
        chipBg = color(R.color.expressive_surface_container_high);
        depBg = color(R.color.history_dep_bg);
        warnBg = color(R.color.warn_bg);
        warnFg = color(R.color.warn);
        positiveColor = color(R.color.accent);
        negativeColor = color(R.color.negative);
        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(12), dp(20), dp(24));
        root.setOnApplyWindowInsetsListener((v, i) -> {
            int top, bottom, left, right;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets x =
                    i.getInsets(android.view.WindowInsets.Type.systemBars()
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
            v.setPadding(left + dp(16), top + dp(12), right + dp(16), bottom + dp(24));
            return i;
        });
        scroll.addView(root, new LinearLayout.LayoutParams(-1, -2));
        FrameLayout host = new FrameLayout(this);
        setContentView(host);
        int width = getResources().getConfiguration().screenWidthDp > 640 ? dp(640) : -1;
        host.addView(scroll, new FrameLayout.LayoutParams(width, -1, Gravity.CENTER_HORIZONTAL));
        lockOverlay = new LockOverlay(this);
        lockOverlay.setUnlockListener(() -> {
            updateSecureFlag();
            render();
            // An unlock is a resume the lifecycle never delivers: reopen a paused-away editor
            // here instead of leaving its draft stranded behind the lock.
            restorePendingEditor(null);
        });
        lockOverlay.setCancelListener(() -> lockOverlay.hide());
        host.addView(lockOverlay, new FrameLayout.LayoutParams(-1, -1));
        lockOverlay.setVisibility(View.GONE);
        updateSecureFlag();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (pendingEditorDraft != null) pendingEditorDraft.writeTo(out);
        out.putBoolean("reminder_navigation_saved", true);
        out.putBoolean("reminder_reveal_pending", reminderRevealPending);
        if (reminderTarget != null) {
            out.putString("reminder_target_id", reminderTarget.id);
            out.putLong("reminder_target_due", reminderTarget.due);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        ReminderTarget target = ReminderTarget.fromIntent(intent);
        if (target == null) return;
        if (editorSnapshotter != null) pendingEditorDraft = editorSnapshotter.get();
        boolean wasPausing = pausing;
        pausing = true;
        dismissActiveDialog();
        pausing = wasPausing;
        removeReminderCard();
        reminderTarget = target;
        reminderRevealPending = true;
        if (LockManager.isEnabled(this) && LockManager.isSessionLocked()) lockOverlay.showLock();
        updateSecureFlag();
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        pausing = false;
        // Re-arm reminders whenever the screen is seen: edits elsewhere, a restored backup or
        // a granted permission all land here before the next due.
        LockManager.cancelPendingLock();
        CommitmentReminders.scheduleAll(this);
        render();
        scheduleMonthRefresh();
        restorePendingEditor(null);
    }

    /** Reopens an editor dismissed by a pause with its typed data intact. Never over the lock:
     *  a locked resume keeps the draft for the unlock listener instead. The draft is consumed
     *  before reopening, so a failed open cannot loop back into itself. */
    private void restorePendingEditor(List<Commitment> commitments) {
        if (pendingEditorDraft == null || activeDialog != null || !canShowDue()) return;
        if (reminderTarget != null) return; // Reminder navigation takes priority; OK restores the draft.
        Draft draft = pendingEditorDraft;
        // A new series needs no store data. An existing one uses the fresh overview snapshot.
        if (draft.id != null && commitments == null) return;
        pendingEditorDraft = null;
        showEditor(draft.id == null ? null : findCommitment(commitments, draft.id), draft.id, draft);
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
    protected void onPause() {
        monthHandler.removeCallbacks(monthRefresh);
        // Inventory the open editor before it goes away: the permission prompt, the screen going
        // off, Home and the exact-alarm settings link all pause here, and the dismiss below must
        // not eat what was typed. Save/cancel/back dismiss without pausing, so those still drop
        // the draft in the dismiss listener.
        pausing = true;
        invalidateOverview();
        if (editorSnapshotter != null) pendingEditorDraft = editorSnapshotter.get();
        dismissActiveDialog();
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

    @Override
    protected void onDestroy() {
        pausing = true;
        monthHandler.removeCallbacks(monthRefresh);
        invalidateOverview();
        if (activeDialog instanceof DueEditor) activeDialog.dismiss();
        super.onDestroy();
    }

    @Override public void finish() {
        finishing = true;
        super.finish();
    }

    private void scheduleMonthRefresh() {
        monthHandler.removeCallbacks(monthRefresh);
        Calendar next = Calendar.getInstance();
        next.set(Calendar.HOUR_OF_DAY, 0);
        next.set(Calendar.MINUTE, 0);
        next.set(Calendar.SECOND, 0);
        next.set(Calendar.MILLISECOND, 0);
        next.add(Calendar.DAY_OF_MONTH, 1);
        monthHandler.postDelayed(monthRefresh,
            Math.max(1000L, next.getTimeInMillis() - System.currentTimeMillis()));
    }

    private void updateSecureFlag() {
        if (LockManager.isEnabled(this)) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    private void dismissActiveDialog() {
        editorSnapshotter = null;
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
        if (manageDialogWindow != null) {
            manageDialogWindow.dismiss();
            manageDialogWindow = null;
        }
    }

    /** How a recurring commitment ends: a fixed number of payments, an explicit end date,
     *  or open-ended. Stored models keep only the explicit end date — a count names that date —
     *  so these modes live in the editor alone. */
    static final int END_MODE_COUNT = 0;
    static final int END_MODE_END = 1;
    static final int END_MODE_OPEN = 2;

    /** Typed-but-unsaved editor input: every field as raw text, so half-typed values round-trip
     *  without parsing. Small enough for the saved-state bundle (rotation/process death); never
     *  written to disk. */
    static final class Draft {
        final String id; // null for a new commitment
        final String name;
        final String amount;
        final boolean pay;
        final int frequency;
        final String[] start; // raw year/month/day text
        final int endMode;
        final String count; // raw payment-count text
        final String[] end;
        final boolean remind;
        final String leadNumber;
        final int unit;

        Draft(String id, String name, String amount, boolean pay, int frequency, String[] start,
                int endMode, String count, String[] end, boolean remind, String leadNumber,
                int unit) {
            this.id = id;
            this.name = name;
            this.amount = amount;
            this.pay = pay;
            this.frequency = frequency;
            this.start = start;
            this.endMode = endMode;
            this.count = count;
            this.end = end;
            this.remind = remind;
            this.leadNumber = leadNumber;
            this.unit = unit;
        }

        void writeTo(Bundle out) {
            out.putBoolean("editor_draft", true);
            out.putString("editor_id", id);
            out.putString("editor_name", name);
            out.putString("editor_amount", amount);
            out.putBoolean("editor_pay", pay);
            out.putInt("editor_frequency", frequency);
            out.putStringArray("editor_start", start);
            out.putInt("editor_end_mode", endMode);
            out.putString("editor_count", count);
            out.putBoolean("editor_open_ended", endMode == END_MODE_OPEN);
            out.putStringArray("editor_end", end);
            out.putBoolean("editor_remind", remind);
            out.putString("editor_lead", leadNumber);
            out.putInt("editor_unit", unit);
        }

        static Draft readFrom(Bundle in) {
            if (in == null || !in.getBoolean("editor_draft", false)) return null;
            int endMode;
            if (in.containsKey("editor_end_mode")) {
                endMode = in.getInt("editor_end_mode", END_MODE_END);
                if (endMode < END_MODE_COUNT || endMode > END_MODE_OPEN) endMode = END_MODE_END;
            } else {
                endMode = in.getBoolean("editor_open_ended", false) ? END_MODE_OPEN
                    : END_MODE_END;
            }
            String count = in.getString("editor_count");
            return new Draft(in.getString("editor_id"), string(in, "editor_name"),
                string(in, "editor_amount"), in.getBoolean("editor_pay", true),
                in.getInt("editor_frequency", Commitment.MONTHLY),
                strings(in, "editor_start"), endMode, count == null ? "" : count,
                strings(in, "editor_end"), in.getBoolean("editor_remind", false),
                string(in, "editor_lead"), in.getInt("editor_unit", 2));
        }

        private static String string(Bundle in, String key) {
            String value = in.getString(key);
            return value == null ? "" : value;
        }

        private static String[] strings(Bundle in, String key) {
            String[] values = in.getStringArray(key);
            return values != null && values.length == 3 ? values : new String[]{"", "", ""};
        }
    }

    private void render() {
        overviewGeneration++;
        overviewRefreshPending = true;
        startOverviewLoad();
    }

    private void invalidateOverview() {
        overviewGeneration++;
        overviewRefreshPending = false;
    }

    private void startOverviewLoad() {
        if (overviewLoading || !overviewRefreshPending || !canShowDue()) return;
        if (root.getChildCount() == 0)
            root.addView(text(getString(R.string.commitments_loading), 14, muted));
        overviewLoading = true;
        overviewRefreshPending = false;
        int generation = overviewGeneration;
        Context app = getApplicationContext();
        ReminderTarget target = reminderTarget;
        new Thread(() -> {
            Overview result = loadOverview(app, target,
                () -> generation == overviewGeneration && canReadCommitments(app));
            runOnUiThread(() -> {
                overviewLoading = false;
                if (generation == overviewGeneration && canShowDue()) render(result);
                // Multiple requests while the worker is busy collapse into one fresh load.
                startOverviewLoad();
            });
        }, "commitments-overview").start();
    }

    private static final class Overview {
        final List<Commitment> commitments;
        final Summary summary;
        final Row reminderDue;

        Overview(List<Commitment> commitments, Summary summary, Row reminderDue) {
            this.commitments = commitments;
            this.summary = summary;
            this.reminderDue = reminderDue;
        }
    }

    private Overview loadOverview(Context context, ReminderTarget target,
            java.util.function.BooleanSupplier admitted) {
        final List<Commitment> commitments;
        try {
            synchronized (BalanceData.class) {
                if (!admitted.getAsBoolean()) return null;
                // The overview snapshot has detached settlement lists.
                commitments = BalanceData.readCommitments(context);
            }
        } catch (RuntimeException error) {
            // A transient store/read failure must not take down the activity during resume or look
            // like an empty commitments list. Show an explicit retry state instead.
            android.util.Log.w("CommitmentsActivity", "commitment screen read failed", error);
            return null;
        }
        if (!admitted.getAsBoolean()) return null;
        try {
            CalendarSystem cal = iran ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN;
            Summary summary = summarize(commitments, cal, System.currentTimeMillis(), WINDOW_MONTHS);
            return new Overview(commitments, summary, target == null ? null : target.resolve(commitments));
        } catch (RuntimeException error) {
            android.util.Log.w("CommitmentsActivity", "commitment summary calculation failed", error);
            return null;
        }
    }

    private void render(Overview overview) {
        reminderCard = null;
        if (overview == null) {
            renderLoadError();
            return;
        }
        root.removeAllViews();
        Summary summary = overview.summary;

        LinearLayout titleBar = new LinearLayout(this);
        titleBar.setOrientation(LinearLayout.HORIZONTAL);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = text(isRtl() ? "›" : "‹", 24, fg);
        back.setGravity(Gravity.CENTER);
        back.setTextDirection(View.TEXT_DIRECTION_LTR);
        back.setContentDescription(getString(R.string.history_back));
        back.setBackground(ExpressiveUi.ripple(this,
            ExpressiveUi.shape(this, chipBg, ExpressiveUi.RADIUS_PILL)));
        back.setOnClickListener(v -> finish());
        titleBar.addView(back, new LinearLayout.LayoutParams(
            dp(ExpressiveUi.MIN_TOUCH_DP), dp(ExpressiveUi.MIN_TOUCH_DP)));
        TextView title = heading(getString(R.string.commitments_title), 27);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.setMarginStart(dp(12));
        titleBar.addView(title, titleParams);
        root.addView(titleBar, margin(0, 0, 0, 12));

        heroCard(summary);
        buttonsRow();
        if (reminderTarget != null && canShowDue()) reminderDueCard(overview.reminderDue);

        if (overview.commitments.isEmpty()) {
            TextView empty = text(getString(R.string.commitments_empty_hint), 16, muted);
            empty.setGravity(Gravity.CENTER);
            empty.setLineSpacing(dp(2), 1.15f);
            empty.setPadding(dp(20), dp(24), dp(20), dp(24));
            empty.setBackground(ExpressiveUi.outline(this, card, ExpressiveUi.RADIUS_CARD,
                color(R.color.section_outline)));
            root.addView(empty, margin(0, 12, 0, 0));
        }
        if (!summary.overdue.isEmpty()) overdueCard(summary);
        if (!summary.settledMonths.isEmpty()) olderPaidMenu(summary);
        int lastYear = -1;
        for (MonthGroup group : summary.months) {
            if (group.year != lastYear) {
                lastYear = group.year;
                root.addView(yearHeader(group.year, yearPay(summary, lastYear),
                    yearReceive(summary, lastYear)), margin(4, 20, 4, 8));
            }
            root.addView(monthCard(group), margin(0, 0, 0, 16));
        }
        restorePendingEditor(overview.commitments);
    }

    private void renderLoadError() {
        root.removeAllViews();
        TextView message = text(getString(R.string.commitments_load_failed), 14, muted);
        message.setGravity(Gravity.CENTER);
        root.addView(message, margin(16, 48, 16, 16));
        TextView retry = ExpressiveUi.button(this,
            getString(R.string.commitments_retry), true);
        retry.setOnClickListener(v -> render());
        root.addView(retry, margin(16, 0, 16, 0));
    }

    /** A dedicated highlighted row also works for a very old paid due, a collapsed overdue due,
     * or a due outside the usual twelve-month window. No dialogs/details appear before unlock. */
    private void reminderDueCard(Row due) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = rounded(chipBg, 16);
        background.setStroke(dp(2), accent);
        box.setBackground(background);
        box.setPadding(dp(12), dp(12), dp(12), dp(12));
        box.addView(text(getString(R.string.commitment_reminder_due), 15, accent, medium()));
        View targetView;
        if (due == null) {
            TextView unavailable = text(getString(R.string.commitment_due_unavailable), 14, muted);
            unavailable.setTag("reminder-due-unavailable");
            box.addView(unavailable);
            targetView = unavailable;
        } else {
            LinearLayout line = occurrenceRow(due);
            line.setSelected(true);
            line.setTag("reminder-due:" + due.commitment.id + ":" + due.date);
            box.addView(line);
            targetView = line;
        }
        TextView close = ExpressiveUi.button(this, getString(android.R.string.ok), false);
        close.setOnClickListener(v -> {
            reminderTarget = null;
            reminderRevealPending = false;
            removeReminderCard();
            render();
            restorePendingEditor(null);
        });
        box.addView(close);
        root.addView(box, margin(0, 0, 0, 12));
        reminderCard = box;
        revealReminderAfterLayout(targetView, reminderTarget);
    }

    private void removeReminderCard() {
        if (reminderCard == null) return;
        root.removeView(reminderCard);
        reminderCard = null;
    }

    /** A warm screen may still be scrolled to a later month. Reveal this navigation once, after
     * layout and unlock; later refreshes must not pull the user away from their manual scroll. */
    private void revealReminderAfterLayout(View targetView, ReminderTarget target) {
        if (!reminderRevealPending) return;
        targetView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int left, int top, int right,
                    int bottom, int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (view.getWidth() <= 0 || view.getHeight() <= 0) return;
                view.removeOnLayoutChangeListener(this);
                view.post(() -> {
                    if (!reminderRevealPending || reminderTarget != target
                            || !view.isAttachedToWindow() || !canShowDue()) return;
                    reminderRevealPending = false;
                    view.requestRectangleOnScreen(new android.graphics.Rect(0, 0,
                        view.getWidth(), view.getHeight()), true);
                });
            }
        });
    }

    private BigInteger yearPay(Summary summary, int year) {
        BigInteger total = BigInteger.ZERO;
        for (MonthGroup group : summary.months)
            if (group.year == year) total = total.add(group.pay);
        return total;
    }

    private BigInteger yearReceive(Summary summary, int year) {
        BigInteger total = BigInteger.ZERO;
        for (MonthGroup group : summary.months)
            if (group.year == year) total = total.add(group.receive);
        return total;
    }

    private void heroCard(Summary summary) {
        LinearLayout hero = ExpressiveUi.column(this);
        hero.setBackground(ExpressiveUi.outline(this, card, ExpressiveUi.RADIUS_CARD,
            color(R.color.section_outline)));
        hero.setPadding(dp(16), dp(16), dp(16), dp(16));
        hero.addView(heading(getString(R.string.commitments_total), 19));
        hero.addView(text(getString(R.string.commitments_window_this_month), 13, muted),
            margin(0, 4, 0, 0));
        hero.addView(amountPair(summary.remainingPay(), summary.remainingReceive(), true),
            margin(0, 14, 0, 0));
        root.addView(hero, margin(0, 0, 0, 12));
    }

    private TextView heading(String label, int size) {
        TextView title = ExpressiveUi.heading(this, label, size);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        return title;
    }

    private boolean compactLayout() {
        android.content.res.Configuration config = getResources().getConfiguration();
        return config.screenWidthDp < 360 || config.fontScale >= 1.4f;
    }

    private LinearLayout amountPair(BigInteger pay, BigInteger receive, boolean overview) {
        boolean stacked = compactLayout();
        LinearLayout pair = new LinearLayout(this);
        pair.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        pair.addView(amountTile(R.string.commitments_payable, pay, R.color.history_wit_bg,
            R.color.history_wit_fg, overview), stacked ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams second = stacked ? margin(0, 8, 0, 0)
            : new LinearLayout.LayoutParams(0, -2, 1);
        if (!stacked) second.setMarginStart(dp(8));
        pair.addView(amountTile(R.string.commitments_receivable, receive, R.color.history_dep_bg,
            R.color.history_dep_fg, overview), second);
        return pair;
    }

    private LinearLayout amountTile(int label, BigInteger value, int fill, int ink, boolean overview) {
        LinearLayout tile = ExpressiveUi.column(this);
        tile.setBackground(ExpressiveUi.shape(this, color(fill), ExpressiveUi.RADIUS_CONTROL));
        tile.setPaddingRelative(dp(12), dp(10), dp(12), dp(10));
        tile.addView(text(getString(label), 13, color(ink), medium()));
        TextView amount = bold(signedAmount(value), overview ? 22 : 16, color(ink));
        tile.addView(amount, margin(0, 3, 0, 0));
        return tile;
    }

    private void buttonsRow() {
        LinearLayout row = new LinearLayout(this);
        boolean stacked = compactLayout();
        row.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        TextView add = ExpressiveUi.button(this, getString(R.string.commitments_add), true);
        add.setOnClickListener(v -> editorDialog(null));
        row.addView(add, stacked ? new LinearLayout.LayoutParams(-1, -2)
            : new LinearLayout.LayoutParams(0, -2, 3));
        TextView manage = ExpressiveUi.button(this, getString(R.string.commitments_manage), false);
        manage.setOnClickListener(v -> manageDialog());
        LinearLayout.LayoutParams lp = stacked ? margin(0, 8, 0, 0)
            : new LinearLayout.LayoutParams(0, -2, 2);
        if (!stacked) lp.setMarginStart(dp(8));
        row.addView(manage, lp);
        root.addView(row, margin(0, 0, 0, 12));
    }

    /** The series behind the dues: one row per commitment definition with its schedule, opening
     *  the editor on tap, so a whole series is managed here instead of due by due. */
    private void manageDialog() {
        final List<Commitment> commitments;
        try {
            commitments = BalanceData.readCommitments(this);
        } catch (RuntimeException error) {
            showCommitmentError(error);
            return;
        }
        CalendarSystem cal = iran ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN;
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(8), dp(4), dp(8), dp(4));
        if (commitments.isEmpty()) {
            TextView hint = text(getString(R.string.commitments_manage_empty), 14, muted);
            hint.setPadding(dp(8), dp(16), dp(8), dp(16));
            list.addView(hint, new LinearLayout.LayoutParams(-1, -2));
        }
        for (Commitment c : commitments) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            row.setBackground(rounded(card, 14));

            TextView name = text(c.name, 15, fg, medium());
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            applyUserTextDirection(name);
            row.addView(name, new LinearLayout.LayoutParams(-1, -2));
            BigInteger total = Commitment.totalAmount(c, cal);
            boolean customized = c.frequency != Commitment.ONCE && !c.occurrenceAmounts.isEmpty();
            String regular = signedAmount(c.amount);
            String amountLabel = total == null
                ? getString(customized ? R.string.commitments_regular_amount
                    : R.string.commitments_each_amount, regular)
                : getString(customized ? R.string.commitments_total_regular_amount
                    : R.string.commitments_total_each_amount, signedAmount(total), regular);
            row.addView(bold(amountLabel, 14, valueColor(c.amount)), margin(0, 4, 0, 0));

            String ending = c.end == null ? getString(R.string.commitments_series_open)
                : getString(R.string.commitments_series_ends, dateText(c.end, cal,
                    c.schedule == null ? java.time.ZoneId.systemDefault() : c.schedule.zone));
            TextView details = text(freqLabel(c.frequency) + " · " + ending, 12, muted);
            details.setPadding(0, dp(4), 0, 0);
            row.addView(details, new LinearLayout.LayoutParams(-1, -2));
            final String id = c.id;
            row.setOnClickListener(v -> {
                if (manageDialogWindow != null) {
                    manageDialogWindow.dismiss();
                    manageDialogWindow = null;
                }
                editorDialog(id);
            });
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            rowLp.setMargins(0, 0, 0, dp(8));
            list.addView(row, rowLp);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        scroll.addView(list, new LinearLayout.LayoutParams(-1, -2));
        manageDialogWindow = new AlertDialog.Builder(this)
            .setTitle(getString(R.string.commitments_manage_title))
            .setView(scroll)
            .setPositiveButton(android.R.string.ok, null)
            .show();
        activeDialog = manageDialogWindow;
        manageDialogWindow.setOnDismissListener(d -> {
            if (activeDialog == manageDialogWindow) activeDialog = null;
            manageDialogWindow = null;
        });
    }

    private String freqLabel(int frequency) {
        switch (frequency) {
            case Commitment.DAILY: return getString(R.string.commitments_freq_daily);
            case Commitment.WEEKLY: return getString(R.string.commitments_freq_weekly);
            case Commitment.MONTHLY: return getString(R.string.commitments_freq_monthly);
            case Commitment.YEARLY: return getString(R.string.commitments_freq_yearly);
            default: return getString(R.string.commitments_freq_once);
        }
    }

    static boolean endDateControlsVisible(int frequency) {
        return frequency != Commitment.ONCE;
    }

    private void overdueCard(Summary summary) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(ExpressiveUi.outline(this, warnBg, 16, color(R.color.section_outline)));
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        TextView title = heading(getString(R.string.commitments_overdue), 18);
        title.setTextColor(warnFg);
        box.addView(title);
        box.addView(amountPair(summary.overduePay, summary.overdueReceive, false),
            margin(0, 10, 0, 8));
        int shown = Math.min(summary.overdue.size(), MAX_OVERDUE_ROWS);
        addOccurrences(box, summary.overdue.subList(0, shown));
        long older = summary.overdueCount - shown;
        if (older > 0) {
            box.addView(text(getString(R.string.commitments_older, older),
                12, warnFg), new LinearLayout.LayoutParams(-2, -2));
        }
        root.addView(box, margin(0, 0, 0, 12));
    }

    /** Previous paid months stay out of the overdue card and are available from one collapsed menu. */
    private void olderPaidMenu(Summary summary) {
        int count = 0;
        for (MonthGroup group : summary.settledMonths) count += group.rows.size();
        final int olderCount = count;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(ExpressiveUi.outline(this, chipBg, 14, color(R.color.section_outline)));
        final boolean[] built = {false};
        TextView toggle = text(getString(R.string.commitments_show_older_paid, olderCount), 14, fg, medium());
        toggle.setPadding(dp(14), dp(13), dp(14), dp(13));
        toggle.setMinHeight(dp(ExpressiveUi.MIN_TOUCH_DP));
        toggle.setBackground(ExpressiveUi.ripple(this,
            ExpressiveUi.shape(this, Color.TRANSPARENT, ExpressiveUi.RADIUS_CONTROL)));
        LinearLayout months = new LinearLayout(this);
        months.setOrientation(LinearLayout.VERTICAL);
        Runnable update = () -> {
            if (olderPaidExpanded && !built[0]) {
                for (MonthGroup group : summary.settledMonths) months.addView(settledMonthCard(group));
                built[0] = true;
            }
            months.setVisibility(olderPaidExpanded ? View.VISIBLE : View.GONE);
            toggle.setText(olderPaidExpanded
                ? getString(R.string.commitments_hide_older_paid)
                : getString(R.string.commitments_show_older_paid, olderCount));
        };
        update.run();
        toggle.setOnClickListener(v -> {
            olderPaidExpanded = !olderPaidExpanded;
            update.run();
        });
        box.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
        box.addView(months, new LinearLayout.LayoutParams(-1, -2));
        root.addView(box, margin(0, 0, 0, 12));
    }

    private LinearLayout settledMonthCard(MonthGroup group) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(14), dp(10));
        TextView head = heading(CalDate.monthName(group.month, iran, persian) + " "
            + yearText(group.year), 16);
        box.addView(head, new LinearLayout.LayoutParams(-1, -2));
        addOccurrences(box, group.rows);
        return box;
    }

    private LinearLayout yearHeader(int year, BigInteger pay, BigInteger receive) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = heading(yearText(year), 21);
        row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout totals = new LinearLayout(this);
        totals.setOrientation(LinearLayout.VERTICAL);
        totals.setGravity(Gravity.END);
        totals.addView(text(getString(R.string.commitments_payable) + " " + signedAmount(pay),
            12, negativeColor, medium()));
        totals.addView(text(getString(R.string.commitments_receivable) + " "
            + signedAmount(receive), 12, accent, medium()));
        row.addView(totals, new LinearLayout.LayoutParams(0, -2, 3));
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return wrap;
    }

    private LinearLayout monthCard(MonthGroup group) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(ExpressiveUi.outline(this, card, ExpressiveUi.RADIUS_CARD,
            color(R.color.section_outline)));
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        String month = CalDate.monthName(group.month, iran, persian);
        TextView head = heading(month, 17);
        head.setTextColor(color(R.color.expressive_on_primary_container));
        head.setBackground(ExpressiveUi.shape(this, color(R.color.expressive_primary_container),
            ExpressiveUi.RADIUS_CONTROL));
        head.setPaddingRelative(dp(12), dp(10), dp(12), dp(10));
        box.addView(head, new LinearLayout.LayoutParams(-1, -2));
        box.addView(amountPair(group.pay, group.receive, false), margin(0, 8, 0, 8));
        addOccurrences(box, group.rows);
        return box;
    }

    private void addOccurrences(LinearLayout section, List<Row> rows) {
        LinearLayout list = ExpressiveUi.column(this);
        GradientDrawable divider = ExpressiveUi.shape(this, color(R.color.section_outline), 0);
        divider.setSize(0, dp(1));
        divider.setAlpha(160);
        list.setDividerDrawable(divider);
        list.setDividerPadding(dp(10));
        list.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        for (Row row : rows) list.addView(occurrenceRow(row));
        section.addView(list, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout occurrenceRow(Row row) {
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.VERTICAL);
        line.setPadding(dp(10), dp(12), dp(10), dp(12));
        if (row.settled) line.setBackground(rounded(depBg, 14));
        LinearLayout content = new LinearLayout(this);
        boolean stacked = compactLayout();
        content.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout info = ExpressiveUi.column(this);
        TextView name = text(row.commitment.name, 16, row.settled ? muted : fg, medium());
        applyUserTextDirection(name);
        if (row.settled) {
            name.setPaintFlags(name.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
        }
        info.addView(name, new LinearLayout.LayoutParams(-1, -2));
        String date = occurrenceDateText(row.commitment, row.date);
        info.addView(text(date, 13, muted), margin(0, 2, 0, 0));
        content.addView(info, stacked ? new LinearLayout.LayoutParams(-1, -2)
            : new LinearLayout.LayoutParams(0, -2, 3));
        TextView figure = bold(signedAmount(row.amount), 17,
            row.settled ? muted : valueColor(row.amount));
        figure.setGravity(Gravity.END);
        if (row.settled) {
            figure.setPaintFlags(
                figure.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
        }
        LinearLayout.LayoutParams figureParams = stacked ? margin(0, 6, 0, 0)
            : new LinearLayout.LayoutParams(0, -2, 2);
        if (!stacked) figureParams.setMarginStart(dp(10));
        content.addView(figure, figureParams);
        line.addView(content, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        boolean recurring = row.commitment.frequency != Commitment.ONCE;
        if (recurring) {
            TextView edit = ExpressiveUi.button(this, getString(R.string.commitments_edit_due),
                false);
            edit.setTextColor(accent);
            edit.setMinWidth(dp(48));
            edit.setPadding(dp(8), dp(8), dp(8), dp(8));
            edit.setContentDescription(getString(R.string.commitments_edit_due_description,
                row.commitment.name, date));
            edit.setOnClickListener(v -> editOccurrence(row));
            actions.addView(edit, stacked ? new LinearLayout.LayoutParams(-1, -2)
                : new LinearLayout.LayoutParams(0, -2, 1));
        }
        int settleLabel = row.commitment.isPayment()
            ? R.string.commitments_mark_paid : R.string.commitments_mark_received;
        TextView settle = ExpressiveUi.button(this,
            getString(row.settled ? R.string.commitments_undo : settleLabel), false);
        settle.setTextColor(accent);
        settle.setPadding(dp(12), dp(8), dp(12), dp(8));
        settle.setOnClickListener(row.settled ? v -> undoSettled(row) : v -> markSettled(row));
        LinearLayout.LayoutParams settleParams = new LinearLayout.LayoutParams(-2, -2);
        if (stacked) {
            settleParams = margin(0, recurring ? 6 : 0, 0, 0);
        } else if (recurring) {
            settleParams = new LinearLayout.LayoutParams(0, -2, 1);
            settleParams.setMarginStart(dp(8));
        }
        actions.addView(settle, settleParams);
        line.addView(actions, margin(0, 8, 0, 0));
        return line;
    }

    private String occurrenceDateText(Commitment c, long due) {
        return dateText(due, iran ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN,
            c.schedule == null ? java.time.ZoneId.systemDefault() : c.schedule.zone);
    }

    private boolean canReadCommitments(Context context) {
        return !pausing && !finishing
            && !(LockManager.isSessionLocked() && LockManager.isEnabled(context));
    }

    private boolean canShowDue() {
        return !isFinishing() && !isDestroyed() && canReadCommitments(this);
    }

    private void editOccurrence(Row row) {
        if (activeDialog != null || !canShowDue()) return;
        DueEditor editor = new DueEditor(row);
        activeDialog = editor;
        editor.open();
    }

    /** One dialog owns one immutable target. Dismissal revokes queued work immediately, even
     *  when the worker is still behind a scan and the activity has since resumed or navigated. */
    private final class DueEditor extends AlertDialog {
        private final Context app = getApplicationContext();
        private final String id;
        private final long due;
        private final boolean payment;
        private final ReminderTarget overviewTarget = reminderTarget;
        private volatile boolean dismissed;
        private boolean saving;
        private Commitment opened;
        private final LinearLayout form = new LinearLayout(CommitmentsActivity.this);
        private final EditText amount = amountField();
        private final TextView status = text(getString(R.string.commitments_loading), 14, muted);

        DueEditor(Row row) {
            super(CommitmentsActivity.this);
            id = row.commitment.id;
            due = row.date;
            payment = row.commitment.isPayment();
        }

        void open() {
            setTitle(R.string.commitments_edit_due_title);
            setCanceledOnTouchOutside(true);
            form.setOrientation(LinearLayout.VERTICAL);
            form.setPadding(dp(24), dp(8), dp(24), dp(8));
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            form.addView(status);
            amount.setVisibility(View.GONE);
            amount.setId(View.generateViewId());
            form.addView(amount);
            ScrollView scroll = new ScrollView(CommitmentsActivity.this);
            scroll.addView(form);
            setView(scroll);
            setButton(BUTTON_POSITIVE, getString(R.string.note_save), (OnClickListener) null);
            setButton(BUTTON_NEUTRAL, getString(R.string.commitments_reset_due_amount),
                (OnClickListener) null);
            setButton(BUTTON_NEGATIVE, getString(R.string.lock_cancel), (OnClickListener) null);
            if (LockManager.isEnabled(app))
                getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            show();
            getButton(BUTTON_POSITIVE).setEnabled(false);
            getButton(BUTTON_NEUTRAL).setVisibility(View.GONE);
            new Thread(() -> {
                try {
                    Commitment current;
                    synchronized (BalanceData.class) {
                        if (!admitted()) { runOnUiThread(this::dismiss); return; }
                        current = readTarget();
                    }
                    if (current == null) finishEdit(false);
                    else runOnUiThread(() -> { if (currentDialog()) bind(current); });
                } catch (Exception error) {
                    runOnUiThread(() -> {
                        if (!currentDialog()) return;
                        dismiss();
                        showOccurrenceEditError(R.string.commitments_edit_due_load_failed);
                    });
                }
            }, "due-open").start();
        }

        private Commitment readTarget() throws Exception {
            BalanceData.ensureResetComplete(app);
            Commitment c = CommitmentStore.get(app, id);
            return c != null && c.frequency != Commitment.ONCE && c.isPayment() == payment
                && c.hasOccurrence(due) ? c : null;
        }

        private void bind(Commitment c) {
            opened = c;
            form.removeAllViews();
            TextView name = text(c.name, 16, fg, medium());
            applyUserTextDirection(name);
            form.addView(name);
            form.addView(text(occurrenceDateText(c, due), 14, muted), margin(0, 4, 0, 8));
            form.addView(text(getString(payment ? R.string.commitments_edit_due_payment
                : R.string.commitments_edit_due_receipt), 14, muted));
            TextView label = text(getString(R.string.commitments_amount_hint,
                CurrencyHelper.label(CommitmentsActivity.this)), 13, muted, medium());
            label.setLabelFor(amount.getId());
            form.addView(label, margin(0, 12, 0, 0));
            amount.setText(formatMagnitude(c.amountAt(due)));
            amount.setSelectAllOnFocus(true);
            amount.setVisibility(View.VISIBLE);
            form.addView(amount);
            form.addView(status);
            setSaving(false);
            amount.requestFocus();
            getButton(BUTTON_POSITIVE).setOnClickListener(v -> {
                Long parsed = parseAmount(amount.getText().toString(), payment);
                if (parsed != null) save(parsed);
            });
            if (c.occurrenceAmountOverride(due) != null) {
                getButton(BUTTON_NEUTRAL).setVisibility(View.VISIBLE);
                getButton(BUTTON_NEUTRAL).setOnClickListener(v -> save(null));
            }
            amount.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    getButton(BUTTON_POSITIVE).setEnabled(!saving
                        && parseAmount(s.toString(), payment) != null);
                }
                @Override public void afterTextChanged(Editable s) {}
            });
        }

        private void setSaving(boolean busy) {
            saving = busy;
            status.setText(R.string.lock_progress_saving);
            status.setVisibility(busy ? View.VISIBLE : View.GONE);
            amount.setEnabled(!busy);
            getButton(BUTTON_POSITIVE).setEnabled(!busy
                && parseAmount(amount.getText().toString(), payment) != null);
            getButton(BUTTON_NEUTRAL).setEnabled(!busy);
        }

        private boolean admitted() { return !dismissed && canReadCommitments(app); }

        private boolean currentDialog() {
            if (activeDialog != this || !isShowing()) return false;
            if (!dismissed && canShowDue()) return true;
            dismiss();
            return false;
        }

        private void save(Long value) {
            if (saving || !currentDialog()) return;
            setSaving(true);
            new Thread(() -> {
                final boolean saved;
                try {
                    synchronized (BalanceData.class) {
                        if (!admitted()) { runOnUiThread(this::dismiss); return; }
                        Commitment latest = readTarget();
                        saved = latest != null && latest.amount == opened.amount
                            && java.util.Objects.equals(latest.occurrenceAmountOverride(due),
                                opened.occurrenceAmountOverride(due))
                            && admitted()
                            && CommitmentStore.setOccurrenceAmount(app, id, due, payment, value);
                    }
                } catch (Exception error) {
                    runOnUiThread(() -> {
                        if (!currentDialog()) return;
                        setSaving(false);
                        showOccurrenceEditError(R.string.commitments_edit_due_save_failed);
                    });
                    return;
                }
                if (saved) CommitmentReminders.scheduleAll(app);
                finishEdit(saved);
            }, "due-save").start();
        }

        private void finishEdit(boolean saved) {
            int generation = overviewGeneration;
            Overview result = loadOverview(app, overviewTarget, this::admitted);
            runOnUiThread(() -> {
                if (!currentDialog()) return;
                if (!saved) showOccurrenceEditError(R.string.commitments_edit_due_stale);
                saving = false;
                dismiss();
                if (generation != overviewGeneration) {
                    render();
                } else {
                    invalidateOverview();
                    render(result);
                }
            });
        }

        @Override public void dismiss() {
            dismissed = true;
            super.dismiss();
            if (activeDialog != this) return;
            activeDialog = null;
            // An admitted save can finish after Cancel. Reading on a worker observes its commit
            // without blocking this window, including across a pause or a new reminder intent.
            if (saving && canShowDue()) render();
        }
    }

    private void showOccurrenceEditError(int message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void markSettled(Row row) {
        try {
            if (!CommitmentStore.settle(this, row.commitment.id, row.date)) {
                render();
                return;
            }
            CommitmentReminders.resetFired(this, row.commitment.id);
            CommitmentReminders.scheduleAll(this);
            render();
        } catch (Exception error) {
            showCommitmentError(error);
        }
    }

    /** Reopens exactly the due the user settled: a one-time commitment goes back to unpaid,
     *  a recurring due leaves the settled-day list. Nothing else moves. */
    private void undoSettled(Row row) {
        try {
            if (!CommitmentStore.undo(this, row.commitment.id, row.date)) {
                render();
                return;
            }
            CommitmentReminders.resetFired(this, row.commitment.id);
            CommitmentReminders.scheduleAll(this);
            render();
        } catch (Exception error) {
            showCommitmentError(error);
        }
    }

    // ====================================================================
    // Editor
    // ====================================================================

    private void editorDialog(String commitmentId) {
        editorDialog(commitmentId, null);
    }

    /** The new/edit commitment form, optionally reseeded with unfinished input from an editor
     *  dismissed by a pause (see {@link #pendingEditorDraft}). A null seed behaves exactly as
     *  before. */
    private void editorDialog(String commitmentId, Draft seed) {
        final Commitment existing;
        try {
            existing = commitmentId == null ? null
                : findCommitment(BalanceData.readCommitments(this), commitmentId);
        } catch (RuntimeException error) {
            showCommitmentError(error);
            return;
        }
        showEditor(existing, commitmentId, seed);
    }

    private static Commitment findCommitment(List<Commitment> commitments, String id) {
        for (Commitment candidate : commitments) if (id.equals(candidate.id)) return candidate;
        return null;
    }

    private void showEditor(Commitment existing, String commitmentId, Draft seed) {
        if (commitmentId != null && existing == null) {
            showCommitmentError(null);
            return;
        }
        boolean iranNow = existing != null && existing.schedule != null
            ? existing.schedule.calendar == CalendarSystem.JALALI : iran;
        CalendarSystem cal = iranNow ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN;
        java.time.ZoneId scheduleZone = existing != null && existing.schedule != null
            ? existing.schedule.zone : java.time.ZoneId.systemDefault();
        int[] today = Commitment.civilDay(System.currentTimeMillis(), cal, scheduleZone);

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(16), dp(8), dp(16), dp(8));
        form.addView(text(getString(R.string.commitment_schedule_basis,
            getString(iranNow ? R.string.commitment_calendar_jalali
                : R.string.commitment_calendar_gregorian), scheduleZone.getId()), 12, muted));

        EditText name = new EditText(this);
        name.setHint(getString(R.string.commitments_name_hint));
        if (existing != null) name.setText(existing.name);
        name.setTypeface(Fonts.text(this), Typeface.NORMAL);
        applyUserTextDirection(name);
        form.addView(name, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout amountRow = new LinearLayout(this);
        amountRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText amount = amountField();
        amount.setHint(getString(R.string.commitments_amount_hint, CurrencyHelper.label(this)));
        if (existing != null) amount.setText(formatMagnitude(existing.amount));
        amountRow.addView(amount, new LinearLayout.LayoutParams(0, -2, 1));
        form.addView(amountRow, margin(0, 8, 0, 0));

        final boolean[] pay = {existing == null || existing.isPayment()};
        TextView[] directionChips = {
            text(getString(R.string.commitments_pay), 13, fg, medium()),
            text(getString(R.string.commitments_receive), 13, fg, medium())};
        final int[] directionSelected = {pay[0] ? 0 : 1};
        Runnable[] directionActions = new Runnable[2];
        final Runnable[] validateSave = {() -> {}};
        /** True while a paused-away draft is being reapplied below, so restoring a checked
         *  "remind me" never re-fires the permission prompt it just returned from. */
        final boolean[] seeding = {false};
        for (int i = 0; i < 2; i++) {
            final int index = i;
            directionActions[i] = () -> {
                pay[0] = index == 0;
                directionSelected[0] = index;
                refreshChips(directionChips, index);
                validateSave[0].run();
            };
        }
        form.addView(chipRow(directionChips, directionSelected[0], directionActions),
            margin(0, 8, 0, 0));

        final int[] frequency = {existing != null ? existing.frequency : Commitment.MONTHLY};
        final LinearLayout endControls = new LinearLayout(this);
        endControls.setOrientation(LinearLayout.VERTICAL);
        String[] freqLabels = {
            getString(R.string.commitments_freq_once), getString(R.string.commitments_freq_daily),
            getString(R.string.commitments_freq_weekly),
            getString(R.string.commitments_freq_monthly),
            getString(R.string.commitments_freq_yearly)};
        TextView[] freqChips = new TextView[5];
        final int[] freqSelected = {frequency[0]};
        for (int i = 0; i < 5; i++) freqChips[i] = text(freqLabels[i], 13, fg, medium());
        Runnable[] freqActions = new Runnable[5];
        for (int i = 0; i < 5; i++) {
            final int index = i;
            freqActions[i] = () -> {
                frequency[0] = index;
                freqSelected[0] = index;
                refreshChips(freqChips, index);
                endControls.setVisibility(endDateControlsVisible(index) ? View.VISIBLE : View.GONE);
            };
        }
        form.addView(chipRow(freqChips, freqSelected[0], freqActions), margin(0, 8, 0, 0));
        refreshChips(freqChips, freqSelected[0]);

        form.addView(text(getString(R.string.commitments_start), 13, muted, medium()),
            margin(0, 12, 0, 2));
        int[] startCivil = existing != null
            ? Commitment.civilDay(existing.start, cal, scheduleZone) : today;
        EditText[] startFields = dateFields(startCivil);
        form.addView(dateRow(startFields), margin(0, 0, 0, 0));

        // How a recurring schedule ends: a payment count, an explicit end date, or open-ended.
        // One horizontal row on the same line the open-ended checkbox used to own; a count names
        // its end date, so the stored model stays an explicit end with no migration.
        final int[] endMode = {existing != null && existing.end == null
            ? END_MODE_OPEN : END_MODE_END};
        TextView[] endModeChips = {
            text(getString(R.string.commitments_end_count), 13, fg, medium()),
            text(getString(R.string.commitments_end), 13, fg, medium()),
            text(getString(R.string.commitments_open_ended), 13, fg, medium())};
        final int[] endModeSelected = {endMode[0]};

        LinearLayout countControls = new LinearLayout(this);
        countControls.setOrientation(LinearLayout.VERTICAL);
        countControls.addView(text(getString(R.string.commitments_count_label), 13, muted,
            medium()), margin(0, 12, 0, 2));
        EditText countField = new EditText(this);
        countField.setHint(getString(R.string.commitments_count_hint));
        countField.setInputType(InputType.TYPE_CLASS_NUMBER);
        countField.setTypeface(Fonts.text(this), Typeface.NORMAL);
        countField.setGravity(Gravity.CENTER);
        countControls.addView(countField, new LinearLayout.LayoutParams(-1, -2));
        TextView countPreview = text("", 12, muted);
        countControls.addView(countPreview, margin(0, 4, 0, 0));

        LinearLayout endDateControls = new LinearLayout(this);
        endDateControls.setOrientation(LinearLayout.VERTICAL);
        endDateControls.addView(text(getString(R.string.commitments_end), 13, muted, medium()),
            margin(0, 12, 0, 2));
        int[] endCivil = existing != null && existing.end != null
            ? Commitment.civilDay(existing.end, cal, scheduleZone) : today;
        EditText[] endFields = dateFields(endCivil);
        LinearLayout endRow = dateRow(endFields);
        endDateControls.addView(endRow, margin(0, 0, 0, 0));

        Runnable updateEndVisibility = () -> {
            countControls.setVisibility(
                endMode[0] == END_MODE_COUNT ? View.VISIBLE : View.GONE);
            endDateControls.setVisibility(
                endMode[0] == END_MODE_END ? View.VISIBLE : View.GONE);
        };
        Runnable updateCountPreview = () -> {
            Long start = parseDate(startFields, cal, scheduleZone);
            Long count = parseCount(countField.getText().toString());
            Long end = start == null || count == null ? null
                : Commitment.endForCount(start, count, freqSelected[0], cal, scheduleZone);
            countPreview.setText(end == null ? ""
                : getString(R.string.commitments_count_ends, dateText(end, cal, scheduleZone)));
        };
        Runnable[] endModeActions = new Runnable[3];
        for (int i = 0; i < 3; i++) {
            final int index = i;
            endModeActions[i] = () -> {
                endMode[0] = index;
                endModeSelected[0] = index;
                refreshChips(endModeChips, index);
                updateEndVisibility.run();
                updateCountPreview.run();
            };
        }
        endControls.addView(chipRow(endModeChips, endModeSelected[0], endModeActions),
            margin(0, 12, 0, 0));
        endControls.addView(countControls, new LinearLayout.LayoutParams(-1, -2));
        endControls.addView(endDateControls, new LinearLayout.LayoutParams(-1, -2));
        // Frequency steps change what a count lands on, so the preview follows it too. The chip
        // row reads the action array at click time, so replacing these entries still takes effect.
        for (int i = 0; i < 5; i++) {
            final int index = i;
            final Runnable previous = freqActions[index];
            freqActions[index] = () -> {
                previous.run();
                updateEndVisibility.run();
                updateCountPreview.run();
            };
        }
        TextWatcher previewGate = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                updateCountPreview.run();
            }
        };
        for (EditText field : startFields) field.addTextChangedListener(previewGate);
        countField.addTextChangedListener(previewGate);
        updateEndVisibility.run();
        updateCountPreview.run();
        endControls.setVisibility(endDateControlsVisible(freqSelected[0]) ? View.VISIBLE : View.GONE);
        form.addView(endControls, new LinearLayout.LayoutParams(-1, -2));

        form.addView(text(getString(R.string.commitments_remind), 13, muted, medium()),
            margin(0, 12, 0, 2));
        CheckBox remindBox = new CheckBox(this);
        remindBox.setText(getString(R.string.commitments_remind_me));
        remindBox.setTypeface(Fonts.text(this), Typeface.NORMAL);
        remindBox.setChecked(existing != null && existing.remind);
        form.addView(remindBox, new LinearLayout.LayoutParams(-2, -2));
        LinearLayout leadRow = new LinearLayout(this);
        leadRow.setOrientation(LinearLayout.HORIZONTAL);
        leadRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText leadNumber = new EditText(this);
        leadNumber.setInputType(InputType.TYPE_CLASS_NUMBER);
        leadNumber.setTypeface(Fonts.text(this), Typeface.NORMAL);
        leadNumber.setGravity(Gravity.CENTER);
        long[] decomposed = decomposeLead(existing != null ? existing.remindBeforeMs : 86400000L);
        leadNumber.setText(String.valueOf(decomposed[0]));
        leadRow.addView(leadNumber, new LinearLayout.LayoutParams(0, -2, 1));
        TextView[] unitChips = {
            text(getString(R.string.commitments_unit_minutes), 12, fg, medium()),
            text(getString(R.string.commitments_unit_hours), 12, fg, medium()),
            text(getString(R.string.commitments_unit_days), 12, fg, medium()),
            text(getString(R.string.commitments_unit_weeks), 12, fg, medium())};
        final int[] unitSelected = {(int) decomposed[1]};
        Runnable[] unitActions = new Runnable[4];
        for (int i = 0; i < 4; i++) {
            final int index = i;
            unitActions[i] = () -> {
                unitSelected[0] = index;
                refreshChips(unitChips, index);
            };
        }
        // A non-minute lead time is kept as raw milliseconds. It has no visible unit chip, but
        // remains the selected value for saving so reopening and saving cannot truncate it.
        LinearLayout unitRow = chipRow(unitChips, leadChipSelection(unitSelected[0]), unitActions);
        LinearLayout.LayoutParams unitLp = new LinearLayout.LayoutParams(0, -2, 3);
        unitLp.setMarginStart(dp(8));
        leadRow.addView(unitRow, unitLp);
        leadRow.setVisibility(remindBox.isChecked() ? View.VISIBLE : View.GONE);
        TextView exactNote = text(getString(R.string.commitments_exact_note), 12, muted);
        exactNote.setOnClickListener(v -> openExactAlarmSettings());
        exactNote.setVisibility(remindBox.isChecked()
            && !CommitmentReminders.canScheduleExact(this) ? View.VISIBLE : View.GONE);
        remindBox.setOnCheckedChangeListener((v, checked) -> {
            leadRow.setVisibility(checked ? View.VISIBLE : View.GONE);
            exactNote.setVisibility(
                checked && !CommitmentReminders.canScheduleExact(this) ? View.VISIBLE
                    : View.GONE);
            if (checked && needsNotificationPermission() && !seeding[0])
                requestNotificationPermission();
        });
        form.addView(leadRow, margin(0, 4, 0, 0));
        form.addView(exactNote, margin(0, 4, 0, 0));

        if (existing != null) {
            try {
                form.addView(text(seriesSummary(existing, cal), 12, muted),
                    margin(0, 12, 0, 0));
            } catch (RuntimeException error) {
                android.util.Log.w("CommitmentsActivity", "commitment series summary failed", error);
            }
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle(existing == null
                ? getString(R.string.commitments_new) : existing.name)
            .setView(form)
            .setPositiveButton(getString(R.string.note_save), null)
            .setNegativeButton(getString(R.string.lock_cancel), null);
        if (existing != null) {
            final String deleteId = existing.id;
            builder.setNeutralButton(getString(R.string.commitments_delete),
                (d, w) -> confirmDelete(deleteId));
        }
        AlertDialog dlg = builder.create();
        TextWatcher gate = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                applyUserTextDirection(name);
                dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setEnabled(canSave(name, amount, pay[0]));
            }
        };
        name.addTextChangedListener(gate);
        amount.addTextChangedListener(gate);
        validateSave[0] = () -> {
            if (dlg.isShowing()) {
                dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setEnabled(canSave(name, amount, pay[0]));
            }
        };
        dlg.setOnShowListener(d -> {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)
                .setEnabled(canSave(name, amount, pay[0]));
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                long leadMs = parseLead(leadNumber.getText().toString(), unitSelected[0]);
                if (leadMs < 0) {
                    showCommitmentError(null);
                    return;
                }
                int mode = endDateControlsVisible(freqSelected[0]) ? endMode[0] : END_MODE_OPEN;
                if (mode == END_MODE_COUNT) {
                    Long start = parseDate(startFields, cal, scheduleZone);
                    if (start == null) {
                        Toast.makeText(this, getString(R.string.commitments_bad_date),
                            Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Long count = parseCount(countField.getText().toString());
                    Long end = count == null ? null
                        : Commitment.endForCount(start, count, freqSelected[0], cal, scheduleZone);
                    if (end == null) {
                        Toast.makeText(this, getString(R.string.commitments_bad_count),
                            Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String title = name.getText().toString().trim();
                    Long signedAmount = parseAmount(amount.getText().toString(), pay[0]);
                    if (title.isEmpty() || signedAmount == null || leadMs < 0) return;
                    if (saveParsed(existing, title, signedAmount, freqSelected[0], start, end,
                            remindBox.isChecked(), leadMs, cal, scheduleZone)) {
                        dlg.dismiss();
                    }
                    return;
                }
                boolean saveEnd = mode == END_MODE_END;
                if (saveFromForm(existing, name, amount, pay[0], freqSelected[0], startFields,
                        saveEnd ? endFields : null, cal, remindBox.isChecked(),
                        leadMs)) {
                    dlg.dismiss();
                }
            });
        });
        dlg.show();
        activeDialog = dlg;
        java.util.function.Supplier<Draft> snapshotter = () -> snapshotForm(
            commitmentId, name, amount, pay, frequency,
            startFields, endMode, countField, endFields, remindBox, leadNumber, unitSelected);
        editorSnapshotter = snapshotter;
        dlg.setOnDismissListener(d -> {
            if (activeDialog == dlg) activeDialog = null;
            if (editorSnapshotter != snapshotter) return;
            editorSnapshotter = null;
            // A pause inventories the form into the draft first and reopens it on return; any
            // other dismissal (save, cancel, back, delete-confirm) discards it.
            if (!pausing) pendingEditorDraft = null;
        });
        if (seed != null) {
            seeding[0] = true;
            applyDraft(seed, name, amount, directionActions, freqActions, startFields, endModeActions,
                countField, endFields, remindBox, leadNumber, unitActions);
            seeding[0] = false;
        }
        if (existing != null) {
            int titleId = getResources().getIdentifier("alertTitle", "id", "android");
            View title = titleId == 0 ? null : dlg.findViewById(titleId);
            if (title instanceof TextView) applyUserTextDirection((TextView) title);
        }
        if (existing != null && existing.remind && needsNotificationPermission()) {
            requestNotificationPermission();
        }
    }

    private static final long[] UNIT_MS = {60_000L, 3600_000L, 86400_000L, 604800_000L};
    static final int RAW_LEAD_UNIT = UNIT_MS.length;
    private static final int REQUEST_NOTIFY = 41;

    /** Inventories the live form as raw text, so a pause round-trip never parses (and never
     *  rejects) half-typed input. */
    private static Draft snapshotForm(String id, EditText name, EditText amount, boolean[] pay,
            int[] frequency, EditText[] start, int[] endMode, EditText count, EditText[] end,
            CheckBox remind, EditText lead, int[] unit) {
        return new Draft(id, name.getText().toString(), amount.getText().toString(), pay[0],
            frequency[0], texts(start), endMode[0], count.getText().toString(), texts(end),
            remind.isChecked(), lead.getText().toString(), unit[0]);
    }

    private static String[] texts(EditText[] fields) {
        return new String[]{fields[0].getText().toString(), fields[1].getText().toString(),
            fields[2].getText().toString()};
    }

    private static void setTexts(EditText[] fields, String[] values) {
        for (int i = 0; i < 3; i++) fields[i].setText(values[i]);
    }

    /** Reapplies a paused-away draft onto a fresh form by driving the same chip actions a user
     *  would, so highlights, end-control visibility and the save gate all follow. Runs under the
     *  seeding guard, so restoring a checked box never re-fires the permission prompt. */
    private static void applyDraft(Draft seed, EditText name, EditText amount,
            Runnable[] directionActions, Runnable[] freqActions, EditText[] startFields,
            Runnable[] endModeActions, EditText countField, EditText[] endFields, CheckBox remind,
            EditText lead, Runnable[] unitActions) {
        name.setText(seed.name);
        amount.setText(seed.amount);
        directionActions[seed.pay ? 0 : 1].run();
        if (seed.frequency >= 0 && seed.frequency < freqActions.length)
            freqActions[seed.frequency].run();
        setTexts(startFields, seed.start);
        if (seed.endMode >= 0 && seed.endMode < endModeActions.length)
            endModeActions[seed.endMode].run();
        countField.setText(seed.count);
        setTexts(endFields, seed.end);
        remind.setChecked(seed.remind);
        lead.setText(seed.leadNumber);
        if (seed.unit >= 0 && seed.unit < unitActions.length) unitActions[seed.unit].run();
    }

    /** Splits a lead time into the largest whole unit that divides it (weeks down to minutes).
     *  A raw-millisecond unit is used for values that cannot be represented by whole minutes, so
     *  reopening and saving an imported value never truncates it. Returns {number, unitIndex}. */
    static long[] decomposeLead(long ms) {
        if (ms < 0) return new long[]{0, RAW_LEAD_UNIT};
        if (ms == 0) return new long[]{0, 2};
        if (ms % UNIT_MS[3] == 0) return new long[]{ms / UNIT_MS[3], 3};
        if (ms % UNIT_MS[2] == 0) return new long[]{ms / UNIT_MS[2], 2};
        if (ms % UNIT_MS[1] == 0) return new long[]{ms / UNIT_MS[1], 1};
        if (ms % UNIT_MS[0] == 0) return new long[]{ms / UNIT_MS[0], 0};
        return new long[]{ms, RAW_LEAD_UNIT};
    }

    /** Maps the lead-time model unit to a visible chip, or no chip for raw milliseconds. */
    static int leadChipSelection(int unit) {
        return unit >= 0 && unit < UNIT_MS.length ? unit : -1;
    }

    private boolean needsNotificationPermission() {
        return android.os.Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void requestNotificationPermission() {
        requestPermissions(
            new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFY);
    }

    /** Some devices expose exact-alarm permission in a settings app only conditionally. */
    private void openExactAlarmSettings() {
        android.content.Intent settings = new android.content.Intent(
            android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            android.net.Uri.parse("package:" + getPackageName()));
        try {
            if (settings.resolveActivity(getPackageManager()) != null) startActivity(settings);
        } catch (android.content.ActivityNotFoundException | SecurityException ignored) {
            // The reminder still works inexactly; an unavailable settings handler is not fatal.
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(requestCode, permissions, grants);
        if (requestCode != REQUEST_NOTIFY) return;
        if (grants.length == 0
                || grants[0] != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // The choice stays saved: enabling notifications later just works, since every
            // resume re-arms from the stored commitments.
            Toast.makeText(this, getString(R.string.commitments_notifications_off),
                Toast.LENGTH_LONG).show();
        }
    }

    private boolean canSave(EditText name, EditText amount, boolean pay) {
        return !name.getText().toString().trim().isEmpty()
            && parseAmount(amount.getText().toString(), pay) != null;
    }

    private boolean isToman() {
        return CurrencyHelper.CURRENCY_TOMAN.equals(CurrencyHelper.currency(this));
    }

    private EditText amountField() {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        // Keep the numeric keyboard, but let the parser validate pasted input as entered.
        // The platform numeric filter can silently drop the Persian decimal separator.
        field.setKeyListener(TextKeyListener.getInstance());
        field.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field.setTypeface(Fonts.text(this), Typeface.NORMAL);
        return field;
    }

    /** A stored rial magnitude written in the display currency. Toman keeps one decimal place
     *  when needed, so opening and saving an amount cannot lose its trailing rial. */
    private String formatMagnitude(long rialAbs) {
        BigInteger magnitude = BigInteger.valueOf(rialAbs).abs();
        BigDecimal display = new BigDecimal(magnitude);
        if (isToman()) display = display.movePointLeft(1);
        return display.stripTrailingZeros().toPlainString();
    }

    /** Parses a positive display magnitude into the exact signed stored long. The negative long
     *  range has one extra magnitude, so a payment can represent Long.MIN_VALUE exactly. */
    private Long parseAmount(String raw, boolean pay) {
        try {
            String number = BalanceData.digits(raw.trim()).replace('\u066B', '.');
            // Only strip a separator after checking its groups: "12,5" must never become 125.
            String group = number.contains(",") ? "," : "\u066C";
            if (!number.matches("(?:[0-9]++|[0-9]{1,3}(?:" + group
                    + "[0-9]{3})++)(?:\\.[0-9]+)?")) return null;
            BigDecimal display = new BigDecimal(number.replace(group, ""));
            if (display.signum() <= 0) return null;
            BigInteger magnitude = (isToman()
                ? display.movePointRight(1) : display).toBigIntegerExact();
            BigInteger max = pay ? BigInteger.ONE.shiftLeft(63)
                : BigInteger.ONE.shiftLeft(63).subtract(BigInteger.ONE);
            if (magnitude.signum() <= 0 || magnitude.compareTo(max) > 0) return null;
            if (pay && magnitude.equals(BigInteger.ONE.shiftLeft(63))) return Long.MIN_VALUE;
            // longValueExact() is only available on newer Android core libraries. The bounds above
            // already prove that this conversion is exact on every supported API level.
            long value = magnitude.longValue();
            return pay ? -value : value;
        } catch (Exception e) {
            return null;
        }
    }

    private long parseLead(String raw, int unit) {
        try {
            String digits = BalanceData.digits(raw.replace(",", "")
                .replace("\u066C", "").trim());
            if (!digits.matches("[0-9]+")) return -1;
            BigInteger n = new BigInteger(digits);
            if (unit == RAW_LEAD_UNIT) {
                return n.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0 ? -1 : n.longValue();
            }
            if (unit < 0 || unit >= UNIT_MS.length) return -1;
            BigInteger value = n.multiply(BigInteger.valueOf(UNIT_MS[unit]));
            return value.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0 ? -1 : value.longValue();
        } catch (Exception e) {
            return -1;
        }
    }

    /** A payment count as the user types it: a whole number naming that many dues, starting
     *  with the start date. Null when blank, non-numeric or outside 1..MAX_PAYMENT_COUNT. */
    static Long parseCount(String raw) {
        try {
            if (raw == null) return null;
            String digits = BalanceData.digits(raw.replace(",", "")
                .replace("\u066C", "").trim());
            if (!digits.matches("[0-9]+")) return null;
            long value = Long.parseLong(digits);
            if (value < 1 || value > Commitment.MAX_PAYMENT_COUNT) return null;
            return value;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean saveFromForm(Commitment existing, EditText name, EditText amount, boolean pay,
            int frequency, EditText[] startFields, EditText[] endFields, CalendarSystem cal,
            boolean remind, long remindBeforeMs) {
        String title = name.getText().toString().trim();
        Long signedAmount = parseAmount(amount.getText().toString(), pay);
        if (title.isEmpty() || signedAmount == null || remindBeforeMs < 0) return false;
        java.time.ZoneId zone = existing != null && existing.schedule != null
            ? existing.schedule.zone : java.time.ZoneId.systemDefault();
        Long start = parseDate(startFields, cal, zone);
        if (start == null) {
            Toast.makeText(this, getString(R.string.commitments_bad_date),
                Toast.LENGTH_SHORT).show();
            return false;
        }
        Long end = null;
        if (endFields != null) {
            end = parseDate(endFields, cal, zone);
            if (end == null) {
                Toast.makeText(this, getString(R.string.commitments_bad_date),
                    Toast.LENGTH_SHORT).show();
                return false;
            }
            if (end < Commitment.startOfDay(start)) {
                Toast.makeText(this, getString(R.string.commitments_end_before_start),
                    Toast.LENGTH_SHORT).show();
                return false;
            }
        }
        return saveParsed(existing, title, signedAmount, frequency, start, end, remind,
            remindBeforeMs, cal, zone);
    }

    /** Stores an already-parsed definition: a count-derived end arrives here as the explicit
     *  date it names, so the store never learns the mode. */
    private boolean saveParsed(Commitment existing, String title, Long signedAmount, int frequency,
            Long start, Long end, boolean remind, long remindBeforeMs) {
        CalendarSystem cal = existing != null && existing.schedule != null
            ? existing.schedule.calendar : iran ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN;
        java.time.ZoneId zone = existing != null && existing.schedule != null
            ? existing.schedule.zone : java.time.ZoneId.systemDefault();
        return saveParsed(existing, title, signedAmount, frequency, start, end, remind,
            remindBeforeMs, cal, zone);
    }

    private boolean saveParsed(Commitment existing, String title, Long signedAmount, int frequency,
            Long start, Long end, boolean remind, long remindBeforeMs, CalendarSystem calendar,
            java.time.ZoneId zone) {
        if (title == null || title.isEmpty() || signedAmount == null || start == null
                || remindBeforeMs < 0) return false;
        try {
            boolean saved;
            if (existing == null) {
                Commitment updated = Commitment.create(title, signedAmount, frequency, start, end,
                    remind, remindBeforeMs, calendar, zone);
                saved = updated != null && CommitmentStore.upsert(this, updated);
            } else {
                // Hold the same lock as the store across the latest read and write, retaining
                // its lazy settlement lists and all overrides (including dormant ones).
                synchronized (BalanceData.class) {
                    BalanceData.ensureResetComplete(this);
                    Commitment current = CommitmentStore.get(this, existing.id);
                    if (current == null) return false;
                    Commitment updated = new Commitment(current.id, title, signedAmount,
                        frequency, start, end, current.done, current.paid,
                        current.legacyPaidThrough, current.unpaid, remind, remindBeforeMs);
                    if (current.schedule != null) updated = updated.withSchedule(
                        CommitmentSchedule.capture(updated, current.schedule.calendar,
                            current.schedule.zone));
                    saved = CommitmentStore.upsert(this,
                        updated.withOccurrenceAmounts(current.occurrenceAmounts));
                }
            }
            if (!saved) return false;
        } catch (Exception error) {
            showCommitmentError(error);
            return false;
        }
        CommitmentReminders.scheduleAll(this);
        render();
        return true;
    }

    private void confirmDelete(String commitmentId) {
        activeDialog = new AlertDialog.Builder(this)
            .setTitle(getString(R.string.commitments_delete_title))
            .setMessage(getString(R.string.commitments_delete_message))
            .setPositiveButton(getString(R.string.commitments_delete), (d, w) -> {
                try {
                    if (!CommitmentStore.delete(this, commitmentId)) {
                        showCommitmentError(null);
                        return;
                    }
                    CommitmentReminders.scheduleAll(this);
                    render();
                } catch (Exception error) {
                    showCommitmentError(error);
                }
            })
            .setNegativeButton(getString(R.string.lock_cancel), null)
            .show();
        activeDialog.setOnDismissListener(d -> activeDialog = null);
    }

    /** Shows a store failure when it has a user-readable message; null failures stay quiet until
     *  a localized fallback is available. */
    private void showCommitmentError(Exception error) {
        String message = error == null ? null : error.getMessage();
        if (message == null || message.trim().isEmpty()) return;
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    /** A series in one line for the editor: how many of its dues around now are still
     *  remaining, and their total. */
    private String seriesSummary(Commitment c, CalendarSystem cal) {
        long now = System.currentTimeMillis();
        List<Long> dues = Commitment.occurrences(c, cal, now - 366L * 86400000L,
            now + 365L * 86400000L);
        int remaining = 0;
        BigInteger total = BigInteger.ZERO;
        for (long at : dues) {
            if (c.isSettled(at)) continue;
            remaining++;
            total = total.add(BigInteger.valueOf(c.amountAt(at)));
        }
        return getString(R.string.commitments_series, remaining, dues.size(), signedAmount(total));
    }

    // ====================================================================
    // Small builders
    // ====================================================================

    private EditText[] dateFields(int[] civil) {
        EditText year = dateField(String.valueOf(civil[0]));
        EditText month = dateField(String.valueOf(civil[1]));
        EditText day = dateField(String.valueOf(civil[2]));
        return new EditText[]{year, month, day};
    }

    private EditText dateField(String value) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setTypeface(Fonts.text(this), Typeface.NORMAL);
        e.setGravity(Gravity.CENTER);
        return e;
    }

    private LinearLayout dateRow(EditText[] fields) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        // Year/month/day stay in this order in every language, matching how the bank messages
        // and the history write dates, instead of mirroring in RTL layouts.
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        for (int i = 0; i < fields.length; i++) {
            row.addView(fields[i], new LinearLayout.LayoutParams(0, -2, 1));
            if (i + 1 < fields.length) {
                TextView sep = text("/", 14, muted);
                sep.setGravity(Gravity.CENTER);
                row.addView(sep, new LinearLayout.LayoutParams(dp(20), -2, 0));
            }
        }
        return row;
    }

    private Long parseDate(EditText[] fields, CalendarSystem cal) {
        return parseDate(fields, cal, java.time.ZoneId.systemDefault());
    }

    private Long parseDate(EditText[] fields, CalendarSystem cal, java.time.ZoneId zone) {
        try {
            int year = Integer.parseInt(BalanceData.digits(fields[0].getText().toString().trim()));
            int month = Integer.parseInt(BalanceData.digits(fields[1].getText().toString().trim()));
            int day = Integer.parseInt(BalanceData.digits(fields[2].getText().toString().trim()));
            if (!cal.ownsYear(year) || month < 1 || month > 12) return null;
            if (day < 1 || day > cal.daysInMonth(year, month)) return null;
            return Commitment.millisOf(year, month, day, cal, zone);
        } catch (Exception e) {
            return null;
        }
    }

    private LinearLayout chipRow(TextView[] chips, int selected, Runnable... actions) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < chips.length; i++) {
            final int index = i;
            TextView chip = chips[i];
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setPadding(dp(8), dp(9), dp(8), dp(9));
            chip.setOnClickListener(v -> actions[index].run());
            row.addView(chip, new LinearLayout.LayoutParams(0, -2, 1));
        }
        refreshChips(chips, selected);
        return row;
    }

    private void refreshChips(TextView[] chips, int selected) {
        for (int i = 0; i < chips.length; i++) {
            boolean on = i == selected;
            chips[i].setBackground(rounded(on ? accent : chipBg, 11));
            chips[i].setTextColor(on ? ExpressiveUi.color(this, R.color.expressive_on_primary) : fg);
        }
    }

    private String signedAmount(long n) {
        return signedAmount(BigInteger.valueOf(n));
    }

    private String signedAmount(BigInteger n) {
        String mag = displayMagnitude(this, persian, n.abs());
        if (n.signum() == 0) return mag;
        String sign = n.signum() < 0 ? "−" : "+";
        if (!persian) return sign + mag;
        // Isolate the signed number left-to-right within the Persian label.
        return "\u2066" + sign + mag + "\u2069";
    }

    /** Formats exact commitment magnitudes, including the last rial when showing toman. */
    static String displayMagnitude(Context context, boolean persian, BigInteger magnitude) {
        BigDecimal display = new BigDecimal(magnitude);
        boolean toman = CurrencyHelper.CURRENCY_TOMAN.equals(CurrencyHelper.currency(context));
        if (toman) display = display.movePointLeft(1);
        NumberFormat numbers = NumberFormat.getNumberInstance(
            persian ? new Locale("fa") : Locale.US);
        numbers.setGroupingUsed(true);
        numbers.setMaximumFractionDigits(toman ? 1 : 0);
        return numbers.format(display);
    }

    private int valueColor(long value) {
        return value < 0 ? negativeColor : value > 0 ? positiveColor : muted;
    }

    private String dateText(long millis) {
        CalendarSystem cal = iran ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN;
        return dateText(millis, cal, java.time.ZoneId.systemDefault());
    }

    private String dateText(long millis, CalendarSystem cal, java.time.ZoneId zone) {
        int[] civil = Commitment.civilDay(millis, cal, zone);
        String day = persian ? faDigits(String.valueOf(civil[2])) : String.valueOf(civil[2]);
        return day + " " + CalDate.monthName(civil[1], cal == CalendarSystem.JALALI, persian)
            + " " + yearText(civil[0]);
    }

    private String yearText(int year) {
        return persian ? faDigits(String.valueOf(year)) : String.valueOf(year);
    }

    private String faDigits(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            if (c >= '0' && c <= '9') b.append((char) ('۰' + c - '0'));
            else b.append(c);
        }
        return b.toString();
    }

    private int color(int res) {
        return ThemeColorHelper.color(this, res);
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + .5f);
    }

    private LinearLayout.LayoutParams margin(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.setMargins(dp(l), dp(t), dp(r), dp(b));
        return p;
    }

    private Typeface medium() {
        return Fonts.medium(this);
    }

    private boolean isRtl() {
        return getResources().getConfiguration().getLayoutDirection()
            == View.LAYOUT_DIRECTION_RTL;
    }

    private void applyUserTextDirection(TextView view) {
        boolean rtl = isRtl();
        view.setTextDirection(rtl ? View.TEXT_DIRECTION_RTL : View.TEXT_DIRECTION_LTR);
        int vertical = view.getGravity() & Gravity.VERTICAL_GRAVITY_MASK;
        view.setGravity(vertical | (rtl ? Gravity.RIGHT : Gravity.LEFT));
    }

    private TextView text(String s, float size, int color) {
        return text(s, size, color, null);
    }

    private TextView text(String s, float size, int color, Typeface tf) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(size);
        v.setTextColor(color);
        if (tf != null) v.setTypeface(tf);
        else v.setTypeface(Fonts.text(this), Typeface.NORMAL);
        v.setIncludeFontPadding(false);
        return v;
    }

    private TextView bold(String s, float size, int color) {
        TextView v = text(s, size, color);
        v.setTypeface(Fonts.text(this), Typeface.BOLD);
        return v;
    }

    private GradientDrawable rounded(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radius));
        return g;
    }
}
