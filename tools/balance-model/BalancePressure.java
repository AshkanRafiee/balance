package com.ashkanrafiee.balance;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Each after-balance belongs only to its own withdrawal. Never link balances across messages. */
final class BalancePressure {
    record Transaction(long date, long amount, Long balance) {}

    private static final class Sample {
        final long date;
        final BigInteger debit, remaining;

        Sample(Transaction t) {
            date = t.date;
            debit = BigInteger.valueOf(t.amount).negate();
            remaining = BigInteger.valueOf(t.balance);
        }

        boolean strained() { return remaining.compareTo(debit) < 0; }
    }

    final int withdrawals, observed, strained, nearEmpty, belowTypical;
    final BigInteger typical, singleBuffer, strainedVolume, volume;
    final LocalDate lastNearEmpty;
    final LocalDate exampleDate;
    final BigInteger exampleDebit, exampleLeft;
    final Warning warning;
    private final BigInteger[] sizes;

    static BalancePressure fit(List<Transaction> rows, LocalDate today, ZoneId zone) {
        long start = today.minusWeeks(24).atStartOfDay(zone).toInstant().toEpochMilli();
        long end = today.atStartOfDay(zone).toInstant().toEpochMilli();
        List<Sample> samples = new ArrayList<>();
        List<BigInteger> amounts = new ArrayList<>();
        for (Transaction t : rows) {
            if (t.date < start || t.date >= end || t.amount >= 0) continue;
            amounts.add(BigInteger.valueOf(t.amount).negate());
            if (t.balance != null && t.balance >= 0) samples.add(new Sample(t));
        }
        if (amounts.size() < 12) return null;
        amounts.sort(null);
        samples.sort(Comparator.comparingLong(s -> s.date));
        return new BalancePressure(amounts, samples, zone);
    }

    private BalancePressure(List<BigInteger> amounts, List<Sample> samples, ZoneId zone) {
        sizes = amounts.toArray(new BigInteger[0]);
        withdrawals = sizes.length;
        observed = samples.size();
        typical = sizes[(withdrawals - 1) / 2];
        singleBuffer = sizes[withdrawals - withdrawals / 10 - 1];
        int half = 0, tenth = 0, low = 0;
        BigInteger total = BigInteger.ZERO, heavy = BigInteger.ZERO;
        LocalDate latest = null;
        for (Sample s : samples) {
            total = total.add(s.debit);
            if (s.strained()) {
                half++;
                heavy = heavy.add(s.debit);
            }
            if (s.remaining.multiply(BigInteger.valueOf(9)).compareTo(s.debit) < 0) {
                tenth++;
                latest = Instant.ofEpochMilli(s.date).atZone(zone).toLocalDate();
            }
            if (s.remaining.compareTo(typical) < 0) low++;
        }
        volume = total;
        strainedVolume = heavy;
        strained = half;
        nearEmpty = tenth;
        belowTypical = low;
        lastNearEmpty = latest;
        warning = Warning.train(samples);
        Sample example = null;
        for (Sample sample : samples) {
            if (sample.strained() && (warning == null || sample.debit.compareTo(warning.threshold) >= 0)) {
                example = sample;
            }
        }
        exampleDate = example == null ? null : Instant.ofEpochMilli(example.date).atZone(zone).toLocalDate();
        exampleDebit = example == null ? null : example.debit;
        exampleLeft = example == null ? null : example.remaining;
    }

    /** Number of historical individual withdrawals that fit in a hypothetical remainder. */
    int covered(BigInteger remainder) {
        int low = 0, high = withdrawals;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (sizes[mid].compareTo(remainder) <= 0) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    /** One-split classifier for high-impact debits. Keep the final third out of threshold selection. */
    static final class Warning {
        final BigInteger threshold;
        final int large, largeHits, small, smallHits;

        private Warning(BigInteger threshold, int large, int largeHits, int small, int smallHits) {
            this.threshold = threshold;
            this.large = large;
            this.largeHits = largeHits;
            this.small = small;
            this.smallHits = smallHits;
        }

        static Warning train(List<Sample> ordered) {
            if (ordered.size() < 60) return null;
            int split = ordered.size() * 2 / 3;
            while (split > 0 && ordered.get(split-1).date == ordered.get(split).date) split--;
            if (split < 40) return null;
            Sample[] training = ordered.subList(0, split).toArray(new Sample[0]);
            Arrays.sort(training, Comparator.comparing(s -> s.debit));
            int positives = 0;
            for (Sample s : training) if (s.strained()) positives++;
            int negatives = split - positives;
            if (positives < 5 || negatives < 5) return null;
            long best = 0;
            BigInteger threshold = null;
            // Maximize sensitivity minus false-positive rate; never split equal amounts.
            for (int i = 1, missed = 0; i <= split - 8; i++) {
                if (training[i-1].strained()) missed++;
                if (i < 8 || training[i-1].debit.equals(training[i].debit)) continue;
                long score = (long) (i - missed) * positives - (long) missed * negatives;
                if (score > best) {
                    best = score;
                    threshold = training[i].debit;
                }
            }
            if (threshold == null) return null;
            int large = 0, high = 0, small = 0, low = 0;
            for (Sample s : ordered.subList(split, ordered.size())) {
                if (s.debit.compareTo(threshold) >= 0) {
                    large++;
                    if (s.strained()) high++;
                } else {
                    small++;
                    if (s.strained()) low++;
                }
            }
            // Require both groups, several recent hits and a meaningful held-out difference.
            if (large < 5 || small < 10 || high < 3 || (double) high / large - (double) low / small < .20
                    || upperTail(large, small, high, low) > .05)
                return null;
            return new Warning(threshold, large, high, small, low);
        }

        // One-sided Fisher exact test on the untouched later group. A screening rule,
        // not a guarantee: withdrawals can cluster in time. Normalize relative to the mode.
        static double upperTail(int large, int small, int high, int low) {
            int hits = high + low;
            int mode = (int) (((long) large + 1) * (hits + 1L) / (large + small + 2L));
            double all = 1, tail = mode >= high ? 1 : 0, weight = 1;
            for (int i = mode; i < Math.min(large, hits); i++) {
                weight *= (double) (large-i) * (hits-i) / ((i+1.) * (small-hits+i+1.));
                all += weight;
                if (i+1 >= high) tail += weight;
            }
            weight = 1;
            for (int i = mode; i > Math.max(0, hits-small); i--) {
                weight *= (double) i * (small-hits+i) / ((large-i+1.) * (hits-i+1.));
                all += weight;
                if (i-1 >= high) tail += weight;
            }
            return tail / all;
        }
    }
}
