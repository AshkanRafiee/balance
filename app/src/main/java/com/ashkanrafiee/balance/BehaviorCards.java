package com.ashkanrafiee.balance;

import android.widget.LinearLayout;
import android.widget.TextView;

import java.math.BigInteger;
import java.text.NumberFormat;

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
            money(activity, data.medianWithdrawal), activity.range(data.today.minusDays(data.days), data.days));
        boolean compare = data.currentCovered && data.priorCovered && data.previousWithdrawalCount > 0;
        if (compare) {
            line(card, R.string.behavior_current, CurrencyHelper.display(activity, data.previousWithdrawalCount),
                money(activity, data.previousMedian), activity.range(data.today.minusDays(2L * data.days), data.days));
        }
        if (data.withdrawalCount > 1) {
            String peak = money(activity, data.busiestDayAmount);
            if (data.busiestDay == null) line(card, R.string.behavior_tied, peak);
            else line(card, R.string.behavior_peak, activity.date(data.busiestDay), peak);
        }
        LinearLayout info = activity.explanation(card);
        line(info, R.string.behavior_typical);
        if (!compare || data.withdrawals.signum() <= 0) return;
        if (data.withdrawalCount >= 4 && data.previousWithdrawalCount >= 4) {
            boolean more = data.withdrawalCount > data.previousWithdrawalCount;
            boolean larger = data.medianWithdrawal.compareTo(data.previousMedian) > 0;
            if (more || larger) line(info, more && larger ? R.string.behavior_both
                : more ? R.string.behavior_more : R.string.behavior_larger);
        }
        if (data.smallCount > 0 && data.previousMedian.signum() > 0) {
            NumberFormat share = NumberFormat.getPercentInstance(
                activity.getResources().getConfiguration().getLocales().get(0));
            share.setMaximumFractionDigits(1);
            line(info, R.string.behavior_small, CurrencyHelper.display(activity, data.smallCount),
                money(activity, data.smallTotal),
                share.format(data.smallTotal.doubleValue() / data.withdrawals.doubleValue()), money(activity, data.previousMedian));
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

}
