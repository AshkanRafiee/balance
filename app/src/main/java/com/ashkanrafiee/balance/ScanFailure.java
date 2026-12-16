package com.ashkanrafiee.balance;

import android.content.Context;
import android.os.Build;
import android.system.ErrnoException;

import java.util.regex.Pattern;

/** Per-worker diagnostics. Never keep a Throwable, its message, stack, paths or scan data. */
final class ScanFailure {
    private static final ThreadLocal<ScanFailure> CURRENT = new ThreadLocal<>();
    private final ScanFailure parent;
    private Operation operation = Operation.UNKNOWN;
    private String causes = "NONE";
    private String database = "";

    private ScanFailure(ScanFailure parent) { this.parent = parent; }

    static void begin() { CURRENT.set(new ScanFailure(CURRENT.get())); }

    static void clear() {
        ScanFailure current = CURRENT.get();
        if (current == null || current.parent == null) CURRENT.remove();
        else CURRENT.set(current.parent);
    }

    static void at(Operation operation) {
        ScanFailure current = CURRENT.get();
        if (current != null) {
            current.operation = operation;
            current.causes = "NONE";
        }
    }

    // Both loops checkpoint the same stores. Identify the failing copy without recording paths.
    static void database(String name, boolean publishing) {
        ScanFailure current = CURRENT.get();
        if (current == null) return;
        String store = switch (name) {
            case TransactionStore.DB_NAME -> "TRANSACTIONS";
            case SourceStore.DB_NAME -> "SOURCES";
            case MetadataStore.DB_NAME -> "METADATA";
            case CommitmentStore.DB_NAME -> "COMMITMENTS";
            default -> "";
        };
        current.database = store.isEmpty() ? "" : (publishing ? ",PUBLISH_" : ",COPY_") + store;
    }

    static void databaseDone() {
        ScanFailure current = CURRENT.get();
        if (current != null) current.database = "";
    }

    // Fixed platform names only. Vendor and app-specific classes can have arbitrary names.
    private static final Pattern TYPE = Pattern.compile(
        "NONE|OTHER|SCRATCH|ErrnoException(:[0-9]{1,4})?|KeyStoreException:[0-9]{1,4}|"
        + "SQLite(DatabaseCorrupt|DatabaseLocked|TableLocked|CantOpenDatabase|Full"
        + "|ReadOnlyDatabase|Constraint|Abort|BlobTooBig|AccessPerm|OutOfMemory|BindOrColumnIndexOutOfRange"
        + "|DatatypeMismatch|Done|Misuse)?Exception|SQLiteDiskIOException|"
        + "(Security|FileNotFound|SyncFailed|EOF|ClassCast|IllegalState|IllegalArgument|NullPointer"
        + "|NumberFormat|IndexOutOfBounds|ArrayIndexOutOfBounds|Interrupted|Runtime|UnsupportedOperation"
        + "|Cancellation|OperationCanceled|CursorIndexOutOfBounds|CursorWindowAllocation|StaleData"
        + "|DeadObject|Remote|TransactionTooLarge|JSON|GeneralSecurity|KeyStore|UnrecoverableKey"
        + "|InvalidKey|KeyPermanentlyInvalidated|UserNotAuthenticated|Provider|NoSuchAlgorithm"
        + "|AEADBadTag|BadPadding|InvalidAlgorithmParameter|ShortBuffer|IllegalBlockSize)?Exception"
        + "|IOException|SQLException|OutOfMemoryError|StackOverflowError|LinkageError");

    static void caught(Throwable failure) {
        ScanFailure current = CURRENT.get();
        if (current == null || failure == null) return;
        try {
            StringBuilder causes = new StringBuilder();
            for (int i = 0; i < 6 && failure != null; i++, failure = failure.getCause()) {
                if (i > 0) causes.append('>');
                String type = failure instanceof ScanMessageBodies.Failure ? "SCRATCH"
                    : failure.getClass().getSimpleName();
                if (failure instanceof ErrnoException e && e.errno > 0 && e.errno < 10000)
                    type = "ErrnoException:" + e.errno;
                if (Build.VERSION.SDK_INT >= 33 && failure instanceof android.security.KeyStoreException e)
                    type = "KeyStoreException:" + e.getNumericErrorCode();
                causes.append(TYPE.matcher(type).matches() ? type : "OTHER");
            }
            current.causes = causes.toString();
        } catch (RuntimeException ignored) {
            current.causes = "OTHER";
        }
    }

    static String snapshot(Context context) {
        ScanFailure current = CURRENT.get();
        if (current == null) return "";
        String storage = "UNKNOWN";
        try {
            long available = context.getFilesDir().getUsableSpace();
            if (available > 0) storage = available < 64L * 1024 * 1024 ? "LOW" : "NORMAL";
        } catch (RuntimeException ignored) {
            // A storage failure is itself a likely reason for recording diagnostics.
        }
        ScanFailure outer = current;
        while (outer.parent != null) outer = outer.parent;
        return "," + current.operation.name() + "," + current.causes + ","
            + ScanDiagnostics.appVersionCode(context) + "," + Build.VERSION.SDK_INT + "," + storage
            + "," + (outer == current ? "UNKNOWN" : outer.operation.name()) + current.database;
    }

    static String describe(String[] fields) {
        if (fields.length == 4) return "";
        if (fields.length == 11 && !fields[10].matches(
                "(COPY|PUBLISH)_(TRANSACTIONS|SOURCES|METADATA|COMMITMENTS)")) return null;
        if ((fields.length != 10 && fields.length != 11)
                || !fields[6].matches("[0-9]{1,9}") || !fields[7].matches("[0-9]{1,3}")
                || !fields[8].matches("LOW|NORMAL|UNKNOWN")) return null;
        try {
            Operation.valueOf(fields[4]);
            Operation.valueOf(fields[9]);
        } catch (IllegalArgumentException unknown) {
            return null;
        }
        String[] causes = fields[5].split(">", -1);
        if (causes.length > 6) return null;
        for (String type : causes) if (!TYPE.matcher(type).matches()) return null;
        return ", operation=" + fields[4] + ", causes=" + fields[5]
            + ", failure_build=" + fields[6] + ", failure_api=" + fields[7]
            + ", free_space_64MiB=" + fields[8] + ", caller=" + fields[9]
            + (fields.length == 11 ? ", database=" + fields[10] : "");
    }

    enum Operation {
        UNKNOWN,
        BALANCE_CHECK_MIGRATION,
        BALANCE_CHECK_PERMISSION,
        BALANCE_CHECK_RESET,
        BALANCE_CHECK_RETRIES,
        BALANCE_CHECK_SCRATCH,
        BALANCE_CLOSE_SCRATCH,
        BALANCE_COMMIT,
        BALANCE_COMPARE_EXISTING,
        BALANCE_COPY_RESULT,
        BALANCE_DECRYPT,
        BALANCE_ENCRYPT,
        BALANCE_EXTRACT_AMOUNT,
        BALANCE_MERGE_WINDOW,
        BALANCE_MIGRATE_ACCOUNTS,
        BALANCE_MIGRATE_RETAINED,
        BALANCE_OPEN_SCRATCH,
        BALANCE_PARSE_ACCOUNT,
        BALANCE_PARSE_DATE,
        BALANCE_PARSE_STORE,
        BALANCE_PRUNE_WINDOW,
        BALANCE_QUERY_INBOX,
        BALANCE_READING_PROGRESS,
        BALANCE_READ_BODY,
        BALANCE_READ_CHECKPOINT,
        BALANCE_READ_EXISTING,
        BALANCE_READ_ROW,
        BALANCE_READ_STORE,
        BALANCE_READ_WINDOW,
        BALANCE_RECONCILE,
        BALANCE_REJECT_EMPTY,
        BALANCE_REPAIR_CAMPAIGN,
        BALANCE_RESOLVE_SENDER,
        BALANCE_SAVE_CHECKPOINT,
        BALANCE_SAVE_MIGRATION_RETRY,
        BALANCE_SAVING_PROGRESS,
        BALANCE_SELECT_LATEST,
        BALANCE_SERIALIZE,
        BALANCE_SOURCES_PENDING,
        BALANCE_SOURCE_REPLACEMENTS,
        BALANCE_SOURCE_RETRY,
        BALANCE_SPLIT_ACCOUNTS,
        BALANCE_STAGE_BODY,
        BALANCE_VERIFY_ARRIVAL,
        DASHBOARD_AWAIT_BALANCES,
        DASHBOARD_AWAIT_HISTORY,
        DASHBOARD_POST_RESULT,
        DASHBOARD_POST_SAVED,
        DASHBOARD_READ_BALANCES,
        DASHBOARD_READ_FALLBACK,
        DASHBOARD_REREAD,
        DASHBOARD_RESET,
        DASHBOARD_RESET_PROGRESS,
        DASHBOARD_SCAN_BALANCES,
        DASHBOARD_SCAN_HISTORY,
        DASHBOARD_WAIT_REFRESH,
        DOTTED_BALANCES,
        DOTTED_BEGIN_STAGE,
        DOTTED_CHECK_COMMITMENTS,
        DOTTED_CHECK_DATABASES,
        DOTTED_CHECK_EMPTY,
        DOTTED_CHECK_FILES,
        DOTTED_CHECK_GENERATIONS,
        DOTTED_CHECK_JOURNAL,
        DOTTED_FRESH_MARKER,
        DOTTED_HISTORY_BALANCE,
        DOTTED_METADATA,
        DOTTED_PUBLISH,
        DOTTED_RECENT_MOVEMENTS,
        DOTTED_RESIDUALS,
        DOTTED_RESOLVE,
        DOTTED_STAGE_MARKER,
        DOTTED_STAGE_PREFS,
        DOTTED_TRANSACTIONS,
        ENCRYPT_LEGACY_MOVEMENTS,
        ENCRYPT_LEGACY_SEEDS,
        GENERATION_CHECK_SOURCE_DB,
        GENERATION_CONFIRM_MANIFEST,
        GENERATION_COPY_DB,
        GENERATION_COPY_DB_DIR_SYNC,
        GENERATION_COPY_DB_SYNC,
        GENERATION_COPY_LEGACY_FILES,
        GENERATION_COPY_PREFS,
        GENERATION_COPY_PRESENCE,
        GENERATION_CREATE_STAGE,
        GENERATION_DB_CHECKPOINT,
        GENERATION_DB_CLEAN_SIDECARS,
        GENERATION_DB_DIR_SYNC,
        GENERATION_DB_OPEN,
        GENERATION_DB_SYNC,
        GENERATION_DB_VERIFY_JOURNAL,
        GENERATION_DB_VERIFY_WAL,
        GENERATION_MANIFEST_DIR_SYNC,
        GENERATION_MANIFEST_FINISH,
        GENERATION_MANIFEST_SYNC,
        GENERATION_MANIFEST_VERIFY,
        GENERATION_MANIFEST_WRITE_SYNC,
        GENERATION_PUBLISH_DB_SYNC,
        GENERATION_PUBLISH_MANIFEST,
        GENERATION_PUBLISH_MARKER,
        GENERATION_PUBLISH_PARENT_SYNC,
        GENERATION_PUBLISH_PREFS_COMMIT,
        GENERATION_PUBLISH_PREFS_SYNC,
        GENERATION_PUBLISH_TREE_SYNC,
        GENERATION_RESOLVE_ACTIVE,
        GENERATION_SOURCE_PREFS_FLUSH,
        GENERATION_STAGE_MARKER,
        GENERATION_STAGE_PARENT_SYNC,
        GENERATION_STAGE_PREFS_COMMIT,
        GENERATION_STAGE_PREFS_SYNC,
        GENERATION_STAGE_TREE_SYNC,
        HISTORY_APPEND_TRANSACTIONS,
        HISTORY_CHECK_DEFERRED,
        HISTORY_CHECK_EMPTY_CACHE,
        HISTORY_CHECK_MIGRATIONS,
        HISTORY_CHECK_PERMISSION,
        HISTORY_CHECK_REPLAY,
        HISTORY_CHECK_RESET,
        HISTORY_CHECK_RETRIES,
        HISTORY_CHECK_SCRATCH,
        HISTORY_CLEAR_MERCHANT_RETRY,
        HISTORY_CLEAR_OLD_PAGES,
        HISTORY_CLOSE_SCRATCH,
        HISTORY_DEDUPLICATE,
        HISTORY_DEFER_UPGRADE,
        HISTORY_DETECT_MERCHANTS,
        HISTORY_ENCRYPT_REPAIR_SEED,
        HISTORY_EXTRACT_CHANNEL,
        HISTORY_EXTRACT_REASON,
        HISTORY_FILTER_MESSAGE,
        HISTORY_GROUP_MESSAGES,
        HISTORY_INDEX_MOVEMENTS,
        HISTORY_INDEX_REPLAYS,
        HISTORY_LOAD_SEEDS,
        HISTORY_LOAD_SEED_DATES,
        HISTORY_MARK_MERCHANT_RETRY,
        HISTORY_MATCH_ACCOUNTS,
        HISTORY_MATCH_PRIOR_PARSE,
        HISTORY_MATCH_REPARSES,
        HISTORY_MATCH_REPLAY,
        HISTORY_MATCH_RESIDUALS,
        HISTORY_MERGE_CHANNELS,
        HISTORY_MERGE_NEW,
        HISTORY_MERGE_REASONS,
        HISTORY_MERGE_WINDOW,
        HISTORY_MIGRATE_ACCOUNTS,
        HISTORY_MIGRATE_METADATA,
        HISTORY_MIGRATE_NOTES,
        HISTORY_OPEN_SCRATCH,
        HISTORY_PARSE_DATE,
        HISTORY_PARSE_MOVEMENT,
        HISTORY_PENDING_MERCHANTS,
        HISTORY_PENDING_METADATA,
        HISTORY_PENDING_NOTES,
        HISTORY_PLACE_CHAINS,
        HISTORY_PREPARE_CHECKPOINT,
        HISTORY_QUERY_INBOX,
        HISTORY_READING_PROGRESS,
        HISTORY_READ_BODY,
        HISTORY_READ_CHECKPOINT,
        HISTORY_READ_DEFERRED,
        HISTORY_READ_LEGACY_METADATA,
        HISTORY_READ_NOTES,
        HISTORY_READ_NOTE_PROVENANCE,
        HISTORY_READ_PRIOR_PARSES,
        HISTORY_READ_REPAIR_SEED,
        HISTORY_READ_ROW,
        HISTORY_READ_SCRATCH,
        HISTORY_READ_TRANSACTIONS,
        HISTORY_READ_WINDOW,
        HISTORY_REBUILD,
        HISTORY_RECONCILE,
        HISTORY_REMOVE_MERCHANTS,
        HISTORY_REORDER_CHAINS,
        HISTORY_REORDER_STORED,
        HISTORY_REPAIR_CAMPAIGN,
        HISTORY_REPLACE_TRANSACTIONS,
        HISTORY_RESOLVE_ACCOUNT,
        HISTORY_RESOLVE_NOTES,
        HISTORY_RESOLVE_SENDER,
        HISTORY_RESTORE_SEED,
        HISTORY_RETAIN_SEEDS,
        HISTORY_RETAIN_UNSEEN,
        HISTORY_RETRY_DETECTION,
        HISTORY_RETRY_MERCHANTS,
        HISTORY_RETRY_MERCHANT_SAVE,
        HISTORY_SAVE_CHECKPOINT,
        HISTORY_SAVE_DEFERRED,
        HISTORY_SAVE_EMPTY_CHECKPOINT,
        HISTORY_SAVE_MERCHANTS,
        HISTORY_SAVE_REPAIR_SEED,
        HISTORY_SAVE_SEEDS,
        HISTORY_SAVING_PROGRESS,
        HISTORY_SORT_MESSAGES,
        HISTORY_SOURCES_PENDING,
        HISTORY_SOURCE_RETRY,
        HISTORY_STAGE_BODY,
        HISTORY_STAGE_METADATA,
        HISTORY_STAGE_NOTES,
        HISTORY_UPDATE_SEED,
        INBOX_MOVE_CURSOR,
        METADATA_CHECK_LEGACY_MARKER,
        METADATA_CHECK_OWNER,
        METADATA_COPY_DOTTED_KEYS,
        METADATA_CREATE_INDEX_KEY,
        METADATA_CREATE_ROW_KEY,
        METADATA_DB_BEGIN,
        METADATA_DB_COMMIT,
        METADATA_DB_CREATE_SCHEMA,
        METADATA_DB_OPEN,
        METADATA_DB_UPGRADE_SCHEMA,
        METADATA_DB_WORK,
        METADATA_IMPORT_LEGACY,
        METADATA_INIT_OWNER,
        METADATA_NORMALIZE_DOTTED_KEYS,
        METADATA_OPEN_SESSION,
        METADATA_OWNER_PREFS_COMMIT,
        METADATA_PREFS_CLEANUP,
        METADATA_PROTECT_DOTTED_KEYS,
        METADATA_READ_PREFS,
        METADATA_RESOLVE_GENERATION,
        METADATA_WRITE_LEGACY_MARKER,
        ONBOARDING_PREPARE_BALANCES,
        ONBOARDING_PREPARE_HISTORY,
        REREAD_CHECK_PERMISSION,
        REREAD_CLEAR_CHECKPOINTS,
        RESET_CHECK_PENDING,
        RESET_COMMITMENTS,
        RESET_COMMIT_DATA,
        RESET_DATA_PREFS,
        RESET_EXPORT_STAGING,
        RESET_HISTORY_WARMUP,
        RESET_LEGACY_DATA,
        RESET_METADATA,
        RESET_PREPARE_GENERATION,
        RESET_READ_MARKER,
        RESET_RECOVER_MARKER,
        RESET_REMINDERS,
        RESET_RESTORE_MARKER,
        RESET_ROLLBACK_GENERATIONS,
        RESET_SCAN_PREFS,
        RESET_SOURCES,
        RESET_TRANSACTIONS,
        RESET_TRANSACTION_PAGES,
        RESET_WRITE_MARKER,
        SAVE_CAMPAIGN_RETRY,
        SAVE_RECENT_MOVEMENTS,
        SOURCE_BEGIN_BATCH,
        SOURCE_CAPTURE_MESSAGE,
        SOURCE_CHECK_RETRY,
        SOURCE_COMMIT_BATCH,
        SOURCE_OBSERVE_BALANCE,
        SOURCE_OBSERVE_TRANSACTION,
        SOURCE_PROBE_STORE,
        SOURCE_READ_PENDING,
        SOURCE_RECONCILE_PENDING,
        SOURCE_SAVE_PENDING,
        SOURCE_SAVE_RETRY
    }
}
