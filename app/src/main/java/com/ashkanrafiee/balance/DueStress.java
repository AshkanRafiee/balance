package com.ashkanrafiee.balance;

import android.content.Context;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.Arrays;

final class DueStress {
    private static final int DAYS = 30;
    final Reserve onTime, late, none;

    static DueStress load(Context context, LocalDate today) throws Exception {
        return calculate(BalanceData.readCommitments(context), today,
            RegionHelper.isIran(context) ? CalendarSystem.JALALI : CalendarSystem.GREGORIAN);
    }

    static DueStress calculate(Iterable<Commitment> commitments, LocalDate today, CalendarSystem calendar) {
        BigInteger[] payments = new BigInteger[DAYS], receipts = new BigInteger[DAYS];
        Arrays.fill(payments, BigInteger.ZERO);
        Arrays.fill(receipts, BigInteger.ZERO);
        for (Commitment c : commitments) {
            if (c.isPayment()) {
                CommitmentOutstanding overdue = new CommitmentOutstanding(c, calendar, today.minusDays(1));
                payments[0] = payments[0].subtract(overdue.amount);
            }
            CommitmentSchedule schedule = c.scheduleForDisplay(calendar);
            schedule.visit(c.frequency, schedule.instant(today), schedule.instant(today.plusDays(DAYS)) - 1,
                due -> {
                    if (c.isSettled(due)) return;
                    int day = (int) (CommitmentSchedule.day(due, schedule.zone).toEpochDay() - today.toEpochDay());
                    BigInteger amount = BigInteger.valueOf(c.amountAt(due));
                    if (c.isPayment()) payments[day] = payments[day].subtract(amount);
                    else receipts[day] = receipts[day].add(amount);
                }, -1);
        }
        Reserve none = new Reserve(today, payments, receipts, DAYS);
        return none.amount.signum() == 0 ? null : new DueStress(today, payments, receipts, none);
    }

    private DueStress(LocalDate today, BigInteger[] payments, BigInteger[] receipts, Reserve none) {
        this.none = none;
        onTime = new Reserve(today, payments, receipts, 0);
        late = new Reserve(today, payments, receipts, 7);
    }

    static final class Reserve {
        final BigInteger amount;
        final LocalDate peak;

        Reserve(LocalDate today, BigInteger[] payments, BigInteger[] receipts, int delay) {
            BigInteger gap = BigInteger.ZERO, maximum = BigInteger.ZERO;
            LocalDate date = null;
            for (int day = 0; day < DAYS; day++) {
                gap = gap.add(payments[day]);
                // Receipts cannot fund payments until the following day.
                if (gap.compareTo(maximum) > 0) {
                    maximum = gap;
                    date = today.plusDays(day);
                }
                if (day >= delay) gap = gap.subtract(receipts[day - delay]);
            }
            amount = maximum;
            peak = date;
        }

        String describe(InsightsActivity activity, int label) {
            String text = activity.amount(label, amount);
            return peak == null ? text : activity.getString(R.string.due_stress_peak, text, activity.date(peak));
        }
    }

    void add(InsightsActivity activity, LinearLayout body) {
        LinearLayout card = ExpressiveUi.card(activity, activity.color(R.color.panel), ExpressiveUi.RADIUS_CARD, 18);
        TextView heading = ExpressiveUi.heading(activity, activity.getString(R.string.due_stress_title), 20);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        card.addView(heading);
        body.addView(card, ExpressiveUi.widthMatch(activity, 0, 12));
        if (onTime.amount.equals(none.amount)) {
            activity.line(card, none.describe(activity, R.string.due_stress_only));
        } else {
            activity.line(card, onTime.describe(activity, R.string.due_stress_on_time));
            activity.line(card, late.describe(activity, R.string.due_stress_late));
            activity.line(card, none.describe(activity, R.string.due_stress_none));
        }
        activity.line(card, activity.getString(R.string.due_stress_summary));
        activity.line(activity.explanation(card), activity.getString(R.string.due_stress_scope));
    }
}
