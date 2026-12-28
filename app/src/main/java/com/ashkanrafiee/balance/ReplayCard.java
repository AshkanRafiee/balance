package com.ashkanrafiee.balance;

import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.math.BigInteger;
import java.time.LocalDate;

final class ReplayCard {
    static void add(InsightsActivity a, LinearLayout card, WeekReplay replay, LocalDate today) {
        if (replay.typical.signum() == 0) {
            a.line(card, a.getString(R.string.replay_zero, replay.typicalCovered, replay.count));
        } else {
            startingBalance(a, card, R.string.replay_typical, replay.typical, replay.typicalCovered, replay.count);
        }
        if (!replay.reserve.equals(replay.typical)) {
            startingBalance(a, card, R.string.replay_harder, replay.reserve, replay.reserveCovered, replay.count);
        }
        a.line(card, a.getString(R.string.replay_caution));
        LinearLayout info = a.explanation(card);
        a.line(info, a.getString(R.string.replay_limits));
        if (!replay.reserve.equals(replay.typical)) a.line(info, a.getString(R.string.replay_levels));
        a.line(info, a.getString(R.string.replay_order));
        if (replay.delayedReserve.compareTo(replay.reserve) > 0) {
            a.line(info, a.getString(R.string.replay_late, money(a, replay.delayedReserve), replay.delayedCovered, replay.count));
        }
        if (replay.matchedReserve != null && !replay.matchedReserve.equals(replay.reserve)) {
            a.line(info, a.getString(R.string.replay_nearest, money(a, replay.matchedReserve), replay.matchedCovered));
        }
        TextView tryIt = ExpressiveUi.button(a, a.getString(R.string.replay_try), true);
        card.addView(tryIt, ExpressiveUi.widthMatch(a, 12, 0));
        tryIt.setOnClickListener(v -> {
            tryIt.setVisibility(View.GONE);
            a.line(card, a.getString(R.string.replay_test));
            EditText funds = field(a, card, R.string.replay_funds);
            EditText price = field(a, card, R.string.replay_price);
            LinearLayout result = ExpressiveUi.column(a);
            result.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            Runnable calculate = () -> {
                result.removeAllViews();
                Long opening = CashStore.parseAmount(a, funds.getText().toString());
                Long cost = CashStore.parseAmount(a, price.getText().toString());
                if (opening == null || cost == null || opening < 0 || cost <= 0) {
                    if (funds.length() > 0 && price.length() > 0) a.line(result, a.getString(R.string.replay_invalid));
                    return;
                }
                BigInteger available = BigInteger.valueOf(opening), purchase = BigInteger.valueOf(cost);
                BigInteger remaining = available.subtract(purchase);
                int label = cost > opening ? R.string.replay_shortfall : R.string.replay_left;
                result.addView(ExpressiveUi.heading(a, a.getString(label, money(a, remaining.abs())), 18),
                    ExpressiveUi.widthMatch(a, 12, 0));
                int now = replay.covered(available, purchase, 0);
                a.line(result, a.getString(R.string.replay_now, replay.covered(available, BigInteger.ZERO, 0), now, replay.count));
                int best = now, wait = 0;
                for (int d = 1; d < 7; d++) {
                    int n = replay.covered(available, purchase, d);
                    if (n > best) { best = n; wait = d; }
                }
                if (wait != 0) a.line(result, a.getString(R.string.replay_wait, a.date(today.plusDays(wait)), best, replay.count));
                if (remaining.compareTo(replay.reserve) < 0 && available.compareTo(replay.reserve) > 0) {
                    a.line(result, a.getString(R.string.replay_adjust, money(a, available.subtract(replay.reserve)),
                        replay.reserveCovered, replay.count));
                }
                LinearLayout details = a.explanation(result);
                a.line(details, a.getString(R.string.replay_timing));
                if (replay.withdrawalCount() >= 12 && cost <= opening) {
                    int before = replay.individuallyCovered(available);
                    int after = replay.individuallyCovered(remaining);
                    a.line(details, a.getString(R.string.pressure_purchase, before, after, replay.withdrawalCount()));
                    if (remaining.compareTo(replay.singleBuffer()) < 0)
                        a.line(details, a.getString(R.string.pressure_single, money(a, replay.singleBuffer())));
                }
            };
            android.text.TextWatcher watcher = new android.text.TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) {}
                public void afterTextChanged(android.text.Editable s) { calculate.run(); }
            };
            funds.addTextChangedListener(watcher);
            price.addTextChangedListener(watcher);
            card.addView(result);
            funds.requestFocus();
        });
    }

    private static void startingBalance(InsightsActivity a, LinearLayout card, int label, BigInteger amount,
            int covered, int count) {
        card.addView(ExpressiveUi.heading(a, a.getString(label, money(a, amount)), 20),
            ExpressiveUi.widthMatch(a, 12, 0));
        a.line(card, a.getString(R.string.replay_buffer, covered, count));
    }

    private static String money(InsightsActivity a, BigInteger value) {
        return "\u2066" + CurrencyHelper.amountExact(a, value) + "\u2069\u00a0" + CurrencyHelper.label(a);
    }

    private static EditText field(InsightsActivity a, LinearLayout card, int label) {
        EditText field = new EditText(a);
        field.setId(View.generateViewId());
        TextView caption = ExpressiveUi.label(a, a.getString(label, CurrencyHelper.label(a)), 15, a.color(R.color.fg));
        caption.setLabelFor(field.getId());
        card.addView(caption, ExpressiveUi.widthMatch(a, 12, 0));
        field.setSingleLine(true);
        field.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        field.setSaveEnabled(false);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        field.setTextColor(a.color(R.color.fg));
        field.setTextDirection(View.TEXT_DIRECTION_LTR);
        field.setMinHeight(a.dp(48));
        card.addView(field, ExpressiveUi.widthMatch(a, 0, 0));
        return field;
    }
}
