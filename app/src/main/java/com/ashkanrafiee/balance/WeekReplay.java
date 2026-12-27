package com.ashkanrafiee.balance;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Counterfactuals on whole observed weeks. Keep both legs of transfers; don't infer income. */
final class WeekReplay {
    private static final class Week {
        final BigInteger[] in = new BigInteger[7], out = new BigInteger[7];
        int count;

        Week() {
            Arrays.fill(in, BigInteger.ZERO);
            Arrays.fill(out, BigInteger.ZERO);
        }

        // Canberra distance is bounded per feature: a large transfer cannot dominate by scale.
        double distance(Week other) {
            double sum = 0;
            for (int d = 0; d < 7; d++) {
                sum += distance(in[d], other.in[d]) + distance(out[d], other.out[d]);
            }
            return sum + Math.abs(count - other.count) / ((double) count + other.count);
        }

        private static double distance(BigInteger a, BigInteger b) {
            return a.equals(b) ? 0 : a.subtract(b).abs().doubleValue() / a.add(b).doubleValue();
        }

        BigInteger[] drawdown(int delay) {
            BigInteger[] needed = new BigInteger[7];
            BigInteger deficit = BigInteger.ZERO;
            for (int day = 0; day < 7; day++) {
                deficit = deficit.add(out[day]);
                needed[day] = deficit;
                if (day >= delay) deficit = deficit.subtract(in[day - delay]);
            }
            return needed;
        }
    }

    final int count, target;
    final BigInteger reserve, delayedReserve;
    final BigInteger matchedReserve;
    private final BigInteger[][] paths;

    static WeekReplay build(List<Transaction> recent, LocalDate today, ZoneId zone) {
        Week[] weeks = new Week[24];
        Arrays.setAll(weeks, i -> new Week());
        int oldest = 0;
        for (Transaction t : recent) {
            if (t.amount == 0) continue;
            long age = today.toEpochDay() - Instant.ofEpochMilli(t.date).atZone(zone).toLocalDate().toEpochDay();
            if (age <= 0) continue;
            oldest = Math.max(oldest, (int) Math.min(169, age));
            if (age > 168) continue;
            int index = 168 - (int) age;
            Week week = weeks[index / 7];
            BigInteger[] amounts = t.amount < 0 ? week.out : week.in;
            amounts[index % 7] = amounts[index % 7].add(BigInteger.valueOf(t.amount).abs());
            week.count++;
        }
        int first = weeks.length - (oldest - 1) / 7;
        List<Integer> active = new ArrayList<>();
        for (int i = first; i < weeks.length; i++) if (weeks[i].count > 0) active.add(i);
        if (active.size() < 4 || weeks[23].count == 0) return null;
        return new WeekReplay(weeks, active);
    }

    private WeekReplay(Week[] weeks, List<Integer> active) {
        count = active.size();
        target = (count * 4 + 4) / 5;
        paths = new BigInteger[count][];
        BigInteger[] required = new BigInteger[count], delayed = new BigInteger[count];
        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Week week = weeks[active.get(i)];
            paths[i] = week.drawdown(0);
            required[i] = max(paths[i]);
            delayed[i] = max(week.drawdown(3));
            if (i > 0 && active.get(i) == active.get(i-1) + 1) candidates.add(i);
        }
        // Match on the preceding week only, never on the outcome being retrieved.
        if (candidates.size() >= 10) {
            candidates.sort(Comparator.comparingDouble(i -> weeks[23].distance(weeks[active.get(i)-1])));
            BigInteger[] nearest = new BigInteger[5];
            for (int i = 0; i < nearest.length; i++) nearest[i] = required[candidates.get(i)];
            Arrays.sort(nearest);
            matchedReserve = nearest[3];
        } else matchedReserve = null;
        Arrays.sort(required);
        Arrays.sort(delayed);
        reserve = required[target-1];
        delayedReserve = delayed[target-1];
    }

    private static BigInteger max(BigInteger[] path) {
        BigInteger result = BigInteger.ZERO;
        for (BigInteger value : path) result = result.max(value);
        return result;
    }

    /** How many weeks stay nonnegative throughout, including days before the proposed purchase? */
    int covered(BigInteger opening, BigInteger price, int buyDay) {
        BigInteger after = opening.subtract(price);
        int covered = 0;
        outer: for (BigInteger[] path : paths) {
            for (int d = 0; d < 7; d++) {
                if (path[d].compareTo(d < buyDay ? opening : after) > 0) continue outer;
            }
            covered++;
        }
        return covered;
    }
}
