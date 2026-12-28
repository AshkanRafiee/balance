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
        final BigInteger[] in = new BigInteger[7], out = new BigInteger[7], peak = new BigInteger[7];
        int count;

        Week() {
            Arrays.fill(in, BigInteger.ZERO);
            Arrays.fill(out, BigInteger.ZERO);
            Arrays.fill(peak, BigInteger.ZERO);
        }

        void record(int day, long amount) {
            BigInteger value = BigInteger.valueOf(amount);
            if (amount > 0) in[day] = in[day].add(value);
            else {
                out[day] = out[day].subtract(value);
                peak[day] = peak[day].max(out[day].subtract(in[day]));
            }
            count++;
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

        BigInteger[] drawdown() {
            BigInteger[] needed = new BigInteger[7];
            BigInteger deficit = BigInteger.ZERO;
            for (int day = 0; day < 7; day++) {
                // Include daybreak, before even the first deposit can fund a purchase.
                needed[day] = deficit.add(peak[day]);
                deficit = deficit.add(out[day]).subtract(in[day]);
            }
            return needed;
        }

        BigInteger delayedReserve() {
            BigInteger deficit = BigInteger.ZERO, needed = BigInteger.ZERO;
            for (int day = 0; day < 7; day++) {
                deficit = deficit.add(out[day]);
                needed = needed.max(deficit);
                if (day >= 3) deficit = deficit.subtract(in[day - 3]);
            }
            return needed;
        }
    }

    final int count, typicalCovered, reserveCovered, delayedCovered, matchedCovered;
    final BigInteger typical, reserve, delayedReserve;
    final BigInteger matchedReserve;
    private final BigInteger[][] paths;
    private final List<BigInteger> withdrawals;

    static WeekReplay build(List<Transaction> recent, LocalDate today, ZoneId zone) {
        Week[] weeks = new Week[24];
        Arrays.setAll(weeks, i -> new Week());
        int oldest = 0;
        // Sort a copy of the shared snapshot. At equal timestamps, count withdrawals first.
        List<Transaction> ordered = new ArrayList<>(recent);
        List<BigInteger> amounts = new ArrayList<>();
        ordered.sort(Comparator.comparingLong((Transaction t) -> t.date).thenComparingLong(t -> t.amount));
        for (Transaction t : ordered) {
            long age = today.toEpochDay() - Instant.ofEpochMilli(t.date).atZone(zone).toLocalDate().toEpochDay();
            if (age <= 0) continue;
            oldest = Math.max(oldest, (int) Math.min(169, age));
            if (age > 168 || t.amount == 0) continue;
            if (t.amount < 0) amounts.add(BigInteger.valueOf(t.amount).negate());
            int index = 168 - (int) age;
            weeks[index / 7].record(index % 7, t.amount);
        }
        int first = weeks.length - (oldest - 1) / 7;
        List<Integer> active = new ArrayList<>();
        for (int i = first; i < weeks.length; i++) if (weeks[i].count > 0) active.add(i);
        if (active.size() < 4 || weeks[23].count == 0) return null;
        return new WeekReplay(weeks, active, amounts);
    }

    int withdrawalCount() { return withdrawals.size(); }

    BigInteger singleBuffer() {
        int n = withdrawals.size();
        return withdrawals.get(n - n / 10 - 1);
    }

    int individuallyCovered(BigInteger funds) {
        int low = 0, high = withdrawals.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (withdrawals.get(mid).compareTo(funds) <= 0) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    private WeekReplay(Week[] weeks, List<Integer> active, List<BigInteger> amounts) {
        amounts.sort(null);
        withdrawals = amounts;
        count = active.size();
        paths = new BigInteger[count][];
        BigInteger[] required = new BigInteger[count], delayed = new BigInteger[count];
        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Week week = weeks[active.get(i)];
            paths[i] = week.drawdown();
            required[i] = max(paths[i]);
            delayed[i] = week.delayedReserve();
            if (i > 0 && active.get(i) == active.get(i-1) + 1) candidates.add(i);
        }
        // Match on the preceding week only, never on the outcome being retrieved.
        if (candidates.size() >= 10) {
            candidates.sort(Comparator.comparingDouble(i -> weeks[23].distance(weeks[active.get(i)-1])));
            BigInteger[] nearest = new BigInteger[5];
            for (int i = 0; i < nearest.length; i++) nearest[i] = required[candidates.get(i)];
            Arrays.sort(nearest);
            matchedReserve = nearest[3];
            matchedCovered = covered(nearest, matchedReserve);
        } else {
            matchedReserve = null;
            matchedCovered = 0;
        }
        Arrays.sort(required);
        Arrays.sort(delayed);
        // Smallest starting amounts covering at least half and at least four fifths.
        int target = count - count / 5;
        typical = required[(count - 1) / 2];
        reserve = required[target - 1];
        delayedReserve = delayed[target - 1];
        typicalCovered = covered(required, typical);
        reserveCovered = covered(required, reserve);
        delayedCovered = covered(delayed, delayedReserve);
    }

    private static int covered(BigInteger[] amounts, BigInteger funds) {
        int covered = 0;
        for (BigInteger amount : amounts) if (amount.compareTo(funds) <= 0) covered++;
        return covered;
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
