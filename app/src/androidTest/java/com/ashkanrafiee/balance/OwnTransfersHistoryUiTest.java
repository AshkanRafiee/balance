package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Switch;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class OwnTransfersHistoryUiTest {
    private static final String EXCLUDE_TRANSFERS = "history_exclude_own_transfers";
    private static final String DEBIT_ACCOUNT = "100001234";
    private static final String CREDIT_ACCOUNT = "200005678";
    private static final String OTHER_ACCOUNT = "300009012";
    private static final long AMOUNT = 120_000L;

    private Context context;
    private SharedPreferences preferences;
    private ActivityScenario<HistoryActivity> scenario;
    private String originalLanguage;
    private String originalCurrency;
    private boolean cashEnabled;
    private boolean exclusionWasSet;
    private boolean originalExclusion;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        preferences = context.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        originalLanguage = LocaleHelper.currentTag(context);
        originalCurrency = CurrencyHelper.currency(context);
        cashEnabled = CashStore.isEnabled(context);
        exclusionWasSet = preferences.contains(EXCLUDE_TRANSFERS);
        originalExclusion = preferences.getBoolean(EXCLUDE_TRANSFERS, false);

        BalanceData.reset(context, true);
        LocaleHelper.setLanguage(context, "en");
        CurrencyHelper.setCurrency(context, CurrencyHelper.CURRENCY_RIAL);
        CashStore.setEnabled(context, false);
    }

    private long seedHistoryCursor() {
        long now = System.currentTimeMillis();
        // Opening History scans the inbox; start after existing SMS so the exact totals come from
        // this fixture and there is no dependency on inbox seeding or SMS permissions.
        assertTrue(preferences.edit()
            .remove(EXCLUDE_TRANSFERS)
            .putLong(BalanceData.KEY_HISTORY_THROUGH, now)
            .putLong(BalanceData.KEY_HISTORY_RAW_THROUGH, now)
            .putLong(BalanceData.KEY_HISTORY_ID, Long.MAX_VALUE)
            .putInt(BalanceData.KEY_HISTORY_RULES_VERSION, BalanceData.historyRulesVersion())
            .putInt(BalanceData.KEY_HISTORY_SCHEMA, BalanceData.HISTORY_SCHEMA)
            .commit());
        return now;
    }

    @After public void tearDown() {
        if (scenario != null) scenario.close();
        BalanceData.reset(context, true);
        LocaleHelper.setLanguage(context, originalLanguage);
        CurrencyHelper.setCurrency(context, originalCurrency);
        CashStore.setEnabled(context, cashEnabled);
        SharedPreferences.Editor editor = preferences.edit();
        if (exclusionWasSet) editor.putBoolean(EXCLUDE_TRANSFERS, originalExclusion);
        else editor.remove(EXCLUDE_TRANSFERS);
        editor.commit();
    }

    @Test public void confirmsSelectedCounterpartUpdatesSummaryAndUnlinksFromTheOtherLeg()
            throws Exception {
        long now = seedHistoryCursor();
        TransactionStore.replace(context, Arrays.asList(
            new Transaction("Mellat", DEBIT_ACCOUNT, now, -AMOUNT, "ui-transfer-debit", "ui-body-debit"),
            new Transaction("Melli", CREDIT_ACCOUNT, now, AMOUNT, "ui-transfer-credit", "ui-body-credit"),
            new Transaction("Refah", OTHER_ACCOUNT, now, AMOUNT, "ui-transfer-other", "ui-body-other")));
        scenario = ActivityScenario.launch(new Intent(context, HistoryActivity.class));
        await("combined History and all three transactions", activity ->
            row(activity, DEBIT_ACCOUNT) != null
                && row(activity, CREDIT_ACCOUNT) != null && row(activity, OTHER_ACCOUNT) != null);
        scenario.onActivity(activity -> {
            assertNull(summarySwitch(activity));
            assertSummary(activity, 2 * AMOUNT, AMOUNT);
            click(row(activity, DEBIT_ACCOUNT));
        });
        clickDialogButton(AlertDialog.BUTTON_NEGATIVE, R.string.own_transfer_link);
        await("both equal-amount candidates in the chooser", activity -> {
            ListView candidates = candidateList(activity);
            return candidatePosition(candidates, CREDIT_ACCOUNT) >= 0
                && candidatePosition(candidates, OTHER_ACCOUNT) >= 0;
        });
        scenario.onActivity(activity -> {
            EditText search = (EditText) find(dialogRoot(activity), view -> view instanceof EditText);
            assertNotNull(search);
            search.setText("5678");
        });
        await("only the candidate matching the masked account ending", activity -> {
            ListView candidates = candidateList(activity);
            return candidatePosition(candidates, CREDIT_ACCOUNT) >= 0
                && candidatePosition(candidates, OTHER_ACCOUNT) < 0;
        });
        scenario.onActivity(activity -> {
            ListView candidates = candidateList(activity);
            int position = candidatePosition(candidates, CREDIT_ACCOUNT);
            // ListView may recycle off-screen children for narrow screens or large fonts.
            View item = candidates.getChildAt(position - candidates.getFirstVisiblePosition());
            assertTrue(candidates.performItemClick(item, position, candidates.getItemIdAtPosition(position)));
            String details = dialogMessage(activity);
            assertTrue(details.contains("••••1234"));
            assertTrue(details.contains("••••5678"));
            assertFalse(details.contains(DEBIT_ACCOUNT));
            assertFalse(details.contains(CREDIT_ACCOUNT));
        });
        assertTrue("selecting alone must not save the link", OwnTransfers.snapshot(context).isEmpty());
        clickDialogButton(AlertDialog.BUTTON_POSITIVE, R.string.own_transfer_editor_link);

        await("link badges and summary switch", activity ->
            hasBadge(activity, DEBIT_ACCOUNT) && hasBadge(activity, CREDIT_ACCOUNT)
            && summarySwitch(activity) != null);
        scenario.onActivity(activity -> {
            assertFalse(hasBadge(activity, OTHER_ACCOUNT));
            Switch mode = summarySwitch(activity);
            assertFalse(mode.isChecked());
            assertSummary(activity, 2 * AMOUNT, AMOUNT);
            mode.performClick();
            assertTrue(mode.isChecked());
            assertSummary(activity, AMOUNT, 0);
            assertTrue(hasBadge(activity, DEBIT_ACCOUNT));
            assertTrue(hasBadge(activity, CREDIT_ACCOUNT));
            click(row(activity, DEBIT_ACCOUNT));
        });

        clickDialogButton(AlertDialog.BUTTON_NEGATIVE, R.string.own_transfer_view);
        await("linked transfer details", activity -> hasDialogButton(activity,
            AlertDialog.BUTTON_POSITIVE, R.string.own_transfer_editor_open_other));
        clickDialogButton(AlertDialog.BUTTON_POSITIVE, R.string.own_transfer_editor_open_other);
        await("the other account's figure details", activity ->
            find(dialogRoot(activity), view -> view instanceof TextView
                && ((TextView) view).getText().toString().contains(CREDIT_ACCOUNT)) != null);

        clickDialogButton(AlertDialog.BUTTON_NEGATIVE, R.string.own_transfer_view);
        await("unlink action from the counterpart", activity -> hasDialogButton(activity,
            AlertDialog.BUTTON_NEUTRAL, R.string.own_transfer_editor_unlink));
        clickDialogButton(AlertDialog.BUTTON_NEUTRAL, R.string.own_transfer_editor_unlink);
        await("unlink confirmation", activity -> hasDialogButton(activity,
            AlertDialog.BUTTON_POSITIVE, R.string.own_transfer_editor_unlink));
        clickDialogButton(AlertDialog.BUTTON_POSITIVE, R.string.own_transfer_editor_unlink);
        await("both original transactions remain without badges and the gross amounts are restored",
            activity -> row(activity, DEBIT_ACCOUNT) != null
                && row(activity, CREDIT_ACCOUNT) != null && !hasBadge(activity, DEBIT_ACCOUNT)
                && !hasBadge(activity, CREDIT_ACCOUNT) && summaryHas(activity, 2 * AMOUNT, AMOUNT));
        assertTrue(OwnTransfers.snapshot(context).isEmpty());
    }

    @Test public void linksAcrossBanksWhenNeitherMessageIdentifiesAnAccount() throws Exception {
        long now = seedHistoryCursor();
        Transaction debit = new Transaction("Mellat", null, now, -AMOUNT, "ui-debit", "body-debit");
        Transaction credit = new Transaction("Melli", null, now, AMOUNT, "ui-credit", "body-credit");
        TransactionStore.replace(context, Arrays.asList(debit, credit));
        scenario = ActivityScenario.launch(new Intent(context, HistoryActivity.class)
            .putExtra(HistoryActivity.EXTRA_BANK, debit.bank));
        await("bank-wide withdrawal", activity ->
            row(activity, BankRules.displayName(activity, debit.bank)) != null);
        scenario.onActivity(activity -> {
            assertNull(row(activity, BankRules.displayName(activity, credit.bank)));
            click(row(activity, BankRules.displayName(activity, debit.bank)));
        });
        clickDialogButton(AlertDialog.BUTTON_NEGATIVE, R.string.own_transfer_link);
        await("bank-wide counterpart", activity -> {
            ListView choices = candidateList(activity);
            return choices != null && choices.getCount() == choices.getHeaderViewsCount() + 1;
        });
        scenario.onActivity(activity -> {
            ListView choices = candidateList(activity);
            int position = choices.getHeaderViewsCount();
            Transaction selected = (Transaction) choices.getItemAtPosition(position);
            assertNotNull(selected);
            assertEquals(credit.bank, selected.bank);
            assertNull(selected.account);
            View item = choices.getChildAt(position - choices.getFirstVisiblePosition());
            assertTrue(choices.performItemClick(item, position, choices.getItemIdAtPosition(position)));
            String details = dialogMessage(activity);
            assertTrue(details.contains(activity.getString(R.string.own_transfer_editor_confirm_unknown)));
        });
        clickDialogButton(AlertDialog.BUTTON_POSITIVE, R.string.own_transfer_editor_link);
        await("bank-wide withdrawal is linked", activity ->
            hasBadge(activity, BankRules.displayName(activity, debit.bank)));
        Transaction linked = OwnTransfers.snapshot(context).counterpart(debit);
        assertNotNull(linked);
        assertEquals(credit.sig, linked.sig);
    }

    private void clickDialogButton(int which, int label) {
        scenario.onActivity(activity -> {
            assertTrue("expected dialog button: " + activity.getString(label),
                hasDialogButton(activity, which, label));
            click(currentDialog(activity).getButton(which));
        });
    }

    private static boolean hasDialogButton(HistoryActivity activity, int which, int label) {
        AlertDialog dialog = currentDialog(activity);
        Button button = dialog == null ? null : dialog.getButton(which);
        return button != null && button.isShown() && hasText(button, activity.getString(label));
    }

    private static AlertDialog currentDialog(HistoryActivity activity) {
        List<AlertDialog> dialogs = HistoryActivity.shownDialogsForTest(activity);
        for (int index = dialogs.size() - 1; index >= 0; index--) {
            AlertDialog dialog = dialogs.get(index);
            if (dialog.isShowing()) return dialog;
        }
        return null;
    }

    private static View dialogRoot(HistoryActivity activity) {
        AlertDialog dialog = currentDialog(activity);
        return dialog == null ? null : dialog.getWindow().getDecorView();
    }

    private static String dialogMessage(HistoryActivity activity) {
        View root = dialogRoot(activity);
        assertNotNull(root);
        TextView message = root.findViewById(android.R.id.message);
        assertNotNull(message);
        return message.getText().toString();
    }

    private static ListView candidateList(HistoryActivity activity) {
        return (ListView) find(dialogRoot(activity), view -> view instanceof ListView);
    }

    private static int candidatePosition(ListView candidates, String account) {
        if (candidates == null) return -1;
        for (int position = candidates.getHeaderViewsCount(); position < candidates.getCount(); position++) {
            Object item = candidates.getItemAtPosition(position);
            if (item instanceof Transaction && account.equals(((Transaction) item).account)) {
                return position;
            }
        }
        return -1;
    }

    private static View row(HistoryActivity activity, String account) {
        return find(activity.getWindow().getDecorView(), view -> view.isClickable()
            && view.getContentDescription() != null
            && view.getContentDescription().toString().contains(account)
            && view.getContentDescription().toString().contains(activity.getString(R.string.figure_row_hint)));
    }

    private static boolean hasBadge(HistoryActivity activity, String account) {
        return find(row(activity, account),
            view -> hasText(view, activity.getString(R.string.own_transfer_label))) != null;
    }

    private static Switch summarySwitch(HistoryActivity activity) {
        return (Switch) find(activity.getWindow().getDecorView(), view -> view instanceof Switch
            && hasText(view, activity.getString(R.string.own_transfer_summary_switch)));
    }

    private static void assertSummary(HistoryActivity activity, long deposits, long withdrawals) {
        assertTrue("expected summary deposits " + deposits + " and withdrawals " + withdrawals,
            summaryHas(activity, deposits, withdrawals));
    }

    private static boolean summaryHas(HistoryActivity activity, long deposits, long withdrawals) {
        return summaryAmount(activity, R.string.history_filter_deposits, deposits)
            && summaryAmount(activity, R.string.history_filter_withdrawals, withdrawals);
    }

    private static boolean summaryAmount(HistoryActivity activity, int label, long amount) {
        String expected = activity.getString(label) + " " + CurrencyHelper.amount(activity, amount);
        return find(activity.getWindow().getDecorView(), view -> view.getContentDescription() != null
            && expected.contentEquals(view.getContentDescription())) != null;
    }

    private static boolean hasText(View view, String text) {
        return view instanceof TextView && text.contentEquals(((TextView) view).getText());
    }

    private static View find(View view, Predicate<View> matches) {
        if (view == null || matches.test(view)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), matches);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void click(View view) {
        assertNotNull(view);
        assertTrue(view.performClick());
    }

    private void await(String stage, Predicate<HistoryActivity> ready) {
        long deadline = SystemClock.uptimeMillis() + 60_000;
        while (SystemClock.uptimeMillis() < deadline) {
            boolean[] found = {false};
            scenario.onActivity(activity -> found[0] = ready.test(activity));
            if (found[0]) return;
            SystemClock.sleep(25);
        }
        fail("Timed out waiting for " + stage);
    }
}
