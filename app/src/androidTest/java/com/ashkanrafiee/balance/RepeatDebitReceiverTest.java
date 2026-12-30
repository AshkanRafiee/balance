package com.ashkanrafiee.balance;

import static org.junit.Assert.*;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.os.SystemClock;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class RepeatDebitReceiverTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private static final long NOW = 1_800_000_000_000L;

    @Before @After public void reset() {
        DataGeneration.dataPrefs(context).edit().remove(RepeatDebitReceiver.KEY).commit();
    }

    private Transaction parse(String balance, long time) {
        return RepeatDebitReceiver.parse("9830009417", "بانک ملی\nانتقال:1,250,000-\nحساب:10004\nمانده:" + balance, time);
    }

    @Test public void restoreLockCannotDelayBroadcastOrCauseLateWrite() throws Exception {
        Transaction debit = parse("8,750,000", NOW);
        assertNotNull(debit);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        AtomicInteger finishes = new AtomicInteger();
        synchronized (BalanceData.class) {
            RepeatDebitReceiver.dispatch(1_000, () -> {
                finishes.incrementAndGet();
                released.countDown();
            }, finished -> {
                started.countDown();
                RepeatDebitReceiver.record(context, debit, NOW, finished);
            });
            assertTrue(started.await(3, TimeUnit.SECONDS));
            assertTrue(released.await(3, TimeUnit.SECONDS));
        }
        // A failed check queued behind the blocked one must also finish promptly.
        CountDownLatch failed = new CountDownLatch(1);
        RepeatDebitReceiver.dispatch(8_000, failed::countDown, finished -> {
            throw new IllegalStateException();
        });
        assertTrue(failed.await(3, TimeUnit.SECONDS));
        assertEquals(1, finishes.get());
        assertFalse(DataGeneration.dataPrefs(context).contains(RepeatDebitReceiver.KEY));
    }

    @Test public void explicitDebitsSurviveSeparateDeliveriesAndRedelivery() throws Exception {
        Transaction first = parse("8,750,000", NOW);
        Transaction second = parse("7,500,000", NOW);
        assertNotNull(first);
        assertNotNull(second);
        assertFalse(RepeatDebitReceiver.record(context, first, NOW));
        assertFalse(RepeatDebitReceiver.record(context, first, NOW));
        assertTrue(RepeatDebitReceiver.record(context, second, NOW));
        assertFalse(RepeatDebitReceiver.record(context, second, NOW));
        assertFalse(RepeatDebitReceiver.record(context, first, NOW));
        String saved = DataGeneration.dataPrefs(context).getString(RepeatDebitReceiver.KEY, "");
        assertEquals(2, BalanceData.deserializeTransactions(BalanceData.decryptStorePayload(saved)).size());
    }

    @Test public void requiresSameBankCompatibleAccountAndAmountWithinTenMinutes() throws Exception {
        Transaction first = parse("8,750,000", NOW);
        assertFalse(RepeatDebitReceiver.record(context, first, NOW));
        for (Transaction other : new Transaction[]{
                new Transaction("Other", first.account, NOW, first.amount, 7500000L, null, null),
                new Transaction(first.bank, "Other", NOW, first.amount, 7500000L, null, null),
                new Transaction(first.bank, first.account, NOW, -10, 7500000L, null, null)})
            assertFalse(RepeatDebitReceiver.record(context, other, NOW));
        long later = NOW + 600_001;
        assertFalse(RepeatDebitReceiver.record(context, parse("7,500,000", later), later));
    }

    @Test public void sameAccountAllowsInterveningCreditAtTenMinutes() throws Exception {
        assertFalse(RepeatDebitReceiver.record(context, parse("7,500,000", NOW), NOW));
        assertTrue(RepeatDebitReceiver.record(context, parse("8,750,000", NOW + 600_000), NOW + 600_000));
    }

    @Test public void oneMissingAccountRequiresExactDropInEventOrder() throws Exception {
        Transaction known = parse("7,500,000", NOW);
        assertFalse(RepeatDebitReceiver.record(context, known, NOW));
        Transaction rising = new Transaction(known.bank, null, NOW + 1, known.amount, 8_750_000L, null, null);
        assertFalse(RepeatDebitReceiver.record(context, rising, NOW + 1));
        reset();
        assertFalse(RepeatDebitReceiver.record(context, rising, NOW + 1));
        assertFalse(RepeatDebitReceiver.record(context, parse("7,500,001", NOW + 2), NOW + 2));
        reset();
        assertFalse(RepeatDebitReceiver.record(context, parse("7,500,000", NOW + 2), NOW + 2));
        assertTrue(RepeatDebitReceiver.record(context, rising, NOW + 3));
    }

    @Test public void bluWithdrawalsThirteenSecondsApartAlertOnceWithoutAccountNumbers() throws Exception {
        String body = "بلو\nبرداشت پول\nعلی عزیز، 1,000,000 ریال از حساب شما برداشت.\nموجودی: 9,000,000 ریال";
        Transaction first = RepeatDebitReceiver.parse(BluMessages.SENDER, body, NOW);
        long later = NOW + 13_000;
        Transaction second = RepeatDebitReceiver.parse(BluMessages.SENDER, body.replace("9,000,000", "7,990,000"), later);
        assertNotNull(first);
        assertNotNull(second);
        assertEquals("Blu", first.bank);
        assertNull(first.account);
        assertNull(second.account);
        assertEquals(-1_000_000L, first.amount);
        assertEquals(13_000, second.date - first.date);
        assertFalse(RepeatDebitReceiver.record(context, first, NOW));
        assertTrue(RepeatDebitReceiver.record(context, second, later));
        assertFalse(RepeatDebitReceiver.record(context, RepeatDebitReceiver.parse(BluMessages.SENDER, body, later), later));
    }

    @Test public void ignoresUntrustedSendersAndCredits() {
        assertNull(RepeatDebitReceiver.parse("unknown", "انتقال:100-\nحساب:10004\nمانده:500", NOW));
        assertNull(RepeatDebitReceiver.parse("9830009417", "واریز:100+\nحساب:10004\nمانده:500", NOW));
    }

    @Test public void alertUsesPrivateChannelAndRedactedLockScreen() {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        try {
            assertTrue(RepeatDebitNotification.post(context));
            long deadline = SystemClock.elapsedRealtime() + 5000;
            do {
                for (var posted : manager.getActiveNotifications()) {
                    Notification n = posted.getNotification();
                    if (!RepeatDebitNotification.CHANNEL_ID.equals(n.getChannelId())) continue;
                    assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility);
                    assertNotNull(n.contentIntent);
                    assertNotNull(n.publicVersion);
                    assertNull(n.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT));
                    assertEquals(LocaleHelper.forSearch(context).getString(R.string.app_name),
                        n.publicVersion.extras.getCharSequence(Notification.EXTRA_TITLE).toString());
                    return;
                }
                SystemClock.sleep(50);
            } while (SystemClock.elapsedRealtime() < deadline);
            fail("Repeat withdrawal notification did not appear");
        } finally {
            RepeatDebitNotification.cancel(context);
        }
    }
}
