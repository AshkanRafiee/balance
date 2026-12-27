package com.ashkanrafiee.balance;

import android.widget.LinearLayout;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class DebitReview {
    private static final long WINDOW = 10 * 60_000L;
    record Example(LocalDate date, BigInteger amount, long gap, double score) {}
    final List<Example> examples;

    private DebitReview(List<Example> examples) { this.examples = examples; }

    static DebitReview detect(List<Transaction> recent, LocalDate today, ZoneId zone) {
        long start = today.minusDays(168).atStartOfDay(zone).toInstant().toEpochMilli();
        long end = today.atStartOfDay(zone).toInstant().toEpochMilli();
        Map<Long, List<Transaction>> groups = new HashMap<>();
        for (Transaction t : recent) {
            if (t.date >= start && t.date < end && t.amount < 0 && t.balance != null)
                groups.computeIfAbsent(t.amount, k -> new ArrayList<>()).add(t);
        }
        List<Example> examples = new ArrayList<>();
        for (var group : groups.entrySet()) {
            var rows = group.getValue();
            if (rows.size() < 2) continue;
            rows.sort(Comparator.comparingLong(t -> t.date));
            BigInteger amount = BigInteger.valueOf(group.getKey()).negate();
            Map<BigInteger, Long> seen = new HashMap<>();
            long last = 0, gap = 0;
            int count = 0;
            for (Transaction t : rows) {
                BigInteger balance = BigInteger.valueOf(t.balance);
                Long same = seen.get(balance);
                if (same != null && t.date - same <= WINDOW) continue; // repeated report
                seen.put(balance, t.date);
                count++;
                Long first = seen.get(balance.add(amount));
                if (first != null && first < t.date && t.date - first <= WINDOW) {
                    last = t.date;
                    gap = last - first;
                }
            }
            if (gap == 0) continue;
            // One latest pair per amount. Discount common amounts and halve weight every four weeks.
            LocalDate date = Instant.ofEpochMilli(last).atZone(zone).toLocalDate();
            double score = amount.doubleValue() / count * Math.pow(0.5, (today.toEpochDay() - date.toEpochDay()) / 28.0);
            examples.add(new Example(date, amount, gap, score));
        }
        if (examples.isEmpty()) return null;
        examples.sort(Comparator.comparingDouble(Example::score).thenComparing(Example::date)
            .thenComparing(Example::amount).reversed());
        return new DebitReview(new ArrayList<>(examples.subList(0, Math.min(3, examples.size()))));
    }

    void add(InsightsActivity a, LinearLayout body) {
        LinearLayout card = ExpressiveUi.card(a, a.color(R.color.panel), ExpressiveUi.RADIUS_CARD, 18);
        var title = ExpressiveUi.heading(a, a.getString(R.string.debit_review_title), 20);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        card.addView(title);
        for (Example e : examples) {
            long minutes = Math.round(e.gap / 60_000.0);
            String gap = e.gap < 60_000 ? a.getString(R.string.debit_review_short)
                : a.getResources().getQuantityString(R.plurals.debit_review_minutes, (int) minutes,
                    CurrencyHelper.display(a, minutes));
            a.line(card, a.getString(R.string.debit_review_pair, a.date(e.date),
                a.amount(R.string.debit_review_each, e.amount), gap));
        }
        a.line(card, a.getString(R.string.debit_review_note));
        body.addView(card, ExpressiveUi.widthMatch(a, 0, 12));
    }
}
