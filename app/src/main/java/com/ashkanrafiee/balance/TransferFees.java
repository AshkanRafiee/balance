package com.ashkanrafiee.balance;

import java.time.LocalDate;
import java.time.ZoneId;

/** Bundled fee estimates in rials, selected by debit date in Iran. */
final class TransferFees {
    enum Route { UNKNOWN, PAYA, POL, SATNA, CARD }

    // Earlier tariffs still applied at the start of 1405: https://jibit.ir/blog/banking-service-fees-1405
    private static final long START_1405 = midnight(2026, 3, 21);
    // https://cbi.ir/showitem/35888.aspx (1405/05/24)
    private static final long RATES = midnight(2026, 8, 15);
    // https://way2pay.ir/satna-paya-pol-transfer-limits (1405/08/18)
    private static final long LIMITS = midnight(2026, 11, 9);

    private static long midnight(int year, int month, int day) {
        return LocalDate.of(year, month, day).atStartOfDay(ZoneId.of("Asia/Tehran"))
            .toInstant().toEpochMilli();
    }

    static boolean accepts(long date, long principal, long fee, Route route) {
        return accepts(date, principal, fee, route, false);
    }

    static boolean accepts(long date, long principal, long fee, Route route, boolean mobile) {
        return accepts(date, principal, fee, route, mobile, false);
    }

    static boolean exact(long date, long principal, long fee, Route route, boolean mobile) {
        return fee > 0 && date >= START_1405 && accepts(date, principal, fee, route, mobile, true);
    }

    private static boolean accepts(long date, long principal, long fee, Route route, boolean mobile,
            boolean exact) {
        if (principal <= 0 || (fee != 0 && fee < 1_000)) return false;
        if (date < START_1405) return fee <= 50_000 && fee <= principal / 50;

        // SMS often omits the route. Require at least one plausible single-transfer tariff.
        boolean revised = date >= RATES, raised = date >= LIMITS;
        long surcharge = mobile ? 0 : revised ? 40_000 : 25_000;
        long payaLimit = !raised ? 2_000_000_000L : mobile ? 3_000_000_000L : 5_000_000_000L;
        long polLimit = !raised ? 1_000_000_000L : mobile ? 2_000_000_000L : 3_000_000_000L;
        if ((route == Route.UNKNOWN || route == Route.CARD) && principal <= 150_000_000L
                && fits(principal, fee, (revised ? 11_000 : 9_000)
                    + (principal - 1) / 10_000_000 * (revised ? 3_500 : 3_200), 0, exact))
            return true;
        if ((route == Route.UNKNOWN || route == Route.PAYA) && principal <= payaLimit
                && fits(principal, fee, Math.min(revised ? 120_000 : 75_000,
                    Math.max(revised ? 4_000 : 3_000, principal / 10_000)), surcharge, exact))
            return true;
        if ((route == Route.UNKNOWN || route == Route.POL) && principal <= polLimit
                && fits(principal, fee, Math.max(revised ? 8_000 : 5_000, principal / 5_000),
                    revised ? surcharge : 0, exact)) return true;
        return (route == Route.UNKNOWN || route == Route.SATNA)
            && principal >= (raised ? 2_000_000_000L : 1_000_000_000L)
                && fits(principal, fee, Math.min(revised ? 500_000 : 350_000, principal / 5_000), surcharge, exact);
    }

    private static boolean fits(long principal, long fee, long base, long surcharge, boolean exact) {
        // Allow discounts under the 2% guard. Only exact tariffs can exceed it or add branch fees.
        return fee == base || fee == base + surcharge
            || (!exact && fee < base && fee <= principal / 50);
    }
}
