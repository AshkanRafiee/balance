package com.ashkanrafiee.balance;

import static com.ashkanrafiee.balance.TransferReview.Status.CONFIRMED;
import static com.ashkanrafiee.balance.TransferReview.Status.REJECTED;
import static org.junit.Assert.*;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.EnumSet;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class TransferDecisionBackupTest {
    private static final String PASSWORD = "transfer backup fixture";
    private static final String KEY = BalanceData.KEY_DETECT_INTERNAL_TRANSFERS;
    private static final long T = 1_700_000_000_000L;
    private final Transaction sent = new Transaction("Mellat", "111", T, -12_345_678L, "sent");
    private final Transaction late = new Transaction("Saman", "222", T + 8 * 3600_000L,
        12_345_678L, "late");
    private final Transaction debit = new Transaction("Mellat", "111", T + 60_000L,
        -10_009_000L, "debit");
    private final Transaction credit = new Transaction("Saman", "222", T + 80_000L,
        10_000_000L, "credit");
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final SharedPreferences prefs = context.getSharedPreferences(
        BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
    private final File file = new File(context.getCacheDir(), "transfer-decisions.bin");
    private final Uri backup = Uri.fromFile(file);
    private Boolean original;

    @Before public void setUp() {
        original = prefs.contains(KEY) ? BalanceData.getDetectInternalTransfers(context) : null;
        DataGeneration.clearForTests(context);
        BalanceData.reset(context, true);
        BalanceData.setDetectInternalTransfers(context, true);
    }

    @After public void tearDown() {
        file.delete();
        BalanceData.reset(context, true);
        DataGeneration.clearForTests(context);
        if (original == null) prefs.edit().remove(KEY).apply();
        else BalanceData.setDetectInternalTransfers(context, original);
    }

    private void saveAndReset(Transaction... rows) throws Exception {
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(rows)));
        BackupManager.createFramed(context, backup, PASSWORD);
        BalanceData.reset(context, true);
        assertTrue(MetadataStore.transferDecisions(context).isEmpty());
    }

    private void assertHistory(int count, long deposits, long withdrawals, String... banks)
            throws Exception {
        HistoryReader.Request request = new HistoryReader.Request(false, 1, Arrays.asList(banks),
            null, HistoryActivity.Filter.ALL, "", null, null, 0, 0);
        try (HistoryReader.Result result = HistoryReader.summaryWithResiduals(context, request)) {
            assertEquals(count, result.movementCount);
            assertEquals(BigInteger.valueOf(deposits), result.totalDeposits);
            assertEquals(BigInteger.valueOf(withdrawals), result.totalWithdrawals);
        }
    }

    @Test public void transactionRestoreCountsRejectedPairAndExcludesConfirmedPrincipal()
            throws Exception {
        TransferDecisions.set(context, late, sent, CONFIRMED);
        TransferDecisions.set(context, debit, credit, REJECTED);
        saveAndReset(sent, debit, credit, late);
        BackupManager.restore(context, backup, PASSWORD, null,
            EnumSet.of(BackupManager.Section.TRANSACTIONS));
        TransferDecisions choices = TransferDecisions.load(context);
        assertEquals(CONFIRMED, choices.get(sent, late));
        assertEquals(REJECTED, choices.get(credit, debit));
        assertHistory(4, credit.amount, debit.amount, "Mellat", "Saman");
        assertHistory(2, 0, debit.amount, "Mellat");
        assertHistory(2, credit.amount, 0, "Saman");
    }

    @Test public void notesOnlySkipsChoicesAndFullRestoreKeepsLocalConflict() throws Exception {
        TransferDecisions.set(context, sent, late, CONFIRMED);
        TransferDecisions.set(context, debit, credit, REJECTED);
        saveAndReset(sent, debit, credit, late);
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(sent, debit, credit, late)));
        BackupManager.restore(context, backup, PASSWORD, null, EnumSet.of(BackupManager.Section.NOTES));
        assertTrue(MetadataStore.transferDecisions(context).isEmpty());
        TransferDecisions.set(context, sent, late, REJECTED);
        BackupManager.restore(context, backup, PASSWORD);
        TransferDecisions choices = TransferDecisions.load(context);
        assertEquals(REJECTED, choices.get(sent, late));
        assertEquals(REJECTED, choices.get(debit, credit));
        assertHistory(4, late.amount + credit.amount, sent.amount + debit.amount, "Mellat", "Saman");
    }

    @Test public void rejectionSurvivesConfirmationWithAnotherPartnerAndRepeatedRestore() throws Exception {
        Transaction other = new Transaction("Saman", "333", T + 1_000L, late.amount, "other");
        TransferDecisions.set(context, sent, late, REJECTED);
        TransferDecisions.set(context, sent, other, CONFIRMED);
        saveAndReset(sent, other, late);
        BackupManager.restore(context, backup, PASSWORD);
        BackupManager.restore(context, backup, PASSWORD);
        TransferDecisions choices = TransferDecisions.load(context);
        assertEquals(REJECTED, choices.get(sent, late));
        assertEquals(CONFIRMED, choices.get(sent, other));
        assertHistory(3, late.amount, 0, "Mellat", "Saman");
    }

    @Test public void restoreRecalculatesAutomaticAndPossibleMatches() throws Exception {
        saveAndReset(sent, debit, credit, late);
        BackupManager.restore(context, backup, PASSWORD);
        assertTrue(MetadataStore.transferDecisions(context).isEmpty());
        try (MetadataStore.LookupSession metadata = MetadataStore.LookupSession.open(context)) {
            OwnTransfers.read(context, 1, metadata, null, row -> assertEquals(
                row.amount == sent.amount || row.amount == late.amount
                    ? TransferReview.Status.POSSIBLE : TransferReview.Status.AUTOMATIC,
                row.transferReview.status()));
        }
        assertHistory(4, late.amount, sent.amount - 9_000L, "Mellat", "Saman");
    }

    @Test public void duplicateIncomingIdentityStaysAmbiguousAfterDeduplication() throws Exception {
        writeFixture(new JSONArray().put(new JSONArray().put(identity(sent)).put(identity(late))
            .put("CONFIRMED")), sent, late, late);
        BackupManager.restore(context, backup, PASSWORD);
        assertFalse(TransferDecisions.load(context).hasDecision(sent));
    }

    @Test public void localPartnerCannotFillMissingBackupIdentity() throws Exception {
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(late)));
        writeFixture(new JSONArray().put(new JSONArray().put(identity(sent)).put(identity(late))
            .put("CONFIRMED")), sent);
        BackupManager.restore(context, backup, PASSWORD);
        assertFalse(TransferDecisions.load(context).hasDecision(sent));
        assertHistory(2, late.amount, sent.amount, "Mellat", "Saman");
    }

    @Test public void duplicateLocalPartnerCannotReceiveIncomingChoice() throws Exception {
        TransferDecisions.set(context, sent, late, CONFIRMED);
        saveAndReset(sent, late);
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(late, late)));
        BackupManager.restore(context, backup, PASSWORD);
        assertFalse(TransferDecisions.load(context).hasDecision(sent));
        assertHistory(3, 2 * late.amount, sent.amount, "Mellat", "Saman");
    }

    private void writeFixture(JSONArray decisions, Transaction... rows) throws Exception {
        JSONArray transactions = new JSONArray();
        for (Transaction row : rows) transactions.put(BalanceData.transactionJson(row));
        JSONObject metadata = new JSONObject("{\"notes\":[],\"reasons\":[],\"channels\":[],\"tags\":[]}");
        if (decisions != null) metadata.put("transferDecisions", decisions);
        String payload = new JSONObject().put("schema", 2).put("balances", new JSONArray())
            .put("transactions", transactions).put("metadata", metadata)
            .put("commitments", new JSONArray()).toString();
        try (FileOutputStream output = new FileOutputStream(file)) {
            BackupFrames.write((OutputStream plaintext) ->
                plaintext.write(payload.getBytes(StandardCharsets.UTF_8)), output, PASSWORD.toCharArray());
        }
    }

    private static JSONArray identity(Transaction t) {
        return new JSONArray().put(t.bank).put(t.account).put(t.date).put(t.amount).put(t.sig);
    }

    @Test public void automaticStatusRejectsWholeBackupBeforePublishing() throws Exception {
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(sent, late)));
        TransferDecisions.set(context, sent, late, CONFIRMED);
        writeFixture(new JSONArray().put(new JSONArray().put(identity(debit)).put(identity(credit))
            .put("AUTOMATIC")), debit, credit);
        try {
            BackupManager.restore(context, backup, PASSWORD);
            fail("Only manual decisions can be restored");
        } catch (Exception expected) {
            assertEquals(2, BalanceData.readTransactions(context).size());
            assertEquals(CONFIRMED, TransferDecisions.load(context).get(sent, late));
            assertFalse(TransferDecisions.load(context).hasDecision(debit));
        }
    }

    @Test public void olderFramedBackupWithoutChoicesPreservesLocalDecision() throws Exception {
        assertTrue(BalanceData.writeTransactions(context, Arrays.asList(sent, late)));
        TransferDecisions.set(context, sent, late, CONFIRMED);
        writeFixture(null, debit);
        assertEquals(1, BackupManager.restore(context, backup, PASSWORD).transactionsAdded);
        assertEquals(CONFIRMED, TransferDecisions.load(context).get(sent, late));
        assertHistory(3, 0, debit.amount, "Mellat", "Saman");
    }
}
