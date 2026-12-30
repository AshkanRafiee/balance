package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * What the bank stated about a movement, as the user actually meets it: that the reason and the
 * channel reach the screen as the app's own words rather than a raw bank string, and that a screen
 * reader says both. The row is one clickable node carrying its own description, so a description on
 * the chip inside it would never be announced — these tests pin the description the row is actually
 * given, for each combination of the three separate stores.
 */
@RunWith(AndroidJUnit4.class)
public class HistoryRowFactsUiTest {

    private Context ctx;
    private String originalTag;
    private String originalCurrency;

    private static final String BANK = "Tejarat";
    private static final String ACCOUNT = "01350000000";
    private static final String SHETAB = "شتاب";
    private static final String BRANCH = "شعبه";
    private static final String TOPUP = "شارژ شدی";

    /** The one movement under test, dated inside today so the row is on screen without expanding
     *  anything. */
    private Transaction movement;

    @Before public void setUp() {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        originalTag = LocaleHelper.currentTag(ctx);
        originalCurrency = CurrencyHelper.currency(ctx);
        // Pin the language and unit so the captions written out below are the ones on screen.
        LocaleHelper.setLanguage(ctx, "en");
        CurrencyHelper.setCurrency(ctx, CurrencyHelper.CURRENCY_RIAL);
        // Each test states its own facts and nothing else, so it starts from an empty store rather
        // than from whatever the previous test — or the previous session — left behind.
        BalanceData.reset(ctx, true);
        movement = new Transaction(BANK, ACCOUNT, System.currentTimeMillis(), -220_000L, 48_000_000L,
            "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, new ArrayList<>(Arrays.asList(movement)));
    }

    @After public void tearDown() {
        if (scenario != null) scenario.close();
        LocaleHelper.setLanguage(ctx, originalTag);
        CurrencyHelper.setCurrency(ctx, originalCurrency);
        BalanceData.reset(ctx, true);
    }

    private androidx.test.core.app.ActivityScenario<HistoryActivity> scenario;

    private void stateReason(String reason) {
        java.util.Map<String, String> reasons = new java.util.HashMap<>();
        reasons.put(BalanceData.noteKey(movement), reason);
        BalanceData.mergeReasons(ctx, reasons);
    }

    private void stateChannel(String channel) {
        java.util.Map<String, String> channels = new java.util.HashMap<>();
        channels.put(BalanceData.noteKey(movement), channel);
        BalanceData.mergeChannels(ctx, channels);
    }

    /** Renders the screen and waits for it. {@code stringsIn} is the context the assertions read
     *  their expected text through, which is not {@link #ctx} once the app's language has been
     *  changed for a test: the screen follows the app's language, and a test comparing it against the
     *  old one would be looking for a string the app has no reason to show. */
    private void launch(Context stringsIn) {
        launch(stringsIn, new Intent(ctx, HistoryActivity.class)
            .putExtra(HistoryActivity.EXTRA_BANK, BANK)
            .putExtra(HistoryActivity.EXTRA_ACCOUNT, ACCOUNT));
    }

    private void launch(Context stringsIn, Intent intent) {
        scenario = androidx.test.core.app.ActivityScenario.launch(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        // Export belongs to the synchronous header, not the asynchronous history result. It can
        // already exist while the body is still blank or showing its delayed cold placeholder.
        // Wait for the accepted row after catch-up/validation, without depending on the reason,
        // channel or note whose presentation each test must independently assert below.
        await(() -> {
            final boolean[] ready = {false};
            scenario.onActivity(activity -> {
                if (!HistoryActivity.idleForTest(activity)) return;
                View root = activity.getWindow().getDecorView();
                View row = find(root, view -> {
                    CharSequence description = view.getContentDescription();
                    return view.isClickable() && description != null
                        && Digits.ascii(description.toString()).contains(ACCOUNT)
                        && description.toString().contains(stringsIn.getString(R.string.history_withdrawal));
                });
                ready[0] = row != null && row.isAttachedToWindow() && row.getWidth() > 0 && row.getHeight() > 0
                    && find(root, view -> view.getContentDescription() != null
                        && stringsIn.getString(R.string.history_export)
                            .contentEquals(view.getContentDescription())) != null;
            });
            return ready[0];
        }, 20_000);
    }

    @Test public void ownTransferStrikesBothOriginalAmountsAndSpeaksOnlyFeeAsCounted() {
        var prefs = ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        String key = BalanceData.KEY_DETECT_INTERNAL_TRANSFERS;
        Boolean enabled = prefs.contains(key) ? BalanceData.getDetectInternalTransfers(ctx) : null;
        try {
            BalanceData.setDetectInternalTransfers(ctx, true);
            assertTrue(BalanceData.writeTransactions(ctx, Arrays.asList(
                new Transaction(BANK, ACCOUNT, movement.date, -10_009_000L, null),
                new Transaction("Saman", "222", movement.date, 10_000_000L, null))));
            launch(ctx, new Intent(ctx, HistoryActivity.class));
            String expense = ctx.getString(R.string.history_transfer_expense_excluded);
            String income = ctx.getString(R.string.history_transfer_income_excluded);
            String fee = ctx.getString(R.string.transfer_fee_counted, "−9,000");
            assertNotNull(findByText(expense));
            assertNotNull(findByText(income));
            assertTrue(findByText("−10,009,000").getPaint().isStrikeThruText());
            assertTrue(findByText("+10,000,000").getPaint().isStrikeThruText());
            assertFalse(findByText(fee).getPaint().isStrikeThruText());
            assertSpeaksInOrder(findByDescriptionContaining(expense), "−10,009,000", expense, fee);
            View received = findByDescriptionContaining(income);
            assertSpeaksInOrder(received, "+10,000,000", income);
            assertFalse(spoken(received).contains(fee));
        } finally {
            if (enabled == null) prefs.edit().remove(key).apply();
            else BalanceData.setDetectInternalTransfers(ctx, enabled);
        }
    }

    @Test public void reviewFromOneAccountShowsBothSidesAndUpdatesHistoryAfterEachDecision() {
        var prefs = ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        String key = BalanceData.KEY_DETECT_INTERNAL_TRANSFERS;
        Boolean enabled = prefs.contains(key) ? BalanceData.getDetectInternalTransfers(ctx) : null;
        try {
            BalanceData.setDetectInternalTransfers(ctx, true);
            assertTrue(BalanceData.writeTransactions(ctx, Arrays.asList(
                new Transaction(BANK, ACCOUNT, movement.date, -10_009_000L, "sent"),
                new Transaction("Saman", "222", movement.date, 10_000_000L, "received"))));
            launch(ctx);
            String automatic = ctx.getString(R.string.transfer_automatic,
                ctx.getString(R.string.likely_own_transfer));
            review(automatic, AlertDialog.BUTTON_NEGATIVE, R.string.transfer_reject);
            review(ctx.getString(R.string.transfer_rejected), AlertDialog.BUTTON_POSITIVE,
                R.string.transfer_confirm);
            review(ctx.getString(R.string.transfer_confirmed), AlertDialog.BUTTON_POSITIVE,
                R.string.transfer_reset);
            await(() -> findByText(ctx.getString(R.string.transfer_review, automatic)) != null, 20_000);
            assertTrue(findByText("−10,009,000").getPaint().isStrikeThruText());
        } finally {
            if (enabled == null) prefs.edit().remove(key).apply();
            else BalanceData.setDetectInternalTransfers(ctx, enabled);
        }
    }

    private void review(String status, int button, int action) {
        String label = ctx.getString(R.string.transfer_review, status);
        await(() -> findByText(label) != null, 20_000);
        TextView review = findByText(label);
        TextView amount = findByText("−10,009,000");
        scenario.onActivity(activity -> {
            assertEquals(!status.equals(ctx.getString(R.string.transfer_rejected)),
                amount.getPaint().isStrikeThruText());
            assertTrue(review.performClick());
            AlertDialog dialog = HistoryActivity.shownDialogsForTest(activity).get(0);
            TextView message = dialog.findViewById(android.R.id.message);
            String details = message.getText().toString();
            for (String value : Arrays.asList(ACCOUNT, "222", "−10,009,000", "+10,000,000",
                    ctx.getString(R.string.transfer_fee, "9,000", CurrencyHelper.label(ctx)))) {
                assertTrue(details, details.contains(value));
            }
            assertEquals(ctx.getString(action), dialog.getButton(button).getText().toString());
            assertTrue(dialog.getButton(button).performClick());
        });
    }

    @Test public void aMovementWithAReason_showsTheCaptionAndSpeaksIt() {
        stateReason(TOPUP);
        launch(ctx);

        assertNotNull("the reason must be shown in the app's own words",
            findByText("Phone top-up"));
        View row = findByDescriptionContaining("Phone top-up");
        assertNotNull("the reason must be part of what the row is announced as", row);
        assertTrue("the row must stay reachable by touch", row.isClickable());
    }

    @Test public void aMovementWithAChannel_showsTheCaptionAndSpeaksIt() {
        // A channel on its own is the whole reason a screen reader has to be told: the chip inside the
        // row is never reached, so a row the bank said nothing else about would otherwise be heard as
        // nothing but the invitation to add a note.
        stateChannel(SHETAB);
        launch(ctx);

        assertNotNull("the channel must be shown in the app's own words", findByText("Shetab"));
        View row = findByDescriptionContaining("Shetab");
        assertNotNull("the channel must be part of what the row is announced as", row);
        assertTrue("the row must stay reachable by touch", row.isClickable());
    }

    @Test public void aMovementWithBoth_showsAndSpeaksBoth() {
        stateReason(TOPUP);
        stateChannel(SHETAB);
        launch(ctx);

        assertNotNull(findByText("Phone top-up"));
        assertNotNull(findByText("Shetab"));
        View row = findByDescriptionContaining("Phone top-up");
        assertNotNull(row);
        // Both clauses ride on one description, and neither displaces the other.
        assertTrue("the description must carry the channel too",
            row.getContentDescription().toString().contains("Shetab"));
        assertTrue("the description must explain the details and annotation entry",
            row.getContentDescription().toString().contains(
                ctx.getString(R.string.figure_row_hint)));
    }

    @Test public void aMovementWithNeither_stillExplainsTheTapDestination() {
        launch(ctx);
        View row = findByDescriptionContaining(ctx.getString(R.string.figure_row_hint));
        assertNotNull("even a movement without extra facts must offer details and a note",
            row);
        assertTrue(row.isClickable());
    }

    @Test public void aChannelThisBuildCannotCaption_showsNothingAndSpeaksNothing() {
        // Storage is not the filter: an unknown channel is not on the row and not in the description,
        // so a fragment of a bank message never reaches the user as though the app understood it.
        stateChannel("درگاه اینترنتی");
        launch(ctx);

        assertNull(findByText("درگاه اینترنتی"));
        assertNotNull(findByDescriptionContaining(ctx.getString(R.string.figure_row_hint)));
    }

    @Test public void bothFacts_inPersian_areSpokenInPersian() {
        // The same row in the other language: the clauses and the hint are all built from resources,
        // so a Persian user hears Persian and a missing translation would show up here.
        LocaleHelper.setLanguage(ctx, "fa");
        stateReason(TOPUP);
        stateChannel(SHETAB);
        Context fa = LocaleHelper.wrap(ctx);
        launch(fa);

        View row = findByDescriptionContaining(fa.getString(R.string.row_fact_channel, "شتاب"));
        assertNotNull("the channel clause must be spoken in Persian", row);
        assertTrue("the reason clause must be spoken too",
            row.getContentDescription().toString()
                .contains(fa.getString(R.string.row_fact_reason, "شارژ تلفن همراه")));
        assertTrue("the hint must be spoken too",
            row.getContentDescription().toString().contains("یادداشت"));
    }

    @Test public void aUserNote_isSpokenAlongsideTheFactsTheBankGave() {
        // All three at once, in the order they are read: the bank's two facts, then the user's own
        // words, then what the tap still does. A note is the one thing on the row no rescan brings
        // back, so leaving it out of the description would make it write-only.
        stateReason(TOPUP);
        stateChannel(SHETAB);
        BalanceData.setNote(ctx, movement, "rent for Ali");
        launch(ctx);

        assertNotNull("the reason must be shown", findByText("Phone top-up"));
        assertNotNull("the channel must be shown", findByText("Shetab"));
        assertNotNull("the user's own note must be shown", findByText("rent for Ali"));
        View row = findByDescriptionContaining("Phone top-up");
        assertNotNull(row);
        assertTrue("the row must still open details with access to its note", row.isClickable());
        assertSpeaksInOrder(row, "Reason the bank gave: Phone top-up.", "Channel: Shetab.",
            "Your note: rent for Ali.", ctx.getString(R.string.figure_row_hint));
    }

    @Test public void aUserNoteOnItsOwn_isSpokenRatherThanInvited() {
        // A note the user wrote with the bank saying nothing is exactly the row that used to be heard
        // as a bare invitation. It is spoken instead, and the invitation to add a note is dropped in
        // favour of the edit the row really offers.
        BalanceData.setNote(ctx, movement, "rent for Ali");
        launch(ctx);

        View row = findByDescriptionContaining("rent for Ali");
        assertNotNull("the note must be spoken even when the bank said nothing", row);
        String said = spoken(row);
        assertTrue(said.contains("Tejarat"));
        assertTrue(said.contains("Account 01350000000"));
        java.util.Calendar local = java.util.Calendar.getInstance();
        local.setTimeInMillis(movement.date);
        boolean iran = RegionHelper.isIran(ctx);
        CalDate day = CalDate.fromGregorian(local.get(java.util.Calendar.YEAR),
            local.get(java.util.Calendar.MONTH) + 1, local.get(java.util.Calendar.DAY_OF_MONTH), iran);
        String dayLabel = CalDate.monthName(day.month, iran, false) + " " + day.day + " " + day.year;
        String time = String.format(java.util.Locale.US, "%02d:%02d",
            local.get(java.util.Calendar.HOUR_OF_DAY), local.get(java.util.Calendar.MINUTE));
        assertNotNull("the enclosing day shows the movement date", findByText(dayLabel));
        assertTrue(said.contains(dayLabel));
        assertTrue(said.contains(time));
        assertTrue(said.contains("Withdrawal"));
        assertTrue(said.contains("−220,000"));
        assertFalse(findByText("−220,000").getPaint().isStrikeThruText());
        assertFalse(said.contains(ctx.getString(R.string.history_transfer_expense_excluded)));
        assertTrue(said.contains(ctx.getString(R.string.row_fact_note, "rent for Ali")));
        assertTrue(said.endsWith(ctx.getString(R.string.figure_row_hint)));
        assertFalse("a row that already has a note must not be heard as inviting one",
            spoken(row).contains(ctx.getString(R.string.note_row_hint)));
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    /** Every TextView under the resumed activity's decor view, read on the main thread. */
    private static List<TextView> texts() {
        final List<TextView> out = new ArrayList<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity a : resumed()) collect(a.getWindow().getDecorView(), out);
        });
        return out;
    }

    private static void collect(View v, List<TextView> out) {
        if (v instanceof TextView) out.add((TextView) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }

    private static TextView findByText(String want) {
        for (TextView t : texts()) if (want.equals(t.getText().toString())) return t;
        return null;
    }

    private static View findByDescription(String want) {
        // Compared through the text rather than with equals: a description that the framework has
        // wrapped in a SpannedString is no longer a String, and would never equal one.
        return findByDescription(v -> {
            CharSequence d = v.getContentDescription();
            return d != null && want.contentEquals(d);
        });
    }

    private static View findByDescriptionContaining(String want) {
        return findByDescription(v -> {
            CharSequence d = v.getContentDescription();
            return d != null && d.toString().contains(want);
        });
    }

    private interface Match { boolean ok(View v); }

    private static View findByDescription(Match m) {
        final List<View> hits = new ArrayList<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (Activity a : resumed()) {
                View hit = find(a.getWindow().getDecorView(), m);
                if (hit != null) hits.add(hit);
            }
        });
        return hits.isEmpty() ? null : hits.get(0);
    }

    private static List<Activity> resumed() {
        List<Activity> out = new ArrayList<>();
        for (Activity a : ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)) {
            if (a instanceof HistoryActivity) out.add(a);
        }
        return out;
    }

    private static View find(View v, Match m) {
        if (m.ok(v)) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View hit = find(g.getChildAt(i), m);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    /** What the row is actually announced as. */
    private static String spoken(View row) {
        return row.getContentDescription().toString();
    }

    /** Asserts the row is announced with these clauses, each one after the one before it. */
    private static void assertSpeaksInOrder(View row, String... clauses) {
        String said = spoken(row);
        int at = -1;
        for (String clause : clauses) {
            int next = said.indexOf(clause, at + 1);
            assertTrue("\"" + clause + "\" must be spoken after the clause before it, but the row is "
                + "announced as: " + said, next > at);
            at = next;
        }
    }

    private static void await(Callable<Boolean> done, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try { if (done.call()) return; } catch (Exception ignored) { }
            try { Thread.sleep(150); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new AssertionError("timed out waiting for the settled history movement row");
    }
}
