package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Set;

/**
 * Systematic scan tests against the real SMS provider (instrumented, no UI).
 *
 * Every test starts from a clean inbox + clean prefs, so the full-scan and
 * incremental-scan states are fully deterministic. Test messages are seeded
 * with explicit dates through the com.ashkanrafiee.smsinject helper app, whose
 * MainActivity writes SMS rows with the exact DATE we supply.
 */
@RunWith(AndroidJUnit4.class)
@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)
public class BalanceScanTest {

    /** Arbitrary epoch for seeded test messages. */
    private static final long T = 1_000_000_000L;

    private static final String MELLAT_TRANSFER =
        "\u0628\u0631\u062F\u0627\u0634\u062A100,000,000 \u0645\u0627\u0646\u062F\u0647 77,222,945";
    private static final String MELLAT_FEE =
        "\u0628\u0631\u062F\u0627\u0634\u062A10,000 \u0645\u0627\u0646\u062F\u0647 177,222,945";
    private static final String RESALAT_TRANSFER =
        "-200,000,000  \n06/22_20:37 \n\u0645\u0627\u0646\u062F\u0647: 2,279,545,033";
    private static final String RESALAT_FEE =
        "-40,000  \n06/22_20:37 \n\u0645\u0627\u0646\u062F\u0647: 2,279,505,033";

    private Context ctx;
    private boolean shellIdentityAdopted;

    @Before public void setUp() throws Exception {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        BalanceData.reset(ctx, true);
        InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .grantRuntimePermission(ctx.getPackageName(), android.Manifest.permission.READ_SMS);
        assertEquals(PackageManager.PERMISSION_GRANTED, ctx.getPackageManager()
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
        try (java.io.InputStream is = new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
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

    private SharedPreferences prefs() {
        return ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
    }

    private long watermark() {
        return prefs().getLong(BalanceData.KEY_SCANNED_THROUGH, 0);
    }

    private int storedRulesVersion() {
        return prefs().getInt(BalanceData.KEY_RULES_VERSION, -1);
    }

    private static long date(Bank b) {
        return b.date;
    }

    private static long amount(Bank b) {
        return b.amount;
    }

    private static Bank find(LinkedHashMap<String, Bank> map, String bank) {
        return map.get(bank);
    }

    /** A movement announced on the 7th, delivered on the 31st, and a later movement from the 8th
     *  that arrived on the 30th. The delayed one is the last to turn up, so anything that reads
     *  delivery order alone shows yesterday's balance as today's. */
    private static final String TEJARAT_OLDER_BUT_LATE =
        "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A* \n"
        + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
        + "\u0628\u0631\u062F\u0627\u0634\u062A: 490,098,000 \u0631\u06CC\u0627\u0644 \n"
        + "\u0645\u0627\u0646\u062F\u0647: 8,465,016 \u0631\u06CC\u0627\u0644 \n"
        + "1405/06/07\n20:16";
    private static final String TEJARAT_NEWER_BUT_EARLY =
        "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A* \n"
        + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
        + "\u0648\u0627\u0631\u06CC\u0632: 805,000,000 \u0631\u06CC\u0627\u0644 \n"
        + "\u0645\u0627\u0646\u062F\u0647: 2,533,435,016 \u0631\u06CC\u0627\u0644 \n"
        + "1405/06/08\n10:00";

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

    @Test public void aDelayedMessage_neverBecomesTheBalanceJustBecauseItArrivedLast() throws Exception {
        // The balance card reads one message per account. Picked by delivery, the newest arrival
        // wins, so a message about the 7th that turned up on the 31st would overwrite the balance
        // from the 8th and the user would be told their account is a fortnight older than it is.
        // Picked by the time the bank wrote, the 8th wins \u2014 which is also the only reading that
        // keeps the stored balance moving forward, since a balance may never travel back in time.
        seed("TejaratBank", TEJARAT_OLDER_BUT_LATE, at(2026, 8, 31, 9, 0));
        seed("TejaratBank", TEJARAT_NEWER_BUT_EARLY, at(2026, 8, 30, 11, 0));

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));

        Bank tejarat = saved.get("Tejarat|01351234567890");
        assertNotNull("the account must be keyed by its number, not folded into the bank slot",
            tejarat);
        assertEquals("the balance from the later-stated movement, not the last delivery",
            2533435016L, amount(tejarat));
        assertEquals("carrying the time the bank stated for it",
            persian(1405, 6, 8, 10, 0), date(tejarat));
        assertTrue("and it must not carry the delayed message's arrival",
            date(tejarat) < at(2026, 8, 31, 9, 0));
    }

    @Test public void rulesReparse_samePhysicalSourceCanCorrectBalanceAndEarlierEventDate() throws Exception {
        long arrival = at(2026, 8, 30, 11, 0);
        seed("TejaratBank", TEJARAT_NEWER_BUT_EARLY, arrival);
        String account = "01351234567890";
        LinkedHashMap<String, Bank> old = new LinkedHashMap<>();
        old.put("Tejarat|" + account, new Bank("Tejarat", 42L, arrival, "TejaratBank", account));
        assertTrue(BalanceData.write(ctx, old));
        SourceStore.Source source = SourceStore.capture(ctx, "TejaratBank", TEJARAT_NEWER_BUT_EARLY,
            arrival, BankRules.VERSION);
        SourceStore.observeBalance(ctx, source, 0, "Tejarat", account, arrival, 42L);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(1, saved.size());
        Bank corrected = saved.get("Tejarat|" + account);
        assertEquals(2533435016L, corrected.amount);
        assertEquals(persian(1405, 6, 8, 10, 0), corrected.date);
    }

    @Test public void rulesReparse_withoutSameSourceProofPreservesNewerDeletedBalance() throws Exception {
        long arrival = at(2026, 8, 31, 11, 0);
        seed("TejaratBank", TEJARAT_OLDER_BUT_LATE, arrival);
        String account = "01351234567890";
        LinkedHashMap<String, Bank> old = new LinkedHashMap<>();
        old.put("Tejarat|" + account, new Bank("Tejarat", 42L,
            persian(1405, 6, 8, 10, 0), "TejaratBank", account));
        assertTrue(BalanceData.write(ctx, old));
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(42L, saved.get("Tejarat|" + account).amount);
        assertEquals(persian(1405, 6, 8, 10, 0), saved.get("Tejarat|" + account).date);
    }

    private static final String BLU_LEGACY_CAMPAIGN =
        BluMessages.PROMOTION + "\nhttps://campaign.blubank.com/2x";

    private void retainBluBalance(String body, long date, long balance) throws Exception {
        SourceStore.Source source = SourceStore.capture(ctx, BluMessages.SENDER, body, date, 0);
        assertNotNull(source);
        assertTrue(SourceStore.observeBalance(ctx, source, 0, "Blu", null, date, balance));
    }

    private void writeLegacyBluBalance(long date) throws Exception {
        LinkedHashMap<String, Bank> old = new LinkedHashMap<>();
        old.put("Blu", new Bank("Blu", 2L, date, BluMessages.SENDER));
        assertTrue(BalanceData.write(ctx, old));
        assertTrue(prefs().edit().putLong(BalanceData.KEY_SCANNED_THROUGH, date)
            .putInt(BalanceData.KEY_RULES_VERSION, BankRules.VERSION - 1).commit());
    }

    @Test public void bluCampaignRulesReparseRestoresOlderInboxBalance() throws Exception {
        long date = T + 1000;
        writeLegacyBluBalance(date);
        retainBluBalance(BLU_LEGACY_CAMPAIGN, date, 2L);
        seed(BluMessages.SENDER, "بلو\nموجودی: 87,654 ریال", T);
        seed(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN, date);
        seed(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN.replace("\n", "\r\n"), date);

        assertTrue(BalanceData.scanSmsOutcome(ctx, new LinkedHashMap<>(), null).succeeded());
        Bank restored = BalanceData.read(ctx).get("Blu");
        assertNotNull(restored);
        assertEquals(87_654L, restored.amount);
        assertEquals(T, restored.date);
        assertEquals(BluMessages.SENDER, restored.sender);
        assertEquals(BankRules.VERSION, storedRulesVersion());
    }

    @Test public void bluCampaignRulesReparseUsesInboxWhenObservationIsMissing() throws Exception {
        long date = T + 1000;
        writeLegacyBluBalance(date);
        seed(BluMessages.SENDER, "بلو\nموجودی: 87,654 ریال", T);
        seed(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN, date);

        assertEquals(1, BalanceData.scanSms(ctx, new LinkedHashMap<>()));
        Bank restored = BalanceData.read(ctx).get("Blu");
        assertNotNull(restored);
        assertEquals(87_654L, restored.amount);
        assertEquals(T, restored.date);
        assertEquals(BankRules.VERSION, storedRulesVersion());
    }

    @Test public void bluCampaignRulesReparseRequiresUniqueExactInboxMessage() throws Exception {
        long date = T + 1000;
        writeLegacyBluBalance(date);
        String distinct = BLU_LEGACY_CAMPAIGN.replace("\n", "\r\n");
        assertFalse(BLU_LEGACY_CAMPAIGN.equals(distinct));
        assertEquals(BalanceData.contentHash(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN),
            BalanceData.contentHash(BluMessages.SENDER, distinct));
        seed(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN, date);
        seed(BluMessages.SENDER, distinct, date);

        assertEquals(0, BalanceData.scanSms(ctx, new LinkedHashMap<>()));
        Bank preserved = BalanceData.read(ctx).get("Blu");
        assertNotNull(preserved);
        assertEquals(2L, preserved.amount);
        assertEquals(date, preserved.date);
    }

    @Test public void bluCampaignRulesReparseKeepsCompetingTwoRialInboxBalance() throws Exception {
        long date = T + 1000;
        writeLegacyBluBalance(date);
        seed(BluMessages.SENDER, "بلو\nموجودی: ۲ ریال", date);
        seed(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN, date);

        assertEquals(0, BalanceData.scanSms(ctx, new LinkedHashMap<>()));
        Bank preserved = BalanceData.read(ctx).get("Blu");
        assertNotNull(preserved);
        assertEquals(2L, preserved.amount);
        assertEquals(date, preserved.date);
    }

    @Test public void bluCampaignRulesReparseKeepsCompetingTwoRialArchivedMessage() throws Exception {
        long date = T + 1000;
        writeLegacyBluBalance(date);
        // History can capture the raw message even when it did not record a balance observation.
        assertNotNull(SourceStore.capture(ctx, BluMessages.SENDER, "بلو\nموجودی: ۲ ریال", date, 0));
        seed(BluMessages.SENDER, "بلو\nموجودی: 87,654 ریال", T);
        seed(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN, date);

        assertEquals(0, BalanceData.scanSms(ctx, new LinkedHashMap<>()));
        Bank preserved = BalanceData.read(ctx).get("Blu");
        assertNotNull(preserved);
        assertEquals(2L, preserved.amount);
        assertEquals(date, preserved.date);
    }

    @Test public void bluCampaignRulesReparseRestoresOlderRetainedBalanceWithEmptyInbox()
            throws Exception {
        long date = T + 1000;
        writeLegacyBluBalance(date);
        retainBluBalance(BLU_LEGACY_CAMPAIGN, date, 2L);
        retainBluBalance("بلو\nموجودی‌حساب: 87,654 ریال", T, 87_654L);
        retainBluBalance("بلو\nموجودی:\n09:14", T + 500, 9L);

        assertTrue(BalanceData.scanSmsOutcome(ctx, new LinkedHashMap<>(), null).succeeded());
        Bank restored = BalanceData.read(ctx).get("Blu");
        assertNotNull(restored);
        assertEquals(87_654L, restored.amount);
        assertEquals(T, restored.date);
        assertEquals(BluMessages.SENDER, restored.sender);
    }

    @Test public void bluCampaignRepairDoesNotChooseBetweenConflictingArchivedBalancesAtSameTime()
            throws Exception {
        long date = T + 1000;
        writeLegacyBluBalance(date);
        retainBluBalance(BLU_LEGACY_CAMPAIGN, date, 2L);
        retainBluBalance("بلو\nموجودی: 87,654 ریال", T, 87_654L);
        retainBluBalance("بلو\nموجودی: 54,321 ریال", T, 54_321L);

        assertTrue(BalanceData.scanSmsOutcome(ctx, new LinkedHashMap<>(), null).succeeded());
        assertFalse(BalanceData.read(ctx).containsKey("Blu"));
    }

    @Test public void bluCampaignRulesReparseClearsOnlyProvenSnapshot() throws Exception {
        long date = T + 1000;
        writeLegacyBluBalance(date);
        retainBluBalance(BLU_LEGACY_CAMPAIGN, date, 2L);
        assertTrue(BalanceData.scanSmsOutcome(ctx, new LinkedHashMap<>(), null).succeeded());
        assertFalse(BalanceData.read(ctx).containsKey("Blu"));

        // A later restore of a genuine two-rial snapshot does not match the campaign observation.
        writeLegacyBluBalance(date + 1000);
        assertTrue(BalanceData.scanSmsOutcome(ctx, new LinkedHashMap<>(), null).succeeded());
        Bank preserved = BalanceData.read(ctx).get("Blu");
        assertNotNull(preserved);
        assertEquals(2L, preserved.amount);
        assertEquals(date + 1000, preserved.date);
    }

    @Test public void bluCampaignRulesReparseUsesLaterDeliveryForSameEventMinute() throws Exception {
        long event = persian(1405, 7, 6, 9, 14);
        long campaignArrival = event + 3000;
        writeLegacyBluBalance(campaignArrival);
        retainBluBalance(BLU_LEGACY_CAMPAIGN, campaignArrival, 2L);
        seed(BluMessages.SENDER, "بلو\nموجودی: 45,678 ریال\n۹:۱۴\n۱۴۰۵.۰۷.۰۶", event + 1000);
        String later = "بلو\nموجودی: 87,654 ریال\n۹:۱۴\n۱۴۰۵.۰۷.۰۶";
        SourceStore.Source source = SourceStore.capture(ctx, BluMessages.SENDER, later, event + 2000, 0);
        assertTrue(SourceStore.observeBalance(ctx, source, 0, "Blu", null, event, 87_654L));

        assertTrue(BalanceData.scanSmsOutcome(ctx, new LinkedHashMap<>(), null).succeeded());
        Bank restored = BalanceData.read(ctx).get("Blu");
        assertNotNull(restored);
        assertEquals(event, restored.date);
        assertEquals(87_654L, restored.amount);
    }

    @Test public void rulesReparse_accountCorrectionKeepsNewerDestinationSnapshot() throws Exception {
        long arrival = at(2026, 8, 30, 11, 0);
        seed("TejaratBank", TEJARAT_NEWER_BUT_EARLY, arrival);
        String destination = "01351234567890";
        String obsolete = "wrong-account";
        long retainedDate = persian(1405, 6, 9, 10, 0);
        LinkedHashMap<String, Bank> old = new LinkedHashMap<>();
        old.put("Tejarat|" + obsolete, new Bank("Tejarat", 42L, arrival, "TejaratBank", obsolete));
        old.put("Tejarat|" + destination,
            new Bank("Tejarat", 99L, retainedDate, "TejaratBank", destination));
        assertTrue(BalanceData.write(ctx, old));
        SourceStore.Source source = SourceStore.capture(ctx, "TejaratBank", TEJARAT_NEWER_BUT_EARLY,
            arrival, BankRules.VERSION);
        SourceStore.observeBalance(ctx, source, 0, "Tejarat", obsolete, arrival, 42L);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(1, saved.size());
        assertNull(saved.get("Tejarat|" + obsolete));
        assertEquals(99L, saved.get("Tejarat|" + destination).amount);
        assertEquals(retainedDate, saved.get("Tejarat|" + destination).date);
    }

    // ============================================================
    // Full-first-scan behaviour
    // ============================================================

    @Test public void freshInstall_fullScanFindsEverySeededBankAndPersists() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC \u062D\u0633\u0627\u0628 \u0634\u0645\u0627: 1,000,000 \u0631\u06CC\u0627\u0644", T + 1000);
        seed("500095", "available balance 5,000,000", T + 2000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(2, matched);
        Bank tejarat = find(saved, "Tejarat");
        Bank saman = find(saved, "Saman");
        assertEquals(1000000L, amount(tejarat));
        assertEquals(T + 1000, date(tejarat));
        assertEquals(5000000L, amount(saman));
        assertEquals(T + 2000, date(saman));
        assertEquals(T + 2000, watermark());
        assertEquals(BankRules.VERSION, storedRulesVersion());

        LinkedHashMap<String, Bank> reread = BalanceData.read(ctx);
        assertEquals(2, reread.size());
        assertEquals(5000000L, amount(find(reread, "Saman")));
    }

    @Test public void unchangedBalanceWrite_keepsEncryptedPayload() throws Exception {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Mellat", new Bank("Mellat", 1_000_000L, T, "5000973189"));
        assertTrue(BalanceData.write(ctx, saved));
        String before = DataGeneration.dataPrefs(ctx).getString(BalanceData.KEY_BALANCES, null);
        assertNotNull(before);

        assertTrue(BalanceData.write(ctx, saved));
        assertEquals("an unchanged balance map must not be re-encrypted", before,
            DataGeneration.dataPrefs(ctx).getString(BalanceData.KEY_BALANCES, null));
        LinkedHashMap<String, Bank> reread = BalanceData.read(ctx);
        assertEquals(1, reread.size());
        assertEquals(1_000_000L, reread.get("Mellat").amount);
        assertEquals(T, reread.get("Mellat").date);
        assertEquals("5000973189", reread.get("Mellat").sender);
    }

    @Test public void legacyBalanceRead_migratesToEncryptedPayload() throws Exception {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Mellat", new Bank("Mellat", 1_000_000L, T, "5000973189"));
        String legacy = BalanceData.serialize(saved);
        assertTrue(DataGeneration.dataPrefs(ctx).edit()
            .putString(BalanceData.KEY_BALANCES, legacy).commit());

        assertEquals(1, BalanceData.read(ctx).size());
        String migrated = DataGeneration.dataPrefs(ctx).getString(BalanceData.KEY_BALANCES, null);
        assertNotNull(migrated);
        assertTrue("legacy balance data must be encrypted during migration",
            !migrated.trim().startsWith("{"));
    }

    @Test public void liveBalanceScan_persistsBalanceObservations_andRetriesDoNotDuplicate()
            throws Exception {
        String body = "available balance 5,000,000";
        seed("500095", body, T + 1000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(1L, SourceStore.sourceCount(ctx));
        assertEquals(1L, SourceStore.balanceObservationCount(ctx));
        SourceStore.BalancePage page = SourceStore.pageBalances(ctx, -1, 8);
        assertEquals(1, page.rows.size());
        assertEquals("Saman", page.rows.get(0).bank);
        assertEquals(5_000_000L, page.rows.get(0).balance);

        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(1L, SourceStore.sourceCount(ctx));
        assertEquals(1L, SourceStore.balanceObservationCount(ctx));
    }

    @Test public void fullScan_supersedesLegacyPlainSlot_whenMessagesAreReKeyedPerAccount() throws Exception {
        // Upgrade path from before account keys: the stored map holds a plain "Melli" slot carrying the
        // balance merged across accounts. A full re-scan that re-keys Melli messages per account must
        // drop that legacy slot, or the old merged balance is shown (and summed) beside the new
        // per-account rows.
        LinkedHashMap<String, Bank> legacy = new LinkedHashMap<>();
        legacy.put("Melli", new Bank("Melli", 7_408_835L, T, "9830009417", null));
        BalanceData.write(ctx, legacy);

        seed("9830009417", "\u0627\u0646\u062A\u0642\u0627\u0644\u06CC:87,925,688-\n"
            + "\u062D\u0633\u0627\u0628:10001\n"
            + "\u0645\u0627\u0646\u062F\u0647:7,408,835\n"
            + "0620-17:09", T + 1000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));

        LinkedHashMap<String, Bank> after = BalanceData.read(ctx);
        assertEquals(1, after.size());
        assertNull(after.get("Melli"));
        Bank acct = after.get("Melli|10001");
        assertNotNull(acct);
        assertEquals(7_408_835L, acct.amount);
        assertEquals("10001", acct.account);
        assertEquals("9830009417", acct.sender);
    }

    @Test public void tejaratMessagesWithTwoAccounts_staySeparateEntries() throws Exception {
        // Tejarat movement messages state their account on the "حساب:" line. A single bank with two
        // accounts is no exception: each account keeps its own balance entry beside the other.
        seed("TejaratBank", "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A*\n"
            + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
            + "\u0628\u0631\u062F\u0627\u0634\u062A: 490,098,000 \u0631\u06CC\u0627\u0644 \n"
            + "\u0627\u0632 \u0637\u0631\u06CC\u0642: \u0633\u0627\u0645\u0627\u0646\u0647 \u067E\u0644 (\u067E\u0631\u062F\u0627\u062E\u062A \u0644\u062D\u0638\u0647 \u0627\u06CC)  \n"
            + "\u0645\u0627\u0646\u062F\u0647: 8,465,016 \u0631\u06CC\u0627\u0644 \n"
            + "1405/06/07\n20:16", T + 1000);
        seed("TejaratBank", "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A*\n"
            + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
            + "\u0648\u0627\u0631\u06CC\u0632: 105,000,000 \u0631\u06CC\u0627\u0644 \n"
            + "\u0627\u0632 \u0637\u0631\u06CC\u0642: \u0633\u0627\u0645\u0627\u0646\u0647 \u067E\u0644 (\u067E\u0631\u062F\u0627\u062E\u062A \u0644\u062D\u0638\u0647 \u0627\u06CC)  \n"
            + "\u0645\u0627\u0646\u062F\u0647: 113,465,016 \u0631\u06CC\u0627\u0644 \n"
            + "1405/06/07\n20:17", T + 2000);
        seed("TejaratBank", "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A*\n"
            + "\u062D\u0633\u0627\u0628: 01351234567891 \n"
            + "\u0648\u0627\u0631\u06CC\u0632: 805,000,000 \u0631\u06CC\u0627\u0644 \n"
            + "\u0627\u0632 \u0637\u0631\u06CC\u0642: \u0633\u0627\u0645\u0627\u0646\u0647 \u067E\u0644 (\u067E\u0631\u062F\u0627\u062E\u062A \u0644\u062D\u0638\u0647 \u0627\u06CC)  \n"
            + "\u0645\u0627\u0646\u062F\u0647: 2,533,435,016 \u0631\u06CC\u0627\u0644 \n"
            + "1405/06/06\n00:08", T + 3000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(2, BalanceData.scanSms(ctx, saved));   // one entry per account

        LinkedHashMap<String, Bank> after = BalanceData.read(ctx);
        assertEquals(2, after.size());
        Bank acct1 = after.get("Tejarat|01351234567890");
        Bank acct2 = after.get("Tejarat|01351234567891");
        assertNotNull(acct1);
        assertNotNull(acct2);
        assertEquals(113_465_016L, acct1.amount);      // account 1 latest balance of its pair
        assertEquals(2_533_435_016L, acct2.amount);
        assertEquals("01351234567890", acct1.account);
        assertEquals("01351234567891", acct2.account);
    }

    @Test public void parsianAccountOpeningLine_singleAccountEntry() throws Exception {
        // Parsian movement messages open with the account on its own line, so they land in a
        // per-account entry instead of a bank-wide slot.
        seed("PARSIANBANK", "30101234567890\n"
            + "\u0645\u0628\u0644\u063A:500,000-\n"
            + "\u0645\u0627\u0646\u062F\u0647:7,533,540\n"
            + "05/06\n06:12", T + 1000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));

        LinkedHashMap<String, Bank> after = BalanceData.read(ctx);
        assertEquals(1, after.size());
        Bank acct = after.get("Parsian|30101234567890");
        assertNotNull(acct);
        assertEquals(7_533_540L, acct.amount);
        assertEquals("30101234567890", acct.account);
    }

    @Test public void mehrAccountOpeningLine_singleAccountEntry() throws Exception {
        // Mehr Iran movements open with the account digits alone (RTL bidi-wrapped), so their
        // balances land in a per-account entry instead of a bank-wide slot.
        seed("B.QMEHRIRAN", "\u202A302601234567890123\u202C\n400,000-\n1405/6/29-20:30\n"
            + "\u0645\u0627\u0646\u062F\u0647:865,083", T + 1000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));

        LinkedHashMap<String, Bank> after = BalanceData.read(ctx);
        assertEquals(1, after.size());
        Bank acct = after.get("Mehr|302601234567890123");
        assertNotNull(acct);
        assertEquals(865_083L, acct.amount);
        assertEquals("302601234567890123", acct.account);
    }

    @Test public void pasargadDottedAccountLine_singleAccountEntry() throws Exception {
        // Pasargad movements open with the four-part dotted account id alone, so their balances land
        // in a per-account entry (dotted id kept verbatim) instead of a bank-wide slot.
        seed("B.Pasargad", "123.456.78901234.5\n-508,000\n06/29_21:06\n\u0645\u0627\u0646\u062F\u0647: 51,289",
            T + 1000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));

        LinkedHashMap<String, Bank> after = BalanceData.read(ctx);
        assertEquals(1, after.size());
        Bank acct = after.get("Pasargad|123.456.78901234.5");
        assertNotNull(acct);
        assertEquals(51_289L, acct.amount);
        assertEquals("123.456.78901234.5", acct.account);
    }

    @Test public void zaminRuleUpgradeReReadsOlderSmsAndKeepsNewerUnassignedBalance() throws Exception {
        String first = "Zamin|200-809-0123456-1";
        String second = "Zamin|200-809-0123457-1";
        seed("IZBANK", "\u202A200-809-0123456-1\u202C\n-180,950\nمانده 432,491", T);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Zamin", new Bank("Zamin", 367_511L, T + 1000, "IZBANK", null));
        assertTrue(BalanceData.write(ctx, saved));
        assertTrue(prefs().edit().putLong(BalanceData.KEY_SCANNED_THROUGH, T + 1000)
            .putInt(BalanceData.KEY_RULES_VERSION, -1).commit());

        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertEquals(432_491L, saved.get(first).amount);
        assertEquals(367_511L, saved.get("Zamin").amount);
        assertEquals(BankRules.VERSION, prefs().getInt(BalanceData.KEY_RULES_VERSION, -1));
        LinkedHashMap<String, Bank> display = new LinkedHashMap<>(saved);
        BalanceData.limitZaminBalancesForDisplay(display, BalanceData.getExcluded(ctx));
        assertEquals(1, display.size());
        assertNull(display.get("Zamin").account);
        assertEquals(367_511L, display.get("Zamin").amount);
        assertNull(BalanceWidgetProvider.widgetBalances(ctx).get(first));

        seed("IZBANK", "200-809-0123456-1\n-100,000\nمانده 267,511", T + 2000);
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertEquals(267_511L, BalanceWidgetProvider.widgetBalances(ctx).get(first).amount);
        assertNull(BalanceWidgetProvider.widgetBalances(ctx).get("Zamin"));

        seed("IZBANK", "200-809-0123457-1\n-200,000\nمانده 1,758,461", T + 3000);
        seed("IZBANK", "-200,000\nمانده 167,511", T + 4000);
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertEquals(167_511L, saved.get("Zamin").amount);
        assertEquals(267_511L, saved.get(first).amount);
        assertEquals(1_758_461L, saved.get(second).amount);
        display = BalanceData.read(ctx);
        BalanceData.limitZaminBalancesForDisplay(display, BalanceData.getExcluded(ctx));
        assertEquals(2, display.size());
        assertNull(display.get("Zamin"));
        assertNotNull(display.get(first));
        assertNotNull(display.get(second));
    }

    @Test public void zaminRuleUpgradePreservesExclusionWhenOnlyTheInboxHasTheSource() throws Exception {
        String account = "200-809-0123456-1";
        String key = "Zamin|" + account;
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Zamin", new Bank("Zamin", 367_511L, T, "IZBANK", null));
        assertTrue(BalanceData.write(ctx, saved));
        BalanceData.setExcluded(ctx, java.util.Collections.singleton("Zamin"));
        assertEquals(0L, SourceStore.balanceObservationCount(ctx));
        seed("IZBANK", account + "\n-180,950\nمانده 367,511", T);
        seed("IZBANK", "200-809-0123457-1\n-100,000\nمانده 548,461", T + 1000);

        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertNull(saved.get("Zamin"));
        assertEquals(367_511L, saved.get(key).amount);
        assertTrue(BalanceData.isExcluded(ctx, key));
        assertFalse(BalanceData.isExcluded(ctx, "Zamin|200-809-0123457-1"));

        BalanceData.toggleExcluded(ctx, key);
        assertTrue(prefs().edit().remove(BalanceData.KEY_RULES_VERSION).commit());
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertFalse("a later rescan must preserve the user's new choice", BalanceData.isExcluded(ctx, key));
    }

    @Test public void zaminRuleUpgradeDoesNotAssignExclusionToCompetingInboxAccounts() throws Exception {
        String dateLine = "\n1405/8/29-2:47";
        long date = at(2026, 11, 20, 2, 47);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Zamin", new Bank("Zamin", 367_511L, date, "IZBANK", null));
        assertTrue(BalanceData.write(ctx, saved));
        BalanceData.setExcluded(ctx, java.util.Collections.singleton("Zamin"));
        seed("IZBANK", "200-809-0123456-1\n-180,950\nمانده 367,511" + dateLine, date + 1000);
        seed("IZBANK", "200-809-0123457-1\n-125,000\nمانده 367,511" + dateLine, date + 2000);

        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertEquals(3, saved.size());
        assertEquals(java.util.Collections.singleton("Zamin"), BalanceData.getExcluded(ctx));
    }

    @Test public void zaminRuleUpgradeRetriesDeletedBalanceAfterSourceWriteFailure() throws Exception {
        String account = "200-809-0123456-1";
        String dateLine = "\n1405/8/29-2:47";
        String deleted = account + "\n-180,950\nمانده 367,511" + dateLine;
        long event = at(2026, 11, 20, 2, 47);
        long older = event + 1000;
        long newer = event + 2000;
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Zamin", new Bank("Zamin", 367_511L, event, "IZBANK", null));
        assertTrue(BalanceData.write(ctx, saved));
        BalanceData.setExcluded(ctx, java.util.Collections.singleton("Zamin"));
        SourceStore.Source source = SourceStore.capture(ctx, "IZBANK", deleted, newer, 0);
        assertNotNull(source);
        assertTrue(SourceStore.observeBalance(ctx, source, 0, "Zamin", null, event, 367_511L));
        seed("IZBANK", account + "\n-100,000\nمانده 548,461" + dateLine, older);

        // Fail only writes for the retained SMS. Inbox capture and its checkpoint still work.
        try (android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase.openDatabase(
                DataGeneration.context(ctx).getDatabasePath(SourceStore.DB_NAME).getPath(), null,
                 android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
            db.execSQL("CREATE TABLE zamin_write_gate (armed INTEGER)");
            db.execSQL("INSERT INTO zamin_write_gate VALUES (1)");
            db.execSQL("CREATE TRIGGER fail_zamin_rekey BEFORE INSERT ON " + SourceStore.BALANCE_TABLE
                + " WHEN NEW.source_id = " + source.id + " AND EXISTS (SELECT 1 FROM zamin_write_gate)"
                + " BEGIN SELECT RAISE(ABORT, 'test'); END");
            try {
                assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
                assertEquals(367_511L, saved.get("Zamin").amount);
                assertTrue(BalanceData.isExcluded(ctx, "Zamin|" + account));
                assertEquals(BankRules.VERSION, storedRulesVersion());
                assertEquals(older, watermark());
            } finally {
                db.execSQL("DELETE FROM zamin_write_gate");
            }
        }
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertNull(saved.get("Zamin"));
        Bank migrated = saved.get("Zamin|" + account);
        assertNotNull(migrated);
        assertEquals(367_511L, migrated.amount);
        assertEquals(event, migrated.date);
        assertTrue(BalanceData.isExcluded(ctx, "Zamin|" + account));
        assertTrue(BalanceData.isExcluded(ctx, "Zamin"));

        seed("IZBANK", account + "\n-50,000\nمانده 460,000" + dateLine, older + 500);
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertEquals(367_511L, saved.get("Zamin|" + account).amount);
        seed("IZBANK", account + "\n-50,000\nمانده 317,511" + dateLine, newer + 1000);
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertEquals(317_511L, saved.get("Zamin|" + account).amount);
    }

    @Test public void zaminUnassignedBalanceCannotReplaceAnExcludedAccountOnDisplay() throws Exception {
        String key = "Zamin|200-809-0123456-1";
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put(key, new Bank("Zamin", 548_461L, T, "IZBANK", "200-809-0123456-1"));
        saved.put("Zamin", new Bank("Zamin", 367_511L, T + 1000, "IZBANK", null));
        assertTrue(BalanceData.write(ctx, saved));
        BalanceData.setExcluded(ctx, java.util.Collections.singleton(key));
        Set<String> excluded = BalanceData.getExcluded(ctx);
        BalanceData.limitZaminBalancesForDisplay(saved, excluded);
        assertEquals(java.util.Collections.singleton(key), saved.keySet());
        assertEquals(java.util.Collections.singleton(key),
            BalanceWidgetProvider.widgetBalances(ctx).keySet());
        assertTrue(BalanceData.isExcluded(excluded, key));
    }

    @Test public void wepodDottedAccounts_fullScanSeparatesBalancesAndKeepsUnprovenSlot() throws Exception {
        LinkedHashMap<String, Bank> legacy = new LinkedHashMap<>();
        legacy.put("Wepod", new Bank("Wepod", 42L, T, "+985000114", null));
        assertTrue(BalanceData.write(ctx, legacy));

        seed("+985000114", "123.456.78901234.5\n-508,000\n06/29_21:06\n\u0645\u0627\u0646\u062F\u0647: 51,289",
            at(2026, 9, 20, 21, 7));
        seed("+985000114", "123.456.78901234.5\n+120,000\n06/30_09:14\n\u0645\u0627\u0646\u062F\u0647: 171,289",
            at(2026, 9, 21, 9, 15));
        seed("+985000114", "123.456.78901235.6\n-508,000\n06/30_09:16\n\u0645\u0627\u0646\u062F\u0647: 951,289",
            at(2026, 9, 21, 9, 17));

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(2, BalanceData.scanSms(ctx, saved));

        LinkedHashMap<String, Bank> after = BalanceData.read(ctx);
        assertEquals(3, after.size());
        assertEquals(42L, after.get("Wepod").amount);
        assertNull(after.get("Wepod").account);
        Bank first = after.get("Pasargad|123.456.78901234.5");
        Bank second = after.get("Pasargad|123.456.78901235.6");
        assertNotNull(first);
        assertNotNull(second);
        assertEquals(171_289L, first.amount);
        assertEquals(951_289L, second.amount);
        assertEquals("123.456.78901234.5", first.account);
        assertEquals("123.456.78901235.6", second.account);
        assertEquals("+985000114", first.sender);
        assertEquals("+985000114", second.sender);
    }

    private static String dottedBalance(String accountLine, String statedDate, long balance) {
        return accountLine + "\n" + statedDate + "\n\u0645\u0627\u0646\u062F\u0647: " + balance;
    }

    private void markBeforePasargadUpgrade(long through) {
        assertTrue(DataGeneration.dataPrefs(ctx).edit().remove(DottedAccountMigration.KEY_COMPLETE)
            .putBoolean("dotted_account_whitespace_v1", true).commit());
        assertTrue(prefs().edit().putLong(BalanceData.KEY_SCANNED_THROUGH, through)
            .putInt(BalanceData.KEY_RULES_VERSION, BankRules.VERSION - 1).commit());
    }

    @Test public void mixedSenderUpgrade_replaysBelowWatermarkAndKeepsNewestZero() throws Exception {
        String account = "123.456.78901234.5";
        long date = persian(1405, 6, 30, 9, 14);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Wepod|" + account, new Bank("Wepod", 900, date, "+985000114", account));
        assertTrue(BalanceData.write(ctx, saved));
        seed("B.Pasargad", dottedBalance(account, "06/30_09:15", 800), date + 60_000);
        seed("+985000114", dottedBalance(account, "06/30_09:16", 0), date + 120_000);
        markBeforePasargadUpgrade(date + 180_000);
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertEquals(1, saved.size());
        Bank newest = saved.get("Pasargad|" + account);
        assertEquals("Pasargad", newest.name);
        assertEquals(0, newest.amount);
        assertEquals(date + 120_000, newest.date);
        assertEquals("+985000114", newest.sender);
        assertEquals(0, BalanceData.read(ctx).get("Pasargad|" + account).amount);
        assertEquals(0, BalanceData.scanSms(ctx, saved));
    }

    @Test public void emptyInboxUpgrade_keepsWinningSnapshotAndItsExclusion() throws Exception {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        for (String id : new String[]{"newer", "older", "tie", "only"}) {
            long date = T + ("newer".equals(id) ? 2 : "tie".equals(id) ? 1 : 0);
            saved.put("Wepod|" + id, new Bank("Wepod", 0, date, "+985000114", id));
            if (!"only".equals(id))
                saved.put("Pasargad|" + id, new Bank("Pasargad", 900, T + 1, "B.Pasargad", id));
        }
        assertTrue(BalanceData.write(ctx, saved));
        // Store the pre-upgrade spellings; the current setter would canonicalize them.
        assertTrue(prefs().edit().putString(BalanceData.KEY_EXCLUDED,
            "[\"Wepod|newer\",\"Wepod|older\",\"Wepod|tie\",\"Wepod|only\"]").commit());
        markBeforePasargadUpgrade(T + 3);
        assertTrue(BalanceData.isExcluded(ctx, "Wepod|newer"));
        assertFalse(BalanceData.isExcluded(ctx, "Pasargad|older"));
        assertEquals(4, BalanceWidgetProvider.widgetBalances(ctx).size());
        BalanceData.toggleExcluded(ctx, "Melli");
        BalanceData.toggleExcluded(ctx, "Melli");
        for (int pass = 0; pass < 2; pass++) {
            assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
            assertEquals(4, saved.size());
            assertEquals(0, saved.get("Pasargad|newer").amount);
            assertEquals(900, saved.get("Pasargad|older").amount);
            assertEquals(900, saved.get("Pasargad|tie").amount);
            assertEquals(0, saved.get("Pasargad|only").amount);
            assertEquals(saved.keySet(), BalanceData.read(ctx).keySet());
            assertEquals(new java.util.HashSet<>(java.util.Arrays.asList(
                "Pasargad|newer", "Pasargad|only")), BalanceData.getExcluded(ctx));
        }
    }

    private SourceStore.Source retainPlainWepod(String body, long arrival, long date, long balance)
            throws Exception {
        LinkedHashMap<String, Bank> legacy = new LinkedHashMap<>();
        legacy.put("Wepod", new Bank("Wepod", balance, date, "+985000114", null));
        assertTrue(BalanceData.write(ctx, legacy));
        SourceStore.Source source = SourceStore.capture(ctx, "+985000114", body, arrival, 0);
        assertNotNull(source);
        assertTrue(SourceStore.observeBalance(ctx, source, 0, "Wepod", null, date, balance));
        return source;
    }

    @Test public void wepodSameMinuteLaterDeletedSourceWinsWithItsExclusion() throws Exception {
        String account = "123.456.78901234.5";
        long date = persian(1404, 6, 30, 9, 14);
        retainPlainWepod(dottedBalance(account, "06/30_09:14", 0), date + 2_000, date, 0);
        LinkedHashMap<String, Bank> saved = BalanceData.read(ctx);
        saved.put("Pasargad|" + account, new Bank("Pasargad", 800, date, "B.Pasargad", account));
        assertTrue(BalanceData.write(ctx, saved));
        BalanceData.setExcluded(ctx, java.util.Collections.singleton("Wepod"));
        SourceStore.Source old = SourceStore.capture(ctx, "B.Pasargad",
            dottedBalance(account, "06/30_09:14", 800), date + 1_000, 0);
        SourceStore.observeBalance(ctx, old, 0, "Pasargad", account, date, 800L);
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertEquals(1, saved.size());
        assertEquals(0, saved.get("Pasargad|" + account).amount);
        assertTrue(BalanceData.isExcluded(ctx, "Pasargad|" + account));
    }

    @Test public void wepodRetainedPlain_uniqueDeletedSourceKeepsNewerSameAccount() throws Exception {
        String account = "123.456.78901234.5";
        String body = dottedBalance(account, "06/30_09:14", 171_289L);
        // Use a previous year: reparsing against today's clock would invent a different event date.
        long arrival = persian(1404, 6, 30, 9, 15);
        long date = persian(1404, 6, 30, 9, 14);
        SourceStore.Source source = retainPlainWepod(body, arrival, date, 171_289L);
        assertTrue(SourceStore.observeBalance(ctx, source, 1, "Wepod", null, date, 171_289L));
        seed("+985000114", dottedBalance(account, "06/29_21:06", 51_289L),
            persian(1404, 6, 29, 21, 7));

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(1, saved.size());
        assertNull(saved.get("Wepod"));
        Bank retained = saved.get("Pasargad|" + account);
        assertNotNull(retained);
        assertEquals(171_289L, retained.amount);
        assertEquals(date, retained.date);
        assertEquals(account, retained.account);
        assertEquals("+985000114", retained.sender);
        assertEquals(date, BalanceData.read(ctx).get("Pasargad|" + account).date);

        assertEquals(2L, SourceStore.sourceCount(ctx));
        assertEquals(4L, SourceStore.balanceObservationCount(ctx));
        SourceStore.Source original = SourceStore.pageSources(ctx, -1, 8).rows.get(0);
        assertEquals(source.id, original.id);
        assertEquals(body, original.rawBody);
        assertEquals(arrival, original.arrivalTime);
        assertEquals(0, original.ruleVersion);
        java.util.List<SourceStore.BalanceObservation> observations =
            SourceStore.balanceObservationsForSource(ctx, source.id);
        assertEquals(3, observations.size());
        assertNull(observations.get(0).account);
        assertEquals(0, observations.get(0).parserRevision);
        assertEquals(date, observations.get(0).date);
        assertEquals(171_289L, observations.get(0).balance);
        assertNull(observations.get(1).account);
        assertEquals("Wepod", observations.get(1).bank);
        assertEquals("Pasargad", observations.get(2).bank);
        assertEquals(account, observations.get(2).account);
        assertEquals(date, observations.get(2).date);

        assertTrue(prefs().edit().remove(BalanceData.KEY_RULES_VERSION).commit());
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(1, BalanceData.read(ctx).size());
        assertEquals(171_289L, saved.get("Pasargad|" + account).amount);
        assertEquals(date, saved.get("Pasargad|" + account).date);
        assertEquals(2L, SourceStore.sourceCount(ctx));
        assertEquals(4L, SourceStore.balanceObservationCount(ctx));
    }

    @Test public void wepodRetainedPlain_deletedSourceAndDifferentInboxAccountKeepBoth() throws Exception {
        String retainedAccount = "123.456.78901234.5";
        String inboxAccount = "123.456.78901235.6";
        long date = persian(1405, 6, 30, 9, 14);
        retainPlainWepod(dottedBalance(retainedAccount, "06/30_09:14", 171_289L),
            persian(1405, 6, 30, 9, 15), date, 171_289L);
        seed("+985000114", dottedBalance(inboxAccount, "06/29_21:06", 51_289L),
            persian(1405, 6, 29, 21, 7));

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(2, BalanceData.scanSms(ctx, saved));
        assertEquals(2, saved.size());
        assertNull(saved.get("Wepod"));
        assertEquals(171_289L, saved.get("Pasargad|" + retainedAccount).amount);
        assertEquals(date, saved.get("Pasargad|" + retainedAccount).date);
        assertEquals(51_289L, saved.get("Pasargad|" + inboxAccount).amount);
        long total = 0;
        for (Bank bank : BalanceData.read(ctx).values()) total += bank.amount;
        assertEquals("the proven plain snapshot must not also be summed", 222_578L, total);

        assertTrue(prefs().edit().remove(BalanceData.KEY_RULES_VERSION).commit());
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(2, saved.size());
        assertEquals(171_289L, saved.get("Pasargad|" + retainedAccount).amount);
    }

    @Test public void wepodRetainedPlain_neverRegressesNewerCompositeSnapshot() throws Exception {
        String account = "123.456.78901234.5";
        long retainedDate = persian(1405, 6, 30, 9, 14);
        retainPlainWepod(dottedBalance(account, "06/30_09:14", 171_289L),
            persian(1405, 6, 30, 9, 15), retainedDate, 171_289L);
        LinkedHashMap<String, Bank> existing = BalanceData.read(ctx);
        long newerDate = persian(1405, 6, 31, 10, 0);
        existing.put("Wepod|" + account, new Bank("Wepod", 271_289L, newerDate, "Wepod", account));
        assertTrue(BalanceData.write(ctx, existing));
        markBeforePasargadUpgrade(newerDate);
        seed("+985000114", dottedBalance(account, "06/29_21:06", 51_289L),
            persian(1405, 6, 29, 21, 7));

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        assertEquals(1, saved.size());
        assertNull(saved.get("Wepod"));
        assertEquals(271_289L, saved.get("Pasargad|" + account).amount);
        assertEquals(newerDate, saved.get("Pasargad|" + account).date);
        assertEquals("Wepod", saved.get("Pasargad|" + account).sender);
        assertEquals(newerDate, BalanceData.read(ctx).get("Pasargad|" + account).date);
    }

    @Test public void wepodRetainedPlain_ambiguousSourcesKeepPlainSlotAlongsideInboxAccount() throws Exception {
        String account = "123.456.78901234.5";
        String other = "123.456.78901235.6";
        long date = persian(1405, 6, 30, 9, 14);
        long arrival = persian(1405, 6, 30, 9, 15);
        retainPlainWepod(dottedBalance(account, "06/30_09:14", 171_289L), arrival, date, 171_289L);
        SourceStore.Source competing = SourceStore.capture(ctx, "+985000114",
            dottedBalance(other, "06/30_09:14", 171_289L), arrival, 0);
        assertTrue(SourceStore.observeBalance(ctx, competing, 0, "Wepod", null, date, 171_289L));
        seed("+985000114", dottedBalance(account, "06/29_21:06", 51_289L),
            persian(1405, 6, 29, 21, 7));

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(2, saved.size());
        assertEquals(171_289L, saved.get("Wepod").amount);
        assertEquals(date, saved.get("Wepod").date);
        assertNull(saved.get("Wepod").account);
        assertNull(saved.get("Pasargad|" + other));
        assertEquals(51_289L, saved.get("Pasargad|" + account).amount);
        assertEquals("no guessed account observation for either competing source", 3L,
            SourceStore.balanceObservationCount(ctx));
    }

    @Test public void wepodRetainedPlain_sourceWithoutAccountKeepsUndatedSnapshot() throws Exception {
        SourceStore.Source source = retainPlainWepod("\u0645\u0627\u0646\u062F\u0647: 171289", 0, 0, 171_289L);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(1, saved.size());
        assertEquals(0, saved.get("Wepod").date);
        assertNull(saved.get("Wepod").account);
        assertEquals(1, SourceStore.balanceObservationsForSource(ctx, source.id).size());
        assertEquals(-1, storedRulesVersion());
    }

    @Test public void wepodRetainedPlain_sourceMustStillProveSavedBalance() throws Exception {
        long date = persian(1405, 6, 30, 9, 14);
        retainPlainWepod(dottedBalance("123.456.78901234.5", "06/30_09:14", 271_289L),
            persian(1405, 6, 30, 9, 15), date, 171_289L);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(1, saved.size());
        assertEquals(171_289L, saved.get("Wepod").amount);
        assertEquals(date, saved.get("Wepod").date);
        assertEquals(1L, SourceStore.balanceObservationCount(ctx));
    }

    @Test public void wepodRetainedPlain_observationMustMatchSavedDateExactly() throws Exception {
        long date = persian(1405, 6, 30, 9, 14);
        retainPlainWepod(dottedBalance("123.456.78901234.5", "06/30_09:14", 171_289L),
            persian(1405, 6, 30, 9, 15), date, 171_289L);
        LinkedHashMap<String, Bank> existing = BalanceData.read(ctx);
        existing.get("Wepod").date = date + 60_000;
        assertTrue(BalanceData.write(ctx, existing));

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(1, saved.size());
        assertEquals(171_289L, saved.get("Wepod").amount);
        assertEquals(date + 60_000, saved.get("Wepod").date);
        assertEquals(1L, SourceStore.balanceObservationCount(ctx));
    }

    @Test public void dottedAccountWhitespaceVariants_keepOneBalanceAcrossSenders() throws Exception {
        String account = "123.456.78901234.5";
        String plain = dottedBalance(account, "06/29_21:06", 51_289L);
        String spaced = dottedBalance("\n" + account + " \t\n\n", "06/30_09:14", 171_289L);
        long older = persian(1405, 6, 29, 21, 7);
        long newer = persian(1405, 6, 30, 9, 15);
        seed("+985000114", plain, older);
        seed("+985000114", spaced, newer);
        seed("B.Pasargad", plain, older);
        seed("B.Pasargad", spaced, newer);
        BalanceData.setExcluded(ctx, java.util.Collections.singleton("Pasargad|" + account));

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(1, saved.size());
        assertNull(saved.get("Wepod"));
        assertNull(saved.get("Pasargad"));
        Bank balance = saved.get("Pasargad|" + account);
        assertNotNull(balance);
        assertEquals(account, balance.account);
        assertEquals(171_289L, balance.amount);
        assertEquals(java.util.Collections.singleton("Pasargad|" + account), BalanceData.getExcluded(ctx));
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(1, BalanceData.read(ctx).size());
    }

    @Test public void saderatAccountLabel_singleAccountEntry() throws Exception {
        // Saderat movements state the account right after the "حساب:" label, so their balances land
        // in a per-account entry instead of a bank-wide slot.
        seed("BankSaderat", " \u0627\u0646\u062A\u0642\u0627\u0644: 500,000-\n \u062D\u0633\u0627\u0628:48203\n"
            + " \u0645\u0627\u0646\u062F\u0647:422,050\n 0629 - 21:00 ", T + 1000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));

        LinkedHashMap<String, Bank> after = BalanceData.read(ctx);
        assertEquals(1, after.size());
        Bank acct = after.get("Saderat|48203");
        assertNotNull(acct);
        assertEquals(422_050L, acct.amount);
        assertEquals("48203", acct.account);
    }

    @Test public void freshInstallPersianDigitMessage_parsesValue() throws Exception {
        seed("5000973189",
                "\u0645\u0648\u062C\u0648\u062F\u06CC \u062D\u0633\u0627\u0628 \u0634\u0645\u0627: \u06F1\u066C\u06F2\u06F5\u06F0\u066C\u06F0\u06F0\u06F0 \u0631\u06CC\u0627\u0644",
                T + 1000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(1250000L, amount(find(saved, "Tejarat")));
    }

    @Test public void freshInstall_zeroBalance_isStoredNotSkipped() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 0", T + 1000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(0L, amount(find(saved, "Tejarat")));
        assertEquals(T + 1000, date(find(saved, "Tejarat")));
    }

    @Test public void freshInstall_emptyInbox_returnsZeroRecordsVersionButNoWatermark() throws Exception {
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(0, matched);
        assertEquals(0, saved.size());
        assertEquals(0, watermark());
        assertEquals(BankRules.VERSION, storedRulesVersion());
    }

    @Test public void freshInstall_otpAndPromoNeverTreatedAsBalance() throws Exception {
        seed("5000973189", "\u06A9\u062F \u062A\u0627\u06CC\u06CC\u062F \u0634\u0645\u0627: 55221", T + 2000);
        seed("5000973189", "\u062A\u062E\u0641\u06CC\u0641 \u0648\u06CC\u0698\u0647", T + 1900);
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 666,000", T + 1600);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(666000L, amount(find(saved, "Tejarat")));
        assertEquals(T + 1600, date(find(saved, "Tejarat")));
        assertEquals(T + 2000, watermark());
    }

    @Test public void freshInstall_bluCampaignNeverTreatedAsATwoRialBalance() throws Exception {
        seed(BluMessages.SENDER, BLU_LEGACY_CAMPAIGN, T);

        assertEquals(0, BalanceData.scanSms(ctx, new LinkedHashMap<>()));
        assertTrue(BalanceData.read(ctx).isEmpty());
        assertEquals(0L, SourceStore.balanceObservationCount(ctx));
    }

    @Test public void freshInstall_sameBankManyMessages_keepsNewestOnly_matchCountsBankOnce() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 600,000", T + 5000);
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 4000);
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 800,000", T + 4500);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(600000L, amount(find(saved, "Tejarat")));
        assertEquals(T + 5000, date(find(saved, "Tejarat")));
    }

    @Test public void freshInstall_nonBankNoiseSendersWithBalanceBodies_skippedButWatermarkAdvances() throws Exception {
        seed("1234567890", "\u0645\u0648\u062C\u0648\u062F\u06CC \u062D\u0633\u0627\u0628 \u0634\u0645\u0627: 9,000,000 \u0631\u06CC\u0627\u0644", T + 1500);
        seed("YouTube", "Your available balance is 7,000", T + 1600);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(0, matched);
        assertEquals(0, saved.size());
        assertEquals(T + 1600, watermark());
    }

    // ============================================================
    // Incremental scans
    // ============================================================

    @Test public void incremental_onlyReadsRowsAboveWatermark() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);

        seed("500095", "available balance 5,000,000", T + 2000);
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 777,000", T + 500);

        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(1_000_000L, amount(find(saved, "Tejarat")));
        assertEquals(T + 1000, date(find(saved, "Tejarat")));
        assertEquals(5_000_000L, amount(find(saved, "Saman")));
        assertEquals(T + 2000, watermark());
    }

    @Test public void incremental_nothingNew_returnsZeroAndAdvancesNothing() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);

        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(0, matched);
        assertEquals(T + 1000, watermark());
        assertEquals(1_000_000L, amount(find(saved, "Tejarat")));
    }

    @Test public void incremental_twoBanksArrivedWhileAppClosed_oneRefreshFindsBoth() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);

        seed("b.pasargad", "available balance 3,000,000", T + 3000);
        seed("500095", "available balance 9,000,000", T + 3500);

        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(2, matched);
        assertEquals(3, saved.size());
        assertNotNull(find(saved, "Pasargad"));
        assertEquals(3_000_000L, amount(find(saved, "Pasargad")));
        assertEquals(9_000_000L, amount(find(saved, "Saman")));
        assertEquals(T + 3500, watermark());
    }

    @Test public void incremental_sameDateAsWatermark_readsTheHigherSmsId() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);

        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 2,000,000", T + 1000);

        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(2_000_000L, amount(find(saved, "Tejarat")));
        assertEquals(T + 1000, watermark());
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 37)
    @Test public void recovery_keepsNewerBalanceAtSameTimestamp() throws Exception {
        long arrival = System.currentTimeMillis() - 60_000L;
        seed("5000973189", "موجودی: 1,000,000", arrival);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
        seed("Mellat", "رمز:12345", arrival - 30_000L);
        seed("5000973189", "موجودی: 2,000,000", arrival);
        for (int i = 0; i < 2; i++) {
            assertTrue(BalanceData.scanSmsOutcome(ctx, saved, null).succeeded());
            assertEquals(2_000_000L, amount(find(saved, "Tejarat")));
            assertEquals(arrival, watermark());
        }
    }

    @Test public void incremental_noMatchWindow_keepsOldValueButAdvancesWatermark() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);

        seed("5000973189", "\u062A\u062E\u0641\u06CC\u0641 \u0648\u06CC\u0698\u0647", T + 2000);
        seed("5000973189", "\u0645\u06CC\u0644\u0627\u062F \u0645\u0628\u0627\u0631\u06A9", T + 3000);

        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(0, matched);
        assertEquals(1_000_000L, amount(find(saved, "Tejarat")));
        assertEquals(T + 1000, date(find(saved, "Tejarat")));
        assertEquals(T + 3000, watermark());

        int again = BalanceData.scanSms(ctx, saved);
        assertEquals(0, again);
        assertEquals(T + 3000, watermark());
    }

    // ============================================================
    // Reach-back and forced rescans
    // ============================================================

    @Test public void reachBack_newerSmsAboveWatermark_adoptedForSameBank() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 800,000", T + 4000);
        seed("5000973189", "\u062A\u062E\u0641\u06CC\u0641 \u0648\u06CC\u0698\u0647", T + 5000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);

        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 900,000", T + 7000);

        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(900000L, amount(find(saved, "Tejarat")));
        assertEquals(T + 7000, date(find(saved, "Tejarat")));
        assertEquals(T + 7000, watermark());
    }

    @Test public void reachBack_freshInstall_findsOldestBalancePastNewerPromo() throws Exception {
        seed("5000973189", "promo \u06F5\u06F0\u06F0", T + 5000);
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 400,000", T + 100);
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 100,000", T);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(400000L, amount(find(saved, "Tejarat")));
        assertEquals(T + 100, date(find(saved, "Tejarat")));
        assertEquals(T + 5000, watermark());
    }

    // ============================================================
    // Rules-version forced rescan
    // ============================================================

    @Test public void rulesVersionChange_forcesFullRescan_discoveringOlderBankBelowWatermark() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 5000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);

        prefs().edit().putInt(BalanceData.KEY_RULES_VERSION, 0).commit();

        seed("500095", "available balance 6,000,000", T + 400);

        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(6_000_000L, amount(find(saved, "Saman")));
        assertEquals(T + 400, date(find(saved, "Saman")));
        assertEquals(BankRules.VERSION, storedRulesVersion());
        assertEquals(T + 5000, watermark());
    }

    // ============================================================
    // Hard reset and forced rescans
    // ============================================================

    @Test public void resetDeletesSavedBalancesWatermarkAndRulesVersion() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);
        assertEquals(1, saved.size());

        BalanceData.reset(ctx, false);

        assertEquals(0, BalanceData.read(ctx).size());
        assertEquals(0, watermark());
        assertEquals(-1, storedRulesVersion());
    }

    @Test public void resetThenRescan_rebuildsOnlyFromCurrentlyAvailableMessages() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);
        assertEquals(1, saved.size());

        clearInbox();
        seed("b.pasargad", "available balance 5,000,000", T + 500);

        BalanceData.reset(ctx, false);
        saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(1, saved.size());
        assertEquals(5_000_000L, amount(find(saved, "Pasargad")));
        assertNull(find(saved, "Tejarat"));
        assertEquals(T + 500, watermark());
        assertEquals(1, BalanceData.read(ctx).size());
    }

    @Test public void resetPreservesDisplayPreferencesAndNotesUnlessNotesAreRequested() {
        Transaction noteTarget = new Transaction("Saman", T, 200_000L);
        BalanceData.setNote(ctx, noteTarget, "keep this note");
        prefs().edit()
            .putBoolean(BalanceData.KEY_HIDDEN, true)
            .putBoolean(BalanceData.KEY_WIDGET_HIDDEN, true)
            .putBoolean(BalanceData.KEY_AUTO_HIDE, true)
            .putInt(BalanceData.KEY_SORT, BalanceData.SORT_DATE_OLDEST)
            .putInt(BalanceData.KEY_STALE_DAYS, 31)
            .commit();

        BalanceData.reset(ctx, false);

        assertTrue(BalanceData.isHidden(ctx));
        assertTrue(BalanceData.isWidgetHidden(ctx));
        assertTrue(BalanceData.isAutoHide(ctx));
        assertEquals(BalanceData.SORT_DATE_OLDEST, BalanceData.getSort(ctx));
        assertEquals(31, BalanceData.getStaleDays(ctx));
        assertEquals("keep this note", BalanceData.getNote(ctx, noteTarget));

        BalanceData.reset(ctx, true);
        assertNull(BalanceData.getNote(ctx, noteTarget));
    }

    @Test public void resetCannotDowngradeAnAlreadyRequestedNoteDeletion() {
        Transaction noteTarget = new Transaction("Saman", T, 200_000L);
        BalanceData.setNote(ctx, noteTarget, "must be deleted");
        assertTrue(prefs().edit()
            .putBoolean(BalanceData.KEY_RESET_IN_PROGRESS, true)
            .putBoolean(BalanceData.KEY_RESET_ALSO_NOTES, true)
            .commit());

        BalanceData.reset(ctx, false);

        assertNull(BalanceData.getNote(ctx, noteTarget));
    }

    @Test public void interruptedReset_balanceScanFirstRebuildsBothStoresWithoutOldData() throws Exception {
        seed("500095", "برداشت: 100 موجودی: 900", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(1, BalanceData.scanHistory(ctx));
        Transaction old = BalanceData.readTransactions(ctx).get(0);
        BalanceData.setNote(ctx, old, "keep on reset");
        clearInbox();
        seed("b.pasargad", "برداشت: 200 موجودی: 800", T + 500);
        assertTrue(prefs().edit().putBoolean(BalanceData.KEY_RESET_IN_PROGRESS, true)
            .putBoolean(BalanceData.KEY_RESET_ALSO_NOTES, false).commit());

        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(1, saved.size());
        assertNull(saved.get("Saman"));
        assertEquals(800L, saved.get("Pasargad").amount);
        assertEquals(T + 500, watermark());
        assertEquals(0, BalanceData.readTransactions(ctx).size());
        assertEquals(0, prefs().getLong(BalanceData.KEY_HISTORY_THROUGH, 0));
        assertEquals("keep on reset", BalanceData.getNote(ctx, old));
        assertTrue(!prefs().contains(BalanceData.KEY_RESET_IN_PROGRESS));
        assertEquals(1, BalanceData.scanHistory(ctx));
        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertEquals("Pasargad", BalanceData.readTransactions(ctx).get(0).bank);
    }

    @Test public void failedResetKeepsMarkerAndNextScanRetriesCleanup() throws Exception {
        java.io.File blocker = new java.io.File(ctx.getFilesDir(),
            "transactions_page_v2_reset_test");
        java.io.File child = new java.io.File(blocker, "occupied");
        assertTrue(blocker.mkdir());
        assertTrue(child.createNewFile());
        try {
            try {
                BalanceData.reset(ctx, true);
                fail("a non-empty legacy-page directory must fail reset cleanup");
            } catch (IllegalStateException expected) {
                assertTrue(prefs().getBoolean(BalanceData.KEY_RESET_IN_PROGRESS, false));
                assertTrue(prefs().getBoolean(BalanceData.KEY_RESET_ALSO_NOTES, false));
            }
            assertEquals(0, BalanceData.scanSms(ctx, new LinkedHashMap<>()));
            assertTrue("failed cleanup must leave recovery armed",
                prefs().getBoolean(BalanceData.KEY_RESET_IN_PROGRESS, false));
        } finally {
            assertTrue(child.delete());
            assertTrue(blocker.delete());
        }
        assertEquals(0, BalanceData.scanSms(ctx, new LinkedHashMap<>()));
        assertTrue(!prefs().contains(BalanceData.KEY_RESET_IN_PROGRESS));
        assertEquals(BankRules.VERSION, storedRulesVersion());
    }

    @Test public void malformedBalanceJsonThrowsInsteadOfReturningPartialMap() {
        try {
            BalanceData.deserialize("{\"valid\":{\"amount\":1,\"date\":2,\"sender\":\"500095\"},"
                + "\"broken\":{\"amount\":3,\"sender\":\"500095\"}}");
            fail("malformed balance entries must fail the whole parse");
        } catch (IllegalArgumentException expected) {
            // The valid entry must not escape in a partially parsed map.
        }
    }

    @Test public void malformedLegacyBalancesAreNotMigratedAsPartialData() {
        String malformed = "{\"Saman\":{\"amount\":1,\"date\":2,\"sender\":\"500095\"},"
            + "\"broken\":{\"amount\":3,\"sender\":\"500095\"}}";
        SharedPreferences data = DataGeneration.dataPrefs(ctx);
        assertTrue(data.edit().putString(BalanceData.KEY_BALANCES, malformed).commit());
        try {
            BalanceData.read(ctx);
            fail("a corrupt store must not return or persist partial balances");
        } catch (IllegalStateException expected) {
            assertEquals(malformed, data.getString(BalanceData.KEY_BALANCES, null));
        }
    }

    @Test public void sourceCaptureFailureDoesNotAbortBalanceScan() throws Exception {
        String sender = "5000973189";
        String body = "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000";
        long arrival = T + 1000;
        seed(sender, body, arrival);
        assertNotNull(SourceStore.capture(ctx, sender, body, arrival, BankRules.VERSION));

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

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(1_000_000L, amount(find(saved, "Tejarat")));
        assertEquals(1_000_000L, BalanceData.read(ctx).get("Tejarat").amount);
        assertEquals("source failure must leave the watermark retryable", 0, watermark());
        assertEquals(-1, storedRulesVersion());
        assertEquals(0, BalanceData.scanSms(ctx, saved));

        // Once the failed evidence store is repaired, the unchanged watermark makes the source
        // eligible again and the retry records the observation exactly once.
        SourceStore.clear(ctx);
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(1L, SourceStore.sourceCount(ctx));
        assertEquals(1L, SourceStore.balanceObservationCount(ctx));
    }

    @Test public void persistentSourceFailure_advancesWatermarkAfterRetryBudget() throws Exception {
        String sender = "5000973189";
        String body = "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000";
        long arrival = T + 1000;
        seed(sender, body, arrival);
        assertNotNull(SourceStore.capture(ctx, sender, body, arrival, BankRules.VERSION));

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

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        // The first retries hold the watermark so the evidence batch stays eligible.
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(0, watermark());
        // Past the budget the core watermark advances anyway: a permanently broken evidence
        // store must not make every refresh redo a full-cost scan forever.
        assertEquals(0, BalanceData.scanSms(ctx, saved));
        assertEquals(arrival, watermark());
        assertEquals(BankRules.VERSION, storedRulesVersion());
        assertEquals(1_000_000L, BalanceData.read(ctx).get("Tejarat").amount);
    }

    @Test public void resetWithEmptyInbox_leavesStoreEmptyAndFullScanArmed() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        BalanceData.scanSms(ctx, saved);
        assertEquals(1, saved.size());

        clearInbox();
        BalanceData.reset(ctx, false);
        saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(0, matched);
        assertEquals(0, saved.size());
        assertEquals(0, BalanceData.read(ctx).size());
        assertEquals(0, watermark());

        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 2,000,000", T + 400);
        int again = BalanceData.scanSms(ctx, saved);
        assertEquals(1, again);
        assertEquals(2_000_000L, amount(find(saved, "Tejarat")));
    }

    /** A rules bump that meets an empty inbox must not confirm the version: the stored balances
     *  could not be re-derived, so the rebuild has to be retried on the next open. */
    @Test public void rulesVersionReset_withEmptyInbox_keepsStaleBalancesButDoesNotConfirmTheVersion() throws Exception {
        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 1,000,000", T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(1_000_000L, amount(find(saved, "Tejarat")));
        assertEquals(BankRules.VERSION, storedRulesVersion());

        prefs().edit().putInt(BalanceData.KEY_RULES_VERSION, BankRules.VERSION - 1).commit();
        clearInbox();
        saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(0, matched);
        assertEquals("Stale balances survive an empty full scan", 1_000_000L,
            amount(find(saved, "Tejarat")));
        assertEquals("The version stays stale so the next open retries the rebuild",
            BankRules.VERSION - 1, storedRulesVersion());

        seed("5000973189", "\u0645\u0648\u062C\u0648\u062F\u06CC: 2,000,000", T + 2000);
        saved = new LinkedHashMap<>();
        int again = BalanceData.scanSms(ctx, saved);

        assertEquals(1, again);
        assertEquals(2_000_000L, amount(find(saved, "Tejarat")));
        assertEquals("A real rebuild confirms the rules version", BankRules.VERSION,
            storedRulesVersion());
    }

    @Test public void reReadWithoutSupportedBalanceRowsPreservesSharedRecentWindow() throws Exception {
        long arrival = T + 1000;
        seed("+9815560001", MELLAT_TRANSFER, arrival);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        SharedPreferences data = DataGeneration.dataPrefs(ctx);
        String window = data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null);
        assertNotNull(window);

        clearInbox();
        // This sender is known, but a message outside the Hami product is only source evidence.
        seed("MofidCard", "available balance 5,000,000", arrival + 1000);
        BalanceData.ScanOutcome outcome = BalanceData.reReadBankMessages(ctx, saved, null);

        assertTrue(outcome.succeeded());
        assertTrue(outcome.historyPass);
        assertEquals(0, outcome.changed);
        assertEquals(2L, SourceStore.sourceCount(ctx));
        assertEquals(window, data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null));
        assertEquals(77_222_945L, saved.get("Mellat").amount);
        assertEquals(arrival, watermark());
        assertEquals(-1, storedRulesVersion());
    }

    // ============================================================
    // Reverse-arrival movements (fee + transfer)
    // ============================================================

    @Test public void reversal_mellatTransferArrivesBeforeFee_keepsTransferBalance() throws Exception {
        // The transfer (77,222,945) is the true-newest event but arrived first; the newest-arrived
        // fee (177,222,945) must not override it.
        seed("+9815560001", MELLAT_TRANSFER, T + 1000);
        seed("+9815560001", MELLAT_FEE, T + 2000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(77222945L, amount(find(saved, "Mellat")));
        assertEquals(T + 1000, date(find(saved, "Mellat")));
    }

    @Test public void reversal_resalatFeeArrivesBeforeTransfer_keepsFeeBalance() throws Exception {
        // The fee (2,279,505,033) is the true-newest event but arrived first; the newest-arrived
        // transfer (2,279,545,033) must not override it.
        seed("2000474701", RESALAT_FEE, T + 1000);
        seed("2000474701", RESALAT_TRANSFER, T + 2000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        int matched = BalanceData.scanSms(ctx, saved);

        assertEquals(1, matched);
        assertEquals(2279505033L, amount(find(saved, "Resalat")));
        assertEquals(T + 1000, date(find(saved, "Resalat")));
    }

    @Test public void reversal_splitAcrossScans_feeArrivingLater_neverOverwritesTransferBalance() throws Exception {
        seed("+9815560001", MELLAT_TRANSFER, T + 1000);
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(77222945L, amount(find(saved, "Mellat")));

        // The fee belongs BEFORE the transfer: even though it arrives in a later scan, the account
        // balance stays at the transfer's value.
        seed("+9815560001", MELLAT_FEE, T + 2000);
        int second = BalanceData.scanSms(ctx, saved);

        assertEquals(0, second);
        assertEquals(77222945L, amount(find(saved, "Mellat")));
        assertEquals(T + 1000, date(find(saved, "Mellat")));
    }

    @Test public void reversal_accountBearingTransferArrivesBeforeFee_keepsTransferBalance() throws Exception {
        // Tejarat movements state their account, so every stored chain fingerprint is account-qualified.
        // The transfer is the true-newest event but arrived first; the newest-arrived fee must not
        // override it. This guards the account-qualified chain matching: the scan-side movement check
        // must fold the account into the signature exactly like the window merger did, or the chain is
        // never trusted and the arrival order (fee) wins.
        String transfer = "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A*\n"
            + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
            + "\u0628\u0631\u062F\u0627\u0634\u062A: 100,000,000 \u0631\u06CC\u0627\u0644 \n"
            + "\u0645\u0627\u0646\u062F\u0647: 77,222,945 \u0631\u06CC\u0627\u0644 \n"
            + "1405/06/07\n20:16";
        String fee = "*\u0628\u0627\u0646\u06A9 \u062A\u062C\u0627\u0631\u062A*\n"
            + "\u062D\u0633\u0627\u0628: 01351234567890 \n"
            + "\u0628\u0631\u062F\u0627\u0634\u062A: 10,000 \u0631\u06CC\u0627\u0644 \n"
            + "\u0645\u0627\u0646\u062F\u0647: 177,222,945 \u0631\u06CC\u0627\u0644 \n"
            + "1405/06/07\n20:17";
        seed("TejaratBank", transfer, T + 1000);
        seed("TejaratBank", fee, T + 2000);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));

        LinkedHashMap<String, Bank> after = BalanceData.read(ctx);
        assertEquals(1, after.size());
        Bank acct = after.get("Tejarat|01351234567890");
        assertNotNull(acct);
        assertEquals(77_222_945L, acct.amount);
        assertEquals(T + 1000, acct.date);
    }

    @Test public void futureDatedMessage_neverFreezesIncrementalScanning() throws Exception {
        // A forged or clock-skewed message dated far in the future must not push the scan watermark
        // past every genuine message: the watermark is clamped to real time, so messages arriving
        // afterwards are still read on the next refresh.
        long future = System.currentTimeMillis() + 86_400_000L;
        seed("500095", "available balance 5,000,000", future);

        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        assertEquals(1, BalanceData.scanSms(ctx, saved));
        assertEquals(5_000_000L, amount(find(saved, "Saman")));
        assertTrue("watermark must not leap into the future", watermark() <= System.currentTimeMillis());

        long after = System.currentTimeMillis() + 60_000L;
        seed("5000973189",
            "\u0645\u0648\u062C\u0648\u062F\u06CC \u062D\u0633\u0627\u0628 \u0634\u0645\u0627: 2,222,222 \u0631\u06CC\u0627\u0644",
            after);

        // The future-dated row may be re-read on later scans (each re-clamp dates it to that scan's
        // "now"), but the genuine message that arrived in between must be scanned too. Without the
        // watermark clamp it never would be, because the watermark would sit a whole day ahead.
        assertTrue("a genuine message arriving later must still be scanned",
            BalanceData.scanSms(ctx, saved) >= 1);
        assertEquals(2_222_222L, amount(find(saved, "Tejarat")));
    }

    // ============================================================
    // Permission handling
    // ============================================================

    @Test public void zz_scanWithoutSmsPermission_returnsZeroWithoutSideEffects() throws Exception {
        LinkedHashMap<String, Bank> persisted = new LinkedHashMap<>();
        persisted.put("Saman", new Bank("Saman", 900L, T, "500095"));
        assertTrue(BalanceData.write(ctx, persisted));
        assertTrue(prefs().edit().putLong(BalanceData.KEY_SCANNED_THROUGH, T + 1000)
            .putLong(BalanceData.KEY_SCANNED_RAW_THROUGH, T + 1000)
            .putLong(BalanceData.KEY_SCANNED_ID, 37L)
            .putInt(BalanceData.KEY_RULES_VERSION, BankRules.VERSION).commit());
        java.util.Map<String, ?> prefsBefore = new LinkedHashMap<>(prefs().getAll());
        String payloadBefore = DataGeneration.dataPrefs(ctx)
            .getString(BalanceData.KEY_BALANCES, null);
        assertNotNull(payloadBefore);
        Context denied = new android.content.ContextWrapper(ctx) {
            @Override public int checkSelfPermission(String permission) {
                return PackageManager.PERMISSION_DENIED;
            }
            @Override public android.content.ContentResolver getContentResolver() {
                throw new AssertionError("a denied scan must not access the SMS provider");
            }
        };
        Bank sentinel = new Bank("Mellat", 42L, T - 1000, "Mellat");
        LinkedHashMap<String, Bank> saved = new LinkedHashMap<>();
        saved.put("Mellat", sentinel);

        int matched = BalanceData.scanSms(denied, saved);

        assertEquals(0, matched);
        assertEquals(1, saved.size());
        assertTrue("the caller's map must remain untouched", saved.get("Mellat") == sentinel);
        assertEquals(42L, sentinel.amount);
        assertEquals(T - 1000, sentinel.date);
        assertEquals("Mellat", sentinel.sender);
        assertEquals(prefsBefore, prefs().getAll());
        assertEquals(payloadBefore, DataGeneration.dataPrefs(ctx)
            .getString(BalanceData.KEY_BALANCES, null));
        assertEquals(900L, BalanceData.read(ctx).get("Saman").amount);
    }
}
