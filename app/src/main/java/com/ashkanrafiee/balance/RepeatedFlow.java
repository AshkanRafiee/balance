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
    final LocalDate latest, nextStart, nextEnd;

    private RepeatedFlow(long amount, List<Integer> ages, LocalDate today, int min, int max) {
        this.amount = BigInteger.valueOf(amount);
        count = ages.size();
        minGap = min;
        maxGap = max;
        latest = today.minusDays(ages.get(0));
        LocalDate earliest = latest.plusDays(min);
        nextStart = earliest.isBefore(today) ? today : earliest;
        nextEnd = latest.plusDays(max);
    }

    static final class Scan {
        private final Map<Long, List<Integer>> amounts = new HashMap<>();

        void add(Transaction t, int age) {
            if (t.amount != 0) amounts.computeIfAbsent(t.amount, key -> new ArrayList<>()).add(age);
        }

        List<RepeatedFlow> finish(LocalDate today) {
            List<RepeatedFlow> result = new ArrayList<>();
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
            result.sort(java.util.Comparator.comparing((RepeatedFlow f) -> f.nextStart)
                .thenComparing(f -> f.amount));
            return result;
        }
    }
}
