package com.ashkanrafiee.balance;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.Manifest;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.AbstractCursor;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Telephony;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.LargeTest;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.lang.ref.Reference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Exercises both scans with a generated, read-only inbox independent of the device SMS store. */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class ScanMemoryStressTest {
    private static final String TAG = "ScanMemoryStress";
    private static final int MIN_MEMORY_ROWS = 5_000;
    private static final int DEFAULT_MEMORY_ROWS = 60_000;
    private static final long SAMPLE_INTERVAL_MS = 200;
    private static final long BASE_TIME = 1_700_000_000_000L;
    private static final long ROW_INTERVAL = 6 * 60_000L;
    private static final String BANK_SENDER = "BankMellat";
    private static final String OTHER_SENDER = "Synthetic test sender";
    private static final String TAIL_ACCOUNT = "9000000001";
    private static final String MAIN_ACCOUNT = "9000000002";
    private static final String LONG_PADDING = longPadding();
    private static final String[] COLUMNS = {
        Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms._ID
    };

    @Test public void mixedInboxKeepsTheAccountAtTheOldestTail() throws Exception {
        // IDs 1 and 2 are long movements after 5,000 newer rows in provider order.
        // Of the newer rows, multiples of 100 are movements and other multiples of 10 are notices.
        assertScans(Workload.MIXED, 5_000, 52);
    }

    @Test public void denseInboxKeepsAllMovements() throws Exception {
        assertScans(Workload.DENSE, 5_000, 5_000);
    }

    @Test public void scratchStoragePreservesRawTextAcrossOutOfOrderReads() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String purchase = "خريد اينترنتي: ۵٬۶۲۰٬۰۰۰\r\nحساب :\u202A01000000000001\u202C\r\nمانده:0";
        String notice = "Synthetic notice with supplementary text \uD83D\uDCB3\r\n";
        String malformed = "Synthetic message with lone surrogate \uD800 and \uDFFF";
        try (ScanMessageBodies bodies = new ScanMessageBodies(context, 100)) {
            ScanMessageBodies.Body inline = bodies.stage("tiny");
            ScanMessageBodies.Body first = bodies.stage(purchase);
            ScanMessageBodies.Body second = bodies.stage(notice);
            ScanMessageBodies.Body third = bodies.stage(malformed);
            assertEquals(notice, ScanMessageBodies.read(second));
            assertEquals(malformed, ScanMessageBodies.read(third));
            assertEquals("tiny", ScanMessageBodies.read(inline));
            assertEquals(purchase, ScanMessageBodies.read(first));
            assertEquals(notice, ScanMessageBodies.read(second));
        }
    }

    @Test public void unreadableScratchRowStopsFurtherReads() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try (ScanMessageBodies bodies = new ScanMessageBodies(context, 0)) {
            ScanMessageBodies.Body first = bodies.stage("Synthetic first row");
            ScanMessageBodies.Body second = bodies.stage("Synthetic second row");
            assertEquals("Synthetic first row", ScanMessageBodies.read(first));
            ScanMessageBodies.Body truncated = new ScanMessageBodies.Body(bodies, null,
                second.offset(), second.length() - 1, false);
            assertThrows(ScanMessageBodies.Failure.class, () -> ScanMessageBodies.read(truncated));
            assertThrows(ScanMessageBodies.Failure.class, () -> ScanMessageBodies.read(second));
            assertThrows(ScanMessageBodies.Failure.class, bodies::check);
        }
    }

    @LargeTest
    @Test public void sixtyThousandLongBankMessagesSurviveBothScans() throws Exception {
        Bundle arguments = InstrumentationRegistry.getArguments();
        assumeTrue("Enable with -e scanMemoryStress true", "true".equals(
            arguments.getString("scanMemoryStress")));
        int rows = memoryArgument(arguments.getString("scanMemoryRows"),
            "scanMemoryRows", DEFAULT_MEMORY_ROWS, MIN_MEMORY_ROWS, DEFAULT_MEMORY_ROWS);
        boolean sampleStacks = "true".equals(arguments.getString("scanMemoryStacks"));
        boolean reRead = "true".equals(arguments.getString("scanMemoryReRead"));
        int reserveMiB = memoryArgument(arguments.getString("scanMemoryReserveMiB"),
            "scanMemoryReserveMiB", 0, 0, 96);
        // Reproduce tighter Java heap headroom without changing the emulator-wide VM settings.
        byte[] reserve = reserveMiB == 0 ? null : new byte[reserveMiB * 1024 * 1024];
        Log.i(TAG, "LONG fixture: rows=" + rows + ", sampling interval=" + SAMPLE_INTERVAL_MS
            + " ms, stack sampling=" + sampleStacks + ", reserved heap MiB=" + reserveMiB
            + ", populated re-read=" + reRead);
        long started = SystemClock.elapsedRealtime();
        try {
            assertScans(Workload.LONG, rows, rows, rows, sampleStacks, reRead);
        } finally {
            Reference.reachabilityFence(reserve);
            Log.i(TAG, "LONG fixture total: " + (SystemClock.elapsedRealtime() - started) + " ms");
        }
    }

    private static int memoryArgument(String value, String name, int fallback, int min, int max) {
        if (value == null) return fallback;
        String error = name + " must be an integer from " + min + " to " + max;
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(error);
        }
        if (parsed < min || parsed > max) throw new IllegalArgumentException(error);
        return parsed;
    }

    @Test public void unavailableScratchStorageKeepsSavedDataAndCheckpoints() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        DataGeneration.clearForTests(context);
        BalanceData.reset(context, true);
        try {
            Context inbox = withInbox(context, new GeneratedInbox(Workload.MIXED));
            LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
            assertEquals(BalanceData.ScanOutcome.Status.SUCCESS,
                BalanceData.reReadBankMessages(inbox, balances, null).status);
            assertBalances(balances, 5_000);

            // A missing parent simulates inability to open scratch storage without filling the disk.
            Context unavailable = new ContextWrapper(withInbox(context,
                    new GeneratedInbox(Workload.LONG))) {
                @Override public File getCacheDir() {
                    return new File(context.getCacheDir(), "missing-scan-storage/subdirectory");
                }
            };
            assertEquals(BalanceData.ScanOutcome.Status.SCRATCH_ERROR,
                BalanceData.reReadBankMessages(unavailable, balances, null).status);
            assertEquals(BalanceData.ScanOutcome.Status.SCRATCH_ERROR,
                BalanceData.scanHistoryOutcome(unavailable, null).status);
            assertBalances(BalanceData.read(context), 5_000);
            assertEquals(52, TransactionStore.count(context));
            SharedPreferences prefs = context.getSharedPreferences(
                BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
            assertEquals(5_002, prefs.getLong(BalanceData.KEY_SCANNED_ID, 0));
            assertEquals(5_002, prefs.getLong(BalanceData.KEY_HISTORY_ID, 0));
        } finally {
            BalanceData.reset(context, true);
            DataGeneration.clearForTests(context);
        }
    }

    private static void assertScans(Workload workload, int latestMovement, int transactionCount)
            throws Exception {
        assertScans(workload, workload.rows, latestMovement, transactionCount, false, false);
    }

    private static void assertScans(Workload workload, int rows, int latestMovement,
            int transactionCount, boolean sampleStacks, boolean reRead) throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        DataGeneration.clearForTests(context);
        BalanceData.reset(context, true);
        try {
            GeneratedInbox generator = new GeneratedInbox(workload, rows);
            Context inbox = withInbox(context, generator);
            LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
            BalanceData.ScanOutcome balance = runScan(workload, ScanPhase.BALANCE, sampleStacks,
                () -> BalanceData.scanSmsOutcome(inbox, balances, null));
            assertEquals("balance scan", BalanceData.ScanOutcome.Status.SUCCESS, balance.status);
            assertBalances(balances, latestMovement);
            assertBalances(BalanceData.read(context), latestMovement);

            BalanceData.ScanOutcome history = runScan(workload, ScanPhase.HISTORY, sampleStacks,
                () -> BalanceData.scanHistoryOutcome(inbox, null));
            assertEquals("history scan", BalanceData.ScanOutcome.Status.SUCCESS, history.status);
            assertEquals("new transactions", transactionCount, history.changed);
            assertTransactionCount(context, workload, transactionCount, false);

            SharedPreferences prefs = context.getSharedPreferences(
                BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
            assertEquals("balance checkpoint", rows,
                prefs.getLong(BalanceData.KEY_SCANNED_ID, 0));
            assertEquals("history checkpoint", rows,
                prefs.getLong(BalanceData.KEY_HISTORY_ID, 0));
            if (workload == Workload.MIXED) {
                assertEquals("movements and bank notices retained once across both scans",
                    502, SourceStore.sourceCount(context));
            } else {
                long extraRow = ++generator.rowCount;
                assertEquals("follow-up balance scan", BalanceData.ScanOutcome.Status.SUCCESS,
                    runScan(workload, ScanPhase.FOLLOW_UP_BALANCE, sampleStacks,
                        () -> BalanceData.scanSmsOutcome(inbox, balances, null)).status);
                assertBalance(balances, MAIN_ACCOUNT, extraRow);
                assertEquals("follow-up history scan", BalanceData.ScanOutcome.Status.SUCCESS,
                    runScan(workload, ScanPhase.FOLLOW_UP_HISTORY, sampleStacks,
                        () -> BalanceData.scanHistoryOutcome(inbox, null)).status);
                assertTransactionCount(context, workload, transactionCount + 1L, true);
                if (reRead) {
                    // The follow-up is appended after the initial newest-first import.
                    Transaction oldest = transactionAt(context, transactionCount - 1L);
                    assertEquals(dateAt(1), oldest.date);
                    String note = "Keep the oldest payment note";
                    BalanceData.setNote(context, oldest, note);
                    assertEquals(note, BalanceData.getNote(context, oldest));
                    // Invalidate the same parser checkpoints a re-read does, timing each pass.
                    assertTrue(prefs.edit().remove(BalanceData.KEY_RULES_VERSION)
                        .remove(BalanceData.KEY_HISTORY_RULES_VERSION)
                        .remove(BalanceData.KEY_HISTORY_SCHEMA).commit());
                    assertTrue(runScan(workload, ScanPhase.RE_READ_BALANCE, sampleStacks,
                        () -> BalanceData.scanSmsOutcome(inbox, balances, null)).succeeded());
                    assertTrue(runScan(workload, ScanPhase.RE_READ_HISTORY, sampleStacks,
                        () -> BalanceData.scanHistoryOutcome(inbox, null)).succeeded());
                    assertBalances(BalanceData.read(context), (int) extraRow);
                    assertTransactionCount(context, workload, transactionCount + 1L, false);
                    Transaction retained = transactionAt(context, transactionCount);
                    assertEquals(oldest.date, retained.date);
                    assertEquals(oldest.amount, retained.amount);
                    assertEquals(note, BalanceData.getNote(context, retained));
                    assertEquals(extraRow, prefs.getLong(BalanceData.KEY_SCANNED_ID, 0));
                    assertEquals(extraRow, prefs.getLong(BalanceData.KEY_HISTORY_ID, 0));
                    assertEquals(BalanceData.historyRulesVersion(),
                        prefs.getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
                }
            }
        } finally {
            BalanceData.reset(context, true);
            DataGeneration.clearForTests(context);
        }
    }

    private static void assertTransactionCount(Context context, Workload workload, long expected,
            boolean appended) throws Exception {
        if (workload == Workload.LONG) {
            // Don't add an extra full decryption pass to each timed stress fixture.
            assertEquals("persisted transactions", expected, TransactionStore.estimateCount(context));
            long newestOrdinal = appended ? expected - 1 : 0;
            assertEquals(dateAt(expected), transactionAt(context, newestOrdinal).date);
        } else {
            assertEquals("persisted transactions", expected, TransactionStore.count(context));
        }
    }

    private static Transaction transactionAt(Context context, long ordinal) throws Exception {
        TransactionStore.Page page = TransactionStore.page(context, ordinal - 1, 1);
        assertNotNull(page);
        assertEquals(1, page.rows.size());
        return page.rows.get(0);
    }

    private enum ScanPhase {
        BALANCE("balance scan", true), HISTORY("history scan", true),
        FOLLOW_UP_BALANCE("follow-up balance scan", false),
        FOLLOW_UP_HISTORY("follow-up history scan", false),
        RE_READ_BALANCE("populated balance re-read", false),
        RE_READ_HISTORY("populated history re-read", false);

        final String label;
        final boolean initial;

        ScanPhase(String label, boolean initial) {
            this.label = label;
            this.initial = initial;
        }
    }

    private static BalanceData.ScanOutcome runScan(Workload workload, ScanPhase phase,
            boolean sampleStacks, Supplier<BalanceData.ScanOutcome> scan) throws InterruptedException {
        String label = workload + " " + phase.label;
        if (workload == Workload.LONG) {
            try (ScanProfile profile = new ScanProfile(label, sampleStacks)) {
                BalanceData.ScanOutcome outcome = scan.get();
                profile.status = outcome.status;
                return outcome;
            }
        }
        if (!phase.initial) return scan.get();
        long started = SystemClock.elapsedRealtime();
        BalanceData.ScanOutcome outcome = scan.get();
        Log.i(TAG, label + ": " + outcome.status
            + " in " + (SystemClock.elapsedRealtime() - started) + " ms");
        return outcome;
    }

    /** Measures process Java heap use and, optionally, the synchronous scan thread's stack. */
    private static final class ScanProfile implements AutoCloseable {
        private static final String SCANNER = BalanceData.class.getName();
        private static final String APP_PACKAGE = "com.ashkanrafiee.balance.";
        private static final int HOT_FRAME_LIMIT = 8;

        private final String label;
        private final CountDownLatch finished = new CountDownLatch(1);
        private final Thread sampler;
        private final Map<String, Integer> stackCounts = new HashMap<>();
        private final boolean sampleStacks;
        private final long started;
        private final long startingHeapBytes;
        private long peakHeapBytes;
        private int stackSamples;
        private BalanceData.ScanOutcome.Status status;

        ScanProfile(String label, boolean sampleStacks) {
            this.label = label;
            this.sampleStacks = sampleStacks;
            Log.i(TAG, label + " started");
            Thread scanThread = Thread.currentThread();
            sampler = new Thread(() -> sample(scanThread), "scan-memory-sampler");
            sampler.setDaemon(true);
            startingHeapBytes = usedJavaHeapBytes();
            peakHeapBytes = startingHeapBytes;
            started = SystemClock.elapsedRealtime();
            sampler.start();
        }

        private void sample(Thread scanThread) {
            try {
                while (!finished.await(SAMPLE_INTERVAL_MS, TimeUnit.MILLISECONDS)) {
                    peakHeapBytes = Math.max(peakHeapBytes, usedJavaHeapBytes());
                    if (sampleStacks) recordStack(scanThread.getStackTrace());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private void recordStack(StackTraceElement[] stack) {
            StackTraceElement appFrame = null;
            for (StackTraceElement frame : stack) {
                String className = frame.getClassName();
                if (appFrame == null && className.startsWith(APP_PACKAGE)) appFrame = frame;
                if (className.equals(SCANNER) && ("scanSmsOutcome".equals(frame.getMethodName())
                        || "scanHistoryOutcome".equals(frame.getMethodName()))) {
                    // Pair a library/native leaf with its closest app caller. Store names only.
                    String key = frameName(stack[0]);
                    if (appFrame != stack[0]) key += " <- " + frameName(appFrame);
                    stackCounts.merge(key, 1, Integer::sum);
                    stackSamples++;
                    return;
                }
            }
        }

        private static String frameName(StackTraceElement frame) {
            return frame.getClassName() + "." + frame.getMethodName();
        }

        private static long usedJavaHeapBytes() {
            Runtime runtime = Runtime.getRuntime();
            return runtime.totalMemory() - runtime.freeMemory();
        }

        @Override public void close() throws InterruptedException {
            long elapsed = SystemClock.elapsedRealtime() - started;
            long endingHeapBytes = usedJavaHeapBytes();
            finished.countDown();
            sampler.join();
            Log.i(TAG, label + ": " + (status == null ? "threw" : status) + " in " + elapsed
                + " ms; Java heap start=" + startingHeapBytes + " bytes, sampled peak="
                + Math.max(peakHeapBytes, endingHeapBytes) + " bytes");
            if (!sampleStacks) return;
            Log.i(TAG, label + ": " + stackSamples + " scan stack samples");
            stackCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                    .thenComparing(Map.Entry.comparingByKey()))
                .limit(HOT_FRAME_LIMIT)
                .forEach(entry -> Log.i(TAG, label + " hot frame: " + entry.getValue()
                    + "/" + stackSamples + " " + entry.getKey()));
        }
    }

    private static void assertBalances(Map<String, Bank> balances, int latestMovement) {
        assertEquals(2, balances.size());
        assertBalance(balances, TAIL_ACCOUNT, 1);
        assertBalance(balances, MAIN_ACCOUNT, latestMovement);
    }

    private static void assertBalance(Map<String, Bank> balances, String account, long rowId) {
        Bank bank = balances.get("Mellat|" + account);
        assertNotNull("missing account " + account, bank);
        assertEquals(account, bank.account);
        assertEquals(balanceAt(rowId), bank.amount);
        assertEquals(dateAt(rowId), bank.date);
    }

    private static long dateAt(long rowId) {
        return BASE_TIME + rowId * ROW_INTERVAL;
    }

    private static long balanceAt(long rowId) {
        return 10_000_000L - rowId * 100;
    }

    private static String longPadding() {
        char[] padding = new char[1_800];
        Arrays.fill(padding, 'آ');
        padding[padding.length - 1] = '\n';
        return new String(padding);
    }

    private enum Workload {
        MIXED(5_002), DENSE(5_000), LONG(DEFAULT_MEMORY_ROWS);

        final int rows;

        Workload(int rows) {
            this.rows = rows;
        }

        String sender(long rowId) {
            return this == MIXED && rowId > 2 && rowId % 10 != 0 ? OTHER_SENDER : BANK_SENDER;
        }

        String body(long rowId) {
            if (this == MIXED && rowId > 2 && rowId % 100 != 0)
                return "Synthetic notice " + rowId;
            String account = rowId == 1 ? TAIL_ACCOUNT : MAIN_ACCOUNT;
            String padding = this == LONG || (this == MIXED && rowId <= 2) ? LONG_PADDING : "";
            return "حساب" + account + "\nبرداشت100\n" + padding + "مانده " + balanceAt(rowId);
        }
    }

    private static Context withInbox(Context context, GeneratedInbox provider) {
        ProviderInfo info = new ProviderInfo();
        info.authority = "sms";
        provider.attachInfo(context, info);
        ContentResolver resolver = ContentResolver.wrap(provider);
        return new ContextWrapper(context) {
            @Override public ContentResolver getContentResolver() {
                return resolver;
            }

            @Override public int checkSelfPermission(String permission) {
                return Manifest.permission.READ_SMS.equals(permission)
                    ? PackageManager.PERMISSION_GRANTED : super.checkSelfPermission(permission);
            }
        };
    }

    private static final class GeneratedInbox extends ContentProvider {
        private final Workload workload;
        private int rowCount;

        GeneratedInbox(Workload workload) {
            this(workload, workload.rows);
        }

        GeneratedInbox(Workload workload, int rowCount) {
            this.workload = workload;
            this.rowCount = rowCount;
        }

        @Override public boolean onCreate() {
            return true;
        }

        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args,
                String order) {
            assertEquals(Telephony.Sms.Inbox.CONTENT_URI, uri);
            assertArrayEquals(COLUMNS, projection);
            assertEquals(Telephony.Sms.DATE + " DESC, " + Telephony.Sms._ID + " DESC", order);
            int newest = rowCount;
            int count = newest - excludedRows(args, newest);
            return new AbstractCursor() {
                @Override public int getCount() { return count; }
                @Override public String[] getColumnNames() { return COLUMNS; }

                // There is no backing row list or CursorWindow. Even the long bodies are only
                // constructed when the scanner reads the body column of the current row.
                @Override public String getString(int column) {
                    switch (column) {
                        case 0: return workload.sender(rowId());
                        case 1: return workload.body(rowId());
                        default: return Long.toString(getLong(column));
                    }
                }

                @Override public long getLong(int column) {
                    switch (column) {
                        case 2: return dateAt(rowId());
                        case 3: return rowId();
                        default: throw new IllegalArgumentException("Not a numeric column: " + column);
                    }
                }

                private int rowId() {
                    checkPosition();
                    return newest - getPosition();
                }

                @Override public short getShort(int column) { return (short) getLong(column); }
                @Override public int getInt(int column) { return (int) getLong(column); }
                @Override public float getFloat(int column) { return getLong(column); }
                @Override public double getDouble(int column) { return getLong(column); }
                @Override public boolean isNull(int column) { return false; }
                @Override public int getType(int column) {
                    return column < 2 ? Cursor.FIELD_TYPE_STRING : Cursor.FIELD_TYPE_INTEGER;
                }
            };
        }

        private int excludedRows(String[] args, int newest) {
            if (args == null) return 0;
            // Match the inbox's (date, _id) checkpoint without walking the generated rows.
            long date = Long.parseLong(args[0]);
            long idAtDate = Math.floorDiv(date - BASE_TIME, ROW_INTERVAL);
            if (dateAt(idAtDate) == date && idAtDate > Long.parseLong(args[2])) idAtDate--;
            return (int) Math.max(0, Math.min(newest, idAtDate));
        }

        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
        @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
            throw new UnsupportedOperationException();
        }
    }
}
