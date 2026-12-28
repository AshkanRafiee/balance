package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.provider.Telephony;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Proxy;
import java.io.File;
import java.nio.file.Files;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/** Deterministic provider failures and safe repair; never writes to the device SMS inbox. */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class ScanOutcomeRepairTest {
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

    @Test public void noAccessIsNotASuccessfulEmptyScan() {
        Context denied = new ContextWrapper(context) {
            @Override public int checkSelfPermission(String permission) {
                return PackageManager.PERMISSION_DENIED;
            }
        };
        assertEquals(BalanceData.ScanOutcome.Status.NO_ACCESS,
            BalanceData.scanSmsOutcome(denied, new LinkedHashMap<>(), null).status);
        assertEquals(BalanceData.ScanOutcome.Status.NO_ACCESS,
            BalanceData.scanHistoryOutcome(denied, null).status);
        assertEquals(BalanceData.ScanOutcome.Status.NO_ACCESS,
            BalanceData.reReadBankMessages(denied, new LinkedHashMap<>(), null).status);
        assertEquals(0, BalanceData.scanSms(denied, new LinkedHashMap<>()));
        assertEquals(0, BalanceData.scanHistory(denied));
    }

    @Test public void nullAndThrowingProvidersAreNotSuccessfulChecks() {
        for (int mode : new int[]{1, 2}) {
            Context provider = withProvider(mode);
            assertEquals(BalanceData.ScanOutcome.Status.PROVIDER_ERROR,
                BalanceData.scanSmsOutcome(provider, new LinkedHashMap<>(), null).status);
            assertEquals(BalanceData.ScanOutcome.Status.PROVIDER_ERROR,
                BalanceData.scanHistoryOutcome(provider, null).status);
            assertEquals(0, context.getSharedPreferences(BalanceData.PREFS_PREF, 0)
                .getLong(BalanceData.KEY_SCANNED_THROUGH, 0));
        }
    }

    @Test public void emptyReadableProviderIsASuccessfulCheckNotAnUpdate() {
        BalanceData.ScanOutcome balance = BalanceData.scanSmsOutcome(
            withProvider(0), new LinkedHashMap<>(), null);
        assertTrue(balance.succeeded());
        assertEquals(0, balance.changed);
        BalanceData.ScanOutcome history = BalanceData.scanHistoryOutcome(withProvider(0), null);
        assertTrue(history.succeeded());
        assertEquals(0, history.changed);
    }

    @Test public void fullHistoryScanWithoutBalancesKeepsUpgradePendingUntilOlderMessageReturns()
            throws Exception {
        FixtureProvider inbox = new FixtureProvider(3);
        // A newer non-bank SMS moves the checkpoint past the bank message.
        inbox.newerNoiseRows = 1;
        Context provider = withProvider(inbox);
        assertTrue(BalanceData.scanHistoryOutcome(provider, null).succeeded());
        List<Transaction> saved = BalanceData.readTransactions(context);
        assertEquals(1, saved.size());
        Transaction parsed = saved.get(0);
        Transaction stale = new Transaction(parsed.bank, parsed.account, parsed.date, 999_999L,
            parsed.balance, "old-parser-signature", parsed.content);
        assertTrue(BalanceData.writeTransactions(context, Collections.singletonList(stale)));

        SharedPreferences data = DataGeneration.dataPrefs(context);
        String seeds = data.getString(BalanceData.KEY_HISTORY_LAST_BALANCE, null);
        String window = data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null);
        assertNotNull(seeds);
        assertNotNull(window);
        SharedPreferences prefs = context.getSharedPreferences(BalanceData.PREFS_PREF, 0);
        long checkpointDate = inbox.messageDate + 1;
        long checkpointId = inbox.messageId + 1;
        assertEquals(checkpointDate, prefs.getLong(BalanceData.KEY_HISTORY_THROUGH, 0));
        assertEquals(checkpointDate, prefs.getLong(BalanceData.KEY_HISTORY_RAW_THROUGH, 0));
        assertEquals(checkpointId, prefs.getLong(BalanceData.KEY_HISTORY_ID, 0));
        int rulesVersion = BalanceData.historyRulesVersion();
        assertTrue(prefs.edit()
            .putInt(BalanceData.KEY_HISTORY_RULES_VERSION, rulesVersion - 1)
            .putInt(BalanceData.KEY_HISTORY_SCHEMA, BalanceData.HISTORY_SCHEMA - 1).commit());

        String originalBody = inbox.messageBody;
        inbox.messageBody = "unparsed notice";
        int fullQueries = inbox.fullQueries;
        // The provider can show nothing, newer non-bank messages, or a bank notice without a balance.
        for (int attempt = 0; attempt < 3; attempt++) {
            inbox.messagePresent = attempt == 2;
            inbox.newerNoiseRows = attempt == 0 ? 0 : 2;
            BalanceData.ScanOutcome noBalances = BalanceData.scanHistoryOutcome(provider, null);
            assertEquals(BalanceData.ScanOutcome.Status.SUCCESS, noBalances.status);
            assertEquals(0, noBalances.changed);
            assertEquals(seeds, data.getString(BalanceData.KEY_HISTORY_LAST_BALANCE, null));
            assertEquals(window, data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null));
            assertEquals(checkpointDate, prefs.getLong(BalanceData.KEY_HISTORY_THROUGH, 0));
            assertEquals(checkpointDate, prefs.getLong(BalanceData.KEY_HISTORY_RAW_THROUGH, 0));
            assertEquals(checkpointId, prefs.getLong(BalanceData.KEY_HISTORY_ID, 0));
            assertNotEquals("rules upgrade must remain pending", rulesVersion,
                prefs.getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
            assertNotEquals("schema upgrade must remain pending", BalanceData.HISTORY_SCHEMA,
                prefs.getInt(BalanceData.KEY_HISTORY_SCHEMA, -1));
            saved = BalanceData.readTransactions(context);
            assertEquals(1, saved.size());
            assertEquals(stale.amount, saved.get(0).amount);
        }
        assertEquals(fullQueries + 3, inbox.fullQueries);

        inbox.messageBody = originalBody;
        inbox.newerNoiseRows = 0;
        assertTrue(BalanceData.scanHistoryOutcome(provider, null).succeeded());
        assertEquals("ordinary History scan must retry below the saved checkpoint",
            fullQueries + 4, inbox.fullQueries);
        saved = BalanceData.readTransactions(context);
        assertEquals(1, saved.size());
        assertEquals(200_000L, saved.get(0).amount);
        assertEquals(parsed.sig, saved.get(0).sig);
        assertEquals(rulesVersion, prefs.getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
        assertEquals(BalanceData.HISTORY_SCHEMA, prefs.getInt(BalanceData.KEY_HISTORY_SCHEMA, -1));
    }

    @Test public void repeatedEmptyScansSucceedWithoutRewritingEncryptedBalances() throws Exception {
        Context provider = withProvider(0);
        LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
        String payload = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            BalanceData.ScanOutcome outcome = BalanceData.scanSmsOutcome(provider, balances, null);
            assertEquals("empty balance scan " + attempt,
                BalanceData.ScanOutcome.Status.SUCCESS, outcome.status);
            assertEquals(0, outcome.changed);
            String stored = DataGeneration.dataPrefs(context).getString(BalanceData.KEY_BALANCES, null);
            assertNotNull(stored);
            assertEquals("{}", BalanceData.decryptStorePayload(stored));
            if (attempt == 0) payload = stored;
            else assertEquals("repeat must keep the exact encrypted payload", payload, stored);
            assertTrue(balances.isEmpty());
            assertTrue(BalanceData.read(context).isEmpty());
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            BalanceData.ScanOutcome history = BalanceData.scanHistoryOutcome(provider, null);
            assertEquals(BalanceData.ScanOutcome.Status.SUCCESS, history.status);
            assertEquals(0, history.changed);
            assertEquals(payload,
                DataGeneration.dataPrefs(context).getString(BalanceData.KEY_BALANCES, null));
            BalanceData.ScanOutcome reRead = BalanceData.reReadBankMessages(provider, balances, null);
            assertEquals(BalanceData.ScanOutcome.Status.SUCCESS, reRead.status);
            assertEquals(0, reRead.changed);
            assertEquals(payload,
                DataGeneration.dataPrefs(context).getString(BalanceData.KEY_BALANCES, null));
        }
    }

    @Test public void incrementalScansWithoutBalancesPreserveWindowAndCheckpointObservedRows()
            throws Exception {
        FixtureProvider inbox = new FixtureProvider(3);
        Context provider = withProvider(inbox);
        assertTrue(scan(provider, false).succeeded());
        SharedPreferences data = DataGeneration.dataPrefs(context);
        String window = data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null);
        assertNotNull(window);
        String plain = BalanceData.decryptStorePayload(window);
        assertEquals(1, new org.json.JSONObject(plain).getJSONArray("Saman").length());

        assertTrue(scan(provider, false).succeeded());
        assertEquals(1, inbox.emptyIncrementalQueries);
        assertEquals(window, data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null));

        inbox.messageId++;
        inbox.messageBody = "unparsed notice";
        assertTrue(scan(provider, false).succeeded());
        assertEquals(2L, SourceStore.sourceCount(context));
        assertEquals(inbox.messageId, context.getSharedPreferences(BalanceData.PREFS_PREF, 0)
            .getLong(BalanceData.KEY_SCANNED_ID, 0));
        assertEquals(window, data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null));

        // A plaintext window is still migrated even without another matching movement.
        assertTrue(data.edit().putString(BalanceData.KEY_RECENT_MOVEMENTS, plain).commit());
        assertTrue(scan(provider, false).succeeded());
        assertEquals(plain, BalanceData.decryptStorePayload(
            data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null)));

        assertTrue(data.edit().putInt(BalanceData.KEY_RECENT_MOVEMENTS, 42).commit());
        assertTrue("a malformed window must not stall the scan cursor", scan(provider, false).succeeded());
        assertFalse(data.contains(BalanceData.KEY_RECENT_MOVEMENTS));
    }

    @Test public void emptyWritesPreserveNonemptyAndUnreadableStoredBalances() throws Exception {
        SharedPreferences data = DataGeneration.dataPrefs(context);
        LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
        balances.put("Refah", new Bank("Refah", 900L, 1_000_000L, "Refah", null));
        assertTrue(BalanceData.write(context, balances));
        String payload = data.getString(BalanceData.KEY_BALANCES, null);
        assertNotNull(payload);
        assertFalse(BalanceData.write(context, new LinkedHashMap<>()));
        assertEquals(payload, data.getString(BalanceData.KEY_BALANCES, null));
        assertEquals(1, BalanceData.read(context).size());
        assertEquals(900L, BalanceData.read(context).get("Refah").amount);

        String legacy = BalanceData.serialize(balances);
        assertTrue(data.edit().putString(BalanceData.KEY_BALANCES, legacy).commit());
        assertFalse(BalanceData.write(context, new LinkedHashMap<>()));
        assertEquals(legacy, data.getString(BalanceData.KEY_BALANCES, null));

        for (String corrupt : new String[]{"not-an-encrypted-balance-payload", "{broken", "{}garbage",
                BalanceData.encryptStorePayload("{}garbage"),
                BalanceData.encryptStorePayload("not JSON"),
                BalanceData.encryptStorePayload("{\"Refah\":{}}")}) {
            data = DataGeneration.dataPrefs(context);
            assertTrue(data.edit().putString(BalanceData.KEY_BALANCES, corrupt).commit());
            assertFalse("an empty write must not replace an unreadable balance store",
                BalanceData.write(context, new LinkedHashMap<>()));
            assertEquals(corrupt, data.getString(BalanceData.KEY_BALANCES, null));
            assertEquals(BalanceData.ScanOutcome.Status.SAVE_ERROR,
                BalanceData.scanSmsOutcome(withProvider(0), new LinkedHashMap<>(), null).status);
            assertEquals(corrupt,
                DataGeneration.dataPrefs(context).getString(BalanceData.KEY_BALANCES, null));
        }
    }

    @Test public void noticeOnlyReReadEncryptsLegacyWindowAndHistorySeedWithoutClearingThem()
            throws Exception {
        FixtureProvider inbox = new FixtureProvider(3);
        inbox.messageBody = "unparsed notice";
        DottedAccountMigration.ensure(context);
        SharedPreferences data = DataGeneration.dataPrefs(context);
        String window = "{\"Blu\":[{\"d\":1000000,\"a\":100,\"b\":900,\"s\":null}]}";
        String seeds = "{\"Blu\":{\"b\":900,\"d\":1000000}}";
        assertTrue(data.edit().putString(BalanceData.KEY_RECENT_MOVEMENTS, window)
            .putString(BalanceData.KEY_HISTORY_LAST_BALANCE, seeds).commit());
        assertTrue(BalanceData.reReadBankMessages(withProvider(inbox), new LinkedHashMap<>(), null).succeeded());
        data = DataGeneration.dataPrefs(context);
        assertEquals(window, BalanceData.decryptStorePayload(
            data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null)));
        assertEquals(seeds, BalanceData.decryptStorePayload(
            data.getString(BalanceData.KEY_HISTORY_LAST_BALANCE, null)));
    }

    @Test public void legacyEmptyBalancesMigrateOnceThenKeepEncryptedPayload() throws Exception {
        for (String legacy : new String[]{"{}", "{ \n\t }"}) {
            BalanceData.reset(context, true);
            SharedPreferences data = DataGeneration.dataPrefs(context);
            assertTrue(data.edit().putString(BalanceData.KEY_BALANCES, legacy).commit());
            assertTrue(BalanceData.write(context, new LinkedHashMap<>()));
            String payload = data.getString(BalanceData.KEY_BALANCES, null);
            assertNotNull(payload);
            assertFalse("legacy empty balances must be encrypted", payload.startsWith("{"));
            assertEquals("{}", BalanceData.decryptStorePayload(payload));
            assertTrue(BalanceData.write(context, new LinkedHashMap<>()));
            assertEquals(payload, data.getString(BalanceData.KEY_BALANCES, null));

            for (int attempt = 0; attempt < 2; attempt++) {
                BalanceData.ScanOutcome outcome = BalanceData.scanSmsOutcome(
                    withProvider(0), new LinkedHashMap<>(), null);
                assertEquals(BalanceData.ScanOutcome.Status.SUCCESS, outcome.status);
                assertEquals(0, outcome.changed);
                assertEquals(payload,
                    DataGeneration.dataPrefs(context).getString(BalanceData.KEY_BALANCES, null));
            }
        }
    }

    @Test public void failedCheckpointCommitIsNotSuccessful() {
        Context failing = new ContextWrapper(withProvider(0)) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                SharedPreferences real = super.getSharedPreferences(name, mode);
                if (!BalanceData.PREFS_PREF.equals(name)) return real;
                return (SharedPreferences) Proxy.newProxyInstance(
                    SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class},
                    (proxy, method, args) -> {
                        if (!method.getName().equals("edit")) return method.invoke(real, args);
                        SharedPreferences.Editor editor = real.edit();
                        return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                            new Class<?>[]{SharedPreferences.Editor.class}, (ep, em, ea) -> {
                                if (em.getName().equals("commit")) return false;
                                Object value = em.invoke(editor, ea);
                                return value == editor ? ep : value;
                            });
                    });
            }
        };
        assertEquals(BalanceData.ScanOutcome.Status.SAVE_ERROR,
            BalanceData.scanSmsOutcome(failing, new LinkedHashMap<>(), null).status);
        assertEquals(BalanceData.ScanOutcome.Status.SAVE_ERROR,
            BalanceData.scanHistoryOutcome(failing, null).status);
        assertEquals(BalanceData.ScanOutcome.Status.SAVE_ERROR,
            BalanceData.reReadBankMessages(failing, new LinkedHashMap<>(), null).status);
    }

    @Test public void reReadKeepsPersonalDataAndDeletedMessageHistoryAndSources() throws Exception {
        Transaction transaction = new Transaction("Refah", 1_000_000L, -100L);
        assertTrue(BalanceData.writeTransactions(context, Collections.singletonList(transaction)));
        BalanceData.setNote(context, transaction, "keep this note");
        BalanceData.setTags(context, transaction, Collections.singletonList("personal"));
        BalanceData.setExcluded(context, Collections.singleton("Refah"));
        Commitment commitment = Commitment.create("Keep commitment", -200L, Commitment.ONCE,
            Commitment.startOfDay(System.currentTimeMillis()), null, false, 0);
        BalanceData.writeCommitments(context, Collections.singletonList(commitment));
        SourceStore.capture(context, "Refah", "retained source", 1_000_000L, 1);
        long sources = SourceStore.countSources(context);
        LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
        balances.put("Refah", new Bank("Refah", 900L, 1_000_000L, "Refah", null));
        assertTrue(BalanceData.write(context, balances));

        assertTrue(BalanceData.reReadBankMessages(withProvider(0), balances, null).succeeded());

        assertEquals(1, BalanceData.readTransactions(context).size());
        assertEquals("keep this note", BalanceData.getNote(context, transaction));
        assertEquals(Collections.singletonList("personal"), BalanceData.getTags(context, transaction));
        assertEquals(Collections.singleton("Refah"), BalanceData.getExcluded(context));
        assertEquals(1, BalanceData.readCommitments(context).size());
        assertEquals(commitment.id, BalanceData.readCommitments(context).get(0).id);
        assertEquals(sources, SourceStore.countSources(context));
        assertEquals(900L, BalanceData.read(context).get("Refah").amount);

        assertFalse(BalanceData.reReadBankMessages(withProvider(1), balances, null).succeeded());
        assertEquals("keep this note", BalanceData.getNote(context, transaction));
        assertEquals(1, BalanceData.readCommitments(context).size());
        assertEquals(sources, SourceStore.countSources(context));
    }

    @Test public void reReadReprocessesMessagesWithoutDuplicatingOrLosingAnnotations() throws Exception {
        Context provider = withProvider(3);
        LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
        assertTrue(BalanceData.reReadBankMessages(provider, balances, null).succeeded());
        assertEquals(1, BalanceData.readTransactions(context).size());
        Transaction saved = BalanceData.readTransactions(context).get(0);
        BalanceData.setNote(context, saved, "keep on reparse");
        BalanceData.setTags(context, saved, Collections.singletonList("kept"));
        BalanceData.setExcluded(context, Collections.singleton("Saman"));
        long sources = SourceStore.countSources(context);

        assertTrue(BalanceData.reReadBankMessages(provider, balances, null).succeeded());

        assertEquals(1, BalanceData.readTransactions(context).size());
        Transaction reparsed = BalanceData.readTransactions(context).get(0);
        assertEquals("keep on reparse", BalanceData.getNote(context, reparsed));
        assertEquals(Collections.singletonList("kept"), BalanceData.getTags(context, reparsed));
        assertEquals(Collections.singleton("Saman"), BalanceData.getExcluded(context));
        assertEquals(sources, SourceStore.countSources(context));
    }

    @Test public void successfulBalancePassDoesNotHideFailedHistoryPass() {
        LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
        BalanceData.ScanOutcome outcome = BalanceData.reReadBankMessages(withProvider(4),
            balances, null);
        assertEquals(BalanceData.ScanOutcome.Status.PROVIDER_ERROR, outcome.status);
        assertTrue(outcome.historyPass);
        assertFalse(outcome.succeeded());
        assertEquals(3_000_000L, balances.get("Saman").amount);
        assertEquals(3_000_000L, BalanceData.read(context).get("Saman").amount);
    }

    @Test public void olderBalanceSurvivesDiagnosticLimitAndRetryAfterLateCursorFailure()
            throws Exception {
        FixtureProvider inbox = new FixtureProvider(3);
        inbox.newerNoiseRows = 5_100;
        inbox.failAtRow = 5_050;
        Context provider = withProvider(inbox);
        LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
        balances.put("Refah", new Bank("Refah", 100L, 1L, "Refah", null));
        assertTrue(BalanceData.write(context, balances));

        BalanceData.ScanOutcome failed = BalanceData.reReadBankMessages(provider, balances, null);
        assertEquals(BalanceData.ScanOutcome.Status.PROVIDER_ERROR, failed.status);
        assertFalse(failed.historyPass);
        assertEquals(Collections.singleton("Refah"), BalanceData.read(context).keySet());
        SharedPreferences prefs = context.getSharedPreferences(BalanceData.PREFS_PREF, 0);
        assertEquals(0L, prefs.getLong(BalanceData.KEY_SCANNED_THROUGH, 0L));
        assertEquals(0L, prefs.getLong(BalanceData.KEY_HISTORY_THROUGH, 0L));

        inbox.failAtRow = -1;
        assertTrue(BalanceData.reReadBankMessages(provider, balances, null).succeeded());
        assertEquals(100L, balances.get("Refah").amount);
        assertEquals(3_000_000L, balances.get("Saman").amount);
        assertEquals(1, BalanceData.readTransactions(context).size());
        assertTrue(BalanceData.reReadBankMessages(provider, balances, null).succeeded());
        assertEquals(1, BalanceData.readTransactions(context).size());
    }

    @Test public void failedSourceCaptureNeverReportsSuccessEvenAfterRetryBudget() throws Exception {
        for (boolean history : new boolean[]{false, true}) {
            BalanceData.reset(context, true);
            byte[] healthyDatabase = breakSourceStore();
            FixtureProvider inbox = new FixtureProvider(3);
            Context provider = withProvider(inbox);
            for (int attempt = 0; attempt < 6; attempt++) {
                assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR,
                    scan(provider, history).status);
            }
            assertTrue("the core cursor must advance after its bounded retry budget",
                context.getSharedPreferences(BalanceData.PREFS_PREF, 0).getLong(history
                    ? BalanceData.KEY_HISTORY_THROUGH : BalanceData.KEY_SCANNED_THROUGH, 0) > 0);
            assertTrue("the regression needs a genuinely empty incremental provider result",
                inbox.emptyIncrementalQueries > 0);
            String pendingKey = history ? BalanceData.KEY_SOURCE_PENDING_HISTORY
                : BalanceData.KEY_SOURCE_PENDING_BALANCE;
            assertTrue(DataGeneration.dataPrefs(context).contains(pendingKey));

            Files.write(sourceDatabase().toPath(), healthyDatabase);
            assertTrue("a readable source store triggers safe replay of skipped evidence",
                scan(provider, history).succeeded());
            assertEquals("[]", BalanceData.decryptStorePayload(
                DataGeneration.dataPrefs(context).getString(pendingKey, null)));
            assertEquals(2L, SourceStore.countSources(context));
            assertTrue(scan(provider, history).succeeded());
            if (history) assertEquals(1, BalanceData.readTransactions(context).size());
        }
    }

    @Test public void completedEvidenceCheckpointSurvivesInterruptedStreakCleanup() throws Exception {
        for (boolean history : new boolean[]{false, true}) {
            BalanceData.reset(context, true);
            FixtureProvider inbox = new FixtureProvider(3);
            Context provider = withProvider(inbox);
            assertTrue(scan(provider, history).succeeded());
            int fullQueries = inbox.fullQueries;
            String pendingKey = history ? BalanceData.KEY_SOURCE_PENDING_HISTORY
                : BalanceData.KEY_SOURCE_PENDING_BALANCE;
            String failureKey = history ? BalanceData.KEY_SOURCE_FAILURE_HISTORY
                : BalanceData.KEY_SOURCE_FAILURE_BALANCE;
            // Simulate death after committing completed evidence but before clearing the streak.
            assertTrue(DataGeneration.dataPrefs(context).edit().putString(pendingKey,
                BalanceData.encryptStorePayload("[]")).commit());
            assertTrue(context.getSharedPreferences(BalanceData.PREFS_PREF, 0).edit()
                .putInt(failureKey, BalanceData.MAX_SOURCE_FAILURE_RETRIES + 1).commit());

            assertTrue(scan(provider, history).succeeded());
            assertEquals(0, context.getSharedPreferences(BalanceData.PREFS_PREF, 0)
                .getInt(failureKey, 0));
            assertEquals("[]", BalanceData.decryptStorePayload(
                DataGeneration.dataPrefs(context).getString(pendingKey, null)));
            assertTrue(scan(provider, history).succeeded());
            assertEquals("completed checkpoints must not trigger evidence recovery replays",
                fullQueries, inbox.fullQueries);
            assertTrue(inbox.emptyIncrementalQueries > 0);
        }
    }

    @Test public void emptyHistorySourceRetryKeepsCurrentParserCheckpoint() throws Exception {
        FixtureProvider inbox = new FixtureProvider(3);
        inbox.newerNoiseRows = 1;
        Context provider = withProvider(inbox);
        BalanceData.ScanOutcome first = BalanceData.scanHistoryOutcome(provider, null);
        assertTrue(first.succeeded());
        assertEquals(1, first.changed);

        SharedPreferences prefs = context.getSharedPreferences(BalanceData.PREFS_PREF, 0);
        int rulesVersion = BalanceData.historyRulesVersion();
        assertEquals(rulesVersion, prefs.getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
        assertEquals(BalanceData.HISTORY_SCHEMA, prefs.getInt(BalanceData.KEY_HISTORY_SCHEMA, -1));
        long checkpointDate = inbox.messageDate + 1;
        long checkpointId = inbox.messageId + 1;
        assertEquals(checkpointDate, prefs.getLong(BalanceData.KEY_HISTORY_THROUGH, 0));

        byte[] healthyDatabase = breakSourceStore();
        inbox.newerNoiseRows = 0;
        inbox.messageDate += 1_000L;
        inbox.messageId += 2;
        // This bank notice needs source capture but leaves the earlier balance and window intact.
        inbox.messageBody = "unparsed notice";
        assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR,
            BalanceData.scanHistoryOutcome(provider, null).status);
        assertEquals(1, prefs.getInt(BalanceData.KEY_SOURCE_FAILURE_HISTORY, 0));

        SharedPreferences data = DataGeneration.dataPrefs(context);
        String seeds = data.getString(BalanceData.KEY_HISTORY_LAST_BALANCE, null);
        String window = data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null);
        assertNotNull(seeds);
        assertNotNull(window);

        inbox.messagePresent = false;
        Files.write(sourceDatabase().toPath(), healthyDatabase);
        int fullQueries = inbox.fullQueries;
        assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR,
            BalanceData.scanHistoryOutcome(provider, null).status);
        assertEquals("a readable source store allows one full recovery attempt",
            fullQueries + 1, inbox.fullQueries);
        assertEquals(2, prefs.getInt(BalanceData.KEY_SOURCE_FAILURE_HISTORY, 0));
        assertEquals(checkpointDate, prefs.getLong(BalanceData.KEY_HISTORY_THROUGH, 0));
        assertEquals(checkpointDate, prefs.getLong(BalanceData.KEY_HISTORY_RAW_THROUGH, 0));
        assertEquals(checkpointId, prefs.getLong(BalanceData.KEY_HISTORY_ID, 0));
        assertEquals(rulesVersion, prefs.getInt(BalanceData.KEY_HISTORY_RULES_VERSION, -1));
        assertEquals(BalanceData.HISTORY_SCHEMA, prefs.getInt(BalanceData.KEY_HISTORY_SCHEMA, -1));
        assertEquals(seeds, data.getString(BalanceData.KEY_HISTORY_LAST_BALANCE, null));
        assertEquals(window, data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null));

        assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR,
            BalanceData.scanHistoryOutcome(provider, null).status);
        assertEquals("the missing source must not trigger a full scan during the retry interval",
            fullQueries + 1, inbox.fullQueries);
        assertEquals(1, inbox.emptyIncrementalQueries);

        inbox.messagePresent = true;
        inbox.messageDate += 1_000L;
        inbox.messageId++;
        inbox.messageBody = "پرداخت انجام شد\nموجودی: 2,900,000 ریال";
        BalanceData.ScanOutcome payment = BalanceData.scanHistoryOutcome(provider, null);
        assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR, payment.status);
        assertEquals(1, payment.changed);
        assertEquals(fullQueries + 1, inbox.fullQueries);
        assertEquals(inbox.messageDate, prefs.getLong(BalanceData.KEY_HISTORY_THROUGH, 0));
        assertEquals(inbox.messageDate, prefs.getLong(BalanceData.KEY_HISTORY_RAW_THROUGH, 0));
        assertEquals(inbox.messageId, prefs.getLong(BalanceData.KEY_HISTORY_ID, 0));
        List<Transaction> saved = BalanceData.readTransactions(context);
        assertEquals(2, saved.size());
        Transaction latest = saved.get(1);
        assertEquals(inbox.messageDate, latest.date);
        assertEquals(-100_000L, latest.amount);
        assertEquals(Long.valueOf(2_900_000L), latest.balance);
    }

    @Test public void historySourceRetryWithOnlySurvivingNoticePreservesBalanceSeeds()
            throws Exception {
        FixtureProvider inbox = new FixtureProvider(3);
        Context provider = withProvider(inbox);
        BalanceData.ScanOutcome first = BalanceData.scanHistoryOutcome(provider, null);
        assertEquals(BalanceData.ScanOutcome.Status.SUCCESS, first.status);
        assertEquals(1, first.changed);
        SharedPreferences data = DataGeneration.dataPrefs(context);
        String seeds = data.getString(BalanceData.KEY_HISTORY_LAST_BALANCE, null);
        String window = data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null);
        assertNotNull(seeds);
        assertNotNull(window);

        byte[] healthyDatabase = breakSourceStore();
        inbox.messageDate += 1_000L;
        inbox.messageId++;
        String notice = "unparsed notice";
        inbox.messageBody = notice;
        assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR,
            BalanceData.scanHistoryOutcome(provider, null).status);

        Files.write(sourceDatabase().toPath(), healthyDatabase);
        long noticeDate = inbox.messageDate;
        int fullQueries = inbox.fullQueries;
        BalanceData.ScanOutcome recovery = BalanceData.scanHistoryOutcome(provider, null);
        assertEquals(BalanceData.ScanOutcome.Status.SUCCESS, recovery.status);
        assertEquals(0, recovery.changed);
        assertEquals(fullQueries + 1, inbox.fullQueries);
        SharedPreferences prefs = context.getSharedPreferences(BalanceData.PREFS_PREF, 0);
        assertEquals(noticeDate, prefs.getLong(BalanceData.KEY_HISTORY_THROUGH, 0));
        assertEquals(inbox.messageId, prefs.getLong(BalanceData.KEY_HISTORY_ID, 0));
        assertEquals("[]", BalanceData.decryptStorePayload(
            data.getString(BalanceData.KEY_SOURCE_PENDING_HISTORY, null)));
        assertTrue(SourceStore.pageSources(context, 0, 10).rows.stream().anyMatch(source ->
            "500095".equals(source.sender) && notice.equals(source.rawBody)
                && source.arrivalTime == noticeDate));
        assertEquals(BalanceData.decryptStorePayload(seeds), BalanceData.decryptStorePayload(
            data.getString(BalanceData.KEY_HISTORY_LAST_BALANCE, null)));
        assertEquals(BalanceData.decryptStorePayload(window), BalanceData.decryptStorePayload(
            data.getString(BalanceData.KEY_RECENT_MOVEMENTS, null)));

        inbox.messageDate += 1_000L;
        inbox.messageId++;
        inbox.messageBody = "پرداخت انجام شد\nموجودی: 2,900,000 ریال";
        BalanceData.ScanOutcome payment = BalanceData.scanHistoryOutcome(provider, null);
        assertEquals(BalanceData.ScanOutcome.Status.SUCCESS, payment.status);
        assertEquals(1, payment.changed);
        assertEquals(fullQueries + 1, inbox.fullQueries);
        List<Transaction> saved = BalanceData.readTransactions(context);
        assertEquals(2, saved.size());
        assertEquals(inbox.messageDate, saved.get(1).date);
        assertEquals(-100_000L, saved.get(1).amount);
        assertEquals(Long.valueOf(2_900_000L), saved.get(1).balance);
    }

    @Test public void deletedFailedSourceStaysDegradedAfterReadableEmptyRecovery() throws Exception {
        for (boolean history : new boolean[]{false, true}) {
            BalanceData.reset(context, true);
            byte[] healthyDatabase = breakSourceStore();
            FixtureProvider inbox = new FixtureProvider(3);
            Context provider = withProvider(inbox);
            for (int attempt = 0; attempt <= BalanceData.MAX_SOURCE_FAILURE_RETRIES; attempt++)
                assertFalse(scan(provider, history).succeeded());
            Files.write(sourceDatabase().toPath(), healthyDatabase);
            inbox.messagePresent = false;
            assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR,
                scan(provider, history).status);
            int fullQueries = inbox.fullQueries;
            assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR,
                scan(provider, history).status);
            assertEquals("unavailable old messages must not cause a full scan on every refresh",
                fullQueries, inbox.fullQueries);
            assertEquals(1L, SourceStore.countSources(context));
            if (history) assertEquals(1, BalanceData.readTransactions(context).size());
            else assertEquals(1, BalanceData.read(context).size());

            inbox.messagePresent = true;
            inbox.messageDate += 1_000L;
            inbox.messageId++;
            assertEquals("capturing a newer message cannot repair the deleted failed source",
                BalanceData.ScanOutcome.Status.SOURCE_ERROR, scan(provider, history).status);
            assertEquals(2L, SourceStore.countSources(context));
        }
    }

    @Test public void normalizedLookalikeDoesNotClearMissingExactSource() throws Exception {
        for (boolean history : new boolean[]{false, true}) {
            BalanceData.reset(context, true);
            byte[] healthyDatabase = breakSourceStore();
            FixtureProvider inbox = new FixtureProvider(3);
            Context provider = withProvider(inbox);
            for (int attempt = 0; attempt <= BalanceData.MAX_SOURCE_FAILURE_RETRIES; attempt++)
                assertFalse(scan(provider, history).succeeded());
            Files.write(sourceDatabase().toPath(), healthyDatabase);
            inbox.messageBody = "  " + inbox.messageBody + "  ";

            assertEquals(BalanceData.ScanOutcome.Status.SOURCE_ERROR, scan(provider, history).status);
            assertEquals(2L, SourceStore.countSources(context));
        }
    }

    private BalanceData.ScanOutcome scan(Context provider, boolean history) {
        return history ? BalanceData.scanHistoryOutcome(provider, null)
            : BalanceData.scanSmsOutcome(provider, new LinkedHashMap<>(), null);
    }

    private File sourceDatabase() {
        return DataGeneration.context(context).getDatabasePath(SourceStore.DB_NAME);
    }

    private byte[] breakSourceStore() throws Exception {
        SourceStore.capture(context, "500095", "retained evidence", 1_000_000L, 1);
        byte[] healthy = Files.readAllBytes(sourceDatabase().toPath());
        assertTrue(DataGeneration.context(context).deleteDatabase(SourceStore.DB_NAME));
        return healthy;
    }

    private Context withProvider(int mode) {
        return withProvider(new FixtureProvider(mode));
    }

    static final class FixtureProvider extends ContentProvider {
        final int mode;
        int queries, fullQueries, emptyIncrementalQueries;
        int newerNoiseRows, failAtRow = -1;
        boolean messagePresent = true;
        long messageDate = 1_000_000_000L, messageId = 1L;
        String messageBody = "مبلغ 200,000 ریال به حساب شما واریز شد، موجودی: 3,000,000 ریال";

        FixtureProvider(int mode) { this.mode = mode; }

        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] projection, String selection,
                String[] args, String order) {
            if (mode == 1 || (mode == 4 && ++queries == 2)) return null;
            if (mode == 2) throw new IllegalStateException("provider unavailable");
            if (args != null && args.length == 4) {
                MatrixCursor recent = new MatrixCursor(projection);
                if ((mode == 3 || mode == 4) && messagePresent
                        && messageDate >= Long.parseLong(args[0])
                        && (messageDate < Long.parseLong(args[1])
                            || (messageDate == Long.parseLong(args[2])
                                && messageId <= Long.parseLong(args[3]))))
                    recent.addRow(new Object[]{messageId, messageDate, "500095"});
                return recent;
            }
            MatrixCursor cursor = new MatrixCursor(new String[]{Telephony.Sms.ADDRESS, Telephony.Sms.BODY,
                Telephony.Sms.DATE, Telephony.Sms._ID}) {
                @Override public boolean onMove(int oldPosition, int newPosition) {
                    if (newPosition == failAtRow) throw new IllegalStateException("late cursor failure");
                    return super.onMove(oldPosition, newPosition);
                }
            };
            for (int i = newerNoiseRows; i > 0; i--) {
                long date = messageDate + i;
                long id = messageId + i;
                if (isSelected(date, id, args)) {
                    cursor.addRow(new Object[]{"5550199", "Synthetic non-bank message", date, id});
                }
            }
            // Match the real provider's (date, _id) incremental predicate, not an always-full fixture.
            boolean selected = isSelected(messageDate, messageId, args);
            if ((mode == 3 || mode == 4) && messagePresent && selected) cursor.addRow(new Object[]{"500095",
                messageBody, messageDate, messageId});
            if (selection == null) fullQueries++;
            else if (cursor.getCount() == 0) emptyIncrementalQueries++;
            return cursor;
        }
        private boolean isSelected(long date, long id, String[] args) {
            return args == null || date > Long.parseLong(args[0])
                || (date == Long.parseLong(args[1]) && id > Long.parseLong(args[2]));
        }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
        @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
            throw new UnsupportedOperationException();
        }
    }

    private Context withProvider(FixtureProvider provider) {
        return withProvider(context, provider);
    }

    static Context withProvider(Context context, FixtureProvider provider) {
        ProviderInfo info = new ProviderInfo();
        info.authority = "sms";
        provider.attachInfo(context, info);
        ContentResolver resolver = ContentResolver.wrap(provider);
        return new ContextWrapper(context) {
            @Override public ContentResolver getContentResolver() { return resolver; }
            @Override public int checkSelfPermission(String permission) {
                return PackageManager.PERMISSION_GRANTED;
            }
        };
    }
}
