package com.ashkanrafiee.balance;

import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Observed spacing only. Equal amounts cannot identify a merchant or prove a future payment. */
final class RepeatedFlow {
    final BigInteger amount;
    final int count, minGap, maxGap;
    final LocalDate latest;

    private RepeatedFlow(long amount, List<Integer> ages, LocalDate today, int min, int max) {
        this.amount = BigInteger.valueOf(amount);
        count = ages.size();
        minGap = min;
        maxGap = max;
        latest = today.minusDays(ages.get(0));
    }

    static final class Scan {
        private final Map<String, Map<Long, List<Integer>>> accounts = new HashMap<>();

        void add(Transaction t, int age) {
            if (t.account == null || t.account.isEmpty() || t.amount == 0) return;
            accounts.computeIfAbsent(t.bank + '\0' + t.account, key -> new HashMap<>())
                .computeIfAbsent(t.amount, key -> new ArrayList<>()).add(age);
        }

        List<RepeatedFlow> finish(LocalDate today) {
            List<RepeatedFlow> result = new ArrayList<>();
            for (Map<Long, List<Integer>> amounts : accounts.values()) {
                for (Map.Entry<Long, List<Integer>> entry : amounts.entrySet()) {
                    List<Integer> ages = entry.getValue();
                    if (ages.size() < 3) continue;
                    Collections.sort(ages);
                    int min = Integer.MAX_VALUE, max = 0;
                    for (int i = 1; i < ages.size(); i++) {
                        int gap = ages.get(i) - ages.get(i - 1);
                        min = Math.min(min, gap);
                        max = Math.max(max, gap);
                    }
                    boolean regular = ages.size() >= 4 && ((min >= 6 && max <= 8) || (min >= 13 && max <= 15));
                    if ((regular || (min >= 28 && max <= 31)) && ages.get(0) <= max) {
                        result.add(new RepeatedFlow(entry.getKey(), ages, today, min, max));
                    }
                }
            }
            result.sort(java.util.Comparator.comparing((RepeatedFlow f) -> f.latest)
                .thenComparing(f -> f.amount.abs()).thenComparing(f -> f.amount)
                .thenComparingInt(f -> f.count).thenComparingInt(f -> f.minGap)
                .thenComparingInt(f -> f.maxGap).reversed());
            return result;
        }
    }
}
