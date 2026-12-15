package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.provider.Telephony;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.model.MultipleFailureException;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * The complete Sepah profit-deposit SMS shape: sender, account, movement, date and reason.
 * Pure parser assertions use a fixed arrival time; one test also sends the same fixture through
 * the real SMS provider and history scan.
 */
@RunWith(AndroidJUnit4.class)
public class SepahBankTest {

    private static final String SENDER = SepahMessages.SENDER;
    private static final String BANK = "Sepah";
    private static final String ACCOUNT = SepahMessages.ACCOUNT;
    private static final String ONLINE_PURCHASE = "بانک سپه\nخريد اينترنتي: 5,620,000\n"
        + "حساب :\u202A" + ACCOUNT + "\u202C\nمانده:0\n9/12-13:07\n";
    private static final String REASON = SepahMessages.PROFIT;
    private static final long MOVEMENT = 87_450L;
    private static final long BALANCE = 9_876_543L;

    /** The sample's stated date is 1405/06/11 at 20:16. The year-less sample (7/15) reads off
     *  the same arrival, which sits a few days after it. */
    private static final long ARRIVAL = at(2026, 10, 10, 12, 0);

    /** Fixed provider row time; it is deliberately not the device clock at test execution. */
    private static final long PROVIDER_ARRIVAL = 1_000_000_000L;

    /** The sender the provider test seeds with. Spaceless on purpose: the seed command below is
     *  executed without a quoting shell, so a sender with a space would arrive truncated (the
     *  spaced sender is covered by the resolution assertions above instead). */
    private static final String PROVIDER_SENDER = "SEPAHBANK";

    private Context context;
    private boolean providerTouched;
    private boolean shellIdentityAdopted;

    @Test public void senderAccountReasonAndDeposit_areReadFromTheCompleteFixture() {
        assertEquals(BANK, BankRules.resolve(SENDER));
        assertEquals(BANK, BankRules.resolve(PROVIDER_SENDER));
        assertEquals(ACCOUNT, BankRules.extractAccount(BANK, SepahMessages.PROFIT_A));
        assertEquals(MOVEMENT, (long) BalanceData.extractTransaction(SepahMessages.PROFIT_A));
        assertEquals(BALANCE, BalanceData.extract(SepahMessages.PROFIT_A));
        assertEquals(REASON, BankRules.extractReason(BANK, SepahMessages.PROFIT_A));

        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        android.content.res.Configuration english =
            new android.content.res.Configuration(target.getResources().getConfiguration());
        english.setLocale(java.util.Locale.ENGLISH);
        assertEquals("Profit deposit", BankRules.reasonCaption(
            target.createConfigurationContext(english), REASON));

        long event = MessageDate.eventTime(SepahMessages.PROFIT_A, ARRIVAL, BankRules.calendar(BANK));
        assertEquals(persian(1405, 6, 11, 20, 16), event);

        Transaction transaction = BalanceData.parseMovement(BANK, SENDER, SepahMessages.PROFIT_A,
            event, false, 0);
        assertNotNull(transaction);
        assertEquals(BANK, transaction.bank);
        assertEquals(ACCOUNT, transaction.account);
        assertEquals(MOVEMENT, transaction.amount);
        assertEquals(Long.valueOf(BALANCE), transaction.balance);
        assertEquals(event, transaction.date);
    }

    @Test public void laterProfit_chainsOffTheEarlierBalance() {
        assertEquals(92_310L, (long) BalanceData.extractTransaction(SepahMessages.PROFIT_B));
        assertEquals(9_968_853L, BalanceData.extract(SepahMessages.PROFIT_B));
        assertEquals(ACCOUNT, BankRules.extractAccount(BANK, SepahMessages.PROFIT_B));
        assertEquals(REASON, BankRules.extractReason(BANK, SepahMessages.PROFIT_B));
        assertEquals(persian(1405, 7, 12, 2, 33),
            MessageDate.eventTime(SepahMessages.PROFIT_B, ARRIVAL, BankRules.calendar(BANK)));
    }

    @Test public void alternateSpellingsAndDigits_readTheSameAccountAndReason() {
        String persianYeh = SepahMessages.PROFIT_A.replace("واريز", "واریز");
        assertEquals(ACCOUNT, BankRules.extractAccount(BANK, persianYeh));
        assertEquals(REASON, BankRules.extractReason(BANK, persianYeh));
        assertEquals(MOVEMENT, (long) BalanceData.extractTransaction(persianYeh));

        String persianDigits = "بانک سپه\n"
            + "واریز سود به: \u06F0\u06F1\u06F0\u06F0\u06F0\u06F0\u06F0\u06F0\u06F0\u06F0\u06F0\u06F0\u06F0\u06F1\n"
            + "مبلغ: \u06F8\u06F7,\u06F4\u06F5\u06F0ريال\n"
            + "زمان: \u06F1\u06F4\u06F0\u06F5/\u06F6/\u06F1\u06F1-\u06F2\u06F0:\u06F1\u06F6\n"
            + "مانده: \u06F9,\u06F8\u06F7\u06F6,\u06F5\u06F4\u06F3ريال";
        assertEquals(ACCOUNT, BankRules.extractAccount(BANK, persianDigits));
        assertEquals(REASON, BankRules.extractReason(BANK, persianDigits));
        assertEquals(MOVEMENT, (long) BalanceData.extractTransaction(persianDigits));
        assertEquals(BALANCE, BalanceData.extract(persianDigits));
        assertEquals(persian(1405, 6, 11, 20, 16),
            MessageDate.eventTime(persianDigits, ARRIVAL, BankRules.calendar(BANK)));

        String crlf = SepahMessages.PROFIT_A.replace("\n", "\r\n");
        assertEquals(ACCOUNT, BankRules.extractAccount(BANK, crlf));
        assertEquals(REASON, BankRules.extractReason(BANK, crlf));
    }

    @Test public void accountLine_rejectsShortLongAndForeignLines() {
        assertNull(BankRules.extractAccount(BANK,
            SepahMessages.PROFIT_A.replace(ACCOUNT, "12345")));
        assertNull(BankRules.extractAccount(BANK,
            SepahMessages.PROFIT_A.replace(ACCOUNT, "123456789012345678901234567890")));
        // A destination mention without the profit event is not the credited account.
        assertNull(BankRules.extractAccount(BANK,
            "انتقال به حساب: 12345678\nمبلغ: 87,450ريال\nمانده: 9,876,543ريال"));
        assertNull(BankRules.extractAccount(BANK, "مانده: 9,876,543ريال"));
    }

    @Test public void reason_notStatedWithoutTheProfitLine() {
        assertNull(BankRules.extractReason(BANK, "مانده: 9,876,543ريال"));
        // Mentioned inside a longer sentence, the event is not the line the bank credits on.
        assertNull(BankRules.extractReason(BANK,
            "متن واریز سود به: 12345678\nمانده: 9,876,543ريال"));
        assertNull(BankRules.extractReason(BANK, BluMessages.TOPUP));
    }

    @Test public void plainDeposit_isReadWithItsOwnAccountAndNoReason() {
        assertEquals(SepahMessages.ACCOUNT_B,
            BankRules.extractAccount(BANK, SepahMessages.DEPOSIT));
        assertEquals(250_000L, (long) BalanceData.extractTransaction(SepahMessages.DEPOSIT));
        assertEquals(3_125_000L, BalanceData.extract(SepahMessages.DEPOSIT));
        assertNull(BankRules.extractReason(BANK, SepahMessages.DEPOSIT));
        assertEquals(persian(1405, 7, 15, 10, 48),
            MessageDate.eventTime(SepahMessages.DEPOSIT, ARRIVAL, BankRules.calendar(BANK)));

        Transaction transaction = BalanceData.parseMovement(BANK, SENDER, SepahMessages.DEPOSIT,
            persian(1405, 7, 15, 10, 48), false, 0);
        assertNotNull(transaction);
        assertEquals(BANK, transaction.bank);
        assertEquals(SepahMessages.ACCOUNT_B, transaction.account);
        assertEquals(250_000L, transaction.amount);
        assertEquals(Long.valueOf(3_125_000L), transaction.balance);
    }

    @Test public void onlinePurchase_usesPrintedDebitRatherThanPriorBalanceDifference() {
        String sender = "986715000";
        String body = ONLINE_PURCHASE;
        long event = persian(1405, 9, 12, 13, 7);
        assertEquals(BANK, BankRules.resolve(sender));
        assertEquals(event, MessageDate.eventTime(body, event + 60_000L, BankRules.calendar(BANK)));

        Transaction first = BalanceData.parseMovement(BANK, sender, body, event, false, 0);
        assertNotNull(first);
        assertEquals(ACCOUNT, first.account);
        assertEquals(-5_620_000L, first.amount);
        assertEquals(Long.valueOf(0L), first.balance);

        Transaction next = BalanceData.parseMovement(BANK, sender, body, event, true, 4_000_000L);
        assertNotNull(next);
        assertEquals(first.amount, next.amount);
        assertEquals(Long.valueOf(first.amount),
            BalanceData.extractTransaction(body.replace("\n", "\r\n")));
        assertEquals(Long.valueOf(first.amount),
            BalanceData.extractTransaction(body.replace('\n', '\r')));
        assertNull(BalanceData.extractTransaction(body.replace("مانده:0\n", "")));
        assertNull(BalanceData.extractTransaction(body + "رمز پویا: 123456\n"));
        assertNull(BalanceData.extractTransaction(body.replace("بانک سپه", "بانک دیگر")));
        assertNull(BalanceData.extractTransaction(body.replace("5,620,000", "5,620,00")));
    }

    @Test public void upgradeReplacesAnInferredDebitWithThePrintedAmountAndKeepsItsNote()
            throws Exception {
        prepareProvider();
        String sender = "986715000";
        long event = persian(1405, 9, 12, 13, 7);
        long arrival = event + 60_000L;
        seed(sender, ONLINE_PURCHASE, arrival);
        Transaction old = new Transaction(BANK, ACCOUNT, event, -4_000_000L, 0L,
            "legacy-inferred-sepah-purchase", BalanceData.contentHash(sender, ONLINE_PURCHASE));
        assertTrue(BalanceData.writeTransactions(context, java.util.Collections.singletonList(old)));
        BalanceData.setNote(context, old, "keep purchase note");
        SourceStore.Source source = SourceStore.capture(context, sender, ONLINE_PURCHASE, arrival, 0);
        assertTrue(SourceStore.observeTransaction(context, source, 0, old));

        assertTrue(BalanceData.scanHistoryOutcome(context, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(context);
        assertEquals(1, saved.size());
        assertEquals(-5_620_000L, saved.get(0).amount);
        assertEquals("keep purchase note", BalanceData.getNote(context, saved.get(0)));
    }

    @Test public void internalTransfer_keepsEachSideOnItsOwnAccount() {
        String sender = "986715000";
        String otherAccount = "020000000002";
        String debit = "بانک سپه\nبرداشت:250,000\nحساب :\u202A" + otherAccount
            + "\u202C\nمانده:412\n8/15-14:17\nبه سپرده: " + ACCOUNT + "\n";
        String credit = "بانک سپه\nواريز:250,000ريال\nحساب:" + ACCOUNT
            + "\nمانده:2,345,000\n8/15-14:17\nاز سپرده: " + otherAccount + "\n";
        long event = persian(1405, 8, 15, 14, 17);
        assertEquals(event, MessageDate.eventTime(debit, event + 60_000L, BankRules.calendar(BANK)));
        assertEquals(event, MessageDate.eventTime(credit, event + 60_000L, BankRules.calendar(BANK)));

        Transaction from = BalanceData.parseMovement(BANK, sender, debit, event, false, 0);
        Transaction to = BalanceData.parseMovement(BANK, sender, credit, event, false, 0);
        assertNotNull(from);
        assertNotNull(to);
        assertEquals(otherAccount, from.account);
        assertEquals(ACCOUNT, to.account);
        assertEquals(-250_000L, from.amount);
        assertEquals(250_000L, to.amount);
        assertEquals(Long.valueOf(412L), from.balance);
        assertEquals(Long.valueOf(2_345_000L), to.balance);
    }

    @Test public void reportedArabicMixedLayout_readsEveryCoreFieldAndPayaChannel() {
        String body = SepahMessages.REPORTED_ARABIC_MIXED;
        long reportedArrival = persian(1405, 8, 7, 12, 0);
        assertEquals(BANK, BankRules.resolve(SENDER));
        assertEquals("1400000000000", BankRules.extractAccount(BANK, body));
        assertEquals(17_280_000L, (long) BalanceData.extractTransaction(body));
        assertEquals(237_506_120L, BalanceData.extract(body));
        assertEquals(persian(1405, 8, 6, 5, 59),
            MessageDate.eventTime(body, reportedArrival, BankRules.calendar(BANK)));
        assertNull(BankRules.extractReason(BANK, body));
        assertEquals("پایا", BankRules.extractChannel(BANK, body));

        Transaction transaction = BalanceData.parseMovement(BANK, SENDER, body,
            persian(1405, 8, 6, 5, 59), false, 0);
        assertNotNull(transaction);
        assertEquals("1400000000000", transaction.account);
        assertEquals(17_280_000L, transaction.amount);
        assertEquals(Long.valueOf(237_506_120L), transaction.balance);
    }

    @Test public void providerScan_storesSepahMovementAndReason_withoutInventingChannel()
            throws Exception {
        prepareProvider();
        seed(PROVIDER_SENDER, SepahMessages.PROFIT_A, PROVIDER_ARRIVAL);

        assertEquals(1, BalanceData.scanHistory(context));
        java.util.List<Transaction> transactions = BalanceData.readTransactions(context);
        assertEquals(1, transactions.size());

        Transaction transaction = transactions.get(0);
        assertEquals(PROVIDER_ARRIVAL, transaction.date);
        assertEquals(BANK, transaction.bank);
        assertEquals(ACCOUNT, transaction.account);
        assertEquals(MOVEMENT, transaction.amount);
        assertEquals(Long.valueOf(BALANCE), transaction.balance);
        assertEquals(REASON, BalanceData.readReasons(context).get(BalanceData.noteKey(transaction)));
        assertTrue("this profit fixture states no channel",
            BalanceData.readChannels(context).isEmpty());
    }

    @After public void tearDown() throws Exception {
        if (!providerTouched) return;
        List<Throwable> failures = new ArrayList<>();
        try {
            clearInbox();
        } catch (Throwable failure) {
            failures.add(failure);
        }
        try {
            BalanceData.reset(context, true);
        } catch (Throwable failure) {
            failures.add(failure);
        }
        try {
            assertTrue("display preferences did not clear", context.getSharedPreferences(
                BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit().clear().commit());
        } catch (Throwable failure) {
            failures.add(failure);
        } finally {
            if (shellIdentityAdopted) {
                try {
                    InstrumentationRegistry.getInstrumentation().getUiAutomation()
                        .dropShellPermissionIdentity();
                } catch (Throwable failure) {
                    failures.add(failure);
                }
            }
        }
        MultipleFailureException.assertEmpty(failures);
    }

    private void prepareProvider() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertNotNull(context);
        providerTouched = true;
        BalanceData.reset(context, true);
        InstrumentationRegistry.getInstrumentation().getUiAutomation()
            .adoptShellPermissionIdentity(android.Manifest.permission.READ_SMS);
        shellIdentityAdopted = true;
        exec("pm grant " + context.getPackageName() + " android.permission.READ_SMS");
        exec("cmd appops set " + context.getPackageName()
            + " android:read_restricted_messages allow");
        exec("cmd appops set com.ashkanrafiee.smsinject WRITE_SMS allow");
        assertTrue("display preferences did not clear", context.getSharedPreferences(
            BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit().clear().commit());
        clearInbox();
    }

    private void seed(String sender, String body, long base) throws Exception {
        String body64 = android.util.Base64.encodeToString(
            body.getBytes(java.nio.charset.StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
        exec("am broadcast -n com.ashkanrafiee.smsinject/.SeedReceiver"
            + " -a com.ashkanrafiee.smsinject.SEED"
            + " -e sender " + sender + " -e body64 " + body64 + " -e base " + base);
        awaitSms(sender, body);
    }

    private void awaitSms(String sender, String body) throws Exception {
        long deadline = System.currentTimeMillis() + 45_000L;
        while (System.currentTimeMillis() < deadline) {
            try (android.database.Cursor cursor = context.getContentResolver().query(
                    Telephony.Sms.Inbox.CONTENT_URI,
                    new String[]{Telephony.Sms.ADDRESS, Telephony.Sms.BODY}, null, null, null)) {
                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        if (sender.equals(cursor.getString(0)) && body.equals(cursor.getString(1))) return;
                    }
                }
            }
            Thread.sleep(150L);
        }
        fail("seeded SMS did not arrive in time: sender=" + sender);
    }

    private void clearInbox() throws Exception {
        exec("am broadcast -n com.ashkanrafiee.smsinject/.SeedReceiver"
            + " -a com.ashkanrafiee.smsinject.CLEAR");
        long deadline = System.currentTimeMillis() + 45_000L;
        while (System.currentTimeMillis() < deadline) {
            try (android.database.Cursor cursor = context.getContentResolver().query(
                    Telephony.Sms.Inbox.CONTENT_URI,
                    new String[]{Telephony.Sms._ID}, null, null, null)) {
                assertNotNull("could not query the SMS inbox after CLEAR", cursor);
                if (!cursor.moveToFirst()) return;
            }
            Thread.sleep(150L);
        }
        fail("SMS inbox did not clear in time");
    }

    private void exec(String command) throws Exception {
        android.os.ParcelFileDescriptor pfd = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation().executeShellCommand(command);
        try (InputStream input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
            byte[] buffer = new byte[2048];
            while (input.read(buffer) >= 0) { }
        }
        Thread.sleep(200L);
    }

    private static long at(int year, int month, int day, int hour, int minute) {
        Calendar calendar = Calendar.getInstance();
        calendar.clear();
        calendar.set(year, month - 1, day, hour, minute, 0);
        return calendar.getTimeInMillis();
    }

    private static long persian(int year, int month, int day, int hour, int minute) {
        int[] gregorian = JalaliCalendar.of(year, month, day).toGregorian();
        return at(gregorian[0], gregorian[1], gregorian[2], hour, minute);
    }
}
