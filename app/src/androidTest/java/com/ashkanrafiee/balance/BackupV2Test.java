package com.ashkanrafiee.balance;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Integration coverage for authenticated framed restore and its isolated merge generation. */
@RunWith(AndroidJUnit4.class)
public class BackupV2Test {
    private static final String PASSWORD = "correct horse battery staple";
    private static final long DAY = 86_400_000L;
    private static final long T = 1_700_000_000_000L;
    private static final String BLU_BALANCE_RETRY = "blu_balance_repair_retry";
    private static final String BLU_HISTORY_RETRY = "blu_history_repair_retry";

    private Context context;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        DataGeneration.clearForTests(context);
        BalanceData.reset(context, true);
    }

    @After public void tearDown() {
        BalanceData.reset(context, true);
        DataGeneration.clearForTests(context);
    }

    @Test public void roundTrip_preservesEveryFieldAndLargeIndividualMetadataValues()
            throws Exception {
        LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
        balances.put("Mellat|1110000222", new Bank("Mellat", -12_345L, T + 3_000,
            "bank-sender", "1110000222"));
        BalanceData.write(context, balances);

        Transaction transaction = new Transaction("Mellat", "1110000222", T + 4_000,
            -500_000L, 1_234_567_890L, "signature", "content-digest");
        BalanceData.writeTransactions(context, Collections.singletonList(transaction));
        String key = BalanceData.noteKey(transaction);
        String largeNote = repeated('n', 70_000);
        String largeTag = repeated('t', 70_000);
        BalanceData.setNote(context, transaction, largeNote);
        BalanceData.mergeReasons(context, Collections.singletonMap(key, "bank reason"));
        BalanceData.mergeChannels(context, Collections.singletonMap(key, "mobile channel"));
        BalanceData.mergeMerchants(context, Collections.singletonMap(key, "merchant from authorization"));
        BalanceData.setTags(context, transaction, Arrays.asList("first tag", largeTag));

        List<Long> paid = Arrays.asList(T + DAY, T + 2 * DAY);
        List<Long> unpaid = Collections.singletonList(T + 3 * DAY);
        Commitment recurring = new Commitment("rent-id", "Monthly rent", -1_000L,
            Commitment.MONTHLY, T, T + 120 * DAY, false, paid, T + DAY, unpaid, true,
            3_600_000L);
        recurring = stableFixture(recurring);
        Commitment once = new Commitment("once-id", "One-time bill", 99L, Commitment.ONCE,
            T, null, true, Collections.emptyList(), 0, Collections.emptyList(), false, 0);
        BalanceData.writeCommitments(context, Arrays.asList(recurring, once));

        File backup = file("v2-roundtrip.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);

        BackupManager.RestoreResult result = BackupManager.restore(context,
            Uri.fromFile(backup), PASSWORD);
        assertEquals(1, result.added);
        assertEquals(1, result.transactionsAdded);
        assertEquals(2, result.commitmentsAdded);

        Bank restoredBank = BalanceData.read(context).get("Mellat|1110000222");
        assertNotNull(restoredBank);
        assertEquals("Mellat", restoredBank.name);
        assertEquals("1110000222", restoredBank.account);
        assertEquals(-12_345L, restoredBank.amount);
        assertEquals(T + 3_000, restoredBank.date);
        assertEquals("bank-sender", restoredBank.sender);

        Transaction restoredTransaction = BalanceData.readTransactions(context).get(0);
        assertEquals("1110000222", restoredTransaction.account);
        assertEquals(-500_000L, restoredTransaction.amount);
        assertEquals(Long.valueOf(1_234_567_890L), restoredTransaction.balance);
        assertEquals("signature", restoredTransaction.sig);
        assertEquals("content-digest", restoredTransaction.content);
        assertEquals(largeNote, BalanceData.getNote(context, restoredTransaction));
        assertEquals("bank reason", BalanceData.readReasons(context).get(key));
        assertEquals("mobile channel", BalanceData.readChannels(context).get(key));
        assertEquals("merchant from authorization", BalanceData.readMerchants(context).get(key));
        assertEquals(Arrays.asList("first tag", largeTag),
            BalanceData.getTags(context, restoredTransaction));

        List<Commitment> commitments = BalanceData.readCommitments(context);
        assertEquals(2, commitments.size());
        Commitment restoredRecurring = commitments.get(0);
        assertEquals("rent-id", restoredRecurring.id);
        assertEquals("Monthly rent", restoredRecurring.name);
        assertEquals(-1_000L, restoredRecurring.amount);
        assertEquals(Commitment.MONTHLY, restoredRecurring.frequency);
        assertEquals(T, restoredRecurring.start);
        assertEquals(Long.valueOf(T + 120 * DAY), restoredRecurring.end);
        assertTrue(restoredRecurring.remind);
        assertEquals(3_600_000L, restoredRecurring.remindBeforeMs);
        assertEquals(T + DAY, restoredRecurring.legacyPaidThrough);
        assertTrue(restoredRecurring.paid.contains(T + 2 * DAY));
        assertTrue(restoredRecurring.unpaid.contains(T + 3 * DAY));
        assertTrue(commitments.get(1).done);
    }

    @Test public void newFramedPayloadCarriesNumericProducerVersionCode() throws Exception {
        File backup = file("v2-versioned-payload.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);

        try (java.io.FileInputStream raw = new java.io.FileInputStream(backup);
                BackupFrames.AuthenticatedInputStream decrypted = BackupFrames.openInputStream(raw,
                    PASSWORD.toCharArray());
                java.io.InputStreamReader reader = new java.io.InputStreamReader(decrypted,
                    StandardCharsets.UTF_8)) {
            org.json.JSONObject payload = new org.json.JSONObject(
                readAll(reader));
            assertEquals(BackupManager.appVersionCode(context),
                payload.getInt("appVersionCode"));
        }
    }

    @Test public void roundTrip_residualNoteKeepsItsBracketThroughASubsequentReset()
            throws Exception {
        Residual gap = saveResidualNote("cash withdrawal");
        File backup = file("v2-residual-note.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertEquals(2, BalanceData.readTransactions(context).size());
        assertResidualNote(gap, "cash withdrawal");

        // A reset must not remove the context needed to carry this note onto an exact late SMS.
        BalanceData.reset(context, false);
        assertTrue(BalanceData.readTransactions(context).isEmpty());
        assertResidualNote(gap, "cash withdrawal");
    }

    @Test public void roundTrip_backupAfterKeepNotesReset_preservesBracketWithoutTransactions()
            throws Exception {
        Residual gap = saveResidualNote("saved before reset");
        BalanceData.reset(context, false);
        assertTrue(BalanceData.readTransactions(context).isEmpty());
        File backup = file("v2-residual-note-after-reset.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertTrue("provenance must not invent transaction rows",
            BalanceData.readTransactions(context).isEmpty());
        assertResidualNote(gap, "saved before reset");
    }

    @Test public void restore_notesOnlyIncludesResidualBracketWithoutImportingTransactions()
            throws Exception {
        Residual gap = saveResidualNote("notes only");
        File backup = file("v2-residual-note-only.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD, null,
            java.util.EnumSet.of(BackupManager.Section.NOTES));

        assertTrue(BalanceData.readTransactions(context).isEmpty());
        assertResidualNote(gap, "notes only");
    }

    @Test public void restore_withoutNotesDoesNotImportResidualBracket() throws Exception {
        Residual gap = saveResidualNote("not selected");
        File backup = file("v2-residual-note-unselected.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);
        Residual local = new Residual("Mellat", "other-account", T, T + 3_000, -7L, 1);
        BalanceData.setNote(context, local, "local note");

        java.util.EnumSet<BackupManager.Section> selection = BackupManager.allSections();
        selection.remove(BackupManager.Section.NOTES);
        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD, null, selection);

        assertNull(BalanceData.getNote(context, gap));
        assertFalse(BalanceData.readResidualNoteProvenance(context).containsKey(gap.noteKey()));
        assertResidualNote(local, "local note");
    }

    @Test public void restore_residualNoteAndBracketKeepLocalValues() throws Exception {
        Residual incoming = saveResidualNote("backup note");
        File backup = file("v2-residual-note-local-first.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);
        Residual local = new Residual(incoming.bank, incoming.account, incoming.fromDate,
            incoming.toDate, -700L, 3);
        assertEquals(incoming.noteKey(), local.noteKey());
        BalanceData.setNote(context, local, "local note");

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);

        assertResidualNote(local, "local note");
    }

    @Test public void restore_isUncappedForCommitmentsAndSettlementEvents() throws Exception {
        List<Commitment> source = new ArrayList<>();
        for (int i = 0; i < 501; i++) {
            List<Long> paid = new ArrayList<>();
            for (int j = 0; j < 5; j++) paid.add(T + i * 10 * DAY + j * DAY + 1);
            source.add(new Commitment("large-" + i, "Definition " + i, -1L,
                Commitment.DAILY, T + i * 10 * DAY, null, false, paid, 0,
                Collections.emptyList(), false, 0));
        }
        BalanceData.writeCommitments(context, source);
        File backup = file("v2-large.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);

        BackupManager.RestoreResult result = BackupManager.restore(context,
            Uri.fromFile(backup), PASSWORD);
        assertEquals(501, result.commitmentsAdded);
        assertEquals(501, BalanceData.readCommitments(context).size());

        final long[] settlements = {0};
        CommitmentStore.forEachDefinition(context, definition ->
            CommitmentStore.forEachSettlement(context, definition.id, 256,
                settlement -> settlements[0]++));
        assertEquals(2_505L, settlements[0]);
    }

    @Test public void restore_remapsAllMetadataKindsThroughIncomingTransactionAliases()
            throws Exception {
        // The backup row has the legacy identity key. The local row is the same movement after a
        // parser revision added a content digest, so TransactionStore reports a metadata alias.
        Transaction backupTransaction = new Transaction("AliasBank", "account", T + 10,
            -42L, null, null, null);
        BalanceData.writeTransactions(context, Collections.singletonList(backupTransaction));
        String incomingKey = BalanceData.noteKey(backupTransaction);
        BalanceData.setNote(context, backupTransaction, "backup note");
        BalanceData.mergeReasons(context, Collections.singletonMap(incomingKey, "backup reason"));
        BalanceData.mergeChannels(context, Collections.singletonMap(incomingKey, "backup channel"));
        BalanceData.mergeMerchants(context,
            Collections.singletonMap(incomingKey, "backup merchant"));
        BalanceData.setTags(context, backupTransaction, Collections.singletonList("backup tag"));
        File backup = file("v2-alias.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);

        BalanceData.reset(context, true);
        Transaction localTransaction = new Transaction("AliasBank", "account", T + 10,
            -42L, null, null, "new-content-digest");
        BalanceData.writeTransactions(context, Collections.singletonList(localTransaction));
        String localKey = BalanceData.noteKey(localTransaction);
        BalanceData.setNote(context, localTransaction, "local note");
        BalanceData.mergeReasons(context, Collections.singletonMap(localKey, "local reason"));
        BalanceData.mergeChannels(context, Collections.singletonMap(localKey, "local channel"));
        BalanceData.mergeMerchants(context,
            Collections.singletonMap(localKey, "local merchant"));
        BalanceData.setTags(context, localTransaction, Collections.singletonList("local tag"));

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertEquals("local note", BalanceData.getNote(context, localTransaction));
        assertEquals("local reason", BalanceData.readReasons(context).get(localKey));
        assertEquals("local channel", BalanceData.readChannels(context).get(localKey));
        assertEquals("local merchant", BalanceData.readMerchants(context).get(localKey));
        assertEquals(Arrays.asList("local tag", "backup tag"),
            BalanceData.getTags(context, localTransaction));
        assertFalse(BalanceData.readNotes(context).containsKey(incomingKey));
        assertFalse(BalanceData.readReasons(context).containsKey(incomingKey));
        assertFalse(BalanceData.readChannels(context).containsKey(incomingKey));
        assertFalse(BalanceData.readMerchants(context).containsKey(incomingKey));
    }

    @Test public void restore_matchesDatedCopiesUsingSourcesWithoutImportingUnselectedMessages()
            throws Exception {
        String body = "123.456.78901234.5\n-100\n08/07_18:59\nمانده: 900";
        long date = MessageDate.eventTime(body, T, BankRules.calendar("Pasargad"));
        Transaction incoming = BalanceData.parseMovement("Wepod", "WEPOD", body, date, false, 0);
        assertTrue(incoming.sig.contains(":d:"));
        assertTrue(BalanceData.writeTransactions(context, Collections.singletonList(incoming)));
        BalanceData.setNote(context, incoming, "from backup");
        SourceStore.capture(context, "WEPOD", body, T, 1);
        Uri backup = Uri.fromFile(file("wepod-copy.bin"));
        BackupManager.createFramed(context, backup, PASSWORD);
        BalanceData.reset(context, true);
        Transaction local = BalanceData.parseMovement("Pasargad", "B.PASARGAD", body, date, false, 0);
        assertTrue(BalanceData.writeTransactions(context, Collections.singletonList(local)));
        SourceStore.capture(context, "B.PASARGAD", body, T + 1, 1);
        BackupManager.restore(context, backup, PASSWORD, null, EnumSet.of(BackupManager.Section.NOTES));
        assertEquals(1, SourceStore.sourceCount(context));
        assertEquals("from backup", BalanceData.getNote(context, local));
        assertEquals(0, BackupManager.restore(context, backup, PASSWORD).transactionsAdded);
        assertEquals(1, BalanceData.readTransactions(context).size());
        assertEquals(2, SourceStore.sourceCount(context));
    }

    @Test public void restore_wepodNotesFollowLocalAliasesBeforeHistoryIsSelected()
            throws Exception {
        Transaction local = new Transaction("Pasargad", "123", T, -42, null, "local", null);
        BalanceData.writeTransactions(context, Collections.singletonList(local));
        Residual old = new Residual("Wepod", "123", T, T + 10, 15, 1);
        Residual gap = new Residual("Pasargad", "123", T, T + 10, 15, 1);
        File backup = file("v2-wepod.bin");
        writePayload(backup, "{\"schema\":2,\"balances\":[],\"transactions\":["
            + "{\"bank\":\"Wepod\",\"account\":\"123\",\"date\":" + T + ",\"amount\":-42},"
            + "{\"bank\":\"Wepod\",\"account\":\"456\",\"date\":" + T + ",\"amount\":10}],"
            + "\"metadata\":{\"notes\":["
            + "{\"key\":\"Wepod|" + T + "|-42|123\",\"text\":\"matched\"},"
            + "{\"key\":\"Wepod|" + T + "|20|789\",\"text\":\"orphan\"},"
            + "{\"key\":\"" + old.noteKey() + "\",\"text\":\"gap\"}],"
            + "\"tags\":[{\"key\":\"Wepod|" + T + "|-42|123\",\"tags\":[\"saved\"]}],"
            + "\"reasons\":[],\"channels\":[]},\"residualNoteProvenance\":["
            + "{\"key\":\"" + old.noteKey() + "\",\"bank\":\"Wepod\",\"account\":\"123\","
            + "\"from\":" + T + ",\"to\":" + (T + 10) + ",\"amount\":15,\"movements\":1}],"
            + "\"commitments\":[]}");

        Uri uri = Uri.fromFile(backup);
        BackupManager.restore(context, uri, PASSWORD, null, EnumSet.of(BackupManager.Section.NOTES));
        assertEquals(1, BalanceData.readTransactions(context).size());
        assertEquals("matched", BalanceData.getNote(context, local));
        assertEquals("orphan", BalanceData.readNotes(context).get("Pasargad|" + T + "|20|789"));
        assertResidualNote(gap, "gap");
        assertTrue(BalanceData.getTags(context, local).isEmpty());

        BalanceData.setNote(context, local, "local edit");
        assertEquals(1, BackupManager.restore(context, uri, PASSWORD).transactionsAdded);
        assertEquals(0, BackupManager.restore(context, uri, PASSWORD).transactionsAdded);
        List<Transaction> transactions = BalanceData.readTransactions(context);
        assertEquals(2, transactions.size());
        for (Transaction transaction : transactions) assertEquals("Pasargad", transaction.bank);
        assertEquals("local edit", BalanceData.getNote(context, local));
        assertEquals(Collections.singletonList("saved"), BalanceData.getTags(context, local));
        assertResidualNote(gap, "gap");
    }

    @Test public void restore_metadataOnlyRemapsParserAliasWithoutImportingTransaction()
            throws Exception {
        Transaction backupTransaction = new Transaction("AliasBank", "account", T + 10,
            -42L, null, null, null);
        BalanceData.writeTransactions(context, Collections.singletonList(backupTransaction));
        String incomingKey = BalanceData.noteKey(backupTransaction);
        BalanceData.setNote(context, backupTransaction, "backup note");
        BalanceData.mergeMerchants(context, Collections.singletonMap(incomingKey,
            "backup merchant"));
        File backup = file("v2-metadata-alias.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);

        BalanceData.reset(context, true);
        Transaction localTransaction = new Transaction("AliasBank", "account", T + 10,
            -42L, null, null, "new-content-digest");
        BalanceData.writeTransactions(context, Collections.singletonList(localTransaction));
        String localKey = BalanceData.noteKey(localTransaction);

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD, null,
            java.util.EnumSet.of(BackupManager.Section.NOTES, BackupManager.Section.MERCHANTS));

        assertEquals(1, BalanceData.readTransactions(context).size());
        assertEquals("backup note", BalanceData.getNote(context, localTransaction));
        assertEquals("backup merchant", BalanceData.readMerchants(context).get(localKey));
        assertFalse(BalanceData.readNotes(context).containsKey(incomingKey));
        assertFalse(BalanceData.readMerchants(context).containsKey(incomingKey));
    }

    @Test public void restore_unionsSettlementEventsAndPreservesLocalExplicitConflict()
            throws Exception {
        long first = T + DAY;
        long second = T + 2 * DAY;
        long third = T + 3 * DAY;
        long fourth = T + 4 * DAY;
        String id = "settlement-union";
        Commitment backupDefinition = new Commitment(id, "Union", -5L, Commitment.DAILY, T,
            null, false, Arrays.asList(first, second), 0,
            Collections.singletonList(third), false, 0);
        backupDefinition = stableFixture(backupDefinition);
        BalanceData.writeCommitments(context, Collections.singletonList(backupDefinition));
        File backup = file("v2-settlement-union.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);

        BalanceData.reset(context, true);
        Commitment localDefinition = new Commitment(id, "Local definition", -5L,
            Commitment.DAILY, T, null, false, Collections.singletonList(fourth), 0,
            Collections.singletonList(first), false, 0);
        localDefinition = stableFixture(localDefinition);
        BalanceData.writeCommitments(context, Collections.singletonList(localDefinition));

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertFalse(CommitmentStore.isSettled(context, id, first));
        assertTrue(CommitmentStore.isSettled(context, id, second));
        assertFalse(CommitmentStore.isSettled(context, id, third));
        assertTrue(CommitmentStore.isSettled(context, id, fourth));
        assertEquals("Local definition", CommitmentStore.get(context, id).name);
    }

    /** Exact event-merge fixtures are already-migrated records, not legacy civil-day inputs. */
    private static Commitment stableFixture(Commitment c) {
        return c.withSchedule(CommitmentSchedule.capture(c, CalendarSystem.GREGORIAN,
            java.time.ZoneId.systemDefault()));
    }

    @Test public void sources_roundTripThroughFramedBackup() throws Exception {
        SourceStore.Source source = SourceStore.capture(context, "Refah", "source body", T, 7);
        assertNotNull(source);
        Transaction observed = new Transaction("Refah", "account", T + 1, -100L, 900L,
            "observed-sig", "observed-content");
        assertTrue(SourceStore.observeTransaction(context, source, 7, observed));
        assertTrue(SourceStore.observeBalance(context, source, 7, "Refah", "account", T + 1, 900L));

        assertEquals(1L, SourceStore.sourceCount(context));
        File backup = file("v2-sources.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        try (java.io.FileInputStream raw = new java.io.FileInputStream(backup);
                BackupFrames.AuthenticatedInputStream decrypted = BackupFrames.openInputStream(raw,
                    PASSWORD.toCharArray());
                java.io.ByteArrayOutputStream plain = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = decrypted.read(buffer)) != -1) plain.write(buffer, 0, count);
            String json = plain.toString("UTF-8");
            assertTrue("framed backup must carry sources, got: "
                + json.substring(0, Math.min(400, json.length())), json.contains("\"sources\""));
            org.json.JSONObject payload = new org.json.JSONObject(json);
            assertEquals("backup must carry the captured source",
                1, payload.getJSONArray("sources").length());
        }
        BalanceData.reset(context, true);
        assertEquals(0L, SourceStore.sourceCount(context));

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertEquals(1L, SourceStore.sourceCount(context));
        final int[] transactions = {0};
        SourceStore.forEachTransaction(context, 256, observation -> transactions[0]++);
        assertEquals(1, transactions[0]);
        final int[] balances = {0};
        SourceStore.forEachBalance(context, 256, observation -> balances[0]++);
        assertEquals(1, balances[0]);
        assertBluRepairRequests(false, false);
    }

    @Test public void restore_bluRowsRequestARecheckOnlyForChangedSelectedData() throws Exception {
        LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
        balances.put("Blu", new Bank("Blu", 2L, T, "300087641"));
        BalanceData.write(context, balances);
        Transaction transaction = new Transaction("Blu", null, T, -98L, 2L,
            "old-blu-signature", "old-blu-content");
        BalanceData.writeTransactions(context, Collections.singletonList(transaction));
        BalanceData.setNote(context, transaction, "backup note");
        Uri backup = Uri.fromFile(file("v2-blu-selected.bin"));
        BackupManager.createFramed(context, backup, PASSWORD);
        BalanceData.reset(context, true);

        BackupManager.restore(context, backup, PASSWORD, null,
            EnumSet.of(BackupManager.Section.NOTES));
        assertEquals("backup note", BalanceData.getNote(context, transaction));
        assertBluRepairRequests(false, false);

        assertEquals(1, BackupManager.restore(context, backup, PASSWORD, null,
            EnumSet.of(BackupManager.Section.BALANCES)).added);
        assertBluRepairRequests(true, false);

        assertEquals(1, BackupManager.restore(context, backup, PASSWORD, null,
            EnumSet.of(BackupManager.Section.TRANSACTIONS)).transactionsAdded);
        assertBluRepairRequests(true, true);
        assertEquals("backup note", BalanceData.getNote(context, transaction));

        // Simulate the scanner consuming both requests before restoring the same rows again.
        assertTrue(DataGeneration.dataPrefs(context).edit()
            .remove(BLU_BALANCE_RETRY).remove(BLU_HISTORY_RETRY).commit());
        BackupManager.restore(context, backup, PASSWORD);
        assertBluRepairRequests(false, false);
    }

    @Test public void restore_bluSourcePublishesRepairRequestsWithTheGeneration() throws Exception {
        assertNotNull(SourceStore.capture(context, "300087641", "retained Blu message", T, 7));
        Uri backup = Uri.fromFile(file("v2-blu-sources.bin"));
        BackupManager.createFramed(context, backup, PASSWORD);
        BalanceData.reset(context, true);
        List<String> generations = DataGeneration.generationNamesForTests(context);
        EnumSet<BackupManager.Section> sources = EnumSet.of(BackupManager.Section.SOURCES);

        BackupV2Restore.setPublishHookForTests(point -> {
            if (point == DataGeneration.PublishPoint.BEFORE_MANIFEST)
                throw new IOException("injected Blu source publication failure");
        });
        try {
            BackupManager.restore(context, backup, PASSWORD, null, sources);
            fail("Blu source restore should not publish");
        } catch (IOException expected) {
            assertEquals("injected Blu source publication failure", expected.getMessage());
        } finally {
            BackupV2Restore.setPublishHookForTests(null);
        }
        assertEquals(generations, DataGeneration.generationNamesForTests(context));
        assertEquals(0L, SourceStore.sourceCount(context));
        assertBluRepairRequests(false, false);

        BackupManager.restore(context, backup, PASSWORD, null, sources);
        assertEquals(1L, SourceStore.sourceCount(context));
        assertTrue(BalanceData.read(context).isEmpty());
        assertTrue(BalanceData.readTransactions(context).isEmpty());
        assertBluRepairRequests(true, true);
    }

    private void assertBluRepairRequests(boolean balance, boolean history) {
        SharedPreferences prefs = DataGeneration.dataPrefs(context);
        long balanceRetry = prefs.getLong(BLU_BALANCE_RETRY, 0);
        long historyRetry = prefs.getLong(BLU_HISTORY_RETRY, 0);
        long now = System.currentTimeMillis();
        assertTrue("balance recheck must match the import",
            balance ? balanceRetry > 0 && balanceRetry <= now : !prefs.contains(BLU_BALANCE_RETRY));
        assertTrue("history recheck must match the import",
            history ? historyRetry > 0 && historyRetry <= now : !prefs.contains(BLU_HISTORY_RETRY));
    }

    @Test public void restore_selectionMergesOnlySelectedSections() throws Exception {
        LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
        balances.put("Mellat", new Bank("Mellat", 5L, T, "sender"));
        BalanceData.write(context, balances);
        Transaction transaction = new Transaction("Mellat", T + 1, -1L, "selection-sig");
        BalanceData.writeTransactions(context, Collections.singletonList(transaction));
        BalanceData.setNote(context, transaction, "selection-note");
        BalanceData.mergeMerchants(context, Collections.singletonMap(
            BalanceData.noteKey(transaction), "selection-merchant"));
        Commitment commitment = Commitment.create("selection", -100L, Commitment.ONCE,
            Commitment.startOfDay(T), null, false, 0);
        BalanceData.writeCommitments(context, Collections.singletonList(commitment));

        File backup = file("v2-selection.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);
        BalanceData.mergeMerchants(context,
            Collections.singletonMap("local-only-merchant", "keep local merchant"));

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD, null,
            java.util.EnumSet.of(BackupManager.Section.BALANCES));
        assertEquals(5L, (long) BalanceData.read(context).get("Mellat").amount);
        assertTrue("unselected transactions must stay untouched",
            BalanceData.readTransactions(context).isEmpty());
        assertNull(BalanceData.getNote(context, transaction));
        assertNull(BalanceData.readMerchants(context).get(BalanceData.noteKey(transaction)));
        assertEquals("keep local merchant",
            BalanceData.readMerchants(context).get("local-only-merchant"));
        assertTrue(BalanceData.readCommitments(context).isEmpty());

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD, null,
            java.util.EnumSet.of(BackupManager.Section.TRANSACTIONS,
                BackupManager.Section.NOTES, BackupManager.Section.MERCHANTS,
                BackupManager.Section.COMMITMENTS));
        assertEquals(1, BalanceData.readTransactions(context).size());
        assertEquals("selection-note", BalanceData.getNote(context, transaction));
        assertEquals("selection-merchant", BalanceData.readMerchants(context).get(
            BalanceData.noteKey(transaction)));
        assertEquals("keep local merchant",
            BalanceData.readMerchants(context).get("local-only-merchant"));
        assertEquals(1, BalanceData.readCommitments(context).size());
    }

    @Test public void restore_skipsDefinitionsDeletedAfterTheBackup() throws Exception {
        Commitment commitment = Commitment.create("Doomed", -100L, Commitment.ONCE,
            Commitment.startOfDay(T), null, false, 0);
        BalanceData.writeCommitments(context, Collections.singletonList(commitment));
        File backup = file("v2-deletion-skip.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);

        assertTrue(CommitmentStore.delete(context, commitment.id));
        assertTrue(BalanceData.readCommitments(context).isEmpty());

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertTrue("an older backup must not resurrect an explicit delete",
            BalanceData.readCommitments(context).isEmpty());
    }

    @Test public void deletions_travelWithBackupsUntilReset() throws Exception {
        Commitment commitment = Commitment.create("Gone", -50L, Commitment.ONCE,
            Commitment.startOfDay(T), null, false, 0);
        BalanceData.writeCommitments(context, Collections.singletonList(commitment));
        assertTrue(CommitmentStore.delete(context, commitment.id));

        File backup = file("v2-deletions.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertTrue(BalanceData.readCommitments(context).isEmpty());

        // The tombstone travelled with the backup, so an even older backup — one that
        // still carries the definition — cannot resurrect it either.
        File older = file("v2-deletions-older.bin");
        BalanceData.writeCommitments(context, Collections.singletonList(commitment));
        BackupManager.createFramed(context, Uri.fromFile(older), PASSWORD);
        assertTrue(CommitmentStore.delete(context, commitment.id));
        BackupManager.restore(context, Uri.fromFile(older), PASSWORD);
        assertTrue(BalanceData.readCommitments(context).isEmpty());

        // Reset is the explicit full erase: afterwards the same old backup restores again.
        BalanceData.reset(context, true);
        BackupManager.restore(context, Uri.fromFile(older), PASSWORD);
        assertEquals(1, BalanceData.readCommitments(context).size());
        assertEquals("Gone", BalanceData.readCommitments(context).get(0).name);
    }

    @Test public void restore_prunesSupersededGenerationsButKeepsData() throws Exception {
        Commitment commitment = Commitment.create("Kept", -100L, Commitment.ONCE,
            Commitment.startOfDay(T), null, false, 0);
        BalanceData.writeCommitments(context, Collections.singletonList(commitment));
        File backup = file("v2-generations.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        BalanceData.reset(context, true);
        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        List<String> generations = DataGeneration.generationNamesForTests(context);
        assertTrue("only the current plus rollback generations may remain, got " + generations,
            generations.size() <= 2);
        assertEquals(1, BalanceData.readCommitments(context).size());
        assertEquals("Kept", BalanceData.readCommitments(context).get(0).name);

        BalanceData.reset(context, false);
        assertEquals("a full reset must remove rollback generations but retain the active one", 1,
            DataGeneration.generationNamesForTests(context).size());
    }

    @Test public void legacyRootData_isRemovedByDestructiveCleanup() throws Exception {
        try (DataGeneration.Stage stage = DataGeneration.beginStage(context)) {
            stage.publish();
        }
        String[] databases = {
            TransactionStore.DB_NAME, MetadataStore.DB_NAME, CommitmentStore.DB_NAME,
            SourceStore.DB_NAME
        };
        for (String name : databases) {
            File database = context.getDatabasePath(name);
            write(database, new byte[]{1});
            write(new File(database.getPath() + "-wal"), new byte[]{2});
        }
        write(new File(context.getNoBackupFilesDir(), "balance_transactions.present"), new byte[]{1});
        write(new File(context.getNoBackupFilesDir(), "balance_sources.present"), new byte[]{1});
        write(new File(context.getFilesDir(), "transactions_page_v2_legacy_0"), new byte[]{1});
        context.getSharedPreferences(BalanceData.PREFS_DATA, Context.MODE_PRIVATE).edit()
            .putString(BalanceData.KEY_BALANCES, "legacy").commit();
        File legacyPrefs = new File(new File(context.getApplicationInfo().dataDir, "shared_prefs"),
            BalanceData.PREFS_DATA + ".xml");
        assertTrue(legacyPrefs.exists());

        DataGeneration.clearLegacyRootData(context);

        for (String name : databases)
            assertFalse(context.getDatabasePath(name).exists());
        assertFalse(new File(context.getNoBackupFilesDir(), "balance_transactions.present").exists());
        assertFalse(new File(context.getNoBackupFilesDir(), "balance_sources.present").exists());
        assertFalse(new File(context.getFilesDir(), "transactions_page_v2_legacy_0").exists());
        assertFalse("legacy data preferences must not survive cleanup", legacyPrefs.exists());
    }

    @Test public void restore_includeDeleted_bringsBackDeletedAndForgetsTombstone()
            throws Exception {
        Commitment commitment = Commitment.create("Back", -75L, Commitment.ONCE,
            Commitment.startOfDay(T), null, false, 0);
        BalanceData.writeCommitments(context, Collections.singletonList(commitment));
        File backup = file("v2-include-deleted.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        assertTrue(CommitmentStore.delete(context, commitment.id));
        assertTrue(BalanceData.readCommitments(context).isEmpty());

        // Default restores keep the deletion.
        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertTrue(BalanceData.readCommitments(context).isEmpty());

        // Opting in brings the definition back and forgets the tombstone, so a later
        // default restore of the same backup keeps it instead of deleting it again.
        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD, null,
            BackupManager.allSections(), true);
        assertEquals(1, BalanceData.readCommitments(context).size());
        assertEquals("Back", BalanceData.readCommitments(context).get(0).name);

        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertEquals(1, BalanceData.readCommitments(context).size());
    }

    @Test public void wrongPasswordLateFrameTrailingAndMalformedInputLeaveLiveDataUnchanged()
            throws Exception {
        LinkedHashMap<String, Bank> incoming = new LinkedHashMap<>();
        incoming.put("Live", new Bank("Live", 20L, T + 100, "incoming-sender"));
        incoming.put("Incoming", new Bank("Incoming", 40L, T + 100, "incoming-only"));
        BalanceData.write(context, incoming);
        Transaction incomingTransaction = new Transaction("Incoming", "incoming-account", T + 100,
            -50L, 950L, "incoming-signature", "incoming-content");
        BalanceData.writeTransactions(context, Collections.singletonList(incomingTransaction));
        BalanceData.setNote(context, incomingTransaction, "incoming-note");
        File valid = file("v2-invalid-base.bin");
        BackupManager.createFramed(context, Uri.fromFile(valid), PASSWORD);

        BalanceData.reset(context, true);
        LinkedHashMap<String, Bank> live = new LinkedHashMap<>();
        live.put("Live", new Bank("Live", 10L, T, "sender"));
        BalanceData.write(context, live);
        Transaction liveTransaction = new Transaction("Live", "local-account", T + 1, -1L, 9L,
            "live-signature", "live-content");
        BalanceData.writeTransactions(context, Collections.singletonList(liveTransaction));
        String localKey = BalanceData.noteKey(liveTransaction);
        BalanceData.setNote(context, liveTransaction, "live-note");
        BalanceData.mergeReasons(context, Collections.singletonMap(localKey, "live-reason"));
        BalanceData.mergeChannels(context, Collections.singletonMap(localKey, "live-channel"));
        BalanceData.mergeMerchants(context, Collections.singletonMap(localKey, "live-merchant"));
        BalanceData.setTags(context, liveTransaction, Arrays.asList("live-tag", "second-tag"));
        try (DataGeneration.Stage stage = DataGeneration.beginStage(context)) {
            stage.publish();
        }
        File selectedDirectory = DataGeneration.context(context).getNoBackupFilesDir();
        byte[] manifest = read(DataGeneration.manifestFileForTests(context));
        List<String> generations = DataGeneration.generationNamesForTests(context);

        expectRestoreFailure(valid, "wrong password", "wrong password");
        assertLiveData(liveTransaction, selectedDirectory, manifest, generations);

        byte[] late = read(valid);
        late[late.length - 1] ^= 0x01;
        File lateFile = file("v2-late-frame.bin");
        write(lateFile, late);
        expectRestoreFailure(lateFile, "damaged late frame", PASSWORD);
        assertLiveData(liveTransaction, selectedDirectory, manifest, generations);

        byte[] trailing = Arrays.copyOf(read(valid), (int) valid.length() + 1);
        trailing[trailing.length - 1] = 7;
        File trailingFile = file("v2-trailing.bin");
        write(trailingFile, trailing);
        expectRestoreFailure(trailingFile, "trailing bytes", PASSWORD);
        assertLiveData(liveTransaction, selectedDirectory, manifest, generations);

        File malformed = file("v2-malformed.bin");
        String incomingBalances = "\"balances\":[{\"key\":\"Live\",\"name\":\"Live\","
            + "\"amount\":20,\"date\":" + (T + 100) + ",\"sender\":\"incoming-sender\"}],";
        // Structural failures must also discard rows already accepted into the input stage.
        writePayload(malformed, "{\"schema\":2," + incomingBalances + "\"schema\":2}");
        expectStructuralRestoreFailure(malformed, "duplicate schema");
        assertLiveData(liveTransaction, selectedDirectory, manifest, generations);

        File conflictingSettlements = file("v2-conflicting-settlements.bin");
        writePayload(conflictingSettlements,
            "{\"schema\":2," + incomingBalances + "\"transactions\":[],"
                + "\"metadata\":{\"notes\":[],\"reasons\":[],\"channels\":[],\"tags\":[]},"
                + "\"commitments\":[{\"id\":\"conflict\",\"name\":\"Conflict\","
                + "\"amount\":-1,\"freq\":1,\"start\":" + T
                + ",\"paid\":[" + (T + DAY) + "],\"unpaid\":[" + (T + DAY) + "]}]}" );
        expectStructuralRestoreFailure(conflictingSettlements, "conflicting settlement date");
        assertLiveData(liveTransaction, selectedDirectory, manifest, generations);
    }

    @Test public void newerFramedProducerVersion_isRejectedBeforePublication() throws Exception {
        LinkedHashMap<String, Bank> live = new LinkedHashMap<>();
        live.put("Live", new Bank("Live", 10L, T, "sender"));
        BalanceData.write(context, live);

        File future = file("v2-newer-producer.bin");
        writePayload(future, "{\"schema\":2,\"appVersionCode\":"
            + (BackupManager.appVersionCode(context) + 1)
            + ",\"balances\":[],\"transactions\":[],"
            + "\"metadata\":{\"notes\":[],\"reasons\":[],\"channels\":[],\"tags\":[]},"
            + "\"commitments\":[]}");

        try {
            BackupManager.restore(context, Uri.fromFile(future), PASSWORD);
            fail("a newer framed producer must be rejected");
        } catch (BackupManager.BackupException e) {
            assertEquals(R.string.backup_error_newer_version, e.resId);
        }
        assertEquals(10L, BalanceData.read(context).get("Live").amount);
        assertTrue(BalanceData.readTransactions(context).isEmpty());
    }

    @Test public void framedPayloadWithoutVersionMetadata_remainsCompatible() throws Exception {
        Residual local = saveResidualNote("local bracket");
        File old = file("v2-without-producer-version.bin");
        writePayload(old, "{\"schema\":2,\"balances\":[],\"transactions\":[],"
            + "\"metadata\":{\"notes\":[],\"reasons\":[],\"channels\":[],\"tags\":[]},"
            + "\"commitments\":[]}");

        BackupManager.RestoreResult result = BackupManager.restore(context,
            Uri.fromFile(old), PASSWORD);
        assertEquals(0, result.added);
        assertTrue(BalanceData.read(context).isEmpty());
        assertResidualNote(local, "local bracket");
    }

    @Test public void invalidResidualProvenanceNeverPublishesPartOfTheRestore() throws Exception {
        Residual gap = saveResidualNote("live note");
        File backup = file("v2-residual-note-valid.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        org.json.JSONObject payload = readPayload(backup);
        org.json.JSONObject original = payload.getJSONArray("residualNoteProvenance")
            .getJSONObject(0);
        payload.put("balances", new org.json.JSONArray().put(new org.json.JSONObject()
            .put("key", "Incoming").put("name", "Incoming").put("sender", "sender")
            .put("amount", 123L).put("date", T)));
        for (int scenario = 0; scenario < 3; scenario++) {
            org.json.JSONObject row = new org.json.JSONObject(original.toString());
            org.json.JSONArray provenance = new org.json.JSONArray().put(row);
            if (scenario == 0) row.put("key", "r:wrong-bracket");
            else if (scenario == 1) row.put("movements", (long) Integer.MAX_VALUE + 1);
            else provenance.put(new org.json.JSONObject(row.toString()));
            payload.put("residualNoteProvenance", provenance);
            File malformed = file("v2-residual-note-invalid-" + scenario + ".bin");
            writePayload(malformed, payload.toString());
            String diagnostic = scenario == 0 ? "residual note key mismatch"
                : scenario == 1 ? "invalid residual note provenance" : "duplicate metadata key";
            expectStructuralRestoreFailure(malformed, diagnostic);
            assertResidualNote(gap, "live note");
            assertEquals(2, BalanceData.readTransactions(context).size());
            assertFalse(BalanceData.read(context).containsKey("Incoming"));
        }
    }

    @Test public void restore_residualProvenanceWithoutANoteIsNotImported() throws Exception {
        Residual gap = saveResidualNote("removed from backup payload");
        File backup = file("v2-residual-note-orphan-base.bin");
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD);
        org.json.JSONObject payload = readPayload(backup);
        payload.getJSONObject("metadata").put("notes", new org.json.JSONArray());
        File orphan = file("v2-residual-note-orphan.bin");
        writePayload(orphan, payload.toString());
        BalanceData.reset(context, true);

        BackupManager.restore(context, Uri.fromFile(orphan), PASSWORD);

        assertNull(BalanceData.getNote(context, gap));
        assertTrue(BalanceData.readResidualNoteProvenance(context).isEmpty());
    }

    @Test public void largeSourceStore_backupCompletesWithDeterminateProgressAndRoundTrips()
            throws Exception {
        // Keep the full inbox-sized workload and determinate progress; batch only fixture setup.
        int sources = 1200;
        SourceStore.runInTransaction(context, editor -> {
            for (int i = 0; i < sources; i++) {
                SourceStore.Source source = editor.capture("Refah",
                    "perf body " + i + " balance 1,000,000", T + i, BankRules.VERSION);
                assertNotNull(source);
                assertTrue(editor.observeTransaction(source, 1,
                    new Transaction("Refah", null, T + i, -100L - i, 900L,
                        "sig-" + i, "content-" + i)));
                assertTrue(editor.observeBalance(source, 1, "Refah", null, T + i, 900L));
            }
            return null;
        });
        assertEquals((long) sources, SourceStore.sourceCount(context));
        assertEquals((long) sources, SourceStore.transactionObservationCount(context));
        assertEquals((long) sources, SourceStore.balanceObservationCount(context));

        final List<Integer> stages = new ArrayList<>();
        final long[] last = {0, 0};
        final long[] calls = {0};
        WorkProgress progress = new WorkProgress() {
            @Override public void stage(int stageResId) { stages.add(stageResId); }
            @Override public void progress(long done, long total) {
                calls[0]++;
                last[0] = done;
                last[1] = total;
            }
        };
        File backup = file("v2-large-sources.bin");
        long start = System.currentTimeMillis();
        BackupManager.createFramed(context, Uri.fromFile(backup), PASSWORD, progress);
        android.util.Log.i("BackupV2Test",
            "large backup: " + sources + " sources in "
                + (System.currentTimeMillis() - start) + "ms");
        assertTrue(backup.length() > 0);
        assertTrue("backup must announce its sources section",
            stages.contains(R.string.backup_stage_writing));
        assertEquals((long) sources, calls[0]);
        assertEquals((long) sources, last[0]);
        assertEquals((long) sources, last[1]);

        BalanceData.reset(context, true);
        BackupManager.restore(context, Uri.fromFile(backup), PASSWORD);
        assertEquals((long) sources, SourceStore.sourceCount(context));
        assertEquals((long) sources, SourceStore.transactionObservationCount(context));
        assertEquals((long) sources, SourceStore.balanceObservationCount(context));
    }

    private void expectRestoreFailure(File file, String description, String password)
            throws Exception {
        try {
            BackupManager.restore(context, Uri.fromFile(file), password);
            fail(description + " must be rejected");
        } catch (BackupManager.BackupException expected) {
            assertEquals(R.string.backup_error_password, expected.resId);
        }
    }

    private void expectStructuralRestoreFailure(File file, String diagnostic) throws Exception {
        try {
            BackupManager.restore(context, Uri.fromFile(file), PASSWORD);
            fail(diagnostic + " must be rejected");
        } catch (IllegalArgumentException expected) {
            assertEquals(diagnostic, expected.getMessage());
        }
    }

    private void assertLiveData(Transaction transaction, File selectedDirectory, byte[] manifest,
            List<String> generations) throws Exception {
        assertEquals(selectedDirectory, DataGeneration.context(context).getNoBackupFilesDir());
        assertArrayEquals(manifest, read(DataGeneration.manifestFileForTests(context)));
        assertEquals("a rejected restore must leave no abandoned generation", generations,
            DataGeneration.generationNamesForTests(context));
        LinkedHashMap<String, Bank> balances = BalanceData.read(context);
        assertEquals(1, balances.size());
        Bank bank = balances.get("Live");
        assertNotNull(bank);
        assertEquals("Live", bank.name);
        assertNull(bank.account);
        assertEquals(10L, bank.amount);
        assertEquals(T, bank.date);
        assertEquals("sender", bank.sender);
        List<Transaction> transactions = BalanceData.readTransactions(context);
        assertEquals(1, transactions.size());
        Transaction actual = transactions.get(0);
        assertEquals(transaction.bank, actual.bank);
        assertEquals(transaction.account, actual.account);
        assertEquals(transaction.date, actual.date);
        assertEquals(transaction.amount, actual.amount);
        assertEquals(transaction.balance, actual.balance);
        assertEquals(transaction.sig, actual.sig);
        assertEquals(transaction.content, actual.content);
        String key = BalanceData.noteKey(transaction);
        assertEquals(Collections.singletonMap(key, "live-note"), BalanceData.readNotes(context));
        assertEquals(Collections.singletonMap(key, "live-reason"), BalanceData.readReasons(context));
        assertEquals(Collections.singletonMap(key, "live-channel"), BalanceData.readChannels(context));
        assertEquals(Collections.singletonMap(key, "live-merchant"), BalanceData.readMerchants(context));
        assertEquals(Collections.singletonMap(key, Arrays.asList("live-tag", "second-tag")),
            BalanceData.readTags(context));
    }

    private Residual saveResidualNote(String note) {
        Transaction first = new Transaction("Mellat", "1110000222", T, 1_000L, 1_000L,
            "residual-open", "residual-open-content");
        Transaction last = new Transaction("Mellat", "1110000222", T + 3_000, -100L, 500L,
            "residual-close", "residual-close-content");
        BalanceData.writeTransactions(context, Arrays.asList(first, last));
        List<Residual> gaps = Residual.between(BalanceData.readTransactions(context));
        assertEquals(1, gaps.size());
        Residual gap = gaps.get(0);
        BalanceData.setNote(context, gap, note);
        return gap;
    }

    private void assertResidualNote(Residual expected, String note) {
        assertEquals(note, BalanceData.getNote(context, expected));
        Residual actual = BalanceData.readResidualNoteProvenance(context).get(expected.noteKey());
        assertNotNull("the old bracket must survive even when its transactions do not", actual);
        assertEquals(expected.bank, actual.bank);
        assertEquals(expected.account, actual.account);
        assertEquals(expected.fromDate, actual.fromDate);
        assertEquals(expected.toDate, actual.toDate);
        assertEquals(expected.amount, actual.amount);
        assertEquals(expected.movements, actual.movements);
    }

    private File file(String name) {
        File file = new File(context.getCacheDir(), name);
        file.delete();
        return file;
    }

    private static String repeated(char value, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, value);
        return new String(chars);
    }

    private static byte[] read(File file) throws Exception {
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = input.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            assertEquals(bytes.length, offset);
        }
        return bytes;
    }

    private static String readAll(java.io.Reader reader) throws Exception {
        StringBuilder out = new StringBuilder();
        char[] buffer = new char[4096];
        int count;
        while ((count = reader.read(buffer)) != -1) out.append(buffer, 0, count);
        return out.toString();
    }

    private static org.json.JSONObject readPayload(File backup) throws Exception {
        try (FileInputStream raw = new FileInputStream(backup);
                BackupFrames.AuthenticatedInputStream decrypted = BackupFrames.openInputStream(raw,
                    PASSWORD.toCharArray());
                java.io.InputStreamReader reader = new java.io.InputStreamReader(decrypted,
                    StandardCharsets.UTF_8)) {
            return new org.json.JSONObject(readAll(reader));
        }
    }

    private static void write(File file, byte[] bytes) throws Exception {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(bytes);
        }
    }

    private static void writePayload(File file, String payload) throws Exception {
        try (FileOutputStream output = new FileOutputStream(file)) {
            BackupFrames.write((OutputStream plaintext) ->
                plaintext.write(payload.getBytes(StandardCharsets.UTF_8)), output,
                PASSWORD.toCharArray());
        }
    }
}
