package com.ashkanrafiee.balance;

import com.ashkanrafiee.balance.ScanFailure.Operation;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import org.json.JSONObject;
import org.json.JSONArray;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Repairs dotted account whitespace and folds identified Wepod slots into Pasargad.
 * Raw sources and their historical observations are deliberately not rewritten. */
final class DottedAccountMigration {
    private static final String KEY_WHITESPACE_COMPLETE = "dotted_account_whitespace_v1";
    static final String KEY_COMPLETE = "pasargad_account_identity_v2";
    private static final Pattern ACCOUNT = Pattern.compile(
        "([0-9]{1,4}\\.[0-9]{1,6}\\.[0-9]{6,12}\\.[0-9]{1,3})[ \\t\\n\\x0B\\f\\r]*");

    private DottedAccountMigration() {}

    static String account(String bank, String value) {
        if (value == null || (!"Pasargad".equals(bank) && !"Wepod".equals(bank))) return value;
        Matcher match = ACCOUNT.matcher(value);
        return match.matches() ? match.group(1) : value;
    }

    /** Returns the same instance when neither part of the identity needs repair. */
    static Transaction transaction(Transaction old) {
        String canonical = account(old.bank, old.account);
        String bank = BankIdentity.bank(old.bank, canonical);
        return Objects.equals(bank, old.bank) && Objects.equals(canonical, old.account) ? old
            : new Transaction(bank, canonical, old.date, old.amount, old.balance,
                old.sig, old.content);
    }

    /** Also used at the exclusion boundary: plain bank slots never acquire an account. */
    static String storageKey(String key) {
        int separator = key.indexOf('|');
        if (separator < 0) return key;
        String bank = key.substring(0, separator);
        String canonical = account(bank, key.substring(separator + 1));
        return BalanceData.storageKey(BankIdentity.bank(bank, canonical), canonical);
    }

    /** Sigless metadata may survive even after its transaction was removed by reset(false). */
    static String metadataKey(String key) {
        return metadataKey(key, false);
    }

    static String metadataKey(String key, boolean whitespaceComplete) {
        String[] fields = key.split("\\|", -1);
        if (fields.length != 4 || !fields[1].matches("-?[0-9]+")
                || !fields[2].matches("-?[0-9]+")) return key;
        String canonical = account(fields[0], fields[3]);
        if (whitespaceComplete && !canonical.equals(fields[3])) return key;
        String bank = BankIdentity.bank(fields[0], canonical);
        if (Objects.equals(bank, fields[0]) && Objects.equals(canonical, fields[3])) return key;
        return bank + "|" + fields[1] + "|" + fields[2] + "|" + canonical;
    }

    /** Worker scan lifecycle hook. The marker makes subsequent calls constant-time. */
    static boolean ensure(Context context) throws Exception {
        return ensure(context, null);
    }

    /** Per-call failure seam; no global mutable hook survives a data reset. */
    static boolean ensure(Context context, DataGeneration.PublishHook hook) throws Exception {
        synchronized (BalanceData.class) {
            ScanFailure.at(Operation.DOTTED_RESOLVE);
            Context active = DataGeneration.context(context);
            SharedPreferences prefs = active.getSharedPreferences(BalanceData.PREFS_DATA,
                Context.MODE_PRIVATE);
            if (prefs.getBoolean(KEY_COMPLETE, false)) return false;
            ScanFailure.at(Operation.DOTTED_CHECK_EMPTY);
            if (isFresh(active, prefs)) {
                ScanFailure.at(Operation.DOTTED_FRESH_MARKER);
                if (!prefs.edit().putBoolean(KEY_COMPLETE, true).commit()) {
                    // Even a failed commit updates SharedPreferences' in-memory map.
                    prefs.edit().remove(KEY_COMPLETE).commit();
                    throw new Exception("account migration marker could not be saved");
                }
                return false;
            }
            ScanFailure.at(Operation.DOTTED_BEGIN_STAGE);
            try (DataGeneration.Stage stage = DataGeneration.beginStage(context)) {
                stage.setPublishHookForTests(hook);
                boolean changed = normalizeStage(stage.context());
                ScanFailure.at(Operation.DOTTED_PUBLISH);
                stage.publish();
                return changed;
            }
        }
    }

    /** Prove absence before writing directly. Any unknown data preference (including a generation
     * selector), legacy page, receipt or orphan DB sidecar keeps the normal staged checks. */
    static boolean isFresh(Context active, SharedPreferences prefs) throws IOException {
        Map<String, ?> values = prefs.getAll();
        Object owner = values.get(CommitmentStore.KEY_COMMITMENT_STORE_TOKEN);
        if (!values.isEmpty() && (values.size() != 1 || !(owner instanceof String)
                || ((String) owner).isEmpty())) return false;
        ScanFailure.at(Operation.DOTTED_CHECK_FILES);
        for (String file : entries(active.getFilesDir()))
            if (file.startsWith("transactions_page_v2_")) return false;
        ScanFailure.at(Operation.DOTTED_CHECK_GENERATIONS);
        File noBackup = active.getNoBackupFilesDir();
        for (String name : entries(noBackup)) {
            if (name.equals("balance_transactions.present") || name.equals("balance_sources.present")
                    || name.startsWith(DataGeneration.MANIFEST_NAME)) return false;
            // Aborting a stage removes the child, not its parent.
            if (name.equals(DataGeneration.GENERATIONS_DIRECTORY)
                    && entries(new File(noBackup, name)).length != 0) return false;
        }
        ScanFailure.at(Operation.DOTTED_CHECK_DATABASES);
        File commitments = active.getDatabasePath(CommitmentStore.DB_NAME);
        if (commitments == null) throw new IOException("database path unavailable");
        File directory = commitments.getParentFile();
        for (String name : entries(directory)) {
            if (name.startsWith(TransactionStore.DB_NAME) || name.startsWith(MetadataStore.DB_NAME)
                    || name.startsWith(SourceStore.DB_NAME)) return false;
            if (!name.startsWith(CommitmentStore.DB_NAME)) continue;
            if (owner == null) return false;
            if (name.equals(CommitmentStore.DB_NAME)) continue;
            if (!name.equals(CommitmentStore.DB_NAME + "-journal")) return false;
            ScanFailure.at(Operation.DOTTED_CHECK_JOURNAL);
            if (!DataGeneration.inactiveJournal(new File(directory, name))) return false;
        }
        if (owner == null) return true;
        // The dashboard can initialize commitments before the first scan. Inspect only; never
        // let the default SQLite corruption handler delete a suspect store during this probe.
        if (!commitments.isFile()) return false;
        ScanFailure.at(Operation.DOTTED_CHECK_COMMITMENTS);
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(commitments.getPath(), null,
                SQLiteDatabase.OPEN_READONLY, ignored -> {
                    throw new SQLiteException("commitment database is corrupt; preserved");
                })) {
            return DatabaseUtils.queryNumEntries(db, CommitmentStore.TABLE) == 0
                && DatabaseUtils.queryNumEntries(db, CommitmentStore.SETTLEMENT_TABLE) == 0
                && DatabaseUtils.queryNumEntries(db, "store_meta", "key='owner' AND value=?",
                    new String[]{(String) owner}) == 1
                && DatabaseUtils.queryNumEntries(db, "store_meta",
                    "key LIKE 'deleted:%' OR key='legacy_digest'") == 0;
        } catch (SQLiteException uncertain) {
            return false;
        }
    }

    private static String[] entries(File directory) throws IOException {
        String[] names = directory == null ? null : directory.list();
        if (names == null) throw new IOException("migration directory unavailable");
        return names;
    }

    /** Called inside restore's existing stage even if the local one-time marker is already set.
     * Old backups can reintroduce padded accounts and orphan metadata independently of scans. */
    static boolean normalizeStage(Context stage) throws Exception {
        synchronized (BalanceData.class) {
            ScanFailure.at(Operation.DOTTED_STAGE_PREFS);
            boolean initial = !DataGeneration.dataPrefs(stage).getBoolean(KEY_COMPLETE, false);
            ScanFailure.at(Operation.DOTTED_BALANCES);
            boolean changed = normalizeBalances(stage);
            ScanFailure.at(Operation.DOTTED_TRANSACTIONS);
            changed |= TransactionStore.normalizeDottedAccounts(stage);
            // Old originals are archives after this first copy, not a standing instruction to
            // repopulate a note/tag the user later cleared. Restore handles selected incoming rows.
            if (initial) {
                // On an upgrade from v1, padded originals are archives. Only the unpadded
                // Wepod annotations are live, and the user may have cleared those since v1.
                boolean whitespaceComplete = DataGeneration.dataPrefs(stage)
                    .getBoolean(KEY_WHITESPACE_COMPLETE, false);
                ScanFailure.at(Operation.DOTTED_METADATA);
                changed |= MetadataStore.copyNormalizedDottedKeys(stage, whitespaceComplete);
                ScanFailure.at(Operation.DOTTED_RESIDUALS);
                changed |= normalizeResiduals(stage, whitespaceComplete);
            }
            ScanFailure.at(Operation.DOTTED_RECENT_MOVEMENTS);
            changed |= normalizeCache(stage, BalanceData.KEY_RECENT_MOVEMENTS, true);
            ScanFailure.at(Operation.DOTTED_HISTORY_BALANCE);
            changed |= normalizeCache(stage, BalanceData.KEY_HISTORY_LAST_BALANCE, false);
            ScanFailure.at(Operation.DOTTED_STAGE_MARKER);
            SharedPreferences.Editor editor = DataGeneration.dataPrefs(stage).edit()
                .putBoolean(KEY_COMPLETE, true);
            if (!editor.commit()) throw new Exception("account migration marker could not be saved");
            return changed;
        }
    }

    /** Identity repair only: unrelated seeds/windows and every movement's date are preserved. */
    private static boolean normalizeCache(Context context, String preference, boolean windows)
            throws Exception {
        SharedPreferences prefs = DataGeneration.dataPrefs(context);
        String stored = prefs.getString(preference, null);
        if (stored == null) return false;
        JSONObject original = new JSONObject(stored.startsWith("{") ? stored
            : BalanceData.decryptStorePayload(stored));
        ArrayList<String> keys = new ArrayList<>();
        java.util.Iterator<String> iterator = original.keys();
        while (iterator.hasNext()) keys.add(iterator.next());
        Collections.sort(keys, (a, b) -> {
            boolean ac = a.equals(storageKey(a));
            boolean bc = b.equals(storageKey(b));
            return ac == bc ? a.compareTo(b) : ac ? -1 : 1;
        });
        JSONObject normalized = new JSONObject();
        boolean changed = false;
        for (String key : keys) {
            String destination = storageKey(key);
            changed |= !key.equals(destination);
            Object incoming = original.get(key);
            if (!normalized.has(destination)) normalized.put(destination, incoming);
            else if (windows) {
                JSONArray target = normalized.getJSONArray(destination);
                JSONArray rows = original.getJSONArray(key);
                // This is not transaction deduplication: equal amounts/dates stay distinct.
                for (int i = 0; i < rows.length(); i++) target.put(rows.get(i));
            } else {
                JSONObject target = normalized.optJSONObject(destination);
                JSONObject candidate = original.optJSONObject(key);
                long targetDate = target == null ? Long.MIN_VALUE : target.optLong("d", Long.MIN_VALUE);
                long candidateDate = candidate == null ? Long.MIN_VALUE : candidate.optLong("d", Long.MIN_VALUE);
                if (candidateDate > targetDate) normalized.put(destination, incoming);
            }
        }
        if (changed && !prefs.edit().putString(preference,
                BalanceData.encryptStorePayload(normalized.toString())).commit())
            throw new Exception("account cache repair could not be saved");
        return changed;
    }

    /** Only invoked for selected incoming note provenance, never for unrelated restore sections. */
    static boolean importResidual(Context context, Residual original, Boolean incomingArchive)
            throws Exception {
        Residual canonical = residual(original);
        if (canonical == original) return false;
        // Provenance is accepted only when its destination note already exists.
        boolean changed = MetadataStore.copyImportedDottedNote(context, BalanceData.noteKey(original),
            BalanceData.noteKey(canonical), incomingArchive == null);
        return BalanceData.mergeResidualNoteProvenance(context, canonical) | changed;
    }

    private static Residual residual(Residual old) {
        String canonical = account(old.bank, old.account);
        String bank = BankIdentity.bank(old.bank, canonical);
        return Objects.equals(bank, old.bank) && Objects.equals(canonical, old.account) ? old
            : new Residual(bank, canonical, old.fromDate, old.toDate, old.amount, old.movements);
    }

    private static boolean normalizeBalances(Context context) throws Exception {
        LinkedHashMap<String, Bank> previous = BalanceData.read(context);
        BalanceData.stageWepodExclusions(context, previous);
        LinkedHashMap<String, Bank> normalized = new LinkedHashMap<>();
        ArrayList<String> keys = new ArrayList<>(previous.keySet());
        // Canonical spelling wins equal timestamps, then lexical original spelling. Never sum.
        Collections.sort(keys, (a, b) -> {
            boolean aCanonical = a.equals(storageKey(a));
            boolean bCanonical = b.equals(storageKey(b));
            return aCanonical == bCanonical ? a.compareTo(b) : aCanonical ? -1 : 1;
        });
        boolean changed = false;
        for (String key : keys) {
            Bank old = previous.get(key);
            String canonicalKey = storageKey(key);
            String canonicalAccount = account(old.name, old.account);
            changed |= !key.equals(canonicalKey) || !Objects.equals(old.account, canonicalAccount);
            Bank candidate = new Bank(BalanceData.bankOfKey(canonicalKey), old.amount, old.date,
                old.sender, canonicalAccount);
            Bank existing = normalized.get(canonicalKey);
            if (existing == null || candidate.date > existing.date) normalized.put(canonicalKey, candidate);
        }
        if (changed && !BalanceData.write(context, normalized))
            throw new Exception("account balances could not be migrated");
        return changed;
    }

    private static boolean normalizeResiduals(Context context, boolean whitespaceComplete) throws Exception {
        SharedPreferences prefs = DataGeneration.dataPrefs(context);
        String stored = prefs.getString(BalanceData.KEY_RESIDUAL_NOTE_PROVENANCE, null);
        if (stored == null) return false;
        // Parse strictly: a failed read must abort the stage, not replace provenance with a subset.
        JSONObject encoded = new JSONObject(BalanceData.decryptStorePayload(stored));
        Map<String, String> aliases = new LinkedHashMap<>();
        ArrayList<String> keys = new ArrayList<>();
        java.util.Iterator<String> iterator = encoded.keys();
        while (iterator.hasNext()) keys.add(iterator.next());
        Collections.sort(keys);
        boolean changed = false;
        for (String key : keys) {
            JSONObject object = new JSONObject(encoded.getString(key));
            String bank = object.getString("bank");
            String oldAccount = object.has("account") && !object.isNull("account")
                ? object.getString("account") : null;
            Residual old = new Residual(bank, oldAccount, object.getLong("from"),
                object.getLong("to"), object.getLong("amount"), object.getInt("movements"));
            Residual canonical = residual(old);
            if (canonical == old) continue;
            if (whitespaceComplete && !Objects.equals(oldAccount, canonical.account)) continue;
            if (!key.equals(BalanceData.noteKey(old)))
                throw new Exception("residual provenance identity mismatch");
            String destination = BalanceData.noteKey(canonical);
            aliases.put(key, destination);
            if (!encoded.has(destination)) {
                object.put("bank", canonical.bank).put("account", canonical.account);
                encoded.put(destination, object.toString());
                changed = true;
            }
        }
        changed |= MetadataStore.copyKeysPreservingSources(context, aliases);
        // Keep original provenance too: conflicting notes remain recoverable under their old keys.
        if (changed && !prefs.edit().putString(BalanceData.KEY_RESIDUAL_NOTE_PROVENANCE,
                BalanceData.encryptStorePayload(encoded.toString())).commit())
            throw new Exception("residual provenance migration could not be saved");
        return changed;
    }
}
