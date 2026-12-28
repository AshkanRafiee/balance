package com.ashkanrafiee.balance;

import android.widget.LinearLayout;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

final class DepositRhythm {
    private static final int DAYS = 168;
    final int elapsed, matches, waitDays, covered;
    final BigInteger buffer;

    private DepositRhythm(int elapsed, List<Integer> waits, List<BigInteger> totals) {
        this.elapsed = elapsed;
        matches = waits.size();
        Collections.sort(waits);
        Collections.sort(totals);
        // Nearest ranks: lower median and smallest amount covering at least 4 in 5.
        waitDays = waits.get((matches - 1) / 2);
        buffer = totals.get(matches - matches / 5 - 1);
        int count = 0;
        for (BigInteger total : totals) if (total.compareTo(buffer) <= 0) count++;
        covered = count;
    }

    static DepositRhythm detect(List<Transaction> recent, LocalDate today, ZoneId zone) {
        LocalDate first = today.minusDays(DAYS);
        boolean[] deposits = new boolean[DAYS];
        BigInteger[] withdrawals = new BigInteger[DAYS];
        Arrays.fill(withdrawals, BigInteger.ZERO);
        int last = -1;
        for (Transaction t : recent) {
            LocalDate date = Instant.ofEpochMilli(t.date).atZone(zone).toLocalDate();
            if (date.isBefore(first) || !date.isBefore(today)) continue;
            int day = (int) (date.toEpochDay() - first.toEpochDay());
            if (t.amount > 0) {
                deposits[day] = true;
                last = Math.max(last, day);
            } else if (t.amount < 0) {
                withdrawals[day] = withdrawals[day].subtract(BigInteger.valueOf(t.amount));
            }
        }
        if (last < 0) return null;

        int elapsed = DAYS - last;
        List<Integer> waits = new ArrayList<>();
        List<BigInteger> totals = new ArrayList<>();
        int previous = -1, active = 0;
        for (int end = 0; end <= last; end++) {
            if (!deposits[end]) continue;
            int start = previous + elapsed;
            // At midnight the next deposit may still arrive today. Include its entire
            // day, even withdrawals after it. Neither open edge forms a complete gap.
            if (previous >= 0 && start <= end) {
                BigInteger total = BigInteger.ZERO;
                for (int day = start; day <= end; day++) total = total.add(withdrawals[day]);
                waits.add(end - start);
                totals.add(total);
                if (total.signum() > 0) active++;
            }
            previous = end;
        }
        // Keep zero totals in both distributions, but require repeated withdrawal evidence.
        if (waits.size() < 5 || active < 3 || active <= waits.size() / 5) return null;
        return new DepositRhythm(elapsed, waits, totals);
    }

    void add(InsightsActivity a, LinearLayout body) {
        LinearLayout card = ExpressiveUi.card(a, a.color(R.color.panel), ExpressiveUi.RADIUS_CARD, 18);
        var title = ExpressiveUi.heading(a, a.getString(R.string.rhythm_title), 20);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        card.addView(title);
        card.addView(ExpressiveUi.heading(a, a.amount(R.string.insights_value, buffer), 24));
        a.line(card, elapsed == 1 ? a.getString(R.string.rhythm_yesterday)
            : a.getString(R.string.rhythm_elapsed, elapsed));
        a.line(card, a.getString(R.string.rhythm_covered, covered, matches));
        LinearLayout info = a.explanation(card);
        a.line(info, a.getString(R.string.rhythm_window));
        a.line(info, waitDays == 0 ? a.getString(R.string.rhythm_same_day)
            : a.getResources().getQuantityString(R.plurals.rhythm_wait, waitDays, waitDays));
        a.line(info, a.getString(R.string.rhythm_limits));
        body.addView(card, ExpressiveUi.widthMatch(a, 0, 12));
    }
}
