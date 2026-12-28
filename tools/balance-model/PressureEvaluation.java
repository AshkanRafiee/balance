package com.ashkanrafiee.balance;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Random;

/** Synthetic data only. Train and gate on 150 events; score on 50 later unseen events. */
public final class PressureEvaluation {
    public static void main(String[] args) {
        LocalDate today = LocalDate.of(2026, 6, 1);
        long midnight = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
        for (String pattern : new String[]{"stable", "independent", "reversal", "future change"}) {
            Random random = new Random(98034 + pattern.hashCode());
            int shown = 0, hits = 0, misses = 0, correctLow = 0, falseHigh = 0;
            for (int run = 0; run < 1000; run++) {
                var rows = new ArrayList<BalancePressure.Transaction>();
                BalancePressure.Warning rule = null;
                for (int i = 0; i < 200; i++) {
                    boolean independent = pattern.equals("independent") || pattern.equals("reversal") && i >= 100
                        || pattern.equals("future change") && i >= 150;
                    long debit = Math.round(100000 * Math.exp(random.nextGaussian()));
                    long balance = independent ? Math.round(debit * Math.exp(.9 + random.nextGaussian()))
                        : Math.round(300000 * Math.exp(.6 * random.nextGaussian()));
                    if (i < 150) {
                        rows.add(new BalancePressure.Transaction(midnight - (150-i)*43200000L, -debit, balance));
                        continue;
                    }
                    if (i == 150) {
                        rule = BalancePressure.fit(rows, today, ZoneOffset.UTC).warning;
                        if (rule == null) break;
                        shown++;
                    }
                    if (debit >= rule.threshold.longValueExact()) {
                        if (debit > balance) hits++; else falseHigh++;
                    } else if (debit > balance) misses++; else correctLow++;
                }
            }
            System.out.printf(java.util.Locale.ROOT, "%s shown %d/1000; held-out high-impact rate %.1f%% above vs %.1f%% below%n",
                pattern, shown, 100. * hits / (hits + falseHigh), 100. * misses / (misses + correctLow));
            if (pattern.equals("stable") && (shown < 750 || hits <= falseHigh / 2)) throw new AssertionError();
            if (pattern.equals("independent") && shown > 65) throw new AssertionError();
        }
    }
}
