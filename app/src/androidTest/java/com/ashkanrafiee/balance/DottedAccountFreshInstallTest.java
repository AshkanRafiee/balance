package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

@RunWith(AndroidJUnit4.class)
public class DottedAccountFreshInstallTest {
    private Context context;
    private SharedPreferences prefs;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        synchronized (BalanceData.class) {
            DataGeneration.clearForTests(context);
            BalanceData.reset(context, true);
            // Reset can leave empty SQLite schemas. A first install has no databases at all.
            context.deleteDatabase(MetadataStore.DB_NAME);
            context.deleteDatabase(CommitmentStore.DB_NAME);
            prefs = DataGeneration.dataPrefs(context);
            assertTrue(prefs.edit().clear().commit());
        }
    }

    @After public void tearDown() {
        synchronized (BalanceData.class) {
            DataGeneration.clearForTests(context);
            BalanceData.reset(context, true);
            assertTrue(prefs.edit().clear().commit());
        }
    }

    @Test public void freshScanMarksRootWithoutCreatingStoresOrPublishing() throws Exception {
        assertInPlace();
        assertEquals(1, prefs.getAll().size());
        assertFalse(context.getDatabasePath(CommitmentStore.DB_NAME).exists());
    }

    @Test public void dashboardReadBeforeFirstScanKeepsEmptyCommitmentStore() throws Exception {
        assertTrue(CommitmentStore.readCommitments(context).isEmpty());
        String owner = prefs.getString(CommitmentStore.KEY_COMMITMENT_STORE_TOKEN, null);
        assertTrue(owner != null && !owner.isEmpty());
        String revision = CommitmentStore.revision(context);
        assertInPlace();
        assertEquals(owner, prefs.getString(CommitmentStore.KEY_COMMITMENT_STORE_TOKEN, null));
        assertEquals(revision, CommitmentStore.revision(context));
    }

    @Test public void missingOwnedNotesCannotBecomeAnEmptyBackupOrKeepNotesReset() throws Exception {
        assertInPlace();
        assertTrue(MetadataStore.setNote(context, "example", "preserve"));
        assertTrue(context.deleteDatabase(MetadataStore.DB_NAME));
        try {
            MetadataStore.forEach(context, MetadataStore.NOTES, 256, row -> fail("missing store"));
            fail("backup must not silently omit missing notes");
        } catch (IllegalStateException expected) {
            assertFalse(context.getDatabasePath(MetadataStore.DB_NAME).exists());
        }
        try {
            BalanceData.reset(context, false);
            fail("keep-notes reset must not recreate missing notes");
        } catch (IllegalStateException expected) {
            assertFalse(context.getDatabasePath(MetadataStore.DB_NAME).exists());
        }
    }

    @Test public void missingOrTruncatedOwnedCommitmentsCannotBecomeAnEmptyBackup() throws Exception {
        assertTrue(CommitmentStore.readCommitments(context).isEmpty());
        assertInPlace();
        Commitment bill = Commitment.create("Example", -100L, Commitment.ONCE,
            Commitment.startOfDay(System.currentTimeMillis()), null, false, 0);
        assertTrue(CommitmentStore.writeCommitments(context, java.util.Collections.singletonList(bill)));
        File database = context.getDatabasePath(CommitmentStore.DB_NAME);
        assertTrue(context.deleteDatabase(CommitmentStore.DB_NAME));
        for (boolean truncated : new boolean[]{false, true}) {
            if (truncated) assertTrue(database.createNewFile());
            try {
                CommitmentStore.export(context, new java.io.StringWriter());
                fail("backup must not silently omit missing commitments");
            } catch (IllegalStateException expected) {
                assertEquals(truncated, database.exists());
                assertEquals(0, database.length());
            }
        }
        BalanceData.reset(context, false);
        assertTrue(CommitmentStore.readCommitments(context).isEmpty());
    }

    @Test public void retryAfterAbortAllowsEmptyParentAndInactivePersistJournal() throws Exception {
        assertTrue(new File(context.getNoBackupFilesDir(), DataGeneration.GENERATIONS_DIRECTORY)
            .mkdir());
        assertTrue(CommitmentStore.readCommitments(context).isEmpty());
        File journal = new File(context.getDatabasePath(CommitmentStore.DB_NAME) + "-journal");
        byte[] retained = new byte[4096];
        retained[28] = 1;
        try (FileOutputStream output = new FileOutputStream(journal)) {
            output.write(retained);
        }
        assertInPlace();
        assertEquals(retained.length, journal.length());
    }

    @Test public void existingGenerationDirectoryWithContentsStillStages() throws Exception {
        File parent = new File(context.getNoBackupFilesDir(), DataGeneration.GENERATIONS_DIRECTORY);
        File leftover = new File(parent, "incomplete");
        assertTrue(leftover.mkdirs());
        assertFalse(DottedAccountMigration.ensure(context));
        assertFalse(prefs.contains(DottedAccountMigration.KEY_COMPLETE));
        assertTrue(DataGeneration.dataPrefs(context).getBoolean(
            DottedAccountMigration.KEY_COMPLETE, false));
        assertTrue(leftover.isDirectory());
    }

    @Test public void stagedCopyPreservesRowsAfterSqlitePersistCommit() throws Exception {
        File file = context.getDatabasePath(CommitmentStore.DB_NAME);
        try (android.database.sqlite.SQLiteDatabase db =
                android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null)) {
            try (android.database.Cursor mode = db.rawQuery("PRAGMA journal_mode=PERSIST", null)) {
                assertTrue(mode.moveToFirst());
                assertEquals("persist", mode.getString(0));
            }
            db.execSQL("CREATE TABLE sample (value INTEGER)");
            db.execSQL("INSERT INTO sample VALUES (42)");
        }
        File journal = new File(file + "-journal");
        assertTrue(journal.length() >= 28);
        assertTrue(DataGeneration.inactiveJournal(journal));
        try (DataGeneration.Stage stage = DataGeneration.beginStage(context);
                android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase
                    .openDatabase(stage.context().getDatabasePath(CommitmentStore.DB_NAME).getPath(),
                        null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)) {
            assertEquals(42, android.database.DatabaseUtils.longForQuery(db,
                "SELECT value FROM sample", null));
        } finally {
            context.deleteDatabase(CommitmentStore.DB_NAME);
        }
    }

    @Test public void uncertainCommitmentJournalOrOwnershipDisallowsBypass() throws Exception {
        assertTrue(CommitmentStore.readCommitments(context).isEmpty());
        File journal = new File(context.getDatabasePath(CommitmentStore.DB_NAME) + "-journal");
        try {
            byte[] header = new byte[28];
            header[27] = 1;
            try (FileOutputStream output = new FileOutputStream(journal)) {
                output.write(header);
            }
            assertFalse(DottedAccountMigration.isFresh(context, prefs));
            try (FileOutputStream output = new FileOutputStream(journal)) {
                output.write(header, 0, 27);
            }
            assertFalse(DottedAccountMigration.isFresh(context, prefs));
        } finally {
            assertTrue(journal.delete());
        }
        assertTrue(prefs.edit().putString(CommitmentStore.KEY_COMMITMENT_STORE_TOKEN,
            "wrong-owner").commit());
        assertFalse(DottedAccountMigration.isFresh(context, prefs));
    }

    @Test public void suspectJournalBlocksStagingWithoutDeletingNotesOrJournal() throws Exception {
        assertTrue(MetadataStore.setNote(context, "example", "retained"));
        File journal = new File(context.getDatabasePath(MetadataStore.DB_NAME) + "-journal");
        byte[] header = new byte[28];
        header[27] = 1;
        try {
            try (FileOutputStream output = new FileOutputStream(journal)) {
                output.write(header);
            }
            try (DataGeneration.Stage stage = DataGeneration.beginStage(context)) {
                stage.publish();
                fail("unexpected publication with suspect journal");
            } catch (IOException expected) {
                assertEquals("database journal was not closed", expected.getMessage());
            }
            Context granted = new android.content.ContextWrapper(context) {
                @Override public int checkSelfPermission(String permission) {
                    return android.content.pm.PackageManager.PERMISSION_GRANTED;
                }
            };
            assertEquals(BalanceData.ScanOutcome.Status.SAVE_ERROR,
                BalanceData.scanSmsOutcome(granted, new java.util.LinkedHashMap<>(), null).status);
            String report = ScanSupportDetails.report(context);
            assertTrue(report, report.contains("operation=GENERATION_DB_VERIFY_JOURNAL, causes=IOException"));
            assertTrue(report, report.contains("database=COPY_METADATA"));
            assertFalse(report.contains(journal.getName()));
            assertFalse(DataGeneration.manifestFileForTests(context).exists());
            org.junit.Assert.assertArrayEquals(header, java.nio.file.Files.readAllBytes(journal.toPath()));
        } finally {
            journal.delete();
        }
        assertEquals("retained", MetadataStore.getNote(context, "example"));
    }

    private void assertInPlace() throws Exception {
        assertFalse(DottedAccountMigration.ensure(context, point -> fail("unexpected publish")));
        assertTrue(prefs.getBoolean(DottedAccountMigration.KEY_COMPLETE, false));
        assertFalse(DottedAccountMigration.ensure(context));
        assertFalse(DataGeneration.manifestFileForTests(context).exists());
        assertTrue(DataGeneration.generationNamesForTests(context).isEmpty());
        assertFalse(context.getDatabasePath(MetadataStore.DB_NAME).exists());
        assertFalse(context.getDatabasePath(TransactionStore.DB_NAME).exists());
        assertFalse(context.getDatabasePath(SourceStore.DB_NAME).exists());
    }

    @Test public void metadataAloneWithoutPreferenceTokenStillRepairsOrphanNote() throws Exception {
        String canonical = "Pasargad|100|10|1.2.123456.3";
        String old = canonical + " ";
        assertTrue(MetadataStore.setText(context, MetadataStore.NOTES, old, "retained"));
        assertTrue(prefs.edit().remove(MetadataStore.KEY_METADATA_STORE_TOKEN).commit());
        assertTrue(prefs.getAll().isEmpty());
        assertTrue(DottedAccountMigration.ensure(context));
        assertEquals("retained", MetadataStore.getText(context, MetadataStore.NOTES, old));
        assertEquals("retained", MetadataStore.getText(context, MetadataStore.NOTES, canonical));
    }

    @Test public void cacheAloneStillRequiresSuccessfulPublication() throws Exception {
        String old = "{\"Wepod|1.2.123456.3 \":[]}";
        assertTrue(prefs.edit().putString(BalanceData.KEY_RECENT_MOVEMENTS, old).commit());
        try {
            DottedAccountMigration.ensure(context, point -> {
                if (point == DataGeneration.PublishPoint.BEFORE_MANIFEST)
                    throw new IOException("injected");
            });
            fail("cache bypassed staging");
        } catch (IOException expected) {
            assertEquals("injected", expected.getMessage());
        }
        assertFalse(prefs.contains(DottedAccountMigration.KEY_COMPLETE));
        assertEquals(old, prefs.getString(BalanceData.KEY_RECENT_MOVEMENTS, null));
        assertTrue(DottedAccountMigration.ensure(context));
        String stored = DataGeneration.dataPrefs(context)
            .getString(BalanceData.KEY_RECENT_MOVEMENTS, null);
        assertEquals("{\"Pasargad|1.2.123456.3\":[]}", BalanceData.decryptStorePayload(stored));
    }

    @Test public void missingTransactionStoreIsNotFresh() throws Exception {
        File receipt = new File(context.getNoBackupFilesDir(), "balance_transactions.present");
        assertTrue(receipt.createNewFile());
        try {
            DottedAccountMigration.ensure(context);
            fail("missing transactions accepted");
        } catch (IllegalStateException expected) {
            assertEquals("transaction database is missing", expected.getMessage());
        }
        assertTrue(receipt.exists());
        assertFalse(prefs.contains(DottedAccountMigration.KEY_COMPLETE));
        assertFalse(DataGeneration.manifestFileForTests(context).exists());
    }

    @Test public void orphanWalIsNotFresh() throws Exception {
        File wal = new File(context.getDatabasePath(TransactionStore.DB_NAME) + "-wal");
        assertTrue(wal.createNewFile());
        try {
            DottedAccountMigration.ensure(context);
            fail("orphan WAL accepted");
        } catch (IOException expected) {
            assertEquals("database is missing its main file", expected.getMessage());
        }
        assertTrue(wal.exists());
        assertFalse(prefs.contains(DottedAccountMigration.KEY_COMPLETE));
    }
}
