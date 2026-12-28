package com.ashkanrafiee.balance;

import android.widget.LinearLayout;
import android.widget.TextView;

import java.math.BigInteger;
import java.text.NumberFormat;
import java.time.LocalDate;

final class BehaviorCards {
    private BehaviorCards() {}

    static void add(InsightsActivity activity, LinearLayout body, Insights data) {
        if (data.withdrawalCount == 0) return;
        LinearLayout card = ExpressiveUi.card(activity, ExpressiveUi.color(activity, R.color.panel),
            ExpressiveUi.RADIUS_CARD, 18);
        TextView heading = ExpressiveUi.heading(activity, activity.getString(R.string.behavior_title), 20);
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        card.addView(heading);
        body.addView(card, ExpressiveUi.widthMatch(activity, 0, 12));

        line(card, R.string.behavior_days, CurrencyHelper.display(activity, data.activeDays),
            CurrencyHelper.display(activity, data.days));
        line(card, R.string.behavior_current, CurrencyHelper.display(activity, data.withdrawalCount),
            money(activity, data.medianWithdrawal));
        boolean compare = data.currentCovered && data.priorCovered && data.previousWithdrawalCount > 0;
        if (compare) {
            line(card, R.string.behavior_previous, CurrencyHelper.display(activity, data.previousWithdrawalCount),
                money(activity, data.previousMedian));
        }
        if (data.withdrawalCount > 1) {
            String peak = money(activity, data.busiestDayAmount);
            if (data.busiestDay == null) line(card, R.string.behavior_tied, peak);
            else line(card, R.string.behavior_peak, date(activity, data.busiestDay), peak);
        }
        line(activity.explanation(card), R.string.behavior_typical);
        if (!compare || data.withdrawals.signum() <= 0) return;
        if (data.withdrawalCount >= 4 && data.previousWithdrawalCount >= 4) {
            boolean more = data.withdrawalCount > data.previousWithdrawalCount;
            boolean larger = data.medianWithdrawal.compareTo(data.previousMedian) > 0;
            if (more || larger) line(card, more && larger ? R.string.behavior_both
                : more ? R.string.behavior_more : R.string.behavior_larger);
        }
        if (data.smallCount > 0 && data.previousMedian.signum() > 0) {
            NumberFormat share = NumberFormat.getPercentInstance(
                activity.getResources().getConfiguration().getLocales().get(0));
            share.setMaximumFractionDigits(1);
            line(card, R.string.behavior_small, CurrencyHelper.display(activity, data.smallCount),
                money(activity, data.smallTotal),
                share.format(data.smallTotal.doubleValue() / data.withdrawals.doubleValue()));
        }
    }

    private static void line(LinearLayout card, int text, Object... args) {
        android.content.Context context = card.getContext();
        card.addView(ExpressiveUi.label(context, context.getString(text, args), 15,
            ExpressiveUi.color(context, R.color.fg)), ExpressiveUi.widthMatch(context, 8, 0));
    }

    private static String money(InsightsActivity activity, BigInteger value) {
        return "\u2066" + CurrencyHelper.amountExact(activity, value) + "\u2069 " + CurrencyHelper.label(activity);
    }

    private static String date(InsightsActivity activity, LocalDate date) {
        boolean iran = RegionHelper.isIran(activity), fa = LocaleHelper.isPersian(activity);
        CalDate d = CalDate.fromGregorian(date.getYear(), date.getMonthValue(), date.getDayOfMonth(), iran);
        String s = d.day + " " + CalDate.monthName(d.month, iran, fa) + " " + d.year;
        return fa ? HistoryActivity.faDigitsString(s) : s;
    }
}
