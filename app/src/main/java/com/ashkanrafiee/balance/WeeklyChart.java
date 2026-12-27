package com.ashkanrafiee.balance;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.math.BigInteger;

final class WeeklyChart {
    static void add(InsightsActivity activity, LinearLayout card, Insights data) {
        LinearLayout legend = ExpressiveUi.row(activity);
        legend.addView(key(activity, R.string.weekly_deposits, R.color.history_dep_fg),
            new LinearLayout.LayoutParams(0, -2, 1));
        legend.addView(key(activity, R.string.weekly_withdrawals, R.color.history_wit_fg),
            new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(legend, ExpressiveUi.widthMatch(activity, 12, 8));

        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setFillViewport(true);
        RadioGroup weeks = new RadioGroup(activity);
        weeks.setOrientation(LinearLayout.HORIZONTAL);
        scroll.addView(weeks);
        card.addView(scroll, ExpressiveUi.widthMatch(activity, 0, 8));
        LinearLayout detail = ExpressiveUi.column(activity);
        detail.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        card.addView(detail);

        int first = data.in.length - data.days / 7;
        BigInteger max = BigInteger.ONE;
        for (int i = first; i < data.in.length; i++) max = max.max(data.in[i]).max(data.out[i]);
        for (int i = first; i < data.in.length; i++) {
            BigInteger in = data.in[i], out = data.out[i];
            String range = activity.range(data.today.minusWeeks(data.in.length - i), 7);
            String deposits = activity.amount(R.string.insights_in, in);
            String withdrawals = activity.amount(R.string.insights_out, out);
            String net = activity.amount(R.string.insights_net, in.subtract(out));
            RadioButton week = new RadioButton(activity);
            week.setId(View.generateViewId());
            week.setButtonDrawable(null);
            week.setGravity(Gravity.CENTER);
            week.setTypeface(Fonts.medium(activity));
            week.setTextSize(13);
            week.setTextColor(activity.color(R.color.fg));
            week.setText(activity.getString(R.string.weekly_number, i - first + 1));
            week.setContentDescription(String.join("\n", week.getText(), range, deposits, withdrawals, net));
            week.setMinWidth(activity.dp(48));
            week.setPadding(activity.dp(4), activity.dp(10), activity.dp(4), activity.dp(8));
            week.setCompoundDrawablePadding(activity.dp(6));
            week.setCompoundDrawablesRelative(null, bars(activity, in, out, max), null, null);
            StateListDrawable background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_checked}, ExpressiveUi.outline(activity,
                activity.color(R.color.expressive_surface_container_high), 14, activity.color(R.color.fg)));
            background.addState(new int[]{}, ExpressiveUi.shape(activity, Color.TRANSPARENT, 14));
            week.setBackground(background);
            week.setForeground(new RippleDrawable(ColorStateList.valueOf(
                ThemeHelper.isDark(activity) ? 0x40FFFFFF : 0x30000000), null,
                ExpressiveUi.shape(activity, Color.WHITE, 14)));
            week.setOnCheckedChangeListener((button, checked) -> {
                if (!checked) return;
                detail.removeAllViews();
                detail.addView(ExpressiveUi.heading(activity, range, 16));
                activity.line(detail, deposits);
                activity.line(detail, withdrawals);
                activity.line(detail, net);
            });
            weeks.addView(week, new RadioGroup.LayoutParams(-2, -2, 1));
            if (i == data.in.length - 1) week.setChecked(true);
        }
        scroll.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (oldR == oldL) scroll.scrollTo(v.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL
                ? 0 : weeks.getWidth(), 0);
        });
    }

    private static TextView key(InsightsActivity activity, int label, int color) {
        TextView text = ExpressiveUi.label(activity, activity.getString(label), 14, activity.color(R.color.fg));
        Drawable dot = ExpressiveUi.shape(activity, activity.color(color), 6);
        dot.setBounds(0, 0, activity.dp(12), activity.dp(12));
        text.setCompoundDrawablesRelative(dot, null, null, null);
        text.setCompoundDrawablePadding(activity.dp(6));
        return text;
    }

    private static Drawable bars(InsightsActivity activity, BigInteger in, BigInteger out, BigInteger max) {
        LayerDrawable bars = new LayerDrawable(new Drawable[]{
            ExpressiveUi.shape(activity, activity.color(R.color.history_dep_fg), 5),
            ExpressiveUi.shape(activity, activity.color(R.color.history_wit_fg), 5)
        });
        int height = activity.dp(120), offset = activity.dp(16);
        bars.setLayerInsetRelative(0, 0, height - scaled(in, max, height), offset, 0);
        bars.setLayerInsetRelative(1, offset, height - scaled(out, max, height), 0, 0);
        bars.setBounds(0, 0, activity.dp(28), height);
        return bars;
    }

    private static int scaled(BigInteger value, BigInteger max, int height) {
        if (value.signum() == 0) return 0;
        return Math.max(1, value.multiply(BigInteger.valueOf(height)).divide(max).intValue());
    }
}
