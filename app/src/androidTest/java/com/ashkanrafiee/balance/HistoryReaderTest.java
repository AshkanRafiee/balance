package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded history projection parity and residual compatibility tests. */
@RunWith(AndroidJUnit4.class)
public class HistoryReaderTest {
    private static final String BANK = "Mellat";
    private static final String ACCOUNT = "111";
    private static final long DAY = 86_400_000L;
    private Context context;
    private String originalLanguage;
    private String originalCurrency;
    private Set<String> originalTimelineFiles;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        BalanceData.reset(context, true);
        originalLanguage = LocaleHelper.currentTag(context);
        originalCurrency = CurrencyHelper.currency(context);
        originalTimelineFiles = timelineFiles();
        LocaleHelper.setLanguage(context, "en");
        CurrencyHelper.setCurrency(context, CurrencyHelper.CURRENCY_RIAL);
    }

    @After public void tearDown() {
        try {
            HistoryWarmup.invalidate();
            assertEquals("all reader snapshots must release their spool and wrapped key",
                originalTimelineFiles, timelineFiles());
        } finally {
            try {
                LocaleHelper.setLanguage(context, originalLanguage);
            } finally {
                try {
                    CurrencyHelper.setCurrency(context, originalCurrency);
                } finally {
                    BalanceData.reset(context, true);
                }
            }
        }
    }

    @Test public void summary_matchesHistoryFiltersAndTotals_forPageSizesOneAndTwo() throws Exception {
        long newest = epoch(2026, 9, 15);
        List<Transaction> stored = Arrays.asList(
            new Transaction(BANK, ACCOUNT, newest - 2 * DAY, 30L, null, "a", null),
            new Transaction("Saman", ACCOUNT, newest - DAY, 500L, null, "b", null),
            new Transaction(BANK, ACCOUNT, newest, -10L, null, "c", null),
            new Transaction(BANK, "222", newest, 70L, null, "d", null),
            // Store order is deliberately not chronological.
            new Transaction(BANK, ACCOUNT, newest - 3 * DAY, -4L, null, "e", null));
        assertTrue(BalanceData.writeTransactions(context, stored));

        HistoryActivity.Filter filter = new HistoryActivity.Filter(
            HistoryActivity.DIR_ALL, HistoryActivity.RANGE_CUSTOM,
            CalDate.fromGregorian(2026, 9, 12, false),
            CalDate.fromGregorian(2026, 9, 15, false));
        List<Transaction> scope = HistoryActivity.filterByAccount(
            HistoryActivity.filterByBank(stored, BANK), ACCOUNT);
        List<Transaction> expected = HistoryActivity.applyFilters(scope, filter, false);
        HistoryActivity.Lists expectedLists = HistoryActivity.buildLists(expected, false);
        String requestedDay = CalDate.fromGregorian(2026, 9, 15, false).key();

        for (int pageSize : new int[]{1, 2}) {
            HistoryReader.Request request = new HistoryReader.Request(false, pageSize, BANK,
                ACCOUNT, filter, "", null, Collections.singleton(requestedDay), 1, 4);
            HistoryReader.Result result = HistoryReader.summary(context, request);
            // Result is not AutoCloseable; the guard still closes it on assertion failures.
            try (AutoCloseable snapshot = result::close) {
                assertFalse(result.residualsComplete);
                assertEquals(expectedLists.total, result.total);
                assertEquals(expected.size(), result.movementCount);
                assertEquals(expectedLists.years.get(0).sum, result.years.get(0).stats.sum);
                assertEquals(expectedLists.years.get(0).months.get(0).sum,
                    result.years.get(0).months.get(0).stats.sum);
                assertEquals(1, result.requestedDayRows.get(requestedDay).transactions.size());
                assertEquals(-10L, result.requestedDayRows.get(requestedDay).transactions.get(0).amount);
                assertTrue(result.requestedDayRows.containsKey(requestedDay));
            }
        }
    }

    @Test public void reference_preservesResidualOrderAndHistoryFilterPipeline() throws Exception {
        long first = epoch(2026, 9, 10);
        List<Transaction> stored = Arrays.asList(
            new Transaction(BANK, ACCOUNT, first + 2 * DAY, -5L, 283L, "later", null),
            new Transaction("Saman", ACCOUNT, first + DAY, 900L, 999L, "other-bank", null),
            new Transaction(BANK, ACCOUNT, first, -30L, 290L, "first", null));
        assertTrue(BalanceData.writeTransactions(context, stored));

        HistoryActivity.Filter filter = new HistoryActivity.Filter(
            HistoryActivity.DIR_WITHDRAWAL, HistoryActivity.RANGE_ALL, null, null);
        HistoryReader.Request request = new HistoryReader.Request(false, 1, BANK, ACCOUNT,
            filter, "", null, null, 0, 0);
        HistoryReader.Result result = HistoryReader.reference(context, request);
        try (AutoCloseable snapshot = result::close) {
            List<Transaction> scope = HistoryActivity.filterByAccount(
                HistoryActivity.filterByBank(stored, BANK), ACCOUNT);
            List<Residual> expectedResiduals = HistoryActivity.applyResidualFilters(
                Residual.between(scope), filter, false);
            List<Transaction> expectedTransactions = HistoryActivity.applyFilters(scope, filter, false);
            HistoryActivity.Lists expectedLists = HistoryActivity.buildLists(expectedTransactions,
                expectedResiduals, false);

            assertEquals(expectedTransactions.size(), result.visibleTransactions().size());
            assertEquals(expectedResiduals.size(), result.visibleResiduals().size());
            assertEquals(-2L, result.visibleResiduals().get(0).amount);
            assertEquals(expectedLists.total, result.total);
            assertEquals(expectedLists.years.get(0).n, result.years.get(0).stats.movementCount);
        }
    }

    @Test public void summary_usesPointMetadataLookupsAfterAliasMigration() throws Exception {
        Transaction old = new Transaction(BANK, ACCOUNT, epoch(2026, 9, 15), 10L, null, null, null);
        Transaction current = new Transaction(BANK, ACCOUNT, epoch(2026, 9, 15), 10L,
            null, "new-signature", "new-content");
        assertTrue(BalanceData.writeTransactions(context, Collections.singletonList(current)));

        String oldKey = BalanceData.noteKey(old);
        String newKey = BalanceData.noteKey(current);
        assertTrue(MetadataStore.setNote(context, oldKey, "groceries"));
        assertTrue(MetadataStore.setTags(context, oldKey, Collections.singletonList("Food")));
        Map<String, String> alias = new LinkedHashMap<>();
        alias.put(oldKey, newKey);
        assertTrue(MetadataStore.migrateKeys(context, alias));

        HistoryReader.Request search = new HistoryReader.Request(false, 2, BANK, ACCOUNT,
            HistoryActivity.Filter.ALL, "groceries", null, null, 0, 0);
        HistoryReader.Result searched = HistoryReader.summary(context, search);
        try (AutoCloseable snapshot = searched::close) {
            assertEquals(1L, searched.movementCount);
        }

        HistoryReader.Request tags = new HistoryReader.Request(false, 2, BANK, ACCOUNT,
            HistoryActivity.Filter.ALL, "", Collections.singletonList("food"), null, 0, 0);
        HistoryReader.Result tagged = HistoryReader.summary(context, tags);
        try (AutoCloseable snapshot = tagged::close) {
            assertEquals(1L, tagged.movementCount);
        }
    }

    @Test public void searchesExactCashTomanAmountsAcrossLanguages() throws Exception {
        String originalCash = CashStore.exportData(context);
        boolean cashWasEnabled = CashStore.isEnabled(context);
        try {
            CashStoreTest.clear(context);
            CashStore.setEnabled(context, true);
            CurrencyHelper.setCurrency(context, CurrencyHelper.CURRENCY_TOMAN);
            long now = System.currentTimeMillis();
            CashStore.add(context, now - 2_000, 80_000);
            CashStore.add(context, now - 1_000, -12_345);
            assertTrue(BalanceData.writeTransactions(context, Collections.singletonList(
                new Transaction(BANK, ACCOUNT, now, -12_345, null, "bank-withdrawal", null))));

            for (String language : new String[]{"en", "fa"}) {
                LocaleHelper.setLanguage(context, language);
                assertSearchTotal("-1,234.5", -12_345, 1);
                assertSearchTotal("\u2066−۱٬۲۳۴٫۵\u2069", -12_345, 1);
                assertSearchTotal("۱٬۲۳۴٫۶", 0, 0);
                assertSearchTotal(BANK + " 12,345", -12_345, 1);
            }
        } finally {
            try {
                CashStoreTest.clear(context);
                if (originalCash != null) {
                    assertEquals(CashStore.RestoreResult.IMPORTED,
                        CashStore.restoreData(context, originalCash));
                }
            } finally {
                CashStore.setEnabled(context, cashWasEnabled);
            }
        }
    }

    private void assertSearchTotal(String query, long total, long count) throws Exception {
        HistoryReader.Request request = new HistoryReader.Request(false, 2, (String) null, null,
            HistoryActivity.Filter.ALL, query, null, null, 0, 0);
        try (HistoryReader.Result summary = HistoryReader.summaryWithResiduals(context, request);
                HistoryReader.Result reference = HistoryReader.reference(context, request)) {
            assertEquals(query, count, summary.movementCount);
            assertEquals(query, BigInteger.valueOf(total), summary.total);
            assertEquals(query, summary.movementCount, reference.movementCount);
            assertEquals(query, summary.total, reference.total);
        }
    }

    @Test public void summary_reportsResidualLimitationAndDoesNotPretendFullRowsExist() throws Exception {
        assertTrue(BalanceData.writeTransactions(context, Collections.singletonList(
            new Transaction(BANK, ACCOUNT, epoch(2026, 9, 10), 1L, null, "one", null))));
        HistoryReader.Result result = HistoryReader.summary(context,
            HistoryReader.Request.all(false, 1));
        try (AutoCloseable snapshot = result::close) {
            assertFalse(result.residualsComplete);
            assertTrue(result.limitation.contains("does not calculate residuals"));
            try {
                result.visibleTransactions();
                fail("summary must not expose an unbounded transaction list");
            } catch (UnsupportedOperationException expected) {
                // Explicit API limitation is the contract.
            }
            try {
                result.visibleResiduals();
                fail("summary must not claim residual parity");
            } catch (UnsupportedOperationException expected) {
                // Explicit API limitation is the contract.
            }
        }
    }

    @Test public void summaryWithResiduals_streamsDateOrderedResidualsIntoTotals() throws Exception {
        long first = epoch(2026, 9, 10);
        List<Transaction> stored = Arrays.asList(
            new Transaction(BANK, ACCOUNT, first + 2 * DAY, -5L, 283L, "later", null),
            new Transaction(BANK, ACCOUNT, first, -30L, 290L, "first", null));
        assertTrue(BalanceData.writeTransactions(context, stored));
        HistoryActivity.Filter filter = new HistoryActivity.Filter(
            HistoryActivity.DIR_WITHDRAWAL, HistoryActivity.RANGE_ALL, null, null);
        HistoryReader.Request request = new HistoryReader.Request(false, 1, BANK, ACCOUNT,
            filter, "", null, null, 0, 0);

        HistoryReader.Result result = HistoryReader.summaryWithResiduals(context, request);
        try (AutoCloseable snapshot = result::close) {
            HistoryReader.Result reference = HistoryReader.reference(context, request);
            try (AutoCloseable referenceSnapshot = reference::close) {
                assertTrue(result.residualsComplete);
                assertEquals(reference.total, result.total);
                assertEquals(reference.movementCount, result.movementCount);
                assertEquals(java.math.BigInteger.valueOf(-37), result.total);
            }
        }
    }

    @Test public void adjustedSummaryKeepsBookedRowsAndSeparatesUnaccountedBothDirections()
            throws Exception {
        boolean cashWasEnabled = CashStore.isEnabled(context);
        CashStore.setEnabled(context, false);
        try {
            Transaction out = new Transaction(BANK, ACCOUNT, epoch(2026, 1, 31),
                -100L, 895L, "transfer-out", "transfer-out-source");
            Transaction in = new Transaction("Saman", "222", epoch(2026, 2, 1),
                100L, 607L, "transfer-in", "transfer-in-source");
            String incomingDay = CalDate.fromGregorian(2026, 2, 1, false).key();
            assertTrue(BalanceData.writeTransactions(context, Arrays.asList(
                new Transaction(BANK, ACCOUNT, epoch(2026, 1, 30), 200L, 1000L, "start-a", null),
                new Transaction("Saman", "222", epoch(2026, 1, 30), 10L, 500L, "start-b", null),
                out, in, new Transaction(BANK, ACCOUNT, epoch(2026, 2, 2), -25L, "fee"))));
            HistoryReader.RevisionStamp before = HistoryReader.RevisionStamp.current(context, false);
            assertNotNull(OwnTransfers.link(context, out, in));
            assertFalse(before.sameData(HistoryReader.RevisionStamp.current(context, false)));

            HistoryReader.Request all = HistoryReader.Request.all(false, 1);
            try (HistoryReader.Result summary = HistoryReader.summaryWithResiduals(context, all);
                 HistoryReader.Result oracle = HistoryReader.reference(context, all)) {
                assertEquals(5, summary.movementCount);
                assertEquals(2, summary.residualCount);
                assertAmounts(summary.allTime, 317, -130);
                assertAmounts(summary.transferSummary.allTime, 210, -25);
                assertAmounts(summary.transferSummary.unaccounted, 7, -5);
                assertAmounts(oracle.transferSummary.allTime, 210, -25);
                assertAmounts(oracle.transferSummary.unaccounted, 7, -5);
                assertAmounts(summary.daySummaries.get(incomingDay).stats, 107, 0);
            }

            HistoryActivity.Filter february = new HistoryActivity.Filter(HistoryActivity.DIR_ALL,
                HistoryActivity.RANGE_CUSTOM, CalDate.fromGregorian(2026, 2, 1, false),
                CalDate.fromGregorian(2026, 2, 28, false));
            HistoryReader.Request filtered = new HistoryReader.Request(false, 1, (String) null,
                null, february, "", null, Collections.singleton(incomingDay), 1, 4);
            try (HistoryReader.Result summary = HistoryReader.summaryWithResiduals(context, filtered)) {
                assertAmounts(summary.allTime, 107, -25);
                assertAmounts(summary.transferSummary.allTime, 0, -25);
                assertAmounts(summary.transferSummary.unaccounted, 7, 0);
                Transaction onPage = summary.requestedDayRows.get(incomingDay).transactions.get(0);
                assertEquals(out.sig, summary.transfers.counterpart(onPage).sig);
            }

            HistoryReader.Request oneAccount = new HistoryReader.Request(false, 1, "Saman", "222",
                february, "", null, null, 0, 0);
            try (HistoryReader.Result summary = HistoryReader.summaryWithResiduals(context, oneAccount)) {
                assertNull(summary.transferSummary);
                assertAmounts(summary.allTime, 107, 0);
                assertEquals(out.sig, summary.transfers.counterpart(in).sig);
            }
        } finally {
            CashStore.setEnabled(context, cashWasEnabled);
        }
    }

    private static void assertAmounts(HistoryReader.Stats stats, long deposits, long withdrawals) {
        assertEquals(BigInteger.valueOf(deposits), stats.deposits);
        assertEquals(BigInteger.valueOf(withdrawals), stats.withdrawals);
    }

    @Test public void summaryWithResiduals_searchesAndLoadsResidualNotes() throws Exception {
        long first = epoch(2026, 9, 10);
        List<Transaction> stored = Arrays.asList(
            new Transaction(BANK, ACCOUNT, first + 2 * DAY, -5L, 283L, "later", null),
            new Transaction(BANK, ACCOUNT, first, -30L, 290L, "first", null));
        assertTrue(BalanceData.writeTransactions(context, stored));
        Residual residual = Residual.between(stored).get(0);
        BalanceData.setNote(context, residual, "cash withdrawal");
        assertEquals("cash withdrawal", BalanceData.getNote(context, residual));
        String day = CalDate.fromGregorian(2026, 9, 12, false).key();
        HistoryReader.Request request = new HistoryReader.Request(false, 1, BANK, ACCOUNT,
            HistoryActivity.Filter.ALL, "cash withdrawal", null, Collections.singleton(day), 1, 4);

        HistoryReader.Result result = HistoryReader.summaryWithResiduals(context, request);
        try (AutoCloseable snapshot = result::close) {
            assertEquals(0L, result.movementCount);
            assertEquals(java.math.BigInteger.valueOf(-2), result.total);
            HistoryReader.DayRows rows = result.requestedDayRows.get(day);
            assertEquals(1, rows.residuals.size());
            assertEquals("cash withdrawal", rows.metadata.get(BalanceData.residualNoteKey(residual)).note);
        }
    }

    @Test public void summaryConversionKeepsAggregatesAndOnlyRequestedDayRows() throws Exception {
        long newer = epoch(2026, 9, 15);
        List<Transaction> stored = Arrays.asList(
            new Transaction(BANK, ACCOUNT, newer - DAY, 30L, null, "older", null),
            new Transaction(BANK, ACCOUNT, newer, -10L, null, "newer", null));
        assertTrue(BalanceData.writeTransactions(context, stored));
        String requestedDay = CalDate.fromGregorian(2026, 9, 15, false).key();
        HistoryReader.Request request = new HistoryReader.Request(false, 1, BANK, ACCOUNT,
            HistoryActivity.Filter.ALL, "", null, Collections.singleton(requestedDay), 64, 128);

        HistoryReader.Result result = HistoryReader.summaryWithResiduals(context, request);
        try (AutoCloseable snapshot = result::close) {
            HistoryActivity.Lists lists = HistoryActivity.listsFromSummary(result);

            assertEquals(result.total, lists.total);
            assertEquals(result.totalDeposits, lists.totalDep);
            assertEquals(result.totalWithdrawals, lists.totalWit);
            assertEquals(java.math.BigInteger.valueOf(30), lists.totalDep);
            assertEquals(java.math.BigInteger.valueOf(-10), lists.totalWit);
            assertEquals(result.movementCount, lists.years.get(0).n);
            HistoryActivity.DayGroup selected = lists.years.get(0).months.get(0).days.get(0);
            HistoryActivity.DayGroup collapsed = lists.years.get(0).months.get(0).days.get(1);
            // Day headers keep their own gross pair through the summary conversion.
            assertEquals(java.math.BigInteger.ZERO, selected.dep);
            assertEquals(java.math.BigInteger.valueOf(-10), selected.wit);
            assertEquals(java.math.BigInteger.valueOf(30), collapsed.dep);
            assertEquals(java.math.BigInteger.ZERO, collapsed.wit);
            assertEquals(1, selected.txs.size());
            assertEquals(1, selected.lines.size());
            assertTrue(collapsed.txs.isEmpty());
            assertTrue(collapsed.lines.isEmpty());
        }
    }

    @Test public void requestedDayRows_pageBeyondInitialBatchIsReachable() throws Exception {
        long date = epoch(2026, 9, 15);
        List<Transaction> transactions = Arrays.asList(
            new Transaction(BANK, ACCOUNT, date - 1_000L, 2L, null, "two", null),
            // Store order is deliberately opposite the timeline's newest-first order.
            new Transaction(BANK, ACCOUNT, date, 1L, null, "one", null),
            new Transaction(BANK, ACCOUNT, date - 2_000L, 3L, null, "three", null));
        assertTrue(BalanceData.writeTransactions(context, transactions));
        String key = CalDate.fromGregorian(2026, 9, 15, false).key();
        HistoryReader.Request request = new HistoryReader.Request(false, 1, BANK, ACCOUNT,
            HistoryActivity.Filter.ALL, "", null, Collections.singleton(key), 1, 1);
        HistoryReader.Result result = HistoryReader.summary(context, request);
        try (AutoCloseable snapshot = result::close) {
            HistoryReader.DayRows first = result.requestedDayRows.get(key);
            assertEquals(1, first.rows.size());
            assertEquals(1L, first.transactions.get(0).amount);
            assertTrue(first.hasMore);

            HistoryReader.DayRows second = HistoryReader.readPage(context, result, key,
                first.lastCursor, false, 1);
            assertEquals(1, second.rows.size());
            assertEquals(2L, second.transactions.get(0).amount);
            assertTrue(second.hasPrevious);

            HistoryReader.DayRows third = HistoryReader.readPage(context, result, key,
                second.lastCursor, false, 1);
            assertEquals(1, third.rows.size());
            assertEquals(3L, third.transactions.get(0).amount);
            assertFalse(third.hasMore);

            HistoryReader.DayRows back = HistoryReader.readPage(context, result, key,
                third.firstCursor, true, 1);
            assertEquals(2L, back.transactions.get(0).amount);
            assertTrue(back.hasMore);
        }
    }

    @Test public void moreThan128RowsAndMoreThan64DaysKeepCompleteTotalsAndPages() throws Exception {
        long newest = epoch(2026, 9, 15);
        List<Transaction> transactions = new java.util.ArrayList<>();
        for (int i = 0; i < 130; i++) {
            transactions.add(new Transaction(BANK, ACCOUNT, newest - i * 1_000L,
                i + 1L, null, "dense" + i, null));
        }
        // Add seventy distinct days to exercise the header/summary path beyond the old day cap.
        for (int day = 1; day <= 70; day++) {
            transactions.add(new Transaction(BANK, ACCOUNT, newest - day * DAY,
                10_000L + day, null, "day" + day, null));
        }
        assertTrue(BalanceData.writeTransactions(context, transactions));

        String denseDay = CalDate.fromGregorian(2026, 9, 15, false).key();
        HistoryReader.Request request = new HistoryReader.Request(false, 2, BANK, ACCOUNT,
            HistoryActivity.Filter.ALL, "", null, Collections.singleton(denseDay), 64, 128);
        HistoryReader.Result result = HistoryReader.summary(context, request);
        try (AutoCloseable snapshot = result::close) {
            assertEquals(200L, result.movementCount);
            assertTrue(result.daySummaries.size() > 64);
            HistoryReader.DayRows first = result.requestedDayRows.get(denseDay);
            assertEquals(128, first.rows.size());
            assertTrue(first.hasMore);
            HistoryReader.DayRows last = HistoryReader.readPage(context, result, denseDay,
                first.lastCursor, false, 128);
            assertEquals(2, last.rows.size());
            assertFalse(last.hasMore);
            assertEquals(1L, first.transactions.get(0).amount);
            assertEquals(130L, last.transactions.get(1).amount);
        }
    }

    @Test public void searchAcrossMoreThan64DaysKeepsEveryHeaderAndRemoteDayAccessible()
            throws Exception {
        long newest = epoch(2026, 9, 15);
        List<Transaction> transactions = new java.util.ArrayList<>();
        for (int day = 0; day < 70; day++) {
            transactions.add(new Transaction(BANK, ACCOUNT, newest - day * DAY,
                50L + day, null, "needle-" + day, null));
        }
        assertTrue(BalanceData.writeTransactions(context, transactions));
        Calendar oldestCalendar = Calendar.getInstance();
        oldestCalendar.setTimeInMillis(newest);
        oldestCalendar.add(Calendar.DAY_OF_YEAR, -69);
        String oldest = CalDate.fromGregorian(oldestCalendar.get(Calendar.YEAR),
            oldestCalendar.get(Calendar.MONTH) + 1, oldestCalendar.get(Calendar.DAY_OF_MONTH), false)
            .key();
        HistoryReader.Request request = new HistoryReader.Request(false, 1, BANK, ACCOUNT,
            HistoryActivity.Filter.ALL, "MELLAT", null, null, 64, 1);
        HistoryReader.Result result = HistoryReader.summary(context, request);
        try (AutoCloseable snapshot = result::close) {
            assertEquals(70, result.daySummaries.size());
            int headers = 0;
            for (HistoryReader.YearSummary year : result.years) {
                for (HistoryReader.MonthSummary month : year.months) headers += month.days.size();
            }
            assertEquals(70, headers);
            HistoryReader.DayRows page = HistoryReader.readPage(context, result, oldest,
                null, false, 1);
            assertEquals(1, page.transactions.size());
            assertEquals(119L, page.transactions.get(0).amount);
        }
    }

    @Test public void summaryWithResiduals_reportsLoadingGapsAndBuildingInOrder() throws Exception {
        assertTrue(BalanceData.writeTransactions(context, Collections.singletonList(
            new Transaction(BANK, ACCOUNT, epoch(2026, 9, 10), 1L, null, "one", null))));
        List<Integer> stages = new ArrayList<>();
        WorkProgress progress = new WorkProgress() {
            @Override public void stage(int stageResId) { stages.add(stageResId); }
            @Override public void progress(long done, long total) { }
        };
        HistoryReader.Result result = HistoryReader.summaryWithResiduals(context,
            HistoryReader.Request.all(false, 1), progress);
        try (AutoCloseable snapshot = result::close) {
            assertEquals(Arrays.asList(R.string.history_stage_loading, R.string.history_stage_gaps,
                R.string.history_stage_building), stages);
            assertTrue(result.residualsComplete);
        }
    }

    @Test public void summaryWithResiduals_overLimit_matchesInMemoryPath() throws Exception {
        // The store total pushes the summary past the in-memory residual bound, so the small
        // Saman scope below must still come back through the bounded external walk.
        long base = epoch(2026, 9, 1);
        List<Transaction> stored = new ArrayList<>(HistoryReader.MEMORY_RESIDUAL_LIMIT + 3);
        for (int i = 0; i <= HistoryReader.MEMORY_RESIDUAL_LIMIT; i++) {
            stored.add(new Transaction("Filler", "999", base + i, 1L, null));
        }
        long first = epoch(2026, 9, 10);
        Transaction saman1 = new Transaction("Saman", "222", first, -30L, 290L, "s1", null);
        Transaction saman2 = new Transaction("Saman", "222", first + 2 * DAY, -5L, 283L, "s2",
            null);
        stored.add(saman1);
        stored.add(saman2);
        assertTrue(BalanceData.writeTransactions(context, stored));

        List<Residual> expected = Residual.between(Arrays.asList(saman1, saman2));
        expected.sort((a, b) -> Long.compare(b.toDate, a.toDate));
        String day1 = CalDate.fromGregorian(2026, 9, 10, false).key();
        String day2 = CalDate.fromGregorian(2026, 9, 12, false).key();
        HistoryReader.Request request = new HistoryReader.Request(false, 256, "Saman", "222",
            HistoryActivity.Filter.ALL, "", null, Arrays.asList(day1, day2), 2, 128);
        HistoryReader.Result result = HistoryReader.summaryWithResiduals(context, request);
        try (AutoCloseable snapshot = result::close) {
            assertTrue(result.residualsComplete);
            assertEquals(2L, result.movementCount);
            List<Residual> actual = new ArrayList<>();
            for (HistoryReader.DayRows rows : result.requestedDayRows.values()) {
                actual.addAll(rows.residuals);
            }
            actual.sort((a, b) -> Long.compare(b.toDate, a.toDate));
            assertEquals(expected.size(), actual.size());
            for (int i = 0; i < expected.size(); i++) {
                assertEquals(expected.get(i).bank, actual.get(i).bank);
                assertEquals(expected.get(i).toDate, actual.get(i).toDate);
                assertEquals(expected.get(i).amount, actual.get(i).amount);
            }
        }
    }

    private Set<String> timelineFiles() {
        Set<String> files = new HashSet<>();
        File[] children = context.getNoBackupFilesDir().listFiles();
        assertTrue("timeline directory must be readable", children != null);
        for (File child : children) {
            if (child.getName().startsWith("history-timeline-")) files.add(child.getName());
        }
        return files;
    }

    private static long epoch(int year, int month, int day) {
        Calendar calendar = Calendar.getInstance();
        calendar.clear();
        calendar.set(year, month - 1, day, 12, 0, 0);
        return calendar.getTimeInMillis();
    }
}
