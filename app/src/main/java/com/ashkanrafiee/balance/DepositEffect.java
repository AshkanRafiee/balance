package com.ashkanrafiee.balance;

import android.widget.LinearLayout;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;

/** Within-person comparison of isolated deposits with nearby unexposed periods. */
final class DepositEffect {
    private static final long DAY = 86_400_000L;
    final BigInteger after, usual;
    final int consistent, pairs;

    private DepositEffect(BigInteger after, BigInteger usual, int consistent, int pairs) {
        this.after = after;
        this.usual = usual;
        this.consistent = consistent;
        this.pairs = pairs;
    }

    static DepositEffect detect(List<Transaction> recent, LocalDate today, ZoneId zone) {
        long start = today.minusDays(168).atStartOfDay(zone).toInstant().toEpochMilli();
        long end = today.atStartOfDay(zone).toInstant().toEpochMilli();
        TreeMap<Long, Long> deposits = new TreeMap<>();
        TreeMap<Long, List<Long>> withdrawals = new TreeMap<>();
        for (Transaction t : recent) {
            if (t.date < start || t.date >= end) continue;
            // Same-time deposits are ambiguous. Keep them as exposure blockers only.
            if (t.amount > 0) deposits.merge(t.date, t.amount, (x, y) -> 0L);
            if (t.amount < 0) withdrawals.computeIfAbsent(t.date, k -> new ArrayList<>()).add(t.amount);
        }
        if (deposits.size() < 8 || withdrawals.isEmpty()) return null;
        long first = Math.min(deposits.firstKey(), withdrawals.firstKey()) + DAY;
        TreeSet<Long> used = new TreeSet<>();
        List<BigInteger> after = new ArrayList<>(), usual = new ArrayList<>(), differences = new ArrayList<>();
        int higher = 0, lower = 0;
        for (long d : deposits.keySet()) {
            if (d < first || d > end - DAY || deposits.get(d) == 0) continue;
            if (!deposits.subMap(d - DAY, d).isEmpty() || !deposits.subMap(d, false, d + DAY, false).isEmpty()) continue;
            if (withdrawals.containsKey(d)) continue; // Posting order unknown.
            // Skip likely transfers between own accounts, in either posting order.
            long margin = 15 * 60_000L;
            if (withdrawals.subMap(d - margin, true, d + margin, true).values().stream()
                    .anyMatch(values -> values.contains(-deposits.get(d)))) continue;
            var local = Instant.ofEpochMilli(d).atZone(zone);
            int direction = after.size() % 2 == 0 ? -1 : 1;
            for (int weeks : new int[]{direction, -direction, 2 * direction, -2 * direction}) {
                var match = local.plusWeeks(weeks);
                if (!match.toLocalTime().equals(local.toLocalTime())) continue; // DST gap
                long c = match.toInstant().toEpochMilli();
                if (c < first || c > end - DAY || !deposits.subMap(c - DAY, c + DAY).isEmpty()) continue;
                if (!used.subSet(c - DAY, false, c + DAY, false).isEmpty()) continue;
                // A missing week of messages is not evidence of zero withdrawals.
                if (withdrawals.subMap(c - 3 * DAY, c + 4 * DAY).isEmpty()) continue;
                used.add(c);
                BigInteger a = total(withdrawals, d), b = total(withdrawals, c);
                after.add(a);
                usual.add(b);
                differences.add(a.subtract(b));
                if (a.compareTo(b) > 0) higher++;
                if (a.compareTo(b) < 0) lower++;
                break;
            }
        }
        int pairs = after.size(), consistent = Math.max(higher, lower);
        if (pairs < 8 || consistent * 4 < pairs * 3) return null;
        // Two-sided exact sign test, ignoring ties. A large transfer gets only one vote.
        int n = higher + lower;
        double term = Math.scalb(1.0, -n), tail = term;
        for (int k = 1; k <= n - consistent; k++) {
            term *= (double) (n - k + 1) / k;
            tail += term;
        }
        if (2 * tail > 0.05) return null;
        BigInteger a = median(after), b = median(usual), delta = median(differences);
        if (a.compareTo(b) != delta.signum() || delta.signum() == 0) return null;
        // Require a 25% shift in both the paired differences and displayed medians.
        if (delta.abs().min(a.subtract(b).abs()).shiftLeft(2).compareTo(b) < 0) return null;
        return new DepositEffect(a, b, consistent, pairs);
    }

    private static BigInteger total(TreeMap<Long, List<Long>> withdrawals, long start) {
        BigInteger sum = BigInteger.ZERO;
        for (List<Long> amounts : withdrawals.subMap(start, start + DAY).values())
            for (long amount : amounts) sum = sum.subtract(BigInteger.valueOf(amount));
        return sum;
    }

    private static BigInteger median(List<BigInteger> amounts) {
        amounts.sort(null);
        int n = amounts.size();
        return amounts.get(n / 2).add(amounts.get((n - 1) / 2)).divide(BigInteger.valueOf(2));
    }

    void add(InsightsActivity a, LinearLayout body) {
        LinearLayout card = ExpressiveUi.card(a, a.color(R.color.panel), ExpressiveUi.RADIUS_CARD, 18);
        var title = ExpressiveUi.heading(a, a.getString(R.string.deposit_effect_title), 20);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        card.addView(title);
        a.line(card, a.amount(R.string.deposit_effect_after, after));
        a.line(card, a.amount(R.string.deposit_effect_usual, usual));
        a.line(card, a.getString(after.compareTo(usual) > 0 ? R.string.deposit_effect_more
            : R.string.deposit_effect_less, CurrencyHelper.display(a, consistent), CurrencyHelper.display(a, pairs)));
        a.line(card, a.getString(R.string.deposit_effect_note));
        a.line(a.explanation(card), a.getString(R.string.deposit_effect_match));
        body.addView(card, ExpressiveUi.widthMatch(a, 0, 12));
    }
}
