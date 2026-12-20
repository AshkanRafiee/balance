package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteCursor;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Encrypted, uncapped source evidence and immutable parser observations. */
@RunWith(AndroidJUnit4.class)
public class SourceStoreTest {
    private Context context;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SourceStore.clear(context);
    }

    @After public void tearDown() {
        // Publication retains root/rollback copies; discard them before clearing the root fixture.
        DataGeneration.clearForTests(context);
        SourceStore.clear(context);
    }

    @Test public void sameBodyAtDifferentArrivalsIsRetainedAndExactCaptureIsIdempotent()
            throws Exception {
        SourceStore.Source first = SourceStore.capture(context, "Refah", "same body", 100L, 7);
        SourceStore.Source second = SourceStore.capture(context, "Refah", "same body", 101L, 7);
        SourceStore.Source duplicate = SourceStore.capture(context, "Refah", "same body", 100L, 7);

        assertNotNull(first);
        assertNotNull(second);
        assertNotEquals(first.id, second.id);
        assertEquals(first.id, duplicate.id);
        assertEquals(2L, SourceStore.sourceCount(context));
        assertEquals(first.contentIdentity, second.contentIdentity);
    }

    @Test public void knownUnparsedBodiesAreRetainedButUnknownSendersAreNot() throws Exception {
        SourceStore.Source retained = SourceStore.capture(context, "Refah", "not a bank parse", 1L, 9);
        SourceStore.Source ignored = SourceStore.capture(context, "unknown-sender", "private", 2L, 9);

        assertNotNull(retained);
        assertEquals("Refah", retained.bank);
        assertNull(ignored);
        assertEquals(1L, SourceStore.sourceCount(context));
    }

    @Test public void wepodEvidenceSurvivesRescanAndReplayUnderPasargad() throws Exception {
        SourceStore.Source first = SourceStore.capture(context, "Wepod Bank", "body", 10L, 1);
        setFixtureSourceBank(first, "Wepod");
        SourceStore.Source legacy = SourceStore.capture(context, first.sender, first.rawBody, 10L, 2);
        assertEquals(first.id, legacy.id);
        assertEquals("Wepod", legacy.bank);
        assertEquals(1, legacy.ruleVersion);
        for (String bank : new String[]{"Wepod", "Pasargad"}) {
            Transaction tx = new Transaction(bank, null, 10L, -5L, 95L, "sig", "content");
            assertTrue(SourceStore.observeTransaction(context, legacy, 1, tx));
            assertTrue(SourceStore.observeBalance(context, legacy, 1, bank, null, 10L, 95L));
        }

        List<SourceStore.TransactionObservation> transactions =
            SourceStore.transactionObservationsForSource(context, legacy.id);
        List<SourceStore.BalanceObservation> balances =
            SourceStore.balanceObservationsForSource(context, legacy.id);
        assertEquals("Wepod", SourceStore.pageSources(context, -1, 1).rows.get(0).bank);
        SourceStore.clear(context);
        SourceStore.runInTransaction(context, editor -> {
            SourceStore.Source restored = editor.importSource(legacy);
            assertEquals("Pasargad", restored.bank);
            for (SourceStore.TransactionObservation tx : transactions)
                assertTrue(editor.importTransactionObservation(restored, tx));
            for (SourceStore.BalanceObservation balance : balances)
                assertTrue(editor.importBalanceObservation(restored, balance));
            return null;
        });

        List<String> observed = new ArrayList<>();
        SourceStore.forEachSourceWithObservations(context, 1, (source, txs, bals) -> {
            assertEquals("Wepod Bank", source.sender);
            assertEquals("Pasargad", source.bank);
            for (SourceStore.TransactionObservation tx : txs) observed.add(tx.transaction.bank);
            for (SourceStore.BalanceObservation bal : bals) observed.add(bal.bank);
        });
        assertEquals(Arrays.asList("Wepod", "Pasargad", "Wepod", "Pasargad"), observed);
    }

    @Test public void ordinaryPasargadSenderCannotClaimWepodEvidence() throws Exception {
        SourceStore.Source source = SourceStore.capture(context, "b.pasargad", "body", 10L, 1);
        assertEquals("Pasargad", source.bank);
        Transaction tx = new Transaction("Wepod", null, 10L, -5L, 95L, "sig", null);
        assertThrows(IllegalArgumentException.class,
            () -> SourceStore.observeTransaction(context, source, 1, tx));
        assertThrows(IllegalArgumentException.class,
            () -> SourceStore.observeBalance(context, source, 1, "Wepod", null, 10L, 95L));
        setFixtureSourceBank(source, "Wepod");
        Exception mismatch = assertThrows(Exception.class, () -> SourceStore.sourceCount(context));
        assertEquals("source bank mismatch", mismatch.getMessage());
    }

    // Simulate an older writer without changing the physical message or its authenticated identity.
    private void setFixtureSourceBank(SourceStore.Source source, String bank) throws Exception {
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                DataGeneration.context(context).getDatabasePath(SourceStore.DB_NAME).getPath(),
                null, SQLiteDatabase.OPEN_READWRITE);
             Cursor row = db.rawQuery("SELECT payload, (SELECT value FROM store_meta WHERE key="
                 + "'row_key') FROM sources WHERE id=?", new String[]{Long.toString(source.id)})) {
            assertTrue(row.moveToFirst());
            try (EncryptedRowCodec codec = EncryptedRowCodec.open(row.getString(1), "sources")) {
                String identity = "source\n" + source.physicalIdentity;
                JSONObject payload = new JSONObject(codec.decrypt(row.getString(0), identity));
                payload.put("bank", bank);
                ContentValues values = new ContentValues();
                values.put("payload", codec.encrypt(payload.toString(), identity));
                assertEquals(1, db.update(SourceStore.TABLE, values, "id=?",
                    new String[]{Long.toString(source.id)}));
            }
        }
    }

    @Test public void olderParserRevisionsAndDistinctInterpretationsRemainImmutable() throws Exception {
        SourceStore.Source source = SourceStore.capture(context, "Refah", "parsed body", 10L, 1);
        Transaction oldParse = new Transaction("Refah", "account", 11L, -100L, 900L,
            "old-signature", "old-content");
        Transaction newParse = new Transaction("Refah", "account", 11L, -200L, 800L,
            "new-signature", "new-content");

        assertTrue(SourceStore.observeTransaction(context, source, 1, oldParse));
        assertFalse(SourceStore.observeTransaction(context, source, 1, oldParse));
        assertTrue(SourceStore.observeTransaction(context, source, 2, newParse));
        assertTrue(SourceStore.observeBalance(context, source, 1, "Refah", "account", 11L, 900L));
        assertTrue(SourceStore.observeBalance(context, source, 2, "Refah", "account", 11L, 800L));

        assertEquals(2L, SourceStore.transactionObservationCount(context));
        assertEquals(2L, SourceStore.balanceObservationCount(context));

        List<Integer> revisions = new ArrayList<>();
        SourceStore.forEachTransaction(context, 8, row -> revisions.add(row.parserRevision));
        assertEquals(2, revisions.size());
        assertEquals(Integer.valueOf(1), revisions.get(0));
        assertEquals(Integer.valueOf(2), revisions.get(1));
    }

    @Test public void sourceAndObservationsHaveNoPlaintextSenderOrBodyInRows() throws Exception {
        String sender = "Refah-PRIVATE-SENDER";
        String body = "PRIVATE RAW SMS BODY 93b1f2";
        // The sender is intentionally a known alias with extra formatting only if the resolver can
        // recognize it; use the canonical alias for the persisted-source assertion.
        sender = "Refah";
        SourceStore.Source source = SourceStore.capture(context, sender, body, 20L, 3);
        assertNotNull(source);
        SourceStore.observeTransaction(context, source, 3,
            new Transaction("Refah", null, 20L, -5L, 95L, "PRIVATE-SIG", "PRIVATE-CONTENT"));
        SourceStore.observeBalance(context, source, 3, "Refah", null, 20L, 95L);

        SQLiteDatabase db = SQLiteDatabase.openDatabase(
            DataGeneration.context(context).getDatabasePath(SourceStore.DB_NAME).getPath(), null,
            SQLiteDatabase.OPEN_READONLY);
        try {
            assertNoPlaintext(db, SourceStore.TABLE, body);
            assertNoPlaintext(db, SourceStore.TABLE, sender);
            assertNoPlaintext(db, SourceStore.TRANSACTION_TABLE, "PRIVATE-SIG");
            assertNoPlaintext(db, SourceStore.BALANCE_TABLE, "Refah");
        } finally {
            db.close();
        }
    }

    @Test public void failedBatchRollsBackSourcesAndObservationsTogether() throws Exception {
        boolean failed = false;
        try {
            SourceStore.runInTransaction(context, editor -> {
                SourceStore.Source source = editor.capture("Refah", "batch body", 30L, 4);
                editor.observeTransaction(source, 4,
                    new Transaction("Refah", null, 30L, 1L, 101L, "sig", "content"));
                editor.capture("Refah", "second body", 31L, 4);
                throw new Exception("abort scan batch");
            });
        } catch (Exception expected) {
            failed = true;
        }
        assertTrue(failed);
        assertEquals(0L, SourceStore.sourceCount(context));
        assertEquals(0L, SourceStore.transactionObservationCount(context));
    }

    @Test public void observationsReuseOnlyTheSourceVerifiedByThisCapture() throws Exception {
        SourceStore.Source previous = SourceStore.capture(context, "Refah", "saved body", 29L, 4);
        int[] sourceQueries = {0};
        SourceStore.cursorFactoryForTest.set((db, driver, table, query) -> {
            if (SourceStore.TABLE.equals(table)) sourceQueries[0]++;
            return new SQLiteCursor(driver, table, query);
        });
        try {
            SourceStore.runInTransaction(context, editor -> {
                SourceStore.Source captured = editor.capture("Refah", "new body", 30L, 4);
                editor.observeTransaction(captured, 4,
                    new Transaction("Refah", null, 30L, 1L, 101L, "sig", "content"));
                editor.observeBalance(captured, 4, "Refah", null, 30L, 101L);
                assertEquals("one query for capture and both observations", 1, sourceQueries[0]);

                editor.observeBalance(previous, 4, "Refah", null, 29L, 100L);
                assertEquals("outside source still has to be verified", 2, sourceQueries[0]);
                return null;
            });
        } finally {
            SourceStore.cursorFactoryForTest.remove();
        }
        assertEquals(1L, SourceStore.transactionObservationCount(context));
        assertEquals(2L, SourceStore.balanceObservationCount(context));
    }

    @Test public void pagesAndVisitorsHandleMoreThanOnePageWithoutALifetimeCap() throws Exception {
        final int total = SourceStore.MAX_PAGE_SIZE + 37;
        SourceStore.runInTransaction(context, editor -> {
            for (int i = 0; i < total; i++)
                editor.capture("Refah", "body-" + i, 1_000L + i, 5);
            return null;
        });

        int visited = 0;
        SourceStore.SourcePage page = SourceStore.pageSources(context, -1, 37);
        while (true) {
            assertTrue(page.rows.size() <= 37);
            visited += page.rows.size();
            if (!page.hasMore) break;
            page = SourceStore.pageSources(context, page, 37);
        }
        assertEquals(total, visited);

        final int[] streamed = {0};
        SourceStore.forEachSource(context, 37, source -> streamed[0]++);
        assertEquals(total, streamed[0]);
    }

    @Test public void groupedVisitStreamsSourcesAndTheirObservationsInInsertionOrder()
            throws Exception {
        SourceStore.runInTransaction(context, editor -> {
            SourceStore.Source first = editor.capture("Refah", "first", 10L, 1);
            editor.capture("Refah", "empty", 20L, 1);
            SourceStore.Source last = editor.capture("Refah", "last", 30L, 1);
            Transaction tx = new Transaction("Refah", null, 30L, -5L, 95L, "sig", "content");
            // Observation insertion order deliberately differs from source and revision order.
            editor.observeTransaction(last, 2, tx);
            editor.observeBalance(last, 2, "Refah", null, 30L, 95L);
            editor.observeTransaction(first, 1, tx);
            editor.observeBalance(first, 1, "Refah", null, 10L, 90L);
            editor.observeTransaction(last, 1, tx);
            editor.observeBalance(last, 1, "Refah", null, 30L, 96L);
            return null;
        });

        List<String> visited = new ArrayList<>();
        int[] dataCursors = {0};
        SourceStore.cursorFactoryForTest.set((db, driver, table, query) -> {
            if (SourceStore.TABLE.equals(table) || SourceStore.TRANSACTION_TABLE.equals(table)
                    || SourceStore.BALANCE_TABLE.equals(table)) dataCursors[0]++;
            return new SQLiteCursor(driver, table, query);
        });
        try {
            SourceStore.forEachSourceWithObservations(context, 1, (source, transactions, balances) -> {
                visited.add(source.rawBody);
                for (SourceStore.TransactionObservation tx : transactions) {
                    assertEquals(source.physicalIdentity, tx.sourceIdentity);
                    visited.add("t" + tx.parserRevision);
                }
                for (SourceStore.BalanceObservation balance : balances) {
                    assertEquals(source.physicalIdentity, balance.sourceIdentity);
                    visited.add("b" + balance.balance);
                }
            });
        } finally {
            SourceStore.cursorFactoryForTest.remove();
        }
        assertEquals("one cursor per evidence table across all pages", 3, dataCursors[0]);
        assertEquals(Arrays.asList("first", "t1", "b90", "empty", "last", "t2", "t1",
            "b95", "b96"), visited);
    }

    @Test public void latestTransactionVisitUsesTargetsFromEverySourceAndSuppressesOlderMatches()
            throws Exception {
        Transaction older = new Transaction("Refah", null, 10L, -5L, 95L, "older", null);
        Transaction unwanted = new Transaction("Refah", null, 10L, -10L, 90L, "unwanted", null);
        Transaction wanted = new Transaction("Refah", null, 20L, -5L, 85L, "wanted", null);
        Transaction tied = new Transaction("Refah", null, 20L, -5L, 80L, "tied", null);
        SourceStore.runInTransaction(context, editor -> {
            SourceStore.Source superseded = editor.capture("Refah", "superseded", 10L, 1);
            SourceStore.Source matched = editor.capture("Refah", "matched", 20L, 1);
            editor.capture("Refah", "target", 30L, 1);
            editor.observeTransaction(superseded, 1, older);
            editor.observeTransaction(superseded, 4, unwanted);
            editor.observeTransaction(matched, 2, wanted);
            editor.observeTransaction(matched, 1, older);
            editor.observeTransaction(matched, 2, tied);
            editor.observeBalance(matched, 5, "Refah", null, 20L, 90L);
            return null;
        });

        List<Long> wantedAmounts = new ArrayList<>();
        List<String> selected = new ArrayList<>();
        SourceStore.forEachLatestTransactionAfterSources(context, 1,
            source -> {
                return "target".equals(source.rawBody) && wantedAmounts.add(-5L);
            },
            transaction -> wantedAmounts.contains(transaction.amount),
            (source, transaction) -> selected.add(source.arrivalTime + ":" + transaction.sig));
        assertEquals(Arrays.asList("20:wanted", "20:tied"), selected);
    }

    @Test public void latestTransactionVisitPrefersLowerParserFingerprintBeforeFiltering()
            throws Exception {
        int preferredRevision = 825023385;
        int staleRevision = 1383244009;
        SourceStore.runInTransaction(context, editor -> {
            SourceStore.Source matched = editor.capture("Refah", "matched", 10L, staleRevision);
            SourceStore.Source suppressed = editor.capture("Refah", "suppressed", 20L, staleRevision);
            SourceStore.Source fallback = editor.capture("Refah", "fallback", 30L, staleRevision);
            editor.capture("Refah", "target", 40L, preferredRevision);
            editor.observeTransaction(matched, preferredRevision,
                new Transaction("Refah", null, 10L, -5L, 95L, "preferred", null));
            editor.observeTransaction(matched, staleRevision,
                new Transaction("Refah", null, 10L, -5L, 85L, "stale-match", null));
            editor.observeTransaction(suppressed, staleRevision,
                new Transaction("Refah", null, 20L, -5L, 95L, "stale-suppressed", null));
            editor.observeTransaction(suppressed, preferredRevision,
                new Transaction("Refah", null, 20L, -10L, 90L, "preferred-unwanted", null));
            editor.observeTransaction(fallback, staleRevision,
                new Transaction("Refah", null, 30L, -5L, 95L, "fallback", null));
            editor.observeTransaction(fallback, 1,
                new Transaction("Refah", null, 30L, -5L, 85L, "fallback-lower", null));
            return null;
        });

        List<String> selected = new ArrayList<>();
        SourceStore.forEachLatestTransactionAfterSources(context, 1, preferredRevision,
            source -> "target".equals(source.rawBody), transaction -> transaction.amount == -5L,
            (source, transaction) -> selected.add(transaction.sig));
        assertEquals(Arrays.asList("preferred", "fallback"), selected);
    }

    @Test public void latestTransactionVisitValidatesTargetlessArchiveInOneWalk()
            throws Exception {
        SourceStore.Source first = SourceStore.capture(context, "Refah", "first", 10L, 1);
        SourceStore.Source second = SourceStore.capture(context, "Refah", "second", 20L, 1);
        SourceStore.observeTransaction(context, first, 1,
            new Transaction("Refah", null, 10L, -5L, 95L, "sig", "content"));
        SourceStore.observeBalance(context, second, 1, 20L, 80L);
        List<String> visited = new ArrayList<>();
        int[] sourceCursors = {0};
        SourceStore.cursorFactoryForTest.set((db, driver, table, query) -> {
            if (SourceStore.TABLE.equals(table)) sourceCursors[0]++;
            return new SQLiteCursor(driver, table, query);
        });
        try {
            SourceStore.forEachLatestTransactionAfterSources(context, 1,
                source -> {
                    visited.add(source.rawBody);
                    return false;
                }, transaction -> {
                    throw new AssertionError("targetless archive tried to match a settlement");
                }, (source, transaction) -> fail("targetless archive returned a settlement"));
        } finally {
            SourceStore.cursorFactoryForTest.remove();
        }
        assertEquals(Arrays.asList("first", "second"), visited);
        assertEquals("one source cursor across all pages", 1, sourceCursors[0]);
    }

    @Test public void groupedVisitRejectsCorruptObservationsEvenWhenCallerIgnoresThem()
            throws Exception {
        for (String table : new String[]{SourceStore.TRANSACTION_TABLE, SourceStore.BALANCE_TABLE}) {
            SourceStore.clear(context);
            SourceStore.capture(context, "Refah", "first", 10L, 1);
            SourceStore.Source last = SourceStore.capture(context, "Refah", "last", 20L, 1);
            SourceStore.observeTransaction(context, last, 1,
                new Transaction("Refah", null, 20L, -10L, 90L, "preferred", null));
            if (table.equals(SourceStore.TRANSACTION_TABLE))
                SourceStore.observeTransaction(context, last, 2,
                    new Transaction("Refah", null, 20L, -5L, 95L, "sig", "content"));
            else SourceStore.observeBalance(context, last, 1, 20L, 95L);
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(
                    DataGeneration.context(context).getDatabasePath(SourceStore.DB_NAME).getPath(),
                    null, SQLiteDatabase.OPEN_READWRITE)) {
                ContentValues values = new ContentValues();
                values.put("payload", "damaged");
                assertEquals(1, db.update(table, values,
                    "id = (SELECT MAX(id) FROM " + table + ")", null));
            }
            List<String> visited = new ArrayList<>();
            try {
                SourceStore.forEachSourceWithObservations(context, 1,
                    (source, transactions, balances) -> visited.add(source.rawBody));
                fail("accepted damaged " + table);
            } catch (Exception expected) {
                assertEquals(Arrays.asList("first"), visited);
            }

            visited.clear();
            try {
                SourceStore.forEachLatestTransactionAfterSources(context, 1,
                    source -> {
                        visited.add(source.rawBody);
                        return false;
                    }, transaction -> false,
                    (source, transaction) -> fail("a rejected transaction reached the visitor"));
                fail("accepted damaged " + table + " without any wanted transactions");
            } catch (Exception expected) {
                assertEquals(Arrays.asList("first", "last"), visited);
            }

            visited.clear();
            try {
                SourceStore.forEachLatestTransactionAfterSources(context, 1, 1,
                    source -> {
                        visited.add(source.rawBody);
                        return true;
                    }, transaction -> false,
                    (source, transaction) -> fail("a rejected transaction reached the visitor"));
                fail("accepted damaged " + table + " after selecting the preferred revision");
            } catch (Exception expected) {
                assertEquals(Arrays.asList("first", "last"), visited);
            }
        }
    }

    @Test public void corruptPayloadFailsAndDatabaseRemainsForRecovery() throws Exception {
        SourceStore.capture(context, "Refah", "corrupt-me", 40L, 6);
        // Corrupt the selected generation so a surviving root copy cannot mask the failure.
        synchronized (BalanceData.class) {
            try (DataGeneration.Stage stage = DataGeneration.beginStage(context)) {
                stage.publish();
            }
        }
        assertNotEquals(context.getDatabasePath(SourceStore.DB_NAME),
            DataGeneration.context(context).getDatabasePath(SourceStore.DB_NAME));
        SQLiteDatabase db = SQLiteDatabase.openDatabase(
            DataGeneration.context(context).getDatabasePath(SourceStore.DB_NAME).getPath(), null,
            SQLiteDatabase.OPEN_READWRITE);
        try {
            ContentValues values = new ContentValues();
            values.put("payload", "not-an-encrypted-source-row");
            assertEquals(1, db.update(SourceStore.TABLE, values, "id=?", new String[]{"1"}));
        } finally {
            db.close();
        }

        boolean failed = false;
        try {
            SourceStore.sourceCount(context);
        } catch (Exception expected) {
            failed = true;
        }
        assertTrue(failed);
        assertTrue(DataGeneration.context(context).getDatabasePath(SourceStore.DB_NAME).isFile());
    }

    private void assertNoPlaintext(SQLiteDatabase db, String table, String value) {
        try (Cursor cursor = db.query(table, null, null, null, null, null, null)) {
            while (cursor.moveToNext()) {
                for (int i = 0; i < cursor.getColumnCount(); i++) {
                    if (!cursor.isNull(i)) assertFalse(String.valueOf(cursor.getString(i)).contains(value));
                }
            }
        }
    }
}
