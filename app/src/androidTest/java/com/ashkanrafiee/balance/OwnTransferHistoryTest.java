package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

@RunWith(AndroidJUnit4.class)
public class OwnTransferHistoryTest {
    private static final long PRINCIPAL = 10_000_000L;
    private static final long FEE = 9_000L;
    private static final ZoneId TEHRAN = ZoneId.of("Asia/Tehran");
    private static final String KEY = BalanceData.KEY_DETECT_INTERNAL_TRANSFERS;
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final SharedPreferences prefs = context.getSharedPreferences(
        BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
    private Boolean original;
    private LocalDate day;

    @Before public void setUp() {
        original = prefs.contains(KEY) ? BalanceData.getDetectInternalTransfers(context) : null;
        prefs.edit().remove(KEY).apply();
        BalanceData.reset(context, true);
        day = LocalDate.now().minusDays(2);
    }

    @After public void tearDown() {
        if (original == null) prefs.edit().remove(KEY).apply();
        else BalanceData.setDetectInternalTransfers(context, original);
        BalanceData.reset(context, true);
    }

    private long midnight() {
        return day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private void seed(long sent, Transaction... earlier) {
        ArrayList<Transaction> rows = new ArrayList<>(Arrays.asList(earlier));
        rows.add(new Transaction("Mellat", "111", sent, -PRINCIPAL - FEE, 9_991_000L, "sent", null));
        rows.add(new Transaction("Saman", "222", sent + 20_000L, PRINCIPAL, 15_000_000L, "received", null));
        assertTrue(BalanceData.writeTransactions(context, rows));
    }

    private static HistoryReader.Request request(String bank, HistoryActivity.Filter filter) {
        return new HistoryReader.Request(false, 1, bank == null ? Arrays.asList("Mellat", "Saman")
            : Collections.singleton(bank), null, filter, "", null, null, 0, 0);
    }

    private void assertHistory(HistoryReader.Request request, int rows, long deposits, long withdrawals)
            throws Exception {
        try (HistoryReader.Result summary = HistoryReader.summaryWithResiduals(context, request);
             HistoryReader.Result reference = HistoryReader.reference(context, request)) {
            for (HistoryReader.Result result : Arrays.asList(summary, reference)) {
                assertEquals(rows, result.movementCount);
                assertEquals(BigInteger.valueOf(deposits), result.totalDeposits);
                assertEquals(BigInteger.valueOf(withdrawals), result.totalWithdrawals);
                assertEquals(BigInteger.valueOf(deposits + withdrawals), result.total);
            }
        }
    }

    private void assertTotals(long deposits, long withdrawals) throws Exception {
        assertHistory(request(null, HistoryActivity.Filter.ALL), 2, deposits, -withdrawals);
        for (Insights period : Insights.load(context).periods) {
            assertEquals(BigInteger.valueOf(deposits), period.deposits);
            assertEquals(BigInteger.valueOf(withdrawals), period.withdrawals);
        }
    }

    @Test public void detectionDefaultsOnAndTogglesWithoutRewritingHistory() throws Exception {
        seed(midnight());
        assertTrue(BalanceData.getDetectInternalTransfers(context));
        assertFalse(prefs.contains(KEY));
        assertTotals(0, FEE);
        BalanceData.setDetectInternalTransfers(context, false);
        assertFalse(BalanceData.getDetectInternalTransfers(context));
        assertTotals(PRINCIPAL, PRINCIPAL + FEE);
        BalanceData.setDetectInternalTransfers(context, true);
        assertTotals(0, FEE);
    }

    @Test public void delayedReviewSurvivesPagingChangesBothReportsAndCanBeUndone() throws Exception {
        long amount = 12_345_678L;
        Transaction debit = new Transaction("Mellat", "111", midnight(), -amount, "sent");
        Transaction credit = new Transaction("Saman", "222", midnight() + 8 * 3600_000L, amount, "received");
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(credit, debit)));
        String key = CalDate.of(day.getYear(), day.getMonthValue(), day.getDayOfMonth()).key();
        HistoryReader.Request req = request(null, HistoryActivity.Filter.ALL)
            .withRequestedDays(Collections.singleton(key), 1);
        assertTotals(amount, amount);
        try (HistoryReader.Result result = HistoryReader.summaryWithResiduals(context, req)) {
            HistoryReader.DayRows first = result.requestedDayRows.get(key);
            Transaction received = first.transactions.get(0);
            Transaction sent = HistoryReader.readPage(context, result, key, first.lastCursor,
                false, 1).transactions.get(0);
            assertEquals(TransferReview.Status.POSSIBLE, received.transferReview.status());
            assertEquals("received", sent.transferReview.other().sig);
            TransferDecisions.set(context, received, sent, TransferReview.Status.CONFIRMED);
        }
        assertTotals(0, 0);
        TransferDecisions.set(context, debit, credit, TransferReview.Status.REJECTED);
        assertTotals(amount, amount);
        TransferDecisions.set(context, debit, credit, null);
        assertTotals(amount, amount);
        try (HistoryReader.Result result = HistoryReader.summaryWithResiduals(context, req)) {
            assertEquals(TransferReview.Status.POSSIBLE,
                result.requestedDayRows.get(key).transactions.get(0).transferReview.status());
        }
    }

    private ArrayList<Transaction> projectedRows() throws Exception {
        ArrayList<Transaction> rows = new ArrayList<>();
        try (MetadataStore.LookupSession metadata = MetadataStore.LookupSession.open(context)) {
            OwnTransfers.read(context, 1, metadata, null, rows::add);
        }
        return rows;
    }

    @Test public void rejectingAutomaticPairRestoresRawTotalsAndResetRestoresFee() throws Exception {
        seed(midnight());
        ArrayList<Transaction> rows = projectedRows();
        assertEquals(TransferReview.Status.AUTOMATIC, rows.get(0).transferReview.status());
        TransferDecisions.set(context, rows.get(0), rows.get(1), TransferReview.Status.REJECTED);
        assertTotals(PRINCIPAL, PRINCIPAL + FEE);
        TransferDecisions.set(context, rows.get(0), rows.get(1), null);
        assertTotals(0, FEE);
    }

    @Test public void missingConfirmedPartnerAllowsRejectingAndUndoingNewAutomaticPair() throws Exception {
        Transaction sent = new Transaction("Mellat", "111", midnight(), -PRINCIPAL - FEE, "sent");
        Transaction old = new Transaction("Blu", "333", midnight() + 3600_000L, PRINCIPAL, "old");
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(sent, old)));
        TransferDecisions.set(context, sent, old, TransferReview.Status.CONFIRMED);
        seed(midnight());
        ArrayList<Transaction> rows = projectedRows();
        assertEquals(TransferReview.Status.AUTOMATIC, rows.get(0).transferReview.status());
        TransferDecisions.set(context, rows.get(0), rows.get(1), TransferReview.Status.REJECTED);
        rows = projectedRows();
        assertEquals(2, rows.size());
        for (int i = 0; i < 2; i++) {
            Transaction row = rows.get(i);
            assertEquals(TransferReview.Status.REJECTED, row.transferReview.status());
            assertEquals(rows.get(1 - i).sig, row.transferReview.other().sig);
            assertEquals(row.amount, row.countedAmount);
        }
        assertTotals(PRINCIPAL, PRINCIPAL + FEE);
        TransferDecisions.set(context, rows.get(0), rows.get(1), null);
        assertTotals(0, FEE);
    }

    @Test public void repeatedPrincipalSuppressesSlowSuggestionAndMissingPartnerDoesNotBlockFastPair()
            throws Exception {
        long amount = 12_345_678L;
        Transaction old = new Transaction("Saman", "222", midnight() - 10 * 86400_000L, amount, "old");
        Transaction sent = new Transaction("Mellat", "111", midnight(), -amount - 1234, "sent");
        Transaction late = new Transaction("Saman", "222", midnight() + 8 * 3600_000L, amount, "late");
        Transaction fast = new Transaction("Blu", "333", midnight() + 60_000, amount, "fast");
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(old, sent, late)));
        assertTrue(projectedRows().stream().allMatch(t -> t.transferReview == null));
        TransferDecisions.set(context, sent, late, TransferReview.Status.CONFIRMED);
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(sent, fast)));
        assertHistory(request("Mellat", HistoryActivity.Filter.ALL), 1, 0, -1234);
    }

    @Test public void matchingPrecedesBankAndDateFilters() throws Exception {
        seed(midnight() - 10_000L);
        BalanceData.setDetectInternalTransfers(context, true);
        assertHistory(request("Mellat", HistoryActivity.Filter.ALL), 1, 0, -FEE);
        CalDate received = CalDate.of(day.getYear(), day.getMonthValue(), day.getDayOfMonth());
        assertHistory(request(null, new HistoryActivity.Filter(HistoryActivity.DIR_ALL,
            HistoryActivity.RANGE_CUSTOM, received, received)), 1, 0, 0);
    }

    @Test public void encryptedPagesPreserveRawAndCountedAmounts() throws Exception {
        seed(midnight());
        BalanceData.setDetectInternalTransfers(context, true);
        String key = CalDate.of(day.getYear(), day.getMonthValue(), day.getDayOfMonth()).key();
        HistoryReader.Request request = request(null, HistoryActivity.Filter.ALL)
            .withRequestedDays(Collections.singleton(key), 1);
        try (HistoryReader.Result result = HistoryReader.summaryWithResiduals(context, request)) {
            HistoryReader.DayRows first = result.requestedDayRows.get(key);
            Transaction received = first.transactions.get(0);
            assertEquals(PRINCIPAL, received.amount);
            assertEquals(0, received.countedAmount);
            Transaction sent = HistoryReader.readPage(context, result, key, first.lastCursor,
                false, 1).transactions.get(0);
            assertEquals(-PRINCIPAL - FEE, sent.amount);
            assertEquals(-FEE, sent.countedAmount);
        }
    }

    @Test public void residualUsesRawDebitEvenWhenOnlyFeeCounts() throws Exception {
        long sent = midnight();
        seed(sent, new Transaction("Mellat", "111", sent - 60_000L, 500L, 20_000_100L, "prior", null));
        HistoryReader.Request request = request("Mellat", HistoryActivity.Filter.ALL);
        for (boolean enabled : new boolean[]{false, true}) {
            BalanceData.setDetectInternalTransfers(context, enabled);
            try (HistoryReader.Result summary = HistoryReader.summaryWithResiduals(context, request);
                 HistoryReader.Result reference = HistoryReader.reference(context, request)) {
                assertEquals(1, summary.residualCount);
                assertEquals(-100L, reference.visibleResiduals().get(0).amount);
                assertEquals(BigInteger.valueOf(500 - 100 - FEE - (enabled ? 0 : PRINCIPAL)), summary.total);
                assertEquals(reference.total, summary.total);
            }
        }
    }

    @Test public void generatedLabelsAndFeeAreSearchableAndInvalidateWarmResults() throws Exception {
        seed(midnight());
        BalanceData.setDetectInternalTransfers(context, false);
        HistoryReader.RevisionStamp before = HistoryReader.RevisionStamp.current(context, false);
        BalanceData.setDetectInternalTransfers(context, true);
        assertFalse(before.sameData(HistoryReader.RevisionStamp.current(context, false)));
        String label = LocaleHelper.forSearch(context).getString(R.string.likely_own_transfer);
        assertHistory(new HistoryReader.Request(false, 1, (String) null, null,
            HistoryActivity.Filter.ALL, label, null, null, 0, 0), 2, 0, -FEE);
        assertHistory(new HistoryReader.Request(false, 1, (String) null, null,
            HistoryActivity.Filter.ALL, label + " 9000", null, null, 0, 0), 1, 0, -FEE);
    }

    private void assertReports(LocalDate today, long deposits, long withdrawals) throws Exception {
        assertHistory(request(null, HistoryActivity.Filter.ALL), 2, deposits, -withdrawals);
        try (MetadataStore.LookupSession metadata = MetadataStore.LookupSession.open(context)) {
            ArrayList<Transaction> rows = Insights.recent(today, TEHRAN,
                visitor -> OwnTransfers.read(context, 1, metadata, null, visitor));
            for (Insights period : Insights.summarize(today, TEHRAN, rows)) {
                assertEquals(deposits == 0 ? 1 : 2, period.count);
                assertEquals(BigInteger.valueOf(deposits), period.deposits);
                assertEquals(BigInteger.valueOf(withdrawals), period.withdrawals);
            }
        }
    }

    private void assertCutover(LocalDate start, String channel, long principal, long fee,
            boolean acceptedFromStart) throws Exception {
        long boundary = start.atStartOfDay(TEHRAN).toInstant().toEpochMilli();
        // Credit always follows midnight; only the debit crosses the tariff boundary.
        Transaction credit = new Transaction("Saman", "222", boundary + 20_000, principal, null);
        for (long sent : new long[]{boundary - 1, boundary}) {
            Transaction debit = new Transaction("Mellat", "111", sent, -principal - fee, null);
            assertTrue(BalanceData.writeTransactions(context, Arrays.asList(debit, credit)));
            BalanceData.writeChannels(context, Collections.singletonMap(BalanceData.noteKey(debit), channel));
            boolean matched = sent == boundary ? acceptedFromStart : !acceptedFromStart;
            long countedPrincipal = matched ? 0 : principal;
            assertReports(start.plusDays(1), countedPrincipal, countedPrincipal + fee);
        }
    }

    @Test public void marchReplacesLegacyFeeAllowanceWithCardTariff() throws Exception {
        assertCutover(LocalDate.of(2026, 3, 21), "کارت به کارت", PRINCIPAL, 11_000, false);
    }

    @Test public void augustRaisesCardTariff() throws Exception {
        assertCutover(LocalDate.of(2026, 8, 15), "کارت به کارت", PRINCIPAL, 11_000, true);
    }

    @Test public void novemberRaisesPolLimit() throws Exception {
        assertCutover(LocalDate.of(2026, 11, 9), "سامانه پل (پرداخت لحظه ای)",
            2_000_000_000L, 400_000, true);
    }

    @Test public void explicitRouteRestrictsBundledFeeInHistoryAndInsights() throws Exception {
        LocalDate today = LocalDate.of(2026, 11, 11);
        long date = today.minusDays(1).atStartOfDay(TEHRAN).toInstant().toEpochMilli();
        Transaction debit = new Transaction("Mellat", "111", date, -2_000_400_000L, null);
        Transaction credit = new Transaction("Saman", "222", date + 1, 2_000_000_000L, null);
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(debit, credit)));
        BalanceData.setDetectInternalTransfers(context, true);
        String key = BalanceData.noteKey(debit);
        BalanceData.writeChannels(context, Collections.singletonMap(key, "پایا"));
        assertReports(today, credit.amount, -debit.amount);
        BalanceData.writeChannels(context, Collections.singletonMap(key, "سامانه پل (پرداخت لحظه ای)"));
        assertReports(today, 0, 400_000);
        BalanceData.writeReasons(context, Collections.singletonMap(BalanceData.noteKey(credit), "خرید"));
        assertReports(today, credit.amount, -debit.amount);
    }

    @Test public void purchaseAndPosEvidenceVetoMatching() throws Exception {
        seed(midnight());
        BalanceData.setDetectInternalTransfers(context, true);
        String key = BalanceData.noteKey(new Transaction("Mellat", "111", midnight(),
            -PRINCIPAL - FEE, 9_991_000L, "sent", null));
        BalanceData.writeReasons(context, Collections.singletonMap(key, "خرید"));
        assertTotals(PRINCIPAL, PRINCIPAL + FEE);
        BalanceData.writeReasons(context, Collections.singletonMap(key, "انتقال"));
        assertTotals(0, FEE);
        BalanceData.writeChannels(context, Collections.singletonMap(key, "پایانه فروش"));
        assertTotals(PRINCIPAL, PRINCIPAL + FEE);
    }

    @Test public void coverageSurvivesWithoutCountingPrincipalOrFlaggingFees() throws Exception {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        long start = today.minusDays(60).atStartOfDay(zone).toInstant().toEpochMilli();
        ArrayList<Transaction> rows = Insights.recent(today, zone, visitor -> {
            visitor.accept(new Transaction(new Transaction("Melli", start, PRINCIPAL), 0));
            visitor.accept(new Transaction(new Transaction("Melli", "111", midnight(),
                -PRINCIPAL - FEE, 100_000L, "sent", null), -FEE));
            visitor.accept(new Transaction("Melli", "111", midnight() + 60_000L,
                -FEE, 100_000L - FEE, "other", null));
        });
        Insights period = Insights.summarize(today, zone, rows)[0];
        assertTrue(period.priorCovered);
        assertEquals(2, period.count);
        assertEquals(BigInteger.valueOf(2 * FEE), period.withdrawals);
        assertTrue(DebitReview.detect(rows, today, zone) == null);
    }

    @Test public void encryptedSortKeepsTimeTiesAndMatchesOutOfOrderRows() throws Exception {
        ArrayList<Transaction> rows = new ArrayList<>();
        OwnTransfers scan = new OwnTransfers(null, rows::add);
        try (HistoryResidualReader.Staging stage = HistoryResidualReader.Staging.open(context)) {
            stage.add(new Transaction("Mellat", midnight() + 1000, -PRINCIPAL));
            stage.add(new Transaction("Saman", midnight(), PRINCIPAL));
            stage.add(new Transaction("Blu", midnight(), -FEE));
            stage.chronological(scan::add, null);
            scan.flush();
        }
        assertEquals(3, rows.size());
        assertEquals("Saman", rows.get(0).bank);
        assertEquals(0, rows.get(0).countedAmount);
        assertEquals(-FEE, rows.get(1).countedAmount);
        assertEquals(0, rows.get(2).countedAmount);
    }
}
