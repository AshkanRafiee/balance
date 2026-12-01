package com.ashkanrafiee.balance;

import android.content.Context;
import android.os.CancellationSignal;

import java.math.BigInteger;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;

/**
 * Bounded-memory history projection for the history screen.
 *
 * <p>{@link #summary(Context, Request)} is the production-shaped path. It consumes the stable
 * movement snapshot once, retains aggregates for calendar periods, and
 * writes visible rows to an encrypted disk timeline. Only requested page rows and their point
 * metadata are retained in the result heap.
 *
 * <p>{@link #reference(Context, Request)} is intentionally named as a compatibility method. It
 * materializes the scoped transaction list, calls {@link Residual#between(List)}, and applies the
 * same filtering order as {@link HistoryActivity}. It is a parity oracle for tests and for the
 * later migration of the screen; it is not the bounded reader.
 */
final class HistoryReader {
    static final int DEFAULT_PAGE_SIZE = 256;
    static final int DEFAULT_ROW_PAGE_SIZE = HistoryTimeline.DEFAULT_PAGE_SIZE;
    /** Source-compatible name from the old bounded prototype; it is no longer a hard limit. */
    static final int DEFAULT_MAX_REQUESTED_DAYS = 64;
    /** Source-compatible name; it selects the initial/page batch size now. */
    static final int DEFAULT_MAX_ROWS_PER_DAY = 128;
    static final int DEFAULT_EXPANDED_DAYS = 7;

    /** Unfiltered history opens recent dates back to the start of the active calendar month. */
    static Set<String> defaultSeedDays(CalDate today) {
        Set<String> days = new LinkedHashSet<>();
        int first = Math.max(1, today.day - DEFAULT_EXPANDED_DAYS + 1);
        for (int day = today.day; day >= first; day--) {
            days.add(CalDate.of(today.year, today.month, day).key());
        }
        return days;
    }

    static final String SUMMARY_RESIDUAL_LIMITATION =
        "Summary mode does not calculate residuals; use the explicit reference mode until "
        + "date-ordered residual staging is available";

    private HistoryReader() {}

    enum Mode { SUMMARY, RESIDUAL_SUMMARY, REFERENCE }

    /** Chooses first pages once the complete, newest-first set of matching days is known. */
    interface SeedPages {
        Set<String> select(Set<String> visibleDays);
    }

    /** Captured under BalanceData.class with the snapshot, never relabelled after a store write. */
    static final class RevisionStamp {
        final String transactions;
        final String cash;
        final String metadata;
        final String transfers;
        final String today;
        final boolean iran;
        private final TimeZone zone;
        private final SearchSettings searchSettings;

        RevisionStamp(Context context, boolean iran, CalDate today, TimeZone zone,
                SearchSettings searchSettings) {
            this.transactions = TransactionStore.revision(context);
            this.cash = CashStore.revision(context);
            this.metadata = MetadataStore.revision(context);
            this.transfers = OwnTransfers.revision(context);
            this.today = today.key();
            this.iran = iran;
            this.zone = (TimeZone) zone.clone();
            this.searchSettings = searchSettings;
        }

        static RevisionStamp current(Context context, boolean iran) {
            return new RevisionStamp(context, iran, CalDate.today(iran), TimeZone.getDefault(),
                new SearchSettings(context));
        }

        @Override public boolean equals(Object value) {
            if (!(value instanceof RevisionStamp)) return false;
            RevisionStamp other = (RevisionStamp) value;
            return sameData(other) && searchSettings.equals(other.searchSettings);
        }

        /** Unsearched summaries do not depend on the context's translated UI resources. */
        boolean sameData(RevisionStamp other) {
            return other != null && iran == other.iran && today.equals(other.today)
                && zone.getID().equals(other.zone.getID()) && zone.hasSameRules(other.zone)
                && Objects.equals(transactions, other.transactions)
                && Objects.equals(cash, other.cash)
                && Objects.equals(metadata, other.metadata)
                && Objects.equals(transfers, other.transfers);
        }

        @Override public int hashCode() {
            return Objects.hash(dataHashCode(), searchSettings);
        }

        int dataHashCode() {
            return Objects.hash(transactions, cash, metadata, transfers, today, iran, zone.getID());
        }
    }

    /** Search also matches localized labels and formatted amounts, not only stored text. */
    private static final class SearchSettings {
        final boolean persian;
        final String currency;
        final String locales;

        SearchSettings(Context context) {
            persian = LocaleHelper.isPersian(context);
            currency = CurrencyHelper.currency(context);
            locales = context.getResources().getConfiguration().getLocales().toLanguageTags()
                + ";" + Locale.getDefault().toLanguageTag();
        }

        @Override public boolean equals(Object value) {
            if (!(value instanceof SearchSettings)) return false;
            SearchSettings other = (SearchSettings) value;
            return persian == other.persian && Objects.equals(currency, other.currency)
                && locales.equals(other.locales);
        }

        @Override public int hashCode() { return Objects.hash(persian, currency, locales); }
    }

    /** The immutable scope and page policy for one read. */
    static final class Request {
        final boolean iran;
        final int pageSize;
        /** Selected canonical banks; empty means every bank. */
        final Set<String> banks;
        /** Selected account numbers across any bank; empty means every account. Combined with
         *  {@link #banks} by AND, exactly like the history screen's picker. */
        final Set<String> accounts;
        final HistoryActivity.Filter filter;
        final String searchQuery;
        final List<String> selectedTags;
        final Set<String> requestedDayKeys;
        final int maxRequestedDays;
        final int maxRowsPerDay;

        /**
         * Creates a read request. The old day value is retained for source compatibility but is
         * ignored as a cap. The old row value selects the initial page size; no history rows are
         * rejected or silently omitted.
         */
        Request(boolean iran, int pageSize, String bank, String account,
                HistoryActivity.Filter filter, String searchQuery,
                Collection<String> selectedTags, Collection<String> requestedDayKeys,
                int maxRequestedDays, int maxRowsPerDay) {
            this(iran, pageSize, bank == null ? null : Collections.singleton(bank),
                account == null ? null : Collections.singleton(account),
                filter, searchQuery, selectedTags, requestedDayKeys,
                maxRequestedDays, maxRowsPerDay);
        }

        /**
         * Creates a read request narrowed to several banks and accounts at once. Empty
         * collections mean no narrowing on that axis.
         */
        Request(boolean iran, int pageSize, Collection<String> banks,
                Collection<String> accounts, HistoryActivity.Filter filter, String searchQuery,
                Collection<String> selectedTags, Collection<String> requestedDayKeys,
                int maxRequestedDays, int maxRowsPerDay) {
            if (maxRequestedDays < 0) throw new IllegalArgumentException("invalid page-day hint");
            if (maxRowsPerDay < 0) throw new IllegalArgumentException("invalid row page size");
            this.iran = iran;
            this.pageSize = pageSize;
            this.banks = immutableSet(banks);
            this.accounts = immutableSet(accounts);
            this.filter = filter == null ? HistoryActivity.Filter.ALL : filter;
            this.searchQuery = searchQuery == null ? "" : searchQuery.trim();
            this.selectedTags = immutableStrings(selectedTags);
            this.requestedDayKeys = immutableSet(requestedDayKeys);
            this.maxRequestedDays = maxRequestedDays;
            this.maxRowsPerDay = maxRowsPerDay == 0 ? DEFAULT_ROW_PAGE_SIZE : maxRowsPerDay;
        }

        /** A no-filter request with no expanded rows. */
        static Request all(boolean iran) {
            return all(iran, DEFAULT_PAGE_SIZE);
        }

        /** A no-filter request with an explicit store page size. */
        static Request all(boolean iran, int pageSize) {
            return new Request(iran, pageSize, (String) null, (String) null,
                HistoryActivity.Filter.ALL, "",
                null, null, 0, 0);
        }

        /** Copies the request while changing only the expanded-day collection and row bound. */
        Request withRequestedDays(Collection<String> dayKeys, int maxRows) {
            int maxDays = dayKeys == null ? 0 : dayKeys.size();
            return new Request(iran, pageSize, banks, accounts, filter, searchQuery, selectedTags,
                dayKeys, maxDays, maxRows);
        }
    }

    /**
     * One history result. The summary fields are complete for visible rows. Full visible lists are
     * populated only by {@link #reference(Context, Request)}; the normal path exposes all rows by
     * keyset pages through its encrypted timeline.
     */
    static final class Result implements AutoCloseable {
        final boolean reference;
        final boolean residualsComplete;
        final String limitation;
        final boolean iranCalendar;
        final RevisionStamp revisionStamp;
        /** Count of visible residual rows, including rows outside the currently loaded pages. */
        final long residualCount;
        final boolean hasResiduals;

        final Stats allTime;
        final Stats today;
        final Stats month;
        final Stats year;
        final OwnTransfers.Snapshot transfers;
        /** Only populated for combined History, using the same filters as the booked totals. */
        final TransferSummary transferSummary;

        // Direct aliases make the result convenient for the eventual hero/header adapter and keep
        // the names close to HistoryActivity.Lists without retaining that UI model.
        final BigInteger total;
        final BigInteger todayTotal;
        final BigInteger monthTotal;
        final BigInteger yearTotal;
        final BigInteger totalDeposits;
        final BigInteger totalWithdrawals;
        final BigInteger todayDeposits;
        final BigInteger todayWithdrawals;
        final BigInteger monthDeposits;
        final BigInteger monthWithdrawals;
        final BigInteger yearDeposits;
        final BigInteger yearWithdrawals;
        final long movementCount;

        final List<YearSummary> years;
        /** Every visible movement day, newest first, keyed by CalDate.key(). */
        final Map<String, DaySummary> daySummaries;
        /** Initial pages for requested days; adjacent pages are loaded through {@link #readPage}. */
        final Map<String, DayRows> requestedDayRows;

        /** Full visible lists in reference mode; null in summary mode by design. */
        final List<Transaction> visibleTransactions;
        final List<Residual> visibleResiduals;
        private HistoryTimeline timeline;

        private Result(boolean reference, boolean residualsComplete, Stats allTime, Stats today,
                Stats month, Stats year, OwnTransfers.Snapshot transfers,
                TransferSummary transferSummary,
                List<YearSummary> years, Map<String, DaySummary> daySummaries,
                Map<String, DayRows> requestedDayRows, List<Transaction> visibleTransactions,
                List<Residual> visibleResiduals, long residualCount, HistoryTimeline timeline,
                boolean iranCalendar, RevisionStamp revisionStamp) {
            this.reference = reference;
            this.residualsComplete = residualsComplete;
            this.limitation = residualsComplete ? null : SUMMARY_RESIDUAL_LIMITATION;
            this.iranCalendar = iranCalendar;
            this.revisionStamp = revisionStamp;
            this.residualCount = residualCount;
            this.hasResiduals = residualCount != 0;
            this.allTime = allTime;
            this.today = today;
            this.month = month;
            this.year = year;
            this.transfers = transfers;
            this.transferSummary = transferSummary;
            this.total = allTime.sum;
            this.todayTotal = today.sum;
            this.monthTotal = month.sum;
            this.yearTotal = year.sum;
            this.totalDeposits = allTime.deposits;
            this.totalWithdrawals = allTime.withdrawals;
            this.todayDeposits = today.deposits;
            this.todayWithdrawals = today.withdrawals;
            this.monthDeposits = month.deposits;
            this.monthWithdrawals = month.withdrawals;
            this.yearDeposits = year.deposits;
            this.yearWithdrawals = year.withdrawals;
            this.movementCount = allTime.movementCount;
            this.years = Collections.unmodifiableList(years);
            this.daySummaries = Collections.unmodifiableMap(daySummaries);
            this.requestedDayRows = Collections.unmodifiableMap(requestedDayRows);
            this.visibleTransactions = visibleTransactions;
            this.visibleResiduals = visibleResiduals;
            this.timeline = timeline;
        }

        /** Returns the full visible movement list only for the explicitly unbounded reference path. */
        List<Transaction> visibleTransactions() {
            if (visibleTransactions == null) throw unsupportedRows();
            return visibleTransactions;
        }

        /** Returns visible residuals only for the explicitly unbounded reference path. */
        List<Residual> visibleResiduals() {
            if (visibleResiduals == null) throw new UnsupportedOperationException(
                "summary mode has no residual result; " + SUMMARY_RESIDUAL_LIMITATION);
            return visibleResiduals;
        }

        private UnsupportedOperationException unsupportedRows() {
            return new UnsupportedOperationException(
                "summary mode exposes rows through day pages; use readPage for additional rows");
        }

        /** Releases the encrypted disk snapshot held by this result. Safe to call more than once. */
        @Override public synchronized void close() throws Exception {
            HistoryTimeline old = timeline;
            timeline = null;
            if (old != null) old.close();
        }

        /** Independent ownership of immutable summary data and the same encrypted spool. */
        synchronized Result retain() {
            if (timeline == null) throw new IllegalStateException("history result is closed");
            return new Result(reference, residualsComplete, allTime, today, month, year, transfers,
                transferSummary, years,
                daySummaries, requestedDayRows, visibleTransactions, visibleResiduals,
                residualCount, timeline.retain(), iranCalendar, revisionStamp);
        }
    }

    /** Recorded activity after removing confirmed own transfers, with unaccounted changes separate. */
    static final class TransferSummary {
        final Stats allTime, today, month, year, unaccounted;

        TransferSummary(Stats allTime, Stats today, Stats month, Stats year, Stats unaccounted) {
            this.allTime = allTime;
            this.today = today;
            this.month = month;
            this.year = year;
            this.unaccounted = unaccounted;
        }
    }

    /** Signed totals and the count of actual movements in a period. */
    static final class Stats {
        final BigInteger sum;
        final BigInteger deposits;
        final BigInteger withdrawals;
        final long movementCount;
        /** Whether this aggregate includes at least one visible Cash movement. */
        final boolean hasCash;

        private Stats(BigInteger deposits, BigInteger withdrawals, long movementCount,
                boolean hasCash) {
            this.sum = deposits.add(withdrawals);
            this.deposits = deposits;
            this.withdrawals = withdrawals;
            this.movementCount = movementCount;
            this.hasCash = hasCash;
        }
    }

    static final class YearSummary {
        final int year;
        final Stats stats;
        final List<MonthSummary> months;

        private YearSummary(int year, Stats stats, List<MonthSummary> months) {
            this.year = year;
            this.stats = stats;
            this.months = Collections.unmodifiableList(months);
        }
    }

    static final class MonthSummary {
        final int year;
        final int month;
        final Stats stats;
        final List<DaySummary> days;

        private MonthSummary(int year, int month, Stats stats, List<DaySummary> days) {
            this.year = year;
            this.month = month;
            this.stats = stats;
            this.days = Collections.unmodifiableList(days);
        }
    }

    static final class DaySummary {
        final CalDate date;
        final Stats stats;

        private DaySummary(CalDate date, Stats stats) {
            this.date = date;
            this.stats = stats;
        }
    }

    /** Point metadata for one transaction in a loaded page. */
    static final class Metadata {
        final String note;
        final String reason;
        final String channel;
        final String merchant;
        final List<String> tags;

        Metadata(String note, String reason, String channel, String merchant, List<String> tags) {
            this.note = note;
            this.reason = reason;
            this.channel = channel;
            this.merchant = merchant;
            this.tags = tags == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(tags));
        }
    }

    /** Rows for one requested expanded day, in the same newest-first/tie order as the screen. */
    static final class DayRows {
        final String key;
        final CalDate date;
        final List<Row> rows;
        final List<Transaction> transactions;
        final List<Residual> residuals;
        final Map<String, Metadata> metadata;
        final boolean hasPrevious;
        final boolean hasMore;
        final HistoryTimeline.CursorKey firstCursor;
        final HistoryTimeline.CursorKey lastCursor;

        private DayRows(String key, CalDate date, List<Row> rows,
                List<Transaction> transactions, List<Residual> residuals,
                Map<String, Metadata> metadata, boolean hasPrevious, boolean hasMore,
                HistoryTimeline.CursorKey firstCursor, HistoryTimeline.CursorKey lastCursor) {
            this.key = key;
            this.date = date;
            this.rows = Collections.unmodifiableList(rows);
            this.transactions = Collections.unmodifiableList(transactions);
            this.residuals = Collections.unmodifiableList(residuals);
            this.metadata = Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
            this.hasPrevious = hasPrevious;
            this.hasMore = hasMore;
            this.firstCursor = firstCursor;
            this.lastCursor = lastCursor;
        }
    }

    /** One retained row; exactly one of {@link #transaction} and {@link #residual} is non-null. */
    static final class Row {
        final long date;
        final Transaction transaction;
        final Residual residual;
        private final long sequence;

        private Row(long date, Transaction transaction, Residual residual, long sequence) {
            this.date = date;
            this.transaction = transaction;
            this.residual = residual;
            this.sequence = sequence;
        }
    }

    static Result read(Context context, Request request, Mode mode) throws Exception {
        if (context == null) throw new NullPointerException("context");
        if (request == null) throw new NullPointerException("request");
        if (mode == null) throw new NullPointerException("mode");
        BalanceData.ensureResetComplete(context);
        if (mode == Mode.SUMMARY) return summary(context, request);
        if (mode == Mode.RESIDUAL_SUMMARY) return summaryWithResiduals(context, request);
        return reference(context, request);
    }

    /**
     * Visits both ledgers in stable source order (bank rows first). Consumers needing date
     * ordering sort independently; source order breaks ties without changing existing bank ties.
     */
    static void forEachVisible(Context context, int pageSize, TransactionStore.Visitor visitor)
            throws Exception {
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            TransactionStore.forEach(context, pageSize, visitor);
            CashStore.forEachVisible(context, visitor);
        }
    }

    private static void forEachInScope(Context context, Request request, int pageSize,
            TransactionStore.Visitor visitor) throws Exception {
        if (cashOnly(request)) {
            CashStore.forEachVisible(context, visitor);
        } else if (!request.accounts.isEmpty()
                || (!request.banks.isEmpty() && !request.banks.contains(CashStore.KEY))) {
            TransactionStore.forEach(context, pageSize, visitor);
        } else {
            forEachVisible(context, pageSize, visitor);
        }
    }

    private static boolean cashOnly(Request request) {
        return request.banks.size() == 1 && request.banks.contains(CashStore.KEY);
    }

    /** One stable pass over both ledgers; rows remain available through the timeline. */
    static Result summary(Context context, Request request) throws Exception {
        return timelineSummary(context, request, false);
    }

    /** Complete summary plus date-ordered residuals emitted into the encrypted timeline. */
    static Result summaryWithResiduals(Context context, Request request) throws Exception {
        return timelineSummary(context, request, true);
    }

    /** Same as {@link #summaryWithResiduals(Context, Request)} with advisory progress. */
    static Result summaryWithResiduals(Context context, Request request, WorkProgress progress)
            throws Exception {
        return timelineSummary(context, request, true, progress, null, null);
    }

    static Result summaryWithResiduals(Context context, Request request, WorkProgress progress,
            SeedPages seedPages) throws Exception {
        return timelineSummary(context, request, true, progress, seedPages, null);
    }

    static Result speculativeSummary(Context context, Request request, WorkProgress progress,
            CancellationSignal cancel) throws Exception {
        return timelineSummary(context, request, true, progress, null, cancel);
    }

    /**
     * Builds one immutable cross-store snapshot. All transaction, residual and point-metadata
     * passes happen under the same store monitor: a scan or cash edit cannot change data between
     * the summary and the residual walk, and a metadata edit cannot make a page disagree with
     * the search that selected it.
     */
    private static Result timelineSummary(Context context, Request request, boolean residuals)
            throws Exception {
        return timelineSummary(context, request, residuals, null, null, null);
    }

    /**
     * Scope sizes at or below this run residual detection in memory instead of through the
     * encrypted staging database. SMS-scale histories (thousands of rows, a few megabytes
     * transient) take the fast path; anything larger keeps the bounded external walk, so peak
     * memory never depends on total retained data. The scoped set can never outgrow the store
     * total the gate measured, and exceeding the bound still fails closed.
     */
    static final int MEMORY_RESIDUAL_LIMIT = 20_000;

    /** Same as {@link #timelineSummary(Context, Request, boolean)} with advisory progress. */
    private static Result timelineSummary(Context context, Request request, boolean residuals,
            WorkProgress progress, SeedPages seedPages, CancellationSignal cancel) throws Exception {
        if (context == null) throw new NullPointerException("context");
        if (request == null) throw new NullPointerException("request");
        BalanceData.ensureResetComplete(context);
        synchronized (BalanceData.class) {
            if (cancel != null) cancel.throwIfCanceled();
            OwnTransfers.Snapshot transfers = cashOnly(request)
                ? OwnTransfers.Snapshot.EMPTY : OwnTransfers.snapshot(context);
            HistoryTimeline.Builder timeline = HistoryTimeline.open(context);
            Accumulator accumulator = new Accumulator(context, request, timeline, transfers);
            try (MetadataStore.LookupSession metadata = MetadataStore.LookupSession.open(context)) {
                Matcher matcher = new Matcher(context, request, metadata);
                boolean stageResiduals = residuals && !cashOnly(request)
                    && request.selectedTags.isEmpty();
                // SMS-scale scopes skip the encrypted staging database: the scoped rows are
                // already decrypted in hand, and Residual.between over them is exactly what the
                // reference oracle computes. Larger scopes keep the bounded external walk.
                boolean memoryResiduals = stageResiduals
                    && TransactionStore.estimateCount(context) <= MEMORY_RESIDUAL_LIMIT;
                List<Transaction> memoryScope = memoryResiduals ? new ArrayList<>() : null;
                try (HistoryResidualReader.Staging residualStaging =
                        stageResiduals && !memoryResiduals
                            ? HistoryResidualReader.Staging.open(context) : null) {
                    if (progress != null) progress.stage(R.string.history_stage_loading);
                    // Speculation decrypts and spools only a small batch between checkpoints.
                    int batchSize = cancel == null ? 256 : 32;
                    List<Transaction> matchingBatch = new ArrayList<>(batchSize);
                    int pageSize = cancel == null ? request.pageSize
                        : Math.min(batchSize, request.pageSize);
                    forEachInScope(context, request, pageSize, transaction -> {
                        if (cancel != null) cancel.throwIfCanceled();
                        // Scope narrowing precedes all other filters. Residual detection needs the
                        // whole bank/account scope, so staging happens before narrowing predicates.
                        boolean inScope = inScope(transaction, request);
                        boolean residualContext = BalanceData.isUnassignedZamin(transaction)
                            && (request.banks.isEmpty() || request.banks.contains("Zamin"));
                        if ((inScope || residualContext) && !CashStore.isCash(transaction)) {
                            if (residualStaging != null) residualStaging.add(transaction);
                            if (memoryScope != null) {
                                if (memoryScope.size() >= MEMORY_RESIDUAL_LIMIT)
                                    throw new IllegalStateException("residual scope outgrew its bound");
                                memoryScope.add(transaction);
                            }
                        }
                        if (!inScope || !matchesMovementFilter(transaction, request)) return;
                        matchingBatch.add(transaction);
                        if (matchingBatch.size() == batchSize) {
                            matcher.addMatchingTransactions(matchingBatch, accumulator);
                            matchingBatch.clear();
                        }
                    });
                    matcher.addMatchingTransactions(matchingBatch, accumulator);
                    if (residualStaging != null) {
                        if (progress != null) progress.stage(R.string.history_stage_gaps);
                        residualStaging.emit(residual -> {
                            if (!matchesResidualFilter(residual, request)) return;
                            if (!matcher.matchesResidual(residual)) return;
                            accumulator.addResidual(residual);
                        }, pageSize, cancel);
                    } else if (memoryScope != null) {
                        if (progress != null) progress.stage(R.string.history_stage_gaps);
                        if (cancel != null) cancel.throwIfCanceled();
                        for (Residual residual : Residual.between(memoryScope)) {
                            if (cancel != null) cancel.throwIfCanceled();
                            if (!matchesResidualFilter(residual, request)) continue;
                            if (!matcher.matchesResidual(residual)) continue;
                            accumulator.addResidual(residual);
                        }
                    }
                }
                if (progress != null) progress.stage(R.string.history_stage_building);
                if (cancel != null) cancel.throwIfCanceled();
                return accumulator.result(false, residuals, null, null, metadata, seedPages, cancel);
            } finally {
                accumulator.close();
            }
        }
    }

    static Result readSummaryWithResiduals(Context context, Request request) throws Exception {
        return summaryWithResiduals(context, request);
    }

    /** Explicit alias for callers that want to name the selected mode in the call site. */
    static Result readSummary(Context context, Request request) throws Exception {
        return summary(context, request);
    }

    /**
     * Full-list compatibility oracle. This is intentionally separate from {@link #summary}: it is
     * allowed to retain all rows so residual arithmetic can be compared with HistoryActivity.
     */
    static Result reference(Context context, Request request) throws Exception {
        synchronized (BalanceData.class) {
            BalanceData.ensureResetComplete(context);
            return referenceLocked(context, request);
        }
    }

    private static Result referenceLocked(Context context, Request request) throws Exception {
        List<Transaction> scope = new ArrayList<>();
        List<Transaction> bankScope = new ArrayList<>();
        forEachInScope(context, request, request.pageSize, transaction -> {
            boolean inScope = inScope(transaction, request);
            if (inScope) scope.add(transaction);
            if (!CashStore.isCash(transaction) && (inScope || (BalanceData.isUnassignedZamin(transaction)
                    && (request.banks.isEmpty() || request.banks.contains("Zamin"))))) bankScope.add(transaction);
        });

        // Residual detection uses the full bank scope before direction/date/tag/search narrowing.
        List<Residual> residuals = Residual.between(bankScope);
        List<Residual> filteredResiduals = HistoryActivity.applyResidualFilters(
            residuals, request.filter, request.iran);
        List<Transaction> filteredTransactions = HistoryActivity.applyFilters(
            scope, request.filter, request.iran);

        List<Transaction> visibleTransactions;
        List<Residual> visibleResiduals;
        try (MetadataStore.LookupSession metadata = MetadataStore.LookupSession.open(context)) {
            visibleTransactions = filterTags(metadata, filteredTransactions, request.selectedTags);
            visibleResiduals = new ArrayList<>(filteredResiduals);
            if (!request.selectedTags.isEmpty()) visibleResiduals = new ArrayList<>();

            Matcher matcher = new Matcher(context, request, metadata);
            if (!matcher.empty()) {
                List<Transaction> searchedTransactions = new ArrayList<>();
                for (Transaction transaction : visibleTransactions) {
                    if (matcher.matchesTransaction(transaction)) searchedTransactions.add(transaction);
                }
                visibleTransactions = searchedTransactions;

                List<Residual> searchedResiduals = new ArrayList<>();
                for (Residual residual : visibleResiduals) {
                    if (matcher.matchesResidual(residual)) searchedResiduals.add(residual);
                }
                visibleResiduals = searchedResiduals;
            }
        }

        OwnTransfers.Snapshot transfers = cashOnly(request)
            ? OwnTransfers.Snapshot.EMPTY : OwnTransfers.snapshot(context);
        Accumulator accumulator = new Accumulator(context, request, null, transfers);
        for (Transaction transaction : visibleTransactions) accumulator.addTransaction(transaction);
        for (Residual residual : visibleResiduals) accumulator.addResidual(residual);
        return accumulator.result(true, true, visibleTransactions, visibleResiduals, null, null, null);
    }

    /** Explicitly named compatibility entry point; it is intentionally not the bounded path. */
    static Result readReference(Context context, Request request) throws Exception {
        return reference(context, request);
    }

    private static boolean inScope(Transaction transaction, Request request) {
        return HistoryActivity.inBankAccountScope(transaction, request.banks, request.accounts);
    }

    private static boolean matchesMovementFilter(Transaction transaction, Request request) {
        HistoryActivity.Filter filter = request.filter;
        if (filter.direction == HistoryActivity.DIR_DEPOSIT && transaction.amount <= 0) return false;
        if (filter.direction == HistoryActivity.DIR_WITHDRAWAL && transaction.amount >= 0) return false;
        if (filter.from == null && filter.to == null) return true;
        CalDate date = calendarDate(transaction.date, request.iran, dateCalendar());
        if (filter.from != null && date.compare(filter.from) < 0) return false;
        return filter.to == null || date.compare(filter.to) <= 0;
    }

    private static boolean matchesResidualFilter(Residual residual, Request request) {
        HistoryActivity.Filter filter = request.filter;
        if (filter.direction == HistoryActivity.DIR_DEPOSIT && residual.amount <= 0) return false;
        if (filter.direction == HistoryActivity.DIR_WITHDRAWAL && residual.amount >= 0) return false;
        if (filter.from == null && filter.to == null) return true;
        CalDate date = calendarDate(residual.toDate, request.iran, dateCalendar());
        if (filter.from != null && date.compare(filter.from) < 0) return false;
        return filter.to == null || date.compare(filter.to) <= 0;
    }

    private static List<Transaction> filterTags(MetadataStore.LookupSession metadata,
            List<Transaction> input, Collection<String> selected) throws Exception {
        if (selected == null || selected.isEmpty()) return new ArrayList<>(input);
        List<Transaction> out = new ArrayList<>();
        for (Transaction transaction : input) {
            if (matchesTags(metadata, transaction, selected)) out.add(transaction);
        }
        return out;
    }

    /** Session point lookups keep this prototype from materializing notes, reasons, channels, or tags. */
    private static boolean matchesTags(MetadataStore.LookupSession metadata, Transaction transaction,
            Collection<String> selected) throws Exception {
        if (selected == null || selected.isEmpty()) return true;
        List<String> actual = metadata.tags(BalanceData.noteKey(transaction));
        for (String wanted : selected) {
            boolean found = false;
            for (String tag : actual) {
                if (tag != null && wanted != null && tag.trim().equalsIgnoreCase(wanted.trim())) {
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }

    private static final class Matcher {
        private final Context context;
        private final MetadataStore.LookupSession metadata;
        private final Request request;
        private final List<String> tokens;
        private final boolean persian;
        private final boolean toman;
        private final String deposit;
        private final String withdrawal;
        private final String residualLabel;
        private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.US);

        Matcher(Context context, Request request, MetadataStore.LookupSession metadata) {
            this.context = context;
            this.request = request;
            this.metadata = metadata;
            this.tokens = HistoryActivity.searchTokens(request.searchQuery);
            this.persian = LocaleHelper.isPersian(context);
            this.toman = CurrencyHelper.CURRENCY_TOMAN.equals(CurrencyHelper.currency(context));
            this.deposit = context.getString(R.string.history_deposit);
            this.withdrawal = context.getString(R.string.history_withdrawal);
            this.residualLabel = context.getString(R.string.residual_label);
        }

        boolean empty() { return tokens.isEmpty(); }

        boolean matchesTransaction(Transaction transaction) throws Exception {
            if (tokens.isEmpty()) return true;
            String key = BalanceData.noteKey(transaction);
            String note = metadata.text(MetadataStore.NOTES, key);
            String reason = metadata.text(MetadataStore.REASONS, key);
            String channel = metadata.text(MetadataStore.CHANNELS, key);
            String merchant = metadata.text(MetadataStore.MERCHANTS, key);
            List<String> tags = metadata.tags(key);
            return matchesTransaction(transaction, note, reason, channel, merchant, tags);
        }

        /** Matches one bounded transaction batch with one indexed lookup per metadata kind. */
        void addMatchingTransactions(List<Transaction> transactions, Accumulator accumulator)
                throws Exception {
            if (transactions == null || transactions.isEmpty()) return;
            if (request.selectedTags.isEmpty() && tokens.isEmpty()) {
                // Scope, date and direction have already been applied; no metadata keys are needed.
                for (Transaction transaction : transactions) accumulator.addTransaction(transaction);
                return;
            }
            List<String> keys = new ArrayList<>(transactions.size());
            for (Transaction transaction : transactions) keys.add(BalanceData.noteKey(transaction));
            Map<String, List<String>> tags = metadata.tagsFor(keys);
            Map<String, String> notes = tokens.isEmpty() ? Collections.emptyMap()
                : metadata.texts(MetadataStore.NOTES, keys);
            Map<String, String> reasons = tokens.isEmpty() ? Collections.emptyMap()
                : metadata.texts(MetadataStore.REASONS, keys);
            Map<String, String> channels = tokens.isEmpty() ? Collections.emptyMap()
                : metadata.texts(MetadataStore.CHANNELS, keys);
            Map<String, String> merchants = tokens.isEmpty() ? Collections.emptyMap()
                : metadata.texts(MetadataStore.MERCHANTS, keys);
            for (Transaction transaction : transactions) {
                String key = BalanceData.noteKey(transaction);
                List<String> tagValues = tags.get(key);
                if (!matchesTags(tagValues, request.selectedTags)) continue;
                if (!matchesTransaction(transaction, notes.get(key), reasons.get(key),
                        channels.get(key), merchants.get(key), tagValues)) continue;
                accumulator.addTransaction(transaction);
            }
        }

        private boolean matchesTransaction(Transaction transaction, String note, String reason,
                String channel, String merchant, List<String> tags) {
            if (tokens.isEmpty()) return true;
            CalDate date = calendarDate(transaction.date, request.iran, dateCalendar());
            String haystack = HistoryActivity.transactionSearchText(transaction,
                BankRules.displayName(context, transaction.bank), note, reason,
                BankRules.reasonCaption(context, reason), channel,
                BankRules.channelCaption(context, channel),
                 HistoryActivity.transactionSearchAmount(context, toman, persian, transaction),
                 direction(transaction.amount), dateText(date), timeText(transaction.date),
                 CalDate.monthName(date.month, request.iran, persian), compactDate(date), tags,
                 merchant);
            return HistoryActivity.matchesTokens(haystack, tokens);
        }

        private boolean matchesTags(List<String> actual, Collection<String> selected) {
            if (selected == null || selected.isEmpty()) return true;
            for (String wanted : selected) {
                boolean found = false;
                if (actual != null) {
                    for (String tag : actual) {
                        if (tag != null && wanted != null
                                && tag.trim().equalsIgnoreCase(wanted.trim())) {
                            found = true;
                            break;
                        }
                    }
                }
                if (!found) return false;
            }
            return true;
        }

        boolean matchesResidual(Residual residual) throws Exception {
            if (tokens.isEmpty()) return true;
            CalDate date = calendarDate(residual.toDate, request.iran, dateCalendar());
            String note = metadata.text(MetadataStore.NOTES,
                BalanceData.residualNoteKey(residual));
            String haystack = HistoryActivity.residualSearchText(residual,
                BankRules.displayName(context, residual.bank),
                CurrencyHelper.amount(toman, persian, residual.amount), direction(residual.amount),
                residualLabel, dateText(date), clock.format(residual.toDate),
                CalDate.monthName(date.month, request.iran, persian), compactDate(date), note);
            return HistoryActivity.matchesTokens(haystack, tokens);
        }

        private String direction(long amount) {
            return amount > 0 ? deposit : amount < 0 ? withdrawal : null;
        }

        private String dateText(CalDate date) {
            if (persian) {
                return HistoryActivity.faDigits(date.day) + " "
                    + CalDate.monthName(date.month, request.iran, true) + " "
                    + HistoryActivity.faDigits(date.year);
            }
            return CalDate.monthName(date.month, request.iran, false) + " "
                + date.day + " " + date.year;
        }

        private String compactDate(CalDate date) {
            String value = date.year + "/" + date.month + "/" + date.day;
            return persian ? HistoryActivity.faDigitsString(value) : value;
        }

        private String timeText(long millis) {
            String value = clock.format(millis);
            return persian ? HistoryActivity.faDigitsString(value) : value;
        }
    }

    private static final class MutableStats {
        BigInteger deposits = BigInteger.ZERO;
        BigInteger withdrawals = BigInteger.ZERO;
        long movementCount;
        boolean hasCash;

        void add(BigInteger amount, boolean movement, boolean cash) {
            if (amount.signum() > 0) deposits = deposits.add(amount);
            else withdrawals = withdrawals.add(amount);
            if (movement) movementCount++;
            hasCash |= cash;
        }

        Stats freeze() {
            return new Stats(deposits, withdrawals, movementCount, hasCash);
        }

        Stats excluding(MutableStats excluded) {
            return new Stats(deposits.subtract(excluded.deposits),
                withdrawals.subtract(excluded.withdrawals),
                movementCount - excluded.movementCount, hasCash);
        }
    }

    private static final class MutableDay {
        final CalDate date;
        final MutableStats stats = new MutableStats();

        MutableDay(CalDate date) { this.date = date; }
    }

    private static final class MutableMonth {
        final int year;
        final int month;
        final MutableStats stats = new MutableStats();
        final TreeMap<Integer, MutableDay> days = new TreeMap<>(Collections.reverseOrder());

        MutableMonth(int year, int month) {
            this.year = year;
            this.month = month;
        }
    }

    private static final class MutableYear {
        final int year;
        final MutableStats stats = new MutableStats();
        final TreeMap<Integer, MutableMonth> months = new TreeMap<>(Collections.reverseOrder());

        MutableYear(int year) { this.year = year; }
    }

    private static final class Accumulator {
        final Context context;
        final Request request;
        HistoryTimeline.Builder timeline;
        final MutableStats allTime = new MutableStats();
        final MutableStats today = new MutableStats();
        final MutableStats month = new MutableStats();
        final MutableStats year = new MutableStats();
        final OwnTransfers.Snapshot transfers;
        final AdjustedTotals adjusted;
        final TreeMap<Integer, MutableYear> years = new TreeMap<>(Collections.reverseOrder());
        final CalDate todayDate;
        final TimeZone timeZone;
        final SearchSettings searchSettings;
        long transactionOrdinal;
        long residualOrdinal;
        long residualCount;

        Accumulator(Context context, Request request, HistoryTimeline.Builder timeline,
                OwnTransfers.Snapshot transfers) {
            this.context = context;
            this.request = request;
            this.timeline = timeline;
            this.transfers = transfers;
            this.adjusted = transfers.available && request.banks.isEmpty() && request.accounts.isEmpty()
                ? new AdjustedTotals() : null;
            this.todayDate = CalDate.today(request.iran);
            this.timeZone = TimeZone.getDefault();
            this.searchSettings = new SearchSettings(context);
        }

        void addTransaction(Transaction transaction) throws Exception {
            boolean cash = CashStore.isCash(transaction);
            BigInteger amount = BigInteger.valueOf(transaction.amount);
            CalDate date = add(transaction.date, amount, true, cash);
            if (adjusted != null && transfers.counterpart(transaction) != null) {
                adjusted.exclude(amount, date, todayDate, true);
            }
            if (timeline != null) {
                timeline.addTransaction(date.key(), transaction, transactionOrdinal);
                transactionOrdinal = nextOrdinal(transactionOrdinal);
            }
        }

        void addResidual(Residual residual) throws Exception {
            BigInteger amount = BigInteger.valueOf(residual.amount);
            CalDate date = add(residual.toDate, amount, false, false);
            residualCount++;
            if (adjusted != null) {
                adjusted.exclude(amount, date, todayDate, false);
                adjusted.unaccounted.add(amount, false, false);
            }
            if (timeline != null) {
                timeline.addResidual(date.key(), residual, residualOrdinal);
                residualOrdinal = nextOrdinal(residualOrdinal);
            }
        }

        private CalDate add(long dateMillis, BigInteger amount, boolean movement, boolean cash) {
            CalDate date = calendarDate(dateMillis, request.iran, dateCalendar());
            allTime.add(amount, movement, cash);
            if (date.sameDay(todayDate)) today.add(amount, movement, cash);
            if (date.year == todayDate.year && date.month == todayDate.month)
                month.add(amount, movement, cash);
            if (date.year == todayDate.year) year.add(amount, movement, cash);

            MutableYear yearGroup = years.get(date.year);
            if (yearGroup == null) {
                yearGroup = new MutableYear(date.year);
                years.put(date.year, yearGroup);
            }
            yearGroup.stats.add(amount, movement, cash);

            MutableMonth monthGroup = yearGroup.months.get(date.month);
            if (monthGroup == null) {
                monthGroup = new MutableMonth(date.year, date.month);
                yearGroup.months.put(date.month, monthGroup);
            }
            monthGroup.stats.add(amount, movement, cash);

            MutableDay dayGroup = monthGroup.days.get(date.day);
            if (dayGroup == null) {
                dayGroup = new MutableDay(date);
                monthGroup.days.put(date.day, dayGroup);
            }
            dayGroup.stats.add(amount, movement, cash);
            return date;
        }

        private long nextOrdinal(long ordinal) {
            return ordinal == Long.MAX_VALUE ? -1 : ordinal + 1;
        }

        Result result(boolean reference, boolean residualsComplete, List<Transaction> transactions,
                List<Residual> residuals, MetadataStore.LookupSession metadata, SeedPages seedPages,
                CancellationSignal cancel)
                throws Exception {
            HistoryTimeline snapshot = timeline == null ? null : timeline.finish();
            timeline = null;
            boolean transferred = false;
            try {
                List<YearSummary> yearResults = new ArrayList<>();
                LinkedHashMap<String, DaySummary> dayResults = new LinkedHashMap<>();
                for (MutableYear yearGroup : years.values()) {
                    List<MonthSummary> monthResults = new ArrayList<>();
                    for (MutableMonth monthGroup : yearGroup.months.values()) {
                        if (cancel != null) cancel.throwIfCanceled();
                        List<DaySummary> dayResultsForMonth = new ArrayList<>();
                        for (MutableDay dayGroup : monthGroup.days.values()) {
                            DaySummary day = new DaySummary(dayGroup.date, dayGroup.stats.freeze());
                            dayResultsForMonth.add(day);
                            dayResults.put(day.date.key(), day);
                        }
                        monthResults.add(new MonthSummary(monthGroup.year, monthGroup.month,
                            monthGroup.stats.freeze(), dayResultsForMonth));
                    }
                    yearResults.add(new YearSummary(yearGroup.year, yearGroup.stats.freeze(), monthResults));
                }

                LinkedHashMap<String, DayRows> rowResults = new LinkedHashMap<>();
                if (snapshot != null) {
                    Set<String> keys = seedPages == null ? request.requestedDayKeys
                        : seedPages.select(Collections.unmodifiableSet(dayResults.keySet()));
                    for (String key : keys) {
                        if (cancel != null) cancel.throwIfCanceled();
                        rowResults.put(key, fromPage(metadata, snapshot,
                            snapshot.firstPage(key, request.maxRowsPerDay), request.iran));
                    }
                }
                List<Transaction> visibleTx = transactions == null ? null
                    : Collections.unmodifiableList(new ArrayList<>(transactions));
                List<Residual> visibleResidual = residuals == null ? null
                    : Collections.unmodifiableList(new ArrayList<>(residuals));
                TransferSummary transferSummary = adjusted == null ? null : new TransferSummary(
                    allTime.excluding(adjusted.allTime), today.excluding(adjusted.today),
                    month.excluding(adjusted.month), year.excluding(adjusted.year),
                    adjusted.unaccounted.freeze());
                Result result = new Result(reference, residualsComplete, allTime.freeze(), today.freeze(),
                    month.freeze(), year.freeze(), transfers, transferSummary,
                    yearResults, dayResults, rowResults, visibleTx,
                    visibleResidual, residualCount, snapshot, request.iran,
                    reference ? null : new RevisionStamp(context, request.iran, todayDate, timeZone,
                        searchSettings));
                transferred = true;
                return result;
            } finally {
                if (!transferred && snapshot != null) snapshot.close();
            }
        }

        void close() throws Exception {
            if (timeline != null) {
                timeline.close();
                timeline = null;
            }
        }
    }

    private static final class AdjustedTotals {
        final MutableStats allTime = new MutableStats();
        final MutableStats today = new MutableStats();
        final MutableStats month = new MutableStats();
        final MutableStats year = new MutableStats();
        final MutableStats unaccounted = new MutableStats();

        void exclude(BigInteger amount, CalDate date, CalDate current, boolean movement) {
            allTime.add(amount, movement, false);
            if (date.sameDay(current)) today.add(amount, movement, false);
            if (date.year == current.year) {
                year.add(amount, movement, false);
                if (date.month == current.month) month.add(amount, movement, false);
            }
        }
    }

    /** Loads one timeline page and the metadata needed to render only that page. */
    /**
     * Reads one day's first page reusing the caller's metadata session. Paging a whole seed set
     * through one session matches the old in-result paging cost; opening a session per day
     * multiplies store opens by the day count.
     */
    static DayRows readPage(MetadataStore.LookupSession metadata, Result result, String dayKey,
            int pageSize) throws Exception {
        if (metadata == null) throw new NullPointerException("metadata");
        if (result == null) throw new NullPointerException("result");
        synchronized (result) {
            HistoryTimeline snapshot = result.timeline;
            if (snapshot == null) throw new IllegalStateException("history result is closed");
            return fromPage(metadata, snapshot, snapshot.firstPage(dayKey, pageSize),
                result.iranCalendar);
        }
    }

    static DayRows readPage(Context context, Result result, String dayKey,
            HistoryTimeline.CursorKey cursor, boolean previous, int pageSize) throws Exception {
        if (context == null) throw new NullPointerException("context");
        if (result == null) throw new NullPointerException("result");
        synchronized (BalanceData.class) {
            synchronized (result) {
                HistoryTimeline snapshot = result.timeline;
                if (snapshot == null) throw new IllegalStateException("history result is closed");
                HistoryTimeline.Page page;
                if (cursor == null) {
                    if (previous) throw new IllegalArgumentException("previous page needs a cursor");
                    page = snapshot.firstPage(dayKey, pageSize);
                } else if (previous) {
                    page = snapshot.previousPage(dayKey, cursor, pageSize);
                } else {
                    page = snapshot.nextPage(dayKey, cursor, pageSize);
                }
                try (MetadataStore.LookupSession metadata = MetadataStore.LookupSession.open(context)) {
                    return fromPage(metadata, snapshot, page, result.iranCalendar);
                }
            }
        }
    }

    private static DayRows fromPage(MetadataStore.LookupSession metadata, HistoryTimeline snapshot,
            HistoryTimeline.Page page, boolean iran) throws Exception {
        List<Row> rows = new ArrayList<>(page.entries.size());
        List<Transaction> transactions = new ArrayList<>();
        List<Residual> residuals = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        List<String> transactionKeys = new ArrayList<>();
        CalDate date = null;
        for (HistoryTimeline.Entry entry : page.entries) {
            if (date == null) date = calendarDate(entry.date, iran, dateCalendar());
            Row row = new Row(entry.date, entry.transaction, entry.residual, entry.tie);
            rows.add(row);
            if (entry.transaction != null) {
                transactions.add(entry.transaction);
                String key = BalanceData.noteKey(entry.transaction);
                keys.add(key);
                transactionKeys.add(key);
            } else {
                residuals.add(entry.residual);
                keys.add(BalanceData.residualNoteKey(entry.residual));
            }
        }
        // One indexed query per kind for the whole page instead of four store accesses per row.
        Map<String, String> notes = metadata.texts(MetadataStore.NOTES, keys);
        Map<String, String> reasons = metadata.texts(MetadataStore.REASONS, keys);
        Map<String, String> channels = metadata.texts(MetadataStore.CHANNELS, keys);
        Map<String, String> merchants = metadata.texts(MetadataStore.MERCHANTS, keys);
        // Residuals have notes but never tags. Keep the tag query transaction-only even if a
        // residual key happens to share the metadata store's shape with a movement key.
        Map<String, List<String>> tags = metadata.tagsFor(transactionKeys);
        Map<String, Metadata> pageMetadata = new LinkedHashMap<>();
        for (String key : keys) {
            if (!pageMetadata.containsKey(key)) {
                pageMetadata.put(key, new Metadata(notes.get(key), reasons.get(key),
                    channels.get(key), merchants.get(key),
                    tags.containsKey(key) ? tags.get(key) : Collections.emptyList()));
            }
        }
        return new DayRows(page.dayKey, date, rows, transactions, residuals, pageMetadata,
            page.hasPrevious, page.hasMore, page.first, page.last);
    }

    private static CalDate calendarDate(long millis, boolean iran, Calendar calendar) {
        calendar.setTimeInMillis(millis);
        return CalDate.fromGregorian(calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH), iran);
    }

    /** Reuses one calendar per reader worker. Creating a Calendar for every movement and residual
     * is a noticeable part of history loading on older devices. Locale and timezone are checked
     * between conversions so a device configuration change during a long pass still takes effect,
     * without resetting the calendar on every row when the platform returns equivalent timezone
     * instances. */
    private static final ThreadLocal<DateState> DATE_CAL = new ThreadLocal<DateState>() {
        @Override protected DateState initialValue() { return new DateState(); }
    };

    private static Calendar dateCalendar() {
        return DATE_CAL.get().calendar();
    }

    private static final class DateState {
        private Calendar calendar;
        private Locale locale;
        private java.util.TimeZone timeZone;

        Calendar calendar() {
            Locale currentLocale = Locale.getDefault();
            java.util.TimeZone currentZone = java.util.TimeZone.getDefault();
            if (calendar == null || !currentLocale.equals(locale)
                    || !sameTimeZone(currentZone, timeZone)) {
                calendar = Calendar.getInstance(currentLocale);
                calendar.setTimeZone(currentZone);
                locale = currentLocale;
                timeZone = currentZone;
            }
            return calendar;
        }

        private static boolean sameTimeZone(java.util.TimeZone first,
                java.util.TimeZone second) {
            return first != null && second != null
                && first.getID().equals(second.getID())
                && first.hasSameRules(second);
        }
    }

    private static List<String> immutableStrings(Collection<String> input) {
        if (input == null || input.isEmpty()) return Collections.emptyList();
        return Collections.unmodifiableList(new ArrayList<>(input));
    }

    private static Set<String> immutableSet(Collection<String> input) {
        if (input == null || input.isEmpty()) return Collections.emptySet();
        return Collections.unmodifiableSet(new LinkedHashSet<>(input));
    }
}
