package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.provider.Telephony;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.InputStream;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Systematic history-scan tests against the real SMS provider (instrumented, no UI).
 *
 * Every test starts from a clean inbox + clean prefs, so both the full-scan (history watermark 0)
 * and incremental-scan states are fully deterministic. Messages are seeded with explicit dates
 * through the com.ashkanrafiee.smsinject helper app, exactly like {@link BalanceScanTest}.
 */
@RunWith(AndroidJUnit4.class)
public class HistoryScanTest {

    private static final long T = 1_000_000_000L;

    private static final String TEJARAT_WITHDRAWAL =
        "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A* \n"
        + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
        + "\u0628\u0631\u062F\u0627\u0634\u062A: 490,098,000 \u0631\u06CC\u0627\u0644 \n"
        + "\u0627\u0632 \u0637\u0631\u06CC\u0642: \u0633\u0627\u0645\u0627\u0646\u0647 \u067E\u0644 (\u067E\u0631\u062F\u0627\u062E\u062A \u0644\u062D\u0638\u0647 \u0627\u06CC)  \n"
        + "\u0645\u0627\u0646\u062F\u0647: 8,465,016 \u0631\u06CC\u0627\u0644 \n"
        + "1405/06/07\n20:16";
    private static final String TEJARAT_DEPOSIT =
        "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A* \n"
        + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
        + "\u0648\u0627\u0631\u06CC\u0632: 805,000,000 \u0631\u06CC\u0627\u0644 \n"
        + "\u0627\u0632 \u0637\u0631\u06CC\u0642: \u0633\u0627\u0645\u0627\u0646\u0647 \u067E\u0644 (\u067E\u0631\u062F\u0627\u062E\u062A \u0644\u062D\u0638\u0647 \u0627\u06CC)  \n"
        + "\u0645\u0627\u0646\u062F\u0647: 2,533,435,016 \u0631\u06CC\u0627\u0644 \n"
        + "1405/06/06\n00:08";
    /** The movement the app was never told about in time: 2,034,872,000 out on the 7th, leaving
     *  498,563,016 — precisely where the deposit and the withdrawal below say it must be. */
    private static final String TEJARAT_LATE_MOVEMENT =
        "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A* \n"
        + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
        + "\u0628\u0631\u062F\u0627\u0634\u062A: 2,034,872,000 \u0631\u06CC\u0627\u0644 \n"
        + "\u0645\u0627\u0646\u062F\u0647: 498,563,016 \u0631\u06CC\u0627\u0644 \n"
        + "1405/06/07\n12:00";
    /** The same shape and the same old date, but a different amount and so a balance that does not
     *  follow from the known movements. Well-formed, and still no reason to trust it. */
    private static final String TEJARAT_MISCOUNTED_LATE_MOVEMENT =
        "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A* \n"
        + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
        + "\u0628\u0631\u062F\u0627\u0634\u062A: 700,000,000 \u0631\u06CC\u0627\u0644 \n"
        + "\u0645\u0627\u0646\u062F\u0647: 1,833,435,016 \u0631\u06CC\u0627\u0644 \n"
        + "1405/06/07\n12:00";
    private static final String BLU_WITHDRAWAL =
        "\u0628\u0644\u0648\n"
        + "\u0628\u0631\u062F\u0627\u0634\u062A \u067E\u0648\u0644\n"
        + "\u0627\u0634\u06A9\u0627\u0646 \u0639\u0632\u06CC\u0632\u060C 400,000 \u0631\u06CC\u0627\u0644 \u0627\u0632 \u062D\u0633\u0627\u0628 \u0634\u0645\u0627 \u067E\u0631\u06CC\u062F.\n"
        + "\u0645\u0648\u062C\u0648\u062F\u06CC: 12,345,683 \u0631\u06CC\u0627\u0644\n"
        + "\u06F2\u06F3:\u06F2\u06F8\n"
        + "\u06F1\u06F4\u06F0\u06F5.\u06F0\u06F6.\u06F1\u06F5";
    private static final String PARSIAN_WITHDRAWAL =
        "30101234567890\n"
        + "\u0645\u0628\u0644\u063A:500,000-\n"
        + "\u0645\u0627\u0646\u062F\u0647:7,533,540\n"
        + "05/26\n08:22";
    private static final String RESALAT_WITHDRAWAL_1 =
        "-200,000,000  \n"
        + "06/22_20:37 \n"
        + "\u0645\u0627\u0646\u062F\u0647: 2,279,545,033";
    private static final String RESALAT_WITHDRAWAL_2 =
        "-40,000  \n"
        + "06/22_20:37 \n"
        + "\u0645\u0627\u0646\u062F\u0647: 2,279,505,033";
    private static final String MELLAT_TRANSFER =
        "\u0628\u0631\u062F\u0627\u0634\u062A100,000,000 \u0645\u0627\u0646\u062F\u0647 77,222,945";
    private static final String MELLAT_FEE =
        "\u0628\u0631\u062F\u0627\u0634\u062A10,000 \u0645\u0627\u0646\u062F\u0647 177,222,945";
    private static final String MELLAT_DELTA =
        "\u067E\u0631\u062F\u0627\u062E\u062A \u0627\u0646\u062C\u0627\u0645 \u0634\u062F\u060C \u0645\u0627\u0646\u062F\u0647 \u062D\u0633\u0627\u0628: 72,222,945";
    private static final String MELLAT_SENDER = "+9815560001";
    private static final String MELLAT_OPENING_BALANCE = "مانده حساب: 1,000";
    private static final String MELLI_ACCT_TRANSFER =
        "\u0627\u0646\u062A\u0642\u0627\u0644\u06CC:100,000,000-\n"
        + "\u062D\u0633\u0627\u0628:10001\n"
        + "\u0645\u0627\u0646\u062F\u0647:77,222,945\n"
        + "0620-21:16";
    private static final String MELLI_ACCT_FEE =
        "\u06A9\u0627\u0631\u0645\u0632\u062F:10,000-\n"
        + "\u062D\u0633\u0627\u0628:10001\n"
        + "\u0645\u0627\u0646\u062F\u0647:177,222,945\n"
        + "0620-21:17";

    private Context ctx;
    private boolean shellIdentityAdopted;

    @Before public void setUp() throws Exception {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        BalanceData.reset(ctx, true);
        InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .grantRuntimePermission(ctx.getPackageName(), android.Manifest.permission.READ_SMS);
        assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED, ctx.getPackageManager()
                .checkPermission(android.Manifest.permission.READ_SMS, ctx.getPackageName()));
        InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .adoptShellPermissionIdentity(android.Manifest.permission.READ_SMS);
        shellIdentityAdopted = true;
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit().clear().commit();
        ctx.getSharedPreferences(BalanceData.PREFS_DATA, Context.MODE_PRIVATE).edit().clear().commit();
        clearInbox();
    }

    @After public void tearDown() throws Exception {
        try {
            if (shellIdentityAdopted) clearInbox();
        } finally {
            if (shellIdentityAdopted) InstrumentationRegistry.getInstrumentation().getUiAutomation()
                    .dropShellPermissionIdentity();
        }
    }

    private void exec(String cmd) throws Exception {
        android.os.ParcelFileDescriptor pfd = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().executeShellCommand(cmd);
        try (InputStream is = new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
            byte[] buf = new byte[2048];
            while (is.read(buf) >= 0) { }
        }
    }

    private void clearInbox() throws Exception {
        // Broadcast to the injector's receiver rather than launching its activity: a receiver has no
        // window/launch lifecycle to race with the next seed under test-suite load.
        exec("am broadcast -n com.ashkanrafiee.smsinject/.SeedReceiver -a com.ashkanrafiee.smsinject.CLEAR");
        // Clearing is async across processes: wait until the inbox is actually empty so the next
        // test never sees a leftover row, regardless of device load.
        long deadline = android.os.SystemClock.elapsedRealtime() + 45_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try (android.database.Cursor c = ctx.getContentResolver().query(
                    android.provider.Telephony.Sms.Inbox.CONTENT_URI,
                    new String[]{android.provider.Telephony.Sms._ID}, null, null, null)) {
                if (c != null && !c.moveToFirst()) return;
            }
            Thread.sleep(150);
        }
        fail("SMS inbox did not clear in time");
    }

    private void seed(String sender, String body, long base) throws Exception {
        String b64 = android.util.Base64.encodeToString(
                body.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        exec("am broadcast -n com.ashkanrafiee.smsinject/.SeedReceiver -a com.ashkanrafiee.smsinject.SEED"
                + " -e sender " + sender + " -e body64 " + b64 + " -e base " + base);
        awaitSms(sender, body, base);
    }

    private void seedMany(String sender, String body, int count, long base) throws Exception {
        String b64 = android.util.Base64.encodeToString(
                body.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        exec("am broadcast -n com.ashkanrafiee.smsinject/.SeedReceiver -a com.ashkanrafiee.smsinject.SEED"
                + " -e sender " + sender + " -e body64 " + b64 + " -e count " + count
                + " -e base " + base + " -e step 100");
        awaitRows(sender, body, count);
    }

    /** Polls the real inbox until the exact seeded message is visible, so that the scan that follows
     *  in the same test is deterministic even when the system is slow. */
    private void awaitSms(String sender, String body, long arrival) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 45_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try (android.database.Cursor c = ctx.getContentResolver().query(
                    android.provider.Telephony.Sms.Inbox.CONTENT_URI,
                    new String[]{android.provider.Telephony.Sms.ADDRESS, android.provider.Telephony.Sms.BODY,
                        android.provider.Telephony.Sms.DATE},
                    null, null, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        if (sender.equals(c.getString(0)) && body.equals(c.getString(1))
                                && arrival == c.getLong(2)) return;
                    }
                }
            }
            Thread.sleep(150);
        }
        fail("seeded SMS did not arrive in time: sender=" + sender + " date=" + arrival);
    }

    /** Waits until at least {@code count} rows with the given sender and body are in the inbox,
     *  for scenarios where several identical copies of one message are delivered. */
    private void awaitRows(String sender, String body, int count) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 45_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            try (android.database.Cursor c = ctx.getContentResolver().query(
                    android.provider.Telephony.Sms.Inbox.CONTENT_URI,
                    new String[]{android.provider.Telephony.Sms.ADDRESS, android.provider.Telephony.Sms.BODY},
                    null, null, null)) {
                int found = 0;
                if (c != null) {
                    while (c.moveToNext()) {
                        if (sender.equals(c.getString(0)) && body.equals(c.getString(1))) found++;
                    }
                }
                if (found >= count) return;
            }
            Thread.sleep(150);
        }
        fail("fewer than " + count + " copies of the seeded message arrived: sender=" + sender);
    }

    // Hide one uniquely dated fixture row from scans while keeping every other SMS and its row ID.
    private Context withoutInboxArrival(long arrival) {
        ContentProvider provider = new ContentProvider() {
            @Override public boolean onCreate() { return true; }

            @Override public Cursor query(Uri uri, String[] projection, String selection,
                    String[] args, String order) {
                String visible = Telephony.Sms.DATE + " <> ?";
                if (selection != null) visible = "(" + selection + ") AND " + visible;
                String[] visibleArgs = args == null ? new String[1] : Arrays.copyOf(args, args.length + 1);
                visibleArgs[visibleArgs.length - 1] = Long.toString(arrival);
                return ctx.getContentResolver().query(uri, projection, visible, visibleArgs, order);
            }

            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) {
                throw new UnsupportedOperationException();
            }
            @Override public int delete(Uri uri, String selection, String[] args) {
                throw new UnsupportedOperationException();
            }
            @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
                throw new UnsupportedOperationException();
            }
        };
        ProviderInfo info = new ProviderInfo();
        info.authority = "sms";
        provider.attachInfo(ctx, info);
        ContentResolver resolver = ContentResolver.wrap(provider);
        return new ContextWrapper(ctx) {
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
    }

    private int amountsOf(List<Transaction> txs, long amount) {
        int n = 0;
        for (Transaction t : txs) if (t.amount == amount) n++;
        return n;
    }

    private Transaction transactionOfAmount(List<Transaction> txs, long amount) {
        Transaction found = null;
        for (Transaction transaction : txs) {
            if (transaction.amount != amount) continue;
            assertNull("the fixture must identify exactly one movement of " + amount, found);
            found = transaction;
        }
        assertNotNull("expected the movement of " + amount, found);
        return found;
    }

    @Test public void authorizationOtp_attachesMerchantOnlyToSettledWithdrawal() throws Exception {
        long base = System.currentTimeMillis() - 60_000L;
        Calendar clock = Calendar.getInstance();
        clock.setTimeInMillis(base);
        String time = String.format(Locale.US, "%02d:%02d", clock.get(Calendar.HOUR_OF_DAY),
            clock.get(Calendar.MINUTE));
        String confirmation = "123.456.78901234.5\n-45,500,000\n" + time
            + "\nمانده: 123,456,789";
        String otp = "پاسارگاد\nخرید\nفروشگاه نمونه\nمبلغ:45,500,000\nرمز: 72552\n" + time;

        seed("B.Pasargad", confirmation, base);
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertTrue(BalanceData.readMerchants(ctx).isEmpty());

        seed("B.Pasargad", otp, base + 2_000L);
        assertEquals(0, BalanceData.scanHistory(ctx));
        List<Transaction> transactions = BalanceData.readTransactions(ctx);
        assertEquals(1, transactions.size());
        assertEquals("فروشگاه نمونه",
            BalanceData.readMerchants(ctx).get(BalanceData.noteKey(transactions.get(0))));
    }

    @Test public void clocklessMellatAuthorization_usesArrivalWindowOnly() throws Exception {
        long base = System.currentTimeMillis() - 60_000L;
        String confirmation = "برداشت45,500 مانده 900,000";
        String otp = "بانک ملت\nخرید\nفروشگاه نمونه\nمبلغ:45,500\nرمز:12345";

        seed("Mellat", confirmation, base);
        assertEquals(1, BalanceData.scanHistory(ctx));
        seed("Mellat", otp, base + 2_000L);
        assertEquals(0, BalanceData.scanHistory(ctx));
        List<Transaction> transactions = BalanceData.readTransactions(ctx);
        assertEquals(1, transactions.size());
        assertEquals("فروشگاه نمونه",
            BalanceData.readMerchants(ctx).get(BalanceData.noteKey(transactions.get(0))));
    }

    @SdkSuppress(minSdkVersion = 37)
    @Test public void refreshRecoversPreviouslyHiddenAuthorizationBehindWatermark() throws Exception {
        long settlement = System.currentTimeMillis() - 2 * 60 * 60_000L;
        long authorization = settlement - 30_000L;
        seed("Mellat", "برداشت45,500 مانده 900,000", settlement);
        assertTrue(BalanceData.scanSmsOutcome(ctx, BalanceData.read(ctx), null).succeeded());
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(settlement, historyWatermark());
        assertTrue(BalanceData.readMerchants(ctx).isEmpty());
        assertEquals(900_000L, BalanceData.read(ctx).get("Mellat").amount);

        // Android 17 can reveal an OTP after settlement while retaining its original arrival date.
        seed("Mellat", "بانک ملت\nخرید\nفروشگاه نمونه\nمبلغ:45,500\nرمز:12345", authorization);
        for (int refresh = 0; refresh < 2; refresh++) {
            assertTrue(BalanceData.scanSmsOutcome(ctx, BalanceData.read(ctx), null).succeeded());
            assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
            String mode = refresh == 0 ? "FULL" : "INCREMENTAL";
            String results = ScanSupportDetails.savedResults(ctx);
            assertTrue(results, results.contains("Latest Balance: result=SUCCESS, mode=" + mode));
            assertTrue(results, results.contains("Latest History: result=SUCCESS, mode=" + mode));
            List<Transaction> transactions = BalanceData.readTransactions(ctx);
            assertEquals(1, transactions.size());
            Transaction withdrawal = transactions.get(0);
            assertEquals(-45_500L, withdrawal.amount);
            assertEquals(Long.valueOf(900_000L), withdrawal.balance);
            assertEquals("فروشگاه نمونه",
                BalanceData.readMerchants(ctx).get(BalanceData.noteKey(withdrawal)));
            Bank snapshot = BalanceData.read(ctx).get("Mellat");
            assertNotNull(snapshot);
            assertEquals(900_000L, snapshot.amount);
            assertEquals(settlement, snapshot.date);
        }
    }

    @SdkSuppress(minSdkVersion = 37)
    @Test public void recentBankSms_recoversHiddenRowWhenNextScanIsDaysLater() throws Exception {
        long settlement = persian(1404, 8, 26, 16, 40);
        long authorization = settlement - 30_000L;
        seed("Mellat", "بانک ملت\nخرید\nفروشگاه نمونه\nمبلغ:45,500\nرمز:12345", authorization);
        seed("Mellat", "برداشت45,500 مانده 900,000", settlement);
        Context hidden = withoutInboxArrival(authorization);
        assertEquals(1, BalanceData.scanHistory(hidden));
        assertEquals(settlement, historyWatermark());
        long id = prefs().getLong(BalanceData.KEY_HISTORY_ID, 0);
        assertTrue(id > 0);

        // Recreate the checkpoint as if the first scan ran one minute after settlement.
        long firstScan = settlement + 60_000L;
        RecentBankSms first = new RecentBankSms(BalanceData.KEY_HISTORY_ID, firstScan);
        first.record(settlement, id);
        SharedPreferences.Editor editor = prefs().edit();
        first.save(editor);
        assertTrue(editor.commit());

        long nextScan = firstScan + 3 * 24 * 60 * 60_000L;
        RecentBankSms next = new RecentBankSms(BalanceData.KEY_HISTORY_ID, nextScan);
        assertFalse(next.needsRebuild(hidden, prefs(), settlement, id));
        assertTrue(next.needsRebuild(ctx, prefs(), settlement, id));
    }

    @Test public void clocklessAuthorizationPrefersCurrentParseOverHigherOldRevision() throws Exception {
        int currentRevision = BalanceData.historyRulesVersion();
        String confirmation = "برداشت45,500 مانده 900,000";
        Transaction corrected = BalanceData.parseMovement("Mellat", "Mellat", confirmation, T, false, 0);
        assertNotNull(corrected);
        Transaction obsolete = new Transaction(corrected.bank, corrected.account, corrected.date,
            -60_000L, corrected.balance, corrected.sig, corrected.content);
        SourceStore.Source settlement = SourceStore.capture(ctx, "Mellat", confirmation, T, currentRevision);
        assertNotNull(settlement);
        assertTrue(SourceStore.observeTransaction(ctx, settlement, Integer.MAX_VALUE, obsolete));
        assertTrue(SourceStore.observeTransaction(ctx, settlement, currentRevision, corrected));
        assertNotNull(SourceStore.capture(ctx, "Mellat",
            "بانک ملت\nخرید\nفروشگاه نمونه\nمبلغ:45,500\nرمز:12345", T + 2000, currentRevision));
        assertTrue(BalanceData.writeTransactions(ctx, Collections.singletonList(corrected)));
        assertTrue(prefs().edit().putBoolean(BalanceData.KEY_MERCHANT_EVIDENCE_PENDING, true).commit());

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        assertEquals("فروشگاه نمونه", BalanceData.readMerchants(ctx).get(BalanceData.noteKey(corrected)));
    }

    @Test public void mehrAuthorization_matchesSourceArrivalToSettlementArrival() throws Exception {
        long base = System.currentTimeMillis() - 60_000L;
        Transaction transaction = new Transaction("Mehr", "account", base, -45_500L,
            900_000L, "synthetic-sig", "synthetic-content");
        BalanceData.writeTransactions(ctx, Collections.singletonList(transaction));
        SourceStore.Source settlement = SourceStore.capture(ctx, "B.QMEHRIRAN",
            "account\n45,500-\n1405/6/29-20:30\nمانده:900,000", base, BankRules.VERSION);
        assertNotNull(settlement);
        assertTrue(SourceStore.observeTransaction(ctx, settlement, BankRules.VERSION, transaction));
        SourceStore.Source authorization = SourceStore.capture(ctx, "B.QMEHRIRAN",
            "خريد\nفروشگاه نمونه\n45,500 ريال\nرمز 123456\n"
                + "@bank.example #123456\nاعتبار 20:00:00", base + 2 * 60_000L,
            BankRules.VERSION);
        assertNotNull(authorization);
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(BalanceData.KEY_MERCHANT_EVIDENCE_PENDING, true).commit();

        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals("فروشگاه نمونه", BalanceData.readMerchants(ctx).get(
            BalanceData.noteKey(transaction)));
    }

    @Test public void clockedAuthorization_canEnrichLegacyTransactionWithoutFingerprint() throws Exception {
        long base = System.currentTimeMillis() - 60_000L;
        Calendar clock = Calendar.getInstance();
        clock.setTimeInMillis(base);
        String eventClock = String.format(Locale.US, "%02d:%02d:%02d",
            clock.get(Calendar.HOUR_OF_DAY), clock.get(Calendar.MINUTE),
            clock.get(Calendar.SECOND));
        Transaction legacy = new Transaction("Pasargad", null, base, -45_500_000L,
            900_000L, null, null);
        List<Transaction> retained = new java.util.ArrayList<>(java.util.Arrays.asList(legacy,
            new Transaction("Blu", null, base, legacy.amount, 100L, null, null),
            new Transaction("Pasargad", null, base, -legacy.amount, 100L, null, null),
            new Transaction("Pasargad", null, base - 5 * 60_000L, legacy.amount, 100L, null, null),
            new Transaction("Pasargad", "unconfirmed", base, legacy.amount, null, null, null)));
        assertTrue(BalanceData.writeTransactions(ctx, retained));
        seed("B.Pasargad", "پاسارگاد\nخرید\nفروشگاه نمونه\n"
            + "مبلغ:45,500,000\nرمز:72552\n" + eventClock, base);

        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals(retained.size(), BalanceData.readTransactions(ctx).size());
        assertEquals(Collections.singletonMap(BalanceData.noteKey(legacy), "فروشگاه نمونه"),
            BalanceData.readMerchants(ctx));

        // A later restore supplies a second valid candidate with no source fingerprint. The
        // retained authorization is now ambiguous even though neither candidate is in the inbox.
        retained.add(new Transaction("Pasargad", "another", base, legacy.amount, 100L, null, null));
        assertTrue(BalanceData.writeTransactions(ctx, retained));
        assertTrue(prefs().edit().putBoolean(BalanceData.KEY_MERCHANT_EVIDENCE_PENDING, true).commit());
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        assertTrue(BalanceData.readMerchants(ctx).isEmpty());
    }

    @Test public void clockedAuthorization_allowsTheOneMinuteMidnightRollover() throws Exception {
        Calendar event = Calendar.getInstance();
        event.add(Calendar.DAY_OF_YEAR, -1);
        event.set(Calendar.HOUR_OF_DAY, 23);
        event.set(Calendar.MINUTE, 59);
        event.set(Calendar.SECOND, 0);
        event.set(Calendar.MILLISECOND, 0);
        long eventTime = event.getTimeInMillis();
        Transaction legacy = new Transaction("Pasargad", null, eventTime, -45_500_000L,
            900_000L, null, null);
        BalanceData.writeTransactions(ctx, Collections.singletonList(legacy));
        seed("B.Pasargad", "پاسارگاد\nخرید\nفروشگاه نمونه\n"
            + "مبلغ:45,500,000\nرمز:72552\n23:59:00", eventTime + 60_000L);

        assertEquals(0, BalanceData.scanHistory(ctx));
        List<Transaction> transactions = BalanceData.readTransactions(ctx);
        assertEquals(1, transactions.size());
        assertEquals("فروشگاه نمونه",
            BalanceData.readMerchants(ctx).get(BalanceData.noteKey(transactions.get(0))));
    }

    @Test public void ambiguousClocklessAuthorization_removesEarlierMerchant() throws Exception {
        long base = System.currentTimeMillis() - 60_000L;
        String first = "برداشت45,500 مانده 900,000";
        String second = "برداشت45,500 مانده 900,001";
        String otp = "بانک ملت\nخرید\nفروشگاه نمونه\nمبلغ:45,500\nرمز:12345";

        seed("Mellat", first, base);
        assertEquals(1, BalanceData.scanHistory(ctx));
        seed("Mellat", otp, base + 2_000L);
        assertEquals(0, BalanceData.scanHistory(ctx));
        List<Transaction> afterFirst = BalanceData.readTransactions(ctx);
        assertEquals(1, afterFirst.size());
        assertEquals("فروشگاه نمونه",
            BalanceData.readMerchants(ctx).get(BalanceData.noteKey(afterFirst.get(0))));

        seed("Mellat", second, base + 3_000L);
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(2, BalanceData.readTransactions(ctx).size());
        assertTrue(BalanceData.readMerchants(ctx).isEmpty());
    }

    private SharedPreferences prefs() {
        return ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
    }

    private long historyWatermark() {
        return prefs().getLong(BalanceData.KEY_HISTORY_THROUGH, 0);
    }

    private static final String DEPOSIT =
        "\u0645\u0628\u0644\u063A 200,000 \u0631\u06CC\u0627\u0644 \u0628\u0647 \u062D\u0633\u0627\u0628 \u0634\u0645\u0627 \u0648\u0627\u0631\u06CC\u0632 \u0634\u062F\u060C \u0645\u0648\u062C\u0648\u062F\u06CC: 3,000,000 \u0631\u06CC\u0627\u0644";
    private static final String WITHDRAWAL =
        "\u062E\u0631\u06CC\u062F \u0628\u0647 \u0645\u0628\u0644\u063A 120,000 \u0631\u06CC\u0627\u0644 \u0627\u0646\u062C\u0627\u0645 \u0634\u062F\u060C \u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000 \u0631\u06CC\u0627\u0644";

    // ============================================================
    // Full first scan
    // ============================================================

    @Test public void fullFirstScan_capturesEveryMovementAcrossBanks() throws Exception {
        seed("500095", DEPOSIT + " \u0645\u0627\u0644 A", T);            // Saman +200k
        seed("b.pasargad", WITHDRAWAL, T + 500);                       // Pasargad -120k
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC \u062D\u0633\u0627\u0628 \u0634\u0645\u0627: 1,000,000 \u0631\u06CC\u0627\u0644", T + 1000); // balance-only -> no txn

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(-120000L, txs.get(0).amount);  // newest first (T+500)
        assertEquals(200000L, txs.get(1).amount);   // oldest last (T)
        assertEquals(T + 1000, historyWatermark());
    }

    @Test public void liveHistoryScan_persistsTransactionObservations_andRetriesDoNotDuplicate()
            throws Exception {
        seed("500095", DEPOSIT + " evidence", T);

        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(1L, SourceStore.sourceCount(ctx));
        assertEquals(1L, SourceStore.transactionObservationCount(ctx));
        SourceStore.TransactionPage page = SourceStore.pageTransactions(ctx, -1, 8);
        assertEquals(1, page.rows.size());
        assertEquals("Saman", page.rows.get(0).transaction.bank);
        assertEquals(200_000L, page.rows.get(0).transaction.amount);

        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals(1L, SourceStore.sourceCount(ctx));
        assertEquals(1L, SourceStore.transactionObservationCount(ctx));
    }

    @Test public void duplicateFloodScansAllMessages_andNoNewScanSkipsHistoryRewrite()
            throws Exception {
        // Exercise 400 physical SMS, not 400 distinct history events. Keep the delivery flood
        // within the bounded duplicate window rather than merging real later occurrences.
        String body = DEPOSIT + " bulk";
        seedMany("500095", body, 400, T);

        long fullStart = android.os.SystemClock.elapsedRealtime();
        assertEquals(1, BalanceData.scanSms(ctx, new java.util.LinkedHashMap<>()));
        assertEquals(1, BalanceData.scanHistory(ctx));
        long fullMs = android.os.SystemClock.elapsedRealtime() - fullStart;
        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertEquals(400L, SourceStore.sourceCount(ctx));
        assertEquals(400L, SourceStore.balanceObservationCount(ctx));
        assertEquals(400L, SourceStore.transactionObservationCount(ctx));
        String revision = TransactionStore.revision(ctx);

        long noNewStart = android.os.SystemClock.elapsedRealtime();
        assertEquals(0, BalanceData.scanSms(ctx, new java.util.LinkedHashMap<>()));
        assertEquals(0, BalanceData.scanHistory(ctx));
        long noNewMs = android.os.SystemClock.elapsedRealtime() - noNewStart;
        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertEquals(400L, SourceStore.sourceCount(ctx));
        assertEquals(400L, SourceStore.balanceObservationCount(ctx));
        assertEquals(400L, SourceStore.transactionObservationCount(ctx));

        assertTrue("a 400-message scan must finish without a long-device stall: " + fullMs + "ms",
            fullMs < 30_000L);
        // A single timing comparison is diagnostic only: scheduling noise is not a rewrite oracle.
        assertEquals("a no-new refresh must not rewrite encrypted history", revision,
            TransactionStore.revision(ctx));
        android.util.Log.i("BalancePerf", "duplicateFlood fullMs=" + fullMs + " noNewMs=" + noNewMs);
    }

    @Test public void futureDatedMovement_neverFreezesHistoryScan() throws Exception {
        // A forged or clock-skewed message dated far in the future must not advance the history
        // watermark past every genuine message: dates are clamped to real time, so movements that
        // arrive afterwards are still captured on the next incremental scan.
        long future = System.currentTimeMillis() + 86_400_000L;
        seed("2000474701", RESALAT_WITHDRAWAL_1, future);

        assertEquals(1, BalanceData.scanHistory(ctx));
        assertTrue("history watermark must not leap into the future",
            historyWatermark() <= System.currentTimeMillis());

        long after = System.currentTimeMillis() + 60_000L;
        seed("TejaratBank", TEJARAT_DEPOSIT, after);

        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
    }

    @Test public void rulesNowRecognizeAccount_storedAccountlessTwin_isNotDoubled() throws Exception {
        // A bank that used to be scanned without account rules may have left account-less entries whose
        // messages are still present. Once rules recognize the account, the same message re-parses with
        // an account, and without reconciliation the stored account-less twin and the fresh
        // account-bearing row would both surface as the same event. Same bank, same moment and
        // identical content must collapse into a single account-bearing entry.
        String sender = "TejaratBank";
        long date = T + 42;
        seed(sender, TEJARAT_DEPOSIT, date);

        // The state the older account-less rules would have left: the same movement stored without an
        // account and with its account-free fingerprint.
        String freeSig = BalanceData.messageSig(sender, TEJARAT_DEPOSIT);
        List<Transaction> oldRules = new java.util.ArrayList<>();
        oldRules.add(new Transaction("Tejarat", null, date, 805000000L, freeSig));
        BalanceData.writeTransactions(ctx, oldRules);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(805000000L, txs.get(0).amount);
        assertEquals("01351234567890", txs.get(0).account);
    }

    @Test public void rulesChangingParseAndAccount_twinIsClaimedByContentDigest() throws Exception {
        // The strongest claim: a rules update that re-measures the same message's amount entirely
        // breaks both the fingerprint (different parsed values) and the amount match, but the
        // parse-independent content digest still proves the stored entry and the fresh parse are the
        // same physical message. The stored twin is written with a content digest (as entries are after
        // the feature ships); the claim drops it and keeps the fresh account-bearing parse.
        String sender = "TejaratBank";
        long date = T + 77;
        seed(sender, TEJARAT_DEPOSIT, date);

        String content = BalanceData.contentHash(sender, TEJARAT_DEPOSIT);
        List<Transaction> oldRules = new java.util.ArrayList<>();
        oldRules.add(new Transaction("Tejarat", null, date, 1L, "stale-fingerprint", content));
        BalanceData.writeTransactions(ctx, oldRules);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(805000000L, txs.get(0).amount);
        assertEquals("01351234567890", txs.get(0).account);
    }

    @Test public void rulesNowRecognizeAccount_twinWithDifferentOldParse_isClaimedByAmount() throws Exception {
        // If the older rules parsed the same still-present message into a different looking content, its
        // fingerprint no longer matches the fresh account-bearing parse; same bank, same moment and same
        // amount is then the only reliable claim the account-less era affords.
        String sender = "TejaratBank";
        long date = T + 99;
        seed(sender, TEJARAT_DEPOSIT, date);

        // The old-rules parse misread some text, so its stored fingerprint differs from today's, but the
        // recorded amount and the movement's moment are the same event.
        String wrongParseSig = BalanceData.messageSig(sender, TEJARAT_DEPOSIT) + "x";
        List<Transaction> oldRules = new java.util.ArrayList<>();
        oldRules.add(new Transaction("Tejarat", null, date, 805000000L, wrongParseSig));
        BalanceData.writeTransactions(ctx, oldRules);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(805000000L, txs.get(0).amount);
        assertEquals("01351234567890", txs.get(0).account);
    }

    @Test public void fullFirstScan_oldMovementsBeyondBalanceTail_areStillCaptured() throws Exception {
        // The balance scan stops per bank at the newest message; history must reach back further
        // and pick up the older movements too.
        seed("500095", DEPOSIT + " \u0645\u0627\u0644 A", T);            // old movement Saman
        seed("500095", "\u0645\u0648\u062C\u0648\u062F\u06CC \u062D\u0633\u0627\u0628 \u0634\u0645\u0627: 5,000,000 \u0631\u06CC\u0627\u0644", T + 10000); // newest balance-only
        seed("b.pasargad", WITHDRAWAL, T + 300);                       // older movement Pasargad

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(-120000L, txs.get(0).amount);
        assertEquals(200000L, txs.get(1).amount);
    }

    @Test public void interruptedResetMarker_cleansOldHistoryBeforeRebuilding() throws Exception {
        assertTrue(BalanceData.writeTransactions(ctx,
            java.util.Collections.singletonList(new Transaction("Saman", T, 200000L, "old"))));
        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertTrue(prefs().edit()
            .putBoolean(BalanceData.KEY_RESET_IN_PROGRESS, true)
            .putBoolean(BalanceData.KEY_RESET_ALSO_NOTES, false)
            .putLong(BalanceData.KEY_HISTORY_THROUGH, T + 1000)
            .putInt(BalanceData.KEY_HISTORY_RULES_VERSION, BalanceData.historyRulesVersion())
            .putInt(BalanceData.KEY_HISTORY_SCHEMA, BalanceData.HISTORY_SCHEMA)
            .commit());

        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals("an interrupted reset must not preserve pre-reset transactions",
            0, BalanceData.readTransactions(ctx).size());
        assertFalse(prefs().getBoolean(BalanceData.KEY_RESET_IN_PROGRESS, false));
    }

    @Test public void interruptedResetMarker_nonemptyInboxDropsOrphansAndHonorsNoteDeletion() throws Exception {
        seed("500095", DEPOSIT, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction old = BalanceData.readTransactions(ctx).get(0);
        BalanceData.setNote(ctx, old, "delete on reset");
        clearInbox();
        seed("b.pasargad", WITHDRAWAL, T + 500);
        assertTrue(prefs().edit().putBoolean(BalanceData.KEY_RESET_IN_PROGRESS, true)
            .putBoolean(BalanceData.KEY_RESET_ALSO_NOTES, true).commit());

        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> rebuilt = BalanceData.readTransactions(ctx);
        assertEquals(1, rebuilt.size());
        assertEquals("Pasargad", rebuilt.get(0).bank);
        assertEquals(-120000L, rebuilt.get(0).amount);
        assertEquals(T + 500, historyWatermark());
        assertTrue(BalanceData.readNotes(ctx).isEmpty());
        assertFalse(prefs().contains(BalanceData.KEY_RESET_IN_PROGRESS));
    }

    @Test public void sourceCaptureFailureDoesNotAbortHistoryScan() throws Exception {
        String sender = "500095";
        long arrival = T + 1000;
        seed(sender, DEPOSIT, arrival);
        assertNotNull(SourceStore.capture(ctx, sender, DEPOSIT, arrival, BankRules.VERSION));

        android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase.openDatabase(
            DataGeneration.context(ctx).getDatabasePath(SourceStore.DB_NAME).getPath(), null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
        try {
            android.content.ContentValues values = new android.content.ContentValues();
            values.put("payload", "not-an-encrypted-source-row");
            assertEquals(1, db.update(SourceStore.TABLE, values, "id=?", new String[]{"1"}));
        } finally {
            db.close();
        }

        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertEquals(200000L, BalanceData.readTransactions(ctx).get(0).amount);
        assertEquals("source failure must leave the watermark retryable", 0, historyWatermark());
        assertEquals(-1,
            prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
        // The retryable watermark deliberately causes another full pass; deduplication keeps the
        // core history at one row while the source evidence gets another chance to recover.
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(1, BalanceData.readTransactions(ctx).size());

        SourceStore.clear(ctx);
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertEquals(1L, SourceStore.sourceCount(ctx));
        assertEquals(1L, SourceStore.transactionObservationCount(ctx));
    }

    @Test public void persistentSourceFailure_advancesHistoryWatermarkAfterRetryBudget()
            throws Exception {
        String sender = "500095";
        long arrival = T + 1000;
        seed(sender, DEPOSIT, arrival);
        assertNotNull(SourceStore.capture(ctx, sender, DEPOSIT, arrival, BankRules.VERSION));

        android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase.openDatabase(
            DataGeneration.context(ctx).getDatabasePath(SourceStore.DB_NAME).getPath(), null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE);
        try {
            android.content.ContentValues values = new android.content.ContentValues();
            values.put("payload", "not-an-encrypted-source-row");
            assertEquals(1, db.update(SourceStore.TABLE, values, "id=?", new String[]{"1"}));
        } finally {
            db.close();
        }

        assertEquals(1, BalanceData.scanHistory(ctx));
        // The first retries hold the watermark so the evidence batch stays eligible.
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(0, historyWatermark());
        // Past the budget the core watermark advances anyway instead of redoing full scans
        // forever; the single stored movement is untouched.
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(arrival, historyWatermark());
        assertEquals(BalanceData.historyRulesVersion(),
            prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    // ============================================================
    // Incremental scans
    // ============================================================

    @Test public void incremental_onlySeesNewMessages_messagesWhileClosedAreCaught() throws Exception {
        seed("500095", DEPOSIT + " \u0645\u0627\u0644 A", T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));

        // Multiple messages arrive while the app is "closed"; one refresh catches them all.
        seed("500095", DEPOSIT.replace("3,000,000", "3,200,000") + " \u0645\u0627\u0644 B", T + 5000);
        seed("500095", WITHDRAWAL + " \u062F\u0648\u0645", T + 6000);

        int added = BalanceData.scanHistory(ctx);
        assertEquals(2, added);
        assertEquals(3, BalanceData.readTransactions(ctx).size());
    }

    @Test public void incremental_nothingNew_addsNothing() throws Exception {
        seed("500095", DEPOSIT + " \u0645\u0627\u0644 A", T + 1000);
        BalanceData.scanHistory(ctx);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(0, added);
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    @Test public void incremental_sameTimestamp_readsTheHigherSmsId() throws Exception {
        seed("500095", DEPOSIT + " A", T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));

        seed("500095", DEPOSIT.replace("200,000", "500,000") + " B", T + 1000);

        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(2, BalanceData.readTransactions(ctx).size());
    }

    @Test public void twoMessagesSameBank_areBothRecorded() throws Exception {
        seed("500095", DEPOSIT + " \u0645\u0627\u0644 A", T + 1000);
        seed("500095", DEPOSIT.replace("200,000", "500,000") + " \u0645\u0627\u0644 B", T + 2000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(500000L, txs.get(0).amount);
        assertEquals(200000L, txs.get(1).amount);
    }

    // ============================================================
    // Real-world bank formats (Tejarat / Blu / Parsian)
    // ============================================================

    @Test public void realBankFormats_everyMovementAcrossAllThreeBanks() throws Exception {
        seed("TejaratBank", TEJARAT_WITHDRAWAL, T);
        seed("+989999987641", BLU_WITHDRAWAL, T + 500);
        seed("PARSIANBANK", PARSIAN_WITHDRAWAL, T + 1000);
        seed("TejaratBank", TEJARAT_DEPOSIT, T + 1500);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(4, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(4, txs.size());
        assertEquals(805000000L, txs.get(0).amount);   // Tejarat deposit (newest)
        assertEquals(-500000L, txs.get(1).amount);     // Parsian
        assertEquals(-400000L, txs.get(2).amount);     // Blu
        assertEquals(-490098000L, txs.get(3).amount);   // Tejarat withdrawal (oldest)
    }

    @Test public void realBankFormat_resalat_bareSignedAmounts_areRecorded() throws Exception {
        seed("2000474701", RESALAT_WITHDRAWAL_1, T);
        seed("2000474701", RESALAT_WITHDRAWAL_2, T + 500);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(-40000L, txs.get(0).amount);        // newest first
        assertEquals(-200000000L, txs.get(1).amount);    // oldest last
    }

    @Test public void realBankFormat_mehrIran_bareTrailingSignedAmounts_areRecorded() throws Exception {
        // Mehr Iran opens with the account digits alone (RTL bidi-wrapped) and writes its movement
        // as a bare amount with the sign trailing ("400,000-"), with the resulting balance on the
        // last line. Both must be attributed to the per-account slot.
        seed("B.QMEHRIRAN", "\u202A302601234567890123\u202C\n400,000-\n1405/6/29-20:30\n"
            + "\u0645\u0627\u0646\u062F\u0647:865,083", T);
        seed("B.QMEHRIRAN", "\u202A302601234567890123\u202C\n120,500+\n1405/6/29-20:31\n"
            + "\u0645\u0627\u0646\u062F\u0647:985,583", T + 1000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        long sum = 0;
        for (Transaction t : txs) {
            assertEquals("Mehr", t.bank);
            assertEquals("302601234567890123", t.account);
            sum += t.amount;
        }
        assertEquals(-279500L, sum);   // -400,000 + +120,500
    }

    @Test public void realBankFormat_pasargadDottedAccountMovements_areRecorded() throws Exception {
        // Pasargad opens with the four-part dotted account id alone and writes the amount with a
        // leading sign ("-508,000"), with the resulting balance on the last line.
        seed("B.Pasargad", "123.456.78901234.5\n-508,000\n06/29_21:06\n\u0645\u0627\u0646\u062F\u0647: 51,289", T);
        seed("B.Pasargad", "123.456.78901234.5\n+120,000\n06/30_09:14\n\u0645\u0627\u0646\u062F\u0647: 171,289", T + 1000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        long sum = 0;
        for (Transaction t : txs) {
            assertEquals("Pasargad", t.bank);
            assertEquals("123.456.78901234.5", t.account);
            sum += t.amount;
        }
        assertEquals(-388000L, sum);    // -508,000 + +120,000
    }

    @Test public void wepodDottedAccounts_reReadKeepsDistinctHistoryAndAnnotations() throws Exception {
        // Equal amounts, balances and event times must still have distinct identities per account.
        long arrival = at(2026, 10, 29, 19, 0);
        String body = "123.456.78901234.5\n+12,000,000\n08/07_18:59\n\u0645\u0627\u0646\u062F\u0647: 12,000,000";
        seed("+985000114", body, arrival);
        seed("+985000114", "123.456.78901235.6\n+12,000,000\n08/07_18:59\n\u0645\u0627\u0646\u062F\u0647: 12,000,000",
            arrival);

        // Before account support, this same message was stored under Wepod without an account.
        long event = MessageDate.eventTime(body, arrival, BankRules.calendar("Wepod"));
        Transaction legacy = new Transaction("Wepod", null, event, 12_000_000L, 12_000_000L,
            BalanceData.messageSig("+985000114", body), BalanceData.contentHash("+985000114", body));
        assertTrue(BalanceData.writeTransactions(ctx, Collections.singletonList(legacy)));
        BalanceData.setNote(ctx, legacy, "keep Wepod note");
        BalanceData.setTags(ctx, legacy, Collections.singletonList("keep"));

        assertEquals(2, BalanceData.scanHistory(ctx));
        List<Transaction> before = BalanceData.readTransactions(ctx);
        assertEquals(2, before.size());
        Transaction first = null;
        for (Transaction transaction : before) {
            assertEquals("Pasargad", transaction.bank);
            assertEquals(12_000_000L, transaction.amount);
            assertEquals(Long.valueOf(12_000_000L), transaction.balance);
            if ("123.456.78901234.5".equals(transaction.account)) first = transaction;
            else assertEquals("123.456.78901235.6", transaction.account);
        }
        assertNotNull(first);
        assertFalse(before.get(0).account.equals(before.get(1).account));
        assertFalse(BalanceData.noteKey(before.get(0)).equals(BalanceData.noteKey(before.get(1))));
        String firstKey = BalanceData.noteKey(first);
        assertEquals("keep Wepod note", BalanceData.getNote(ctx, first));
        assertEquals(Collections.singletonList("keep"), BalanceData.getTags(ctx, first));

        java.util.LinkedHashMap<String, Bank> balances = new java.util.LinkedHashMap<>();
        for (int pass = 0; pass < 2; pass++) {
            assertTrue(BalanceData.reReadBankMessages(ctx, balances, null).succeeded());
            List<Transaction> after = BalanceData.readTransactions(ctx);
            assertEquals(2, after.size());
            assertFalse(after.get(0).account.equals(after.get(1).account));
            for (Transaction transaction : after) {
                assertEquals("Pasargad", transaction.bank);
                assertEquals(12_000_000L, transaction.amount);
                assertEquals(Long.valueOf(12_000_000L), transaction.balance);
                if ("123.456.78901234.5".equals(transaction.account)) {
                    assertEquals(firstKey, BalanceData.noteKey(transaction));
                    assertEquals("keep Wepod note", BalanceData.getNote(ctx, transaction));
                    assertEquals(Collections.singletonList("keep"), BalanceData.getTags(ctx, transaction));
                } else {
                    assertEquals("123.456.78901235.6", transaction.account);
                    assertNull(BalanceData.getNote(ctx, transaction));
                    assertTrue(BalanceData.getTags(ctx, transaction).isEmpty());
                }
            }
            assertEquals(0, BalanceData.scanHistory(ctx));
        }
    }

    @Test public void zaminRuleUpgradeRekeysOldMovementWithoutClaimingUnassignedHistory() throws Exception {
        long arrival = at(2026, 11, 20, 2, 48);
        String account = "200-809-0123456-1";
        String otherAccount = "200-809-0123457-1";
        String movement = "-180,950\nمانده 432,491\n1405/8/29-2:47";
        String body = "\u202A" + account + "\u202C\n" + movement;
        seed("IZBANK", body, arrival);
        seed("IZBANK", otherAccount + "\n" + movement, arrival);
        seed("IZBANK", movement.replace("432,491", "367,511"), arrival);

        long event = at(2026, 11, 20, 2, 47);
        Transaction legacy = new Transaction("Zamin", null, event, -180_950L, 432_491L,
            BalanceData.messageSig("IZBANK", body), BalanceData.contentHash("IZBANK", body));
        // Time, amount and balance match both named accounts, but this is an unassigned SMS
        // with its own body digest and must retain its own History row.
        Transaction deleted = new Transaction("Zamin", null, event, -180_950L, 432_491L,
            BalanceData.messageSig("IZBANK", movement), BalanceData.contentHash("IZBANK", movement));
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(legacy, deleted)));
        BalanceData.setNote(ctx, legacy, "keep Zamin note");
        BalanceData.setTags(ctx, legacy, Collections.singletonList("keep"));
        assertTrue(ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1)
            .putLong(BalanceData.KEY_HISTORY_THROUGH, arrival + 1000).commit());

        assertTrue(BalanceData.scanHistory(ctx) >= 0);
        java.util.LinkedHashMap<String, Bank> balances = new java.util.LinkedHashMap<>();
        for (int pass = 0; pass < 2; pass++) {
            if (pass != 0) assertTrue(BalanceData.reReadBankMessages(ctx, balances, null).succeeded());
            List<Transaction> rows = BalanceData.readTransactions(ctx);
            assertEquals(4, rows.size());
            java.util.Set<String> accounts = new java.util.HashSet<>();
            int unassigned = 0;
            for (Transaction row : rows) {
                assertEquals(event, row.date);
                assertEquals(-180_950L, row.amount);
                if (row.account == null) unassigned++;
                else assertTrue(accounts.add(row.account));
                if (account.equals(row.account)) {
                    assertEquals("keep Zamin note", BalanceData.getNote(ctx, row));
                    assertEquals(Collections.singletonList("keep"), BalanceData.getTags(ctx, row));
                } else {
                    assertNull(BalanceData.getNote(ctx, row));
                }
            }
            assertEquals(2, unassigned);
            assertEquals(new java.util.HashSet<>(java.util.Arrays.asList(account, otherAccount)), accounts);
        }
    }

    @Test public void zaminIncrementalScanDoesNotDropNewBalanceAtLegacyMovementTime() throws Exception {
        seed("IZBANK", "-100\nمانده 500", T);
        assertEquals(1, BalanceData.scanHistory(ctx));

        long later = T + 1000;
        Transaction deleted = new Transaction("Zamin", null, later, -100L, 300L, null, null);
        List<Transaction> stored = new java.util.ArrayList<>(BalanceData.readTransactions(ctx));
        stored.add(deleted);
        assertTrue(BalanceData.writeTransactions(ctx, stored));
        seed("IZBANK", "-100\nمانده 400", later);

        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(3, BalanceData.readTransactions(ctx).size());
        assertEquals(0, BalanceData.scanHistory(ctx));
    }

    @Test public void zaminUnassignedSameMinuteKeepsDistinctMessagesButDeduplicatesRedelivery()
            throws Exception {
        long arrival = at(2026, 11, 20, 2, 48);
        String movement = "-180,950\nمانده 432,491\n1405/8/29-2:47";
        String first = movement + "\nپیام اول";
        String second = movement + "\nپیام دوم";
        seed("IZBANK", first, arrival);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction prior = BalanceData.readTransactions(ctx).get(0);
        String oldSignature = "e2:" + BalanceData.messageSig("IZBANK", first) + ":d::" + prior.date;
        Transaction beforeUpgrade = new Transaction(prior.bank, prior.account, prior.date, prior.amount,
            prior.balance, oldSignature, prior.content);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Collections.singletonList(beforeUpgrade)));
        BalanceData.setNote(ctx, beforeUpgrade, "keep the original note");
        clearInbox();
        seed("IZBANK", first, arrival + 1000);
        seed("IZBANK", second, arrival + 2000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> rows = BalanceData.readTransactions(ctx);
        assertEquals(2, rows.size());
        assertFalse(BalanceData.noteKey(rows.get(0)).equals(BalanceData.noteKey(rows.get(1))));
        assertEquals("keep the original note", BalanceData.getNote(ctx, beforeUpgrade));
        assertTrue(BalanceData.reReadBankMessages(ctx, new java.util.LinkedHashMap<>(), null).succeeded());
        assertEquals(2, BalanceData.readTransactions(ctx).size());
    }

    @Test public void wepodUpgrade_emptyInboxThenOtherSenderKeepsBothEventsAndOriginalNote()
            throws Exception {
        String account = "123.456.78901234.5";
        String body = account + "\nبرداشت:100\nمانده:900";
        Transaction original = BalanceData.parseMovement("Wepod", "+985000114", body, T, false, 0);
        assertNotNull(original);
        assertEquals(account, original.account);
        assertTrue(BalanceData.writeTransactions(ctx, Collections.singletonList(original)));
        BalanceData.setNote(ctx, original, "deleted message");
        BalanceData.setTags(ctx, original, Collections.singletonList("original"));
        assertTrue(DataGeneration.dataPrefs(ctx).edit().remove(DottedAccountMigration.KEY_COMPLETE)
            .putBoolean("dotted_account_whitespace_v1", true).commit());
        markHistoryRulesOutdated(T);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> migrated = BalanceData.readTransactions(ctx);
        assertEquals(1, migrated.size());
        Transaction retained = migrated.get(0);
        assertEquals("Pasargad", retained.bank);
        assertEquals(account, retained.account);
        assertEquals(original.sig, retained.sig);
        assertEquals(original.content, retained.content);
        assertEquals("deleted message", BalanceData.getNote(ctx, retained));

        // Matching body, date and account alone cannot prove a second sender is a replay.
        seed("B.Pasargad", body, T);
        for (int pass = 0; pass < 2; pass++) {
            assertTrue(BalanceData.reReadBankMessages(ctx, new java.util.LinkedHashMap<>(), null)
                .succeeded());
            List<Transaction> history = BalanceData.readTransactions(ctx);
            assertEquals(2, history.size());
            assertFalse(history.get(0).sig.equals(history.get(1).sig));
            assertFalse(history.get(0).content.equals(history.get(1).content));
            for (Transaction row : history) {
                assertEquals("Pasargad", row.bank);
                assertEquals(account, row.account);
                assertEquals(T, row.date);
                assertEquals(-100, row.amount);
                if (original.content.equals(row.content)) {
                    assertEquals("deleted message", BalanceData.getNote(ctx, row));
                    assertEquals(Collections.singletonList("original"), BalanceData.getTags(ctx, row));
                } else {
                    assertEquals(BalanceData.contentHash("B.Pasargad", body), row.content);
                    assertNull(BalanceData.getNote(ctx, row));
                    assertTrue(BalanceData.getTags(ctx, row).isEmpty());
                }
            }
        }
    }

    @Test public void mixedSenders_shareIncrementalDeltaOnlyForSameAccount() throws Exception {
        String account = "123.456.78901234.5";
        seed("+985000114", account + "\nبرداشت:100\nمانده:900", T);
        assertEquals(1, BalanceData.scanHistory(ctx));
        seed("B.Pasargad", "123.456.78901235.6\nبرداشت انجام شد\nمانده:850", T + 1000);
        seed("B.Pasargad", account + "\nبرداشت انجام شد\nمانده:800", T + 2000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> history = BalanceData.readTransactions(ctx);
        assertEquals(2, history.size());
        // Incremental storage appends batches; check both events independently of UI ordering.
        java.util.Map<Long, Long> balances = new java.util.HashMap<>();
        for (Transaction row : history) {
            assertEquals("Pasargad", row.bank);
            assertEquals(account, row.account);
            assertEquals(-100, row.amount);
            balances.put(row.date, row.balance);
        }
        assertEquals(Long.valueOf(900), balances.get(T));
        assertEquals(Long.valueOf(800), balances.get(T + 2000));
    }

    @Test public void retryAfterHistoryCommitRepairsOlderSeedBeforeNextDelta() throws Exception {
        String account = "123.456.78901234.5";
        long arrival = at(2026, 10, 29, 19, 0);
        seed("5000114", account + "\n-100\n08/07_18:57\nمانده: 900", arrival);
        assertEquals(1, BalanceData.scanHistory(ctx));
        String body = account + "\n-200\n08/07_18:59\nمانده: 700";
        seed("B.Pasargad", body, arrival + 1000);
        // Simulate process death after the ledger commit, before seed and cursor publication.
        List<Transaction> committed = new java.util.ArrayList<>(BalanceData.readTransactions(ctx));
        committed.add(0, BalanceData.parseMovement("Pasargad", "B.Pasargad", body,
            at(2026, 10, 29, 18, 59), false, 0));
        assertTrue(BalanceData.writeTransactions(ctx, committed));
        assertEquals(0, BalanceData.scanHistory(ctx));
        seed("5000114", account + "\nبرداشت انجام شد\nمانده:600", arrival + 2000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(2, amountsOf(BalanceData.readTransactions(ctx), -100L));
    }

    @Test public void delayedWepodCopyCannotRewindSameMinuteBalanceOrHistorySeed() throws Exception {
        String account = "123.456.78901234.5";
        String first = account + "\n-100\n08/07_18:59\nمانده: 900";
        long arrival = at(2026, 10, 29, 19, 0);
        seed("B.PASARGAD", first, arrival);
        seed("B.PASARGAD", account + "\n-200\n08/07_18:59\nمانده: 700", arrival + 1000);
        java.util.LinkedHashMap<String, Bank> balances = new java.util.LinkedHashMap<>();
        assertTrue(BalanceData.reReadBankMessages(ctx, balances, null).succeeded());
        assertEquals(700, balances.get("Pasargad|" + account).amount);
        seed("WEPOD", first, arrival + 2000);
        assertTrue(BalanceData.scanSmsOutcome(ctx, balances, null).succeeded());
        assertEquals(700, balances.get("Pasargad|" + account).amount);
        assertEquals(0, BalanceData.scanHistory(ctx));
        seed("WEPOD", account + "\nبرداشت انجام شد\nمانده:600", arrival + 3000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(2, amountsOf(BalanceData.readTransactions(ctx), -100L));
    }

    @Test public void pasargadSenderTransitionKeepsLatestZeroAndThreeMovements() throws Exception {
        String account = "777.888.12345678.1";
        String second = account + "\n-42,270,000\n09/15_10:27\nمانده: 47,722,000";
        seed("5000114", account + "\n+1,000,000\n08/25_14:47\nمانده: 1,230,615",
            at(2026, 11, 16, 14, 48));
        seed("5000114", second, at(2026, 12, 6, 10, 28));
        assertEquals(2, BalanceData.scanHistory(ctx));
        seed("B.Pasargad", second, at(2026, 12, 6, 10, 29));
        seed("B.Pasargad", account + "\n-35,084,000\n09/27_18:26\nمانده: 0",
            at(2026, 12, 18, 18, 27));
        assertEquals(1, BalanceData.scanHistory(ctx));
        java.util.LinkedHashMap<String, Bank> balances = new java.util.LinkedHashMap<>();
        assertTrue(BalanceData.reReadBankMessages(ctx, balances, null).succeeded());
        assertEquals(1, balances.size());
        assertEquals(0, balances.get("Pasargad|" + account).amount);
        List<Transaction> rows = BalanceData.readTransactions(ctx);
        assertEquals(3, rows.size());
        for (Transaction row : rows) {
            assertEquals("Pasargad", row.bank);
            assertEquals(account, row.account);
        }
    }

    @Test public void dottedAccountPadding_deduplicatesDatedCopiesAcrossSenders() throws Exception {
        String[] senders = {"+985000114", "b.pasargad"};
        for (String sender : senders) {
            seed(sender, "123.456.78901234.5 \t\n\n+12,000,000\n08/07_18:59\n\u0645\u0627\u0646\u062F\u0647: 12,000,000",
                at(2026, 10, 29, 19, 0));
            seed(sender, "123.456.78901234.5\r\n-500,000\r\n08/07_19:01\r\n\u0645\u0627\u0646\u062F\u0647: 11,500,000",
                at(2026, 10, 29, 19, 2));
        }

        assertEquals(2, BalanceData.scanHistory(ctx));
        List<Transaction> transactions = BalanceData.readTransactions(ctx);
        assertEquals(2, transactions.size());
        java.util.Set<String> signatures = new java.util.HashSet<>();
        for (Transaction transaction : transactions) {
            assertEquals("Pasargad", transaction.bank);
            assertEquals("123.456.78901234.5", transaction.account);
            assertTrue(signatures.add(transaction.sig));
        }
        assertEquals(1, amountsOf(transactions, 12_000_000L));
        assertEquals(1, amountsOf(transactions, -500_000L));
        assertTrue(BalanceData.reReadBankMessages(ctx, new java.util.LinkedHashMap<>(), null).succeeded());
        assertEquals(2, BalanceData.readTransactions(ctx).size());
        assertEquals(0, BalanceData.scanHistory(ctx));
    }

    @Test public void realBankFormat_saderatAccountLabelMovements_areRecorded() throws Exception {
        // Saderat writes "انتقال: <amount>-" and the account right after the "حساب:" label, with
        // the resulting balance in the line below.
        seed("BankSaderat", " \u0627\u0646\u062A\u0642\u0627\u0644: 500,000-\n \u062D\u0633\u0627\u0628:48203\n"
            + " \u0645\u0627\u0646\u062F\u0647:422,050\n 0629 - 21:00 ", T);
        seed("BankSaderat", " \u0627\u0646\u062A\u0642\u0627\u0644: 350,000+\n \u062D\u0633\u0627\u0628:48203\n"
            + " \u0645\u0627\u0646\u062F\u0647:772,050\n 0630 - 09:20 ", T + 1000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        long sum = 0;
        for (Transaction t : txs) {
            assertEquals("Saderat", t.bank);
            assertEquals("48203", t.account);
            sum += t.amount;
        }
        assertEquals(-150000L, sum);    // -500,000 + +350,000
    }

    @Test public void realBankFormat_resalat_duplicateDelivery_countsOnce() throws Exception {
        seed("2000474701", RESALAT_WITHDRAWAL_1, T);
        seed("2000474701", RESALAT_WITHDRAWAL_1, T + 500);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    @Test public void resalatBareSignedMovements_areRecordedNewestFirst() throws Exception {
        // Both withdrawals state the same minute; the deposit follows them by a minute.
        long arrival = persian(1405, 6, 22, 20, 37);
        seed("2000474701", RESALAT_WITHDRAWAL_1, arrival);
        seed("2000474701", RESALAT_WITHDRAWAL_2, arrival + 1000);
        seed("2000474701", "+5,000,000\n06/22_20:38\nمانده: 2,284,505,033", arrival + 60_000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(3, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(3, txs.size());
        assertEquals(5000000L, txs.get(0).amount);        // newest first
        assertEquals(-40000L, txs.get(1).amount);
        assertEquals(-200000000L, txs.get(2).amount);
    }

    @Test public void mixedBankMovements_includeBothResalatWithdrawals() throws Exception {
        seed("2000474701", RESALAT_WITHDRAWAL_1, T);
        seed("TejaratBank", TEJARAT_DEPOSIT, T + 1000);
        seed("+989999987641", "بلو\nبرداشت پول\n400,000 ریال از حساب شما پرید.\nموجودی: 12,345,683 ریال",
            T + 2000);
        seed("PARSIANBANK", PARSIAN_WITHDRAWAL, T + 3000);
        seed("500095", DEPOSIT, T + 4000);
        seed("b.pasargad", WITHDRAWAL, T + 5000);
        seed("2000474701", RESALAT_WITHDRAWAL_2, T + 6000);
        seed("B.QMEHRIRAN", "\u202A302601234567890123\u202C\n400,000-\n1405/6/29-20:30\nمانده:865,083",
            T + 7000);
        seed("+985000114", "123.456.78901234.5\n+12,000,000\n08/07_18:59\nمانده: 12,000,000",
            T + 8000);
        seed("IZBANK", "-100\nمانده 500", T + 9000);
        seed("9830009417", MELLI_ACCT_TRANSFER, T + 10_000);
        seed("+9815560001", MELLAT_TRANSFER, T + 11_000);
        seed("BankSaderat", "انتقال: 500,000-\nحساب:48203\nمانده:422,050\n0629 - 21:00", T + 12_000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(13, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(13, txs.size());
        long resalatWithdrawals = 0;
        for (Transaction t : txs) {
            if ("Resalat".equals(t.bank) && t.amount < 0) resalatWithdrawals++;
        }
        assertEquals(2, resalatWithdrawals);
    }

    @Test public void accountBearingMovements_areSplitPerAccount() throws Exception {
        // Interleave the two Mellat accounts alongside Melli's labeled and Resalat's dotted account.
        seed("+9815560001", "حساب1110000222\nواریز:1,000,000\nمانده:3,000,000", T);
        seed("9830009417", MELLI_ACCT_TRANSFER, T + 1000);
        seed("+9815560001", "حساب1110000333\nواریز:2,000,000\nمانده:4,000,000", T + 2000);
        seed("2000474701", "10.1234567.2\n" + RESALAT_WITHDRAWAL_1, T + 3000);
        seed("+9815560001", "حساب1110000222\nبرداشت500,000 مانده 2,500,000", T + 4000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(5, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(5, txs.size());
        long mellatAcct1 = 0, mellatAcct2 = 0, melli = 0, resalat = 0;
        for (Transaction t : txs) {
            switch (t.bank) {
                case "Mellat":
                    if ("1110000222".equals(t.account)) mellatAcct1++;
                    else if ("1110000333".equals(t.account)) mellatAcct2++;
                    break;
                case "Melli": if ("10001".equals(t.account)) melli++; break;
                case "Resalat": if ("10.1234567.2".equals(t.account)) resalat++; break;
                default: break;
            }
        }
        assertEquals(2, mellatAcct1);   // deposit + withdrawal on the first account
        assertEquals(1, mellatAcct2);   // deposit on the second account
        assertEquals(1, melli);
        assertEquals(1, resalat);
    }

    @Test public void melliRefresh_keepsSubsidyAndTransferReasonsSignsAndBankTimes() throws Exception {
        seed("9830009417", "بانك ملي\nيارانه:3,200,000+\nحساب:10003\nمانده:5,600,000\n0825-20:50",
            persian(1404, 8, 25, 21, 5));
        seed("9830009417", "بانک ملی\nانتقال:1,250,000-\nحساب:10004\nمانده:8,750,000\n0826-16:35",
            persian(1404, 8, 26, 16, 45));

        assertEquals(2, BalanceData.scanHistory(ctx));
        assertEquals(0, BalanceData.scanHistory(ctx));
        List<Transaction> transactions = BalanceData.readTransactions(ctx);
        assertEquals(2, transactions.size());
        java.util.Map<String, String> reasons = BalanceData.readReasons(ctx);
        Transaction subsidy = transactionOfAmount(transactions, 3_200_000L);
        assertEquals("Melli", subsidy.bank);
        assertEquals("10003", subsidy.account);
        assertEquals("یارانه", reasons.get(BalanceData.noteKey(subsidy)));
        assertEquals(persian(1404, 8, 25, 20, 50), subsidy.date);
        Transaction transfer = transactionOfAmount(transactions, -1_250_000L);
        assertEquals("Melli", transfer.bank);
        assertEquals("10004", transfer.account);
        assertEquals("انتقال", reasons.get(BalanceData.noteKey(transfer)));
        assertEquals(persian(1404, 8, 26, 16, 35), transfer.date);
    }

    @Test public void injectorTxScenario_melliLabeledSigns_recordedExactlyPerAccount() throws Exception {
        // The user-reported Melli layout: "<label>:<amount><sign>" with the sign trailing the number
        // and no "مبلغ:"/"واریز:" label or unit. The amount and its sign come from the message itself,
        // so the chronologically-first movement of each account is recorded exactly instead of being
        // dropped by the balance-delta (which needs a previous balance it cannot have for the first).
        String sender = "9830009417";
        seed(sender, "\u0627\u0646\u062A\u0642\u0627\u0644\u06CC:1,000,000-\n"
            + "\u062D\u0633\u0627\u0628:10001\n"
            + "\u0645\u0627\u0646\u062F\u0647:7,408,835\n"
            + "0629-17:09", T);
        seed(sender, "\u0627\u0646\u062A\u0642\u0627\u0644\u06CC:1,000,000-\n"
            + "\u062D\u0633\u0627\u0628:10001\n"
            + "\u0645\u0627\u0646\u062F\u0647:1,458,835\n"
            + "0629-17:23", T + 1000);
        seed(sender, "\u062F\u0631\u06CC\u0627\u0641\u062A \u06CC\u0627\u0631\u0627\u0646\u0647:7,700,000+\n"
            + "\u062D\u0633\u0627\u0628:10002\n"
            + "\u0645\u0627\u0646\u062F\u0647:54,740,784\n"
            + "0620-23:12", T + 2000);
        seed(sender, "\u062E\u0631\u06CC\u062F\u0627\u06CC\u0646\u062A\u0631\u0646\u062A\u06CC:7,600,000-\n"
            + "\u062D\u0633\u0627\u0628:10002\n"
            + "\u0645\u0627\u0646\u062F\u0647:1,540,784\n"
            + "0620-23:13", T + 3000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(4, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(4, txs.size());
        long acct1 = 0, acct2 = 0;
        for (Transaction t : txs) {
            assertEquals("Melli", t.bank);
            if ("10001".equals(t.account)) acct1 += t.amount;
            else if ("10002".equals(t.account)) acct2 += t.amount;
            else fail("unexpected account " + t.account);
        }
        assertEquals(-2000000L, acct1);   // two -1,000,000 transfers on account 10001
        assertEquals(100000L, acct2);     // +7,700,000 deposit then -7,600,000 purchase on 10002
    }

    @Test public void tejaratAndParsianAccountMovements_splitPerAccount() throws Exception {
        // Tejarat (the "حساب:" line) and Parsian (the opening account line) also state their account
        // number in the real messages, so their histories split per account like Melli/Mellat.
        seed("TejaratBank", TEJARAT_WITHDRAWAL, T);
        seed("PARSIANBANK", PARSIAN_WITHDRAWAL, T + 1000);
        seed("TejaratBank", "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A* \n"
            + "\u062D\u0633\u0627\u0628: 01351234567891 \n"
            + "\u0648\u0627\u0631\u06CC\u0632: 805,000,000 \u0631\u06CC\u0627\u0644 \n"
            + "\u0627\u0632 \u0637\u0631\u06CC\u0642: \u0633\u0627\u0645\u0627\u0646\u0647 \u067E\u0644 (\u067E\u0631\u062F\u0627\u062E\u062A \u0644\u062D\u0638\u0647 \u0627\u06CC)  \n"
            + "\u0645\u0627\u0646\u062F\u0647: 2,533,435,016 \u0631\u06CC\u0627\u0644 \n"
            + "1405/06/06\n00:08", T + 2000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(3, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(3, txs.size());
        int tejaratA = 0, tejaratB = 0, parsian = 0;
        for (Transaction t : txs) {
            switch (t.bank) {
                case "Tejarat":
                    if ("01351234567890".equals(t.account)) tejaratA += t.amount;
                    else if ("01351234567891".equals(t.account)) tejaratB += t.amount;
                    else fail("unexpected Tejarat account " + t.account);
                    break;
                case "Parsian":
                    if ("30101234567890".equals(t.account)) parsian += t.amount;
                    else fail("unexpected Parsian account " + t.account);
                    break;
                default: fail("unexpected bank " + t.bank);
            }
        }
        assertEquals(-490098000L, tejaratA);
        assertEquals(805000000L, tejaratB);
        assertEquals(-500000L, parsian);
    }

    // ============================================================
    // Exact-duplicate messages are one entry
    // ============================================================

    @Test public void recurringIdenticalBody_keepsSeparateEventsAndAnnotationsAcrossRescan() throws Exception {
        seed("500095", DEPOSIT, T);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction first = BalanceData.readTransactions(ctx).get(0);
        BalanceData.setNote(ctx, first, "first occurrence");
        BalanceData.setTags(ctx, first, Collections.singletonList("first"));
        seed("500095", DEPOSIT, T + 86_400_000L);
        awaitRows("500095", DEPOSIT, 2);
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        Transaction later = saved.get(1);
        assertFalse(BalanceData.noteKey(first).equals(BalanceData.noteKey(later)));
        assertNull(BalanceData.getNote(ctx, later));
        assertTrue(BalanceData.getTags(ctx, later).isEmpty());
        prefs().edit().putInt(BalanceData.KEY_HISTORY_SCHEMA, 1).commit();
        BalanceData.scanHistory(ctx);
        assertEquals(2, BalanceData.readTransactions(ctx).size());
        assertEquals("first occurrence", BalanceData.getNote(ctx, first));
        assertEquals(Collections.singletonList("first"), BalanceData.getTags(ctx, first));
    }

    @Test public void reliableEventTimesAndReferences_doNotCollapseRepeatedBalances() throws Exception {
        long arrival = at(2026, 8, 30, 12, 0);
        seed("TejaratBank", TEJARAT_DEPOSIT, arrival);
        seed("TejaratBank", TEJARAT_DEPOSIT.replace("00:08", "00:09"), arrival + 1000);
        seed("500095", DEPOSIT + " شماره پیگیری:123456", arrival + 2000);
        seed("500095", DEPOSIT + " شماره پیگیری:654321", arrival + 3000);
        assertEquals(4, BalanceData.scanHistory(ctx));
        assertEquals(4, BalanceData.readTransactions(ctx).size());
    }

    @Test public void schemaUpgrade_migratesLegacyNotesAndTagsButKeepsDeletedMessage() throws Exception {
        seed("500095", DEPOSIT, T + 1000);
        Transaction present = new Transaction("Saman", null, T + 1000, 200000L, 3000000L,
            BalanceData.messageSig("500095", DEPOSIT), BalanceData.contentHash("500095", DEPOSIT));
        Transaction deleted = new Transaction("Saman", null, T - 86_400_000L, 200000L, 3000000L,
            present.sig, present.content);
        BalanceData.writeTransactions(ctx, java.util.Arrays.asList(present, deleted));
        // The old content identity could annotate both events. It must not be guessed onto the
        // surviving source's new identity, or removed from the deleted-message row.
        BalanceData.setNote(ctx, deleted, "legacy shared note");
        BalanceData.setTags(ctx, deleted, Collections.singletonList("legacy"));
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        Transaction reparsed = saved.get(0);
        assertTrue(reparsed.sig.startsWith("e2:"));
        assertNull(BalanceData.getNote(ctx, reparsed));
        assertTrue(BalanceData.getTags(ctx, reparsed).isEmpty());
        assertEquals("legacy shared note", BalanceData.getNote(ctx, deleted));
        assertEquals(Collections.singletonList("legacy"), BalanceData.getTags(ctx, deleted));
    }

    @Test public void schemaUpgrade_uniqueLegacyMetadataFollowsItsEvent() throws Exception {
        seed("500095", DEPOSIT, T + 1000);
        Transaction legacy = new Transaction("Saman", null, T + 1000, 200000L, 3000000L,
            BalanceData.messageSig("500095", DEPOSIT), BalanceData.contentHash("500095", DEPOSIT));
        BalanceData.writeTransactions(ctx, Collections.singletonList(legacy));
        BalanceData.setNote(ctx, legacy, "legacy note");
        BalanceData.setTags(ctx, legacy, Collections.singletonList("legacy tag"));
        prefs().edit().putLong(BalanceData.KEY_HISTORY_THROUGH, T + 1000)
            .putInt(BalanceData.KEY_HISTORY_RULES_VERSION, BalanceData.historyRulesVersion())
            .putInt(BalanceData.KEY_HISTORY_SCHEMA, 1).commit();
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(1, saved.size());
        assertEquals("legacy note", BalanceData.getNote(ctx, saved.get(0)));
        assertEquals(Collections.singletonList("legacy tag"), BalanceData.getTags(ctx, saved.get(0)));
        assertNull(BalanceData.readNotes(ctx).get(BalanceData.noteKey(legacy)));
    }

    @Test public void schemaUpgrade_ambiguousSharedAnnotationStaysUnattached() throws Exception {
        seed("500095", DEPOSIT, T);
        seed("500095", DEPOSIT, T + 86_400_000L);
        awaitRows("500095", DEPOSIT, 2);
        String signature = BalanceData.messageSig("500095", DEPOSIT);
        String content = BalanceData.contentHash("500095", DEPOSIT);
        Transaction first = new Transaction("Saman", null, T, 200000L, 3000000L, signature, content);
        Transaction later = new Transaction("Saman", null, T + 86_400_000L, 200000L, 3000000L,
            signature, content);
        BalanceData.writeTransactions(ctx, java.util.Arrays.asList(first, later));
        BalanceData.setNote(ctx, first, "uncertain event");
        BalanceData.setTags(ctx, first, Collections.singletonList("uncertain"));
        assertEquals(2, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        for (Transaction transaction : saved) {
            assertNull(BalanceData.getNote(ctx, transaction));
            assertTrue(BalanceData.getTags(ctx, transaction).isEmpty());
        }
        assertEquals("uncertain event", BalanceData.readNotes(ctx).get(BalanceData.noteKey(first)));
        assertEquals(Collections.singletonList("uncertain"),
            BalanceData.readTags(ctx).get(BalanceData.noteKey(first)));
    }

    @Test public void schemaUpgrade_orphanLegacyAnnotationReattachesOnlyToUniqueSource() throws Exception {
        seed("500095", DEPOSIT, T + 1000);
        Transaction legacy = new Transaction("Saman", null, T + 1000, 200000L, 3000000L,
            BalanceData.messageSig("500095", DEPOSIT), BalanceData.contentHash("500095", DEPOSIT));
        // Models metadata restored without transactions, or a pre-upgrade keep-notes reset.
        BalanceData.setNote(ctx, legacy, "kept before upgrade");
        BalanceData.setTags(ctx, legacy, Collections.singletonList("kept"));
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction saved = BalanceData.readTransactions(ctx).get(0);
        assertEquals("kept before upgrade", BalanceData.getNote(ctx, saved));
        assertEquals(Collections.singletonList("kept"), BalanceData.getTags(ctx, saved));
        assertNull(BalanceData.readNotes(ctx).get(BalanceData.noteKey(legacy)));
    }

    @Test public void contentReparse_correctsNonNullAccountAmountAndDateWithSourceProof() throws Exception {
        long arrival = at(2026, 8, 30, 12, 0);
        seed("TejaratBank", TEJARAT_DEPOSIT, arrival);
        Transaction old = new Transaction("Tejarat", "wrong-account", arrival - 1000, -42L, 2533435016L,
            "old-parser-signature", BalanceData.contentHash("TejaratBank", TEJARAT_DEPOSIT));
        BalanceData.writeTransactions(ctx, Collections.singletonList(old));
        BalanceData.setNote(ctx, old, "corrected source");
        BalanceData.setTags(ctx, old, Collections.singletonList("keep"));
        SourceStore.Source source = SourceStore.capture(ctx, "TejaratBank", TEJARAT_DEPOSIT,
            arrival, BankRules.VERSION);
        SourceStore.observeTransaction(ctx, source, 0, old);
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(1, saved.size());
        assertEquals("01351234567890", saved.get(0).account);
        assertEquals(805000000L, saved.get(0).amount);
        assertEquals(persian(1405, 6, 6, 0, 8), saved.get(0).date);
        assertEquals("corrected source", BalanceData.getNote(ctx, saved.get(0)));
        assertEquals(Collections.singletonList("keep"), BalanceData.getTags(ctx, saved.get(0)));
    }

    @Test public void normalizationUpgrade_legacyDigestAndDateAreReplacedUsingSourceProof()
            throws Exception {
        Calendar day = Calendar.getInstance();
        day.add(Calendar.DAY_OF_MONTH, -1);
        int year = day.get(Calendar.YEAR);
        int month = day.get(Calendar.MONTH) + 1;
        int date = day.get(Calendar.DAY_OF_MONTH);
        String body = DEPOSIT + "\n" + String.format(Locale.US,
            "%04d/%02d/%02d 12\uFF1A30", year, month, date);
        long arrival = at(year, month, date, 13, 0);
        long midnight = at(year, month, date, 0, 0);
        long correctedDate = at(year, month, date, 12, 30);
        // v1.21.0 recognized the full Gregorian date but not this fullwidth clock colon,
        // so the saved parse was midnight. Its content hash did not apply NFKC either.
        assertFalse(java.util.regex.Pattern.compile(
            "(?<![0-9])([0-9]{1,2}):([0-9]{2})(?::([0-9]{2}))?(?![0-9])")
            .matcher(body).find());
        String oldContent = v121ContentHash("500095", body);
        String oldSignature = v121Digest("500095|200000|3000000");
        assertEquals(oldSignature, BalanceData.messageSig("500095", body));
        assertFalse(oldContent.equals(BalanceData.contentHash("500095", body)));
        assertEquals(correctedDate, MessageDate.eventTime(body, arrival, BankRules.calendar("Saman")));
        seed("500095", body, arrival);

        Transaction old = new Transaction("Saman", null, midnight, 200000L, 3000000L,
            oldSignature, oldContent);
        assertTrue(BalanceData.writeTransactions(ctx, Collections.singletonList(old)));
        BalanceData.setNote(ctx, old, "before normalization upgrade");
        BalanceData.setTags(ctx, old, Collections.singletonList("keep"));
        SourceStore.Source source = SourceStore.capture(ctx, "500095", body, arrival, 0);
        assertNotNull(source);
        assertTrue(SourceStore.observeTransaction(ctx, source, 0, old));
        assertEquals(1L, SourceStore.transactionObservationCount(ctx));
        prefs().edit().putInt(BalanceData.KEY_HISTORY_SCHEMA, 1)
            .remove(BalanceData.KEY_HISTORY_RULES_VERSION).commit();

        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals("a changed digest must not hide the old physical-source observation", 1, saved.size());
        Transaction corrected = saved.get(0);
        assertEquals(correctedDate, corrected.date);
        assertEquals(200000L, corrected.amount);
        assertEquals("before normalization upgrade", BalanceData.getNote(ctx, corrected));
        assertEquals(Collections.singletonList("keep"), BalanceData.getTags(ctx, corrected));
        assertNull(BalanceData.readNotes(ctx).get(BalanceData.noteKey(old)));
        assertTrue(BalanceData.readTags(ctx).getOrDefault(BalanceData.noteKey(old),
            Collections.emptyList()).isEmpty());
        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    @Test public void lateMovementWithInconsistentBalance_doesNotInheritResidualNote() throws Exception {
        seed("TejaratBank", TEJARAT_DEPOSIT, at(2026, 8, 30, 9, 0));
        seed("TejaratBank", TEJARAT_WITHDRAWAL, at(2026, 8, 30, 10, 0));
        assertEquals(2, BalanceData.scanHistory(ctx));
        Residual gap = Residual.between(BalanceData.readTransactions(ctx)).get(0);
        BalanceData.setNote(ctx, gap, "the original missing withdrawal");
        seed("TejaratBank", TEJARAT_LATE_MOVEMENT.replace("498,563,016", "700,000,000"),
            at(2026, 9, 10, 9, 0));
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals("a bad intermediate balance leaves opposite gaps, not a proven closure", 2,
            Residual.between(saved).size());
        for (Transaction transaction : saved)
            if (transaction.amount == gap.amount) assertNull(BalanceData.getNote(ctx, transaction));
        assertEquals("the original missing withdrawal", BalanceData.getNote(ctx, gap));
    }

    @Test public void fullReparse_unrelatedQualifiedOrphanAtSameTimestampKeepsItsOwnAnnotations()
            throws Exception {
        String deletedBody = "واریز: 999,999 ریال\nمانده: 1,500,000 ریال";
        Transaction orphan = BalanceData.parseMovement("Saman", "500095", deletedBody, T, false, 0);
        assertNotNull(orphan);
        assertTrue("use a real qualified event signature, not an abbreviated fixture",
            orphan.sig.startsWith("e2:"));
        assertTrue(BalanceData.writeTransactions(ctx, Collections.singletonList(orphan)));
        BalanceData.setNote(ctx, orphan, "belongs only to the deleted message");
        BalanceData.setTags(ctx, orphan, Collections.singletonList("retained"));
        // Only the unrelated message is present. A common bank/account/date is not source proof.
        seed("500095", DEPOSIT, T);
        prefs().edit().remove(BalanceData.KEY_HISTORY_RULES_VERSION).commit();
        assertEquals(1, BalanceData.scanHistory(ctx));

        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals("the same-timestamp budget must not replace a known different event", 2, saved.size());
        Transaction present = null;
        Transaction retained = null;
        for (Transaction transaction : saved) {
            if (orphan.sig.equals(transaction.sig)) retained = transaction;
            if (transaction.amount == 200000L) present = transaction;
        }
        assertNotNull(retained);
        assertNotNull(present);
        assertEquals("belongs only to the deleted message", BalanceData.getNote(ctx, retained));
        assertEquals(Collections.singletonList("retained"), BalanceData.getTags(ctx, retained));
        assertNull("an unrelated fresh event must not inherit the orphan's note",
            BalanceData.getNote(ctx, present));
        assertTrue(BalanceData.getTags(ctx, present).isEmpty());
        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals(2, BalanceData.readTransactions(ctx).size());
    }

    @Test public void fullReparse_accountDiscoveryDoesNotClaimAnUnrelatedQualifiedEventByAmount()
            throws Exception {
        String deletedBody = "واریز:200,000 ریال\nمانده:1,500,000 ریال";
        Transaction orphan = BalanceData.parseMovement("Tejarat", "TejaratBank", deletedBody,
            T, false, 0);
        assertNotNull(orphan);
        assertNull(orphan.account);
        assertTrue(orphan.sig.startsWith("e2:"));
        assertTrue(BalanceData.writeTransactions(ctx, Collections.singletonList(orphan)));
        BalanceData.setNote(ctx, orphan, "not the newly recognized account");
        seed("TejaratBank", "حساب:01351234567890\nواریز:200,000 ریال\nمانده:3,000,000 ریال", T);
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals("account discovery still needs identity evidence for a qualified event", 2, saved.size());
        for (Transaction transaction : saved) {
            if (transaction.account == null)
                assertEquals("not the newly recognized account", BalanceData.getNote(ctx, transaction));
            else {
                assertEquals("01351234567890", transaction.account);
                assertNull(BalanceData.getNote(ctx, transaction));
            }
        }
    }

    /** v1.21.0 contentHash normalization, independent of today's parser normalization rules. */
    private static String v121ContentHash(String sender, String body) throws Exception {
        String raw = body.replace("\u066C", ",").replace("\u060C", ",");
        StringBuilder normalized = new StringBuilder(raw.length());
        for (char c : raw.toCharArray()) {
            if (c >= '\u06F0' && c <= '\u06F9') normalized.append((char) ('0' + c - '\u06F0'));
            else if (c >= '\u0660' && c <= '\u0669') normalized.append((char) ('0' + c - '\u0660'));
            else if (c == '\u064A' || c == '\u06CC') normalized.append('\u06CC');
            else if (c == '\u0643') normalized.append('\u06A9');
            else normalized.append(c);
        }
        return v121Digest(sender + "|" + normalized.toString().trim().replaceAll("\\s+", " "));
    }

    private static String v121Digest(String value) throws Exception {
        byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder out = new StringBuilder(32);
        for (int i = 0; i < 16; i++) {
            int b = hash[i] & 0xFF;
            out.append(Character.forDigit(b >>> 4, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return out.toString();
    }

    @Test public void replayRepairsSourcedReasonEvenWhenTransactionAlreadyCommitted() throws Exception {
        seed(BluMessages.SENDER, BluMessages.TOPUP, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction saved = BalanceData.readTransactions(ctx).get(0);
        String reason = BalanceData.readReasons(ctx).get(BalanceData.noteKey(saved));
        assertNotNull(reason);
        BalanceData.writeReasons(ctx, Collections.emptyMap());
        prefs().edit().putLong(BalanceData.KEY_HISTORY_THROUGH, T)
            .putLong(BalanceData.KEY_HISTORY_RAW_THROUGH, T)
            .putLong(BalanceData.KEY_HISTORY_ID, 0).commit();
        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertEquals(reason, BalanceData.readReasons(ctx).get(BalanceData.noteKey(saved)));
    }

    @Test public void lateDatedMovement_doesNotRegressNextClocklessDeltaSeed() throws Exception {
        seed("TejaratBank", TEJARAT_DEPOSIT.replace("1405/06/06", "1405/06/08"),
            at(2026, 8, 30, 11, 0));
        assertEquals(1, BalanceData.scanHistory(ctx));
        seed("TejaratBank", TEJARAT_WITHDRAWAL, at(2026, 8, 31, 9, 0));
        assertEquals(1, BalanceData.scanHistory(ctx));
        seed("TejaratBank", "حساب: 01351234567890\nبرداشت انجام شد\nمانده: 2,532,435,016 ریال",
            at(2026, 8, 31, 10, 0));
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(3, saved.size());
        assertEquals(-1000000L, saved.get(2).amount);
    }

    @Test public void replayRepairsMissingBalanceSeedAfterTransactionCommit() throws Exception {
        seed("+9815560001", MELLAT_TRANSFER, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        DataGeneration.dataPrefs(ctx).edit().remove(BalanceData.KEY_HISTORY_LAST_BALANCE).commit();
        prefs().edit().putLong(BalanceData.KEY_HISTORY_THROUGH, T)
            .putLong(BalanceData.KEY_HISTORY_RAW_THROUGH, T)
            .putLong(BalanceData.KEY_HISTORY_ID, 0).commit();
        assertEquals(0, BalanceData.scanHistory(ctx));
        seed("+9815560001", MELLAT_DELTA, T + 2000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        assertEquals(-5000000L, saved.get(1).amount);
    }

    @Test public void exactDuplicateMessage_deliveredTwice_countsOnce() throws Exception {
        seed("500095", DEPOSIT + " \u0645\u0627\u0644 A", T + 1000);
        seed("500095", DEPOSIT + " \u0645\u0627\u0644 A", T + 1100);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        assertEquals(1, BalanceData.readTransactions(ctx).size());
        int again = BalanceData.scanHistory(ctx);
        assertEquals(0, again);
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    @Test public void sameAmountDifferentMessage_stillTwoEntries() throws Exception {
        // Two genuinely different movements of the same amount on the same day: the fingerprints must
        // differ because each message reports a different resulting balance.
        seed("500095", DEPOSIT + " \u06A9\u0627\u0631\u062A 1234", T + 1000);
        seed("500095", DEPOSIT.replace("3,000,000", "3,200,000") + " \u06A9\u0627\u0631\u062A 5678", T + 1500);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        assertEquals(2, BalanceData.readTransactions(ctx).size());
    }

    @Test public void sameAmountMovements_sameDay_bothCapturedWhenBalanceMoves() throws Exception {
        // Two genuine deposits of the same value, same day, same bank: the resulting balances differ,
        // so both are real history and neither may be swallowed by dedup.
        seed("500095",
            "\u0645\u0628\u0644\u063A 200,000 \u0631\u06CC\u0627\u0644 \u0648\u0627\u0631\u06CC\u0632 \u0634\u062F\u060C \u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000 \u0631\u06CC\u0627\u0644", T + 1000);
        seed("500095",
            "\u0645\u0628\u0644\u063A 200,000 \u0631\u06CC\u0627\u0644 \u0648\u0627\u0631\u06CC\u0632 \u0634\u062F\u060C \u0645\u0648\u062C\u0648\u062F\u06CC: 1,200,000 \u0631\u06CC\u0627\u0644", T + 1000);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        assertEquals(2, BalanceData.readTransactions(ctx).size());
    }

    @Test public void bankDoubleDelivery_sameBalance_dedupedDespiteDifferentRef() throws Exception {
        // A bank that mistakenly sends a purchase SMS twice (once per card line in the same message,
        // or a redelivery) keeps the same resulting balance; the fingerprint must collapse them even
        // though the volatile reference/card text differs.
        seed("b.pasargad",
            "\u0645\u0628\u0644\u063A 200,000 \u0631\u06CC\u0627\u0644 \u0628\u0627 \u06A9\u0627\u0631\u062A 1234 \u062E\u0631\u06CC\u062F \u0634\u062F\u060C \u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000 \u0631\u06CC\u0627\u0644", T + 1000);
        seed("b.pasargad",
            "\u0645\u0628\u0644\u063A 200,000 \u0631\u06CC\u0627\u0644 \u0628\u0627 \u06A9\u0627\u0631\u062A 9876 \u062E\u0631\u06CC\u062F \u0634\u062F\u060C \u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000 \u0631\u06CC\u0627\u0644", T + 1100);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    @Test public void rulesReparse_deletedCanonicalDeliveryKeepsOneEventAndItsAnnotations() throws Exception {
        String firstBody = "مبلغ 200,000 ریال با کارت 1234 خرید شد، موجودی: 1,000,000 ریال";
        String secondBody = firstBody.replace("1234", "9876");
        seed("b.pasargad", firstBody, T + 1000);
        seed("b.pasargad", secondBody, T + 1100);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction canonical = BalanceData.readTransactions(ctx).get(0);
        assertEquals(T + 1000, canonical.date);
        BalanceData.setNote(ctx, canonical, "one purchase");
        BalanceData.setTags(ctx, canonical, Collections.singletonList("purchase"));
        clearInbox();
        seed("b.pasargad", secondBody, T + 1100);
        prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
            BalanceData.historyRulesVersion() - 1).commit();
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(1, saved.size());
        assertEquals(T + 1100, saved.get(0).date);
        assertEquals("one purchase", BalanceData.getNote(ctx, saved.get(0)));
        assertEquals(Collections.singletonList("purchase"), BalanceData.getTags(ctx, saved.get(0)));
        assertNull(BalanceData.readNotes(ctx).get(BalanceData.noteKey(canonical)));
    }

    @Test public void legacySiglessEntries_areMigratedOnUpgradeRescan() throws Exception {
        // History written by the previous version had no fingerprints. A full upgrade re-scan rebuilds
        // from the messages still in the inbox, so the legacy entry is replaced by the fingerprinted
        // parse of its own message — exactly one entry, never a copy added on top.
        seed("500095", DEPOSIT, T + 1000);
        List<Transaction> legacy = new java.util.ArrayList<>();
        legacy.add(new Transaction("Saman", T + 1000, 200000L, null));
        BalanceData.writeTransactions(ctx, legacy);
        BalanceData.setNote(ctx, legacy.get(0), "legacy note");

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertNotNull(txs.get(0).sig);
        assertEquals("legacy note", BalanceData.getNote(ctx, txs.get(0)));
        assertNull(BalanceData.getNote(ctx, legacy.get(0)));
    }

    // ============================================================
    // Independence from the balance scan
    // ============================================================

    @Test public void balanceScan_leavesTransactionsAndHistoryWatermarkUntouched() throws Exception {
        seed("500095", DEPOSIT, T + 1000);

        java.util.LinkedHashMap<String, Bank> saved = new java.util.LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);

        assertEquals(0, BalanceData.readTransactions(ctx).size());
        assertEquals(0, historyWatermark());

        int added = BalanceData.scanHistory(ctx);
        assertEquals(1, added);
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    // ============================================================
    // Reverse-arrival movements (fee before/after its transfer)
    // ============================================================

    @Test public void sameScan_reversedFeeBeforeTransfer_storesTrueOrder() throws Exception {
        // Resalat sent the fee (resulting balance 2,279,505,033) BEFORE the transfer it belongs to
        // (2,279,545,033). The fee is the true-newest event, but arrived first: the stored history
        // must follow the chain, not the arrival order.
        seed("2000474701", RESALAT_WITHDRAWAL_2, T);
        seed("2000474701", RESALAT_WITHDRAWAL_1, T + 500);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(-40000L, txs.get(0).amount);          // fee (true newest)
        assertEquals(-200000000L, txs.get(1).amount);      // transfer (true oldest)
    }

    @Test public void sameScan_reversedTransferBeforeFee_currentBalanceIsTransfer() throws Exception {
        // Mellat sent the transfer (77,222,945) BEFORE its fee (177,222,945). Last balance is stored
        // for the chain-end bank and a later message must measure from it.
        seed("+9815560001", MELLAT_TRANSFER, T);
        seed("+9815560001", MELLAT_FEE, T + 500);

        int added = BalanceData.scanHistory(ctx);

        assertEquals(2, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(-100000000L, txs.get(0).amount);      // transfer (true newest)
        assertEquals(-10000L, txs.get(1).amount);          // fee (true oldest)
    }

    @Test public void splitScan_feeArrivesBeforeTransfer_feeStaysNewest() throws Exception {
        seed("2000474701", RESALAT_WITHDRAWAL_2, T);       // fee arrives first, scanned alone
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(-40000L, txs.get(0).amount);

        seed("2000474701", RESALAT_WITHDRAWAL_1, T + 500); // transfer in a later scan
        int second = BalanceData.scanHistory(ctx);

        assertEquals(1, second);
        txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(-40000L, txs.get(0).amount);          // fee stays the true-newest entry
        assertEquals(-200000000L, txs.get(1).amount);      // transfer sits below it
    }

    @Test public void splitScan_transferBeforeFee_transferStaysNewest() throws Exception {
        seed("+9815560001", MELLAT_TRANSFER, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(-100000000L, txs.get(0).amount);

        seed("+9815560001", MELLAT_FEE, T + 2000);
        int second = BalanceData.scanHistory(ctx);

        assertEquals(1, second);
        txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(-100000000L, txs.get(0).amount);      // transfer (true newest) stays on top
        assertEquals(-10000L, txs.get(1).amount);          // fee placed below it
    }

    @Test public void splitScan_accountBearingFeeAndTransfer_feePlacedUnderTransfer() throws Exception {
        // Same reversed-pair arrival as splitScan_transferBeforeFee, but on Melli messages that state
        // account 10001. Window and chain fingerprints must fold the account so the fee is placed next
        // to its account-bearing stored sibling instead of being appended on top (the fee and transfer
        // arrive in reverse order, so a broken fingerprint leaves them back-to-front).
        String sender = "9830009417";
        seed(sender, MELLI_ACCT_TRANSFER, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(-100000000L, txs.get(0).amount);

        seed(sender, MELLI_ACCT_FEE, T + 2000);
        int second = BalanceData.scanHistory(ctx);

        assertEquals(1, second);
        txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals("10001", txs.get(0).account);
        assertEquals(-100000000L, txs.get(0).amount);      // transfer (true newest) stays on top
        assertEquals(-10000L, txs.get(1).amount);          // fee placed below it
    }

    @Test public void splitScan_deltaAfterReversedPair_measuredFromTrueNewestBalance() throws Exception {
        // The fee's stated balance (177M) must never seed the delta chain: after the reversed pair the
        // account's real value is the transfer's 77M, so a later delta message (72,222,945) records a
        // -5M movement, not -105M.
        seed("+9815560001", MELLAT_TRANSFER, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        seed("+9815560001", MELLAT_FEE, T + 2000);
        assertEquals(1, BalanceData.scanHistory(ctx));

        seed("+9815560001", MELLAT_DELTA, T + 3000);
        int third = BalanceData.scanHistory(ctx);

        assertEquals(1, third);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(3, txs.size());
        assertEquals(-5000000L, txs.get(2).amount);        // 77,222,945 - 72,222,945
    }

    // ============================================================
    // Rules-version change (full re-scan)
    // ============================================================

    @Test public void rulesBump_reprocessesPresentMovement_correctingStaleEntry() throws Exception {
        // A message still in the inbox must be re-parsed under the current rules after a rules-version
        // change, replacing the stale entry the old rules recorded instead of being deduped against it.
        seed("500095", DEPOSIT, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        BalanceData.writeTransactions(ctx, java.util.Arrays.asList(
            new Transaction("Saman", T + 1000, 999_999L, "stale-sig")));
        prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
            BalanceData.historyRulesVersion() - 1).commit();

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(200000L, txs.get(0).amount);
        assertFalse("stale-sig".equals(txs.get(0).sig));
        assertEquals(BalanceData.historyRulesVersion(),
            prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
    }

    @Test public void rulesBump_reprocessesPresent_whileKeepingDeletedMessagesInHistory() throws Exception {
        // The deposit is deleted from the inbox before the rules bump: its transaction is an orphan
        // and must stay in history. The present withdrawal is re-processed. Nothing is lost, nothing
        // is doubled.
        seed("500095", DEPOSIT, T + 1000);
        seed("500095", WITHDRAWAL, T + 2000);
        assertEquals(2, BalanceData.scanHistory(ctx));
        assertEquals(2, BalanceData.readTransactions(ctx).size());

        clearInbox();
        seed("500095", WITHDRAWAL, T + 2000);
        prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
            BalanceData.historyRulesVersion() - 1).commit();

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(-120000L, txs.get(0).amount);   // present withdrawal re-processed, newest first
        assertEquals(200000L, txs.get(1).amount);    // deleted deposit preserved as an orphan
        assertEquals(BalanceData.historyRulesVersion(),
            prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
    }

    @Test public void rulesBump_emptyInbox_keepsAllStoredHistory() throws Exception {
        // Every message is deleted before the rules bump: all stored transactions are orphans and
        // must survive untouched.
        seed("500095", DEPOSIT, T + 1000);
        seed("500095", WITHDRAWAL, T + 2000);
        assertEquals(2, BalanceData.scanHistory(ctx));

        clearInbox();
        prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
            BalanceData.historyRulesVersion() - 1).commit();

        int added = BalanceData.scanHistory(ctx);

        assertEquals(0, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(1, amountsOf(txs, 200000L));
        assertEquals(1, amountsOf(txs, -120000L));
    }

    @Test public void rulesUpgradeKeepsHiddenMellatSeed() throws Exception {
        seed(MELLAT_SENDER, MELLAT_OPENING_BALANCE, T);
        seed("500095", DEPOSIT, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        String cached = DataGeneration.dataPrefs(ctx)
            .getString(BalanceData.KEY_HISTORY_LAST_BALANCE, null);
        assertNotNull(cached);
        assertEquals(1_000L, new org.json.JSONObject(BalanceData.decryptStorePayload(cached))
            .getJSONObject("Mellat").getLong("b"));
        markHistoryRulesOutdated(T + 1000);

        Context inbox = withoutInboxArrival(T);
        assertTrue(BalanceData.scanHistoryOutcome(inbox, null).succeeded());
        assertEquals(BalanceData.historyRulesVersion(),
            prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
        assertEquals(T + 1000, historyWatermark());

        seed(MELLAT_SENDER, MELLAT_DELTA.replace("72,222,945", "900"), T + 2000);
        assertEquals(1, BalanceData.scanHistory(inbox));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        assertEquals("Saman", transactionOfAmount(saved, 200_000L).bank);
        Transaction payment = transactionOfAmount(saved, -100L);
        assertEquals("Mellat", payment.bank);
        assertEquals(Long.valueOf(900L), payment.balance);
    }

    @Test public void reRead_keepsClocklessDeltaWhenPrecedingSmsIsDeleted() throws Exception {
        String sender = "+9815560001";
        String opening = "مانده حساب: 1,000";
        String middle = MELLAT_DELTA.replace("72,222,945", "900");
        String latest = MELLAT_DELTA.replace("72,222,945", "800");
        seed(sender, opening, T);
        seed(sender, middle, T + 1000);
        seed(sender, latest, T + 2000);

        assertEquals(2, BalanceData.scanHistory(ctx));
        List<Transaction> before = BalanceData.readTransactions(ctx);
        assertEquals(2, before.size());
        assertEquals(2, amountsOf(before, -100L));
        assertEquals(T + 2000, before.get(0).date);
        String note = "keep the final payment note";
        BalanceData.setNote(ctx, before.get(0), note);
        assertEquals(note, BalanceData.getNote(ctx, before.get(0)));
        // Older observations can remain in the source archive after the visible history is fixed.
        Transaction retained = before.get(0);
        SourceStore.Source lastSource = SourceStore.capture(ctx, sender, latest, T + 2000, 0);
        assertTrue(SourceStore.observeTransaction(ctx, lastSource, 0,
            new Transaction(retained.bank, retained.account, retained.date, -300L,
                retained.balance, retained.sig, retained.content)));

        // Rebuild only the synthetic inbox, leaving the 900 SMS and its parse in the archive.
        clearInbox();
        seed(sender, opening, T);
        seed(sender, latest, T + 2000);
        assertEquals(3L, SourceStore.sourceCount(ctx));

        assertTrue(BalanceData.reReadBankMessages(ctx, new java.util.LinkedHashMap<>(), null).succeeded());
        List<Transaction> after = BalanceData.readTransactions(ctx);
        assertEquals(2, after.size());
        Transaction last = after.get(0);
        assertEquals(T + 2000, last.date);
        assertEquals(Long.valueOf(800L), last.balance);
        assertEquals("The same SMS must keep the amount already retained in History", -100L, last.amount);
        assertEquals(note, BalanceData.getNote(ctx, last));
        assertEquals(T + 1000, after.get(1).date);
        assertEquals(-100L, after.get(1).amount);
    }

    @Test public void reRead_correctsClocklessDeltaWhenInterveningSmsReturns() throws Exception {
        String sender = "+9815560001";
        String baseline = "مانده حساب: 1,000";
        String payment = MELLAT_DELTA.replace("72,222,945", "800");
        seed(sender, baseline, T);
        seed(sender, baseline, T + 500);
        seed(sender, payment, T + 2000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction saved = BalanceData.readTransactions(ctx).get(0);
        assertEquals(-200L, saved.amount);
        BalanceData.setNote(ctx, saved, "keep this payment note");

        // Only the older copy of the baseline goes away; the actual predecessor stays visible.
        clearInbox();
        seed(sender, baseline, T + 500);
        seed(sender, MELLAT_DELTA.replace("72,222,945", "900"), T + 1000);
        seed(sender, payment, T + 2000);
        assertTrue(BalanceData.reReadBankMessages(ctx, new java.util.LinkedHashMap<>(), null).succeeded());
        List<Transaction> after = BalanceData.readTransactions(ctx);
        assertEquals(2, after.size());
        assertEquals(2, amountsOf(after, -100L));
        assertEquals(T + 2000, after.get(0).date);
        assertEquals("keep this payment note", BalanceData.getNote(ctx, after.get(0)));
    }

    @Test public void reReadCorrectsDeltaWithRestoredPayment() throws Exception {
        assertRestoredMellatPayment("", T, T + 1000, T + 2000, T + 2000, true);
    }

    @Test public void reReadCorrectsDeltaWithSameMinutePayment() throws Exception {
        long minute = persian(1405, 6, 30, 8, 53);
        // History preserves descending inbox arrival on tied stated times for rows outside
        // explicit-amount chains. Keep the opening SMS visible at that same stated time.
        assertRestoredMellatPayment("\n05/06/30-08:53",
            minute + 3000, minute + 2000, minute + 1000, minute, false);
    }

    @Test public void reReadDoesNotCountRedeliveryAsARecoveredPredecessor() throws Exception {
        String direct = "برداشت100 مانده 900";
        String finalPayment = MELLAT_DELTA.replace("72,222,945", "800");
        seed(MELLAT_SENDER, direct, T);
        seed(MELLAT_SENDER, MELLAT_OPENING_BALANCE, T + 40_000);
        seed(MELLAT_SENDER, finalPayment, T + 80_000);
        assertEquals(2, BalanceData.scanHistory(ctx));
        Transaction saved = transactionOfAmount(BalanceData.readTransactions(ctx), -200L);
        BalanceData.setNote(ctx, saved, "keep the inferred payment");

        clearInbox();
        seed(MELLAT_SENDER, direct, T + 60_000);
        seed(MELLAT_SENDER, finalPayment, T + 80_000);
        assertTrue(BalanceData.reReadBankMessages(ctx, new java.util.LinkedHashMap<>(), null).succeeded());
        List<Transaction> after = BalanceData.readTransactions(ctx);
        assertEquals(2, after.size());
        assertEquals(1, amountsOf(after, -100L));
        Transaction retained = transactionOfAmount(after, -200L);
        assertNotNull(retained);
        assertEquals("keep the inferred payment", BalanceData.getNote(ctx, retained));
    }

    @Test public void sameMinuteBalanceNoticeDoesNotProveAnEarlierPaymentBalance() throws Exception {
        long minute = persian(1405, 6, 30, 8, 53);
        String clock = "\n05/06/30-08:53";
        seed(MELLAT_SENDER, MELLAT_OPENING_BALANCE + clock, minute + 3000);
        seed(MELLAT_SENDER, MELLAT_DELTA.replace("72,222,945", "800") + clock, minute + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(-200L, BalanceData.readTransactions(ctx).get(0).amount);

        seed(MELLAT_SENDER, "مانده حساب: 950" + clock, minute + 2000);
        assertTrue(BalanceData.reReadBankMessages(ctx, new java.util.LinkedHashMap<>(), null).succeeded());
        List<Transaction> after = BalanceData.readTransactions(ctx);
        assertEquals(1, after.size());
        assertEquals(-200L, after.get(0).amount);
    }

    private void assertRestoredMellatPayment(String clock, long openingArrival, long restoredArrival,
            long latestArrival, long latestDate, boolean hideOpening) throws Exception {
        String restored = "برداشت100 مانده 900" + clock;
        String latest = MELLAT_DELTA.replace("72,222,945", "800") + clock;
        assertEquals(Long.valueOf(-100L), BalanceData.extractTransaction(restored));
        assertNull(BalanceData.extractTransaction(latest));
        seed(MELLAT_SENDER, MELLAT_OPENING_BALANCE + clock, openingArrival);
        seed(MELLAT_SENDER, latest, latestArrival);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction prior = transactionOfAmount(BalanceData.readTransactions(ctx), -200L);
        assertEquals(latestDate, prior.date);
        assertEquals(Long.valueOf(800L), prior.balance);
        assertEquals(2L, SourceStore.sourceCount(ctx));
        assertEquals(1L, SourceStore.transactionObservationCount(ctx));
        String note = "keep the final payment note";
        BalanceData.setNote(ctx, prior, note);

        seed(MELLAT_SENDER, restored, restoredArrival);
        Context inbox = hideOpening ? withoutInboxArrival(openingArrival) : ctx;
        assertTrue(BalanceData.reReadBankMessages(
            inbox, new java.util.LinkedHashMap<>(), null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        Transaction corrected = saved.get(0);
        assertEquals(prior.date, corrected.date);
        assertEquals(prior.content, corrected.content);
        assertEquals(Long.valueOf(800L), corrected.balance);
        assertEquals(-100L, corrected.amount);
        assertEquals(note, BalanceData.getNote(ctx, corrected));
        Transaction intervening = saved.get(1);
        assertEquals(clock.isEmpty() ? restoredArrival : latestDate, intervening.date);
        assertEquals(Long.valueOf(900L), intervening.balance);
        assertEquals(-100L, intervening.amount);
        assertNull(BalanceData.getNote(ctx, intervening));
    }

    @Test public void reRead_doesNotMistakeAnOlderEqualBalanceForADeletedPredecessor() throws Exception {
        String sender = "+9815560001";
        String baseline = "مانده حساب: 1,000";
        String other = "مانده حساب: 1,200";
        String payment = MELLAT_DELTA.replace("72,222,945", "800");
        seed(sender, baseline, T);
        seed(sender, other, T + 1000);
        seed(sender, baseline, T + 2000);
        seed(sender, payment, T + 3000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction saved = BalanceData.readTransactions(ctx).get(0);
        assertEquals(-200L, saved.amount);
        BalanceData.setNote(ctx, saved, "keep the payment amount and note");

        clearInbox();
        seed(sender, baseline, T);
        seed(sender, other, T + 1000);
        seed(sender, payment, T + 3000);
        assertTrue(BalanceData.reReadBankMessages(ctx, new java.util.LinkedHashMap<>(), null).succeeded());
        List<Transaction> after = BalanceData.readTransactions(ctx);
        assertEquals(1, after.size());
        assertEquals(-200L, after.get(0).amount);
        assertEquals("keep the payment amount and note", BalanceData.getNote(ctx, after.get(0)));
    }

    @Test public void aLateMessage_closesTheGapItBelongsTo() throws Exception {
        // The scenario this whole class of change exists for. A movement is announced on the 7th,
        // the app is not told until the 20th, and in the meantime the balance chain has a hole in
        // it: the app is holding money it cannot account for. Dated by its arrival, the late
        // message lands outside the bracket and the gap stays open forever — the user is told they
        // are short 2,034,872,000 rial for money sitting in their own account. Dated by what the bank
        // wrote, it drops into the bracket, the two movements account for the exact fall in balance,
        // and the gap closes itself with no guessing and nothing to undo.
        long announced = at(2026, 8, 30, 9, 0);
        seed("TejaratBank", TEJARAT_DEPOSIT, announced);
        seed("TejaratBank", TEJARAT_WITHDRAWAL, announced + 3600000L);
        assertEquals(2, BalanceData.scanHistory(ctx));

        List<Residual> gap = Residual.between(BalanceData.readTransactions(ctx));
        assertEquals("the fixture must show a gap before the late message lands",
            1, gap.size());
        assertEquals("the shortfall is exactly the movement the app was never told about",
            -2034872000L, gap.get(0).amount);
        long until = at(2026, 9, 10, 9, 0);
        assertTrue("the gap must predate the late message, or it proves nothing",
            gap.get(0).toDate < until);
        BalanceData.setNote(ctx, gap.get(0), "late cash withdrawal");

        // The movement the app was never told about: 2,034,872,000 out on the 7th, and the resulting
        // balance of 498,563,016 is exactly where the two known messages say it must be.
        seed("TejaratBank", TEJARAT_LATE_MOVEMENT, until);
        assertEquals(1, BalanceData.scanHistory(ctx));

        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(3, txs.size());
        assertEquals("the balance chain is now unbroken, so nothing is unaccounted for",
            0, Residual.between(txs).size());

        Transaction late = null;
        for (Transaction t : txs) {
            if (t.amount == -2034872000L) late = t;
        }
        assertNotNull("the late movement must be stored, not ignored", late);
        assertEquals("and it must carry the date the bank stated, not the day it turned up",
            persian(1405, 6, 7, 12, 0), late.date);
        assertTrue("it must predate its own arrival, which is the whole point",
            late.date < until);
        assertEquals("an exact one-to-one late movement inherits the residual note",
            "late cash withdrawal", BalanceData.getNote(ctx, late));
        assertNull("the residual note key is moved, not duplicated",
            BalanceData.getNote(ctx, gap.get(0)));
    }

    @Test public void aBackDatedMessageThatDoesNotFitTheChain_mustNotSilenceTheGap() throws Exception {
        // Trusting the stated time must not become trusting a stranger's claim. A message can carry
        // a perfectly well-formed old date and still be wrong about what it did — a re-sent
        // statement, a mis-parsed amount, a forged SMS. If back-dating alone could cancel a gap,
        // any message that merely looked old would be able to declare the user's money accounted
        // for. It is the second, independent fact — the resulting balance — that earns the gap's
        // closure, and without it the shortfall must still be reported, in full.
        long announced = at(2026, 8, 30, 9, 0);
        seed("TejaratBank", TEJARAT_DEPOSIT, announced);
        seed("TejaratBank", TEJARAT_WITHDRAWAL, announced + 3600000L);
        assertEquals(2, BalanceData.scanHistory(ctx));
        Residual original = Residual.between(BalanceData.readTransactions(ctx)).get(0);
        BalanceData.setNote(ctx, original, "review this gap");

        // Same shape, same old date, but it claims a different amount and leaves a different balance.
        seed("TejaratBank", TEJARAT_MISCOUNTED_LATE_MOVEMENT, at(2026, 9, 10, 9, 0));
        assertEquals(1, BalanceData.scanHistory(ctx));

        List<Residual> still = Residual.between(BalanceData.readTransactions(ctx));
        assertEquals("a message that does not reconcile the chain must not be taken as proof",
            1, still.size());
        assertEquals("and the shortfall must be reported, not quietly reduced to nothing",
            -1334872000L, still.get(0).amount);
        assertEquals("a non-exact late message must not receive the residual note",
            "review this gap", BalanceData.getNote(ctx, original));
    }

    @Test public void aRulesDrivenFullRescan_migratesAnExactResidualNote() throws Exception {
        long announced = at(2026, 8, 30, 9, 0);
        seed("TejaratBank", TEJARAT_DEPOSIT, announced);
        seed("TejaratBank", TEJARAT_WITHDRAWAL, announced + 3600000L);
        assertEquals(2, BalanceData.scanHistory(ctx));
        Residual gap = Residual.between(BalanceData.readTransactions(ctx)).get(0);
        BalanceData.setNote(ctx, gap, "full rebuild note");

        seed("TejaratBank", TEJARAT_LATE_MOVEMENT, at(2026, 9, 10, 9, 0));
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
                BalanceData.historyRulesVersion() - 1).commit();
        assertEquals("a full rebuild reprocesses all three inbox movements", 3,
            BalanceData.scanHistory(ctx));

        Transaction late = null;
        for (Transaction transaction : BalanceData.readTransactions(ctx)) {
            if (transaction.amount == -2034872000L) late = transaction;
        }
        assertNotNull(late);
        assertEquals("full rebuild note", BalanceData.getNote(ctx, late));
        assertNull(BalanceData.getNote(ctx, gap));
    }

    @Test public void pendingResidualNoteMigration_drainsWithoutANewSms() throws Exception {
        Transaction opener = new Transaction("Tejarat", null, T, 100L, 800L,
            "opener", "opener-content");
        Transaction closer = new Transaction("Tejarat", null, T + 2_000L, 0L, 600L,
            "closer", "closer-content");
        List<Transaction> before = java.util.Arrays.asList(closer, opener);
        BalanceData.writeTransactions(ctx, before);
        Residual gap = Residual.between(before).get(0);
        BalanceData.setNote(ctx, gap, "queued note");

        Transaction late = new Transaction("Tejarat", null, T + 1_000L, -200L, 600L,
            "late", "late-content");
        BalanceData.writeTransactions(ctx, java.util.Arrays.asList(closer, late, opener));
        java.util.Map<String, String> aliases = new java.util.LinkedHashMap<>();
        aliases.put(BalanceData.residualNoteKey(gap), BalanceData.noteKey(late));
        assertTrue(DataGeneration.dataPrefs(ctx).edit()
            .putString(BalanceData.KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS,
                BalanceData.encryptStorePayload(BalanceData.serializeTextMap(aliases)))
            .commit());

        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals("queued note", BalanceData.getNote(ctx, late));
        assertNull(BalanceData.getNote(ctx, gap));
    }

    @Test public void resetKeepingNotes_migratesAResidualNoteWhenTheLateSmsIsAlreadyInTheInbox()
            throws Exception {
        long announced = at(2026, 8, 30, 9, 0);
        seed("TejaratBank", TEJARAT_DEPOSIT, announced);
        seed("TejaratBank", TEJARAT_WITHDRAWAL, announced + 3600000L);
        assertEquals(2, BalanceData.scanHistory(ctx));
        Residual gap = Residual.between(BalanceData.readTransactions(ctx)).get(0);
        BalanceData.setNote(ctx, gap, "survives reset");

        BalanceData.reset(ctx, false);
        seed("TejaratBank", TEJARAT_LATE_MOVEMENT, at(2026, 9, 10, 9, 0));
        assertEquals(3, BalanceData.scanHistory(ctx));

        Transaction late = null;
        for (Transaction transaction : BalanceData.readTransactions(ctx)) {
            if (transaction.amount == -2034872000L) late = transaction;
        }
        assertNotNull(late);
        assertEquals("survives reset", BalanceData.getNote(ctx, late));
        assertNull(BalanceData.getNote(ctx, gap));
    }

    @Test public void pendingTransactionMetadataMigration_drainsWithoutANewSms() throws Exception {
        Transaction old = new Transaction("Tejarat", null, T, -100L, "old-sig", "old-content");
        Transaction replacement = new Transaction("Tejarat", null, T, -100L, 900L,
            "new-sig", "new-content");
        BalanceData.writeTransactions(ctx, java.util.Collections.singletonList(old));
        BalanceData.setNote(ctx, old, "reparsed note");
        BalanceData.writeTransactions(ctx, java.util.Collections.singletonList(replacement));
        java.util.Map<String, String> aliases = new java.util.LinkedHashMap<>();
        aliases.put(BalanceData.noteKey(old), BalanceData.noteKey(replacement));
        assertTrue(DataGeneration.dataPrefs(ctx).edit()
            .putString(BalanceData.KEY_PENDING_TRANSACTION_METADATA_MIGRATIONS,
                BalanceData.encryptStorePayload(BalanceData.serializeTextMap(aliases)))
            .commit());

        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals("reparsed note", BalanceData.getNote(ctx, replacement));
        assertNull(BalanceData.getNote(ctx, old));
    }

    @Test public void pendingTransactionMetadataMigration_drainsLegacyKeyShapes()
            throws Exception {
        // Pre-content entries are keyed by their source signature or by the composite
        // bank/date/amount identity. Neither starts with "c:", and both must still migrate.
        Transaction signatureOld =
            new Transaction("Tejarat", null, T, -100L, "legacy-sig", null);
        Transaction signatureNew =
            new Transaction("Tejarat", null, T, -100L, 900L, "fresh-sig", "fresh-content");
        Transaction compositeOld = new Transaction("Mellat", null, T, -200L, (String) null);
        Transaction compositeNew =
            new Transaction("Mellat", null, T, -200L, 800L, "composite-sig", "composite-content");
        BalanceData.writeTransactions(ctx, java.util.Arrays.asList(signatureOld, compositeOld));
        BalanceData.setNote(ctx, signatureOld, "signature note");
        BalanceData.setNote(ctx, compositeOld, "composite note");
        BalanceData.writeTransactions(ctx, java.util.Arrays.asList(signatureNew, compositeNew));
        java.util.Map<String, String> aliases = new java.util.LinkedHashMap<>();
        aliases.put(BalanceData.noteKey(signatureOld), BalanceData.noteKey(signatureNew));
        aliases.put(BalanceData.noteKey(compositeOld), BalanceData.noteKey(compositeNew));
        assertTrue(DataGeneration.dataPrefs(ctx).edit()
            .putString(BalanceData.KEY_PENDING_TRANSACTION_METADATA_MIGRATIONS,
                BalanceData.encryptStorePayload(BalanceData.serializeTextMap(aliases)))
            .commit());

        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals("signature note", BalanceData.getNote(ctx, signatureNew));
        assertEquals("composite note", BalanceData.getNote(ctx, compositeNew));
        assertNull(BalanceData.getNote(ctx, signatureOld));
        assertNull(BalanceData.getNote(ctx, compositeOld));
    }

    private static long at(int y, int mo, int d, int h, int mi) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.clear();
        c.set(y, mo - 1, d, h, mi, 0);
        return c.getTimeInMillis();
    }

    private static long persian(int jy, int jm, int jd, int h, int mi) {
        int[] g = JalaliCalendar.of(jy, jm, jd).toGregorian();
        return at(g[0], g[1], g[2], h, mi);
    }

    @Test public void rulesBump_afterEveryMessageIsDeleted_leavesEveryResidualUntouched() throws Exception {
        // The unaccounted-money detector reads the store and never the inbox, so tidying up the
        // messaging app must not move a single figure. Two things could break it, and both would be
        // silent lies: a deleted movement that stopped being subtracted would make the app invent a
        // gap for money it used to hold, and a deleted statement that stopped anchoring would let a
        // real gap vanish. The history-level orphan rule is covered above; this pins its effect on
        // the detector, field by field.
        seed("500095", DEPOSIT, T + 1000);
        seed("500095", WITHDRAWAL, T + 2000);
        assertEquals(2, BalanceData.scanHistory(ctx));

        List<Residual> before = Residual.between(BalanceData.readTransactions(ctx));
        assertEquals("the fixture must contain a gap, or this test proves nothing",
            1, before.size());

        // The user empties their inbox, then the app updates and rebuilds under the new rules.
        clearInbox();
        prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
            BalanceData.historyRulesVersion() - 1).commit();
        assertEquals("an empty inbox can add nothing", 0, BalanceData.scanHistory(ctx));

        List<Residual> after = Residual.between(BalanceData.readTransactions(ctx));
        assertEquals(before.size(), after.size());
        assertEquals(before.get(0).bank, after.get(0).bank);
        assertEquals(before.get(0).fromDate, after.get(0).fromDate);
        assertEquals(before.get(0).toDate, after.get(0).toDate);
        assertEquals("the amount must not drift by a single rial",
            before.get(0).amount, after.get(0).amount);
        assertEquals("the movements inside the window must still be counted",
            before.get(0).movements, after.get(0).movements);
    }

    @Test public void rulesBump_sameMomentSibling_neverDoubledOrDropped() throws Exception {
        // Two movements share the same (bank, date). One message is gone before the bump; the rebuild
        // must pair a present parse with its own stored twin by fingerprint — a (bank, date) budget
        // would claim the sibling in the wrong stored slot, dropping the orphan and doubling the live
        // movement.
        seed("500095", DEPOSIT, T);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction deposit = BalanceData.readTransactions(ctx).get(0);
        // Put the orphan first so a (bank, date)-keyed match would hit it.
        BalanceData.writeTransactions(ctx, java.util.Arrays.asList(
            new Transaction("Saman", T, 999_999L, "orphan-sig"), deposit));
        assertEquals(2, BalanceData.readTransactions(ctx).size());

        prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
            BalanceData.historyRulesVersion() - 1).commit();
        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(1, amountsOf(txs, 200000L));     // the surviving movement, once
        assertEquals(1, amountsOf(txs, 999_999L));    // the orphan, kept
    }

    @Test public void rulesBump_duplicateContentAcrossTimestamps_mergesToOneEntry() throws Exception {
        // The same movement content delivered twice collapses to one transaction (per fingerprint).
        // If the older copy is then deleted, the full re-scan must recognize the newer copy as the
        // same transaction instead of keeping the old entry as an orphan and adding a second one.
        seed("500095", DEPOSIT, T + 1000);
        seed("500095", DEPOSIT, T + 2000);
        awaitRows("500095", DEPOSIT, 2);
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(1, BalanceData.readTransactions(ctx).size());

        clearInbox();
        seed("500095", DEPOSIT, T + 2000);            // only the newer copy remains
        prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
            BalanceData.historyRulesVersion() - 1).commit();

        int added = BalanceData.scanHistory(ctx);

        assertEquals(1, added);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(200000L, txs.get(0).amount);
        assertEquals(T + 2000, txs.get(0).date);
    }

    // ============================================================
    // Hard reset
    // ============================================================

    @Test public void hardReset_clearsHistory_andNextScanRebuildsFromInbox() throws Exception {
        seed("500095", DEPOSIT, T + 1000);
        BalanceData.scanHistory(ctx);
        assertEquals(1, BalanceData.readTransactions(ctx).size());

        BalanceData.reset(ctx, false);

        assertEquals(0, BalanceData.readTransactions(ctx).size());
        int rebuilt = BalanceData.scanHistory(ctx);
        assertEquals(1, rebuilt);
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    // ============================================================
    // Reasons the bank states (real Blu messages)
    // ============================================================

    @Test public void bluMovement_scanStoresTheStatedReason() throws Exception {
        // The whole feature end to end: a real Blu message goes into the inbox, the scan reads the
        // movement as it always did, and now also records the event the bank titled it with.
        seed(BluMessages.SENDER, BluMessages.TOPUP, T + 1000);

        assertEquals(1, BalanceData.scanHistory(ctx));

        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(-111000L, txs.get(0).amount);
        assertEquals("شارژ شدی", BalanceData.readReasons(ctx).get(BalanceData.noteKey(txs.get(0))));
        assertTrue("the caption must be the app's own wording",
            BankRules.reasonCaption(ctx, "شارژ شدی") != null);
    }

    @Test public void bluMovements_everyStatedReasonIsReadAndCaptioned() throws Exception {
        // Each seeded title must stay attached to the movement its message describes.
        seed(BluMessages.SENDER, BluMessages.TOPUP, T + 1000);
        seed(BluMessages.SENDER, BluMessages.TRANSFER_IN, T + 2000);

        assertEquals(2, BalanceData.scanHistory(ctx));

        List<Transaction> transactions = BalanceData.readTransactions(ctx);
        assertEquals(2, transactions.size());
        for (Transaction transaction : transactions) assertEquals("Blu", transaction.bank);
        java.util.Map<String, String> reasons = BalanceData.readReasons(ctx);
        assertEquals(2, reasons.size());
        assertEquals("شارژ شدی", reasons.get(BalanceData.noteKey(
            transactionOfAmount(transactions, -111_000L))));
        assertEquals("دریافت پل", reasons.get(BalanceData.noteKey(
            transactionOfAmount(transactions, 4_444_000L))));
        for (String title : reasons.values())
            assertTrue("uncaptioned reason stored: " + title,
                BankRules.reasonCaption(ctx, title) != null);
    }

    @Test public void bluPlainWithdrawal_scanStoresNoReason() throws Exception {
        // "برداشت پول" only restates the direction the row already shows, so the movement is recorded
        // and nothing is shown on top of it.
        seed(BluMessages.SENDER, BluMessages.WITHDRAWAL, T + 1000);

        assertEquals(1, BalanceData.scanHistory(ctx));

        assertEquals(1, BalanceData.readTransactions(ctx).size());
        Transaction transaction = BalanceData.readTransactions(ctx).get(0);
        assertEquals(-6_666_000L, transaction.amount);
        assertEquals(Long.valueOf(12_345_683L), transaction.balance);
        assertTrue(BalanceData.readReasons(ctx).isEmpty());
    }

    @Test public void bluWithdrawal_rulesBumpCorrectsOldBalanceAsAmount_andKeepsAnnotations()
            throws Exception {
        // Measured on 8c54b88 in fresh instrumentation with BankRules initialized first.
        int oldRules = 155_420_608;
        assertTrue("movement parsing changes must invalidate the previous rules fingerprint",
            BankRules.VERSION != oldRules);
        long arrival = persian(1405, 6, 16, 12, 0);
        seed(BluMessages.SENDER, BluMessages.WITHDRAWAL, arrival);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction parsed = BalanceData.readTransactions(ctx).get(0);
        // Simulate the previous parser's exact mistake, independently of today's extraction rules.
        Transaction old = new Transaction("Blu", null, parsed.date, -12_345_683L, 12_345_683L,
            "old-blu-parser-signature", parsed.content);
        // This retained movement's message is no longer in the inbox, so a rebuild must keep it.
        Transaction orphan = new Transaction("Saman", T, 999_999L, "deleted-message-signature");
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(old, orphan)));
        BalanceData.setNote(ctx, old, "kept withdrawal note");
        BalanceData.setTags(ctx, old, Collections.singletonList("keep"));
        SourceStore.Source source = SourceStore.capture(ctx, BluMessages.SENDER,
            BluMessages.WITHDRAWAL, arrival, oldRules);
        assertNotNull(source);
        assertTrue(SourceStore.observeTransaction(ctx, source, 0, old));
        assertTrue(prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION, oldRules).commit());

        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        Transaction corrected = saved.get(0);
        assertEquals(-6_666_000L, corrected.amount);
        assertEquals(Long.valueOf(12_345_683L), corrected.balance);
        assertNotNull(old.content);
        assertEquals(old.content, corrected.content);
        assertEquals("kept withdrawal note", BalanceData.getNote(ctx, corrected));
        assertEquals(Collections.singletonList("keep"), BalanceData.getTags(ctx, corrected));
        assertEquals(1, amountsOf(saved, -6_666_000L));
        assertEquals(1, amountsOf(saved, orphan.amount));
        assertEquals(orphan.sig, saved.get(1).sig);
        assertEquals(orphan.date, saved.get(1).date);
        assertEquals(BankRules.VERSION,
            prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals(2, BalanceData.readTransactions(ctx).size());
    }

    @Test public void bluTitledPromoAndOtp_areNotMovementsAndStateNoReason() throws Exception {
        // Both are titled like a movement and neither is one. Neither may become a transaction, and
        // neither may leave a reason behind that the app cannot caption.
        seed(BluMessages.SENDER, BluMessages.PROMO, T + 1000);
        seed(BluMessages.SENDER, BluMessages.OTP, T + 2000);

        BalanceData.scanHistory(ctx);

        assertTrue(BalanceData.readTransactions(ctx).isEmpty());
        assertTrue(BalanceData.readReasons(ctx).isEmpty());
    }

    private static final String BLU_CAMPAIGN_URL = "https://campaign.blubank.com/2x";
    private static final String BLU_LEGACY_CAMPAIGN = BluMessages.PROMOTION + "\n" + BLU_CAMPAIGN_URL;
    private static final String BLU_CAMPAIGN_PREDECESSOR =
        "بلو\nواریز: 100,000 ریال\nموجودی: 1,000,000 ریال";
    private static final String BLU_CLOCKLESS_SUCCESSOR = "بلو\nپرداخت انجام شد\nموجودی: 900,000 ریال";

    @Test public void invalidBalanceFieldsDoNotReplaceABalanceOrSeedTheNextMovement() throws Exception {
        String sender = "Mellat";
        seed(sender, "واریز: 100 ریال\nمانده: 1,000 ریال", T);
        seed(sender, "اطلاعیه افزایش موجودی\nمانده:\n09:14", T + 1000);
        seed(sender, "اطلاعیه افزایش موجودی\nمانده: 1,23 ریال", T + 2000);

        assertTrue(BalanceData.scanSmsOutcome(ctx, new java.util.LinkedHashMap<>(), null).succeeded());
        Bank snapshot = BalanceData.read(ctx).get("Mellat");
        assertNotNull(snapshot);
        assertEquals(1_000L, snapshot.amount);
        assertEquals(T, snapshot.date);
        assertEquals(1L, SourceStore.balanceObservationCount(ctx));
        assertEquals(1, BalanceData.scanHistory(ctx));

        seed(sender, "برداشت انجام شد\nمانده: 900 ریال", T + 3000);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        assertEquals(Long.valueOf(900L), transactionOfAmount(saved, -100L).balance);
        assertTrue(Residual.between(saved).isEmpty());
    }

    @Test public void bluCampaignAfterGenuineBalanceDoesNotProduceAHistoryMovement() throws Exception {
        seed(BluMessages.SENDER, BLU_CAMPAIGN_PREDECESSOR, T);
        seed(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN, T + 1000);

        assertEquals(1, BalanceData.scanHistory(ctx));
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(1, saved.size());
        assertEquals(100_000L, saved.get(0).amount);
        assertEquals(Long.valueOf(1_000_000L), saved.get(0).balance);
    }

    private Transaction retainLegacyBluCampaign(long date, long previousBalance) throws Exception {
        String content = BalanceData.contentHash(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN);
        Transaction falseMovement = new Transaction("Blu", null, date, 2L - previousBalance,
            2L, "old-blu-campaign-signature", content);
        retainBluMovement(BLU_LEGACY_CAMPAIGN, falseMovement);
        return falseMovement;
    }

    private Transaction retainBluPredecessor() throws Exception {
        Transaction previous = BalanceData.parseMovement("Blu", BluMessages.SENDER,
            BLU_CAMPAIGN_PREDECESSOR, T, false, 0);
        assertNotNull(previous);
        retainBluMovement(BLU_CAMPAIGN_PREDECESSOR, previous);
        return previous;
    }

    private void retainBluMovement(String body, Transaction movement) throws Exception {
        SourceStore.Source source = SourceStore.capture(ctx, BluMessages.SENDER, body, movement.date, 0);
        assertNotNull(source);
        assertTrue(SourceStore.observeTransaction(ctx, source, 0, movement));
        assertTrue(SourceStore.observeBalance(ctx, source, 0, "Blu", null, movement.date,
            movement.balance));
    }

    private void markHistoryRulesOutdated(long watermark) {
        assertTrue(prefs().edit().putLong(BalanceData.KEY_HISTORY_THROUGH, watermark)
            .putInt(BalanceData.KEY_HISTORY_RULES_VERSION, BalanceData.historyRulesVersion() - 1)
            .putInt(BalanceData.KEY_HISTORY_SCHEMA, BalanceData.HISTORY_SCHEMA).commit());
    }

    @Test public void emptyUpgradeKeepsRepairedBluSeedWhenOnlyAnotherBankReturns() throws Exception {
        Transaction previous = retainBluPredecessor();
        Transaction campaign = retainLegacyBluCampaign(T + 1000, previous.balance);
        assertTrue(BalanceData.writeTransactions(ctx, Collections.singletonList(campaign)));
        cacheLegacyBluCampaignSeed(campaign.date);
        markHistoryRulesOutdated(campaign.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        assertTrue(BalanceData.readTransactions(ctx).isEmpty());
        assertEquals(-1, prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));

        seed("Mellat", "واریز: 100 ریال\nمانده: 1,000 ریال", T + 2000);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        assertEquals(BalanceData.historyRulesVersion(),
            prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));

        seed(BluMessages.SENDER, BLU_CLOCKLESS_SUCCESSOR, T + 3000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(1, amountsOf(BalanceData.readTransactions(ctx), -100_000L));
    }

    @Test public void unrelatedBankDoesNotKeepAnUnverifiedBluCampaignSeed() throws Exception {
        Transaction campaign = retainLegacyBluCampaign(T + 1000, 1_000_000L);
        cacheLegacyBluCampaignSeed(campaign.date);
        markHistoryRulesOutdated(campaign.date);

        seed("Mellat", "واریز: 100 ریال\nمانده: 1,000 ریال", T + 2000);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        seed(BluMessages.SENDER, BLU_CLOCKLESS_SUCCESSOR, T + 3000);
        assertEquals(0, BalanceData.scanHistory(ctx));
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    private void cacheLegacyBluCampaignSeed(long date) throws Exception {
        String seed = new org.json.JSONObject().put("Blu",
            new org.json.JSONObject().put("b", 2).put("d", date)).toString();
        assertTrue(DataGeneration.dataPrefs(ctx).edit().putString(BalanceData.KEY_HISTORY_LAST_BALANCE,
            BalanceData.encryptStorePayload(seed)).commit());
    }

    @Test public void bluCampaignRulesReparseRemovesFalseGapButKeepsGenuineResidual()
            throws Exception {
        Transaction first = new Transaction("Blu", null, T, 100_000L, 1_000_000L, "first", null);
        Transaction campaign = retainLegacyBluCampaign(T + 1000, first.balance);
        Transaction topup = new Transaction("Blu", null, T + 2000, -111_000L, 889_000L, "topup", null);
        Transaction bill = new Transaction("Blu", null, T + 3000, -222_000L, 650_000L, "bill", null);
        List<Transaction> legacy = java.util.Arrays.asList(first, campaign, topup, bill);
        assertTrue(BalanceData.writeTransactions(ctx, legacy));
        markHistoryRulesOutdated(bill.date);
        List<Residual> before = Residual.between(BalanceData.readTransactions(ctx));
        assertEquals(2, before.size());
        assertEquals(999_998L, before.get(0).amount);
        assertEquals(-17_000L, before.get(1).amount);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(3, saved.size());
        assertEquals(0, amountsOf(saved, campaign.amount));
        List<Residual> after = Residual.between(saved);
        assertEquals(1, after.size());
        assertEquals(-17_000L, after.get(0).amount);
        assertEquals(topup.date, after.get(0).fromDate);
        assertEquals(bill.date, after.get(0).toDate);
        assertEquals(-17_000L, HistoryResidualReader.read(ctx, "Blu", null, 1).get(0).amount);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        assertEquals(3, BalanceData.readTransactions(ctx).size());
    }

    @Test public void bluCampaignRulesReparseRepairsRetainedSuccessorDeltaWithEmptyInbox()
            throws Exception {
        long date = persian(1405, 7, 6, 9, 14);
        String previousBody = "بلو\nواریز: 100,000 ریال\nموجودی: 1,000,000 ریال";
        Transaction previous = BalanceData.parseMovement("Blu", BluMessages.SENDER, previousBody,
            date - 2000, false, 0L);
        assertNotNull(previous);
        retainBluMovement(previousBody, previous);

        Transaction campaign = retainLegacyBluCampaign(date - 1000, previous.balance);
        String successorBody = "بلو\nپرداخت انجام شد\nموجودی: 900,000 ریال\n۹:۱۴\n۱۴۰۵.۰۷.۰۶";
        // The successor stated its balance only. Recreate the old fallback using the campaign's
        // fictional balance, including the same event fingerprint it would have stored.
        Transaction contaminated = BalanceData.parseMovement("Blu", BluMessages.SENDER,
            successorBody, date, true, campaign.balance);
        assertNotNull(contaminated);
        assertEquals(899_998L, contaminated.amount);
        retainBluMovement(successorBody, contaminated);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(previous, campaign, contaminated)));
        BalanceData.setNote(ctx, contaminated, "keep Blu payment note");
        markHistoryRulesOutdated(contaminated.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        Transaction corrected = transactionOfAmount(saved, -100_000L);
        assertEquals(contaminated.date, corrected.date);
        assertEquals(contaminated.content, corrected.content);
        assertEquals(Long.valueOf(900_000L), corrected.balance);
        assertEquals("keep Blu payment note", BalanceData.getNote(ctx, corrected));
        assertTrue(Residual.between(saved).isEmpty());

        // A later full read sees an older statement and a redelivery, but not the genuine
        // predecessor. The retained order must continue to anchor the corrected delta.
        seed(BluMessages.SENDER, "بلو\nموجودی: 1,200,000 ریال", date - 3000);
        seed(BluMessages.SENDER, successorBody, date + 1000);
        markHistoryRulesOutdated(date);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        assertEquals(corrected.date, transactionOfAmount(saved, -100_000L).date);
        assertTrue(Residual.between(saved).isEmpty());
    }

    @Test public void bluCampaignRepairDoesNotRetractGenuineMovementFromLookalikeSource()
            throws Exception {
        String genuine = "بلو\nواریز: 100,000 ریال\nروی موجودیت ۲ بار حساب کن\nموجودی: ۲ ریال\n"
            + BLU_CAMPAIGN_URL;
        String lookalike = genuine.replace("موجودی: ۲", "موجودی:              ۲");
        assertEquals(2L, BalanceData.extract("Blu", genuine));
        assertEquals(-1L, BalanceData.extract("Blu", lookalike));
        assertEquals(BalanceData.contentHash(BluMessages.SENDER, genuine),
            BalanceData.contentHash(BluMessages.SENDER, lookalike));
        Transaction movement = BalanceData.parseMovement("Blu", BluMessages.SENDER, genuine,
            T, false, 0);
        assertNotNull(movement);
        retainBluMovement(genuine, movement);
        assertNotNull(SourceStore.capture(ctx, BluMessages.SENDER, lookalike, T + 30_000, 0));
        assertTrue(BalanceData.writeTransactions(ctx, Collections.singletonList(movement)));
        markHistoryRulesOutdated(T);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(1, saved.size());
        assertEquals(movement.sig, saved.get(0).sig);
        assertEquals(movement.date, saved.get(0).date);
        assertEquals(movement.amount, saved.get(0).amount);
        assertEquals(movement.balance, saved.get(0).balance);
    }

    @Test public void bluCampaignRepairSurvivesClocklessRedeliveryOnFullScan() throws Exception {
        Transaction previous = retainBluPredecessor();
        Transaction campaign = retainLegacyBluCampaign(T + 1000, previous.balance);
        Transaction contaminated = BalanceData.parseMovement("Blu", BluMessages.SENDER,
            BLU_CLOCKLESS_SUCCESSOR, T + 2000, true, campaign.balance);
        assertNotNull(contaminated);
        assertEquals(899_998L, contaminated.amount);
        retainBluMovement(BLU_CLOCKLESS_SUCCESSOR, contaminated);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(
            previous, campaign, contaminated)));
        BalanceData.setNote(ctx, contaminated, "keep Blu payment note");
        markHistoryRulesOutdated(contaminated.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        Transaction repaired = transactionOfAmount(saved, -100_000L);
        assertEquals(contaminated.date, repaired.date);
        assertEquals("keep Blu payment note", BalanceData.getNote(ctx, repaired));

        // A full scan sees an older inbox balance and the redelivery 90 seconds after the
        // original. The retained genuine predecessor is still absent from the inbox.
        seed(BluMessages.SENDER, "بلو\nموجودی: 1,200,000 ریال", T - 1000);
        seed(BluMessages.SENDER, BLU_CLOCKLESS_SUCCESSOR + " ", contaminated.date + 90_000);
        markHistoryRulesOutdated(contaminated.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        Transaction redelivered = transactionOfAmount(saved, -100_000L);
        assertEquals(repaired.date, redelivered.date);
        assertEquals(repaired.balance, redelivered.balance);
        assertEquals("keep Blu payment note", BalanceData.getNote(ctx, redelivered));
        assertTrue(Residual.between(saved).isEmpty());

        clearInbox();
        seed(BluMessages.SENDER, "بلو\nموجودی: 1,200,000 ریال", T - 1000);
        long following = contaminated.date + 180_000;
        seed(BluMessages.SENDER, "بلو\nپرداخت انجام شد\nموجودی: 800,000 ریال", following);
        markHistoryRulesOutdated(contaminated.date);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        saved = BalanceData.readTransactions(ctx);
        assertEquals(2, amountsOf(saved, -100_000L));
        assertTrue(Residual.between(saved).isEmpty());
    }

    @Test public void bluCampaignRepairKeepsZeroDeltaOutOfHistoryAfterRedelivery() throws Exception {
        Transaction previous = retainBluPredecessor();
        Transaction campaign = retainLegacyBluCampaign(T + 1000, previous.balance);
        String body = "بلو\nپرداخت انجام شد\nموجودی: 1,000,000 ریال";
        Transaction contaminated = BalanceData.parseMovement("Blu", BluMessages.SENDER,
            body, T + 2000, true, campaign.balance);
        assertNotNull(contaminated);
        retainBluMovement(body, contaminated);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(
            previous, campaign, contaminated)));
        markHistoryRulesOutdated(contaminated.date);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        assertEquals(1, BalanceData.readTransactions(ctx).size());

        seed(BluMessages.SENDER, "بلو\nموجودی: 1,200,000 ریال", T - 1000);
        seed(BluMessages.SENDER, body + " ", contaminated.date + 90_000);
        markHistoryRulesOutdated(contaminated.date);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        assertEquals(1, BalanceData.readTransactions(ctx).size());

        clearInbox();
        seed(BluMessages.SENDER, "بلو\nواریز: 200,000 ریال\nموجودی: 1,200,000 ریال",
            contaminated.date + 95_000);
        seed(BluMessages.SENDER, body, contaminated.date + 100_000);
        markHistoryRulesOutdated(contaminated.date);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> finalHistory = BalanceData.readTransactions(ctx);
        assertEquals(3, finalHistory.size());
        assertEquals(contaminated.date + 100_000,
            transactionOfAmount(finalHistory, -200_000L).date);
        assertTrue(Residual.between(finalHistory).isEmpty());
    }

    @Test public void bluCampaignRepairIgnoresAReplayObservationOnCampaignRedelivery()
            throws Exception {
        Transaction previous = retainBluPredecessor();
        Transaction campaign = retainLegacyBluCampaign(T + 1000, previous.balance);
        SourceStore.Source redelivery = SourceStore.capture(ctx, BluMessages.SENDER,
            BLU_LEGACY_CAMPAIGN, T + 2000, 0);
        assertNotNull(redelivery);
        assertTrue(SourceStore.observeTransaction(ctx, redelivery, 0, campaign));
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(previous, campaign)));
        markHistoryRulesOutdated(campaign.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(1, saved.size());
        assertEquals(previous.sig, saved.get(0).sig);
    }

    @Test public void bluCampaignRepairUsesRetainedPredecessorForFirstSeenSuccessor()
            throws Exception {
        Transaction previous = retainBluPredecessor();
        Transaction campaign = retainLegacyBluCampaign(T + 1000, previous.balance);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(previous, campaign)));
        seed(BluMessages.SENDER, BLU_CLOCKLESS_SUCCESSOR, T + 2000);
        markHistoryRulesOutdated(campaign.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        Transaction successor = transactionOfAmount(saved, -100_000L);
        assertEquals(T + 2000, successor.date);
        assertEquals(Long.valueOf(900_000L), successor.balance);
        assertTrue(Residual.between(saved).isEmpty());
    }

    @Test public void bluCampaignRepairKeepsHistorySeedUntilNextUsableMessage() throws Exception {
        Transaction previous = retainBluPredecessor();
        Transaction campaign = retainLegacyBluCampaign(T + 1000, previous.balance);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(previous, campaign)));
        seed(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN, campaign.date);
        markHistoryRulesOutdated(campaign.date);

        // The campaign alone cannot certify the upgrade, even though the archive can
        // retract its false movement. The successor is the first usable inbox balance.
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(1, saved.size());
        assertEquals(previous.sig, saved.get(0).sig);
        assertEquals(campaign.date, historyWatermark());
        assertEquals(-1, prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));

        seed(BluMessages.SENDER, BLU_CLOCKLESS_SUCCESSOR, T + 2000);
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        Transaction successor = transactionOfAmount(saved, -100_000L);
        assertEquals(T + 2000, successor.date);
        assertTrue(Residual.between(saved).isEmpty());
        assertEquals(BalanceData.historyRulesVersion(),
            prefs().getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
    }

    @Test public void bluCampaignRepairRetriesAfterRetainedSourceReadFailure() throws Exception {
        Transaction previous = retainBluPredecessor();
        Transaction campaign = retainLegacyBluCampaign(T + 1000, previous.balance);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(previous, campaign)));
        // Without the archive, the live balance alone would produce the wrong delta of -300,000.
        seed(BluMessages.SENDER, "بلو\nموجودی: 1,200,000 ریال", T - 1000);
        seed(BluMessages.SENDER, BLU_CLOCKLESS_SUCCESSOR, T + 2000);
        markHistoryRulesOutdated(campaign.date);
        SourceStore.Source source = SourceStore.capture(ctx, BluMessages.SENDER, BLU_LEGACY_CAMPAIGN,
            campaign.date, 0);
        assertNotNull(source);
        String[] sourceId = {Long.toString(source.id)};

        String path = DataGeneration.context(ctx).getDatabasePath(SourceStore.DB_NAME).getPath();
        try (android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase
                .openDatabase(path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            android.content.ContentValues payload = new android.content.ContentValues();
            try (android.database.Cursor cursor = db.query(SourceStore.TABLE, new String[]{"payload"},
                    "id=?", sourceId, null, null, null)) {
                assertTrue(cursor.moveToFirst());
                payload.put("payload", cursor.getString(0));
            }
            android.content.ContentValues unreadable = new android.content.ContentValues();
            unreadable.put("payload", "not-an-encrypted-source-row");
            assertEquals(1, db.update(SourceStore.TABLE, unreadable, "id=?", sourceId));
            try {
                assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR,
                    BalanceData.scanHistoryOutcome(ctx, null).status);
                List<Transaction> unchanged = BalanceData.readTransactions(ctx);
                assertEquals(2, unchanged.size());
                assertEquals(previous.sig, transactionOfAmount(unchanged, previous.amount).sig);
                assertEquals(campaign.sig, transactionOfAmount(unchanged, campaign.amount).sig);
            } finally {
                assertEquals(1, db.update(SourceStore.TABLE, payload, "id=?", sourceId));
            }
        }

        // Let the scheduled repair come due without waiting for its real-time retry interval
        // or simulating a second rules upgrade. Its deferred SMS is now archive-only.
        clearInbox();
        String retryKey = "blu_history_repair_retry";
        android.content.SharedPreferences repairPrefs = DataGeneration.dataPrefs(ctx);
        assertTrue(repairPrefs.getLong(retryKey, 0) > 0);
        assertTrue(repairPrefs.edit().putLong(retryKey, 1L).commit());
        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> repaired = BalanceData.readTransactions(ctx);
        assertEquals(2, repaired.size());
        assertEquals(T + 2000, transactionOfAmount(repaired, -100_000L).date);
        assertTrue(Residual.between(repaired).isEmpty());
        assertFalse(repairPrefs.contains(retryKey));
    }

    @Test public void bluCampaignRepairKeepsDeltaFromAStoredGenuineTwoRialStatement()
            throws Exception {
        String previousBody = "بلو\nواریز: 100,000 ریال\nموجودی: 1,000,000 ریال";
        Transaction previous = BalanceData.parseMovement("Blu", BluMessages.SENDER, previousBody,
            T, false, 0);
        assertNotNull(previous);
        retainBluMovement(previousBody, previous);
        Transaction campaign = retainLegacyBluCampaign(T + 1000, previous.balance);
        Transaction genuine = new Transaction("Blu", null, T + 2000, 2L - previous.balance,
            2L, "genuine-two-rial-statement", null);
        String successorBody = "بلو\nپرداخت انجام شد\nموجودی: 900,000 ریال";
        Transaction successor = BalanceData.parseMovement("Blu", BluMessages.SENDER,
            successorBody, T + 3000, true, genuine.balance);
        assertNotNull(successor);
        retainBluMovement(successorBody, successor);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(
            previous, campaign, genuine, successor)));
        markHistoryRulesOutdated(successor.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(3, saved.size());
        assertEquals(successor.date, transactionOfAmount(saved, 899_998L).date);
        assertTrue(Residual.between(saved).isEmpty());
    }

    @Test public void bluCampaignRepairDoesNotReplaceDeltaUsingDashboardOnlyPromo()
            throws Exception {
        Transaction previous = retainBluPredecessor();
        SourceStore.Source promo = SourceStore.capture(ctx, BluMessages.SENDER,
            BLU_LEGACY_CAMPAIGN, T + 1000, 0);
        assertNotNull(promo);
        assertTrue(SourceStore.observeBalance(ctx, promo, 0, "Blu", null, T + 1000, 2L));
        // History had a real two-rial statement, now unavailable. The dashboard observation
        // cannot establish that the campaign was the statement History actually used.
        Transaction payment = BalanceData.parseMovement("Blu", BluMessages.SENDER,
            BLU_CLOCKLESS_SUCCESSOR, T + 2000, true, 2);
        assertNotNull(payment);
        retainBluMovement(BLU_CLOCKLESS_SUCCESSOR, payment);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(previous, payment)));
        seed(BluMessages.SENDER, "بلو\nموجودی: 1,200,000 ریال", T - 1000);
        seed(BluMessages.SENDER, BLU_CLOCKLESS_SUCCESSOR + " ", T + 3000);
        markHistoryRulesOutdated(payment.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        assertEquals(payment.date, transactionOfAmount(saved, 899_998L).date);
    }

    @Test public void bluCampaignRepairDoesNotReplaceMovementWithoutAnExactOldObservation()
            throws Exception {
        Transaction previous = retainBluPredecessor();
        Transaction campaign = retainLegacyBluCampaign(T + 1000, previous.balance);
        Transaction payment = BalanceData.parseMovement("Blu", BluMessages.SENDER,
            BLU_CLOCKLESS_SUCCESSOR, T + 2000, true, 2);
        assertNotNull(payment);
        // A raw source with a matching normalized digest alone does not establish that it
        // produced the existing movement. Its projection might predate source capture.
        seed(BluMessages.SENDER, BLU_CLOCKLESS_SUCCESSOR + " ", payment.date);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(
            previous, campaign, payment)));
        markHistoryRulesOutdated(payment.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        assertEquals(payment.sig, transactionOfAmount(saved, 899_998L).sig);
    }

    @Test public void bluCampaignRepairDoesNotUseAnArchivedClockAsABalance() throws Exception {
        Transaction previous = retainBluPredecessor();
        String malformed = "بلو\nموجودی:\n09:14";
        assertNotNull(SourceStore.capture(ctx, BluMessages.SENDER, malformed, T + 1000, 0));
        Transaction campaign = retainLegacyBluCampaign(T + 2000, previous.balance);
        assertEquals(-999_998L, campaign.amount);
        String successorBody = BLU_CLOCKLESS_SUCCESSOR.replace("موجودی:", "موجودی‌حساب:");
        Transaction contaminated = BalanceData.parseMovement("Blu", BluMessages.SENDER,
            successorBody, T + 3000, true, campaign.balance);
        assertNotNull(contaminated);
        assertEquals(899_998L, contaminated.amount);
        retainBluMovement(successorBody, contaminated);
        assertTrue(BalanceData.writeTransactions(ctx, java.util.Arrays.asList(
            previous, campaign, contaminated)));
        markHistoryRulesOutdated(contaminated.date);

        assertTrue(BalanceData.scanHistoryOutcome(ctx, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(ctx);
        assertEquals(2, saved.size());
        assertEquals(previous.sig, transactionOfAmount(saved, previous.amount).sig);
        Transaction successor = saved.stream().filter(t -> t.date == contaminated.date)
            .findFirst().orElseThrow(() -> new AssertionError("missing Blu successor"));
        assertEquals(Long.valueOf(900_000L), successor.balance);
        assertEquals(-100_000L, successor.amount);
        assertTrue(Residual.between(saved).isEmpty());
    }

    @Test public void banksWithoutReasonRules_scanExactlyAsBefore() throws Exception {
        // A bank absent from the reason table keeps its old behaviour down to an empty reason map.
        seed("500095", DEPOSIT, T + 1000);

        assertEquals(1, BalanceData.scanHistory(ctx));

        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertTrue(BalanceData.readReasons(ctx).isEmpty());
    }

    @Test public void scan_neverOverwritesAUsersOwnNote() throws Exception {
        // The note belongs to the user and the reason to the bank; a rescan may refresh the reason and
        // must leave the note exactly as it was written.
        seed(BluMessages.SENDER, BluMessages.TOPUP, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction t = BalanceData.readTransactions(ctx).get(0);
        BalanceData.setNote(ctx, t, "for my number, not my brother's");
        String key = BalanceData.noteKey(t);

        // A rules bump makes the next scan re-read the message already in the inbox.
        prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
            BalanceData.historyRulesVersion() - 1).commit();
        assertEquals(1, BalanceData.scanHistory(ctx));

        Transaction rescanned = BalanceData.readTransactions(ctx).get(0);
        assertEquals("for my number, not my brother's", BalanceData.getNote(ctx, rescanned));
        assertEquals("شارژ شدی", BalanceData.readReasons(ctx).get(BalanceData.noteKey(rescanned)));
        assertEquals(1, BalanceData.readNotes(ctx).size());
        assertEquals(key, BalanceData.noteKey(rescanned));
    }

    @Test public void incrementalScan_keepsTheReasonOnTheMovementItBelongsTo() throws Exception {
        // A second message must not restate the first one's reason: each movement carries its own.
        seed(BluMessages.SENDER, BluMessages.TOPUP, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));

        seed(BluMessages.SENDER, BluMessages.BILL, T + 2000);
        assertEquals(1, BalanceData.scanHistory(ctx));

        java.util.Map<String, String> reasons = BalanceData.readReasons(ctx);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(2, reasons.size());
        for (Transaction transaction : txs) assertEquals("Blu", transaction.bank);
        assertEquals("شارژ شدی", reasons.get(BalanceData.noteKey(
            transactionOfAmount(txs, -111_000L))));
        assertEquals("پرداخت قبض", reasons.get(BalanceData.noteKey(
            transactionOfAmount(txs, -222_000L))));
        for (String title : reasons.values())
            assertTrue("uncaptioned reason stored: " + title, BankRules.reasonCaption(ctx, title) != null);
    }

    @Test public void hardReset_reReadsTheReasonFromTheInbox() throws Exception {
        // A reset wipes the transactions so the next scan rebuilds from the inbox, and the reason
        // comes back with the message it was read from.
        seed(BluMessages.SENDER, BluMessages.TOPUP, T + 1000);
        BalanceData.scanHistory(ctx);
        String key = BalanceData.noteKey(BalanceData.readTransactions(ctx).get(0));
        assertEquals("شارژ شدی", BalanceData.readReasons(ctx).get(key));

        BalanceData.reset(ctx, false);

        assertTrue(BalanceData.readReasons(ctx).isEmpty());
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals("شارژ شدی", BalanceData.readReasons(ctx)
            .get(BalanceData.noteKey(BalanceData.readTransactions(ctx).get(0))));
    }

    // ---- the channel a movement went through -----------------------------------------------

    @Test public void tejaratMovement_scanStoresTheStatedChannel() throws Exception {
        // The whole feature end to end: a Tejarat message goes into the inbox, the scan reads the
        // movement as it always did, and now also records the channel the money went through.
        seed("TejaratBank", TEJARAT_WITHDRAWAL, T + 1000);

        assertEquals(1, BalanceData.scanHistory(ctx));

        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(-490098000L, txs.get(0).amount);
        String channel = BalanceData.readChannels(ctx).get(BalanceData.noteKey(txs.get(0)));
        assertEquals("سامانه پل (پرداخت لحظه ای)", channel);
        // What is stored is the bank's own wording, so the caption follows the app's language rather
        // than being frozen into the store.
        assertTrue("the caption must be the app's own wording",
            BankRules.channelCaption(ctx, channel) != null);
    }

    @Test public void tejaratMovementWithoutTheChannelLine_isRecordedWithNoChannel() throws Exception {
        // The message the app was never told about in time states no channel. It is a movement like
        // any other — read, dated and summed — and it simply carries no channel.
        seed("TejaratBank", TEJARAT_LATE_MOVEMENT, T + 1000);

        assertEquals(1, BalanceData.scanHistory(ctx));

        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertTrue(BalanceData.readChannels(ctx).isEmpty());
    }

    @Test public void scan_neverStoresAChannelTheAppCannotCaption() throws Exception {
        // An uncaptioned channel must leave nothing behind: the store is never a place where a
        // fragment of a bank message waits to be shown.
        seed("TejaratBank", TejaratMessages.UNKNOWN_CHANNEL, T + 1000);

        assertEquals(1, BalanceData.scanHistory(ctx));

        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertTrue(BalanceData.readChannels(ctx).isEmpty());
    }

    @Test public void incrementalScan_keepsTheChannelOnTheMovementItBelongsTo() throws Exception {
        // A second message must not restate the first one's channel: each movement carries its own.
        seed("TejaratBank", TEJARAT_WITHDRAWAL, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));

        seed("TejaratBank", TejaratMessages.WITHDRAWAL_BRANCH, T + 2000);
        assertEquals(1, BalanceData.scanHistory(ctx));

        java.util.Map<String, String> channels = BalanceData.readChannels(ctx);
        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(2, txs.size());
        assertEquals(2, channels.size());
        for (Transaction transaction : txs) assertEquals("Tejarat", transaction.bank);
        Transaction instant = transactionOfAmount(txs, -490_098_000L);
        Transaction branch = transactionOfAmount(txs, -1_500_000L);
        assertEquals("01351234567890", instant.account);
        assertEquals("01350000000", branch.account);
        assertEquals("سامانه پل (پرداخت لحظه ای)", channels.get(BalanceData.noteKey(instant)));
        assertEquals("شعبه", channels.get(BalanceData.noteKey(branch)));
        for (String channel : channels.values())
            assertTrue("uncaptioned channel stored: " + channel,
                BankRules.channelCaption(ctx, channel) != null);
    }

    @Test public void hardReset_reReadsTheChannelFromTheInbox() throws Exception {
        // A reset wipes the transactions so the next scan rebuilds from the inbox, and the channel
        // comes back with the message it was read from.
        seed("TejaratBank", TEJARAT_WITHDRAWAL, T + 1000);
        BalanceData.scanHistory(ctx);
        String key = BalanceData.noteKey(BalanceData.readTransactions(ctx).get(0));
        assertEquals("سامانه پل (پرداخت لحظه ای)", BalanceData.readChannels(ctx).get(key));

        BalanceData.reset(ctx, false);

        assertTrue(BalanceData.readChannels(ctx).isEmpty());
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals("سامانه پل (پرداخت لحظه ای)", BalanceData.readChannels(ctx)
            .get(BalanceData.noteKey(BalanceData.readTransactions(ctx).get(0))));
    }

    @Test public void scan_neverOverwritesAUsersNoteWithAChannel() throws Exception {
        // The note belongs to the user and the channel to the bank; a rescan may read the channel and
        // must leave the note exactly as it was written.
        seed("TejaratBank", TEJARAT_WITHDRAWAL, T + 1000);
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction t = BalanceData.readTransactions(ctx).get(0);
        BalanceData.setNote(ctx, t, "for my number, not my brother's");

        prefs().edit().putInt(BalanceData.KEY_HISTORY_RULES_VERSION,
            BalanceData.historyRulesVersion() - 1).commit();
        assertEquals(1, BalanceData.scanHistory(ctx));

        Transaction rescanned = BalanceData.readTransactions(ctx).get(0);
        assertEquals("for my number, not my brother's", BalanceData.getNote(ctx, rescanned));
        assertEquals("سامانه پل (پرداخت لحظه ای)",
            BalanceData.readChannels(ctx).get(BalanceData.noteKey(rescanned)));
        assertEquals(1, BalanceData.readNotes(ctx).size());
    }
}
