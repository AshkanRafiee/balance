package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;
import android.util.JsonReader;
import android.util.JsonWriter;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.io.StringReader;
import java.io.StringWriter;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class OwnTransfersTest {
    private static final String BACKUP_PASSWORD = "own transfer fixture password";
    private static final long JANUARY = Instant.parse("2024-01-31T12:00:00Z").toEpochMilli();
    private static final long FEBRUARY = Instant.parse("2024-02-03T12:00:00Z").toEpochMilli();
    private static final long AMOUNT = 12_345L;

    private final Transaction debit = leg("Mellat", "1001", JANUARY, -AMOUNT, "debit");
    private final Transaction credit = leg("Melli", "2001", FEBRUARY, AMOUNT, "credit");
    private Context context;
    private File backup;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        clearData();
    }

    @After public void tearDown() {
        clearData();
        if (backup != null) backup.delete();
    }

    @Test public void candidatesAreExactAndDoNotAutomaticallyLinkLookalikes() throws Exception {
        Transaction nearer = leg("Mellat", "1002", JANUARY + 60_000L, AMOUNT, "nearer");
        Transaction sameAccount = leg("Mellat", debit.account, FEBRUARY, AMOUNT, "same-account");
        Transaction unknown = leg("Mellat", null, FEBRUARY, AMOUNT, "unknown-account");
        Transaction wrongSign = leg("Melli", "2001", FEBRUARY, -AMOUNT, "wrong-sign");
        Transaction wrongAmount = leg("Melli", "2001", FEBRUARY, AMOUNT + 1, "wrong-amount");
        Transaction cash = new Transaction(CashStore.KEY, "3001", FEBRUARY, AMOUNT,
            CashStore.SIGNATURE_PREFIX + "fixture");
        writeHistory(debit, credit, nearer, sameAccount, unknown, wrongSign, wrongAmount);

        assertTrue(OwnTransfers.isEligible(debit));
        assertTrue(OwnTransfers.isEligible(credit));
        assertTrue(OwnTransfers.isEligible(unknown));
        assertFalse(OwnTransfers.isEligible(cash));
        assertFalse(OwnTransfers.isEligible(leg("Melli", "2001", FEBRUARY, 0, "zero")));
        assertFalse(OwnTransfers.isEligible(
            leg("Melli", "2001", FEBRUARY, Long.MIN_VALUE, "min")));
        assertFalse(OwnTransfers.isEligible(
            new Transaction("Melli", "2001", FEBRUARY, AMOUNT, null)));
        assertTrue(OwnTransfers.Snapshot.EMPTY.isEmpty());
        assertNull(OwnTransfers.Snapshot.EMPTY.counterpart(debit));
        String revision = OwnTransfers.revision(context);

        List<Transaction> choices = OwnTransfers.candidates(context, debit);
        assertEquals(2, choices.size());
        assertEquals(nearer.sig, choices.get(0).sig);
        assertEquals(credit.sig, choices.get(1).sig);
        assertNull(OwnTransfers.link(context, debit, debit));
        assertNull(OwnTransfers.link(context, debit, sameAccount));
        assertNull(OwnTransfers.link(context, debit, unknown));
        assertNull(OwnTransfers.link(context, debit, wrongSign));
        assertNull(OwnTransfers.link(context, debit, wrongAmount));
        assertTrue(OwnTransfers.snapshot(context).isEmpty());
        assertEquals(revision, OwnTransfers.revision(context));
    }

    @Test public void crossBankLinksCanOmitAccountNumbersAndSurviveBackupMerge() throws Exception {
        Transaction outgoing = leg("Mellat", null, JANUARY, -AMOUNT, "bank-wide-out");
        Transaction incoming = leg("Melli", null, FEBRUARY, AMOUNT, "bank-wide-in");
        Transaction sameBank = leg("Mellat", null, FEBRUARY, AMOUNT, "same-bank-in");
        writeHistory(outgoing, incoming, sameBank);

        List<Transaction> choices = OwnTransfers.candidates(context, outgoing);
        assertEquals(1, choices.size());
        assertLeg(incoming, choices.get(0));
        assertTrue(OwnTransfers.snapshot(context).isEmpty());
        assertNull(OwnTransfers.link(context, outgoing, sameBank));
        assertNotNull(OwnTransfers.link(context, outgoing, incoming));
        assertPair(OwnTransfers.snapshot(context), outgoing, incoming);

        StringWriter encoded = new StringWriter();
        try (JsonWriter json = new JsonWriter(encoded)) {
            json.beginObject();
            OwnTransfers.writeBackup(context, json);
            json.endObject();
        }
        OwnTransfers.Link restored;
        try (JsonReader json = new JsonReader(new StringReader(encoded.toString()))) {
            json.beginObject();
            assertEquals("ownTransfers", json.nextName());
            json.beginArray();
            restored = OwnTransfers.readBackupLink(json);
            json.endArray();
            json.endObject();
        }
        clearData();
        writeHistory(outgoing, incoming);
        assertTrue(OwnTransfers.mergeBackup(context, Arrays.asList(restored)));
        assertPair(OwnTransfers.snapshot(context), outgoing, incoming);
    }

    @Test public void sameBankLinksRequireTwoDifferentRecognizedAccountNumbers() throws Exception {
        Transaction otherAccount = leg("Mellat", "1002", FEBRUARY, AMOUNT, "other-account");
        Transaction missingAccount = leg("Mellat", null, FEBRUARY, AMOUNT, "unknown-account");
        writeHistory(debit, otherAccount, missingAccount);
        assertNull(OwnTransfers.link(context, debit, missingAccount));
        assertNotNull(OwnTransfers.link(context, debit, otherAccount));
        assertPair(OwnTransfers.snapshot(context), debit, otherAccount);
    }

    @Test public void duplicateAndStaleLegsCannotBeLinked() throws Exception {
        String revision = OwnTransfers.revision(context);
        writeHistory(debit, credit, credit);
        assertTrue(OwnTransfers.candidates(context, debit).isEmpty());
        assertNull(OwnTransfers.link(context, debit, credit));

        writeHistory(debit, debit, credit);
        assertTrue(OwnTransfers.candidates(context, debit).isEmpty());
        assertNull(OwnTransfers.link(context, debit, credit));

        Transaction reparsed = new Transaction(credit.bank, credit.account, credit.date,
            credit.amount + 1, credit.sig, credit.content);
        writeHistory(debit, reparsed);
        assertTrue(OwnTransfers.candidates(context, credit).isEmpty());
        assertNull(OwnTransfers.link(context, debit, credit));
        writeHistory(debit);
        assertNull(OwnTransfers.link(context, debit, credit));
        assertTrue(OwnTransfers.snapshot(context).isEmpty());
        assertEquals(revision, OwnTransfers.revision(context));
    }

    @Test public void stalePairDoesNotAttachToLookalikeWithoutConfirmation() throws Exception {
        writeHistory(debit, credit);
        assertNotNull(OwnTransfers.link(context, debit, credit));
        Transaction lookalike = leg(credit.bank, credit.account, credit.date, credit.amount,
            "lookalike");
        writeHistory(debit, lookalike);

        assertTrue(OwnTransfers.snapshot(context).isEmpty());
        List<Transaction> choices = OwnTransfers.candidates(context, debit);
        assertEquals(1, choices.size());
        assertLeg(lookalike, choices.get(0));
        assertFalse(OwnTransfers.unlink(context, debit, credit));
        OwnTransfers.Undo undo = OwnTransfers.link(context, debit, lookalike);
        assertNotNull(undo);

        writeHistory(debit, credit, lookalike);
        OwnTransfers.Snapshot snapshot = OwnTransfers.snapshot(context);
        assertPair(snapshot, debit, lookalike);
        assertNull(snapshot.counterpart(credit));

        // The replacement goes missing before Undo is pressed. Restore the prior relationship,
        // then confirm that the undone one cannot reactivate when its row eventually reappears.
        writeHistory(debit);
        assertTrue(OwnTransfers.undo(context, undo));
        assertFalse(OwnTransfers.undo(context, undo));
        writeHistory(debit, credit, lookalike);
        assertPair(OwnTransfers.snapshot(context), debit, credit);
        assertNull(OwnTransfers.snapshot(context).counterpart(lookalike));
    }

    @Test public void savedContentMustStillMatchEvenIfAnEventSignatureSurvives() throws Exception {
        String signature = "e2:0123456789abcdef0123456789abcdef:d::" + credit.date;
        Transaction original = new Transaction(credit.bank, credit.account, credit.date,
            credit.amount, signature, credit.content);
        writeHistory(debit, original);
        assertNotNull(OwnTransfers.link(context, debit, original));
        assertPair(OwnTransfers.snapshot(context), debit, original);

        Transaction signatureOnly = new Transaction(credit.bank, credit.account, credit.date,
            credit.amount, signature);
        writeHistory(debit, signatureOnly);
        assertTrue(OwnTransfers.snapshot(context).isEmpty());
    }

    @Test public void delayedPairIsExclusiveAndCanBeUndoneAndLinkedAgain() throws Exception {
        Transaction anotherDebit = leg("Refah", "3001", JANUARY, -AMOUNT, "another-debit");
        Transaction anotherCredit = leg("Refah", "3001", FEBRUARY, AMOUNT, "another-credit");
        writeHistory(debit, credit, anotherDebit, anotherCredit);
        String before = OwnTransfers.revision(context);

        OwnTransfers.Undo original = OwnTransfers.link(context, debit, credit);
        assertNotNull(original);
        String linked = OwnTransfers.revision(context);
        assertNotEquals(before, linked);
        OwnTransfers.Snapshot snapshot = OwnTransfers.snapshot(context);
        assertFalse(snapshot.isEmpty());
        assertPair(snapshot, debit, credit);

        assertTrue(OwnTransfers.candidates(context, debit).isEmpty());
        assertTrue(OwnTransfers.candidates(context, anotherDebit).isEmpty());
        assertNull(OwnTransfers.link(context, debit, anotherCredit));
        assertNull(OwnTransfers.link(context, anotherDebit, credit));
        assertFalse(OwnTransfers.unlink(context, debit, anotherCredit));
        assertEquals(linked, OwnTransfers.revision(context));

        assertTrue(OwnTransfers.unlink(context, credit, debit));
        String unlinked = OwnTransfers.revision(context);
        assertNotEquals(linked, unlinked);
        assertFalse(OwnTransfers.unlink(context, credit, debit));
        assertEquals(unlinked, OwnTransfers.revision(context));
        assertTrue(OwnTransfers.snapshot(context).isEmpty());
        assertPair(snapshot, debit, credit);

        assertNotNull(OwnTransfers.link(context, anotherCredit, debit));
        assertFalse(OwnTransfers.undo(context, original));
        assertPair(OwnTransfers.snapshot(context), debit, anotherCredit);
        assertNull(OwnTransfers.snapshot(context).counterpart(credit));
    }

    @Test public void encryptedRoundTripRestoresPairWithTransactionsSelectionOnly() throws Exception {
        writeHistory(debit, credit);
        assertNotNull(OwnTransfers.link(context, debit, credit));
        Uri uri = createBackup();
        clearData();
        assertTrue(OwnTransfers.snapshot(context).isEmpty());

        // Both legs already exist in this case, so an unselected link could otherwise resolve.
        writeHistory(debit, credit);
        BackupManager.RestoreResult skipped = restore(uri, BackupManager.Section.NOTES);
        assertEquals(0, skipped.transactionsAdded);
        assertTrue(OwnTransfers.snapshot(context).isEmpty());
        BackupManager.RestoreResult linkOnly = restore(uri, BackupManager.Section.TRANSACTIONS);
        assertEquals(0, linkOnly.transactionsAdded);
        assertTrue(linkOnly.changed());
        assertPair(OwnTransfers.snapshot(context), debit, credit);

        clearData();
        BackupManager.RestoreResult restored = BackupV2Restore.restore(context, uri, BACKUP_PASSWORD,
            null, EnumSet.of(BackupManager.Section.TRANSACTIONS));
        assertEquals(2, restored.transactionsAdded);
        assertPair(OwnTransfers.snapshot(context), debit, credit);
        String revision = OwnTransfers.revision(context);
        assertFalse(restore(uri, BackupManager.Section.TRANSACTIONS).changed());
        assertEquals(revision, OwnTransfers.revision(context));

        assertTrue(OwnTransfers.unlink(context, debit, credit));
        assertFalse(restore(uri, BackupManager.Section.TRANSACTIONS).changed());
        assertTrue(OwnTransfers.snapshot(context).isEmpty());
    }

    @Test public void restoreSkipsConflictingAndIncompletePairsButKeepsIndependentPair()
            throws Exception {
        Transaction partialDebit = leg("Mellat", "1001", JANUARY, -100, "partial-debit");
        Transaction partialCredit = leg("Melli", "2001", FEBRUARY, 100, "partial-credit");
        Transaction freeDebit = leg("Mellat", "1001", JANUARY, -200, "free-debit");
        Transaction freeCredit = leg("Melli", "2001", FEBRUARY, 200, "free-credit");
        writeHistory(debit, credit, partialDebit, partialCredit, freeDebit, freeCredit);
        assertNotNull(OwnTransfers.link(context, debit, credit));
        assertNotNull(OwnTransfers.link(context, partialDebit, partialCredit));
        assertNotNull(OwnTransfers.link(context, freeDebit, freeCredit));
        Uri uri = createBackup();
        clearData();

        Transaction localCredit = leg("Refah", "3001", FEBRUARY, AMOUNT, "local-credit");
        // Restore keeps the local parse of this SMS, whose amount no longer matches the debit.
        Transaction reparsed = new Transaction(partialCredit.bank, partialCredit.account,
            partialCredit.date, partialCredit.amount + 1, partialCredit.sig, partialCredit.content);
        writeHistory(debit, localCredit, reparsed);
        assertNotNull(OwnTransfers.link(context, debit, localCredit));

        BackupManager.RestoreResult restored = restore(uri, BackupManager.Section.TRANSACTIONS);
        assertEquals(4, restored.transactionsAdded);
        OwnTransfers.Snapshot snapshot = OwnTransfers.snapshot(context);
        assertPair(snapshot, debit, localCredit);
        assertPair(snapshot, freeDebit, freeCredit);
        assertNull(snapshot.counterpart(credit));
        assertNull(snapshot.counterpart(partialDebit));
        assertNull(snapshot.counterpart(reparsed));
    }

    private void clearData() {
        DataGeneration.clearForTests(context);
        BalanceData.reset(context, true);
    }

    private Uri createBackup() throws Exception {
        backup = File.createTempFile("own-transfer-", ".bak", context.getCacheDir());
        Uri uri = Uri.fromFile(backup);
        BackupManager.createFramed(context, uri, BACKUP_PASSWORD);
        return uri;
    }

    private BackupManager.RestoreResult restore(Uri uri, BackupManager.Section section)
            throws Exception {
        return BackupManager.restore(context, uri, BACKUP_PASSWORD, null, EnumSet.of(section));
    }

    private void writeHistory(Transaction... transactions) throws Exception {
        TransactionStore.replace(context, Arrays.asList(transactions));
    }

    private static Transaction leg(String bank, String account, long date, long amount, String id) {
        return new Transaction(bank, account, date, amount, "sig-" + id, "body-" + id);
    }

    private static void assertPair(OwnTransfers.Snapshot snapshot, Transaction first,
            Transaction second) {
        assertLeg(second, snapshot.counterpart(first));
        assertLeg(first, snapshot.counterpart(second));
    }

    private static void assertLeg(Transaction expected, Transaction actual) {
        assertNotNull(actual);
        assertEquals(expected.bank, actual.bank);
        assertEquals(expected.account, actual.account);
        assertEquals(expected.date, actual.date);
        assertEquals(expected.amount, actual.amount);
        assertEquals(expected.sig, actual.sig);
        assertEquals(expected.content, actual.content);
    }
}
