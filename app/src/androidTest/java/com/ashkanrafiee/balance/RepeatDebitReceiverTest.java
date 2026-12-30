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

public class RepeatDebitReceiverTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private static final long NOW = 1_800_000_000_000L;

    @Before @After public void reset() {
        DataGeneration.dataPrefs(context).edit().remove("repeat_debit_window").commit();
    }

    private Transaction parse(String balance, long time) {
        return RepeatDebitReceiver.parse("9830009417", "بانک ملی\nانتقال:1,250,000-\nحساب:10004\nمانده:" + balance, time);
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
        String saved = DataGeneration.dataPrefs(context).getString("repeat_debit_window", "");
        assertEquals(2, BalanceData.deserializeTransactions(BalanceData.decryptStorePayload(saved)).size());
    }

    @Test public void requiresSameBankAccountAmountAndBalanceDrop() throws Exception {
        Transaction first = parse("8,750,000", NOW);
        assertFalse(RepeatDebitReceiver.record(context, first, NOW));
        for (Transaction other : new Transaction[]{
                new Transaction("Other", first.account, NOW, first.amount, 7500000L, null, null),
                new Transaction(first.bank, "Other", NOW, first.amount, 7500000L, null, null),
                new Transaction(first.bank, first.account, NOW, -10, 7500000L, null, null),
                parse("7,500,001", NOW)})
            assertFalse(RepeatDebitReceiver.record(context, other, NOW));
        long later = NOW + DebitReview.WINDOW + 1;
        assertFalse(RepeatDebitReceiver.record(context, parse("7,500,000", later), later));
    }

    @Test public void rejectsRisingBalancesButAcceptsReversedDeliveryOrder() throws Exception {
        assertFalse(RepeatDebitReceiver.record(context, parse("7,500,000", NOW), NOW));
        assertFalse(RepeatDebitReceiver.record(context, parse("8,750,000", NOW + 1), NOW + 1));
        assertTrue(RepeatDebitReceiver.record(context, parse("10,000,000", NOW - 1), NOW + 2));
    }

    @Test public void ignoresUntrustedSendersCreditsAndUnknownAccounts() {
        assertNull(RepeatDebitReceiver.parse("unknown", "انتقال:100-\nحساب:10004\nمانده:500", NOW));
        assertNull(RepeatDebitReceiver.parse("9830009417", "واریز:100+\nحساب:10004\nمانده:500", NOW));
        assertNull(RepeatDebitReceiver.parse("9830009417", "انتقال:100-\nمانده:500", NOW));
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
