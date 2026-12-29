package com.ashkanrafiee.balance;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** Calendar months from the bank-only snapshot supplied by Insights.recent. */
final class MonthComparison {
    final Pair toDate, complete;
    final Period throughYesterday;

    static final class Pair {
        final Period current, previous;

        private Pair(Period current, Period previous) {
            this.current = current;
            this.previous = previous;
        }
    }

    static final class Period {
        final LocalDate start, endExclusive;
        final int days, count, withdrawalCount;
        final BigInteger deposits, withdrawals;
        final boolean covered;

        private Period(List<Transaction> recent, ZoneId zone, LocalDate start, LocalDate endExclusive) {
            this.start = start;
            this.endExclusive = endExclusive;
            days = (int) (endExclusive.toEpochDay() - start.toEpochDay());
            long first = start.atStartOfDay(zone).toInstant().toEpochMilli();
            long end = endExclusive.atStartOfDay(zone).toInstant().toEpochMilli();
            boolean earlier = false;
            int total = 0, debits = 0;
            BigInteger in = BigInteger.ZERO, out = BigInteger.ZERO;
            for (Transaction t : recent) {
                if (t.date < first) {
                    earlier = true; // Includes the older-history marker, as in Insights.
                } else if (t.date < end && t.amount != 0) {
                    total++;
                    if (t.amount < 0) {
                        debits++;
                        out = out.subtract(BigInteger.valueOf(t.amount));
                    } else {
                        in = in.add(BigInteger.valueOf(t.amount));
                    }
                }
            }
            covered = earlier;
            count = total;
            withdrawalCount = debits;
            deposits = in;
            withdrawals = out;
        }
    }

    static MonthComparison build(List<Transaction> recent, LocalDate today, ZoneId zone, boolean iran) {
        return new MonthComparison(recent, today, zone, iran);
    }

    private MonthComparison(List<Transaction> recent, LocalDate today, ZoneId zone, boolean iran) {
        LocalDate start = firstDay(today, iran);
        LocalDate last = firstDay(start.minusDays(1), iran);
        LocalDate prior = firstDay(last.minusDays(1), iran);
        complete = new Pair(new Period(recent, zone, last, start), new Period(recent, zone, prior, last));
        throughYesterday = new Period(recent, zone, start, today);
        // A shorter preceding month limits both sides. On day one both ranges are empty.
        int days = Math.min(throughYesterday.days, complete.current.days);
        toDate = new Pair(days == throughYesterday.days ? throughYesterday
                : new Period(recent, zone, start, start.plusDays(days)),
            days == complete.current.days ? complete.current
                : new Period(recent, zone, last, last.plusDays(days)));
    }

    private static LocalDate firstDay(LocalDate date, boolean iran) {
        CalDate local = CalDate.fromGregorian(date.getYear(), date.getMonthValue(), date.getDayOfMonth(), iran);
        return date.minusDays(local.day - 1);
    }
}
