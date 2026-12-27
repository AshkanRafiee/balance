package com.ashkanrafiee.balance;

import android.content.Context;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.PriorityQueue;

/** Sixteen complete rolling weeks, oldest first. Summary covers the last four. */
final class Insights {
    final LocalDate today;
    final BigInteger[] in = zeros(16), out = zeros(16);
    final BigInteger deposits, withdrawals, topThree, peakAmount;
    final int peakDay, count, withdrawalCount;
    final BigInteger forecast, error;

    static Insights load(Context context) throws Exception {
        ZoneId zone = ZoneId.systemDefault();
        // forEach locks the snapshot internally. Run prediction after releasing it.
        return new Insights(LocalDate.now(zone), zone,
            visitor -> TransactionStore.forEach(context, 256, visitor));
    }

    Insights(LocalDate today, ZoneId zone, TransactionStore.StreamSource source) throws Exception {
        this.today = today;
        LocalDate start = today.minusWeeks(in.length);
        long first = start.atStartOfDay(zone).toInstant().toEpochMilli();
        long end = today.atStartOfDay(zone).toInstant().toEpochMilli();
        BigInteger[] weekdays = zeros(7);
        PriorityQueue<BigInteger> largest = new PriorityQueue<>();
        class Scan implements TransactionStore.Visitor {
            boolean older;
            int total, debits;

            @Override public void accept(Transaction t) {
                if (CashStore.isCash(t) || t.date >= end) return;
                if (t.date < first) {
                    older = true;
                    return;
                }
                LocalDate date = Instant.ofEpochMilli(t.date).atZone(zone).toLocalDate();
                int week = (int) (date.toEpochDay() - start.toEpochDay()) / 7;
                BigInteger amount = BigInteger.valueOf(t.amount).abs();
                BigInteger[] series = t.amount < 0 ? out : in;
                series[week] = series[week].add(amount);
                if (week < 12) return;
                total++;
                if (t.amount >= 0) return;
                debits++;
                int day = date.getDayOfWeek().getValue() - 1;
                weekdays[day] = weekdays[day].add(amount);
                largest.add(amount);
                if (largest.size() > 3) largest.remove();
            }
        }
        Scan scan = new Scan();
        source.forEach(scan);
        count = scan.total;
        withdrawalCount = scan.debits;
        deposits = sumRecent(in);
        withdrawals = sumRecent(out);
        BigInteger sum = BigInteger.ZERO;
        for (BigInteger amount : largest) sum = sum.add(amount);
        topThree = sum;
        int peak = 0;
        for (int i = 1; i < weekdays.length; i++) {
            if (weekdays[i].compareTo(weekdays[peak]) > 0) peak = i;
        }
        peakDay = peak + 1;
        peakAmount = weekdays[peak];
        BigInteger[] prediction = scan.older ? WeeklyModel.predict(out) : null;
        forecast = prediction == null ? null : prediction[0];
        error = prediction == null ? null : prediction[1];
    }

    private static BigInteger[] zeros(int size) {
        BigInteger[] values = new BigInteger[size];
        Arrays.fill(values, BigInteger.ZERO);
        return values;
    }

    private static BigInteger sumRecent(BigInteger[] weeks) {
        BigInteger sum = BigInteger.ZERO;
        for (int i = 12; i < weeks.length; i++) sum = sum.add(weeks[i]);
        return sum;
    }
}
