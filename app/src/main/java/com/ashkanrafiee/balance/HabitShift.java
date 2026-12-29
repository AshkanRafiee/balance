package com.ashkanrafiee.balance;

import android.widget.LinearLayout;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Compare complete seven-day blocks, newest first. Each week has equal weight. */
final class HabitShift {
    final boolean frequency;
    final LocalDate since;
    final int weeks, baseline, sustained;
    final double before, after;
    private final double p;

    private HabitShift(boolean frequency, LocalDate today, int weeks, int baseline, int sustained,
            double before, double after, double p) {
        this.frequency = frequency;
        this.since = today.minusWeeks(weeks);
        this.weeks = weeks;
        this.baseline = baseline;
        this.sustained = sustained;
        this.before = before;
        this.after = after;
        this.p = p;
    }

    static HabitShift detect(List<Transaction> recent, LocalDate today, ZoneId zone) {
        List<List<Long>> blocks = new ArrayList<>();
        for (int i = 0; i < 24; i++) blocks.add(new ArrayList<>());
        boolean[] seen = new boolean[24];
        long oldest = 0;
        for (Transaction t : recent) {
            long age = today.toEpochDay() - Instant.ofEpochMilli(t.date).atZone(zone).toLocalDate().toEpochDay();
            oldest = Math.max(oldest, age);
            if (age < 1 || age > 168 || t.amount == 0) continue;
            int i = (int) (age - 1) / 7;
            seen[i] = true;
            if (t.amount < 0) blocks.get(i).add(t.amount);
        }
        // A silent week could be a gap in SMS history. Never count it as zero spending.
        int n = 0;
        while (n < 24 && seen[n] && oldest >= 7 * (n + 1)) n++;
        if (n < 12) return null;
        double[] counts = new double[n], sizes = new double[n];
        for (int i = 0; i < n; i++) {
            List<Long> week = blocks.get(i);
            counts[i] = week.size();
            if (week.isEmpty()) continue;
            week.sort(null);
            sizes[i] = -(week.get(week.size() / 2) / 2.0 + week.get((week.size() - 1) / 2) / 2.0);
        }
        HabitShift best = scan(counts, true, today, null);
        for (double size : sizes) if (size == 0) return best; // No median for an empty week.
        return scan(sizes, false, today, best);
    }

    private static double median(double[] values, int start, int end) {
        double[] sorted = Arrays.copyOfRange(values, start, end);
        Arrays.sort(sorted);
        return (sorted[sorted.length / 2] + sorted[(sorted.length - 1) / 2]) / 2;
    }

    private static HabitShift scan(double[] values, boolean frequency, LocalDate today, HabitShift best) {
        int n = values.length;
        // Exact permutation distribution of Wilcoxon rank sums. Double midranks to keep
        // ties exact. Even the largest row has only C(24,12) = 2,704,156 assignments.
        int[][] ways = new int[n - 8 + 1][n * (n + 1) + 1];
        ways[0][0] = 1;
        int[] ranks = new int[n];
        for (int i = 0; i < n; i++) {
            int rank = 1;
            for (double v : values) rank += v < values[i] ? 2 : v == values[i] ? 1 : 0;
            ranks[i] = rank;
            for (int k = Math.min(i + 1, n - 8); k > 0; k--)
                for (int s = rank; s < ways[k].length; s++) ways[k][s] += ways[k - 1][s - rank];
        }
        double threshold = 0.05 / (2 * (n - 11)); // Bonferroni: both metrics and every split.
        int sum = 0;
        for (int k = 1; k <= n - 8; k++) {
            sum += ranks[k - 1];
            if (k < 4) continue;
            double before = median(values, k, n), after = median(values, 0, k);
            double minimum = Math.max(frequency ? 2 : 1, before * 0.30);
            if (Math.abs(after - before) < minimum) continue;
            int sustained = 0;
            for (int i = 0; i < k; i++) {
                if ((after > before ? values[i] - before : before - values[i]) >= minimum) sustained++;
                else if (i < 2) break; // Both latest weeks must still show the shift.
            }
            if (sustained < 4 || sustained * 4 < k * 3) continue;
            int center = k * (n + 1), extreme = 0, total = 0;
            for (int s = 0; s < ways[k].length; s++) {
                total += ways[k][s];
                if (Math.abs(s - center) >= Math.abs(sum - center)) extreme += ways[k][s];
            }
            double p = (double) extreme / total;
            if (p <= threshold && (best == null || p < best.p))
                best = new HabitShift(frequency, today, k, n - k, sustained, before, after, p);
        }
        return best;
    }

    private String value(InsightsActivity a, double v) {
        if (!frequency) return "\u2066" + CurrencyHelper.amountExact(a, Math.round(v)) + "\u2069 " + CurrencyHelper.label(a);
        String count = CurrencyHelper.display(a, (long) v);
        return v == (long) v ? count : count + (LocaleHelper.isPersian(a) ? "٫۵" : ".5");
    }

    void add(InsightsActivity a, LinearLayout body) {
        LinearLayout card = ExpressiveUi.card(a, a.color(R.color.panel), ExpressiveUi.RADIUS_CARD, 18);
        var title = ExpressiveUi.heading(a, a.getString(frequency ? R.string.shift_frequency : R.string.shift_size), 20);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        card.addView(title);
        a.line(card, a.getString(frequency ? R.string.shift_counts : R.string.shift_amounts,
            a.date(since), value(a, before), value(a, after), CurrencyHelper.display(a, baseline)));
        a.line(card, a.getString(after > before ? R.string.shift_higher : R.string.shift_lower,
            CurrencyHelper.display(a, sustained), CurrencyHelper.display(a, weeks)));
        a.line(card, a.getString(R.string.shift_review));
        body.addView(card, ExpressiveUi.widthMatch(a, 0, 12));
    }
}
