package com.ashkanrafiee.balance;

import android.content.Context;

import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Set;

/** Selected weeks, oldest first, plus two equal comparison periods. */
final class Insights {
    final LocalDate today;
    final int days;
    final boolean priorCovered, currentCovered;
    final BigInteger[] in, out;
    final BigInteger[] weekdays = zeros(7);
    final BigInteger deposits, withdrawals, topThree, peakAmount, patternTotal;
    final int peakDay, count, withdrawalCount;
    final int activeDays, previousWithdrawalCount, smallCount;
    final BigInteger previousWithdrawals, previousDeposits, previousMedian;
    final BigInteger medianWithdrawal, busiestDayAmount, largestWithdrawal, smallTotal;
    final LocalDate busiestDay;
    final java.util.List<RepeatedFlow> repeats;

    static final class Report {
        final Insights[] periods;
        final MonthComparison months;
        final WeekReplay replay;
        final HabitShift shift;
        final DebitReview review;
        final DepositEffect effect;
        final DueStress dues;
        final boolean duesFailed;

        Report(Context context, LocalDate today, ZoneId zone, ArrayList<Transaction> recent) throws Exception {
            review = DebitReview.detect(recent, today, zone);
            // Only the repeat check uses the unfinished day.
            long midnight = today.atStartOfDay(zone).toInstant().toEpochMilli();
            recent.removeIf(t -> t.date >= midnight);
            periods = summarize(today, zone, recent);
            months = MonthComparison.build(recent, today, zone, RegionHelper.isIran(context));
            replay = WeekReplay.build(recent, today, zone);
            shift = HabitShift.detect(recent, today, zone);
            effect = DepositEffect.detect(recent, today, zone);
            DueStress stress = null;
            boolean failed = false;
            try {
                stress = DueStress.load(context, today);
            } catch (Exception unavailable) {
                failed = true;
            }
            dues = stress;
            duesFailed = failed;
        }
    }

    static Report load(Context context) throws Exception {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        ArrayList<Transaction> rows;
        synchronized (BalanceData.class) {
            rows = recent(today, zone, BalanceData.readExcluded(context), visitor -> {
                if (!BalanceData.getDetectInternalTransfers(context)) {
                    TransactionStore.forEach(context, 256, visitor);
                    return;
                }
                try (MetadataStore.LookupSession metadata = MetadataStore.LookupSession.open(context)) {
                    OwnTransfers.read(context, 256, metadata, null, visitor);
                }
            });
        }
        return new Report(context, today, zone, rows);
    }

    static ArrayList<Transaction> recent(LocalDate today, ZoneId zone, TransactionStore.StreamSource source) throws Exception {
        return recent(today, zone, Collections.emptySet(), source);
    }

    /** Decrypt once per visible session. Only aggregates survive the background task. */
    static ArrayList<Transaction> recent(LocalDate today, ZoneId zone, Set<String> excluded,
            TransactionStore.StreamSource source) throws Exception {
        long start = today.minusDays(168).atStartOfDay(zone).toInstant().toEpochMilli();
        long end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
        long now = System.currentTimeMillis();
        boolean skipZamin = excluded.stream().anyMatch(key -> key.startsWith("Zamin|"));
        boolean skipPasargad = excluded.stream().anyMatch(key ->
            key.startsWith("Pasargad|") || key.startsWith("Wepod|"));
        ArrayList<Transaction> recent = new ArrayList<>();
        // Preserve equality within this report without retaining account numbers or SMS digests.
        HashMap<String, String> ids = new HashMap<>();
        source.forEach(t -> {
            if (CashStore.isCash(t) || t.date >= end || t.date > now) return;
            // Unassigned texts may belong to an excluded account in these bank groups.
            if (t.account == null || t.account.isEmpty()) {
                if (skipZamin && "Zamin".equals(t.bank)) return;
                if (skipPasargad && ("Pasargad".equals(t.bank) || "Wepod".equals(t.bank))) return;
            }
            if (!excluded.isEmpty() && BalanceData.isExcluded(excluded, BalanceData.storageKey(t.bank, t.account))) return;
            if (t.date >= start) {
                // Estimated fees have no standalone withdrawal SMS.
                boolean debit = t.countedAmount < 0 && !t.ownTransfer();
                recent.add(new Transaction(debit ? token(ids, t.bank) : "",
                    debit ? token(ids, t.account) : null, t.date, t.countedAmount,
                    t.ownTransfer() ? null : t.balance, null, debit ? token(ids, t.content) : null));
            } else if (recent.isEmpty() || recent.get(0).date >= start) recent.add(0, new Transaction("", t.date, 0));
        });
        return recent;
    }

    private static String token(HashMap<String, String> ids, String value) {
        if (value == null || value.isEmpty()) return null;
        return ids.computeIfAbsent(value, ignored -> Integer.toString(ids.size()));
    }

    static Insights[] summarize(LocalDate today, ZoneId zone, ArrayList<Transaction> recent) throws Exception {
        TransactionStore.StreamSource window = visitor -> {
            for (Transaction t : recent) visitor.accept(t);
        };
        return new Insights[]{new Insights(today, zone, 28, window), new Insights(today, zone, 56, window),
            new Insights(today, zone, 84, window)};
    }

    Insights(LocalDate today, ZoneId zone, TransactionStore.StreamSource source) throws Exception {
        this(today, zone, 28, source);
    }

    Insights(LocalDate today, ZoneId zone, int days, TransactionStore.StreamSource source) throws Exception {
        if (days != 28 && days != 56 && days != 84) throw new IllegalArgumentException("Invalid period: " + days);
        this.today = today;
        this.days = days;
        in = zeros(days / 7);
        out = zeros(days / 7);
        long first = today.minusDays(days * 2).atStartOfDay(zone).toInstant().toEpochMilli();
        long end = today.atStartOfDay(zone).toInstant().toEpochMilli();
        ArrayList<Transaction> debits = new ArrayList<>();
        boolean[] active = new boolean[days];
        Withdrawals current = new Withdrawals(), previous = new Withdrawals();
        RepeatedFlow.Scan recurring = new RepeatedFlow.Scan();
        class Scan implements TransactionStore.Visitor {
            int oldest, total;
            BigInteger credits = BigInteger.ZERO, priorCredits = BigInteger.ZERO;

            @Override public void accept(Transaction t) {
                if (CashStore.isCash(t) || t.date >= end) return;
                if (t.date < first) {
                    oldest = Integer.MAX_VALUE;
                    return;
                }
                LocalDate date = Instant.ofEpochMilli(t.date).atZone(zone).toLocalDate();
                int age = (int) (today.toEpochDay() - date.toEpochDay());
                oldest = Math.max(oldest, age);
                if (t.amount == 0) return;
                BigInteger amount = BigInteger.valueOf(t.amount).abs();
                if (age > days) {
                    if (t.amount < 0) previous.add(t.amount, amount);
                    else priorCredits = priorCredits.add(amount);
                    return;
                }
                int week = (days - age) / 7;
                BigInteger[] series = t.amount < 0 ? out : in;
                series[week] = series[week].add(amount);
                total++;
                recurring.add(t, age);
                if (t.amount >= 0) {
                    credits = credits.add(amount);
                    return;
                }
                current.add(t.amount, amount);
                active[age - 1] = true;
                debits.add(t);
            }
        }
        Scan scan = new Scan();
        source.forEach(scan);
        repeats = recurring.finish(today);
        count = scan.total;
        currentCovered = scan.oldest > days;
        priorCovered = scan.oldest > days * 2;
        withdrawalCount = current.size;
        previousWithdrawalCount = previous.size;
        deposits = scan.credits;
        previousDeposits = scan.priorCredits;
        withdrawals = current.total;
        previousWithdrawals = previous.total;
        medianWithdrawal = current.sortAndMedian();
        previousMedian = previous.sortAndMedian();
        largestWithdrawal = current.size == 0 ? BigInteger.ZERO : current.amount(0);
        BigInteger sum = BigInteger.ZERO;
        for (int i = 0; i < Math.min(3, current.size); i++) sum = sum.add(current.amount(i));
        topThree = sum;
        long threshold = previousMedian.negate().longValue();
        int small = 0;
        sum = BigInteger.ZERO;
        for (int i = current.size - 1; i >= 0 && current.values[i] >= threshold; i--) {
            small++;
            sum = sum.add(current.amount(i));
        }
        smallCount = small;
        smallTotal = sum;
        int activeCount = 0;
        for (boolean day : active) if (day) activeCount++;
        activeDays = activeCount;

        // Exclude extreme debits only from day rankings. The median floor protects
        // ordinary variation when many payments are identical (zero IQR).
        BigInteger limit = largestWithdrawal;
        if (current.size >= 4) {
            BigInteger q3 = current.amount(current.size / 4);
            BigInteger q1 = current.amount(current.size * 3 / 4);
            BigInteger three = BigInteger.valueOf(3);
            limit = q3.add(q3.subtract(q1).multiply(three)).max(medianWithdrawal.multiply(three));
        }
        BigInteger[] daily = zeros(days);
        sum = BigInteger.ZERO;
        for (Transaction t : debits) {
            BigInteger amount = BigInteger.valueOf(t.amount).negate();
            if (amount.compareTo(limit) > 0) continue;
            LocalDate date = Instant.ofEpochMilli(t.date).atZone(zone).toLocalDate();
            int index = (int) (today.toEpochDay() - date.toEpochDay()) - 1;
            daily[index] = daily[index].add(amount);
            int day = date.getDayOfWeek().getValue() - 1;
            weekdays[day] = weekdays[day].add(amount);
            sum = sum.add(amount);
        }
        patternTotal = sum;
        busiestDayAmount = Collections.max(Arrays.asList(daily));
        int busiest = uniqueIndex(daily, busiestDayAmount);
        busiestDay = busiest < 0 ? null : today.minusDays(busiest + 1);
        peakAmount = Collections.max(Arrays.asList(weekdays));
        peakDay = uniqueIndex(weekdays, peakAmount) + 1;
    }

    private static int uniqueIndex(BigInteger[] amounts, BigInteger max) {
        int index = -1;
        for (int i = 0; i < amounts.length; i++) {
            if (!amounts[i].equals(max)) continue;
            if (index >= 0) return -1;
            index = i;
        }
        return index;
    }

    private static BigInteger[] zeros(int size) {
        BigInteger[] values = new BigInteger[size];
        Arrays.fill(values, BigInteger.ZERO);
        return values;
    }

    // Keep signed debits so Long.MIN_VALUE fits. Sorting puts largest magnitudes first.
    private static final class Withdrawals {
        long[] values = new long[32];
        int size;
        BigInteger total = BigInteger.ZERO;

        void add(long debit, BigInteger amount) {
            if (size == values.length) values = Arrays.copyOf(values, size * 2);
            values[size++] = debit;
            total = total.add(amount);
        }

        BigInteger amount(int index) {
            return BigInteger.valueOf(values[index]).negate();
        }

        BigInteger sortAndMedian() {
            Arrays.sort(values, 0, size);
            return size == 0 ? BigInteger.ZERO : amount(size / 2);
        }
    }
}
