package com.ashkanrafiee.balance;

import com.ashkanrafiee.balance.ScanFailure.Operation;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.Telephony;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import com.ashkanrafiee.balance.ScanSupportDetails.Attempt;
import com.ashkanrafiee.balance.ScanSupportDetails.Pass;
import com.ashkanrafiee.balance.ScanSupportDetails.Stage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONObject;

final class BalanceData {
    static final String PREFS_DATA = "balance_data";
    static final String KEY_BALANCES = "balances";
    static final String KEY_TRANSACTIONS = "transactions";
    private static final String KEY_TRANSACTIONS_MANIFEST = "transactions_manifest_v2";
    private static final String TRANSACTION_PAGE_PREFIX = "transactions_page_v2_";
    private static final int TRANSACTION_PAGE_SIZE = 1000;
    static final String KEY_TRANSACTION_STORE_TOKEN = "transaction_store_token";
    static final String KEY_TX_NOTES = "transaction_notes";
    /** The reasons the bank itself stated, keyed exactly like the notes. Kept in a store of its own so
     *  a detected reason can never overwrite what the user wrote — and never touches it at all. */
    static final String KEY_TX_REASONS = "transaction_reasons";
    /** The channels the bank itself stated, keyed exactly like the notes and kept in a store of their
     *  own, for the same reason: a stated channel is a fact about the message, never something the user
     *  wrote, and a note must be able to clear without taking it with it. */
    static final String KEY_TX_CHANNELS = "transaction_channels";
    /** User-created tags keyed exactly like notes, with each transaction holding an ordered list. */
    static final String KEY_TX_TAGS = "transaction_tags";
    /** User-created commitments (loans, debts, subscriptions and the like), stored as one JSON
     *  array under this key. */
    static final String KEY_COMMITMENTS = "commitments";
    /** Historical metadata limits retained for source compatibility; they are not storage caps. */
    @Deprecated static final int MAX_NOTE_LENGTH = 500;
    @Deprecated static final int MAX_TAG_LENGTH = 64;
    @Deprecated static final int MAX_TAGS_PER_TRANSACTION = 32;
    @Deprecated static final int MAX_TAG_ENTRIES = 100_000;
    @Deprecated static final int MAX_BALANCE_ENTRIES = 10_000;
    static final String PREFS_PREF = "balance_preferences";
    static final String KEY_HIDDEN = "balances_hidden";
    static final String KEY_WIDGET_HIDDEN = "widget_balances_hidden";
    static final String KEY_AUTO_HIDE = "balances_auto_hide";
    static final String KEY_SCANNED_THROUGH = "scanned_through";
    static final String KEY_SCANNED_RAW_THROUGH = "scanned_raw_through";
    static final String KEY_SCANNED_ID = "scanned_id";
    static final String KEY_RULES_VERSION = "rules_version";
    private static final String KEY_ZAMIN_BALANCE_RETRY = "zamin_balance_retry";
    static final String KEY_HISTORY_THROUGH = "history_through";
    static final String KEY_HISTORY_RAW_THROUGH = "history_raw_through";
    static final String KEY_HISTORY_ID = "history_id";
    static final String KEY_HISTORY_RULES_VERSION = "history_rules_version";
    /** Consecutive incomplete source-evidence scans per scanner. While set, the watermark is held
     *  back so the evidence batch is retried; past the retry budget below the core watermark
     *  advances anyway so a permanently broken evidence store cannot make every refresh redo a
     *  full-cost scan forever. */
    static final String KEY_SOURCE_FAILURE_BALANCE = "source_failures";
    static final String KEY_SOURCE_FAILURE_HISTORY = "source_failures_history";
    /** Encrypted identities of uncaptured physical messages, independent of the core cursors. */
    static final String KEY_SOURCE_PENDING_BALANCE = "source_pending_balance";
    static final String KEY_SOURCE_PENDING_HISTORY = "source_pending_history";
    static final String KEY_SOURCE_RETRY_BALANCE = "source_retry_balance";
    static final String KEY_SOURCE_RETRY_HISTORY = "source_retry_history";
    private static final long SOURCE_RECOVERY_INTERVAL_MS = 5 * 60_000L;
    /** Source-evidence retries before the core watermark advances anyway (see above). */
    static final int MAX_SOURCE_FAILURE_RETRIES = 3;
    /** Which schema generation of the stored history this build writes. Bumped when existing
     *  entries have to be rebuilt from the inbox to acquire a datum older entries lack — today the
     *  balance each movement reported ({@link Transaction#balance}), without which {@link Residual}
     *  cannot prove a missing message. Tracked beside {@link #KEY_HISTORY_RULES_VERSION} rather than
     *  folded into it, so a schema change never masquerades as a change of parsing rules. */
    static final String KEY_HISTORY_SCHEMA = "history_schema";
    static final int HISTORY_SCHEMA = 2;
    static final String KEY_HISTORY_LAST_BALANCE = "history_last_balance";
    /** Encrypted residual-note aliases staged before a transaction commit, so a process death cannot
     * leave the note orphaned between the transaction store and metadata store writes. */
    static final String KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS = "pending_residual_note_migrations";
    /** Encrypted residual brackets retained with notes across reset(false). */
    static final String KEY_RESIDUAL_NOTE_PROVENANCE = "residual_note_provenance";
    /** Encrypted aliases for all transaction metadata during a full rebuild. */
    static final String KEY_PENDING_TRANSACTION_METADATA_MIGRATIONS =
        "pending_transaction_metadata_migrations";
    /** A source-evidence read failed after movements were saved; retry merchant enrichment even
     * when the inbox has no newer SMS. */
    static final String KEY_MERCHANT_EVIDENCE_PENDING = "merchant_evidence_pending";
    static final String KEY_EXCLUDED = "excluded_banks";
    private static final String KEY_EXCLUSIONS_MERGED = "wepod_exclusions_merged";
    private static final String KEY_EXCLUSION_LOSERS = "wepod_exclusion_losers";
    static final String KEY_SORT = "sort_mode";
    /** Durable reset state; a surviving marker means the next scan must retry cleanup first. */
    static final String KEY_RESET_IN_PROGRESS = "reset_in_progress";
    static final String KEY_RESET_ALSO_NOTES = "reset_also_notes";
    static final String KEY_STALE_DAYS = "stale_days";
    static final String KEY_EXPAND_ALL_HISTORY = "expand_all_history";
    /** Whether the optional commitments summary card is shown below the balance card. It is on
     *  by default so the empty state can introduce the feature without forcing the full screen
     *  on users who never add a commitment. */
    static final String KEY_SHOW_COMMITMENTS = "show_commitments";
    static final String KEY_SHOW_INSIGHTS = "show_insights";
    static final String KEY_DETECT_INTERNAL_TRANSFERS = "detect_internal_transfers";
    /** Unlock flag for the hidden debug menu (seven taps on the About version). Unlock-only:
     *  once visible it stays visible, so diagnostics are reachable when they are needed. */
    static final String KEY_DEBUG_MENU_UNLOCKED = "debug_menu_unlocked";
    static final int DEFAULT_STALE_DAYS = 14;
    static final String KEY_ONBOARDING_SEEN = "onboarding_seen";

    /** Sort modes for the bank list. Each pair (balance / update date) has a reverse variant so
     *  re-selecting the same sort flips its direction. The list is always sorted; fresh installs
     *  default to highest balance first. */
    static final int SORT_BALANCE_HIGH = 1;
    static final int SORT_BALANCE_LOW = 2;
    static final int SORT_DATE_RECENT = 3;
    static final int SORT_DATE_OLDEST = 4;

    /** Read at scan time: preference access must not initialize the bank rule tables. */
    static int historyRulesVersion() {
        return BankRules.VERSION;
    }

    /** Persisted recent-movement window for balance-chain reconciliation across split scans. */
    static final String KEY_RECENT_MOVEMENTS = "recent_movements";
    private static final long RECENT_WINDOW_MS = 5 * 60 * 1000;
    private static final String KEY_BLU_BALANCE_REPAIR_RETRY = "blu_balance_repair_retry";
    private static final String KEY_BLU_HISTORY_REPAIR_RETRY = "blu_history_repair_retry";
    private static final String KEY_BLU_DEFERRED_HISTORY = "blu_deferred_history";
    private static final long BLU_CAMPAIGN_FALSE_BALANCE = 2L;
    /** Maximum gap accepted when a verified bank authorization layout omits its own clock. A narrow
     * window is intentional: amount-only matching must fail closed rather than attach to a later
     * same-value payment. */
    private static final long CLOCKLESS_AUTHORIZATION_WINDOW_MS = 5 * 60 * 1000L;
    private static final int MAX_RECENT_ENTRIES = 16;

    /** True while a history re-scan is running, so a second trigger (app open + history open) is a
     *  no-op instead of a duplicate pass. */
    static volatile boolean HISTORY_SCANNING;

    private static final List<Runnable> historyListeners = new ArrayList<>();

    private static final String TAG = "BalanceData";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "balance_enc_key";
    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;

    /** Initialized on the first SMS parse, independently of preferences and stored balances. */
    private static final class SmsPatterns {
        private static final Pattern otp = Pattern.compile(
            "(?<![\u0621-\u0640A-Za-z])" +
            "(?:\u0631\u0645\u0632|\u067e\u0648\u06cc\u0627" +
            "|\u06a9\u062f \\s*\u062a\u0627\u06cc\u06cc\u062f" +
            "|\u06a9\u062f \\s*\u062a\u0623\u06cc\u06cc\u062f" +
            "|otp|code)",
            Pattern.CASE_INSENSITIVE);
        /** The transaction amount in a money-movement message. Most banks write it after the "مبلغ"
         *  (amount) label, possibly with an explicit sign (some banks, e.g. Parsian, write "مبلغ:500,000-"
         *  where the trailing minus marks a withdrawal). */
        private static final Pattern amountLabel = Pattern.compile(
            "(?:\u0645\u0628\u0644\u063A)[^\\d]{0,12}?([+-]?\\s*[0-9][0-9,]*\\s*[+-]?)");
        private static final Pattern mofidHamiMovement = Pattern.compile(
            "(?m)^[ \\t]*(واریز|برداشت)[ \\t]+مبلغ(?:[ \\t]+|[ \\t]*:[ \\t]*)"
                + "([0-9][0-9,]*)[ \\t]*ریال[ \\t]*\\r?$");
        private static final Pattern mofidHamiFeeLine = Pattern.compile(
            "(?m)^[ \\t]*کارمزد(?=[\\p{P}\\p{Z}\\t]|$)[^\\r\\n]*");
        private static final Pattern sepahOnlinePurchase = Pattern.compile(
            "\\A[ \\t]*بانک[ \\t]+سپه[ \\t]*(?:\\r\\n|[\\r\\n])"
                + "[ \\t]*خرید[ \\t]+اینترنتی[ \\t]*:[ \\t]*"
                + "([0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)[ \\t]*(?:ریال[ \\t]*)?(?=[\\r\\n]|\\z)");
        /** The amount written directly after a deposit/withdrawal label, as Tejarat does with
         *  "برداشت: 490,098,000 ریال". Matching one of these also resolves the direction: a label that
         *  feeds the amount is authoritative, so a payment-method word like "پرداخت" in the same message
         *  does not make a deposit look ambiguous. A label must stay on the amount's line so a
         *  sentence ending in a movement word cannot consume the following balance line. */
        private static final Pattern depositLabel = Pattern.compile(
            "(?:\u0648\u0627\u0631\u06CC\u0632)[^\\d\\r\\n]{0,12}?([0-9][0-9,]*)");
        private static final Pattern withdrawalLabel = Pattern.compile(
            "(?:\u0628\u0631\u062F\u0627\u0634\u062A)[^\\d\\r\\n]{0,12}?([0-9][0-9,]*)");
        /** A bare number standing next to "ریال" (e.g. Blu's "400,000 ریال از حساب شما پرید"). The stated
         *  resulting balance is removed first, so this captures the moved amount rather than the balance. */
        private static final Pattern rialAmount = Pattern.compile("([0-9][0-9,]*)\\s*\u0631\u06CC\u0627\u0644");
        /** A bare, signed amount standing at the start of the message, as Resalat writes it
         *  ("-200,000,000" on its own line, resulting balance on the last). The explicit sign tells the
         *  direction, so no label or keyword is needed. */
        private static final Pattern signedAmount = Pattern.compile(
            "(?m)^[ \\t\\u202A-\\u202E]*([+-])[ \\t]*([0-9][0-9,]*)[ \\t\\u202A-\\u202E]*$");
        /** A bare, signed amount on its own line with the sign after the number, as Mehr Iran writes it
         *  ("400,000-" on its own line, resulting balance on the last). Allowing RTL bidi marks around
         *  the amount and holding the whole line to the shape "digits, optional sign" keeps unsigned
         *  balances, account lines and date lines from matching; the explicit sign gives the direction. */
        private static final Pattern bareSignedAmount = Pattern.compile(
            "(?m)^[ \\t\\u202A-\\u202E]*([0-9][0-9,]*)[ \\t\\u202A-\\u202E]*([+-])[ \\t\\u202A-\\u202E]*$");
        /** A bare, signed amount followed by "ریال" on its own line, as Eghtesad Novin writes it
         *  ("-3,100,000ريال" under its "برداشت:" account line). Resolved with the whole-line signed
         *  shapes before the deposit/withdrawal label scan, so that scan never mistakes the account's
         *  own digits ("برداشت: 126-…") for the movement amount. The whole-line anchors keep the
         *  labeled balance, account, phone and date lines out, and the explicit sign gives the
         *  direction with no keyword needed. */
        private static final Pattern signedRialAmount = Pattern.compile(
            "(?m)^[ \\t\\u200C\\u200D\\u200E\\u200F\\u202A-\\u202E]*([+-])[ \\t\\u200C\\u200D\\u200E\\u200F\\u202A-\\u202E]*([0-9][0-9,]*)[ \\t\\u200C\\u200D\\u200E\\u200F\\u202A-\\u202E]*\u0631\u06CC\u0627\u0644[ \\t\\u200C\\u200D\\u200E\\u200F\\u202A-\\u202E]*$");
        /** A line of "<label>:<amount><sign>" where the sign trails the number, as Melli writes it
         *  ("انتقالي:1,000,000-", "خريداينترنتي:7,600,000-", "حواله پل:7,700,000+"). The line ending in
         *  an explicit sign distinguishes the moved amount from balances and account numbers (which are
         *  unsigned), and the sign itself carries the direction — so "حواله پل:7,700,000+" is a deposit
         *  even though "حواله" is a withdrawal keyword. */
        private static final Pattern labeledSignedAmount = Pattern.compile(
            "(?m)^([^\\r\\n:0-9][^\\r\\n:]{0,39}):[ \\t]*([0-9][0-9,]*)[ \\t]*([+-])[ \\t]*$");
        /** Refah's glued purchase/card labels, whose trailing sign gives the direction ("خرید…-" /
         *  "کارت…-"). Restricting this matcher to the observed movement labels keeps arbitrary signed
         *  account or balance lines from being read as an amount. */
        private static final Pattern gluedLabeledSignedAmount = Pattern.compile(
            "(?m)^[ \\t]*(?:خرید|کارت)[ \\t]*([0-9][0-9,]*)[ \\t]*([+-])[ \\t]*$");
        /** A line of "<label>:<sign><amount>" where the sign leads the number, as Maskan writes it
         *  ("خريد:-1,500,000", "انتقال اينترنت:+50,000,000"). The bank wraps the figure in
         *  direction marks, so the separators tolerate the invisible bidi run the same way the bare
         *  signed shapes do. The explicit sign decides the direction — so "انتقال اينترنت:+…" is a
         *  deposit even though "انتقال" is a withdrawal keyword — and the required sign keeps the
         *  unsigned balance, account and date lines out. */
        private static final Pattern leadingLabeledSignedAmount = Pattern.compile(
            "(?m)^([^\\r\\n:0-9][^\\r\\n:]{0,39}):[ \\t\\u200C\\u200D\\u200E\\u200F\\u202A-\\u202E]*([+-])[ \\t\\u200C\\u200D\\u200E\\u200F\\u202A-\\u202E]*([0-9][0-9,]*)[ \\t\\u200C\\u200D\\u200E\\u200F\\u202A-\\u202E]*$");
        private static final String[] DEPOSIT_KEYWORDS = {
            "\u0648\u0627\u0631\u06cc\u0632", "\u062f\u0631\u06cc\u0627\u0641\u062a",
            "\u0628\u0633\u062a\u0627\u0646\u06a9\u0627\u0631", "\u0627\u0641\u0632\u0627\u06cc\u0634",
            "\u0639\u0648\u062f\u062a", "\u0628\u0631\u06af\u0634\u062a",
            "\u0628\u0647 \u062d\u0633\u0627\u0628", "\u0646\u0634\u0633\u062a"};
        private static final String[] WITHDRAWAL_KEYWORDS = {
            "\u0628\u0631\u062f\u0627\u0634\u062a", "\u062e\u0631\u06cc\u062f",
            "\u062e\u0631\u06cc\u062f\u0627\u0631\u06cc", "\u067e\u0631\u062f\u0627\u062e\u062a",
            "\u0628\u062f\u0647\u06a9\u0627\u0631", "\u06a9\u0627\u0647\u0634",
            "\u0627\u0646\u062a\u0642\u0627\u0644", "\u062d\u0648\u0627\u0644\u0647",
            "\u06a9\u0627\u0631\u0645\u0632\u062f", "\u0642\u0628\u0636"};

        private static final Pattern EVENT_REFERENCE = Pattern.compile(
            "(?:شماره\\s*(?:پیگیری|تراکنش|مرجع)|کد\\s*پیگیری|شناسه\\s*تراکنش|(?i:ref(?:erence)?))\\s*[:：#-]?\\s*([0-9]{3,})");
    }

    private BalanceData() {}

    private static SecretKey createKey() throws Exception {
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        kg.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT
            | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .setRandomizedEncryptionRequired(true)
            .build());
        return kg.generateKey();
    }

    /** Process-lifetime cache of the data key. Every store session open unwraps its index and
     *  row keys through {@link #decryptStorePayload}, so reaching the Keystore daemon on each
     *  call multiplies history/dashboard latency (one IPC per unwrap, far slower on hardware
     *  keystores than on the emulator). Caching the reference is security-neutral: the key is
     *  authentication-free and usable by this process at all times, and the app lock gates the
     *  UI through independent keys. A use failure (e.g. a wiped keystore) drops the cache and
     *  retries once with a fresh load. */
    private static final Object KEY_LOCK = new Object();
    private static volatile SecretKey cachedKey;

    private static SecretKey getOrCreateKey() throws Exception {
        SecretKey key = cachedKey;
        if (key != null) return key;
        // Exclusion reads can load this key while holding EXCLUSIONS_LOCK.
        synchronized (KEY_LOCK) {
            key = cachedKey;
            if (key != null) return key;
            KeyStore ks = KeyStore.getInstance(KEYSTORE);
            ks.load(null);
            key = ks.containsAlias(KEY_ALIAS)
                ? (SecretKey) ks.getKey(KEY_ALIAS, null) : createKey();
            cachedKey = key;
            return key;
        }
    }

    private static void dropCachedKey() {
        synchronized (KEY_LOCK) { cachedKey = null; }
    }

    private static String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        try {
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        } catch (Exception e) {
            dropCachedKey();
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey());
        }
        byte[] iv = cipher.getIV();
        byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return Base64.encodeToString(out, Base64.NO_WRAP);
    }

    private static String decrypt(String blob) throws Exception {
        byte[] in = Base64.decode(blob, Base64.NO_WRAP);
        Cipher cipher = Cipher.getInstance(TRANSFORM);
        GCMParameterSpec spec = new GCMParameterSpec(GCM_TAG_BITS, in, 0, 12);
        try {
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), spec);
        } catch (Exception e) {
            dropCachedKey();
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), spec);
        }
        return new String(cipher.doFinal(in, 12, in.length - 12), StandardCharsets.UTF_8);
    }

    /** Package-private bridge for the row store; payloads remain protected by the same Keystore key. */
    static String encryptStorePayload(String plain) throws Exception { return encrypt(plain); }
    static String decryptStorePayload(String blob) throws Exception { return decrypt(blob); }

    static LinkedHashMap<String, Bank> read(Context context) {
        ScanFailure.at(Operation.RESET_CHECK_PENDING);
        ensureResetComplete(context);
        LinkedHashMap<String, Bank> map = new LinkedHashMap<>();
        try {
            ScanFailure.at(Operation.BALANCE_READ_STORE);
            String stored = DataGeneration.dataPrefs(context).getString(KEY_BALANCES, null);
            if (stored == null) return map;
            boolean legacy = stored.indexOf('{') == 0;
            ScanFailure.at(Operation.BALANCE_DECRYPT);
            String json = legacy ? stored : decrypt(stored);
            ScanFailure.at(Operation.BALANCE_PARSE_STORE);
            map = parse(json);
            if (legacy && !map.isEmpty()) write(context, map);
        } catch (Exception e) {
            throw new IllegalStateException("balance store read failed", e);
        }
        return map;
    }

    private static LinkedHashMap<String, Bank> parse(String json) {
        LinkedHashMap<String, Bank> parsed = new LinkedHashMap<>();
        try {
            JSONObject obj = new JSONObject(json);
            Iterator<String> keys = obj.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject entry = obj.getJSONObject(key);
                String account = entry.has("account") && !entry.isNull("account")
                    ? entry.getString("account") : null;
                if (account == null) account = accountOfKey(key);
                parsed.put(key, new Bank(bankOfKey(key), entry.getLong("amount"),
                    entry.getLong("date"), entry.getString("sender"), account));
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("malformed balance JSON", e);
        }
        return parsed;
    }

    /** Serializes the supplied balances as the same JSON shape used for the local store. */
    static String serialize(LinkedHashMap<String, Bank> map) throws Exception {
        JSONObject obj = new JSONObject();
        for (java.util.Map.Entry<String, Bank> e : map.entrySet()) {
            Bank b = e.getValue();
            JSONObject entry = new JSONObject();
            entry.put("amount", b.amount);
            entry.put("date", b.date);
            entry.put("sender", b.sender);
            if (b.account != null) entry.put("account", b.account);
            obj.put(e.getKey(), entry);
        }
        return obj.toString();
    }

    /** Parses a balance JSON (as produced by {@link #serialize}) into a fresh map. Malformed JSON or
     *  any malformed entry throws before a partial map can be returned or persisted. */
    static LinkedHashMap<String, Bank> deserialize(String json) {
        return parse(json);
    }

    /** The composite storage key for a bank balance/transaction slot: the plain bank name when the
     *  message carries no account number, or {@code bank|account} when it does. Bank names never
     *  contain '|', and neither do account numbers. */
    static String storageKey(String bank, String account) {
        return account == null ? bank : bank + "|" + account;
    }

    /** The canonical bank name embedded in a composite storage key. */
    static String bankOfKey(String key) {
        int i = key.indexOf('|');
        return i < 0 ? key : key.substring(0, i);
    }

    /** The account number embedded in a composite storage key, or null for a plain bank key. */
    private static String accountOfKey(String key) {
        int i = key.indexOf('|');
        return i < 0 ? null : key.substring(i + 1);
    }

    /** Reads all saved transactions, newest first, the order in which they were appended. */
    static List<Transaction> readTransactions(Context context) {
        ensureResetComplete(context);
        try {
            List<Transaction> database = TransactionStore.read(context);
            return database == null ? new ArrayList<>() : database;
        } catch (Exception e) {
            throw new IllegalStateException("transaction store read failed", e);
        }
    }

    /** Persists every supplied transaction in a new encrypted page generation. The manifest is
     *  published only after every page is complete, so a failed write leaves the previous generation
     *  readable. */
    static boolean writeTransactions(Context context, List<Transaction> txs) {
        try {
            if (txs == null) return false;
            ScanFailure.at(Operation.HISTORY_REPLACE_TRANSACTIONS);
            if (!TransactionStore.replace(context, txs)) return false;
            ScanFailure.at(Operation.HISTORY_CLEAR_OLD_PAGES);
            clearPagedTransactions(context);
            return true;
        } catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, "writeTransactions failed", e);
            return false;
        }
    }

    private static List<Transaction> readPagedTransactions(Context context) throws Exception {
        String encoded = DataGeneration.dataPrefs(context)
            .getString(KEY_TRANSACTIONS_MANIFEST, null);
        if (encoded == null) return null;
        JSONObject manifest = new JSONObject(decrypt(encoded));
        if (manifest.optInt("version", -1) != 1) throw new Exception("unknown transaction store");
        String generation = manifest.getString("generation");
        int pages = manifest.getInt("pages");
        int count = manifest.getInt("count");
        if (generation.isEmpty() || pages < 0 || count < 0
                || (long) pages * TRANSACTION_PAGE_SIZE < count) {
            throw new Exception("invalid transaction manifest");
        }
        List<Transaction> out = new ArrayList<>(count);
        for (int page = 0; page < pages; page++) {
            String json = readTransactionPage(context, generation, page);
            out.addAll(parseTransactions(json, TRANSACTION_PAGE_SIZE));
        }
        if (out.size() != count) throw new Exception("incomplete transaction generation");
        return out;
    }

    private static String readTransactionPage(Context context, String generation, int page)
            throws Exception {
        File file = transactionPage(context, generation, page);
        try (InputStream in = new FileInputStream(file);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
            return decrypt(new String(out.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private static File transactionPage(Context context, String generation, int page) {
        return new File(context.getFilesDir(), TRANSACTION_PAGE_PREFIX + generation + "_" + page);
    }

    private static void clearPagedTransactions(Context context) {
        DataGeneration.dataPrefs(context).edit()
            .remove(KEY_TRANSACTIONS_MANIFEST).commit();
        removeOldTransactionPages(context, null);
    }

    private static void removeOldTransactionPages(Context context, String keepGeneration) {
        File[] files = context.getFilesDir().listFiles();
        if (files == null) return;
        String keepPrefix = keepGeneration == null ? null : TRANSACTION_PAGE_PREFIX + keepGeneration + "_";
        for (File file : files) {
            if (!file.getName().startsWith(TRANSACTION_PAGE_PREFIX)) continue;
            if (keepPrefix == null || !file.getName().startsWith(keepPrefix)) file.delete();
        }
    }

    /** Serializes transactions to the JSON shape used for the local store and the backup payload. The
     *  message fingerprint, account number, reported balance and content digest are optional and
     *  skipped when absent, so backups stay readable both ways. */
    static String serializeTransactions(List<Transaction> txs) throws Exception {
        JSONArray arr = new JSONArray();
        for (Transaction t : txs) {
            arr.put(transactionJson(t));
        }
        return new JSONObject().put(KEY_TRANSACTIONS, arr).toString();
    }

    static JSONObject transactionJson(Transaction t) throws Exception {
        JSONObject e = new JSONObject()
            .put("bank", t.bank)
            .put("date", t.date)
            .put("amount", t.amount);
        if (t.account != null) e.put("account", t.account);
        if (t.balance != null) e.put("bal", t.balance.longValue());
        if (t.sig != null) e.put("sig", t.sig);
        if (t.content != null) e.put("content", t.content);
        return e;
    }

    /** Parses a transaction JSON (as produced by {@link #serializeTransactions}) into a fresh list. */
    static List<Transaction> deserializeTransactions(String json) {
        return parseTransactions(json, Integer.MAX_VALUE);
    }

    static List<Transaction> deserializeTransactions(String json, int maxEntries) {
        try {
            JSONArray arr = new JSONObject(json).optJSONArray(KEY_TRANSACTIONS);
            if (arr != null && arr.length() > maxEntries)
                throw new IllegalArgumentException("transaction limit exceeded");
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            return new ArrayList<>();
        }
        return parseTransactions(json, maxEntries);
    }

    private static List<Transaction> parseTransactions(String json, int maxEntries) {
        List<Transaction> list = new ArrayList<>();
        try {
            JSONArray arr = new JSONObject(json).optJSONArray(KEY_TRANSACTIONS);
            if (arr == null) return list;
            if (arr.length() > maxEntries) return list;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.getJSONObject(i);
                String sig = e.has("sig") && !e.isNull("sig") ? e.getString("sig") : null;
                String account = e.has("account") && !e.isNull("account") ? e.getString("account") : null;
                String content = e.has("content") && !e.isNull("content") ? e.getString("content") : null;
                Long balance = e.has("bal") && !e.isNull("bal") ? e.getLong("bal") : null;
                list.add(new Transaction(e.getString("bank"), account, e.getLong("date"),
                    e.getLong("amount"), balance, sig, content));
            }
        } catch (Exception ex) {
            Log.w(TAG, "parseTransactions failed");
        }
        return list;
    }

    // ====================================================================
    // Transaction notes
    // ====================================================================

    /** New rows annotate a qualified event, not a body that can recur. Legacy content keys remain
     *  readable; full reparses migrate notes/tags only across unambiguous source replacements. */
    static String noteKey(Transaction t) {
        if (t.sig != null && t.sig.startsWith("e2:")) return txIdentityKey(t);
        return t.content != null ? "c:" + t.content : txIdentityKey(t);
    }

    /**
     * The identity a note is stored under for a residual. A residual is not a transaction, so its
     * identity is the account slot and the two raw statement timestamps that bracket it. The
     * derived amount and movement count are intentionally absent: reconciliation may change either
     * without changing the statement pair the user annotated. Length-prefixed fields keep bank and
     * account values unambiguous even if they ever contain a separator used by another key format.
     */
    static String residualNoteKey(Residual residual) {
        if (residual == null) throw new NullPointerException("residual");
        String identity = "residual-note-v1\n"
            + identityField(residual.bank)
            + identityField(residual.account)
            + residual.fromDate + "\n"
            + residual.toDate;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                .digest(identity.getBytes(StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(2 + hash.length * 2).append("r:");
            for (byte value : hash) {
                int b = value & 0xFF;
                key.append(Character.forDigit(b >>> 4, 16))
                    .append(Character.forDigit(b & 0xF, 16));
            }
            return key.toString();
        } catch (Exception e) {
            throw new IllegalStateException("residual note identity failed", e);
        }
    }

    /** Alias matching the transaction note identity facade. */
    static String noteKey(Residual residual) {
        return residualNoteKey(residual);
    }

    private static String identityField(String value) {
        return value == null ? "-1:" : value.length() + ":" + value;
    }

    /** Reads every saved note ({@code noteKey → text}), newest-first irrelevant since it is a plain
     *  lookup map. A missing or corrupt store reads as empty, never null. */
    static Map<String, String> readNotes(Context context) {
        ensureResetComplete(context);
        try { return MetadataStore.readNotes(context); }
        catch (Exception e) { throw new IllegalStateException("metadata notes read failed", e); }
    }

    /** Persists the supplied notes encrypted under {@link #KEY_TX_NOTES}. An empty map removes the
     *  key so a notes-free device stores nothing at all. */
    static void writeNotes(Context context, Map<String, String> notes) {
        try { MetadataStore.writeNotes(context, notes); }
        catch (Exception e) { throw new IllegalStateException("metadata notes write failed", e); }
    }

    /** Every reason the bank stated ({@code noteKey → title}), the same plain lookup map the notes are
     *  read as. Never null, and entirely separate from them. */
    static Map<String, String> readReasons(Context context) {
        ensureResetComplete(context);
        try { return MetadataStore.readReasons(context); }
        catch (Exception e) { throw new IllegalStateException("metadata reasons read failed", e); }
    }

    /** Persists the supplied reasons encrypted under {@link #KEY_TX_REASONS}. */
    static void writeReasons(Context context, Map<String, String> reasons) {
        try { MetadataStore.writeReasons(context, reasons); }
        catch (Exception e) { throw new IllegalStateException("metadata reasons write failed", e); }
    }

    /** Every channel a bank stated ({@code noteKey → channel}), the same plain lookup map the notes are
     *  read as. Never null, and entirely separate from them. */
    static Map<String, String> readChannels(Context context) {
        ensureResetComplete(context);
        try { return MetadataStore.readChannels(context); }
        catch (Exception e) { throw new IllegalStateException("metadata channels read failed", e); }
    }

    /** Merchant text read from a matched payment-authorization SMS, separate from notes and bank
     * reasons/channels. */
    static Map<String, String> readMerchants(Context context) {
        ensureResetComplete(context);
        try { return MetadataStore.readMerchants(context); }
        catch (Exception e) { throw new IllegalStateException("metadata merchants read failed", e); }
    }

    /** Persists the supplied channels encrypted under {@link #KEY_TX_CHANNELS}. */
    static void writeChannels(Context context, Map<String, String> channels) {
        try { MetadataStore.writeChannels(context, channels); }
        catch (Exception e) { throw new IllegalStateException("metadata channels write failed", e); }
    }

    /** Replaces sourced merchant metadata; intended for backup compatibility helpers. */
    static void writeMerchants(Context context, Map<String, String> merchants) {
        try { MetadataStore.writeMerchants(context, merchants); }
        catch (Exception e) { throw new IllegalStateException("metadata merchants write failed", e); }
    }

    /** Reads every saved tag assignment ({@code noteKey → ordered tag names}). */
    static Map<String, List<String>> readTags(Context context) {
        ensureResetComplete(context);
        try { return MetadataStore.readTags(context); }
        catch (Exception e) { throw new IllegalStateException("metadata tags read failed", e); }
    }

    /** Persists tag assignments encrypted under {@link #KEY_TX_TAGS}. */
    static void writeTags(Context context, Map<String, List<String>> tags) {
        try { MetadataStore.writeTags(context, tags); }
        catch (Exception e) { throw new IllegalStateException("metadata tags write failed", e); }
    }

    /** Returns all distinct tag names in first-seen order for a picker or filter. */
    static List<String> readTagNames(Context context) {
        LinkedHashMap<String, String> names = new LinkedHashMap<>();
        for (List<String> tags : readTags(context).values()) {
            for (String tag : tags) {
                String identity = tag.toLowerCase(Locale.ROOT);
                if (!names.containsKey(identity)) names.put(identity, tag);
            }
        }
        return new ArrayList<>(names.values());
    }

    /** Tags assigned to one transaction, never null and safe for callers to modify. */
    static List<String> getTags(Context context, Transaction t) {
        ensureResetComplete(context);
        try { return MetadataStore.getTags(context, t); }
        catch (Exception e) { throw new IllegalStateException("metadata tags read failed", e); }
    }

    /** Saves a trimmed, duplicate-free tag list for one transaction. */
    static void setTags(Context context, Transaction t, Collection<String> input) {
        try { MetadataStore.setTags(context, t, input); }
        catch (Exception e) { throw new IllegalStateException("metadata tags write failed", e); }
    }

    /** Returns true when two tag names represent the same user tag. */
    static boolean sameTag(String a, String b) {
        return a != null && b != null && a.trim().equalsIgnoreCase(b.trim());
    }

    /** Serializes tag assignments as JSON arrays, preserving assignment order. */
    static String serializeTagsMap(Map<String, List<String>> tags) throws Exception {
        JSONObject out = new JSONObject();
        if (tags != null) {
            for (Map.Entry<String, List<String>> e : tags.entrySet()) {
                List<String> normalized = normalizeTags(e.getValue());
                if (e.getKey() != null && !e.getKey().isEmpty() && !normalized.isEmpty()) {
                    JSONArray values = new JSONArray();
                    for (String tag : normalized) values.put(tag);
                    out.put(e.getKey(), values);
                }
            }
        }
        return out.toString();
    }

    /** Parses bounded tag assignments from local storage or a backup payload. */
    static Map<String, List<String>> deserializeTagsMap(String json) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        try {
            JSONObject obj = new JSONObject(json);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String key = it.next();
                JSONArray values = obj.optJSONArray(key);
                if (values == null) continue;
                List<String> tags = new ArrayList<>();
                for (int i = 0; i < values.length(); i++) {
                    if (!values.isNull(i)) tags.add(values.optString(i, null));
                }
                tags = normalizeTags(tags);
                if (!tags.isEmpty() && key != null && !key.isEmpty()) out.put(key, tags);
            }
        } catch (Exception ex) {
            Log.w(TAG, "deserializeTagsMap failed");
        }
        return out;
    }

    /** Adds backup-only tag assignments and unions assignments for the same transaction. */
    static boolean unionTags(Map<String, List<String>> current, Map<String, List<String>> incoming) {
        if (incoming == null || incoming.isEmpty()) return false;
        boolean changed = false;
        for (Map.Entry<String, List<String>> e : incoming.entrySet()) {
            List<String> existing = current.get(e.getKey());
            if (existing == null) {
                List<String> copy = normalizeTags(e.getValue());
                if (!copy.isEmpty()) {
                    current.put(e.getKey(), copy);
                    changed = true;
                }
                continue;
            }
            List<String> merged = new ArrayList<>(existing);
            for (String tag : normalizeTags(e.getValue())) {
                boolean present = false;
                for (String old : merged) if (sameTag(old, tag)) { present = true; break; }
                if (!present) {
                    merged.add(tag);
                    changed = true;
                }
            }
            if (merged.size() != existing.size()) current.put(e.getKey(), merged);
        }
        return changed;
    }

    private static List<String> normalizeTags(Collection<String> input) {
        List<String> out = new ArrayList<>();
        if (input == null) return out;
        for (String raw : input) {
            if (raw == null) continue;
            String tag = raw.trim();
            if (tag.isEmpty()) continue;
            boolean duplicate = false;
            for (String old : out) if (sameTag(old, tag)) { duplicate = true; break; }
            if (!duplicate) {
                out.add(tag);
            }
        }
        return out;
    }

    // ====================================================================
    // Commitments
    // ====================================================================

    /** Reads every saved commitment in stored order, or an empty list when there are none or the
     *  store cannot be read. Entries that no longer validate are dropped on read, so a corrupt
     *  row can never poison the list. */
    static List<Commitment> readCommitments(Context context) {
        ensureResetComplete(context);
        try {
            return CommitmentStore.readCommitments(context);
        } catch (Exception e) {
            throw new IllegalStateException("commitment store read failed", e);
        }
    }

    /** Persists the supplied commitments in the encrypted, uncapped commitment store. */
    static void writeCommitments(Context context, List<Commitment> commitments) {
        try {
            CommitmentStore.writeCommitments(context, commitments == null
                ? java.util.Collections.emptyList() : commitments);
        } catch (Exception e) {
            throw new IllegalStateException("commitment store write failed", e);
        }
    }

    /** Serializes commitments to the JSON shape used for the local store and the backup payload. */
    static String serializeCommitments(List<Commitment> commitments) throws Exception {
        JSONArray arr = new JSONArray();
        if (commitments != null) {
            for (Commitment c : commitments) {
                Commitment n = Commitment.normalized(c);
                if (n != null) arr.put(n.toJson());
            }
        }
        return new JSONObject().put(KEY_COMMITMENTS, arr).toString();
    }

    /** Parses a commitment JSON (as produced by {@link #serializeCommitments}) into a fresh list. */
    static List<Commitment> deserializeCommitments(String json) {
        List<Commitment> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONObject(json).optJSONArray(KEY_COMMITMENTS);
            if (arr == null) return out;
            java.util.Set<String> ids = new HashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject e = arr.optJSONObject(i);
                if (e == null) continue;
                Commitment c = Commitment.fromJson(e);
                if (c == null) continue;
                if (ids.add(c.id)) out.add(c);
            }
        } catch (Exception ex) {
            Log.w(TAG, "deserializeCommitments failed");
        }
        return out;
    }

    /** Reads one encrypted {@code key → text} store, or an empty map when it holds nothing or cannot
     *  be read. A value left in plaintext by an older build is still accepted. */
    private static Map<String, String> readTextStore(Context context, String key) {
        try {
            String stored = DataGeneration.dataPrefs(context).getString(key, null);
            if (stored == null) return new LinkedHashMap<>();
            boolean legacy = stored.indexOf('{') == 0;
            Map<String, String> out = new LinkedHashMap<>(
                deserializeTextMap(legacy ? stored : decrypt(stored)));
            if (legacy) writeTextStore(context, key, out);
            return out;
        } catch (Exception e) {
            Log.w(TAG, "text store read failed", e);
            return new LinkedHashMap<>();
        }
    }

    /** Writes one {@code key → text} store encrypted under {@code key}. An empty map removes the key,
     *  so a device with nothing to say about this store keeps nothing at all. */
    private static void writeTextStore(Context context, String key, Map<String, String> map) {
        try {
            android.content.SharedPreferences.Editor e = DataGeneration.dataPrefs(context).edit();
            if (map == null || map.isEmpty()) {
                e.remove(key).apply();
                return;
            }
            e.putString(key, encrypt(serializeTextMap(map))).apply();
        } catch (Exception ex) {
            Log.w(TAG, "text store write failed", ex);
        }
    }

    /** Folds the reasons one scan detected into the stored ones. Detection only ever adds: a reason
     *  already stored for a movement is kept as it is, nothing is removed, and the user's own notes are
     *  not touched at all — they live in a store of their own, so a detected reason can never
     *  overwrite a note, and clearing a note can never lose what the bank said. Nothing is written when
     *  every detected reason was already stored, so an unchanged inbox costs no write. Returns whether
     *  the store gained anything, so a scan can tell a visible change from a no-op. */
    static boolean mergeReasons(Context context, Map<String, String> detected) {
        try { return MetadataStore.mergeReasons(context, detected); }
        catch (Exception e) { throw new IllegalStateException("metadata reasons merge failed", e); }
    }

    /** Folds the channels one scan detected into the stored ones, on exactly the terms the reasons are
     *  folded on and for the same reason: the channel a bank stated is a fact about its message, the
     *  user's note is theirs, and neither store can clobber the other. Returns whether the store
     *  gained anything, like {@link #mergeReasons}. */
    static boolean mergeChannels(Context context, Map<String, String> detected) {
        try { return MetadataStore.mergeChannels(context, detected); }
        catch (Exception e) { throw new IllegalStateException("metadata channels merge failed", e); }
    }

    /** Local-first merchant merge used by backup restore and compatibility callers. History scans
     * use the authoritative replacement path below so a corrected SMS parse can replace stale
     * sourced text without changing user-authored metadata. */
    static boolean mergeMerchants(Context context, Map<String, String> detected) {
        try { return MetadataStore.mergeMerchants(context, detected); }
        catch (Exception e) { throw new IllegalStateException("metadata merchants merge failed", e); }
    }

    private static boolean replaceDetectedMerchants(Context context, Map<String, String> detected) {
        try { return MetadataStore.replaceMerchants(context, detected); }
        catch (Exception e) { throw new IllegalStateException("metadata merchants replacement failed", e); }
    }

    static boolean removeMerchants(Context context, Set<String> keys) {
        try { return MetadataStore.removeMerchants(context, keys); }
        catch (Exception e) { throw new IllegalStateException("metadata merchants removal failed", e); }
    }

    private static boolean mergeDetectedTextStore(Context context, String key,
            Map<String, String> detected) {
        if (detected == null || detected.isEmpty()) return false;
        Map<String, String> stored = readTextStore(context, key);
        boolean changed = false;
        for (Map.Entry<String, String> e : detected.entrySet()) {
            if (stored.containsKey(e.getKey())) continue;
            stored.put(e.getKey(), e.getValue());
            changed = true;
        }
        if (changed) writeTextStore(context, key, stored);
        return changed;
    }

    /** Serializes a per-transaction text map (the notes, or the reasons) to the JSON shape used for
     *  the local stores and the backup payload. Empty or null values are dropped, so a cleared entry
     *  vanishes from the map. */
    static String serializeTextMap(Map<String, String> text) throws Exception {
        JSONObject o = new JSONObject();
        if (text != null) {
            for (Map.Entry<String, String> e : text.entrySet()) {
                String v = e.getValue();
                if (v != null && !v.isEmpty()) o.put(e.getKey(), v);
            }
        }
        return o.toString();
    }

    /** Parses a per-transaction text map (as produced by {@link #serializeTextMap}) into a fresh map. */
    static Map<String, String> deserializeTextMap(String json) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            JSONObject o = new JSONObject(json);
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String key = it.next();
                String v = o.optString(key, null);
                if (v != null && !v.isEmpty()) out.put(key, v);
            }
        } catch (Exception ex) {
            Log.w(TAG, "deserializeTextMap failed");
        }
        return out;
    }

    /** The transaction's note, or null when none is saved. */
    static String getNote(Context context, Transaction t) {
        ensureResetComplete(context);
        try { return MetadataStore.getNote(context, t); }
        catch (Exception e) { throw new IllegalStateException("metadata note read failed", e); }
    }

    /** Reads a note by its already-canonical metadata key. */
    static String getNote(Context context, String key) {
        ensureResetComplete(context);
        try { return MetadataStore.getNote(context, key); }
        catch (Exception e) { throw new IllegalStateException("metadata note read failed", e); }
    }

    /** The residual's note, or null when none is saved. */
    static String getNote(Context context, Residual residual) {
        ensureResetComplete(context);
        try { return MetadataStore.getNote(context, noteKey(residual)); }
        catch (Exception e) { throw new IllegalStateException("metadata residual note read failed", e); }
    }

    /** Saves (or with a blank input, clears) the note for a transaction. The text is trimmed and
     *  retained in the encrypted metadata store without a lifetime entry-count cap. */
    static void setNote(Context context, Transaction t, String text) {
        try { MetadataStore.setNote(context, t, text); }
        catch (Exception e) { throw new IllegalStateException("metadata note write failed", e); }
    }

    /** Saves (or with a blank input, clears) a note by its already-canonical metadata key. */
    static void setNote(Context context, String key, String text) {
        try { MetadataStore.setNote(context, key, text); }
        catch (Exception e) { throw new IllegalStateException("metadata note write failed", e); }
    }

    /** Saves (or with a blank input, clears) the note for a residual. */
    static synchronized void setNote(Context context, Residual residual, String text) {
        try {
            ensureResetComplete(context);
            String key = noteKey(residual);
            // A stale editor is a new decision about this residual, not permission for an older
            // queued alias to move the newly typed text (or clear a real movement's own note).
            Map<String, String> pending = readPendingMetadataMigrations(context,
                KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS);
            if (pending.remove(key) != null)
                writePendingMetadataMigrations(context, KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS, pending);
            boolean keepProvenance = text != null && !text.trim().isEmpty();
            List<Transaction> slot = new ArrayList<>();
            String destination = null;
            if (keepProvenance && !residual.isUnassignedZamin()) {
                TransactionStore.forEach(context, 256, transaction -> {
                    if (residual.key().equals(transactionCompositeKey(transaction))
                            && transaction.date >= residual.fromDate && transaction.date <= residual.toDate)
                        slot.add(transaction);
                });
                destination = resolvedEditedResidualDestination(residual, slot);
                // Do not discard new words or replace an independently edited real movement note.
                // A conflicting note remains safely attached to the old residual identity.
                if (destination != null && MetadataStore.getNote(context, destination) != null)
                    destination = null;
            }
            if (keepProvenance) updateResidualNoteProvenance(context, residual, true);
            // Persist the retry route before the note write: a process death after the metadata
            // commit must not leave new words stranded with no fresh SMS to trigger resolution.
            if (destination != null && !stageResidualNoteMigrations(context,
                    java.util.Collections.singletonMap(key, destination)))
                throw new Exception("resolved residual note migration could not be staged");
            MetadataStore.setNote(context, key, text);
            if (!keepProvenance) updateResidualNoteProvenance(context, residual, false);
            if (destination != null) completePendingResidualNoteMigrations(context, slot);
        }
        catch (Exception e) { throw new IllegalStateException("metadata residual note write failed", e); }
    }

    /** An editor can outlive the residual it opened. Without a fresh-scan candidate list, require
     *  exactly one additional movement in the old bracket and exactly one matching amount. */
    private static String resolvedEditedResidualDestination(Residual residual, List<Transaction> slot) {
        long movements = 0;
        Transaction candidate = null;
        for (Transaction transaction : slot) {
            if (transaction.date <= residual.fromDate || transaction.date > residual.toDate) continue;
            movements++;
            if (transaction.date < residual.toDate && transaction.amount == residual.amount
                    && transaction.balance != null) {
                if (candidate != null) return null;
                candidate = transaction;
            }
        }
        if (candidate == null || movements != (long) residual.movements + 1
                || !residualBracketCloses(residual, slot)) return null;
        return noteKey(candidate);
    }

    /** Moves the text attached to a movement that a full-history rebuild would orphan: when a stored
     *  entry {@code from} is replaced by a freshly parsed {@code to}, the note the user wrote, the
     *  reason the bank stated and the channel it went through all follow the movement to the latter's
     *  key. Keyed by the legacy identity triple before content digests existed, so the handover happens
     *  exactly when a newer rules version re-parses the same SMS into a content-bearing entry — the one
     *  case where {@link #noteKey} changes between the same physical message. Where the destination
     *  already carries text, the destination's text is kept and the text of the row the rebuild drops is
     *  dropped with it, since that key can no longer be read. */
    static void migrateTransactionText(Context context, Map<Transaction, Transaction> replaced) {
        try {
            MetadataStore.migrateTransactionText(context, replaced);
        } catch (Exception e) {
            throw new IllegalStateException("metadata transaction migration failed", e);
        }
    }

    static boolean write(Context context, LinkedHashMap<String, Bank> map) {
        return write(context, map, null);
    }

    private static boolean write(Context context, LinkedHashMap<String, Bank> map,
            Bank expectedRemoval) {
        try {
            ScanFailure.at(Operation.BALANCE_READ_EXISTING);
            String existing = DataGeneration.dataPrefs(context).getString(KEY_BALANCES, null);
            ScanFailure.at(Operation.BALANCE_COMPARE_EXISTING);
            if (map.isEmpty() && existing != null) {
                boolean legacy = existing.indexOf('{') == 0;
                String json = legacy ? existing : decrypt(existing);
                boolean alreadyEmpty = json.matches("[ \\t\\r\\n]*\\{[ \\t\\r\\n]*\\}[ \\t\\r\\n]*");
                if (!alreadyEmpty && !isOnlyRetractedBalance(json, expectedRemoval)) {
                    ScanFailure.at(Operation.BALANCE_REJECT_EMPTY);
                    Log.w(TAG, "refusing to persist empty balances over existing data");
                    return false;
                }
                if (alreadyEmpty && !legacy) return true;
            } else if (existing != null && balancesEqual(map, existing)) return true;
            ScanFailure.at(Operation.BALANCE_SERIALIZE);
            String json = serialize(map);
            ScanFailure.at(Operation.BALANCE_ENCRYPT);
            String encrypted = encrypt(json);
            ScanFailure.at(Operation.BALANCE_COMMIT);
            return DataGeneration.dataPrefs(context).edit()
                .putString(KEY_BALANCES, encrypted).commit();
        } catch (Exception e) {
            ScanFailure.caught(e);
            // Parser exceptions may embed plaintext financial values; never put them in logs.
            Log.w(TAG, "balance write failed");
            return false;
        }
    }

    private static boolean isOnlyRetractedBalance(String json, Bank retracted) throws Exception {
        if (retracted == null) return false;
        org.json.JSONTokener tokener = new org.json.JSONTokener(json);
        if (!(tokener.nextValue() instanceof JSONObject) || tokener.nextClean() != 0) return false;
        Map<String, Bank> previous = parse(json);
        Bank old = previous.get(storageKey(retracted.name, retracted.account));
        return previous.size() == 1 && old != null && sameBank(old, retracted);
    }

    /** Compares balance fields without depending on JSON object ordering, so a refresh that found
     * nothing new does not re-encrypt and commit the same preference payload. A malformed existing
     * value fails closed rather than being treated as an unchanged store. */
    private static boolean balancesEqual(LinkedHashMap<String, Bank> current, String stored)
            throws Exception {
        // A plaintext JSON value is a legacy migration input. It must never count as unchanged:
        // the normal write path must replace it with encrypted storage.
        if (stored.indexOf('{') == 0) return false;
        String json = decrypt(stored);
        LinkedHashMap<String, Bank> previous = parse(json);
        if (previous.size() != current.size()) return false;
        for (java.util.Map.Entry<String, Bank> entry : current.entrySet()) {
            Bank old = previous.get(entry.getKey());
            Bank now = entry.getValue();
            if (old == null || now == null || !sameBank(old, now)) return false;
        }
        return true;
    }

    private static boolean sameBank(Bank first, Bank second) {
        return first.amount == second.amount && first.date == second.date
            && java.util.Objects.equals(first.name, second.name)
            && java.util.Objects.equals(first.sender, second.sender)
            && java.util.Objects.equals(first.account, second.account);
    }

    /** Discards every saved balance and transaction and forgets both scan watermarks, so the next scans
     *  behave like a fresh install and rebuild from the messages currently in the inbox. Display
     *  preferences are deliberately untouched — the hide/unmask toggle, the language and the sort mode
     *  are choices, not data (a data reset must not dump the user back to defaults); the excluded
     *  entries are forgotten too, because a fresh install has no exclusions. Transaction notes are a
     *  hard-won recollection, so they are kept unless the user explicitly opts into deleting them. The
     *  reasons and channels the bank stated go either way: they are the bank's own words, re-read from
     *  the messages the rebuild below reprocesses, and the transactions they describe are deleted here
     *  with everything else — keeping them would only leave entries nothing points at. */
    static void reset(Context context, boolean alsoNotes) {
        synchronized (BalanceData.class) {
            ScanFailure.at(Operation.RESET_READ_MARKER);
            SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
            boolean effectiveAlsoNotes = alsoNotes
                || (prefs.getBoolean(KEY_RESET_IN_PROGRESS, false)
                    && prefs.getBoolean(KEY_RESET_ALSO_NOTES, false));
            ScanFailure.at(Operation.RESET_WRITE_MARKER);
            if (!prefs.edit().putBoolean(KEY_RESET_IN_PROGRESS, true)
                    .putBoolean(KEY_RESET_ALSO_NOTES, effectiveAlsoNotes).commit()) {
                throw new IllegalStateException("reset marker could not be persisted");
            }
            completeReset(context, effectiveAlsoNotes);
        }
        ScanFailure.at(Operation.RESET_REMINDERS);
        CommitmentReminders.afterReset(context);
    }

    /** Makes every user-visible data projection wait for an interrupted reset to finish. A
     *  full reset does seconds of store and file I/O, so it never runs on the UI thread: a
     *  caller there fails fast with its transient-failure state instead of hanging, and the
     *  next worker scan performs the recovery and notifies its listeners. */
    static void ensureResetComplete(Context context) {
        synchronized (BalanceData.class) {
            SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
            if (!prefs.getBoolean(KEY_RESET_IN_PROGRESS, false)) return;
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                throw new IllegalStateException("reset recovery pending");
            if (!recoverReset(context))
                throw new IllegalStateException("reset recovery failed");
        }
    }

    /** Whether a failed source-evidence batch should hold the scan watermark for a retry. The
     *  first few consecutive failures retry (transient store hiccups must not lose evidence);
     *  past the budget the core watermark advances anyway so a permanently broken evidence
     *  store degrades to missing parser evidence instead of redoing full scans forever. A
     *  success clears the streak only after every pending physical source was captured. */
    private static boolean holdForSourceRetry(SharedPreferences prefs, String key,
            boolean sourceOk) {
        if (sourceOk) {
            if (prefs.getInt(key, 0) != 0) prefs.edit().remove(key).apply();
            return false;
        }
        int streak = Math.min(prefs.getInt(key, 0), MAX_SOURCE_FAILURE_RETRIES) + 1;
        prefs.edit().putInt(key, streak).apply();
        return streak <= MAX_SOURCE_FAILURE_RETRIES;
    }

    /** Retries cleanup before either scan reads its stores. A full history scan alone is not
     *  enough: it deliberately preserves deleted-message orphans, which a reset must discard. */
    private static boolean recoverReset(Context context) {
        ScanFailure.at(Operation.RESET_RECOVER_MARKER);
        SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
        if (!prefs.getBoolean(KEY_RESET_IN_PROGRESS, false)) return false;
        boolean alsoNotes = prefs.getBoolean(KEY_RESET_ALSO_NOTES, false);
        try {
            completeReset(context, alsoNotes);
            return true;
        } catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, "interrupted reset cleanup failed; retrying on the next scan", e);
            return false;
        }
    }

    /** Performs the idempotent cleanup and clears the marker only after every step commits. */
    private static void completeReset(Context context, boolean alsoNotes) {
        ScanFailure.at(Operation.RESET_HISTORY_WARMUP);
        HistoryWarmup.invalidate();
        try {
            ScanFailure.at(Operation.RESET_EXPORT_STAGING);
            CsvExportStaging.sweepOrphans(context);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("CSV staging reset failed", failure);
        }
        ScanFailure.at(Operation.RESET_PREPARE_GENERATION);
        DataGeneration.prepareReset(context, alsoNotes);
        try {
            ScanFailure.at(Operation.RESET_COMMITMENTS);
            if (!CommitmentStore.clear(context))
                throw new IllegalStateException("commitment reset returned false");
        } catch (Exception e) {
            throw new IllegalStateException("commitment reset failed", e);
        }
        try {
            ScanFailure.at(Operation.RESET_TRANSACTIONS);
            TransactionStore.clear(context);
        } catch (Exception e) {
            throw new IllegalStateException("transaction reset failed", e);
        }
        try {
            ScanFailure.at(Operation.RESET_METADATA);
            if (!MetadataStore.reset(context, alsoNotes))
                throw new IllegalStateException("metadata reset returned false");
        } catch (Exception e) {
            throw new IllegalStateException("metadata reset failed", e);
        }
        try {
            ScanFailure.at(Operation.RESET_SOURCES);
            SourceStore.clear(context);
        } catch (Exception e) {
            throw new IllegalStateException("source reset failed", e);
        }
        try {
            ScanFailure.at(Operation.RESET_DATA_PREFS);
            android.content.SharedPreferences.Editor data =
                DataGeneration.dataPrefs(context).edit()
                    .remove(KEY_BALANCES).remove(KEY_TRANSACTIONS).remove(KEY_EXCLUSION_LOSERS)
                    .remove(KEY_TRANSACTIONS_MANIFEST).remove(KEY_COMMITMENTS)
                    .remove(KEY_HISTORY_LAST_BALANCE).remove(RepeatDebitReceiver.KEY)
                    .remove(KEY_RECENT_MOVEMENTS).remove(KEY_TX_REASONS).remove(KEY_TX_CHANNELS);
            if (alsoNotes) data.remove(KEY_TX_NOTES).remove(KEY_TX_TAGS)
                .remove(KEY_RESIDUAL_NOTE_PROVENANCE);
            data.remove(KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS);
            data.remove(KEY_PENDING_TRANSACTION_METADATA_MIGRATIONS);
            data.remove(KEY_SOURCE_PENDING_BALANCE).remove(KEY_SOURCE_PENDING_HISTORY);
            data.remove(KEY_BLU_BALANCE_REPAIR_RETRY).remove(KEY_BLU_HISTORY_REPAIR_RETRY);
            data.remove(KEY_BLU_DEFERRED_HISTORY);
            ScanFailure.at(Operation.RESET_COMMIT_DATA);
            if (!data.commit()) throw new IllegalStateException("data reset cleanup failed");
            try {
                RepeatDebitNotification.cancel(context);
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "Could not dismiss repeat withdrawal alert");
            }
            ScanFailure.at(Operation.RESET_TRANSACTION_PAGES);
            removeOldTransactionPagesForReset(context);
            ScanFailure.at(Operation.RESET_ROLLBACK_GENERATIONS);
            DataGeneration.clearRollbackGenerations(context);
            ScanFailure.at(Operation.RESET_LEGACY_DATA);
            DataGeneration.clearLegacyRootData(context);
        } catch (Exception e) {
            throw new IllegalStateException("data reset failed", e);
        }
        ScanFailure.at(Operation.RESET_SCAN_PREFS);
        SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
        SharedPreferences.Editor resetEditor = prefs.edit();
        RecentBankSms.clear(resetEditor, KEY_SCANNED_ID);
        RecentBankSms.clear(resetEditor, KEY_HISTORY_ID);
        if (!resetEditor
            .remove(KEY_SCANNED_THROUGH)
            .remove(KEY_SCANNED_RAW_THROUGH)
            .remove(KEY_SCANNED_ID)
            .remove(KEY_RULES_VERSION)
            .remove(KEY_ZAMIN_BALANCE_RETRY)
            .remove(KEY_HISTORY_THROUGH)
            .remove(KEY_HISTORY_RAW_THROUGH)
            .remove(KEY_HISTORY_ID)
            .remove(KEY_SOURCE_FAILURE_BALANCE)
            .remove(KEY_SOURCE_FAILURE_HISTORY)
            .remove(KEY_SOURCE_RETRY_BALANCE)
            .remove(KEY_SOURCE_RETRY_HISTORY)
            .remove(KEY_BLU_BALANCE_REPAIR_RETRY)
            .remove(KEY_BLU_HISTORY_REPAIR_RETRY)
            .remove(KEY_MERCHANT_EVIDENCE_PENDING)
            .remove(KEY_HISTORY_RULES_VERSION)
            .remove(KEY_HISTORY_SCHEMA)
            .remove(KEY_EXCLUDED)
            .remove(KEY_EXCLUSIONS_MERGED)
            .remove(KEY_RESET_IN_PROGRESS)
            .remove(KEY_RESET_ALSO_NOTES)
            .commit()) {
            // A failed commit may already change SharedPreferences' in-memory view. Keep scans in
            // recovery mode in this process too, as well as after a restart.
            ScanFailure.at(Operation.RESET_RESTORE_MARKER);
            prefs.edit().putBoolean(KEY_RESET_IN_PROGRESS, true)
                .putBoolean(KEY_RESET_ALSO_NOTES, alsoNotes).commit();
            throw new IllegalStateException("reset preference cleanup failed");
        }
    }

    private static void removeOldTransactionPagesForReset(Context context) {
        File directory = context.getFilesDir();
        if (!directory.exists()) return;
        File[] files = directory.listFiles();
        if (files == null) throw new IllegalStateException("transaction page directory unreadable");
        for (File file : files) {
            if (file.getName().startsWith(TRANSACTION_PAGE_PREFIX)
                    && file.exists() && !file.delete() && file.exists()) {
                throw new IllegalStateException("transaction page could not be deleted");
            }
        }
    }

    static boolean isHidden(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_HIDDEN, false);
    }

    /** The widget keeps its own mask state so hiding the widget never hides (or reveals) the app,
     *  and vice versa. The initial value follows the app mask so a long-time user's expectation on
     *  a freshly added widget matches their existing preference. */
    static boolean isWidgetHidden(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIDGET_HIDDEN, isHidden(context));
    }

    static void setWidgetHidden(Context context, boolean hidden) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_WIDGET_HIDDEN, hidden).apply();
    }

    /** Whether balances are re-masked automatically whenever the app goes to the background. */
    static boolean isAutoHide(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_HIDE, false);
    }

    static void setAutoHide(Context context, boolean on) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_HIDE, on).apply();
    }

    /** The set of excluded entries, each stored under its {@link #storageKey} — so exclusion is per
     *  account: {@code bank} for an account-less bank, {@code bank|account} for a specific one. */
    static Set<String> getExcluded(Context context) {
        try {
            return readExcluded(context);
        } catch (Exception e) {
            Log.w(TAG, "excluded entries unreadable; treating as none", e);
            return new HashSet<>();
        }
    }

    private static final Object EXCLUSIONS_LOCK = new Object();

    /** Callers that must not include excluded rows if preferences are unreadable. */
    static Set<String> readExcluded(Context context) throws Exception {
        Set<String> losers = exclusionLosers(context);
        synchronized (EXCLUSIONS_LOCK) {
            return readExcluded(context, losers);
        }
    }

    static void prepareExclusions(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
        if (prefs.contains(KEY_EXCLUDED) && !prefs.getBoolean(KEY_EXCLUSIONS_MERGED, false))
            getExcluded(context);
    }

    /** Resolve the generation before taking EXCLUSIONS_LOCK; scans acquire them in that order. */
    private static Set<String> exclusionLosers(Context context) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
        if (!prefs.contains(KEY_EXCLUDED) || prefs.getBoolean(KEY_EXCLUSIONS_MERGED, false))
            return java.util.Collections.emptySet();
        synchronized (BalanceData.class) {
            SharedPreferences data = DataGeneration.dataPrefs(context);
            if (!data.getBoolean(DottedAccountMigration.KEY_COMPLETE, false))
                return losingSlots(read(context));
            String saved = data.getString(KEY_EXCLUSION_LOSERS, null);
            if (saved == null) return java.util.Collections.emptySet();
            JSONArray keys = new JSONArray(decrypt(saved));
            Set<String> losers = new HashSet<>();
            for (int i = 0; i < keys.length(); i++) losers.add(keys.getString(i));
            return losers;
        }
    }

    private static Set<String> readExcluded(Context context, Set<String> losingKeys) throws Exception {
        Set<String> set = new HashSet<>();
        SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_EXCLUDED, null);
        if (raw == null) return set;
        boolean merged = prefs.getBoolean(KEY_EXCLUSIONS_MERGED, false);
        boolean legacy = raw.indexOf('[') == 0;
        JSONArray arr = new JSONArray(legacy ? raw : decrypt(raw));
        boolean normalized = false;
        for (int i = 0; i < arr.length(); i++) {
            String old = arr.getString(i);
            String canonical = DottedAccountMigration.storageKey(old);
            if (!merged && losingKeys.contains(storageKey(bankOfKey(old),
                    DottedAccountMigration.account(bankOfKey(old), accountOfKey(old))))) continue;
            set.add(canonical);
            normalized |= !old.equals(canonical);
        }
        if (legacy || normalized || !merged) setExcluded(context, set);
        return set;
    }

    /** Publish only the old ownership decision with the new balances. Failed stages never
     * change live preferences; a later user edit always wins over this one-time mapping. */
    static void stageWepodExclusions(Context context, Map<String, Bank> previous) throws Exception {
        Set<String> losers = losingSlots(previous);
        if (!losers.isEmpty() && !DataGeneration.dataPrefs(context).edit()
                .putString(KEY_EXCLUSION_LOSERS, encrypt(new JSONArray(losers).toString())).commit())
            throw new IllegalStateException("balance exclusion mapping could not be saved");
    }

    private static Set<String> losingSlots(Map<String, Bank> previous) {
        Map<String, Long> latest = new HashMap<>();
        for (Bank b : previous.values()) {
            if (b.account != null && ("Pasargad".equals(b.name) || "Wepod".equals(b.name)))
                latest.merge(storageKey(b.name, DottedAccountMigration.account(b.name, b.account)),
                    b.date, Math::max);
        }
        Set<String> losers = new HashSet<>();
        for (String key : latest.keySet()) {
            if (!key.startsWith("Wepod|")) continue;
            String other = storageKey("Pasargad", accountOfKey(key));
            if (latest.containsKey(other))
                losers.add(latest.get(key) > latest.get(other) ? other : key);
        }
        return losers;
    }

    static void setExcluded(Context context, Set<String> excluded) {
        synchronized (EXCLUSIONS_LOCK) {
            try {
                editExcluded(context, excluded).apply();
            } catch (Exception e) {
                Log.w(TAG, "excluded entries write failed", e);
            }
        }
    }

    private static SharedPreferences.Editor editExcluded(Context context, Set<String> excluded)
            throws Exception {
        JSONArray arr = new JSONArray();
        Set<String> canonical = new HashSet<>();
        for (String key : excluded) canonical.add(DottedAccountMigration.storageKey(key));
        for (String key : canonical) arr.put(key);
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putString(KEY_EXCLUDED, encrypt(arr.toString())).putBoolean(KEY_EXCLUSIONS_MERGED, true);
    }

    private static void preserveZaminExclusion(Context context, String accountKey) throws Exception {
        Set<String> losers = exclusionLosers(context);
        synchronized (EXCLUSIONS_LOCK) {
            Set<String> excluded = readExcluded(context, losers);
            // Keep the old exclusion in case a later SMS is genuinely unassigned. Write the
            // additional key before publishing the rekey so a retry cannot re-include the balance.
            if (excluded.contains("Zamin") && excluded.add(accountKey)
                    && !editExcluded(context, excluded).commit())
                throw new IllegalStateException("balance exclusion could not be saved");
        }
    }

    static boolean isExcluded(Context context, String key) {
        return isExcluded(getExcluded(context), key);
    }

    /** A saved padded spelling is the same excluded account even before worker migration runs. */
    static boolean isExcluded(Set<String> excluded, String key) {
        return excluded.contains(DottedAccountMigration.storageKey(key));
    }

    static void toggleExcluded(Context context, String key) {
        try {
            Set<String> losers = exclusionLosers(context);
            synchronized (EXCLUSIONS_LOCK) {
                Set<String> excluded = readExcluded(context, losers);
                key = DottedAccountMigration.storageKey(key);
                if (!excluded.add(key)) excluded.remove(key);
                editExcluded(context, excluded).apply();
            }
            // Insights may be open alongside the dashboard in multi-window mode.
            notifyHistoryChanged();
        } catch (Exception e) {
            Log.w(TAG, "excluded entry could not be changed", e);
        }
    }

    /** Apply only to display copies so neither evidence nor snapshots are lost. */
    static void prepareBalancesForDisplay(Map<String, Bank> balances, Set<String> excluded) {
        limitZaminBalancesForDisplay(balances, excluded);
        // The dashboard/widget may render before the first worker or without SMS permission.
        // Collapse identified aliases on the display copy only.
        for (String key : new ArrayList<>(balances.keySet())) {
            if (!key.startsWith("Wepod|") && !key.startsWith("Pasargad|")) continue;
            String destination = DottedAccountMigration.storageKey(key);
            if (destination.equals(key)) continue;
            Bank b = balances.remove(key);
            Bank current = balances.get(destination);
            if (current == null || b.date > current.date)
                balances.put(destination, new Bank("Pasargad", b.amount, b.date, b.sender,
                    accountOfKey(destination)));
        }
        // Unknown snapshots may overlap each other or any named account. Preserve the
        // underlying data for a later source-proven repair, but never sum overlapping slots.
        if (balances.containsKey("Wepod") || balances.containsKey("Pasargad")) {
            for (String key : balances.keySet()) {
                if (!key.startsWith("Pasargad|")) continue;
                balances.remove("Wepod");
                balances.remove("Pasargad");
                return;
            }
            Bank w = balances.get("Wepod"), p = balances.get("Pasargad");
            if (w != null && p != null) balances.remove(w.date > p.date ? "Pasargad" : "Wepod");
        }
    }

    static void limitZaminBalancesForDisplay(Map<String, Bank> balances, Set<String> excluded) {
        Bank unassigned = balances.get("Zamin");
        if (unassigned == null) return;
        Map.Entry<String, Bank> onlyAccount = null;
        for (Map.Entry<String, Bank> entry : balances.entrySet()) {
            if (!entry.getKey().startsWith("Zamin|")) continue;
            if (onlyAccount != null) {
                balances.remove("Zamin");
                return;
            }
            onlyAccount = entry;
        }
        if (onlyAccount != null) {
            // A newer unassigned balance might belong to the excluded account. Keep the
            // explicitly excluded row visible rather than letting the unassigned row count.
            balances.remove(unassigned.date > onlyAccount.getValue().date
                    && !isExcluded(excluded, onlyAccount.getKey())
                ? onlyAccount.getKey() : "Zamin");
        }
    }

    /** Orders the supplied banks for display: included banks first (sorted by the given mode),
     *  followed by excluded accounts (also sorted among themselves). The input map's own order is
     *  never modified. */
    static List<Bank> orderForDisplay(Map<String, Bank> banks, Set<String> excluded) {
        return orderForDisplay(banks, excluded, SORT_BALANCE_HIGH);
    }

    static List<Bank> orderForDisplay(Map<String, Bank> banks, Set<String> excluded, int sort) {
        List<Bank> included = new ArrayList<>();
        List<Bank> excludedBanks = new ArrayList<>();
        for (Bank b : banks.values()) {
            if (isExcluded(excluded, storageKey(b.name, b.account))) excludedBanks.add(b);
            else included.add(b);
        }
        sortBanks(included, sort);
        sortBanks(excludedBanks, sort);
        included.addAll(excludedBanks);
        return included;
    }

    private static void sortBanks(List<Bank> banks, int sort) {
        switch (sort) {
            case SORT_BALANCE_HIGH:
                banks.sort((a, b) -> Long.compare(b.amount, a.amount));
                break;
            case SORT_BALANCE_LOW:
                banks.sort((a, b) -> Long.compare(a.amount, b.amount));
                break;
            case SORT_DATE_RECENT:
                banks.sort((a, b) -> Long.compare(b.date, a.date));
                break;
            case SORT_DATE_OLDEST:
                banks.sort((a, b) -> Long.compare(a.date, b.date));
                break;
            default:
                break;
        }
    }

    /** Orders the stored balances for the bank-list UI as one flat card per bank entry: every
     *  account of a multi-account bank ranks by its own sort key, exactly like a separate bank.
     *  Included entries come first (sorted by the given mode), then excluded entries in the
     *  same order. The input map's own order is never modified. */
    static List<List<Bank>> groupedForDisplay(Map<String, Bank> banks, Set<String> excluded, int sort) {
        List<Bank> included = new ArrayList<>();
        List<Bank> excludedBanks = new ArrayList<>();
        for (Bank b : banks.values()) {
            if (isExcluded(excluded, storageKey(b.name, b.account))) excludedBanks.add(b);
            else included.add(b);
        }
        sortBanks(included, sort);
        sortBanks(excludedBanks, sort);
        included.addAll(excludedBanks);
        List<List<Bank>> out = new ArrayList<>();
        for (Bank b : included)
            out.add(java.util.Collections.singletonList(b));
        return out;
    }

    /** The persisted bank-list sort mode, {@link #SORT_BALANCE_HIGH} when never chosen. */
    static int getSort(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE).getInt(KEY_SORT, SORT_BALANCE_HIGH);
    }

    static void setSort(Context context, int mode) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE).edit().putInt(KEY_SORT, mode).apply();
    }

    /** How many days without a balance SMS mark a bank's balance stale. Zero or negative means never
     *  (the freshness warning is off). Shared with the widget, so both call this one source. */
    static int getStaleDays(Context context) {
        int n = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getInt(KEY_STALE_DAYS, DEFAULT_STALE_DAYS);
        return n > 0 ? n : 0;
    }

    /** Sets the staleness threshold in days; 0 (or any non-positive value) disables the warning. */
    static void setStaleDays(Context context, int days) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .edit().putInt(KEY_STALE_DAYS, Math.max(0, days)).apply();
    }

    /** Whether the history breakdown opens every year, month and day by default instead of only the
     *  current year, month and its days. A debug-only choice: expanding everything is slow and
     *  meant for diagnostics, so it lives in the hidden debug menu rather than Display.
     *
     *  <p>Off unless turned on there, so a first open shows the freshest history rather than
     *  the whole account. Each level still opens on its own, so this is the only thing that can ask
     *  for everything, and it is a deliberate choice rather than a default. */
    static boolean getExpandAllHistory(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_EXPAND_ALL_HISTORY, false);
    }

    static boolean isDebugMenuUnlocked(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_DEBUG_MENU_UNLOCKED, false);
    }

    static void setDebugMenuUnlocked(Context context) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DEBUG_MENU_UNLOCKED, true).apply();
    }

    static void setExpandAllHistory(Context context, boolean on) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_EXPAND_ALL_HISTORY, on).apply();
    }

    /** One-time move of expand-all out of the Display menu. Anyone who had it on gets the fast
     *  default back: the switch no longer exists where they left it, and a hidden slow mode
     *  must not survive the upgrade. Debug users can turn it back on in the debug menu.
     *  Idempotent; safe to call on every start. */
    static final String KEY_EXPAND_ALL_DEBUG_MIGRATED = "expand_all_debug_migrated";

    static void migrateExpandAllToDebugMenu(Context context) {
        SharedPreferences prefs =
            context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
        if (prefs.getBoolean(KEY_EXPAND_ALL_DEBUG_MIGRATED, false)) return;
        prefs.edit().putBoolean(KEY_EXPAND_ALL_HISTORY, false)
            .putBoolean(KEY_EXPAND_ALL_DEBUG_MIGRATED, true).apply();
    }

    static boolean getShowInsights(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOW_INSIGHTS, false);
    }

    static void setShowInsights(Context context, boolean on) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHOW_INSIGHTS, on).apply();
    }

    static boolean getDetectInternalTransfers(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_DETECT_INTERNAL_TRANSFERS, true);
    }

    static void setDetectInternalTransfers(Context context, boolean on) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_DETECT_INTERNAL_TRANSFERS, on).apply();
        notifyHistoryChanged();
    }

    static boolean getShowCommitments(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_SHOW_COMMITMENTS, true);
    }

    static void setShowCommitments(Context context, boolean on) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SHOW_COMMITMENTS, on).apply();
    }

    /** How many whole days a balance has gone without a refresh, or 0 when its SMS date is unknown
     *  (or the freshness warning is off). A date of 0 (a restored or hand-entered balance) is never
     *  flagged: there is nothing to measure freshness against. */
    static int staleDays(Context context, long date) {
        if (date <= 0 || getStaleDays(context) <= 0) return 0;
        int days = (int) ((System.currentTimeMillis() - date) / 86400000L);
        return days > 0 ? days : 0;
    }

    /** Whether a balance is stale: its last SMS is older than the configured freshness window. */
    static boolean isStale(Context context, long date) {
        int threshold = getStaleDays(context);
        if (threshold <= 0 || date <= 0) return false;
        return (System.currentTimeMillis() - date) > threshold * 86400000L;
    }

    /** Whether the first-run introduction has already been shown. Lives in the preferences file (not
     *  the data file) so it survives the in-app "Reset & rescan" — the store is wiped, the intro is not. */
    static boolean isOnboardingSeen(Context context) {
        return context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_ONBOARDING_SEEN, false);
    }

    /** Marks the first-run introduction as seen, so it is not shown again. */
    static void setOnboardingSeen(Context context, boolean seen) {
        context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ONBOARDING_SEEN, seen).apply();
    }

    /** Scans the inbox for balance messages and merges them into the saved store, then persists the
     *  result. Returns how many bank balance messages were matched.
     *
     *  This method is synchronized and re-reads the authoritative store INSIDE the lock: the caller's
     *  map can be a stale snapshot taken the moment before an overlapping scan won the lock, so merging
     *  into a fresh copy guarantees one scan can never overwrite a newer balance written by another (the
     *  fresh copy is merged, persisted, and then copied back into the caller's map so its view stays
     *  authoritative too). Balances are persisted BEFORE the watermark is advanced, so a process death
     *  in between can only cause a harmless re-read of already-scanned rows, never a permanently skipped
     *  message.
     *
     *  Incremental reads only query messages newer than the last-scanned watermark, so refreshes stay
     *  fast no matter how large the inbox grows, and each bank only ever receives newer data. The full
     *  first scan (fresh install, or after the supported-bank list changes) reads the whole inbox so
     *  every bank keeps its newest balance message, but stops as soon as every reachable supported
     *  sender has matched once. Senders are resolved before parsing, skipping the regex pass for the
     *  non-bank tail. */
    static synchronized int scanSms(Context context, LinkedHashMap<String, Bank> saved) {
        return scanSms(context, saved, null);
    }

    /** Same as {@link #scanSms(Context, LinkedHashMap)} with advisory progress. */
    static synchronized int scanSms(Context context, LinkedHashMap<String, Bank> saved,
            WorkProgress progress) {
        return scanSmsOutcome(context, saved, progress).changed;
    }

    /** A checked inbox is not a claim that any saved account balance is current. */
    static final class ScanOutcome {
        enum Status { SUCCESS, NO_ACCESS, PROVIDER_ERROR, SAVE_ERROR, SOURCE_ERROR, SCRATCH_ERROR, BUSY }
        final Status status;
        final int changed;
        final boolean historyPass;

        ScanOutcome(Status status, int changed) {
            this(status, changed, false);
        }

        private ScanOutcome(Status status, int changed, boolean historyPass) {
            this.status = status;
            this.changed = changed;
            this.historyPass = historyPass;
        }

        boolean succeeded() { return status == Status.SUCCESS; }

        ScanOutcome fromHistoryPass(int balanceChanges) {
            return new ScanOutcome(status, balanceChanges + changed, true);
        }
    }

    static synchronized ScanOutcome scanSmsOutcome(Context context,
            LinkedHashMap<String, Bank> saved, WorkProgress progress) {
        DeferredFailure deferred = new DeferredFailure();
        ScanFailure.begin();
        Attempt attempt = new Attempt(context, Pass.BALANCE);
        ScanFailure.at(Operation.BALANCE_OPEN_SCRATCH);
        try (ScanMessageBodies bodies = new ScanMessageBodies(context)) {
            return attempt.finish(scanSmsChecked(context, saved, progress, bodies, attempt, deferred));
        } catch (ScanMessageBodies.Failure e) {
            ScanFailure.caught(e);
            Log.w(TAG, "balance scan temporary storage failed", e);
            return attempt.finish(new ScanOutcome(ScanOutcome.Status.SCRATCH_ERROR, 0));
        } catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, "balance scan could not complete", e);
            return attempt.finish(new ScanOutcome(attempt.failureStatus(), 0));
        } finally {
            deferred.restore();
            ScanFailure.clear();
        }
    }

    private static ScanOutcome scanSmsChecked(Context context, LinkedHashMap<String, Bank> saved,
            WorkProgress progress, ScanMessageBodies bodies, Attempt attempt,
            DeferredFailure deferred) throws Exception {
        ScanFailure.at(Operation.BALANCE_CHECK_PERMISSION);
        if (context.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED)
            return new ScanOutcome(ScanOutcome.Status.NO_ACCESS, 0);
        ScanFailure.at(Operation.BALANCE_CHECK_RESET);
        boolean resetWasPending = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_RESET_IN_PROGRESS, false);
        if (resetWasPending && !recoverReset(context))
            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
        boolean accountsMigrated;
        ScanFailure.at(Operation.BALANCE_MIGRATE_ACCOUNTS);
        try { accountsMigrated = DottedAccountMigration.ensure(context); }
        catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, "account migration failed", e);
            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
        }
        ScanFailure.at(Operation.BALANCE_READING_PROGRESS);
        if (progress != null) progress.stage(R.string.scan_stage_reading);
        attempt.stage(Stage.READING_DATA);
        LinkedHashMap<String, Bank> current = read(context);
        ScanFailure.at(Operation.BALANCE_READ_CHECKPOINT);
        SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
        long watermark = prefs.getLong(KEY_SCANNED_THROUGH, 0);
        long cursorDate = prefs.getLong(KEY_SCANNED_RAW_THROUGH, watermark);
        long cursorId = prefs.getLong(KEY_SCANNED_ID, 0);
        int rulesVersion = BankRules.VERSION;
        // Inbox dates are trusted as-served and each row is clamped to the device clock, so a forged
        // or clock-skewed message dated in the future can never push the watermark past real time.
        // A watermark that now lies AHEAD of the clock means the device clock moved backward since the
        // last scan (travel, NTP correction): messages arriving after the rollback are dated before the
        // watermark, so a plain incremental read would skip every one of them. Treat that as a full
        // rescan, which re-reads the whole inbox and re-pins the watermark under the current clock.
        long now = System.currentTimeMillis();
        boolean rulesChanged = prefs.getInt(KEY_RULES_VERSION, -1) != rulesVersion;
        RecentBankSms recent = new RecentBankSms(KEY_SCANNED_ID, now);
        ScanFailure.at(Operation.BALANCE_CHECK_RETRIES);
        boolean full = resetWasPending || watermark == 0 || watermark > now || rulesChanged
            || campaignRepairDue(context, KEY_BLU_BALANCE_REPAIR_RETRY, now)
            || retrySourceEvidence(context, KEY_SOURCE_PENDING_BALANCE,
                KEY_SOURCE_FAILURE_BALANCE, KEY_SOURCE_RETRY_BALANCE);
        boolean recovering = false;
        if (!full) {
            attempt.stage(Stage.READING_INBOX);
            ScanFailure.at(Operation.BALANCE_QUERY_INBOX);
            recovering = recent.needsRebuild(context, prefs, cursorDate, cursorId);
            full = recovering;
        }
        attempt.mode(full);
        if (full && !recovering) {
            watermark = 0;
            cursorDate = 0;
            cursorId = 0;
        }
        int matched = accountsMigrated ? 1 : 0;
        long newest = 0;
        long newestRaw = 0;
        long newestId = 0;
        String selection = !full
            ? "(" + Telephony.Sms.DATE + " > ? OR (" + Telephony.Sms.DATE
                + " = ? AND " + Telephony.Sms._ID + " > ?))" : null;
        String[] args = selection != null ? new String[]{Long.toString(cursorDate),
            Long.toString(cursorDate), Long.toString(cursorId)} : null;

        // Collect every matching message (sender, body, the time it can be dated to, stated
        // balance). A bank that sends a fee and the transfer it belongs to in the wrong order
        // surfaces here as two rows whose times disagree with their true chronology; the
        // recent-movements window below reconciles that before the balance is chosen. A full scan reads the whole inbox (like the
        // history scan), because with per-account composite keys the newest message of one account
        // never proves another account's balance is current.
        Map<String, List<Object[]>> rowsByKey = new LinkedHashMap<>();
        List<SourceEvidence> sourceRows = new ArrayList<>();
        boolean scanSucceeded = true;
        attempt.stage(Stage.READING_INBOX);
        ScanFailure.at(Operation.BALANCE_QUERY_INBOX);
        try (Cursor cursor = context.getContentResolver().query(
            Telephony.Sms.Inbox.CONTENT_URI,
            new String[]{Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE,
                Telephony.Sms._ID}, selection, args,
            Telephony.Sms.DATE + " DESC, " + Telephony.Sms._ID + " DESC")) {
            if (cursor == null) {
                scanSucceeded = false;
            } else {
                while (true) {
                    ScanFailure.at(Operation.INBOX_MOVE_CURSOR);
                    if (!cursor.moveToNext()) break;
                    ScanFailure.at(Operation.BALANCE_READ_ROW);
                    long rawArrival = cursor.getLong(2);
                    long rowId = cursor.getLong(3);
                    long arrival = Math.min(rawArrival, now);
                    if (newest < arrival) newest = arrival;
                    if (arrival > newestRaw
                            || (arrival == newestRaw && rowId > newestId)) {
                        // The cursor follows the clamped delivery time. A future-dated SMS must
                        // remain queryable without pushing the cursor beyond a genuinely later
                        // message whose provider date is still before that forged future date.
                        newestRaw = arrival;
                        newestId = rowId;
                    }
                    String sender = cursor.getString(0);
                    ScanFailure.at(Operation.BALANCE_RESOLVE_SENDER);
                    String bank = BankRules.resolve(sender);
                    if (bank == null) continue;
                    recent.record(rawArrival, rowId);
                    ScanFailure.at(Operation.BALANCE_READ_BODY);
                    String body = cursor.getString(1);
                    bank = BankIdentity.messageBank(bank, sender, body);
                    // Keep the provider's stable timestamp for evidence identity. The clamped
                    // value above remains the scan watermark/event-time input, so a future-dated
                    // SMS cannot create a new physical source row on every later scan.
                    ScanFailure.at(Operation.BALANCE_STAGE_BODY);
                    SourceEvidence evidence = new SourceEvidence(sender, bodies.stage(body), rawArrival);
                    sourceRows.add(evidence);
                    ScanFailure.at(Operation.BALANCE_EXTRACT_AMOUNT);
                    long value = extract(bank, body);
                    if (value < 0) continue;
                    ScanFailure.at(Operation.BALANCE_PARSE_DATE);
                    long eventDate = MessageDate.eventTime(body, arrival, BankRules.calendar(bank));
                    evidence.balanceBank = bank;
                    ScanFailure.at(Operation.BALANCE_PARSE_ACCOUNT);
                    evidence.balanceAccount = BankRules.extractAccount(bank, body);
                    evidence.balanceDate = eventDate;
                    evidence.balance = value;
                    String key = storageKey(bank, evidence.balanceAccount);
                    // Recovery also reads old rows. Preserve the normal incremental tie-break
                    // only for messages that independently passed the previous cursor.
                    boolean fresh = !full || (recovering && (rawArrival > cursorDate
                        || (rawArrival == cursorDate && rowId > cursorId)));
                    rowsByKey.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(new Object[]{sender, evidence.bodyRef, eventDate, fresh});
                }
            }
        } catch (ScanMessageBodies.Failure e) {
            throw e;
        } catch (Exception e) {
            ScanFailure.caught(e);
            scanSucceeded = false;
            Log.w(TAG, "scan failed", e);
        }
        if (!scanSucceeded) return new ScanOutcome(ScanOutcome.Status.PROVIDER_ERROR, 0);
        attempt.stage(Stage.VERIFYING_SOURCE);
        Bank previousBlu = current.get("Blu");
        Bank retractedCampaignBalance = null;
        boolean campaignLookupFailed = false;
        if (full) {
            try {
                ScanFailure.at(Operation.BALANCE_REPAIR_CAMPAIGN);
                retractedCampaignBalance = retractBluCampaignBalance(
                    context, current, rowsByKey, sourceRows, now);
            } catch (ScanMessageBodies.Failure e) {
                throw e;
            } catch (Exception e) {
                deferred.capture(e);
                campaignLookupFailed = true;
                Log.w(TAG, "Blu balance campaign evidence unavailable");
            }
        }
        // Wepod only recently gained account keys. Its newest SMS may already be gone from the
        // inbox, so upgrade a source-proven retained snapshot before the legacy-slot cleanup can
        // replace it with an older message (possibly belonging to a different account).
        ScanFailure.at(Operation.BALANCE_MIGRATE_RETAINED);
        if (full) {
            int repaired = migrateRetainedAccountBalance(context, current, sourceRows, now, "Wepod", false);
            if (repaired < 0) return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
            matched += repaired;
        }
        ScanFailure.at(Operation.BALANCE_CHECK_MIGRATION);
        boolean retryZamin = prefs.getBoolean(KEY_ZAMIN_BALANCE_RETRY, false);
        int zaminMigration = full || retryZamin
            ? migrateRetainedAccountBalance(context, current, sourceRows, now, "Zamin", rulesChanged) : 0;
        matched += Math.max(0, zaminMigration);
        // A full re-scan that re-keys a bank's messages per account supersedes the legacy plain
        // bank slot (which pre-dates account extraction): drop it so the old merged balance is not
        // kept next to — and summed with — the new per-account slots. Banks with no account-bearing
        // message in the inbox keep their plain slot untouched, and composite keys are never removed
        // here because they are not names of banks.
        ScanFailure.at(Operation.BALANCE_SPLIT_ACCOUNTS);
        if (full) {
            Set<String> splitBanks = new HashSet<>();
            for (String k : rowsByKey.keySet()) {
                int bar = k.indexOf('|');
                if (bar > 0) splitBanks.add(k.substring(0, bar));
            }
            // Zamin still sends accountless movements. Keep their snapshots unless source proof
            // replaces them; the dashboard and widget avoid adding them to named accounts.
            splitBanks.remove("Zamin");
            splitBanks.remove("Pasargad");
            if (!splitBanks.isEmpty()) current.keySet().removeIf(splitBanks::contains);
        }

        ScanFailure.at(Operation.BALANCE_SOURCE_REPLACEMENTS);
        Map<SourceEvidence, String> balanceReplacements = full
            ? balanceSourceReplacements(context, current, sourceRows) : java.util.Collections.emptyMap();
        attempt.stage(Stage.RECONCILING);
        Map<String, Bank> balanceSnapshots = full ? new HashMap<>(current) : java.util.Collections.emptyMap();
        // An empty full scan cannot rebuild the shared window. Keep it available for History,
        // even when there are no saved Balance cards. Incremental scans can still migrate it.
        ScanFailure.at(Operation.BALANCE_READ_WINDOW);
        boolean hasBalanceRows = !rowsByKey.isEmpty();
        boolean updateWindow = hasBalanceRows || (!full && windowNeedsMigration(context));
        Map<String, List<Reconcile.Entry>> windows = full ? new HashMap<>()
            : updateWindow ? loadRecentMovements(context) : java.util.Collections.emptyMap();
        for (Map.Entry<String, List<Object[]>> e : rowsByKey.entrySet()) {
            String key = e.getKey();
            String bank = bankOfKey(key);
            List<Object[]> rows = e.getValue();
            // Merge this scan's movements into the recent-movements window and reconcile the unique
            // balance chain, so a fee and its transfer that the bank sent in the wrong order are seen
            // in their true order instead of by arrival time.
            Map<String, String> sigSender = new HashMap<>();
            ScanFailure.at(Operation.BALANCE_MERGE_WINDOW);
            List<Reconcile.Entry> merged = mergedForWindow(windows.get(key), rows, sigSender, bank);
            ScanFailure.at(Operation.BALANCE_RECONCILE);
            List<Reconcile.Entry> chain = reconcile(merged);

            ScanFailure.at(Operation.BALANCE_SELECT_LATEST);
            Object[] newestArr = newestRow(rows);
            Reconcile.Entry chosen = null;
            String chosenSender = null;
            boolean chainTrusted = chain != null && !chain.isEmpty()
                && isChainMovement(chain, bank, (String) newestArr[0], ScanMessageBodies.read(newestArr[1]),
                    (Long) newestArr[2]);
            if (chainTrusted) {
                Reconcile.Entry last = chain.get(chain.size() - 1);
                chosen = last;
                chosenSender = sigSender.get(last.sig);
            } else {
                long bal = extract(bank, ScanMessageBodies.read(newestArr[1]));
                if (bal >= 0) {
                    chosen = new Reconcile.Entry((Long) newestArr[2], 0, bal, null);
                    chosenSender = (String) newestArr[0];
                }
            }
            if (chosen != null) {
                Bank existing = current.get(key);
                // Only move the stored balance forward in time. The chain-resolved branch must not
                // regress a newer stored entry when the last message is gone or a late,
                // out-of-order movement resolves as the chain tail.
                // Incremental rows have already passed the (DATE, _id) cursor, so an equal event
                // date may carry a newer balance. Retained sources have no inbox cursor flag.
                boolean changed = existing == null || chosen.date > existing.date
                    || (newestArr.length > 3 && Boolean.TRUE.equals(newestArr[3])
                        && chosen.date == existing.date
                        && (Long) newestArr[2] == chosen.date);
                if (("Zamin".equals(bank) || "Pasargad".equals(bank))
                        && existing != null && existing.account != null
                        && chosen.date == existing.date && chosen.balance != existing.amount) {
                    ScanFailure.at(Operation.BALANCE_VERIFY_ARRIVAL);
                    changed = balanceArrivedLater(context, existing, key, chosen, sourceRows);
                }
                // A rules reparse may correct the same physical source to an earlier date or a
                // different amount/account. Only prior observations proving the saved snapshot came
                // from this source can override the normal no-regression rule.
                String superseded = null;
                for (Map.Entry<SourceEvidence, String> replacement : balanceReplacements.entrySet()) {
                    SourceEvidence source = replacement.getKey();
                    if (key.equals(storageKey(source.balanceBank, source.balanceAccount))
                            && source.balanceDate == chosen.date && source.balance == chosen.balance) {
                        superseded = replacement.getValue();
                        // Proof that account A's snapshot changed into B does not prove that B's
                        // independently retained snapshot is stale. Only the superseded slot itself
                        // may bypass the normal date guard.
                        if (key.equals(superseded))
                            changed |= existing == null || existing.date != chosen.date
                                || existing.amount != chosen.balance;
                        break;
                    }
                }
                // The dedicated Zamin rekey owns its plain slot: it must not disappear if the
                // retained observation or the exclusion could not be saved.
                if (superseded != null && !"Zamin".equals(superseded) && !"Wepod".equals(superseded)
                        && !superseded.equals(key)) {
                    Bank obsoleteSnapshot = balanceSnapshots.get(superseded);
                    if (obsoleteSnapshot != null && current.get(superseded) == obsoleteSnapshot) {
                        current.remove(superseded);
                        if (!changed) matched++;
                    }
                }
                if (changed && !(zaminMigration < 0 && "Zamin".equals(key))) {
                    matched++;
                    current.put(key, new Bank(bank, chosen.balance, chosen.date,
                        chosenSender != null ? chosenSender : (existing != null ? existing.sender : null),
                        accountOfKey(key)));
                }
            }
            ScanFailure.at(Operation.BALANCE_PRUNE_WINDOW);
            windows.put(key, pruneSortedWindow(merged));
        }
        if (retractedCampaignBalance != null && !current.containsKey("Blu")) matched++;
        ScanFailure.at(Operation.BALANCE_CHECK_SCRATCH);
        bodies.check();
        attempt.stage(Stage.VERIFYING_SOURCE);
        boolean sourceOk = captureSources(context, sourceRows, BankRules.VERSION,
            KEY_SOURCE_PENDING_BALANCE, KEY_SOURCE_FAILURE_BALANCE, deferred);
        boolean campaignRepairPending = campaignLookupFailed && current.get("Blu") == previousBlu;
        ScanFailure.at(Operation.BALANCE_SOURCE_RETRY);
        boolean holdWatermark = holdForSourceRetry(prefs, KEY_SOURCE_FAILURE_BALANCE, sourceOk)
            || (zaminMigration < 0 && rowsByKey.containsKey("Zamin"));
        boolean emptyFullScan = full && !hasBalanceRows && !current.isEmpty();
        sourceRows.clear();
        rowsByKey.clear();
        ScanFailure.at(Operation.BALANCE_CLOSE_SCRATCH);
        bodies.close();
        attempt.stage(Stage.WRITING_DATA);
        ScanFailure.at(Operation.BALANCE_SAVING_PROGRESS);
        if (progress != null) progress.stage(R.string.scan_stage_saving);
        if (!write(context, current, retractedCampaignBalance)
                || (full && !hasBalanceRows && !encryptLegacyScanCache(context, KEY_RECENT_MOVEMENTS))
                || (updateWindow && !saveRecentMovements(context, windows)))
            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
        if (full && !recordCampaignRepairRetry(context, KEY_BLU_BALANCE_REPAIR_RETRY,
                now, campaignRepairPending)) return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
        // A saved-source migration can retry without rescanning the inbox. Its failures must
        // not create a pending inbox identity for a message that is no longer there.
        ScanFailure.at(Operation.BALANCE_SAVE_MIGRATION_RETRY);
        if (zaminMigration < 0 && !retryZamin) {
            if (!prefs.edit().putBoolean(KEY_ZAMIN_BALANCE_RETRY, true).commit())
                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
        } else if (zaminMigration >= 0 && retryZamin) {
            prefs.edit().remove(KEY_ZAMIN_BALANCE_RETRY).apply();
        }
        // A full scan that finds no bank message at all could not have re-derived anything, so it
        // must not confirm the rules version or advance the watermark: the stored balances may be
        // stale (the messages they came from are gone, or the SMS store is not available yet) and
        // the rebuild must be retried on the next open instead of being marked as done.
        if (emptyFullScan && !holdWatermark && android.os.Build.VERSION.SDK_INT >= 37) {
            // Remember notices already seen without confirming a pending balance rebuild.
            SharedPreferences.Editor editor = prefs.edit();
            recent.save(editor);
            if (!editor.commit()) return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
        } else if (!emptyFullScan) {
            ScanFailure.at(Operation.BALANCE_SAVE_CHECKPOINT);
            SharedPreferences.Editor editor = prefs.edit().putInt(KEY_RULES_VERSION, rulesVersion);
            boolean cursorAdvanced = !holdWatermark
                && (newestRaw > cursorDate
                    || (newestRaw == cursorDate && newestId > cursorId));
            if (cursorAdvanced) {
                editor.putLong(KEY_SCANNED_THROUGH, newest)
                    .putLong(KEY_SCANNED_RAW_THROUGH, newestRaw)
                    .putLong(KEY_SCANNED_ID, newestId);
            }
            if (holdWatermark) editor.remove(KEY_RULES_VERSION);
            else recent.save(editor);
            if (!editor.commit()) return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
        }
        ScanFailure.at(Operation.BALANCE_COPY_RESULT);
        saved.clear();
        saved.putAll(current);
        if (!sourceOk) ScanFailure.at(Operation.BALANCE_SOURCES_PENDING);
        else if (campaignRepairPending) ScanFailure.at(Operation.BALANCE_REPAIR_CAMPAIGN);
        if (!sourceOk || campaignRepairPending) deferred.restore();
        return new ScanOutcome(sourceOk && !campaignRepairPending ? ScanOutcome.Status.SUCCESS
            : ScanOutcome.Status.SOURCE_ERROR, matched);
    }

    /** One recognized SMS and the parse result, if this scanner recognized one. */
    private static final class SourceEvidence {
        final String sender;
        final Object bodyRef;
        final long arrival;
        String historySlot;
        Transaction transaction;
        String balanceBank;
        String balanceAccount;
        long balanceDate;
        Long balance;

        SourceEvidence(String sender, Object bodyRef, long arrival) {
            this.sender = sender;
            this.bodyRef = bodyRef;
            this.arrival = arrival;
        }

        String body() { return ScanMessageBodies.read(bodyRef); }
    }

    private static String physicalMessageKey(String sender, String body, long arrival) {
        return contentHash(sender, body) + "|" + arrival;
    }

    private static boolean campaignRepairDue(Context context, String key, long now) {
        long retryAt = DataGeneration.dataPrefs(context).getLong(key, 0);
        return retryAt > 0 && (retryAt <= now || retryAt - now > SOURCE_RECOVERY_INTERVAL_MS);
    }

    private static boolean recordCampaignRepairRetry(Context context, String key, long now,
            boolean pending) {
        ScanFailure.at(Operation.SAVE_CAMPAIGN_RETRY);
        SharedPreferences prefs = DataGeneration.dataPrefs(context);
        if (pending)
            return prefs.edit().putLong(key, now + SOURCE_RECOVERY_INTERVAL_MS).commit();
        return !prefs.contains(key) || prefs.edit().remove(key).commit();
    }

    /** Publish the repair request with the restored rows, without changing the live scan cursors. */
    static void requestBluRepairAfterRestore(Context context, boolean balance, boolean history)
            throws Exception {
        if (!balance && !history) return;
        SharedPreferences.Editor editor = DataGeneration.dataPrefs(context).edit();
        long now = System.currentTimeMillis();
        if (balance) editor.putLong(KEY_BLU_BALANCE_REPAIR_RETRY, now);
        if (history) editor.putLong(KEY_BLU_HISTORY_REPAIR_RETRY, now);
        if (!editor.commit()) throw new Exception("Blu restore repair request could not be saved");
    }

    // Frozen evidence for the one known historical false parse. New SMS never use this pattern.
    private static final String BLU_CAMPAIGN_LINK = "https://campaign.blubank.com/2x";
    private static final Pattern LEGACY_CAMPAIGN_BALANCE = Pattern.compile(
        "(?:موجودی حساب|مانده حساب|موجودی|مانده|available balance|balance|bal)"
            + "[^\\d]{0,12}?([0-9][0-9,]*)", Pattern.CASE_INSENSITIVE);

    private static boolean isRejectedBluCampaign(String bank, String body) {
        if (!"Blu".equals(bank) || body == null || !body.contains(BLU_CAMPAIGN_LINK)) return false;
        String normalized = normalizeLetters(body);
        String headline = "روی موجودیت 2 بار حساب کن";
        if (!normalized.contains(headline)) return false;
        boolean hasHeadline = false;
        boolean hasLink = false;
        for (String line : normalized.split("\\r\\n|\\r|\\n")) {
            hasHeadline |= line.trim().equals(headline);
            hasLink |= line.trim().equals(BLU_CAMPAIGN_LINK);
        }
        if (!hasHeadline || !hasLink || SmsPatterns.otp.matcher(normalized).find()) return false;
        String oldBalance = lastGroup(LEGACY_CAMPAIGN_BALANCE, normalized);
        return oldBalance != null && toLong(oldBalance) == BLU_CAMPAIGN_FALSE_BALANCE
            && extract(bank, body) < 0;
    }

    /** Exact raw identity: normalized content can merge distinct messages with different evidence. */
    private static String sourceRecoveryIdentity(String sender, String body, long arrival) {
        try {
            String identity = new JSONArray().put(sender).put(body).put(arrival).toString();
            return Base64.encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(identity.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException("source recovery identity could not be computed", e);
        }
    }

    private static Bank retractBluCampaignBalance(Context context, Map<String, Bank> current,
            Map<String, List<Object[]>> rowsByKey, List<SourceEvidence> inbox, long now) throws Exception {
        Bank saved = current.get("Blu");
        if (saved == null || !"Blu".equals(saved.name) || saved.account != null
                || saved.amount != BLU_CAMPAIGN_FALSE_BALANCE || !"Blu".equals(BankRules.resolve(saved.sender)))
            return null;

        CalendarSystem calendar = BankRules.calendar("Blu");
        Set<String> inboxCampaigns = new HashSet<>();
        Set<String> inboxSources = new HashSet<>();
        for (SourceEvidence source : inbox) {
            if (!"Blu".equals(BankRules.resolve(source.sender))) continue;
            String body = source.body();
            String key = bluRepairEventKey(source.sender, body, source.arrival);
            inboxSources.add(key);
            if (!saved.sender.equals(source.sender)) continue;
            if (source.balance != null && source.balanceAccount == null
                    && source.balance == saved.amount && source.balanceDate == saved.date) return null;
            // The rejected body produced 2 rials under the old rules. Require its original
            // arrival to reproduce the saved event time without re-clamping it to today's clock.
            if (source.arrival > 0 && source.arrival <= now
                    && isRejectedBluCampaign("Blu", body)
                    && BankRules.extractAccount("Blu", body) == null
                    && MessageDate.eventTime(body, source.arrival, calendar) == saved.date)
                inboxCampaigns.add(key);
        }

        // The inbox may no longer contain the promotion or the preceding real balance. Verify
        // archived observations against their source, and include a valid replacement in the scan.
        Set<String> observedCampaigns = new HashSet<>();
        boolean[] competingBalance = {false};
        Object[][] newestRetained = {null};
        long[] retainedArrival = {0};
        long[] retainedAmount = {0};
        boolean[] retainedTie = {false};
        SourceStore.forEachSourceWithObservations(context, 256, (source, transactions, balances) -> {
            if (competingBalance[0] || !"Blu".equals(source.bank)
                    || !"Blu".equals(BankRules.resolve(source.sender))) return;
            boolean sameSender = saved.sender.equals(source.sender);
            long balance = extract("Blu", source.rawBody);
            long event = balance >= 0 && source.arrivalTime > 0
                    && BankRules.extractAccount("Blu", source.rawBody) == null
                ? MessageDate.eventTime(source.rawBody, source.arrivalTime, calendar) : -1;
            // The archive can have a real balance in raw SMS without a balance observation.
            if (sameSender && balance == saved.amount && event == saved.date) {
                competingBalance[0] = true;
                return;
            }
            String key = bluRepairEventKey(source.sender, source.rawBody, source.arrivalTime);
            for (SourceStore.BalanceObservation old : balances) {
                if (!"Blu".equals(old.bank) || old.account != null) continue;
                if (sameSender && old.date == saved.date && old.balance == saved.amount) {
                    if (!isRejectedBluCampaign("Blu", source.rawBody)) {
                        competingBalance[0] = true;
                        return;
                    }
                    observedCampaigns.add(key);
                }
                if (inboxSources.contains(key) || event < 0 || source.arrivalTime > now
                        || balance != old.balance || event != old.date) continue;
                if (newestRetained[0] != null) {
                    long retainedDate = (Long) newestRetained[0][2];
                    if (event < retainedDate
                            || (event == retainedDate && source.arrivalTime < retainedArrival[0])) continue;
                    if (event == retainedDate && source.arrivalTime == retainedArrival[0]) {
                        retainedTie[0] |= balance != retainedAmount[0];
                        continue;
                    }
                }
                newestRetained[0] = new Object[]{source.sender, source.rawBody, old.date};
                retainedArrival[0] = source.arrivalTime;
                retainedAmount[0] = balance;
                retainedTie[0] = false;
            }
        });
        // Prefer an observation of the old parse. Older installations may only have the inbox
        // source: accept that fallback only when a single exact message reproduces the saved tuple.
        Set<String> proof = observedCampaigns.isEmpty() ? inboxCampaigns : observedCampaigns;
        if (competingBalance[0] || proof.size() != 1) return null;
        current.remove("Blu");
        if (newestRetained[0] != null && !retainedTie[0]) {
            long retainedDate = (Long) newestRetained[0][2];
            boolean inboxWinsTie = inbox.stream().anyMatch(source -> "Blu".equals(source.balanceBank)
                && source.balanceAccount == null && source.balanceDate == retainedDate
                && source.arrival >= retainedArrival[0]);
            List<Object[]> replacements = rowsByKey.computeIfAbsent("Blu", key -> new ArrayList<>());
            replacements.add(inboxWinsTie ? replacements.size() : 0, newestRetained[0]);
        }
        return saved;
    }

    private static final class BluHistoryRepair {
        final Map<String, Transaction> reparsed = new HashMap<>();
        final Set<Long> removedDates = new HashSet<>();
        final Set<Long> correctedDates = new HashSet<>();
        final Set<String> completedDeferred = new HashSet<>();
        final Set<String> distinctDeliveries = new HashSet<>();
        final Set<String> protectedEvents = new HashSet<>();
        final java.util.NavigableMap<Long, Long> seeds = new java.util.TreeMap<>();
        boolean removed;

        void rememberSeed(long balance, long date) {
            seeds.put(date, balance);
        }

        void restoreSeed(Map<String, Long> balances, Map<String, Long> dates) {
            applySeed(seeds.lastEntry(), balances, dates);
        }

        void restoreSeedBefore(long date, Map<String, Long> balances, Map<String, Long> dates) {
            applySeed(seeds.lowerEntry(date), balances, dates);
        }

        private void applySeed(Map.Entry<Long, Long> seed, Map<String, Long> balances,
                Map<String, Long> dates) {
            if (seed == null || seed.getKey() <= dates.getOrDefault("Blu", Long.MIN_VALUE)) return;
            balances.put("Blu", seed.getValue());
            dates.put("Blu", seed.getKey());
        }
    }

    private static String campaignHistoryEvent(String content, long date) {
        return content + "|" + date;
    }

    private static String bluRepairEventKey(String sender, String body, long date) {
        try {
            String tuple = new JSONArray().put(sender).put(body).put(date).toString();
            return Base64.encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(ScanMessageBodies.codeUnits(tuple)), Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException("Blu repair identity could not be computed", e);
        }
    }

    /** Re-prove affected movements from their messages, including messages deleted from the inbox. */
    private static BluHistoryRepair repairBluCampaignHistory(Context context, List<Transaction> stored,
            List<SourceEvidence> inbox, List<Object[]> rows, Set<String> deferredIdentities, long now,
            ScanMessageBodies bodies, boolean historyUpgradePending) throws Exception {
        BluHistoryRepair repair = new BluHistoryRepair();
        Map<String, List<Transaction>> candidates = new HashMap<>();
        java.util.NavigableMap<Long, Set<Long>> storedBalances = new java.util.TreeMap<>();
        for (Transaction transaction : stored) {
            if (!"Blu".equals(transaction.bank) || transaction.account != null || transaction.balance == null)
                continue;
            if (transaction.content != null)
                candidates.computeIfAbsent(campaignHistoryEvent(transaction.content, transaction.date),
                    key -> new ArrayList<>()).add(transaction);
        }
        boolean noBluMovementsToRepair = candidates.isEmpty() && deferredIdentities.isEmpty()
            && inbox.stream().noneMatch(source -> "Blu".equals(BankRules.resolve(source.sender)));
        Long savedSeedDate = null;
        Long savedSeed = null;
        if (noBluMovementsToRepair) {
            // An earlier, empty upgrade pass may already have removed the only Blu movement
            // and repaired its seed. Re-prove that seed before unrelated bank rows complete
            // the pending upgrade and replace the cache.
            if (!historyUpgradePending || rows.isEmpty()) return repair;
            savedSeedDate = loadLastBalanceDates(context).get("Blu");
            if (savedSeedDate == null) return repair;
            savedSeed = loadLastBalances(context).get("Blu");
            if (savedSeed == null) return repair;
        }

        Set<String> physicalSources = new HashSet<>();
        java.util.NavigableMap<Long, SourceEvidence> statements = new java.util.TreeMap<>();
        Set<Transaction> retracted = new HashSet<>();
        Set<Transaction> competing = new HashSet<>();
        Map<Transaction, Set<String>> observedSuccessorEvents = new HashMap<>();
        Map<String, Set<Long>> recordedCampaignSeeds = new HashMap<>();
        for (SourceEvidence source : inbox) {
            if (!"Blu".equals(BankRules.resolve(source.sender))) continue;
            String body = source.body();
            addBluHistoryStatement(source.sender, body, source.arrival, now, physicalSources,
                statements, () -> source);
            protectGenuineBluTwoRialMovement(source.sender, body, source.arrival, now, candidates, competing);
        }
        SourceStore.forEachSourceWithObservations(context, 256, (source, transactions, balances) -> {
            if (!"Blu".equals(source.bank) || !"Blu".equals(BankRules.resolve(source.sender))) return;
            addBluHistoryStatement(source.sender, source.rawBody, source.arrivalTime, now, physicalSources,
                statements, () -> new SourceEvidence(source.sender, bodies.stage(source.rawBody), source.arrivalTime));
            protectGenuineBluTwoRialMovement(source.sender, source.rawBody, source.arrivalTime,
                now, candidates, competing);
            boolean campaign = isRejectedBluCampaign(source.bank, source.rawBody);
            long eventDate = MessageDate.eventTime(source.rawBody, source.arrivalTime,
                BankRules.calendar("Blu"));
            String content = contentHash(source.sender, source.rawBody);
            for (SourceStore.TransactionObservation observation : transactions) {
                Transaction observed = observation.transaction;
                if (!"Blu".equals(observed.bank) || observed.account != null || observed.content == null
                        || observed.balance == null)
                    continue;
                List<Transaction> possible = candidates.get(campaignHistoryEvent(observed.content, observed.date));
                boolean exactEvent = observed.content.equals(content) && observed.date == eventDate;
                if (!campaign && exactEvent && possible != null) {
                    String event = bluRepairEventKey(source.sender, source.rawBody, eventDate);
                    for (Transaction old : possible)
                        if (sameParse(old, observed))
                            observedSuccessorEvents.computeIfAbsent(old, key -> new HashSet<>()).add(event);
                }
                if (observed.balance != BLU_CAMPAIGN_FALSE_BALANCE) continue;
                boolean exactCampaign = campaign && exactEvent;
                // Old history could give a clockless redelivery the original campaign's date.
                // That observation proves neither this delivery's event nor a genuine competitor.
                if (possible != null && (!campaign || exactCampaign)) {
                    for (Transaction old : possible)
                        if (sameParse(old, observed)) (exactCampaign ? retracted : competing).add(old);
                }
                if (exactCampaign && observed.amount >= BLU_CAMPAIGN_FALSE_BALANCE - Long.MAX_VALUE
                        && observed.amount <= BLU_CAMPAIGN_FALSE_BALANCE) {
                    String event = bluRepairEventKey(source.sender, source.rawBody, source.arrivalTime);
                    recordedCampaignSeeds.computeIfAbsent(event, key -> new HashSet<>())
                        .add(BLU_CAMPAIGN_FALSE_BALANCE - observed.amount);
                }
            }
        });
        retracted.removeAll(competing);

        for (Transaction transaction : stored) {
            if (!"Blu".equals(transaction.bank) || transaction.account != null || transaction.balance == null)
                continue;
            if (retracted.contains(transaction)) repair.removedDates.add(transaction.date);
            else
                storedBalances.computeIfAbsent(transaction.date, key -> new HashSet<>()).add(transaction.balance);
        }
        Set<String> inboxEvents = new HashSet<>();
        Map<String, List<Object[]>> inboxRowsByContent = new HashMap<>();
        java.util.NavigableMap<Long, Set<Long>> aliasBalances = new java.util.TreeMap<>();
        storedBalances.forEach((date, amounts) -> aliasBalances.put(date, new HashSet<>(amounts)));
        statements.forEach((date, evidence) -> {
            String body = evidence == null ? null : evidence.body();
            if (evidence == null || !isRejectedBluCampaign("Blu", body)) {
                aliasBalances.computeIfAbsent(date, key -> new HashSet<>())
                    .add(evidence == null ? -1 : extract("Blu", body));
            }
        });
        for (Object[] row : rows) {
            if ("Blu".equals(row[0])) {
                SourceEvidence source = (SourceEvidence) row[4];
                String body = source.body();
                long date = (Long) row[3];
                inboxEvents.add(bluRepairEventKey(source.sender, body, date));
                inboxRowsByContent.computeIfAbsent(contentHash(source.sender, body),
                    key -> new ArrayList<>()).add(row);
            }
        }
        SourceEvidence previous = null;
        SourceEvidence lastGenuine = null;
        long lastGenuineDate = 0;
        boolean unverifiedSinceGenuine = false;
        for (Map.Entry<Long, SourceEvidence> entry : statements.entrySet()) {
            SourceEvidence source = entry.getValue();
            if (source == null) {
                // Multiple distinct sources with the same event time do not prove an order.
                previous = null;
                lastGenuine = null;
                unverifiedSinceGenuine = false;
                continue;
            }
            SourceEvidence preceding = previous;
            previous = source;
            String body = source.body();
            if (isRejectedBluCampaign("Blu", body)) continue;
            long stated = extract("Blu", body);
            if (stated < 0) {
                unverifiedSinceGenuine = true;
                continue;
            }
            SourceEvidence genuinePredecessor = lastGenuine;
            long predecessorDate = lastGenuineDate;
            boolean requireRecordedSeed = unverifiedSinceGenuine;
            unverifiedSinceGenuine = false;
            lastGenuine = source;
            long date = entry.getKey();
            lastGenuineDate = date;
            if (!repair.seeds.isEmpty()
                    && java.util.Collections.singleton(stated).equals(storedBalances.get(date)))
                repair.rememberSeed(stated, date);
            String event = bluRepairEventKey(source.sender, body, date);
            if (repair.reparsed.containsKey(event)) continue;
            List<Transaction> possible = candidates.get(campaignHistoryEvent(
                contentHash(source.sender, body), date));
            String pending = !deferredIdentities.isEmpty()
                ? sourceRecoveryIdentity(source.sender, body, source.arrival) : null;
            boolean deferred = pending != null && deferredIdentities.contains(pending);
            if (genuinePredecessor == null || preceding == null || preceding.arrival >= source.arrival
                    || extractTransaction(body) != null) continue;

            long genuineBalance;
            if (preceding == genuinePredecessor && deferred && !requireRecordedSeed) {
                genuineBalance = extract("Blu", genuinePredecessor.body());
                if (!consistentBluPredecessor(genuineBalance, predecessorDate, date, storedBalances))
                    continue;
            } else {
                if (genuinePredecessor.arrival >= preceding.arrival) continue;
                genuineBalance = verifiedBluRepairSeed(genuinePredecessor, predecessorDate, preceding,
                    date, requireRecordedSeed, storedBalances, recordedCampaignSeeds);
            }
            if (genuineBalance < 0) continue;

            // The immediate predecessor must be the campaign, and the stored parse must match
            // either the old delta against its false 2 rials or the previously repaired version.
            Transaction contaminated = parseMovement("Blu", source.sender, body, date, true,
                BLU_CAMPAIGN_FALSE_BALANCE);
            Transaction corrected = parseMovement("Blu", source.sender, body, date, true, genuineBalance);
            if (possible == null) {
                if (inboxEvents.contains(event) || deferred || corrected == null) {
                    boolean seen = applyBluRedeliveryOverride(repair, source, date, corrected,
                        inboxRowsByContent, aliasBalances);
                    if (deferred && corrected != null && !seen) {
                        repair.reparsed.put(event, corrected);
                        addBluHistoryReplay(inbox, rows, source, date);
                    }
                    if (inboxEvents.contains(event) || deferred || seen)
                        repair.rememberSeed(stated, date);
                    if (deferred) repair.completedDeferred.add(pending);
                }
                continue;
            }
            boolean needsCorrection = contaminated != null
                && possible.stream().anyMatch(old -> sameParse(old, contaminated));
            boolean alreadyCorrect = corrected != null
                && possible.stream().anyMatch(old -> sameParse(old, corrected));
            if (!needsCorrection || alreadyCorrect) {
                if (alreadyCorrect) {
                    applyBluRedeliveryOverride(repair, source, date, corrected, inboxRowsByContent, aliasBalances);
                    repair.rememberSeed(corrected.balance, date);
                    if (deferred) repair.completedDeferred.add(pending);
                }
                continue;
            }
            if (!recordedCampaignSeeds.containsKey(bluRepairEventKey(
                    preceding.sender, preceding.body(), preceding.arrival))
                    || possible.stream().filter(old -> sameParse(old, contaminated)).anyMatch(old ->
                        !java.util.Collections.singleton(event).equals(observedSuccessorEvents.get(old)))) {
                // Raw content alone proves neither that old History used the campaign nor that
                // this physical statement produced the saved movement.
                applyBluRedeliveryOverride(repair, source, date, null, inboxRowsByContent, aliasBalances);
                continue;
            }
            if (corrected == null) {
                for (Transaction old : possible)
                    if (sameParse(old, contaminated)) retracted.add(old);
                repair.removedDates.add(date);
            } else {
                if (!applyBluRedeliveryOverride(repair, source, date, corrected,
                        inboxRowsByContent, aliasBalances)) {
                    // Replay only the proven successor, so the normal merge can carry its metadata.
                    addBluHistoryReplay(inbox, rows, source, date);
                }
                repair.correctedDates.add(date);
            }
            if (corrected == null)
                applyBluRedeliveryOverride(repair, source, date, null, inboxRowsByContent, aliasBalances);
            repair.reparsed.put(event, corrected);
            repair.rememberSeed(stated, date);
            if (deferred) repair.completedDeferred.add(pending);
        }
        if (lastGenuine != null && previous != null && lastGenuine.arrival < previous.arrival) {
            long seed = verifiedBluRepairSeed(lastGenuine, lastGenuineDate, previous,
                Long.MAX_VALUE, unverifiedSinceGenuine, storedBalances, recordedCampaignSeeds);
            if (seed >= 0 && (!noBluMovementsToRepair
                    || (lastGenuineDate == savedSeedDate && seed == savedSeed))) {
                repair.rememberSeed(seed, lastGenuineDate);
            }
        }
        repair.removed = stored.removeAll(retracted);
        return repair;
    }

    private static void protectGenuineBluTwoRialMovement(String sender, String body, long arrival, long now,
            Map<String, List<Transaction>> candidates, Set<Transaction> competing) {
        if (arrival <= 0 || arrival > now || extract("Blu", body) != BLU_CAMPAIGN_FALSE_BALANCE
                || BankRules.extractAccount("Blu", body) != null) return;
        long date = MessageDate.eventTime(body, arrival, BankRules.calendar("Blu"));
        String key = campaignHistoryEvent(contentHash(sender, body), date);
        for (Transaction old : candidates.getOrDefault(key, java.util.Collections.emptyList()))
            if (old.balance == BLU_CAMPAIGN_FALSE_BALANCE) competing.add(old);
    }

    private static long verifiedBluRepairSeed(SourceEvidence genuine, long date, SourceEvidence preceding,
            long before, boolean requireRecordedSeed, java.util.NavigableMap<Long, Set<Long>> storedBalances,
            Map<String, Set<Long>> recordedCampaignSeeds) {
        String campaign = preceding.body();
        if (!isRejectedBluCampaign("Blu", campaign)) return -1;
        long balance = extract("Blu", genuine.body());
        if (!consistentBluPredecessor(balance, date, before, storedBalances)) return -1;
        Set<Long> campaignSeeds = recordedCampaignSeeds.get(
            bluRepairEventKey(preceding.sender, campaign, preceding.arrival));
        if ((requireRecordedSeed && campaignSeeds == null) || (campaignSeeds != null
                && !campaignSeeds.equals(java.util.Collections.singleton(balance)))) return -1;
        return balance;
    }

    private static boolean consistentBluPredecessor(long balance, long date, long before,
            java.util.NavigableMap<Long, Set<Long>> storedBalances) {
        Set<Long> storedAtDate = storedBalances.get(date);
        Long intervening = storedBalances.higherKey(date);
        return balance >= 0 && (storedAtDate == null || storedAtDate.equals(java.util.Collections.singleton(balance)))
            && (intervening == null || intervening >= before);
    }

    private static void addBluHistoryReplay(List<SourceEvidence> inbox, List<Object[]> rows,
            SourceEvidence source, long date) {
        inbox.add(source);
        rows.add(new Object[]{"Blu", source.sender, source.bodyRef, date, source});
    }

    private static boolean applyBluRedeliveryOverride(BluHistoryRepair repair, SourceEvidence source,
            long originalDate, Transaction corrected, Map<String, List<Object[]>> inboxRowsByContent,
            java.util.NavigableMap<Long, Set<Long>> aliasBalances) {
        String body = source.body();
        boolean clockless = originalDate < Long.MAX_VALUE && MessageDate.eventTime(
            body, originalDate + 1, BankRules.calendar("Blu")) != originalDate;
        long balance = extract("Blu", body);
        boolean present = false;
        for (Object[] row : inboxRowsByContent.getOrDefault(contentHash(source.sender, body),
                java.util.Collections.emptyList())) {
            SourceEvidence delivery = (SourceEvidence) row[4];
            long date = (Long) row[3];
            boolean sameEvent = date == originalDate
                || (clockless && date > originalDate && dateDistance(date, originalDate) <= DUPLICATE_DELIVERY_MS);
            if (!sameEvent || !source.sender.equals(delivery.sender)) continue;
            String deliveredBody = delivery.body();
            if (BankRules.extractAccount("Blu", deliveredBody) != null
                    || extract("Blu", deliveredBody) != balance
                    || extractTransaction(deliveredBody) != null) continue;
            String event = bluRepairEventKey(delivery.sender, deliveredBody, date);
            if (date > originalDate && aliasBalances.subMap(originalDate, false, date, false)
                    .values().stream().anyMatch(amounts ->
                        !amounts.equals(java.util.Collections.singleton(balance)))) {
                repair.distinctDeliveries.add(event);
                if (corrected != null)
                    repair.protectedEvents.add(campaignHistoryEvent(corrected.content, corrected.date));
                continue;
            }
            repair.reparsed.put(event, corrected);
            present = true;
        }
        return present;
    }

    private static void addBluHistoryStatement(String sender, String body, long arrival, long now,
            Set<String> physicalSources, Map<Long, SourceEvidence> statements,
            java.util.function.Supplier<SourceEvidence> evidence) {
        if (arrival <= 0 || arrival > now || BankRules.extractAccount("Blu", body) != null
                || (!isRejectedBluCampaign("Blu", body) && extract("Blu", body) < 0)
                || !physicalSources.add(bluRepairEventKey(sender, body, arrival))) return;
        long date = MessageDate.eventTime(body, arrival, BankRules.calendar("Blu"));
        // Archive text only needs a staged handle when the statement is retained for replay.
        if (!statements.containsKey(date)) {
            statements.put(date, evidence.get());
        } else {
            SourceEvidence previous = statements.get(date);
            if (previous != null) {
                if (!previous.sender.equals(sender) || !java.util.Objects.equals(previous.body(), body))
                    statements.put(date, null);
                else if (arrival < previous.arrival)
                    statements.put(date, evidence.get()); // Same dated event, delivered again.
            }
        }
    }

    /** Only exact, unique source proof may assign a retained bank-wide balance to an account.
     *  Missing or competing evidence deliberately leaves the existing legacy-slot fallback alone. */
    private static int migrateRetainedAccountBalance(Context context, Map<String, Bank> current,
            List<SourceEvidence> sources, long now, String bank, boolean allowInboxFallback)
            throws Exception {
        Bank saved = current.get(bank);
        if (saved == null || !bank.equals(saved.name) || saved.account != null) return 0;
        SourceStore.Source[] candidate = {null};
        int[] matches = {0};
        try {
            SourceStore.forEachSourceWithObservations(context, 256, (source, transactions, balances) -> {
                for (SourceStore.BalanceObservation old : balances) {
                    if (bank.equals(old.bank) && old.account == null
                            && old.date == saved.date && old.balance == saved.amount) {
                        // Count physical sources, not parser revisions of the same source. Even a
                        // competing source that cannot be parsed today makes the assignment unsafe.
                        matches[0]++;
                        candidate[0] = source;
                        break;
                    }
                }
            });
        } catch (Exception e) {
            Log.w(TAG, "retained account source lookup failed", e);
            return -1;
        }
        SourceEvidence inbox = matches[0] == 0 && allowInboxFallback
            ? uniqueInboxBalance(sources, saved, now) : null;
        if (inbox != null) {
            Set<String> losers = exclusionLosers(context);
            synchronized (EXCLUSIONS_LOCK) {
                if (!readExcluded(context, losers).contains(bank)) inbox = null;
            }
        }
        if (inbox == null && matches[0] != 1) return 0;
        SourceStore.Source source = candidate[0];
        String sender = inbox != null ? inbox.sender : source.sender;
        String body = inbox != null ? inbox.body() : source.rawBody;
        long arrival = inbox != null ? inbox.arrival : source.arrivalTime;
        if (!bank.equals(BankRules.senderBank(sender))
                || arrival <= 0 || arrival > now) return 0;
        String account = BankRules.extractAccount(bank, body);
        long balance = extract(bank, body);
        if (account == null || account.isEmpty() || balance < 0 || balance != saved.amount) return 0;
        // In particular, a year-less date must use the original physical arrival, not today's year.
        long date = MessageDate.eventTime(body, arrival, BankRules.calendar(bank));
        String destination = BankIdentity.bank(bank, account);
        String key = storageKey(destination, account);
        Bank target = current.get(key);
        boolean replaceTarget = target == null || date > target.date;
        if ("Zamin".equals(bank)) {
            // Do not publish a named snapshot if its exclusion could not be made durable.
            preserveZaminExclusion(context, key);
            // A deleted SMS cannot be replayed from the inbox after its plain slot is gone.
            // Make the new observation durable before replacing that slot.
            try {
                if (target != null && date == target.date && balance != target.amount) {
                    Long competingArrival = uniqueBalanceArrival(context, target);
                    if (competingArrival == null || competingArrival == arrival) return 0;
                    replaceTarget = arrival > competingArrival;
                }
                if (inbox == null) {
                    SourceStore.observeBalance(context, source, BankRules.VERSION, bank, account, date, balance);
                } else {
                    SourceStore.runInTransaction(context, editor -> {
                        SourceStore.Source captured = editor.capture(sender, body, arrival, BankRules.VERSION);
                        return editor.observeBalance(captured, BankRules.VERSION, bank, account, date, balance);
                    });
                }
            } catch (Exception e) {
                Log.w(TAG, "retained account observation failed", e);
                return -1;
            }
        } else {
            if (target != null && date == target.date && balance != target.amount) {
                Long competingArrival = uniqueBalanceArrival(context, target);
                if (competingArrival == null || competingArrival == arrival) return 0;
                replaceTarget = arrival > competingArrival;
            }
            if (replaceTarget) {
                Set<String> losers = exclusionLosers(context);
                synchronized (EXCLUSIONS_LOCK) {
                    Set<String> excluded = readExcluded(context, losers);
                    if (excluded.contains(bank) && excluded.add(key)
                            && !editExcluded(context, excluded).commit())
                        throw new IllegalStateException("balance exclusion could not be saved");
                }
            }
            SourceEvidence evidence = new SourceEvidence(sender, body, arrival);
            evidence.balanceBank = destination;
            evidence.balanceAccount = account;
            evidence.balanceDate = date;
            evidence.balance = balance;
            sources.add(evidence);
        }
        if (replaceTarget) current.put(key, new Bank(destination, balance, date, sender, account));
        current.remove(bank);

        return 1;
    }

    /** A legacy balance may have been saved even when saving its source failed. On a rules upgrade,
     * only a unique inbox row matching the saved sender, amount and event time can replace that
     * excluded balance. An accountless or competing row leaves the legacy exclusion unassigned. */
    private static SourceEvidence uniqueInboxBalance(List<SourceEvidence> sources, Bank saved, long now) {
        if (saved.sender == null) return null;
        SourceEvidence match = null;
        for (SourceEvidence source : sources) {
            if (!saved.name.equals(source.balanceBank) || !saved.sender.equals(source.sender)
                    || source.balance == null || source.balance != saved.amount
                    || source.balanceDate != saved.date || source.arrival <= 0
                    || source.arrival > now) continue;
            if (match != null) return null;
            match = source;
        }
        return match != null && match.balanceAccount != null ? match : null;
    }

    private static Long uniqueBalanceArrival(Context context, Bank target) throws Exception {
        long[] arrival = {0};
        int[] matches = {0};
        SourceStore.forEachSourceWithObservations(context, 256, (source, transactions, balances) -> {
            if (!target.name.equals(BankRules.resolve(source.sender)) || source.arrivalTime <= 0
                    || !java.util.Objects.equals(target.sender, source.sender)) return;
            for (SourceStore.BalanceObservation observation : balances) {
                if (target.name.equals(BankIdentity.bank(observation.bank, observation.account))
                        && target.account.equals(DottedAccountMigration.account(observation.bank, observation.account))
                        && target.date == observation.date && target.amount == observation.balance) {
                    matches[0]++;
                    arrival[0] = source.arrivalTime;
                    break;
                }
            }
        });
        return matches[0] == 1 ? arrival[0] : null;
    }

    private static boolean balanceArrivedLater(Context context, Bank existing, String key,
            Reconcile.Entry chosen, List<SourceEvidence> sources) {
        try {
            Long savedArrival = uniqueBalanceArrival(context, existing);
            if (savedArrival == null) return false;
            for (SourceEvidence source : sources) {
                if (source.balance != null && source.balance == chosen.balance
                        && key.equals(storageKey(source.balanceBank, source.balanceAccount))
                        && source.balanceDate == chosen.date && source.arrival > savedArrival) return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "could not order equal-time balances", e);
        }
        return false;
    }

    private static Map<SourceEvidence, String> balanceSourceReplacements(Context context,
            Map<String, Bank> current, List<SourceEvidence> inbox) {
        if (current.isEmpty() || inbox.isEmpty()) return java.util.Collections.emptyMap();
        Map<String, Long> firstSource = new HashMap<>();
        Set<String> competingSources = new HashSet<>();
        Map<Long, Map<String, String>> claimsByArrival = new HashMap<>();
        try {
            SourceStore.forEachSourceWithObservations(context, 256, (source, transactions, balances) -> {
                String claimedKey = null;
                for (SourceStore.BalanceObservation old : balances) {
                    // The immutable observation keeps its old spelling; compare its account
                    // identity to the migrated projection without rewriting source evidence.
                    String key = DottedAccountMigration.storageKey(storageKey(old.bank, old.account));
                    Bank saved = current.get(key);
                    if (saved != null && saved.date == old.date && saved.amount == old.balance) {
                        Long first = firstSource.putIfAbsent(key, source.id);
                        if (first != null && first != source.id) competingSources.add(key);
                        claimedKey = key;
                    }
                }
                if (claimedKey != null) {
                    String physical = physicalMessageKey(source.sender, source.rawBody, source.arrivalTime);
                    claimsByArrival.computeIfAbsent(source.arrivalTime, ignored -> new HashMap<>())
                        .put(physical, claimedKey);
                }
            });
        } catch (Exception e) {
            // No evidence means no permission to roll a saved balance back.
            Log.w(TAG, "balance source reparse lookup failed", e);
            return java.util.Collections.emptyMap();
        }
        // Only arrivals with a claim can affect a saved snapshot. Keep the last inbox match for a
        // physical key even when it doesn't parse, just as the previous full inbox index did.
        Map<String, SourceEvidence> replacementSources = new HashMap<>();
        for (SourceEvidence source : inbox) {
            Map<String, String> claims = claimsByArrival.get(source.arrival);
            if (claims == null) continue;
            String physical = physicalMessageKey(source.sender, source.body(), source.arrival);
            String key = claims.get(physical);
            if (key != null && !competingSources.contains(key)) replacementSources.put(physical, source);
        }
        Map<SourceEvidence, String> replacements = new HashMap<>();
        replacementSources.forEach((physical, source) -> {
            if (source.balance != null) replacements.put(source, claimsByArrival.get(source.arrival)
                .get(physical));
        });
        return replacements;
    }

    private static Map<String, List<Transaction>> priorTransactionParses(Context context,
            List<SourceEvidence> inbox, List<Transaction> stored,
            Map<String, Map<Long, NavigableSet<Long>>> missingBalanceDates, long now) {
        Set<String> present = new HashSet<>();
        for (SourceEvidence source : inbox)
            present.add(physicalMessageKey(source.sender, source.body(), source.arrival));
        Map<String, List<Transaction>> retainedByKey = new HashMap<>();
        for (Transaction old : stored)
            retainedByKey.computeIfAbsent(reparseLookupKey(old), ignored -> new ArrayList<>(1)).add(old);
        Map<String, List<Transaction>> prior = new HashMap<>();
        try {
            SourceStore.forEachSourceWithObservations(context, 256, (source, transactions, balances) -> {
                String key = physicalMessageKey(source.sender, source.rawBody, source.arrivalTime);
                if (!present.contains(key)) {
                    String bank = BankRules.resolve(source.sender);
                    if (bank == null) return;
                    bank = BankIdentity.messageBank(bank, source.sender, source.rawBody);
                    long balance = extract(bank, source.rawBody);
                    if (balance < 0) return;
                    String slot = storageKey(bank, BankRules.extractAccount(bank, source.rawBody));
                    long date = MessageDate.eventTime(source.rawBody, Math.min(source.arrivalTime, now),
                        BankRules.calendar(bank));
                    missingBalanceDates.computeIfAbsent(slot, ignored -> new HashMap<>())
                        .computeIfAbsent(balance, ignored -> new TreeSet<>()).add(date);
                    return;
                }
                for (SourceStore.TransactionObservation observation : transactions) {
                    Transaction observed = DottedAccountMigration.transaction(observation.transaction);
                    List<Transaction> candidates = retainedByKey.get(reparseLookupKey(observed));
                    if (candidates == null) continue;
                    // Keep references to the retained parses that this source actually proves.
                    // An obsolete observation can still be validated without retaining its data.
                    for (Transaction old : candidates) {
                        if (sameParse(old, observed))
                            prior.computeIfAbsent(key, ignored -> new ArrayList<>(1)).add(old);
                    }
                }
            });
        } catch (Exception e) {
            prior.clear();
            missingBalanceDates.clear();
            Log.w(TAG, "transaction source reparse lookup failed", e);
        }
        return prior;
    }

    private static String reparseLookupKey(Transaction transaction) {
        return transaction.sig != null && transaction.sig.startsWith("e2:")
            ? transaction.sig : legacyEntryKey(transaction);
    }

    private static boolean sameParse(Transaction old, Transaction observed) {
        return old.bank.equals(observed.bank) && old.date == observed.date && old.amount == observed.amount
            && java.util.Objects.equals(old.account, observed.account)
            && java.util.Objects.equals(old.balance, observed.balance)
            && java.util.Objects.equals(old.sig, observed.sig)
            && java.util.Objects.equals(old.content, observed.content);
    }

    private static void recordUniqueMatch(Map<Transaction, Transaction> matches,
            Transaction transaction, Transaction match) {
        // A missing key means no match yet. A null value means ambiguity is permanent.
        if (!matches.containsKey(transaction)) matches.put(transaction, match);
        else if (matches.get(transaction) != match) matches.put(transaction, null);
    }

    private static void recordReparseMatch(Transaction old, Transaction candidate,
            Map<Transaction, Transaction> candidates, Map<Transaction, Transaction> sources) {
        recordUniqueMatch(candidates, old, candidate);
        // Every match counts in reverse, even if old has other candidates. Only identical retained
        // parses count as duplicate copies; distinct occurrences can share a legacy annotation key.
        Transaction previous = sources.get(candidate);
        if (previous == null) {
            if (!sources.containsKey(candidate)) sources.put(candidate, old);
        } else if (previous != old && !sameParse(previous, old)) {
            sources.put(candidate, null);
        }
    }

    /** Body/time-family similarity is weaker than source proof or an exact qualified identity.
     *  After those anchors are claimed, require a unique remaining match in both directions.
     *  In particular, a midpoint redelivery cannot bridge two distinct retained occurrences. */
    private static Map<Transaction, Transaction> unambiguousReparseReplacements(
            List<Transaction> stored, List<Transaction> fresh, Set<Transaction> claimed,
            Set<Transaction> pairedFresh) {
        Map<String, List<Transaction>> byContent = new HashMap<>();
        Map<String, List<Transaction>> byFamily = new HashMap<>();
        Map<String, List<Transaction>> byLegacySig = new HashMap<>();
        for (Transaction transaction : fresh) {
            if (pairedFresh.contains(transaction)) continue;
            if (transaction.content != null)
                byContent.computeIfAbsent(transaction.bank + "|" + transaction.content,
                    ignored -> new ArrayList<>()).add(transaction);
            indexMovement(byFamily, transaction);
            if (transaction.sig != null && transaction.sig.startsWith("e2:")) {
                String legacy = transaction.sig.substring(3, transaction.sig.indexOf(':', 3));
                byLegacySig.computeIfAbsent(legacy, ignored -> new ArrayList<>()).add(transaction);
            }
        }
        Map<Transaction, Transaction> candidates = new LinkedHashMap<>();
        Map<Transaction, Transaction> sources = new HashMap<>();
        for (Transaction old : stored) {
            if (claimed.contains(old)) continue;
            List<Transaction> contentMatches = old.content == null ? null
                : byContent.get(old.bank + "|" + old.content);
            if (contentMatches == null && "Wepod".equals(old.bank) && old.content != null)
                contentMatches = byContent.get("Pasargad|" + old.content);
            if (contentMatches != null) for (Transaction candidate : contentMatches)
                if (dateDistance(old.date, candidate.date) <= DUPLICATE_DELIVERY_MS)
                    recordReparseMatch(old, candidate, candidates, sources);
            if (old.sig != null && old.sig.startsWith("e2:")) {
                List<Transaction> familyMatches = byFamily.get(movementFamily(old));
                if (familyMatches != null) for (Transaction candidate : familyMatches)
                    if (sameMovement(old, candidate)) recordReparseMatch(old, candidate, candidates, sources);
            } else if (old.sig != null) {
                List<Transaction> legacyMatches = byLegacySig.get(old.sig);
                if (legacyMatches != null) for (Transaction candidate : legacyMatches)
                    if (old.bank.equals(candidate.bank)
                            && java.util.Objects.equals(old.account, candidate.account)
                            && dateDistance(old.date, candidate.date) <= DUPLICATE_DELIVERY_MS)
                        recordReparseMatch(old, candidate, candidates, sources);
            }
        }
        candidates.values().removeIf(match -> match == null || sources.get(match) == null);
        return candidates;
    }

    /** Probe before an evidence-only full retry: a broken store must not force an unbounded inbox
     *  replay. Once readable, retry at most every five minutes; explicit re-read still retries now. */
    private static boolean retrySourceEvidence(Context context, String pendingKey,
            String failureKey, String retryKey) {
        ScanFailure.at(Operation.SOURCE_CHECK_RETRY);
        SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
        try {
            if (pendingSources(context, pendingKey, failureKey).isEmpty()) return false;
        } catch (Exception e) {
            throw new IllegalStateException("pending source evidence could not be read", e);
        }
        long now = System.currentTimeMillis();
        if (prefs.getLong(retryKey, 0) > now) return false;
        try {
            ScanFailure.at(Operation.SOURCE_PROBE_STORE);
            SourceStore.runInTransaction(context, editor -> null);
        } catch (Exception e) {
            return false;
        }
        ScanFailure.at(Operation.SOURCE_SAVE_RETRY);
        if (!prefs.edit().putLong(retryKey, now + SOURCE_RECOVERY_INTERVAL_MS).commit())
            throw new IllegalStateException("source recovery checkpoint could not be saved");
        return true;
    }

    /** Pending identities are encrypted, just like the sources themselves. Keeping identities
     *  rather than only a flag also prevents a successful replay from hiding a failed SMS that
     *  was deleted meanwhile. Such evidence remains degraded until it can actually be captured. */
    private static Set<String> pendingSources(Context context, String pendingKey, String failureKey)
            throws Exception {
        String encoded = DataGeneration.dataPrefs(context).getString(pendingKey, null);
        Set<String> pending = new LinkedHashSet<>();
        if (encoded != null) {
            JSONArray array = new JSONArray(decrypt(encoded));
            for (int i = 0; i < array.length(); i++) pending.add(array.getString(i));
        } else if (context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
                .getInt(failureKey, 0) > 0) {
            // Older checkpoints recorded only a streak, not which physical sources were missed.
            // An empty or partial inbox cannot prove that unknown evidence was recovered.
            pending.add("unknown-prior-source-failure");
        }
        return pending;
    }

    private static String sourceRecoveryIdentity(SourceEvidence source) {
        return sourceRecoveryIdentity(source.sender, source.body(), source.arrival);
    }

    private static Set<String> readDeferredBluHistory(Context context) {
        Set<String> pending = new HashSet<>();
        String encoded = DataGeneration.dataPrefs(context).getString(KEY_BLU_DEFERRED_HISTORY, null);
        if (encoded == null) return pending;
        try {
            JSONArray array = new JSONArray(decrypt(encoded));
            for (int i = 0; i < array.length(); i++) pending.add(array.getString(i));
            return pending;
        } catch (Exception e) {
            throw new IllegalStateException("deferred Blu history could not be read", e);
        }
    }

    private static boolean saveDeferredBluHistory(Context context, Set<String> pending) {
        ScanFailure.at(Operation.HISTORY_SAVE_DEFERRED);
        SharedPreferences.Editor editor = DataGeneration.dataPrefs(context).edit();
        if (pending.isEmpty()) return editor.remove(KEY_BLU_DEFERRED_HISTORY).commit();
        try {
            return editor.putString(KEY_BLU_DEFERRED_HISTORY,
                encrypt(new JSONArray(pending).toString())).commit();
        } catch (Exception e) {
            ScanFailure.caught(e);
            return false;
        }
    }

    /** A recoverable failure can precede many successful writes. Keep its sanitized details
     *  in the parent scope while core work continues, so a fatal write error can take priority. */
    private static final class DeferredFailure {
        private boolean saved;

        void capture(Exception e) {
            if (saved) return;
            ScanFailure.caught(e);
            ScanFailure.begin();
            saved = true;
        }

        void restore() {
            if (saved) ScanFailure.clear();
            saved = false;
        }
    }

    /** Best-effort source writes, but durable incomplete status even when core cursors advance. */
    private static boolean captureSources(Context context, List<SourceEvidence> sources,
            int parserRevision, String pendingKey, String failureKey, DeferredFailure deferred) {
        final Set<String> pending;
        try {
            ScanFailure.at(Operation.SOURCE_READ_PENDING);
            pending = pendingSources(context, pendingKey, failureKey);
        } catch (Exception e) {
            throw new IllegalStateException("pending source evidence could not be read", e);
        }
        if (sources != null && !sources.isEmpty()) {
            java.util.BitSet skipped = null;
            try {
                ScanFailure.at(Operation.SOURCE_BEGIN_BATCH);
                skipped = SourceStore.runInTransaction(context, editor -> {
                    java.util.BitSet uncaptured = new java.util.BitSet();
                    int index = 0;
                    for (SourceEvidence evidence : sources) {
                        int row = index++;
                        ScanFailure.at(Operation.SOURCE_CAPTURE_MESSAGE);
                        SourceStore.Source source = editor.capture(evidence.sender, evidence.body(),
                            evidence.arrival, BankRules.VERSION);
                        if (source == null) {
                            uncaptured.set(row);
                            continue;
                        }
                        if (evidence.balance != null) {
                            ScanFailure.at(Operation.SOURCE_OBSERVE_BALANCE);
                            editor.observeBalance(source, parserRevision, evidence.balanceBank,
                                evidence.balanceAccount, evidence.balanceDate, evidence.balance);
                        }
                        if (evidence.transaction != null) {
                            ScanFailure.at(Operation.SOURCE_OBSERVE_TRANSACTION);
                            editor.observeTransaction(source, parserRevision, evidence.transaction);
                        }
                    }
                    ScanFailure.at(Operation.SOURCE_COMMIT_BATCH);
                    return uncaptured;
                });
            } catch (ScanMessageBodies.Failure e) {
                throw e;
            } catch (Exception e) {
                deferred.capture(e);
                Log.w(TAG, "source batch capture failed; continuing core scan", e);
            }
            ScanFailure.at(Operation.SOURCE_RECONCILE_PENDING);
            if (skipped == null) {
                // The store failed the batch; include every row, even those visited before failure.
                for (SourceEvidence evidence : sources) pending.add(sourceRecoveryIdentity(evidence));
            } else {
                for (int row = skipped.nextSetBit(0); row >= 0; row = skipped.nextSetBit(row + 1))
                    pending.add(sourceRecoveryIdentity(sources.get(row)));
                // No recovery digests are needed for a healthy batch with no pending evidence.
                if (!pending.isEmpty()) {
                    int row = 0;
                    for (SourceEvidence evidence : sources) {
                        if (!skipped.get(row++)) pending.remove(sourceRecoveryIdentity(evidence));
                        if (pending.isEmpty()) break;
                    }
                }
            }
        }
        try {
            ScanFailure.at(Operation.SOURCE_SAVE_PENDING);
            SharedPreferences data = DataGeneration.dataPrefs(context);
            if (!pending.isEmpty() || data.contains(pendingKey)) {
                JSONArray array = new JSONArray();
                for (String identity : pending) array.put(identity);
                // Recommit even an unchanged backlog: a failed preference commit can leave only
                // the in-memory value updated. Never advance a cursor on that unpersisted value.
                // Keep a completed [] checkpoint too: death before the failure streak clears must
                // not turn successfully captured evidence into an unknown legacy failure.
                if (!data.edit().putString(pendingKey, encrypt(array.toString())).commit())
                    throw new IllegalStateException("pending source evidence could not be saved");
            }
        } catch (Exception e) {
            // Do not advance a core cursor if we cannot durably remember what it would skip.
            throw new IllegalStateException("source recovery state could not be saved", e);
        }
        return pending.isEmpty();
    }

    /** Scans the inbox for money-movement messages and appends them to the saved transaction history,
     *  deduped so an exact duplicate message is never counted twice. Returns how many NEW transactions
     *  were recorded.
     *
     *  <p>This has its own watermark and rules version, entirely separate from {@link #scanSms}, so a
     *  balance refresh never waits on (or is bounded by) the history scan. The first scan after a fresh
     *  install (or after {@link #reset}) reads the WHOLE inbox instead of stopping at the newest message
     *  per bank, so older movements that the balance scan skips are still captured into history.
     *
     *  <p>Persistence is committed before the watermark advances, so a process death mid-scan only causes
     *  a harmless re-read of already-deduped messages. A scan that is already running is reported as a
     *  no-op so concurrent triggers (app open + history open) collapse into a single pass.
     *
     *  <p>A rules-version change triggers a full re-scan that rebuilds the stored history from the
     *  messages currently in the inbox (correcting entries the old rules parsed wrongly) while keeping
     *  every stored entry whose message was deleted. If that scan fails part-way, neither the rules
     *  version nor the watermark is advanced, so the rebuild runs again on the next scan. */
    static synchronized int scanHistory(Context context) {
        return scanHistory(context, null);
    }

    /** Same as {@link #scanHistory(Context)} with advisory progress. */
    static synchronized int scanHistory(Context context, WorkProgress progress) {
        return scanHistoryOutcome(context, progress).changed;
    }

    static synchronized ScanOutcome scanHistoryOutcome(Context context, WorkProgress progress) {
        DeferredFailure deferred = new DeferredFailure();
        ScanFailure.begin();
        Attempt attempt = new Attempt(context, Pass.HISTORY);
        ScanFailure.at(Operation.HISTORY_OPEN_SCRATCH);
        try (ScanMessageBodies bodies = new ScanMessageBodies(context)) {
            return attempt.finish(scanHistoryChecked(context, progress, bodies, attempt, deferred));
        } catch (ScanMessageBodies.Failure e) {
            ScanFailure.caught(e);
            Log.w(TAG, "history scan temporary storage failed", e);
            return attempt.finish(new ScanOutcome(ScanOutcome.Status.SCRATCH_ERROR, 0));
        } catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, "history scan could not complete", e);
            return attempt.finish(new ScanOutcome(attempt.failureStatus(), 0));
        } finally {
            deferred.restore();
            ScanFailure.clear();
        }
    }

    private static ScanOutcome scanHistoryChecked(Context context, WorkProgress progress,
            ScanMessageBodies bodies, Attempt attempt, DeferredFailure deferred) {
        ScanFailure.at(Operation.HISTORY_CHECK_PERMISSION);
        if (context.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED)
            return new ScanOutcome(ScanOutcome.Status.NO_ACCESS, 0);
        if (HISTORY_SCANNING) return new ScanOutcome(ScanOutcome.Status.BUSY, 0);
        ScanFailure.at(Operation.HISTORY_CHECK_RESET);
        boolean resetWasPending = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_RESET_IN_PROGRESS, false);
        if (resetWasPending && !recoverReset(context))
            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
        boolean accountsMigrated;
        ScanFailure.at(Operation.HISTORY_MIGRATE_ACCOUNTS);
        try { accountsMigrated = DottedAccountMigration.ensure(context); }
        catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, "account migration failed", e);
            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
        }
        ScanFailure.at(Operation.HISTORY_READING_PROGRESS);
        if (progress != null) progress.stage(R.string.scan_stage_reading);
        HISTORY_SCANNING = true;
        boolean completed = false;
        // Whether anything the history screen shows may have changed. A scan that finds nothing new
        // rewrites the same transactions and commits only watermarks, so notifying then would just
        // rebuild an identical screen (every open currently pays for that second render). A failed
        // scan still notifies, exactly as before, so its render path is unchanged.
        int added = 0;
        boolean failed = false;
        boolean textChanged = accountsMigrated;
        boolean historyRepaired = false;
        boolean holdWatermark = false;
        boolean campaignEvidenceReadable = true;
        boolean merchantEvidenceReadable = true;
        boolean sourcesSaved = true;
        try {
            List<Transaction> stored = null;
            ScanFailure.at(Operation.HISTORY_READ_DEFERRED);
            Set<String> deferredBlu = readDeferredBluHistory(context);
            Set<String> completedBlu = new HashSet<>();
            ScanFailure.at(Operation.HISTORY_READ_CHECKPOINT);
            SharedPreferences prefs = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE);
            long hwm = prefs.getLong(KEY_HISTORY_THROUGH, 0);
            long cursorDate = prefs.getLong(KEY_HISTORY_RAW_THROUGH, hwm);
            long cursorId = prefs.getLong(KEY_HISTORY_ID, 0);
            // As in scanSms, a history watermark ahead of the current clock means the device clock
            // moved backward since the last scan; fall back to a full rescan so messages dated after
            // the rollback are not skipped forever by the incremental "newer than watermark" read.
            long now = System.currentTimeMillis();
            int rulesVersion = historyRulesVersion();
            boolean historyUpgradePending = prefs.getInt(KEY_HISTORY_RULES_VERSION, -1) != rulesVersion
                || prefs.getInt(KEY_HISTORY_SCHEMA, -1) != HISTORY_SCHEMA;
            ScanFailure.at(Operation.HISTORY_CHECK_RETRIES);
            RecentBankSms recent = new RecentBankSms(KEY_HISTORY_ID, now);
            boolean full = resetWasPending || hwm == 0 || hwm > now
                || historyUpgradePending
                || campaignRepairDue(context, KEY_BLU_HISTORY_REPAIR_RETRY, now)
                || retrySourceEvidence(context, KEY_SOURCE_PENDING_HISTORY,
                    KEY_SOURCE_FAILURE_HISTORY, KEY_SOURCE_RETRY_HISTORY);
            if (!full) {
                attempt.stage(Stage.READING_INBOX);
                ScanFailure.at(Operation.HISTORY_QUERY_INBOX);
                full = recent.needsRebuild(context, prefs, cursorDate, cursorId);
            }
            attempt.mode(full);
            if (full) {
                hwm = 0;
                cursorDate = 0;
                cursorId = 0;
            }
            // On an incremental scan the stored history doubles as the dedup set: a message already
            // recorded (by fingerprint, or by the legacy bank|date|amount triple) is left alone. On a
            // full scan the inbox is authoritative instead — every present movement is re-parsed under
            // the current rules and the history is rebuilt from those parses (see below) — so dedup
            // against what the old rules stored would only skip the very reprocessing this full scan
            // exists to do.
            Map<String, List<Transaction>> seenMovements = new HashMap<>();
            Map<String, Transaction> seenLegacy = new HashMap<>();
            long newest = 0;
            long newestRaw = 0;
            long newestId = 0;
            // The reasons and channels this scan reads out of the bank messages, folded into their
            // stores once the movements they belong to are written. Declared out here so they survive
            // the cursor block.
            Map<String, String> detectedReasons = new LinkedHashMap<>();
            Map<String, String> detectedChannels = new LinkedHashMap<>();
            Map<String, String> detectedMerchants = new LinkedHashMap<>();
            Set<String> ambiguousMerchants = new HashSet<>();
            Map<String, List<Reconcile.Entry>> windows = null;
            List<Residual> notedResiduals = new ArrayList<>();
            List<Transaction> residualCandidates = new ArrayList<>();
            Map<Transaction, Transaction> metadataReplacements = new LinkedHashMap<>();
            boolean transactionsChanged = full;
            String selection = !full
                ? "(" + Telephony.Sms.DATE + " > ? OR (" + Telephony.Sms.DATE
                    + " = ? AND " + Telephony.Sms._ID + " > ?))" : null;
            String[] args = selection != null ? new String[]{Long.toString(cursorDate),
                Long.toString(cursorDate), Long.toString(cursorId)} : null;
            Map<String, Long> lastBalance = null;
            Map<String, Long> lastBalanceDates = null;
            List<Transaction> fresh = new ArrayList<>();
            boolean appendOnly = false;
            boolean preserveEmptyHistoryCaches = false;
            boolean deferEmptyHistoryUpgrade = false;
            SharedPreferences.Editor emptyHistoryBluSeed = null;
            attempt.stage(Stage.READING_INBOX);
            ScanFailure.at(Operation.HISTORY_QUERY_INBOX);
            try (Cursor cursor = context.getContentResolver().query(
                Telephony.Sms.Inbox.CONTENT_URI,
                new String[]{Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE,
                    Telephony.Sms._ID}, selection, args,
                Telephony.Sms.DATE + " DESC, " + Telephony.Sms._ID + " DESC")) {
                if (cursor == null) {
                    failed = true;
                    return new ScanOutcome(ScanOutcome.Status.PROVIDER_ERROR, 0);
                }
                List<Object[]> rows = new ArrayList<>();
                List<SourceEvidence> sourceRows = new ArrayList<>();
                boolean hasUsableInboxBalance = false;
                while (true) {
                    ScanFailure.at(Operation.INBOX_MOVE_CURSOR);
                    if (!cursor.moveToNext()) break;
                    // Two clocks, deliberately. `arrival` is when the phone received the message and
                    // is the only one that can say whether this row is new to us, so it alone feeds
                    // `newest` and therefore the incremental watermark. The date the movement carries
                    // is when the money moved, and that is what orders rows, reconciles balance chains
                    // and dates the stored transaction — otherwise a message that arrived three weeks
                    // late is filed three weeks late, and the period it belongs to is left looking
                    // short of money the app is already holding.
                    ScanFailure.at(Operation.HISTORY_READ_ROW);
                    long rawArrival = cursor.getLong(2);
                    long rowId = cursor.getLong(3);
                    long arrival = Math.min(rawArrival, now);
                    if (arrival > newest) newest = arrival;
                    if (arrival > newestRaw
                            || (arrival == newestRaw && rowId > newestId)) {
                        newestRaw = arrival;
                        newestId = rowId;
                    }
                    String sender = cursor.getString(0);
                    ScanFailure.at(Operation.HISTORY_RESOLVE_SENDER);
                    String bank = BankRules.resolve(sender);
                    if (bank == null) continue;
                    recent.record(rawArrival, rowId);
                    ScanFailure.at(Operation.HISTORY_READ_BODY);
                    String body = cursor.getString(1);
                    bank = BankIdentity.messageBank(bank, sender, body);
                    ScanFailure.at(Operation.HISTORY_STAGE_BODY);
                    SourceEvidence evidence = new SourceEvidence(sender, bodies.stage(body), rawArrival);
                    sourceRows.add(evidence);
                    // Retain unsupported products for diagnostics, but do not let them split a
                    // supported account's adjacent reconciliation rows or influence its delta seed.
                    ScanFailure.at(Operation.HISTORY_FILTER_MESSAGE);
                    if (!BankRules.acceptsBalance(bank, body)) continue;
                    if (full && !hasUsableInboxBalance && extract(body) >= 0)
                        hasUsableInboxBalance = true;
                    ScanFailure.at(Operation.HISTORY_PARSE_DATE);
                    rows.add(new Object[]{bank, sender, evidence.bodyRef,
                        MessageDate.eventTime(body, arrival, BankRules.calendar(bank)), evidence});
                }
                BluHistoryRepair bluRepair = new BluHistoryRepair();
                attempt.stage(Stage.READING_DATA);
                if (full) {
                    ScanFailure.at(Operation.HISTORY_READ_TRANSACTIONS);
                    stored = readTransactions(context);
                    // Notices are archived, but without a usable inbox balance the full pass
                    // cannot rebuild the caches.
                    // Defer parser upgrades independently of the bounded source retry.
                    if (!hasUsableInboxBalance) {
                        ScanFailure.at(Operation.HISTORY_CHECK_EMPTY_CACHE);
                        SharedPreferences data = DataGeneration.dataPrefs(context);
                        preserveEmptyHistoryCaches = !stored.isEmpty()
                            || prefs.contains(KEY_HISTORY_THROUGH)
                            || prefs.contains(KEY_HISTORY_RAW_THROUGH)
                            || prefs.contains(KEY_HISTORY_ID)
                            || data.contains(KEY_HISTORY_LAST_BALANCE)
                            || data.contains(KEY_RECENT_MOVEMENTS);
                        deferEmptyHistoryUpgrade = historyUpgradePending && preserveEmptyHistoryCaches;
                        if (preserveEmptyHistoryCaches) {
                            attempt.stage(Stage.WRITING_DATA);
                            if (!encryptLegacyScanCache(context, KEY_RECENT_MOVEMENTS)
                                    || !encryptLegacyScanCache(context, KEY_HISTORY_LAST_BALANCE)) {
                                failed = true;
                                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
                            }
                        }
                        // Persist the need for another full scan before a successful archive or
                        // source retry can clear the marker that triggered this one.
                        ScanFailure.at(Operation.HISTORY_DEFER_UPGRADE);
                        if (deferEmptyHistoryUpgrade && (prefs.contains(KEY_HISTORY_RULES_VERSION)
                                || prefs.contains(KEY_HISTORY_SCHEMA))
                                && !prefs.edit().remove(KEY_HISTORY_RULES_VERSION)
                                    .remove(KEY_HISTORY_SCHEMA).commit()) {
                            failed = true;
                            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
                        }
                    }
                    try {
                        attempt.stage(Stage.VERIFYING_SOURCE);
                        ScanFailure.at(Operation.HISTORY_REPAIR_CAMPAIGN);
                        bluRepair = repairBluCampaignHistory(context, stored, sourceRows, rows,
                            deferredBlu, now, bodies, historyUpgradePending);
                        completedBlu.addAll(bluRepair.completedDeferred);
                    } catch (ScanMessageBodies.Failure e) {
                        throw e;
                    } catch (Exception e) {
                        deferred.capture(e);
                        campaignEvidenceReadable = false;
                        Log.w(TAG, "Blu history campaign evidence unavailable");
                    }
                    ScanFailure.at(Operation.HISTORY_CHECK_SCRATCH);
                    bodies.check();
                    historyRepaired = bluRepair.removed || !bluRepair.correctedDates.isEmpty();
                    if (preserveEmptyHistoryCaches && !bluRepair.seeds.isEmpty()) {
                        attempt.stage(Stage.READING_DATA);
                        // An archive repair may update Blu's seed without rebuilding other banks'
                        // seeds or the recent window. An older seed may replace a proven false one.
                        ScanFailure.at(Operation.HISTORY_READ_REPAIR_SEED);
                        SharedPreferences data = DataGeneration.dataPrefs(context);
                        try {
                            String raw = data.getString(KEY_HISTORY_LAST_BALANCE, null);
                            JSONObject seeds = raw == null ? new JSONObject()
                                : new JSONObject(raw.startsWith("{") ? raw : decrypt(raw));
                            JSONObject savedBlu = seeds.optJSONObject("Blu");
                            long savedDate = savedBlu == null ? Long.MIN_VALUE
                                : savedBlu.optLong("d", Long.MIN_VALUE);
                            Map.Entry<Long, Long> seed = bluRepair.seeds.lastEntry();
                            boolean retractedSeed = savedBlu != null
                                && savedBlu.optLong("b", -1) == BLU_CAMPAIGN_FALSE_BALANCE
                                && bluRepair.removedDates.contains(savedDate);
                            if (seed.getKey() > savedDate || (retractedSeed
                                    && (seed.getKey() != savedDate
                                        || seed.getValue() != BLU_CAMPAIGN_FALSE_BALANCE))) {
                                seeds.put("Blu", new JSONObject().put("b", seed.getValue())
                                    .put("d", seed.getKey()));
                                ScanFailure.at(Operation.HISTORY_ENCRYPT_REPAIR_SEED);
                                emptyHistoryBluSeed = data.edit().putString(KEY_HISTORY_LAST_BALANCE,
                                    encrypt(seeds.toString()));
                            }
                        } catch (Exception e) {
                            ScanFailure.caught(e);
                            failed = true;
                            Log.w(TAG, "Blu history seed repair could not be prepared");
                            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
                        }
                    }
                }
                if (rows.isEmpty()) {
                    attempt.stage(Stage.VERIFYING_SOURCE);
                    sourcesSaved = captureSources(context, sourceRows, rulesVersion,
                        KEY_SOURCE_PENDING_HISTORY, KEY_SOURCE_FAILURE_HISTORY, deferred);
                    ScanFailure.at(Operation.HISTORY_CLOSE_SCRATCH);
                    bodies.close();
                    ScanFailure.at(Operation.HISTORY_SOURCE_RETRY);
                    holdWatermark = holdForSourceRetry(prefs, KEY_SOURCE_FAILURE_HISTORY,
                        sourcesSaved);
                }
                if (rows.isEmpty()) {
                    attempt.stage(Stage.READING_DATA);
                    // Most no-new-message refreshes have no queued metadata at all. Checking the
                    // encrypted preference presence first keeps them from reading the whole
                    // transaction store twice just to discover there is nothing to drain.
                    ScanFailure.at(Operation.HISTORY_CHECK_MIGRATIONS);
                    if (hasPendingMetadataMigrations(context,
                            KEY_PENDING_TRANSACTION_METADATA_MIGRATIONS)
                            || hasPendingMetadataMigrations(context,
                                KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS)) {
                        ScanFailure.at(Operation.HISTORY_READ_TRANSACTIONS);
                        if (stored == null) stored = readTransactions(context);
                        ScanFailure.at(Operation.HISTORY_MIGRATE_METADATA);
                        textChanged |= completePendingTransactionMetadataMigrations(context, stored);
                        ScanFailure.at(Operation.HISTORY_MIGRATE_NOTES);
                        textChanged |= completePendingResidualNoteMigrations(context, stored);
                    }
                    ScanFailure.at(Operation.HISTORY_RETRY_MERCHANTS);
                    textChanged |= refreshPendingMerchants(context, prefs, deferred);
                    attempt.stage(Stage.WRITING_DATA);
                    if (full) {
                        Map<String, Long> balances = new HashMap<>();
                        Map<String, Long> dates = new HashMap<>();
                        ScanFailure.at(Operation.HISTORY_RESTORE_SEED);
                        bluRepair.restoreSeed(balances, dates);
                        ScanFailure.at(Operation.HISTORY_SAVE_REPAIR_SEED);
                        if ((emptyHistoryBluSeed != null && !emptyHistoryBluSeed.commit())
                                || (bluRepair.removed && !writeTransactions(context, stored))
                                || (!preserveEmptyHistoryCaches
                                    && (!saveRecentMovements(context, new HashMap<>())
                                        || !saveLastBalances(context, balances, dates)))
                                || (deferredBlu.removeAll(completedBlu)
                                    && !saveDeferredBluHistory(context, deferredBlu))
                                || !recordCampaignRepairRetry(context, KEY_BLU_HISTORY_REPAIR_RETRY,
                                    now, !campaignEvidenceReadable)) {
                            failed = true;
                            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
                        }
                    }
                    completed = true;
                    ScanFailure.at(Operation.HISTORY_SAVE_EMPTY_CHECKPOINT);
                    SharedPreferences.Editor emptyEditor = prefs.edit();
                    boolean advanceCheckpoint = !holdWatermark && !deferEmptyHistoryUpgrade;
                    if (advanceCheckpoint) recent.save(emptyEditor);
                    if (advanceCheckpoint && full) {
                        emptyEditor.putInt(KEY_HISTORY_RULES_VERSION, rulesVersion);
                        emptyEditor.putInt(KEY_HISTORY_SCHEMA, HISTORY_SCHEMA);
                    }
                    if (advanceCheckpoint && newest > 0)
                        emptyEditor.putLong(KEY_HISTORY_THROUGH, newest);
                    if (advanceCheckpoint && (newestRaw > cursorDate
                            || (newestRaw == cursorDate && newestId > cursorId))) {
                        emptyEditor.putLong(KEY_HISTORY_RAW_THROUGH, newestRaw)
                            .putLong(KEY_HISTORY_ID, newestId);
                    }
                    if (!emptyEditor.commit())
                        return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
                    return historyCompletion(context, sourcesSaved && campaignEvidenceReadable, 0, deferred);
                }
                attempt.stage(Stage.READING_DATA);
                ScanFailure.at(Operation.HISTORY_READ_TRANSACTIONS);
                if (stored == null) stored = readTransactions(context);
                Map<String, Map<Long, NavigableSet<Long>>> missingBalanceDates = new HashMap<>();
                attempt.stage(Stage.VERIFYING_SOURCE);
                ScanFailure.at(Operation.HISTORY_READ_PRIOR_PARSES);
                Map<String, List<Transaction>> priorParses = full && !stored.isEmpty()
                    ? priorTransactionParses(context, sourceRows, stored, missingBalanceDates, now)
                    : java.util.Collections.emptyMap();
                ScanFailure.at(Operation.HISTORY_CHECK_SCRATCH);
                bodies.check();
                attempt.stage(Stage.READING_DATA);
                ScanFailure.at(Operation.HISTORY_MIGRATE_METADATA);
                textChanged |= completePendingTransactionMetadataMigrations(context, stored);
                ScanFailure.at(Operation.HISTORY_MIGRATE_NOTES);
                textChanged |= completePendingResidualNoteMigrations(context, stored);
                ScanFailure.at(Operation.HISTORY_READ_NOTES);
                Map<String, String> notes = readNotes(context);
                Set<String> residualNoteKeys = new LinkedHashSet<>();
                for (String key : notes.keySet()) {
                    if (key != null && key.startsWith("r:")) residualNoteKeys.add(key);
                }
                // Residual notes are unusual; most scans must not pay for a full bracket walk or a
                // provenance read just because the feature exists.
                if (!residualNoteKeys.isEmpty()) {
                    Map<String, Residual> residualsByKey = new LinkedHashMap<>();
                    ScanFailure.at(Operation.HISTORY_READ_NOTE_PROVENANCE);
                    residualsByKey.putAll(readResidualNoteProvenance(context));
                    ScanFailure.at(Operation.HISTORY_MATCH_RESIDUALS);
                    for (Residual residual : Residual.between(stored))
                        residualsByKey.put(residualNoteKey(residual), residual);
                    for (String key : residualNoteKeys) {
                        Residual residual = residualsByKey.get(key);
                        if (residual != null && !isAffectedBluResidual(residual, bluRepair))
                            notedResiduals.add(residual);
                    }
                }
                // An ordinary one-message refresh can search the validated ledger once per
                // lookup rather than allocating three history-sized indexes.
                attempt.stage(Stage.RECONCILING);
                ScanFailure.at(Operation.HISTORY_INDEX_MOVEMENTS);
                boolean singleIncrementalRow = !full && rows.size() == 1;
                PasargadDeliveries deliveries = new PasargadDeliveries(context);
                for (Transaction old : stored) deliveries.index(old);
                if (!full && !singleIncrementalRow) {
                    for (Transaction t : stored) {
                        if (t.sig != null) indexMovement(seenMovements, t);
                        else seenLegacy.put(legacyEntryKey(t), t);
                    }
                }
                // Oldest first, so the balance-delta fallback chain below follows time. On a full scan
                // the chain starts from the oldest kept message; on an incremental scan it is seeded
                // from the last balance persisted by the previous scan.
                ScanFailure.at(Operation.HISTORY_SORT_MESSAGES);
                rows.sort((a, b) -> Long.compare((Long) a[3], (Long) b[3]));
                ScanFailure.at(Operation.HISTORY_LOAD_SEEDS);
                lastBalance = full ? new HashMap<>() : loadLastBalances(context);
                ScanFailure.at(Operation.HISTORY_LOAD_SEED_DATES);
                lastBalanceDates = full ? new HashMap<>() : loadLastBalanceDates(context);
                if (!full) {
                    // Pre-date-cache installations can recover a conservative lower bound from
                    // retained transactions. New snapshots persist their own date in the same value.
                    Map<String, Long> recoveredDates = new HashMap<>();
                    for (Transaction old : stored) {
                        String key = transactionCompositeKey(old);
                        if (!lastBalanceDates.containsKey(key) && old.balance != null) {
                            recoveredDates.put(key, Math.max(old.date,
                                recoveredDates.getOrDefault(key, Long.MIN_VALUE)));
                        }
                    }
                    lastBalanceDates.putAll(recoveredDates);
                }
                ScanFailure.at(Operation.HISTORY_INDEX_REPLAYS);
                Map<String, List<Transaction>> replayByContent = new HashMap<>();
                if (!full && !singleIncrementalRow) for (Transaction old : stored) {
                    if (old.content != null)
                        replayByContent.computeIfAbsent(old.content, ignored -> new ArrayList<>()).add(old);
                }

                // Group this scan's rows by bank, merge each bank's movements into its recent-window,
                // and reconcile the balance chains, so a fee and its transfer that arrived in the wrong
                // order are processed (and stored) in their true order instead of by arrival time.
                ScanFailure.at(Operation.HISTORY_GROUP_MESSAGES);
                Map<String, List<Object[]>> rowsByBank = new LinkedHashMap<>();
                for (Object[] row : rows) {
                    rowsByBank.computeIfAbsent(rowCompositeKey(row), k -> new ArrayList<>()).add(row);
                }
                ScanFailure.at(Operation.HISTORY_READ_WINDOW);
                windows = full ? new HashMap<>() : loadRecentMovements(context);
                Map<String, Map<String, Integer>> chainPosByBank = new LinkedHashMap<>();
                Map<String, List<Reconcile.Entry>> chainByBank = new LinkedHashMap<>();
                for (Map.Entry<String, List<Object[]>> e : rowsByBank.entrySet()) {
                    String key = e.getKey();
                    // History rows carry [bank, sender, body, date]; the window merger reads them as
                    // [sender, body, date] (the layout scanSms builds), so rebind before merging.
                    ScanFailure.at(Operation.HISTORY_MERGE_WINDOW);
                    List<Reconcile.Entry> merged = mergedForWindow(windows.get(key),
                        senderBodyDate(e.getValue()), null, bankOfKey(e.getKey()));
                    ScanFailure.at(Operation.HISTORY_RECONCILE);
                    List<Reconcile.Entry> chain = reconcile(merged);
                    if (chain != null && !chain.isEmpty()) {
                        chainByBank.put(key, chain);
                        Map<String, Integer> pos = new HashMap<>();
                        for (int i = 0; i < chain.size(); i++) {
                            Reconcile.Entry en = chain.get(i);
                            if (en.sig != null) pos.put(en.sig, i);
                        }
                        chainPosByBank.put(key, pos);
                    }
                    windows.put(key, pruneSortedWindow(merged));
                }
                // Reorder the date-sorted rows so that adjacent same-bank movements known to a unique
                // chain appear in their true order. Everything else keeps its current relative order.
                ScanFailure.at(Operation.HISTORY_REORDER_CHAINS);
                rows = reorderByChains(rows, chainPosByBank);

                attempt.stage(Stage.PROCESSING_MESSAGES);
                List<Transaction> placed = new ArrayList<>();
                Set<String> addedSigs = new HashSet<>();
                Map<Transaction, String> freeByFresh = new HashMap<>();
                Map<String, Map<Long, NavigableSet<Long>>> visibleBalanceDates = null;
                Map<String, Object[]> newSeedRows = new HashMap<>();
                Map<String, NavigableMap<Long, List<Transaction>>> retainedMovementsByDate = null;
                ScanFailure.at(Operation.HISTORY_CHECK_DEFERRED);
                boolean matchOldAccountless = full && stored.stream().anyMatch(old -> old.account == null);
                boolean deferBluDeltas = !campaignEvidenceReadable
                    || (!full && DataGeneration.dataPrefs(context).contains(KEY_BLU_HISTORY_REPAIR_RETRY));
                boolean queuedBlu = false;
                for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
                    Object[] row = rows.get(rowIndex);
                    String bank = (String) row[0];
                    String sender = (String) row[1];
                    ScanFailure.at(Operation.HISTORY_READ_SCRATCH);
                    String body = ScanMessageBodies.read(row[2]);
                    long date = (Long) row[3];
                    ScanFailure.at(Operation.HISTORY_RESOLVE_ACCOUNT);
                    String key = rowCompositeKey(row);
                    long balanceDate = date;
                    List<Reconcile.Entry> rowChain = chainByBank.get(key);
                    if (rowChain != null && isChainMovement(rowChain, bank, sender, body, date)) {
                        // Reconciled order may intentionally run against delivery time. Give members
                        // the cluster's newest time so its true tail can update the seed in that order.
                        for (Reconcile.Entry member : rowChain)
                            if (dateDistance(member.date, date) <= RECENT_WINDOW_MS)
                                balanceDate = Math.max(balanceDate, member.date);
                    }
                    if ("Blu".equals(key) && !bluRepair.seeds.isEmpty())
                        bluRepair.restoreSeedBefore(date, lastBalance, lastBalanceDates);
                    Long last = lastBalance.get(key);
                    Long seedDate = lastBalanceDates.get(key);
                    boolean canDelta = last != null && (seedDate == null || date >= seedDate);
                    SourceEvidence evidence = (SourceEvidence) row[4];
                    ScanFailure.at(Operation.HISTORY_CHECK_REPLAY);
                    String repairEvent = (!bluRepair.reparsed.isEmpty() || !bluRepair.distinctDeliveries.isEmpty())
                            && "Blu".equals(bank)
                        ? bluRepairEventKey(sender, body, date) : null;
                    boolean override = bluRepair.reparsed.containsKey(repairEvent);
                    String pendingBlu = "Blu".equals(key) && !deferredBlu.isEmpty()
                        ? sourceRecoveryIdentity(evidence) : null;
                    boolean deferredMovement = !override && "Blu".equals(key)
                        && (deferBluDeltas || (pendingBlu != null && deferredBlu.contains(pendingBlu)))
                        && extractTransaction(body) == null;
                    ScanFailure.at(Operation.HISTORY_PARSE_MOVEMENT);
                    Transaction t = override ? bluRepair.reparsed.get(repairEvent)
                        : deferredMovement ? null : parseMovement(bank, sender, body, date,
                            canDelta, last != null ? last : 0);
                    if (deferredMovement) {
                        long stated = extract(bank, body);
                        if (stated >= 0 && parseMovement(bank, sender, body, date, true,
                                stated == 0 ? 1 : 0) != null)
                            queuedBlu |= deferredBlu.add(sourceRecoveryIdentity(evidence));
                    } else if (pendingBlu != null && (override || t != null)) {
                        completedBlu.add(pendingBlu);
                    }
                    if (t == null && !override && !deferredMovement) {
                        // A previously committed delta movement can parse to zero against its own
                        // saved balance on retry. Recover that exact source's retained movement so
                        // reasons/channels and source observations can still complete.
                        ScanFailure.at(Operation.HISTORY_MATCH_REPLAY);
                        String replayContent = contentHash(sender, body);
                        List<Transaction> replay = singleIncrementalRow && replayContent != null
                            ? stored : replayByContent.get(replayContent);
                        if (replay != null) for (Transaction old : replay) {
                            if (bank.equals(old.bank) && replayContent.equals(old.content)
                                    && dateDistance(old.date, date) <= DUPLICATE_DELIVERY_MS) {
                                t = old;
                                break;
                            }
                        }
                    }
                    ScanFailure.at(Operation.HISTORY_MATCH_PRIOR_PARSE);
                    List<Transaction> prior = t != null && !priorParses.isEmpty()
                        ? priorParses.get(physicalMessageKey(sender, body, evidence.arrival)) : null;
                    boolean newSeed = false;
                    boolean replayAtSeed = false;
                    if (t != null) {
                        if (!override && containsDifferentDelta(t, prior) && extractTransaction(body) == null) {
                            Transaction priorDelta = retainedDeltaFor(t, prior);
                            if (priorDelta != null && priorDelta.amount != t.amount) {
                                if (visibleBalanceDates == null) visibleBalanceDates = new HashMap<>();
                                Map<Long, NavigableSet<Long>> dates = visibleBalanceDates.get(key);
                                if (dates == null) {
                                    dates = statedBalanceDates(bank, rowsByBank.get(key));
                                    visibleBalanceDates.put(key, dates);
                                }
                                long oldSeedBalance = priorDelta.balance - priorDelta.amount;
                                NavigableSet<Long> visibleDates = dates.get(oldSeedBalance);
                                NavigableSet<Long> missingDates = missingBalanceDates.getOrDefault(key,
                                    java.util.Collections.emptyMap()).get(oldSeedBalance);
                                Long visible = visibleDates == null ? null : visibleDates.lower(date);
                                Long missing = missingDates == null ? null : missingDates.floor(date);
                                boolean baselineVisible = visible != null && (missing == null || missing < visible);
                                boolean orderedBalances = baselineVisible && seedDate != null && seedDate < date;
                                boolean recoveredPredecessor = false;
                                if (!orderedBalances) {
                                    // Delivery order within a stated minute is not proof of
                                    // movement order. A tied seed also needs an explicit payment.
                                    boolean tiedBaselineVisible = visibleDates != null
                                        && visibleDates.contains(date) && (missing == null || missing < date)
                                        && earlierBalanceAtSameTime(rows, rowIndex, key, date, oldSeedBalance);
                                    Transaction predecessor = provenDeltaPredecessor(
                                        newSeedRows.get(key), baselineVisible ? visible : missing,
                                        tiedBaselineVisible, oldSeedBalance, t);
                                    if (predecessor != null) {
                                        if (retainedMovementsByDate == null) {
                                            retainedMovementsByDate = new HashMap<>();
                                            for (Transaction old : stored)
                                                retainedMovementsByDate.computeIfAbsent(old.bank,
                                                    ignored -> new TreeMap<>())
                                                    .computeIfAbsent(old.date, ignored -> new ArrayList<>(1))
                                                    .add(old);
                                        }
                                        recoveredPredecessor = !isRetainedDelivery(
                                            retainedMovementsByDate.get(bank), predecessor);
                                    }
                                }
                                if (!orderedBalances && !recoveredPredecessor) {
                                    t = new Transaction(t.bank, t.account, t.date, priorDelta.amount,
                                        t.balance, t.sig, t.content);
                                }
                            }
                        }
                        // Keep the parser's result tied to its physical source even when the core
                        // history deduplicates this movement against an earlier delivery. The source
                        // store has its own exact observation dedupe for retries.
                        if (!override || t.date == date) evidence.transaction = t;
                        // The reason the bank stated, read from the very message that proves the
                        // movement — so only a settled movement is ever given one, and a promotion or
                        // an OTP prompt (which parse to no movement at all) can never attach a reason
                        // to anything. It is collected under the note key and stored beside the notes
                        // after the transactions, so a user note is never what gets written here.
                        // Keep short-window redeliveries local-first, but always finish metadata and
                        // balance processing. A retry after the transaction commit must repair the
                        // remaining stores rather than skipping them with the duplicate row.
                        ScanFailure.at(Operation.HISTORY_DEDUPLICATE);
                        String legacyKey = legacyEntryKey(t);
                        Transaction duplicate = singleIncrementalRow
                            ? findStoredDuplicate(stored, t, legacyKey) : findMovement(seenMovements, t);
                        if (duplicate == null) duplicate = deliveries.match(t, sender, body,
                            full ? metadataReplacements : null);
                        if (duplicate != null && duplicate.date != t.date
                                && bluRepair.distinctDeliveries.contains(repairEvent)) {
                            duplicate = null;
                            for (Transaction candidate : seenMovements.getOrDefault(
                                    movementFamily(t), java.util.Collections.emptyList())) {
                                if (candidate.date == t.date && sameMovement(candidate, t)) {
                                    duplicate = candidate;
                                    break;
                                }
                            }
                        }
                        if (duplicate == null && !singleIncrementalRow) {
                            Transaction legacy = seenLegacy.get(legacyKey);
                            if (legacy != null && (!isUnassignedZamin(t)
                                    || matchesStatedMovement(legacy, t)))
                                duplicate = legacy;
                        }
                        // A replay cannot rewind a later same-minute seed. If the last scan
                        // committed the movement but crashed before saving its seed, repair it.
                        replayAtSeed = duplicate != null && seedDate != null && date <= seedDate
                            && PasargadDeliveries.eligible(t);
                        boolean keep = duplicate == null;
                        if (duplicate != null) t = duplicate;
                        // Remember the account-free fingerprint of every fresh account-bearing parse.
                        // When rules start recognizing an account, a full re-scan re-parses a
                        // still-present message with the account while its account-less twin (stored
                        // under the older rules) keeps an account-free fingerprint; the twin is
                        // reconciled against this in the rebuild below.
                        if (matchOldAccountless && keep && t.account != null && t.sig != null) {
                            String accountFree = messageSig(sender, body, null);
                            if (accountFree != null) freeByFresh.put(t, accountFree);
                        }
                        // The reason the bank stated, read from the very message that proves the
                        // movement — so a promotion or an OTP prompt (neither of which parses to a
                        // movement at all) can never attach a reason to anything. It is recorded here,
                        // after the duplicates above are dropped and where the movement is kept, so a
                        // reason is only ever stored against a movement the history really holds; it
                        // is collected under the note key and written beside the notes, so a user note
                        // is never what lands in this map.
                        ScanFailure.at(Operation.HISTORY_EXTRACT_REASON);
                        String reason = BankRules.extractReason(bank, body);
                        if (reason != null) detectedReasons.put(noteKey(t), reason);
                        // The channel the bank stated, off the same message and under the same rules:
                        // recorded only where the movement above was kept, in a store of its own.
                        ScanFailure.at(Operation.HISTORY_EXTRACT_CHANNEL);
                        String channel = BankRules.extractChannel(bank, body);
                        if (channel != null) detectedChannels.put(noteKey(t), channel);
                        if (keep) {
                            // A source observation can bridge a change in the event identity.
                            // Competing fresh events still invalidate that source claim.
                            if (prior != null) for (Transaction old : prior)
                                recordUniqueMatch(metadataReplacements, old, t);
                            newSeed = full && prior == null && !override;
                            indexMovement(seenMovements, t);
                            if (t.sig != null) addedSigs.add(t.sig);
                            fresh.add(t);
                            added++;
                        }
                    }
                    // Remember the last stated balance per bank so the next movement can be measured
                    // against it, across scans. OTP messages and balance-less prompts return -1 here
                    // and leave the chain untouched.
                    ScanFailure.at(Operation.HISTORY_UPDATE_SEED);
                    long bal = extract(bank, body);
                    if (!replayAtSeed && bal >= 0 && (seedDate == null || balanceDate >= seedDate)) {
                        lastBalance.put(key, bal);
                        lastBalanceDates.put(key, balanceDate);
                        if (newSeed) newSeedRows.put(key, row);
                        else newSeedRows.remove(key);
                    }
                }
                if (!priorParses.isEmpty()) priorParses.clear();
                metadataReplacements.values().removeIf(match -> match == null);
                // The merge only needs the parsed movements and reconciliation positions.
                rows.clear();
                rowsByBank.clear();
                newSeedRows.clear();
                if (retainedMovementsByDate != null) retainedMovementsByDate.clear();
                seenMovements.clear();
                seenLegacy.clear();
                missingBalanceDates.clear();
                if (visibleBalanceDates != null) visibleBalanceDates.clear();
                bluRepair.restoreSeed(lastBalance, lastBalanceDates);
                attempt.stage(Stage.WRITING_DATA);
                if (queuedBlu && !saveDeferredBluHistory(context, deferredBlu)) {
                    failed = true;
                    return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0);
                }
                attempt.stage(Stage.VERIFYING_SOURCE);
                boolean sourcesCaptured = captureSources(context, sourceRows, rulesVersion,
                    KEY_SOURCE_PENDING_HISTORY, KEY_SOURCE_FAILURE_HISTORY, deferred);
                sourceRows.clear();
                ScanFailure.at(Operation.HISTORY_CLOSE_SCRATCH);
                bodies.close();
                sourcesSaved = sourcesCaptured;
                ScanFailure.at(Operation.HISTORY_SOURCE_RETRY);
                holdWatermark = holdForSourceRetry(prefs, KEY_SOURCE_FAILURE_HISTORY, sourcesCaptured);
                attempt.stage(Stage.RECONCILING);
                // Chain banks: keep the balance chain end correct when the true-newest movement was not
                // among the rows scanned now (a previous scan already committed it), and place fresh
                // chain members relative to their already-stored siblings when part of the pair was
                // recorded earlier (split scans). A full re-scan additionally reorders any stored
                // entries the arrival order previously put back-to-front.
                ScanFailure.at(Operation.HISTORY_PLACE_CHAINS);
                for (Map.Entry<String, List<Reconcile.Entry>> e : chainByBank.entrySet()) {
                    String key = e.getKey();
                    List<Reconcile.Entry> chain = e.getValue();
                    List<Transaction> txs = new ArrayList<>();
                    for (Transaction t : fresh) if (key.equals(transactionCompositeKey(t))) txs.add(t);
                    // Chain banks: keep the persisted last balance at the chain end (the true-newest
                    // movement) unless the chain-last movement itself was committed now, or a movement
                    // OUTSIDE the chain was recorded this scan and superseded it (a delta-derived
                    // balance that moved on past the pair).
                    Reconcile.Entry last = chain.get(chain.size() - 1);
                    long chainNewest = last.date;
                    for (Reconcile.Entry member : chain) chainNewest = Math.max(chainNewest, member.date);
                    if (last.sig != null && !addedSigs.contains(last.sig)
                            && !hasFreshOutsideChain(txs, chain)
                            && chainNewest >= lastBalanceDates.getOrDefault(key, Long.MIN_VALUE)) {
                        lastBalance.put(key, last.balance);
                        lastBalanceDates.put(key, chainNewest);
                    }
                    // Place freshly scanned chain members next to their already-stored siblings when
                    // part of the pair was recorded earlier (split scans). Only chain members are ever
                    // placed, so a non-chain movement keeps the append path below and is never dropped.
                    // A full scan never needs this: every chain member in the inbox is re-parsed in
                    // this pass, so the chain order already comes from the row reorder above plus the
                    // stored reorder below, and sibling placement can't reference stale fingerprints.
                    if (txs.isEmpty() || full) continue;
                    if (hasStoredChainMember(stored, key, chain)) {
                        Set<String> chainSigs = new HashSet<>();
                        for (Reconcile.Entry ce : chain) if (ce.sig != null) chainSigs.add(ce.sig);
                        Map<String, Transaction> bySig = new HashMap<>();
                        for (Transaction t : txs)
                            if (t.sig != null && chainSigs.contains(t.sig)) bySig.put(t.sig, t);
                        placeReconciled(stored, key, chain, bySig);
                        placed.addAll(bySig.values());
                    }
                }
                ScanFailure.at(Operation.HISTORY_RETAIN_SEEDS);
                if (full) retainUnseenHistorySeeds(context, lastBalance, lastBalanceDates);
                // Full re-scan: the inbox is authoritative under the current rules, so rebuild the stored history
                // from this scan's parses and keep every stored entry that no fresh parse can claim.
                // A stored entry is claimed in two passes. First by identity: its fingerprint matches a
                // fresh parse, so a deleted copy of a still-present message (or a same-moment sibling
                // stored in the wrong order) collapses back into one transaction no matter the stored
                // position. Then by a residual (bank, date) budget — how many fresh parses that moment
                // has left after the identity claims — which replaces stale parses and legacy sigless
                // entries left by the older rules. Everything else stays: deleted messages' orphans,
                // and present messages the current rules no longer recognize as a movement. Fresh
                // parses that claim nothing are new movements. This is what fixes history recorded
                // under an older rules version.
                // Incremental scan: append the remaining fresh transactions newest-first, preserving
                // the append order earlier versions produced. Chain placements above already wrote
                // their entries at the correct position relative to their stored siblings.
                ScanFailure.at(Operation.HISTORY_REBUILD);
                if (full && stored.isEmpty()) {
                    // There is no old parse to reconcile on a first scan. Keep the normal order
                    // and chain placement without building indexes for an empty merge partner.
                    stored = new ArrayList<>(fresh);
                    java.util.Collections.reverse(stored);
                    reorderStoredByChains(stored, chainPosByBank);
                    transactionsChanged = true;
                    if (!notedResiduals.isEmpty()) residualCandidates.addAll(fresh);
                } else if (full) {
                    List<Transaction> rebuilt = new ArrayList<>(fresh.size());
                    for (int i = fresh.size() - 1; i >= 0; i--) rebuilt.add(fresh.get(i));
                    // Identity claims are order-independent so a sibling orphan can never be claimed
                    // for another entry's fingerprint.
                    Set<Transaction> identityClaimed = new HashSet<>(metadataReplacements.keySet());
                    // Exact identities anchor their own events before any weaker body/time match.
                    if (identityClaimed.size() < stored.size()) {
                        Map<String, Transaction> freshBySig = new HashMap<>();
                        for (Transaction t : fresh)
                            if (t.sig != null) freshBySig.putIfAbsent(t.sig, t);
                        for (Transaction t : stored) {
                            if (identityClaimed.contains(t)) continue;
                            Transaction f = t.sig == null ? null : freshBySig.get(t.sig);
                            if (f != null) {
                                identityClaimed.add(t);
                                metadataReplacements.put(t, f);
                            }
                        }
                    }
                    Set<Transaction> weakClaims = identityClaimed;
                    if (!bluRepair.protectedEvents.isEmpty()) {
                        weakClaims = new HashSet<>(identityClaimed);
                        for (Transaction old : stored) {
                            if ("Blu".equals(old.bank) && old.account == null && bluRepair.protectedEvents
                                    .contains(campaignHistoryEvent(old.content, old.date))) weakClaims.add(old);
                        }
                    }
                    if (weakClaims.size() < stored.size()) {
                        ScanFailure.at(Operation.HISTORY_MATCH_REPARSES);
                        Map<Transaction, Transaction> fallbackReplacements = unambiguousReparseReplacements(
                            stored, fresh, weakClaims, new HashSet<>(metadataReplacements.values()));
                        identityClaimed.addAll(fallbackReplacements.keySet());
                        metadataReplacements.putAll(fallbackReplacements);
                    }
                    Map<String, Integer> budget = new HashMap<>();
                    if (stored.stream().anyMatch(t -> !identityClaimed.contains(t)
                            && (t.sig == null || !t.sig.startsWith("e2:")))) {
                        for (Transaction t : fresh)
                            budget.merge(transactionCompositeKey(t) + "|" + t.date, 1, Integer::sum);
                        for (Transaction t : metadataReplacements.values())
                            budget.merge(transactionCompositeKey(t) + "|" + t.date, -1, Integer::sum);
                        budget.values().removeIf(left -> left <= 0);
                    }
                    // Rules that now recognize an account re-parse a still-present message with that
                    // account, while its stored twin from the older account-less era keeps an
                    // account-free fingerprint: neither the fingerprint identity nor the
                    // (bank|account, date) budget can bridge the two, so the same event would be
                    // recorded twice. Claim the account-less twin when a fresh parse is the same event,
                    // tried strongest-first: identical message content (the parse-independent digest),
                    // then the account-free fingerprint, then the amount, which is all the account-less
                    // era could distinguish (this also covers stored legacy sig-less entries).
                    Set<Transaction> accountTwins = new HashSet<>();
                    Map<Transaction, Transaction> twinOf = new HashMap<>();
                    ScanFailure.at(Operation.HISTORY_MATCH_ACCOUNTS);
                    if (!freeByFresh.isEmpty()) {
                        Map<String, Transaction> byContent = new HashMap<>();
                        Map<String, Transaction> byDigest = new HashMap<>();
                        Map<String, Transaction> byAmount = new HashMap<>();
                        for (Transaction f : fresh) {
                            if (f.account == null) continue;
                            String free = freeByFresh.get(f);
                            if (f.content != null)
                                byDigest.putIfAbsent(f.bank + "|" + f.date + "|" + f.content, f);
                            // For Zamin, even the same time, amount and balance can belong to
                            // a different account. Require source evidence or the body digest.
                            if ("Zamin".equals(f.bank) || "Pasargad".equals(f.bank)) continue;
                            if (free != null)
                                byContent.putIfAbsent(f.bank + "|" + f.date + "|" + free, f);
                            byAmount.putIfAbsent(f.bank + "|" + f.date + "|" + f.amount, f);
                        }
                        for (Transaction s : stored) {
                            if (identityClaimed.contains(s)) continue;
                            if (s.account != null) continue;
                            Transaction f = null;
                            if (s.content != null)
                                f = byDigest.remove(s.bank + "|" + s.date + "|" + s.content);
                            if (f == null && s.sig != null)
                                f = byContent.remove(s.bank + "|" + s.date + "|" + s.sig);
                            // Only legacy account-less parses lacked a qualified event identity.
                            if (f == null && (s.sig == null || !s.sig.startsWith("e2:")))
                                f = byAmount.remove(s.bank + "|" + s.date + "|" + s.amount);
                            if (f != null) {
                                accountTwins.add(s);
                                twinOf.put(s, f);
                            }
                        }
                    }
                    // Fresh parses already claimed by identity or a twin are excluded from the
                    // budget pool, so the same replacement is never handed to two entries; a budget
                    // claim takes the same-moment sibling whose amount matches first — the strongest
                    // thing a legacy sig-less entry could distinguish.
                    Map<String, java.util.ArrayDeque<Transaction>> budgetPool = new HashMap<>();
                    ScanFailure.at(Operation.HISTORY_RETAIN_UNSEEN);
                    if (!budget.isEmpty()) {
                        Set<Transaction> pairedFresh = new HashSet<>(metadataReplacements.values());
                        pairedFresh.addAll(twinOf.values());
                        for (Transaction f : fresh) {
                            if (pairedFresh.contains(f)) continue;
                            String key = transactionCompositeKey(f) + "|" + f.date;
                            if (budget.containsKey(key))
                                budgetPool.computeIfAbsent(key, k -> new java.util.ArrayDeque<>()).addLast(f);
                        }
                    }
                    for (Transaction t : stored) {
                        if (identityClaimed.contains(t) || accountTwins.contains(t)) continue;
                        // Qualified events have their own identity. A coincident timestamp is not
                        // evidence that an unrelated inbox row replaces a deleted source's event.
                        if (t.sig != null && t.sig.startsWith("e2:")) {
                            rebuilt.add(t);
                            continue;
                        }
                        String key = transactionCompositeKey(t) + "|" + t.date;
                        Integer left = budget.get(key);
                        if (left != null && left > 0) {
                            java.util.ArrayDeque<Transaction> pool = budgetPool.get(key);
                            // The unassigned Zamin slot can contain unrelated accounts. A
                            // coincident time and amount cannot replace a differing snapshot.
                            if (isUnassignedZamin(t)) {
                                Transaction match = null;
                                if (pool != null) {
                                    for (Transaction candidate : pool) {
                                        if (!matchesStatedMovement(t, candidate)) continue;
                                        if (match != null) {
                                            match = null;
                                            break;
                                        }
                                        match = candidate;
                                    }
                                }
                                if (match == null) {
                                    rebuilt.add(t);
                                } else {
                                    budget.put(key, left - 1);
                                    pool.remove(match);
                                    metadataReplacements.put(t, match);
                                }
                                continue;
                            }
                            budget.put(key, left - 1);
                            if (pool != null && !pool.isEmpty()) {
                                Transaction claim = null;
                                int amountMatches = 0;
                                for (Transaction cand : pool)
                                    if (cand.amount == t.amount) { claim = cand; amountMatches++; }
                                boolean unambiguous = amountMatches == 1 || pool.size() == 1;
                                if (claim == null) claim = pool.peekFirst();
                                pool.remove(claim);
                                if (unambiguous) metadataReplacements.put(t, claim);
                            }
                            continue;
                        }
                        rebuilt.add(t);
                    }
                    ScanFailure.at(Operation.HISTORY_REORDER_STORED);
                    reorderStoredByChains(rebuilt, chainPosByBank);
                    stored = rebuilt;
                    transactionsChanged = true;
                    metadataReplacements.putAll(twinOf);
                    if (!notedResiduals.isEmpty()) {
                        Set<Transaction> pairedForResidual = new HashSet<>(metadataReplacements.values());
                        for (Transaction candidate : fresh) {
                            if (!pairedForResidual.contains(candidate)) residualCandidates.add(candidate);
                        }
                    }
                } else {
                    ScanFailure.at(Operation.HISTORY_MERGE_NEW);
                    appendOnly = placed.isEmpty();
                    for (int i = fresh.size() - 1; i >= 0; i--) {
                        if (placed.contains(fresh.get(i))) continue;
                        stored.add(fresh.get(i));
                    }
                    transactionsChanged = !fresh.isEmpty() || !placed.isEmpty();
                    if (!notedResiduals.isEmpty()) residualCandidates.addAll(fresh);
                }
                attempt.stage(Stage.WRITING_DATA);
                ScanFailure.at(Operation.HISTORY_STAGE_METADATA);
                if (!stageTransactionMetadataMigrations(context, metadataReplacements, stored, full)) {
                    failed = true;
                    return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
                }
                // Authorization messages are not movements. Once the final stored transaction list
                // is known, attach only uniquely matched merchant evidence from the encrypted source
                // store. This also handles an OTP and its confirmation arriving in separate scans.
                attempt.stage(Stage.VERIFYING_SOURCE);
                ScanFailure.at(Operation.HISTORY_DETECT_MERCHANTS);
                merchantEvidenceReadable = sourcesCaptured;
                if (merchantEvidenceReadable)
                    merchantEvidenceReadable = detectAuthorizationMerchants(context, stored,
                        detectedMerchants, ambiguousMerchants, deferred);
                if (!ambiguousMerchants.isEmpty())
                    detectedMerchants.keySet().removeAll(ambiguousMerchants);
                // Hold a retry marker until the merchant metadata write has also succeeded. A
                // source read or metadata-store failure after this point must not be lost merely
                // because the movement rows themselves were saved.
                ScanFailure.at(Operation.HISTORY_MARK_MERCHANT_RETRY);
                prefs.edit().putBoolean(KEY_MERCHANT_EVIDENCE_PENDING, true).apply();
                completed = true;
            } catch (ScanMessageBodies.Failure e) {
                failed = true;
                throw e;
            } catch (Exception e) {
                ScanFailure.caught(e);
                failed = true;
                Log.w(TAG, "history scan failed", e);
            }
            if (!completed) return new ScanOutcome(attempt.failureStatus(), added);
            attempt.stage(Stage.WRITING_DATA);
            ScanFailure.at(Operation.HISTORY_SAVING_PROGRESS);
            if (progress != null) progress.stage(R.string.scan_stage_saving);
            ScanFailure.at(Operation.HISTORY_RESOLVE_NOTES);
            Map<String, String> residualAliases = notedResiduals.isEmpty()
                ? new LinkedHashMap<>()
                : resolvedResidualNoteAliases(notedResiduals, stored, residualCandidates);
            ScanFailure.at(Operation.HISTORY_STAGE_NOTES);
            if (!residualAliases.isEmpty() && !stageResidualNoteMigrations(context, residualAliases)) {
                failed = true;
                completed = false;
                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
            }
            ScanFailure.at(Operation.HISTORY_SAVE_REPAIR_SEED);
            if (emptyHistoryBluSeed != null && !emptyHistoryBluSeed.commit()) {
                failed = true;
                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
            }
            boolean transactionsSaved = true;
            if (transactionsChanged) {
                if (appendOnly) {
                    try {
                        ScanFailure.at(Operation.HISTORY_APPEND_TRANSACTIONS);
                        List<Transaction> appended = new ArrayList<>(fresh);
                        java.util.Collections.reverse(appended);
                        TransactionStore.append(context, appended);
                    } catch (Exception e) {
                        ScanFailure.caught(e);
                        Log.w(TAG, "transaction append failed", e);
                        transactionsSaved = false;
                    }
                } else transactionsSaved = writeTransactions(context, stored);
            }
            if (!transactionsSaved) {
                failed = true;
                completed = false;
                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
            }
            ScanFailure.at(Operation.HISTORY_MIGRATE_METADATA);
            textChanged |= completePendingTransactionMetadataMigrations(context, stored);
            ScanFailure.at(Operation.HISTORY_MIGRATE_NOTES);
            textChanged |= completePendingResidualNoteMigrations(context, stored);
            if (!preserveEmptyHistoryCaches && windows != null
                    && !saveRecentMovements(context, windows)) {
                failed = true;
                completed = false;
                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
            }
            if (!preserveEmptyHistoryCaches
                    && !saveLastBalances(context, lastBalance, lastBalanceDates)) {
                failed = true;
                completed = false;
                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
            }
            if (deferredBlu.removeAll(completedBlu) && !saveDeferredBluHistory(context, deferredBlu)) {
                failed = true;
                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
            }
            ScanFailure.at(Operation.HISTORY_REMOVE_MERCHANTS);
            boolean merchantsCleared = removeMerchants(context, ambiguousMerchants);
            // The reasons and channels land after the transactions they belong to, so the stores never
            // hold one for a movement that was not written.
            ScanFailure.at(Operation.HISTORY_MERGE_REASONS);
            boolean reasonsChanged = mergeReasons(context, detectedReasons);
            ScanFailure.at(Operation.HISTORY_MERGE_CHANNELS);
            boolean channelsChanged = mergeChannels(context, detectedChannels);
            ScanFailure.at(Operation.HISTORY_SAVE_MERCHANTS);
            boolean replacedMerchants = replaceDetectedMerchants(context, detectedMerchants);
            boolean merchantsChanged = merchantsCleared || replacedMerchants;
            ScanFailure.at(Operation.HISTORY_CLEAR_MERCHANT_RETRY);
            if (merchantEvidenceReadable)
                prefs.edit().remove(KEY_MERCHANT_EVIDENCE_PENDING).apply();
            // Reasons and channels are only ever recorded beside a movement the scan kept, so when
            // nothing was placed both merges are no-ops; the flags below still guard the gate
            // against that coupling ever changing.
            textChanged |= reasonsChanged || channelsChanged || merchantsChanged;
            ScanFailure.at(Operation.HISTORY_PREPARE_CHECKPOINT);
            SharedPreferences.Editor editor = prefs.edit();
            // Only commit the rules version and watermark when the scan finished cleanly: marking a
            // full rebuild as done (or advancing past rows that failed) would skip the correction
            // forever until the next manual version bump.
            boolean advanceCheckpoint = completed && !holdWatermark && !deferEmptyHistoryUpgrade;
            if (advanceCheckpoint) recent.save(editor);
            if (advanceCheckpoint && full) {
                editor.putInt(KEY_HISTORY_RULES_VERSION, rulesVersion);
                editor.putInt(KEY_HISTORY_SCHEMA, HISTORY_SCHEMA);
            }
            if (advanceCheckpoint && newest > 0)
                editor.putLong(KEY_HISTORY_THROUGH, newest);
            if (advanceCheckpoint && (newestRaw > cursorDate
                    || (newestRaw == cursorDate && newestId > cursorId))) {
                editor.putLong(KEY_HISTORY_RAW_THROUGH, newestRaw)
                    .putLong(KEY_HISTORY_ID, newestId);
            }
            if (full && !recordCampaignRepairRetry(context, KEY_BLU_HISTORY_REPAIR_RETRY,
                    now, !campaignEvidenceReadable))
                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
            ScanFailure.at(Operation.HISTORY_SAVE_CHECKPOINT);
            if (!editor.commit())
                return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
            return historyCompletion(context,
                sourcesSaved && merchantEvidenceReadable && campaignEvidenceReadable, added, deferred);
        } finally {
            HISTORY_SCANNING = false;
            if (added != 0 || failed || textChanged || historyRepaired) {
                // Listeners may read the store before the outer attempt records its result.
                ScanFailure.begin();
                try {
                    notifyHistoryChanged();
                } finally {
                    ScanFailure.clear();
                }
            }
        }
    }

    private static boolean isAffectedBluResidual(Residual residual, BluHistoryRepair repair) {
        return "Blu".equals(residual.bank) && residual.account == null
            && (repair.removedDates.contains(residual.fromDate)
                || repair.removedDates.contains(residual.toDate)
                || repair.correctedDates.contains(residual.toDate));
    }

    /** Keep seeds for slots absent from this scan, but never use them to parse older inbox rows. */
    private static void retainUnseenHistorySeeds(Context context, Map<String, Long> balances,
            Map<String, Long> dates) {
        Map<String, Long> saved = loadLastBalances(context);
        if (saved.isEmpty()) return;
        Map<String, Long> savedDates = loadLastBalanceDates(context);
        saved.forEach((key, balance) -> {
            // The old campaign could leave a false two-rial seed. Only the verified Blu repair
            // may restore it; a cached amount alone cannot distinguish the campaign from a deposit.
            if ("Blu".equals(key) && balance == BLU_CAMPAIGN_FALSE_BALANCE) return;
            if (balances.putIfAbsent(key, balance) == null && savedDates.containsKey(key))
                dates.put(key, savedDates.get(key));
        });
    }

    private static ScanOutcome historyCompletion(Context context, boolean sourcesSaved, int added,
            DeferredFailure deferred) {
        if (!sourcesSaved) {
            ScanFailure.at(Operation.HISTORY_SOURCES_PENDING);
            deferred.restore();
            return new ScanOutcome(ScanOutcome.Status.SOURCE_ERROR, added);
        }
        ScanFailure.at(Operation.HISTORY_PENDING_METADATA);
        if (hasPendingMetadataMigrations(context, KEY_PENDING_TRANSACTION_METADATA_MIGRATIONS))
            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
        ScanFailure.at(Operation.HISTORY_PENDING_NOTES);
        if (hasPendingMetadataMigrations(context, KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS))
            return new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, added);
        ScanFailure.at(Operation.HISTORY_PENDING_MERCHANTS);
        boolean pending = context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE)
            .getBoolean(KEY_MERCHANT_EVIDENCE_PENDING, false);
        if (pending) deferred.restore();
        return new ScanOutcome(pending ? ScanOutcome.Status.SAVE_ERROR
            : ScanOutcome.Status.SUCCESS, added);
    }

    /** Reparse available messages without clearing personal data or deleted-message evidence.
     *  Invalidate only parser checkpoints; failed work is retried by the next ordinary scan. */
    static synchronized ScanOutcome reReadBankMessages(Context context,
            LinkedHashMap<String, Bank> saved, WorkProgress progress) {
        Attempt preparation = new Attempt(context, Pass.BALANCE);
        preparation.mode(true);
        ScanFailure.begin();
        try {
            ScanFailure.at(Operation.REREAD_CHECK_PERMISSION);
            if (context.checkSelfPermission(Manifest.permission.READ_SMS)
                    != PackageManager.PERMISSION_GRANTED)
                return preparation.finish(new ScanOutcome(ScanOutcome.Status.NO_ACCESS, 0));
            preparation.stage(Stage.WRITING_DATA);
            ScanFailure.at(Operation.REREAD_CLEAR_CHECKPOINTS);
            if (!context.getSharedPreferences(PREFS_PREF, Context.MODE_PRIVATE).edit()
                    .remove(KEY_RULES_VERSION).remove(KEY_HISTORY_RULES_VERSION)
                    .remove(KEY_HISTORY_SCHEMA).commit())
                return preparation.finish(new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0));
        } catch (RuntimeException e) {
            ScanFailure.caught(e);
            return preparation.finish(new ScanOutcome(ScanOutcome.Status.SAVE_ERROR, 0));
        } finally {
            ScanFailure.clear();
        }
        ScanOutcome balances = scanSmsOutcome(context, saved, progress);
        if (!balances.succeeded()) return balances;
        return scanHistoryOutcome(context, progress).fromHistoryPass(balances.changed);
    }

    /** Builds one-to-one residual-to-transaction aliases for a completed scan. */
    private static Map<String, String> resolvedResidualNoteAliases(List<Residual> before,
            List<Transaction> after, List<Transaction> fresh) {
        Map<String, String> empty = new LinkedHashMap<>();
        if (before == null || before.isEmpty() || after == null || fresh == null || fresh.isEmpty())
            return empty;
        Set<String> remaining = new HashSet<>();
        for (Residual residual : Residual.between(after)) remaining.add(residualNoteKey(residual));

        Map<String, List<Transaction>> freshBySlot = new HashMap<>();
        for (Transaction transaction : fresh) {
            if (transaction == null) continue;
            freshBySlot.computeIfAbsent(storageKey(transaction.bank, transaction.account),
                ignored -> new ArrayList<>()).add(transaction);
        }
        Map<String, List<Transaction>> afterBySlot = new HashMap<>();
        for (Transaction transaction : after) {
            if (transaction == null) continue;
            afterBySlot.computeIfAbsent(storageKey(transaction.bank, transaction.account),
                ignored -> new ArrayList<>()).add(transaction);
        }

        Map<String, String> candidateDestinations = new LinkedHashMap<>();
        Map<String, List<String>> sourcesByDestination = new HashMap<>();
        for (Residual residual : before) {
            if (residual.isUnassignedZamin()) continue;
            String source = residualNoteKey(residual);
            if (remaining.contains(source)) continue;
            List<Transaction> freshSlot = freshBySlot.get(residual.key());
            List<Transaction> afterSlot = afterBySlot.get(residual.key());
            if (freshSlot == null || afterSlot == null) continue;
            Transaction match = null;
            int candidates = 0;
            for (Transaction transaction : freshSlot) {
                if (transaction.date <= residual.fromDate || transaction.date >= residual.toDate) continue;
                candidates++;
                match = transaction;
            }
            if (candidates != 1 || match == null || match.balance == null
                    || match.amount != residual.amount
                    || !residualBracketCloses(residual, afterSlot)) continue;
            String destination = noteKey(match);
            candidateDestinations.put(source, destination);
            sourcesByDestination.computeIfAbsent(destination, ignored -> new ArrayList<>()).add(source);
        }
        Map<String, String> aliases = new LinkedHashMap<>();
        for (Map.Entry<String, String> candidate : candidateDestinations.entrySet()) {
            List<String> sources = sourcesByDestination.get(candidate.getValue());
            if (sources != null && sources.size() == 1) aliases.put(candidate.getKey(), candidate.getValue());
        }
        return aliases;
    }

    /** Keeps the old bracket available when reset(false) removes the transactions that proved it. */
    static synchronized Map<String, Residual> readResidualNoteProvenance(Context context) {
        Map<String, Residual> out = new LinkedHashMap<>();
        try {
            String stored = DataGeneration.dataPrefs(context)
                .getString(KEY_RESIDUAL_NOTE_PROVENANCE, null);
            if (stored == null) return out;
            Map<String, String> encoded = deserializeTextMap(decrypt(stored));
            for (Map.Entry<String, String> entry : encoded.entrySet()) {
                if (entry.getKey() == null || !entry.getKey().startsWith("r:")) continue;
                JSONObject object = new JSONObject(entry.getValue());
                String bank = object.getString("bank");
                String account = object.has("account") && !object.isNull("account")
                    ? object.getString("account") : null;
                Residual residual = new Residual(bank, account,
                    object.getLong("from"), object.getLong("to"), object.getLong("amount"),
                    object.getInt("movements"));
                if (entry.getKey().equals(residualNoteKey(residual))) out.put(entry.getKey(), residual);
            }
        } catch (Exception e) {
            Log.w(TAG, "residual note provenance read failed", e);
        }
        return out;
    }

    /** Backup union is local-first and never retains a bracket without its selected note. */
    static synchronized boolean mergeResidualNoteProvenance(Context context, Residual residual)
            throws Exception {
        if (residual == null) return false;
        String key = residualNoteKey(residual);
        String note = MetadataStore.getNote(context, key);
        if (note == null || note.trim().isEmpty()) return false;
        String stored = DataGeneration.dataPrefs(context)
            .getString(KEY_RESIDUAL_NOTE_PROVENANCE, null);
        if (stored != null && deserializeTextMap(decrypt(stored)).containsKey(key)) return false;
        updateResidualNoteProvenance(context, residual, true);
        return true;
    }

    private static void updateResidualNoteProvenance(Context context, Residual residual,
            boolean keep) throws Exception {
        Map<String, String> encoded = new LinkedHashMap<>();
        String stored = DataGeneration.dataPrefs(context)
            .getString(KEY_RESIDUAL_NOTE_PROVENANCE, null);
        if (stored != null) encoded.putAll(deserializeTextMap(decrypt(stored)));
        String key = residualNoteKey(residual);
        if (keep) {
            JSONObject object = new JSONObject()
                .put("bank", residual.bank)
                .put("from", residual.fromDate)
                .put("to", residual.toDate)
                .put("amount", residual.amount)
                .put("movements", residual.movements);
            if (residual.account != null) object.put("account", residual.account);
            encoded.put(key, object.toString());
        } else {
            encoded.remove(key);
        }
        SharedPreferences.Editor editor = DataGeneration.dataPrefs(context).edit();
        if (encoded.isEmpty()) editor.remove(KEY_RESIDUAL_NOTE_PROVENANCE);
        else editor.putString(KEY_RESIDUAL_NOTE_PROVENANCE, encrypt(serializeTextMap(encoded)));
        if (!editor.commit()) throw new Exception("residual note provenance write failed");
    }

    private static void removeResidualNoteProvenance(Context context, Set<String> keys)
            throws Exception {
        if (keys == null || keys.isEmpty()) return;
        String stored = DataGeneration.dataPrefs(context)
            .getString(KEY_RESIDUAL_NOTE_PROVENANCE, null);
        if (stored == null) return;
        Map<String, String> encoded = deserializeTextMap(decrypt(stored));
        if (!encoded.keySet().removeAll(keys)) return;
        SharedPreferences.Editor editor = DataGeneration.dataPrefs(context).edit();
        if (encoded.isEmpty()) editor.remove(KEY_RESIDUAL_NOTE_PROVENANCE);
        else editor.putString(KEY_RESIDUAL_NOTE_PROVENANCE, encrypt(serializeTextMap(encoded)));
        if (!editor.commit()) throw new Exception("residual note provenance cleanup failed");
    }

    /** Verifies the specific old bracket, rather than trusting only that some residual vanished.
     *  The caller passes only the account slot the residual belongs to. */
    private static boolean residualBracketCloses(Residual residual, List<Transaction> slot) {
        Transaction opener = null;
        Transaction closer = null;
        int openers = 0;
        int closers = 0;
        long inside = 0;
        boolean exact = true;
        Set<Long> statementDates = new HashSet<>();
        for (Transaction transaction : slot) {
            if (transaction == null) continue;
            if (transaction.balance != null && transaction.date >= residual.fromDate
                    && transaction.date <= residual.toDate && !statementDates.add(transaction.date))
                return false;
            if (transaction.date == residual.fromDate && transaction.balance != null) {
                openers++;
                opener = transaction;
            }
            if (transaction.date == residual.toDate && transaction.balance != null) {
                closers++;
                closer = transaction;
            }
            if (transaction.date > residual.fromDate && transaction.date <= residual.toDate) {
                if (exact) {
                    try {
                        inside = Math.addExact(inside, transaction.amount);
                    } catch (ArithmeticException overflow) {
                        exact = false;
                    }
                }
            }
        }
        if (openers != 1 || closers != 1 || !exact) return false;
        try {
            if (Math.subtractExact(Math.subtractExact(closer.balance, opener.balance), inside) != 0)
                return false;
        } catch (ArithmeticException overflow) {
            return false;
        }
        // Aggregate closure alone is not proof: an inconsistent intermediate balance can split
        // the old gap into opposite residuals whose sum is zero. Every statement must fit.
        for (Residual remaining : Residual.between(slot)) {
            if (remaining.fromDate < residual.toDate && remaining.toDate > residual.fromDate)
                return false;
        }
        return true;
    }

    /** Stages aliases before the transaction commit; the encrypted data preferences survive a crash. */
    private static boolean stageResidualNoteMigrations(Context context,
            Map<String, String> aliases) {
        return stagePendingMetadataMigrations(context, KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS,
            aliases, "residual note");
    }

    private static boolean stageTransactionMetadataMigrations(Context context,
            Map<Transaction, Transaction> replaced, List<Transaction> retained, boolean full) {
        if (replaced.isEmpty() && !full) return true;
        Map<String, String> aliases = new LinkedHashMap<>();
        Set<String> ambiguous = new HashSet<>();
        Set<String> retainedKeys = new HashSet<>();
        for (Transaction transaction : retained) retainedKeys.add(noteKey(transaction));
        for (Map.Entry<Transaction, Transaction> entry : replaced.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            String from = noteKey(entry.getKey());
            String to = noteKey(entry.getValue());
            if (from.equals(to)) continue;
            if (retainedKeys.contains(from)
                    || (aliases.containsKey(from) && !to.equals(aliases.get(from)))) ambiguous.add(from);
            aliases.put(from, to);
        }
        if (full) {
            // A keep-notes reset or metadata-only restore can leave legacy annotations with no old
            // transaction row to supply a replacement. Reattach only keys with one event candidate.
            Set<String> metadataKeys = new HashSet<>();
            ScanFailure.at(Operation.HISTORY_READ_LEGACY_METADATA);
            try { MetadataStore.forEach(context, 256, row -> metadataKeys.add(row.key)); }
            catch (Exception e) {
                ScanFailure.caught(e);
                Log.w(TAG, "legacy metadata lookup failed", e);
                return false;
            }
            for (Transaction transaction : retained) {
                if (transaction.sig == null || !transaction.sig.startsWith("e2:")) continue;
                int separator = transaction.sig.indexOf(':', 3);
                if (separator < 0) continue; // Imported opaque signatures have no legacy alias.
                String legacySig = transaction.sig.substring(3, separator);
                String to = noteKey(transaction);
                for (String from : new String[]{transaction.content == null ? "" : "c:" + transaction.content,
                        "s:" + legacySig}) {
                    if (!metadataKeys.contains(from) || retainedKeys.contains(from)) continue;
                    if (aliases.containsKey(from) && !to.equals(aliases.get(from))) ambiguous.add(from);
                    aliases.put(from, to);
                }
            }
        }
        // A legacy content key may have annotated several recurring events. Keep it intact and
        // unattached rather than moving the user's annotation to an arbitrary event.
        aliases.keySet().removeAll(ambiguous);
        ScanFailure.at(Operation.HISTORY_STAGE_METADATA);
        return stagePendingMetadataMigrations(context,
            KEY_PENDING_TRANSACTION_METADATA_MIGRATIONS, aliases, "transaction metadata");
    }

    private static boolean stagePendingMetadataMigrations(Context context, String preferenceKey,
            Map<String, String> aliases, String label) {
        if (aliases == null || aliases.isEmpty()) return true;
        try {
            Map<String, String> pending = readPendingMetadataMigrations(context, preferenceKey);
            pending.putAll(aliases);
            String json = serializeTextMap(pending);
            return DataGeneration.dataPrefs(context).edit()
                .putString(preferenceKey, encrypt(json)).commit();
        } catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, label + " staging failed", e);
            return false;
        }
    }

    /** Applies staged aliases only when every destination transaction is committed. */
    private static boolean completePendingResidualNoteMigrations(Context context,
            List<Transaction> stored) {
        return completePendingMetadataMigrations(context, KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS,
            stored, true, "residual note");
    }

    private static boolean completePendingTransactionMetadataMigrations(Context context,
            List<Transaction> stored) {
        return completePendingMetadataMigrations(context,
            KEY_PENDING_TRANSACTION_METADATA_MIGRATIONS, stored, false, "transaction metadata");
    }

    private static boolean completePendingMetadataMigrations(Context context, String preferenceKey,
            List<Transaction> stored, boolean residual, String label) {
        Map<String, String> pending = readPendingMetadataMigrations(context, preferenceKey);
        if (pending.isEmpty() || stored == null || stored.isEmpty()) return false;
        Set<String> transactionKeys = new HashSet<>();
        for (Transaction transaction : stored) transactionKeys.add(noteKey(transaction));
        try {
            Map<String, String> ready = new LinkedHashMap<>();
            Set<String> conflicted = new HashSet<>();
            Set<String> unclassified = new HashSet<>();
            Map<String, String> sourceNotes = new HashMap<>();
            Map<String, Integer> sourcesPerDestination = new HashMap<>();
            if (residual) {
                Map<String, Residual> provenance = readResidualNoteProvenance(context);
                provenance.forEach((key, old) -> {
                    if (old.isUnassignedZamin() && pending.containsKey(key)) conflicted.add(key);
                });
                for (Map.Entry<String, String> entry : pending.entrySet()) {
                    if (conflicted.contains(entry.getKey())
                            || !transactionKeys.contains(entry.getValue())) continue;
                    String note = MetadataStore.getNote(context, entry.getKey());
                    if (note != null && !provenance.containsKey(entry.getKey())) {
                        unclassified.add(entry.getKey());
                        continue;
                    }
                    sourceNotes.put(entry.getKey(), note);
                    if (note != null) sourcesPerDestination.merge(entry.getValue(), 1, Integer::sum);
                }
            }
            for (Map.Entry<String, String> entry : pending.entrySet()) {
                if (conflicted.contains(entry.getKey()) || unclassified.contains(entry.getKey())
                        || !transactionKeys.contains(entry.getValue())) continue;
                // A retry can run long after its source text was committed. Keep conflicting
                // residual words and provenance unattached instead of letting local-first metadata
                // migration preserve the target while silently deleting the source. A missing
                // source is an already-completed move and may safely finish queue cleanup.
                if (residual && sourceNotes.get(entry.getKey()) != null
                        && (sourcesPerDestination.get(entry.getValue()) > 1
                            || MetadataStore.getNote(context, entry.getValue()) != null)) {
                    conflicted.add(entry.getKey());
                } else ready.put(entry.getKey(), entry.getValue());
            }
            if (ready.isEmpty() && conflicted.isEmpty()) return false;
            boolean changed = MetadataStore.migrateKeys(context, ready);
            pending.keySet().removeAll(ready.keySet());
            // Retire the route, not its saved source. Clearing the target later must not cause an
            // old conflict to reappear unexpectedly or leave a permanently retried queue behind.
            pending.keySet().removeAll(conflicted);
            writePendingMetadataMigrations(context, preferenceKey, pending);
            if (residual) removeResidualNoteProvenance(context, ready.keySet());
            return changed;
        } catch (Exception e) {
            ScanFailure.caught(e);
            // Leave the encrypted queue intact. The next scan retries after the transaction store
            // is readable; neither the source note nor the destination note is discarded here.
            Log.w(TAG, label + " migration failed", e);
            return false;
        }
    }

    /** Presence check without decrypting or parsing the queue. Empty queues remove their key. */
    private static boolean hasPendingMetadataMigrations(Context context, String preferenceKey) {
        return DataGeneration.dataPrefs(context).contains(preferenceKey);
    }

    private static Map<String, String> readPendingMetadataMigrations(Context context,
            String preferenceKey) {
        try {
            String stored = DataGeneration.dataPrefs(context)
                .getString(preferenceKey, null);
            if (stored == null) return new LinkedHashMap<>();
            String json = decrypt(stored);
            Map<String, String> parsed = deserializeTextMap(json);
            Map<String, String> valid = new LinkedHashMap<>();
            boolean residual = preferenceKey.equals(KEY_PENDING_RESIDUAL_NOTE_MIGRATIONS);
            for (Map.Entry<String, String> entry : parsed.entrySet()) {
                // Destination is always a transaction identity: content digest, source signature,
                // or the legacy composite key. Source is a residual key only for the residual queue.
                if (entry.getKey() != null && entry.getValue() != null
                        && (residual == entry.getKey().startsWith("r:"))
                        && !entry.getValue().startsWith("r:"))
                    valid.put(entry.getKey(), DottedAccountMigration.metadataKey(entry.getValue()));
            }
            return valid;
        } catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, "pending metadata migration read failed", e);
            return new LinkedHashMap<>();
        }
    }

    private static void writePendingMetadataMigrations(Context context, String preferenceKey,
            Map<String, String> pending) throws Exception {
        SharedPreferences.Editor editor = DataGeneration.dataPrefs(context).edit();
        if (pending == null || pending.isEmpty()) {
            editor.remove(preferenceKey);
        } else {
            editor.putString(preferenceKey,
                encrypt(serializeTextMap(pending)));
        }
        if (!editor.commit()) throw new Exception("pending metadata migration cleanup failed");
    }

    /** Retries a previously failed source-evidence enrichment pass even when no new inbox rows
     * exist. This prevents a transient encrypted-store read failure from losing a merchant forever
     * when the history watermark has already advanced. */
    private static boolean refreshPendingMerchants(Context context, SharedPreferences prefs,
            DeferredFailure deferred) {
        if (!prefs.getBoolean(KEY_MERCHANT_EVIDENCE_PENDING, false)) return false;
        try {
            ScanFailure.at(Operation.HISTORY_READ_TRANSACTIONS);
            List<Transaction> stored = readTransactions(context);
            Map<String, String> detected = new LinkedHashMap<>();
            Set<String> ambiguous = new HashSet<>();
            ScanFailure.at(Operation.HISTORY_RETRY_DETECTION);
            if (!detectAuthorizationMerchants(context, stored, detected, ambiguous, deferred)) return false;
            detected.keySet().removeAll(ambiguous);
            ScanFailure.at(Operation.HISTORY_RETRY_MERCHANT_SAVE);
            boolean changed = removeMerchants(context, ambiguous);
            changed |= replaceDetectedMerchants(context, detected);
            prefs.edit().remove(KEY_MERCHANT_EVIDENCE_PENDING).apply();
            return changed;
        } catch (Exception e) {
            deferred.capture(e);
            Log.w(TAG, "pending merchant enrichment failed; will retry", e);
            return false;
        }
    }

    /** Finds merchants only from recognized authorization sources and only against settled
     * withdrawals already present in history. Ambiguous transactions or conflicting merchants are
     * intentionally discarded rather than guessed. */
    private static boolean detectAuthorizationMerchants(Context context, List<Transaction> stored,
            Map<String, String> out, Set<String> ambiguous, DeferredFailure deferred) {
        if (stored == null || stored.isEmpty() || out == null) return true;
        Map<String, Set<String>> candidates = new LinkedHashMap<>();
        List<AuthorizationEvidence> authorizations = new ArrayList<>();
        Set<String> wantedSettlements = new HashSet<>();
        Map<String, List<SettlementEvidence>> settlementsByBankAndAmount = new HashMap<>();
        try {
            SourceStore.forEachLatestTransactionAfterSources(context, 256, historyRulesVersion(),
                source -> {
                    BankRules.Authorization authorization = BankRules.extractAuthorization(
                        BankRules.resolve(source.sender), source.rawBody);
                    if (authorization == null) return false;
                    authorizations.add(new AuthorizationEvidence(authorization, source.arrivalTime));
                    wantedSettlements.add(settlementKey(authorization.bank, -authorization.amount));
                    return true;
                },
                transaction -> !wantedSettlements.isEmpty() && transaction.balance != null
                    && wantedSettlements.contains(
                        settlementKey(BankIdentity.bank(transaction.bank, transaction.account), transaction.amount)),
                (source, transaction) -> settlementsByBankAndAmount
                    .computeIfAbsent(settlementKey(BankIdentity.bank(transaction.bank, transaction.account),
                        transaction.amount),
                        ignored -> new ArrayList<>())
                    .add(new SettlementEvidence(source.arrivalTime, DottedAccountMigration.transaction(transaction))));
        } catch (Exception e) {
            deferred.capture(e);
            // A source-store failure must not crash or block the core history scan. It does mean the
            // complete evidence set is unavailable, so defer merchant attachment rather than risk a
            // false singleton match from only the current batch.
            Log.w(TAG, "authorization source scan failed; deferring merchants", e);
            return false;
        }
        if (authorizations.isEmpty()) return true; // The complete archive was still validated.
        Map<String, List<Transaction>> clockedCandidates = new HashMap<>();
        for (AuthorizationEvidence evidence : authorizations) {
            BankRules.Authorization authorization = evidence.authorization;
            if (authorization.hour >= 0) {
                String key = settlementKey(authorization.bank, -authorization.amount);
                clockedCandidates.computeIfAbsent(key, ignored -> new ArrayList<>());
            }
        }
        Map<String, Set<Transaction>> storedByIdentity = new HashMap<>();
        for (Transaction transaction : stored) {
            String key = settlementKey(transaction.bank, transaction.amount);
            if (!wantedSettlements.contains(key)) continue;
            if (!clockedCandidates.isEmpty() && transaction.balance != null) {
                List<Transaction> bucket = clockedCandidates.get(key);
                if (bucket != null) bucket.add(transaction);
            }
            if (transaction.sig != null)
                addStoredIdentity(storedByIdentity, "sig", transaction.sig, transaction);
            if (transaction.content != null)
                addStoredIdentity(storedByIdentity, "content", transaction.content, transaction);
        }
        for (AuthorizationEvidence authorization : authorizations) {
            Set<Transaction> matches = new HashSet<>();
            String key = settlementKey(authorization.authorization.bank,
                -authorization.authorization.amount);
            List<SettlementEvidence> possible = settlementsByBankAndAmount.get(key);
            if (possible != null) {
                for (SettlementEvidence settlement : possible) {
                    Transaction storedTransaction = storedTransactionForObservation(storedByIdentity,
                        settlement.transaction);
                    if (storedTransaction == null) continue;
                    boolean matched = authorization.authorization.hour < 0
                        ? Math.abs(authorization.arrival - settlement.arrival)
                            <= CLOCKLESS_AUTHORIZATION_WINDOW_MS
                        : authorizationMatches(authorization.authorization, authorization.arrival,
                            storedTransaction);
                    if (matched) matches.add(storedTransaction);
                }
            }
            // Clocked layouts carry their own event time, so retain the legacy direct match for
            // transactions restored before source fingerprints existed. Clockless layouts must use
            // source arrival times and cannot safely use this fallback.
            if (authorization.authorization.hour >= 0) {
                for (Transaction transaction : clockedCandidates.get(key)) {
                    if (authorizationMatches(authorization.authorization, authorization.arrival,
                            transaction)) matches.add(transaction);
                }
            }
            if (matches.size() == 1) {
                Transaction transaction = matches.iterator().next();
                candidates.computeIfAbsent(noteKey(transaction), ignored -> new HashSet<>())
                    .add(authorization.authorization.merchant);
            } else if (matches.size() > 1 && ambiguous != null) {
                for (Transaction transaction : matches) ambiguous.add(noteKey(transaction));
            }
        }
        for (Map.Entry<String, Set<String>> entry : candidates.entrySet()) {
            if (entry.getValue().size() == 1)
                out.put(entry.getKey(), entry.getValue().iterator().next());
            else if (entry.getValue().size() > 1 && ambiguous != null)
                ambiguous.add(entry.getKey());
        }
        return true;
    }

    private static void addStoredIdentity(Map<String, Set<Transaction>> index, String kind,
            String value, Transaction transaction) {
        index.computeIfAbsent(observationIdentityKey(kind, transaction.bank, transaction.amount, value),
            ignored -> new HashSet<>()).add(transaction);
    }

    private static String observationIdentityKey(String kind, String bank, long amount,
            String value) {
        return kind + "\u0000" + bank + "\u0000" + amount + "\u0000" + value;
    }

    private static Transaction storedTransactionForObservation(
            Map<String, Set<Transaction>> storedByIdentity,
            Transaction observation) {
        Set<Transaction> matches = new HashSet<>();
        if (observation.sig != null) {
            Set<Transaction> bySignature = storedByIdentity.get(observationIdentityKey("sig",
                observation.bank, observation.amount, observation.sig));
            if (bySignature != null) matches.addAll(bySignature);
        }
        if (observation.content != null) {
            Set<Transaction> byContent = storedByIdentity.get(observationIdentityKey("content",
                observation.bank, observation.amount, observation.content));
            if (byContent != null) matches.addAll(byContent);
        }
        return matches.size() == 1 ? matches.iterator().next() : null;
    }

    private static final class AuthorizationEvidence {
        final BankRules.Authorization authorization;
        final long arrival;
        AuthorizationEvidence(BankRules.Authorization authorization, long arrival) {
            this.authorization = authorization;
            this.arrival = arrival;
        }
    }

    private static final class SettlementEvidence {
        final long arrival;
        final Transaction transaction;
        SettlementEvidence(long arrival, Transaction transaction) {
            this.arrival = arrival;
            this.transaction = transaction;
        }
    }

    private static String settlementKey(String bank, long amount) {
        return bank + "|" + amount;
    }

    private static boolean authorizationMatches(BankRules.Authorization authorization, long arrival,
            Transaction transaction) {
        if (authorization == null || transaction == null || transaction.balance == null
                || !authorization.bank.equals(transaction.bank)
                || transaction.amount != -authorization.amount) return false;
        Calendar event = Calendar.getInstance();
        event.setTimeInMillis(transaction.date);
        Calendar received = Calendar.getInstance();
        received.setTimeInMillis(arrival);
        if (authorization.hour < 0) return false;
        int eventMinute = event.get(Calendar.HOUR_OF_DAY) * 60
            + event.get(Calendar.MINUTE);
        int receivedMinute = received.get(Calendar.HOUR_OF_DAY) * 60
            + received.get(Calendar.MINUTE);
        boolean sameDay = event.get(Calendar.YEAR) == received.get(Calendar.YEAR)
            && event.get(Calendar.DAY_OF_YEAR) == received.get(Calendar.DAY_OF_YEAR);
        if (sameDay)
            return eventMinute == authorization.hour * 60 + authorization.minute;
        // The SMS may cross midnight while the bank's event clock still names the previous day.
        // Permit only the adjacent-minute boundary; all other date mismatches remain rejected.
        boolean adjacentMidnight = (eventMinute == 23 * 60 + 59 && receivedMinute == 0)
            || (eventMinute == 0 && receivedMinute == 23 * 60 + 59);
        return adjacentMidnight
            && eventMinute == authorization.hour * 60 + authorization.minute;
    }

    /** Notifies registered listeners that a history re-scan finished with something to show — new
     *  movements, new reasons or channels, or a failure worth rendering — so an open history screen
     *  can re-render with the fresh data and drop its updating indicator. A clean scan that changed
     *  nothing notifies no one: there is nothing new to draw. Today the only listener is the open
     *  history screen's re-render. */
    static void addHistoryListener(Runnable r) {
        synchronized (historyListeners) { historyListeners.add(r); }
    }

    static void removeHistoryListener(Runnable r) {
        synchronized (historyListeners) { historyListeners.remove(r); }
    }

    static void notifyHistoryChanged() {
        List<Runnable> copy;
        synchronized (historyListeners) { copy = new ArrayList<>(historyListeners); }
        for (Runnable r : copy) {
            try { r.run(); } catch (Throwable t) { Log.w(TAG, "history listener failed", t); }
        }
    }

    /** Legacy amount/balance fingerprint. Retained for migration and double-delivery candidates;
     *  this is not an event identity. New movements qualify it with time and reliable references. */
    static String messageSig(String sender, String body) {
        return messageSig(sender, body, null);
    }

    /** Same as {@link #messageSig(String, String)}, folding the account number into the primary
     *  fingerprint so that two same-amount movements ending at the same resulting balance but on two
     *  different accounts of one bank stay distinct ({@code sender|account|amount|balance}). */
    static String messageSig(String sender, String body, String account) {
        if (body == null) return null;
        String normalized = normalizeLetters(body);
        long balance = extractNormalizedBalance(normalized);
        if (balance >= 0) {
            Long txn = extractSettledMovement(normalized);
            if (txn != null) return settledMessageSig(sender, account, txn, balance);
        }
        String s = normalizeLetters(digits(body.replace("\u066C", ",").replace("\u060C", ",")))
            .trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) return null;
        return fingerprint(sender + "|" + s);
    }

    private static String settledMessageSig(String sender, String account, long amount, long balance) {
        return fingerprint(sender + (account == null ? "" : "|" + account)
            + "|" + amount + "|" + balance);
    }

    private static String fingerprint(String fold) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256")
                .digest(fold.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                int b = h[i] & 0xFF;
                sb.append(Character.forDigit(b >>> 4, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return fold;
        }
    }

    static final long DUPLICATE_DELIVERY_MS = 2 * 60_000L;

    /** Stated dates distinguish events exactly. Clockless copies may be duplicate deliveries only
     *  within two minutes; an amount/balance pair is never a lifetime identity. Card numbers are not
     *  references: documented double deliveries can carry different card text. */
    private static String movementSig(String bank, String sender, String body, String account,
            long date) {
        return movementSig(bank, sender, body, account, date,
            account == null && "Zamin".equals(bank) ? contentHash(sender, body) : null);
    }

    private static String movementSig(String bank, String sender, String body, String account,
            long date, String content) {
        return qualifyMovementSig(bank, body, account, date, content, messageSig(sender, body, account));
    }

    private static String qualifyMovementSig(String bank, String body, String account, long date,
            String content, String base) {
        if (base == null) return null;
        boolean dated = date < Long.MAX_VALUE && MessageDate.eventTime(body, date + 1,
            BankRules.calendar(bank)) == date;
        Matcher ref = SmsPatterns.EVENT_REFERENCE.matcher(normalizeLetters(digits(body)));
        String reference = ref.find() ? ref.group(1) : "";
        // An unassigned slot can hold several accounts, even at the same minute and balance.
        if (account == null && "Zamin".equals(bank) && content != null) reference += "." + content;
        return "e2:" + base + ":" + (dated ? "d" : "a") + ":" + reference + ":" + date;
    }

    static String signatureFamily(String sig) {
        if (sig == null || !sig.startsWith("e2:")) return sig;
        return sig.substring(0, sig.lastIndexOf(':'));
    }

    static long dateDistance(long a, long b) {
        try {
            long difference = Math.subtractExact(a, b);
            return difference == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(difference);
        } catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
    }

    static boolean sameMovement(Transaction a, Transaction b) {
        if (!a.bank.equals(b.bank) || !java.util.Objects.equals(a.account, b.account)) return false;
        if (isUnassignedZamin(a) && a.content != null && b.content != null
                && !a.content.equals(b.content)) return false;
        if (a.sig == null || b.sig == null)
            return legacyEntryKey(a).equals(legacyEntryKey(b))
                && (!isUnassignedZamin(a) || matchesStatedMovement(a, b));
        if (sameMovementSig(a.sig, a.date, b.sig, b.date)) return true;
        if (!isUnassignedZamin(a) || a.content == null || !a.content.equals(b.content)
                || !a.sig.startsWith("e2:") || !b.sig.startsWith("e2:")) return false;
        String family = movementFamily(a);
        return family.equals(movementFamily(b)) && (a.date == b.date
            || (family.contains(":a:") && dateDistance(a.date, b.date) <= DUPLICATE_DELIVERY_MS));
    }

    private static boolean sameMovementSig(String a, long aDate, String b, long bDate) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        if (!signatureFamily(a).equals(signatureFamily(b))) return false;
        // Only the new qualified signatures support bounded delivery matching. Old signatures remain
        // readable/importable, and are replaced by source-content claims during the schema reparse.
        return a.startsWith("e2:") && a.contains(":a:")
            && dateDistance(aDate, bDate) <= DUPLICATE_DELIVERY_MS;
    }

    private static Transaction findMovement(Map<String, List<Transaction>> byFamily, Transaction t) {
        List<Transaction> candidates = byFamily.get(movementFamily(t));
        if (candidates != null)
            for (Transaction candidate : candidates) if (sameMovement(candidate, t)) return candidate;
        return null;
    }

    private static Transaction findStoredDuplicate(List<Transaction> stored, Transaction incoming,
            String legacyKey) {
        String family = movementFamily(incoming);
        Transaction legacy = null;
        for (Transaction candidate : stored) {
            if (candidate.sig == null) {
                // The legacy index kept the last matching row, even if that row is later refused.
                if (legacyKey.equals(legacyEntryKey(candidate))) legacy = candidate;
            } else if (family != null && incoming.bank.equals(candidate.bank)
                    && java.util.Objects.equals(incoming.account, candidate.account)
                    && family.equals(movementFamily(candidate)) && sameMovement(candidate, incoming)) {
                return candidate;
            }
        }
        if (legacy != null && (!isUnassignedZamin(incoming) || matchesStatedMovement(legacy, incoming)))
            return legacy;
        return null;
    }

    private static boolean containsDifferentDelta(Transaction incoming, List<Transaction> prior) {
        if (prior == null || incoming.sig == null) return false;
        for (Transaction observed : prior) {
            if (incoming.amount != observed.amount && sameDeltaEvent(incoming, observed)) return true;
        }
        return false;
    }

    /** Only the currently retained amount counts; the archive may preserve obsolete parses. */
    private static Transaction retainedDeltaFor(Transaction incoming, List<Transaction> prior) {
        Transaction candidate = null;
        for (Transaction old : prior) {
            if (!sameDeltaEvent(incoming, old)) continue;
            if (candidate != null && candidate.amount != old.amount) return null;
            candidate = old;
        }
        return candidate;
    }

    private static boolean sameDeltaEvent(Transaction incoming, Transaction old) {
        return incoming.date == old.date && incoming.sig.equals(old.sig) && incoming.bank.equals(old.bank)
            && java.util.Objects.equals(incoming.account, old.account)
            && java.util.Objects.equals(incoming.balance, old.balance)
            && java.util.Objects.equals(incoming.content, old.content);
    }

    private static Map<Long, NavigableSet<Long>> statedBalanceDates(String bank, List<Object[]> rows) {
        Map<Long, NavigableSet<Long>> dates = new HashMap<>();
        for (Object[] row : rows) {
            long balance = extract(bank, ScanMessageBodies.read(row[2]));
            if (balance >= 0) dates.computeIfAbsent(balance, ignored -> new TreeSet<>()).add((Long) row[3]);
        }
        return dates;
    }

    /** Same-minute statements count only after the scanner has actually processed them. */
    private static boolean earlierBalanceAtSameTime(List<Object[]> rows, int before, String key,
            long date, long balance) {
        for (int i = before - 1; i >= 0; i--) {
            Object[] row = rows.get(i);
            long rowDate = (Long) row[3];
            if (rowDate < date) break;
            if (rowDate == date && rowCompositeKey(row).equals(key)
                    && extract((String) row[0], ScanMessageBodies.read(row[2])) == balance) return true;
        }
        return false;
    }

    /** An explicit payment can split the old delta when it accounts for exactly the change from
     *  the earlier baseline to the predecessor balance. */
    private static Transaction provenDeltaPredecessor(Object[] row, Long baselineDate,
            boolean tiedBaselineVisible, long oldSeed, Transaction incoming) {
        if (row == null || (!tiedBaselineVisible && (baselineDate == null || baselineDate >= (Long) row[3])))
            return null;
        Transaction previous = ((SourceEvidence) row[4]).transaction;
        if (previous == null || previous.balance == null || incoming.balance == null
                || incoming.balance - incoming.amount != previous.balance
                || (previous.amount > 0) != (incoming.amount > 0)
                || previous.balance - previous.amount != oldSeed) return null;
        Long stated = extractTransaction(ScanMessageBodies.read(row[2]));
        return stated != null && stated == previous.amount ? previous : null;
    }

    private static boolean isRetainedDelivery(NavigableMap<Long, List<Transaction>> byDate,
            Transaction incoming) {
        if (byDate == null) return false;
        long from = Math.max(Long.MIN_VALUE + DUPLICATE_DELIVERY_MS, incoming.date) - DUPLICATE_DELIVERY_MS;
        long to = Math.min(Long.MAX_VALUE - DUPLICATE_DELIVERY_MS, incoming.date) + DUPLICATE_DELIVERY_MS;
        int separator = incoming.sig != null && incoming.sig.startsWith("e2:")
            ? incoming.sig.indexOf(':', 3) : -1;
        String legacySig = separator >= 0 ? incoming.sig.substring(3, separator) : null;
        for (List<Transaction> candidates : byDate.subMap(from, true, to, true).values()) {
            for (Transaction old : candidates) {
                if ((old.content != null && old.content.equals(incoming.content))
                        || sameMovement(old, incoming)
                        || (legacySig != null && legacySig.equals(old.sig)
                            && java.util.Objects.equals(old.account, incoming.account))) return true;
            }
        }
        return false;
    }

    private static void indexMovement(Map<String, List<Transaction>> byFamily, Transaction t) {
        if (t.sig != null)
            byFamily.computeIfAbsent(movementFamily(t), ignored -> new ArrayList<>()).add(t);
    }

    private static String movementFamily(Transaction transaction) {
        String family = signatureFamily(transaction.sig);
        if (family == null || !isUnassignedZamin(transaction) || transaction.content == null)
            return family;
        String bodySuffix = "." + transaction.content;
        // Bridge old and new signatures for redeliveries. sameMovement still requires matching
        // content for that bridge; the stored identities and their annotation keys stay distinct.
        return family.endsWith(bodySuffix) ? family.substring(0, family.length() - bodySuffix.length()) : family;
    }

    /** A parse-independent digest of the message text itself (sender + normalized body), unlike
     *  {@link #messageSig} which folds the parsed amount and resulting balance. The same physical
     *  message therefore hashes identically no matter how the parsing rules evolve, which is what lets
     *  a rules update reconcile its re-parsed result with the entry stored under the old rules. */
    static String contentHash(String sender, String body) {
        if (body == null) return null;
        String s = normalizeLetters(digits(body.replace("\u066C", ",").replace("\u060C", ",")))
            .trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) return null;
        try {
            byte[] h = MessageDigest.getInstance("SHA-256")
                .digest((sender + "|" + s).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                int b = h[i] & 0xFF;
                sb.append(Character.forDigit(b >>> 4, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Uniquely identifies a stored transaction for dedup: the message fingerprint when known, or the
     *  legacy bank/date/amount triple for entries written before signatures existed. The account
     *  number is appended to the triple when the entry carried one, so two same-amount, same-moment
     *  movements across two accounts of one bank never collide. */
    static String txIdentityKey(Transaction t) {
        if (t.sig != null) return "s:" + t.sig;
        String base = t.bank + "|" + t.date + "|" + t.amount;
        return t.account == null ? base : base + "|" + t.account;
    }

    /** The composite storage key for a transaction's own bank slot. */
    private static String transactionCompositeKey(Transaction t) {
        return storageKey(t.bank, t.account);
    }

    /** The composite storage key a [bank, sender, body, date] history row belongs to. */
    private static String rowCompositeKey(Object[] row) {
        String bank = (String) row[0];
        SourceEvidence evidence = row.length > 4 ? (SourceEvidence) row[4] : null;
        if (evidence == null) {
            return storageKey(bank, BankRules.extractAccount(bank, ScanMessageBodies.read(row[2])));
        }
        if (evidence.historySlot == null) {
            evidence.historySlot = storageKey(bank, BankRules.extractAccount(bank, evidence.body()));
        }
        return evidence.historySlot;
    }

    /** The legacy no-fingerprint dedup key of a transaction (bank/date/amount, plus account when
     *  stated), mirroring {@link #txIdentityKey}. */
    private static String legacyEntryKey(Transaction t) {
        String base = t.bank + "|" + t.date + "|" + t.amount;
        return t.account == null ? base : base + "|" + t.account;
    }

    static boolean isUnassignedZamin(Transaction t) {
        return t.account == null && "Zamin".equals(t.bank);
    }

    private static boolean matchesStatedMovement(Transaction a, Transaction b) {
        return a.amount == b.amount && a.balance != null && a.balance.equals(b.balance)
            && a.content != null && a.content.equals(b.content);
    }

    /** Applies any product scope before accepting a known sender's stated balance. */
    static long extract(String bank, String raw) {
        return BankRules.acceptsBalance(bank, raw) ? extract(raw) : -1;
    }

    /** The resulting balance a message states, or -1 when it states none. Matching runs over one
     *  letter form (the Arabic yeh and kaf folded onto their Persian counterparts, mirroring the
     *  movement matchers) so a bank that spells "موجودي" either way still reads — and over the
     *  same form for the OTP guard, so a code spelled either way is still refused. */
    static long extract(String raw) {
        return raw == null ? -1 : extractNormalizedBalance(normalizeLetters(raw));
    }

    private static long extractNormalizedBalance(String normalized) {
        if (SmsPatterns.otp.matcher(normalized).find()) return -1;
        return SmsBalanceField.lastBalance(normalized);
    }

    /** Parses a signed transaction amount (in rials) from a bank message, or null if the message does
     *  not describe a completed money movement. The amount is recognized, in order: on a Mofid Hami
     *  deposit or withdrawal line, as a bare signed amount on its own line (Resalat's "-200,000,000"
     *  first line) or followed by "ریال"
     *  (Eghtesad Novin's "-3,100,000ريال" layout) — where an explicit "+"/"-" sign is authoritative
     *  — after the "مبلغ" (amount) label (e.g. Parsian's "مبلغ:500,000-"), after a deposit/withdrawal
     *  label ("واریز:"/"برداشت:", Tejarat), as a "<label>:<amount><sign>" line with a trailing sign
     *  (Melli's "انتقالي:1,000,000-" / "حواله پل:7,700,000+" layout), as a "<label>:<sign><amount>"
     *  line with a leading sign (Maskan's "خريد:-1,500,000" layout), as a bare
     *  number standing next to "ریال" that is not the stated resulting balance (Blu), or as a bare
     *  signed amount alone on its own line with the sign trailing the number (Mehr Iran's
     *  "400,000-" layout). The direction is
     *  taken from the explicit sign, the direction label, or exactly one of the deposit/withdrawal
     *  keywords. Finally the message must also carry the resulting balance — the proof that the
     *  movement settled — so OTP payment prompts or authorization messages are never counted. Returns a
     *  negative value for a withdrawal and a positive one for a deposit. */
    static Long extractTransaction(String raw) {
        if (raw == null) return null;
        String normalized = normalizeLetters(raw);
        return extractNormalizedBalance(normalized) < 0 ? null : extractSettledMovement(normalized);
    }

    /** Reads the explicit amount only after the same normalized text proved a settled balance. */
    private static Long extractSettledMovement(String normalized) {
        String n = SmsBalanceField.withoutBalancesAndLinks(normalized);

        long amount = -1;
        int sign = 0;
        int labelDir = 0;

        // Hami states the total debit on the withdrawal line. The fee line repeats "مبلغ"
        // but only describes a component of that debit.
        if (BankRules.isMofidHamiMessage(n)) {
            Matcher movement = SmsPatterns.mofidHamiMovement.matcher(n);
            if (movement.find()) {
                amount = toLong(movement.group(2));
                if (amount > 0) labelDir = movement.group(1).equals("برداشت") ? -1 : 1;
            }
            if (amount <= 0) n = SmsPatterns.mofidHamiFeeLine.matcher(n).replaceAll("");
        }

        // Sepah prints an unsigned debit on the first line after its bank header.
        Matcher sepahPurchase = SmsPatterns.sepahOnlinePurchase.matcher(n);
        if (amount <= 0 && sepahPurchase.find()) {
            amount = toLong(sepahPurchase.group(1));
            labelDir = -1;
        }

        // A signed amount on its own line is unambiguous. Resolve it before broad "مبلغ" scans:
        // a later explanatory sentence can contain that word and a following date, which must never
        // be mistaken for the movement amount.
        Matcher leadingSigned = SmsPatterns.signedAmount.matcher(n);
        if (amount <= 0 && leadingSigned.find()) {
            sign = leadingSigned.group(1).equals("-") ? -1 : 1;
            amount = toLong(leadingSigned.group(2));
        }

        // A signed "ریال" amount on its own line is equally unambiguous, and is resolved here for
        // the same reason: Eghtesad Novin states its account behind the "برداشت:" label, so the
        // label scan below would otherwise read the account's own leading digits as the amount.
        if (amount <= 0) {
            Matcher leadingSignedRial = SmsPatterns.signedRialAmount.matcher(n);
            if (leadingSignedRial.find()) {
                sign = leadingSignedRial.group(1).equals("-") ? -1 : 1;
                amount = toLong(leadingSignedRial.group(2));
            }
        }

        // 1) Amount following the "مبلغ" label, with an optional explicit sign.
        String g = amount > 0 ? null : lastGroup(SmsPatterns.amountLabel, n);
        if (g != null) {
            String t = g.trim();
            if (t.startsWith("-") || t.endsWith("-")) sign = -1;
            else if (t.startsWith("+") || t.endsWith("+")) sign = 1;
            t = t.replace("+", "").replace("-", "").trim();
            amount = toLong(t);
        }

        // 2) Amount written right after a "واریز:"/"برداشت:" label.
        if (amount <= 0) {
            String d = lastGroup(SmsPatterns.depositLabel, n);
            String w = lastGroup(SmsPatterns.withdrawalLabel, n);
            if (d == null && w != null) {
                amount = toLong(w);
                labelDir = -1;
            } else if (w == null && d != null) {
                amount = toLong(d);
                labelDir = 1;
            }
        }

        // 3) A "<label>:<amount><sign>" line where the sign trails the number (Melli), e.g.
        //    "انتقالي:1,000,000-" or "حواله پل:7,700,000+". The explicit sign decides the direction,
        //    so a label that happens to contain a keyword of the opposite kind ("حواله" is a
        //    withdrawal keyword but is a deposit here) cannot flip it.
        if (amount <= 0) {
            Matcher ml = SmsPatterns.labeledSignedAmount.matcher(n);
            if (ml.find()) {
                amount = toLong(ml.group(2));
                sign = ml.group(3).equals("-") ? -1 : 1;
            }
        }

        // 3b) A label glued directly to a signed amount, as Refah does for purchases and card
        // movements. The explicit sign decides the direction and the allowlisted labels keep the
        // account, balance, date, and time lines out.
        if (amount <= 0) {
            Matcher mg = SmsPatterns.gluedLabeledSignedAmount.matcher(n);
            if (mg.find()) {
                amount = toLong(mg.group(1));
                sign = mg.group(2).equals("-") ? -1 : 1;
            }
        }

        // 3c) A "<label>:<sign><amount>" line where the sign leads the number (Maskan), e.g.
        //    "خريد:-1,500,000" or "انتقال اينترنت:+50,000,000". The explicit sign decides the
        //    direction for the same reason as the trailing-sign shape above, and the required
        //    sign keeps the unsigned balance, account and date lines out.
        if (amount <= 0) {
            Matcher mll = SmsPatterns.leadingLabeledSignedAmount.matcher(n);
            if (mll.find()) {
                amount = toLong(mll.group(3));
                sign = mll.group(2).equals("-") ? -1 : 1;
            }
        }

        // 4) A bare number adjacent to "ریال"; balance fields were removed above.
        if (amount <= 0) {
            Matcher mc = SmsPatterns.rialAmount.matcher(n);
            long best = -1;
            while (mc.find()) best = Math.max(best, toLong(mc.group(1)));
            if (best > 0) amount = best;
        }

        // 5) A bare signed amount at the start of the message (e.g. Resalat's "-200,000,000" first
        //    line, with the resulting balance at the end). The explicit sign is the direction.
        if (amount <= 0) {
            Matcher ms = SmsPatterns.signedAmount.matcher(n);
            if (ms.find()) {
                sign = ms.group(1).equals("-") ? -1 : 1;
                amount = toLong(ms.group(2));
            }
        }

        // 6) A bare signed amount on its own line with a trailing sign, the mirror of Resalat's
        //    leading-sign form (Mehr Iran writes "400,000-" alone, then the resulting balance). The
        //    whole-line shape keeps the unsigned account, date and balance lines out.
        if (amount <= 0) {
            Matcher mbs = SmsPatterns.bareSignedAmount.matcher(n);
            if (mbs.find()) {
                sign = mbs.group(2).equals("-") ? -1 : 1;
                amount = toLong(mbs.group(1));
            }
        }

        if (amount <= 0) return null;

        int direction;
        if (sign != 0) direction = sign;
        else if (labelDir != 0) direction = labelDir;
        else {
            boolean deposit = containsAny(n, SmsPatterns.DEPOSIT_KEYWORDS);
            boolean withdrawal = containsAny(n, SmsPatterns.WITHDRAWAL_KEYWORDS);
            if (deposit == withdrawal) return null;
            direction = deposit ? 1 : -1;
        }
        return direction > 0 ? amount : -amount;
    }

    /** Parses one bank message into a transaction, using {@link #extractTransaction} when the message
     *  can be matched by the amount/direction/sign rules. When those rules cannot extract a movement
     *  but the message still states a resulting balance and carries a movement keyword, the amount is
     *  derived by comparing that balance with the previous one seen for the same bank
     *  (balance-delta = balance − previous balance). The delta fallback keeps history working for
     *  bank message layouts the rules do not know yet, while the movement-keyword and finality guards
     *  keep plain "موجودی …" informational messages and OTP prompts out of history. Returns null when
     *  the message is not a settled money movement. */
    static Transaction parseMovement(String bank, String sender, String body, long date,
                                     boolean hasPrev, long prevBalance) {
        if (body == null || !BankRules.acceptsBalance(bank, body)) return null;
        String normalized = normalizeLetters(body);
        long stated = extractNormalizedBalance(normalized);
        if (stated < 0) return null;
        String account = BankRules.extractAccount(bank, body);
        Long txn = extractSettledMovement(normalized);
        String explicitSignature = txn == null ? null
            : settledMessageSig(sender, account, txn, stated);
        if (txn == null) {
            if ("Zamin".equals(bank) && account == null) return null;
            String n = normalizeLetters(digits(body.replace("\u066C", ",").replace("\u060C", ",")));
            if (!containsAny(n, SmsPatterns.DEPOSIT_KEYWORDS)
                    && !containsAny(n, SmsPatterns.WITHDRAWAL_KEYWORDS)) return null;
            if (!hasPrev) return null;
            long delta = stated - prevBalance;
            if (delta == 0) return null;
            txn = delta;
        }
        // The balance the message reported travels with the movement, so the history can prove a
        // missing message later without ever touching the inbox again (see Residual).
        String content = contentHash(sender, body);
        String signature = explicitSignature == null
            ? movementSig(bank, sender, body, account, date, content)
            : qualifyMovementSig(bank, body, account, date, content, explicitSignature);
        return new Transaction(bank, account, date, txn,
            stated, signature, content);
    }

    /** The last number captured by the given pattern in the string, or null if it matched nothing. */
    private static String lastGroup(Pattern p, String s) {
        Matcher m = p.matcher(s);
        String g = null;
        while (m.find()) g = m.group(1);
        return g;
    }

    private static boolean containsAny(String s, String[] keys) {
        for (String k : keys) if (s.contains(k)) return true;
        return false;
    }

    private static long toLong(String s) {
        try {
            return Long.parseLong(s.replace(",", ""));
        } catch (Exception e) {
            return -1;
        }
    }

    // ============================================================
    // Recent-movements window and balance-chain reconciliation
    // ============================================================

    /** Exact identities and nearest accepted delivery times per clockless signature family.
     *  A full scan can contain years of distinct movements before pruneWindow runs; searching
     *  that entire list per SMS makes even a background refresh quadratic. Only accepted entries
     *  enter this index, so a discarded duplicate never extends the canonical delivery's window. */
    private static final class MovementWindowIndex {
        private final Set<String> signatures = new HashSet<>();
        private final Map<String, DeliveryDates> deliveries = new HashMap<>();

        void add(Reconcile.Entry entry) {
            if (entry.sig == null) return;
            signatures.add(entry.sig);
            if (entry.sig.startsWith("e2:") && entry.sig.contains(":a:")) {
                deliveries.computeIfAbsent(signatureFamily(entry.sig),
                    ignored -> new DeliveryDates(entry.date)).add(entry.date);
            }
        }

        boolean contains(String signature, long date) {
            if (signatures.contains(signature)) return true;
            DeliveryDates dates = deliveries.get(signatureFamily(signature));
            return dates != null && dates.includesNearby(date);
        }
    }

    /** Most fingerprint families have a single accepted arrival and need no ordered set. */
    private static final class DeliveryDates {
        private final long first;
        private java.util.NavigableSet<Long> recurring;

        DeliveryDates(long first) { this.first = first; }

        void add(long date) {
            if (date == first) return;
            if (recurring == null) {
                recurring = new java.util.TreeSet<>();
                recurring.add(first);
            }
            recurring.add(date);
        }

        boolean includesNearby(long date) {
            if (recurring == null) return dateDistance(first, date) <= DUPLICATE_DELIVERY_MS;
            Long before = recurring.floor(date);
            Long after = recurring.ceiling(date);
            // Nearest neighbors are sufficient, and dateDistance avoids overflow at long bounds.
            return (before != null && dateDistance(before, date) <= DUPLICATE_DELIVERY_MS)
                || (after != null && dateDistance(after, date) <= DUPLICATE_DELIVERY_MS);
        }
    }

    /** Adds the movement rows of this scan (messages with a transaction amount and a stated balance)
     *  to the bank's recent-movements window, deduped by message fingerprint, and returns the merged
     *  list. {@code sigSender} is populated with the sender of each newly added movement so balance
     *  selection can keep the originating address. The window fingerprint folds the message's account
     *  number (mirroring the stored transactions'), so a fee and its transfer on one account are placed
     *  correctly against their stored siblings rather than colliding with an equal pair on another
     *  account of the same bank. */
    private static List<Reconcile.Entry> mergedForWindow(List<Reconcile.Entry> window,
            List<Object[]> rows, Map<String, String> sigSender, String bank) {
        List<Reconcile.Entry> merged = new ArrayList<>();
        MovementWindowIndex index = new MovementWindowIndex();
        Set<String> datedPasargad = new HashSet<>();
        if (window != null) {
            merged.addAll(window);
            for (Reconcile.Entry entry : window) {
                index.add(entry);
                if (entry.delivery != null) datedPasargad.add(entry.delivery);
            }
        }
        for (Object[] row : rows) {
            String sender = (String) row[0];
            String body = ScanMessageBodies.read(row[1]);
            if (body == null || !BankRules.acceptsBalance(bank, body)) continue;
            String normalized = normalizeLetters(body);
            long bal = extractNormalizedBalance(normalized);
            if (bal < 0) continue;
            Long txn = extractSettledMovement(normalized);
            if (txn == null) continue;
            long date = (Long) row[2];
            String account = bank == null ? null : BankRules.extractAccount(bank, body);
            String content = account == null && "Zamin".equals(bank) ? contentHash(sender, body) : null;
            String sig = qualifyMovementSig(bank, body, account, date, content,
                settledMessageSig(sender, account, txn, bal));
            if (sig == null || index.contains(sig, date)) continue;
            String delivery = "Pasargad".equals(bank) && account != null && sig.contains(":d:")
                ? date + "|" + contentHash("", body) : null;
            if (delivery != null && !datedPasargad.add(delivery)) continue;
            if (sigSender != null) sigSender.put(sig, sender);
            Reconcile.Entry entry = new Reconcile.Entry(date, txn, bal, sig, delivery);
            merged.add(entry);
            index.add(entry);
        }
        return merged;
    }

    /** Rebinds history-scan rows [bank, sender, body, date] into the [sender, body, date] layout the
     *  window merger consumes. */
    private static List<Object[]> senderBodyDate(List<Object[]> rows) {
        List<Object[]> out = new ArrayList<>(rows.size());
        for (Object[] r : rows) out.add(new Object[]{r[1], r[2], r[3]});
        return out;
    }

    private static List<Reconcile.Entry> mergedForWindow(List<Reconcile.Entry> window,
            List<Object[]> rows) {
        return mergedForWindow(window, rows, null, null);
    }

    /** Returns the concatenation of the unique, per-cluster balance chains for a bank's movements,
     *  in chronological order, or {@code null} when no cluster of two or more movements is uniquely
     *  orderable (in which case arrival order remains authoritative). */
    private static List<Reconcile.Entry> reconcile(List<Reconcile.Entry> merged) {
        merged.sort((a, b) -> Long.compare(a.date, b.date));
        List<Reconcile.Entry> chain = null;
        int start = 0;
        for (int end = 1; end <= merged.size(); end++) {
            // Preserve the true boundaries: Reconcile rejects an oversized contiguous cluster.
            if (end < merged.size()
                    && merged.get(end).date - merged.get(end - 1).date <= RECENT_WINDOW_MS) continue;
            List<Reconcile.Entry> ordered = Reconcile.order(merged.subList(start, end));
            if (ordered != null) {
                if (chain == null) chain = new ArrayList<>();
                chain.addAll(ordered);
            }
            start = end;
        }
        return chain;
    }

    /** Copies only the recent tail of the movement list already ordered by {@link #reconcile}. */
    private static List<Reconcile.Entry> pruneSortedWindow(List<Reconcile.Entry> list) {
        if (list.isEmpty()) return new ArrayList<>();
        int end = list.size();
        long cutoff = Math.max(0, list.get(end - 1).date) - RECENT_WINDOW_MS;
        int start = end;
        int limit = Math.max(0, end - MAX_RECENT_ENTRIES);
        while (start > limit && list.get(start - 1).date >= cutoff) start--;
        return new ArrayList<>(list.subList(start, end));
    }

    /** The most recent row of a bank: the one with the latest time we can believe for it, which is
     *  the time the bank stated where it stated a usable one and the delivery time where it did not.
     *  Read by delivery instead, a message that arrived last would always win, and a delayed
     *  statement about a past day would overwrite the balance that came after it. */
    private static Object[] newestRow(List<Object[]> rows) {
        Object[] best = null;
        for (Object[] r : rows) {
            if (best == null || (Long) r[2] > (Long) best[2]) best = r;
        }
        return best;
    }

    /** Whether the given message is a money movement whose fingerprint belongs to a reconciled chain.
     *  When it is, the chain's own order is authoritative over the arrival order. The signature is
     *  qualified with the message's account number, mirroring what {@link #mergedForWindow} persisted
     *  (and what {@link #scanSms} grouped the row under), so a bank that states account numbers in its
     *  messages is chain-matched correctly instead of falling back to arrival order. */
    private static boolean isChainMovement(List<Reconcile.Entry> chain, String bank,
            String sender, String body, long date) {
        if (body == null || extractTransaction(body) == null) return false;
        String sig = movementSig(bank, sender, body, BankRules.extractAccount(bank, body), date);
        if (sig == null) return false;
        String delivery = "Pasargad".equals(bank) && sig.contains(":d:")
            ? date + "|" + contentHash("", body) : null;
        for (Reconcile.Entry en : chain)
            if (sameMovementSig(sig, date, en.sig, en.date)
                    || (delivery != null && delivery.equals(en.delivery))) return true;
        return false;
    }

    /** Reorders the date-sorted scan rows so that adjacent same-bank-account movements known to a
     *  unique chain appear in its true order. Only adjacent same-slot rows are ever swapped, so
     *  unrelated messages (other banks/accounts, balance-only snapshots) keep their current relative
     *  positions. */
    private static List<Object[]> reorderByChains(List<Object[]> rows,
            Map<String, Map<String, Integer>> posByKey) {
        if (posByKey.isEmpty() || rows.size() < 2) return rows;
        List<Object[]> out = new ArrayList<>(rows);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i + 1 < out.size(); i++) {
                Object[] a = out.get(i);
                Object[] b = out.get(i + 1);
                if (!rowCompositeKey(a).equals(rowCompositeKey(b))) continue;
                Map<String, Integer> pos = posByKey.get(rowCompositeKey(a));
                if (pos == null) continue;
                Integer pa = chainPosOfRow(pos, a);
                Integer pb = chainPosOfRow(pos, b);
                if (pa == null || pb == null || pa <= pb) continue;
                out.set(i, b);
                out.set(i + 1, a);
                changed = true;
            }
        }
        return out;
    }

    /** The chain position of a scan row (bank, sender, body, date), or null when the row is not a
     *  movement recognized by the chain. */
    private static Integer chainPosOfRow(Map<String, Integer> pos, Object[] row) {
        String body = ScanMessageBodies.read(row[2]);
        if (body == null || extractTransaction(body) == null) return null;
        String bank = (String) row[0];
        long date = (Long) row[3];
        String sig = movementSig(bank, (String) row[1], body, BankRules.extractAccount(bank, body), date);
        if (sig == null) return null;
        Integer exact = pos.get(sig);
        if (exact != null) return exact;
        for (Map.Entry<String, Integer> entry : pos.entrySet()) {
            String candidate = entry.getKey();
            if (!candidate.startsWith("e2:")) continue;
            try {
                long candidateDate = Long.parseLong(candidate.substring(candidate.lastIndexOf(':') + 1));
                if (sameMovementSig(sig, date, candidate, candidateDate)) return entry.getValue();
            } catch (NumberFormatException ignored) { /* old/crafted signatures do not chain */ }
        }
        return null;
    }

    /** Whether any entry of a bank-account slot's reconciled chain was already saved to the stored
     *  history, which is the signature of a split scan (part of a reversal pair committed earlier). */
    private static boolean hasStoredChainMember(List<Transaction> stored, String key,
            List<Reconcile.Entry> chain) {
        for (Reconcile.Entry e : chain) {
            if (e.sig == null) continue;
            for (Transaction t : stored) {
                if (t.sig != null && t.sig.equals(e.sig) && transactionCompositeKey(t).equals(key)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Places the freshly scanned chain members of a bank-account slot into the stored history at the
     *  position their already-stored siblings dictate (newest first), instead of appending on top.
     *  This keeps a fee that arrives in a later scan below the transfer it belongs to. */
    private static void placeReconciled(List<Transaction> stored, String key,
            List<Reconcile.Entry> chain, Map<String, Transaction> freshBySig) {
        for (int k = chain.size() - 1; k >= 0; k--) {
            Reconcile.Entry e = chain.get(k);
            Transaction tx = freshBySig.get(e.sig);
            if (tx == null) continue;
            boolean dup = false;
            for (Transaction t : stored) {
                if (t.sig != null && t.sig.equals(e.sig)) { dup = true; break; }
            }
            if (dup) continue;
            stored.add(chainInsertIndex(stored, key, chain, k), tx);
        }
    }

    /** Whether any freshly scanned transaction of the bank is NOT part of the reconciled chain, i.e.
     *  whether a movement after (or outside) the chain was recorded in this scan. */
    private static boolean hasFreshOutsideChain(List<Transaction> txs, List<Reconcile.Entry> chain) {
        for (Transaction t : txs) {
            boolean inChain = false;
            if (t.sig != null) {
                for (Reconcile.Entry c : chain) {
                    if (c.sig != null && c.sig.equals(t.sig)) { inChain = true; break; }
                }
            }
            if (!inChain) return true;
        }
        return false;
    }

    /** The stored-history index at which chain entry {@code k} (0 = oldest) must be inserted so the
     *  bank-account slot's chain reads newest-first: after its newest already-stored sibling, or
     *  before its oldest already-stored sibling, or at the top when it has none. */
    private static int chainInsertIndex(List<Transaction> stored, String key,
            List<Reconcile.Entry> chain, int k) {
        int maxNewer = -1;
        int minOlder = Integer.MAX_VALUE;
        for (int i = 0; i < stored.size(); i++) {
            Transaction t = stored.get(i);
            if (t.sig == null || !transactionCompositeKey(t).equals(key)) continue;
            for (int p = 0; p < chain.size(); p++) {
                Reconcile.Entry ce = chain.get(p);
                if (ce.sig != null && ce.sig.equals(t.sig)) {
                    if (p > k) maxNewer = Math.max(maxNewer, i);
                    else if (p < k) minOlder = Math.min(minOlder, i);
                    break;
                }
            }
        }
        if (maxNewer != -1) return maxNewer + 1;
        if (minOlder != Integer.MAX_VALUE) return minOlder;
        return 0;
    }

    /** On a full re-scan, bubbles adjacent same-slot stored entries (bank + account) that a reversed
     *  arrival order previously saved back-to-front into their true chain order. Entries that are
     *  adjacent and both known to a unique chain are the only ones moved, mirroring
     *  {@link #reorderByChains}. */
    private static void reorderStoredByChains(List<Transaction> stored,
            Map<String, Map<String, Integer>> posByKey) {
        if (posByKey.isEmpty() || stored.size() < 2) return;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i + 1 < stored.size(); i++) {
                Transaction a = stored.get(i);
                Transaction b = stored.get(i + 1);
                if (a.bank == null || !transactionCompositeKey(a).equals(transactionCompositeKey(b))) {
                    continue;
                }
                Map<String, Integer> pos = posByKey.get(transactionCompositeKey(a));
                if (pos == null) continue;
                Integer pa = a.sig != null ? pos.get(a.sig) : null;
                Integer pb = b.sig != null ? pos.get(b.sig) : null;
                if (pa == null || pb == null || pa >= pb) continue;
                stored.set(i, b);
                stored.set(i + 1, a);
                changed = true;
            }
        }
    }

    private static boolean windowNeedsMigration(Context context) {
        try {
            String raw = DataGeneration.dataPrefs(context).getString(KEY_RECENT_MOVEMENTS, null);
            return raw != null && raw.startsWith("{");
        } catch (ClassCastException wrongType) {
            // Keep the existing loader's recovery for an unusable preference.
            return true;
        }
    }

    /** An empty rebuild preserves legacy cache contents exactly, including any dated seeds. */
    private static boolean encryptLegacyScanCache(Context context, String key) {
        ScanFailure.at(KEY_RECENT_MOVEMENTS.equals(key)
            ? Operation.ENCRYPT_LEGACY_MOVEMENTS : Operation.ENCRYPT_LEGACY_SEEDS);
        try {
            SharedPreferences data = DataGeneration.dataPrefs(context);
            String raw = data.getString(key, null);
            return raw == null || !raw.startsWith("{")
                || data.edit().putString(key, encrypt(raw)).commit();
        } catch (ClassCastException wrongType) {
            // A non-text cache has no plaintext financial record to migrate.
            return true;
        } catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, "Legacy scan cache could not be encrypted");
            return false;
        }
    }

    /** Loads the persisted recent-movements window, keyed by bank. */
    private static Map<String, List<Reconcile.Entry>> loadRecentMovements(Context context) {
        Map<String, List<Reconcile.Entry>> map = new HashMap<>();
        try {
            String raw = DataGeneration.dataPrefs(context).getString(KEY_RECENT_MOVEMENTS, null);
            if (raw == null) return map;
            boolean legacy = raw.indexOf('{') == 0;
            String json = legacy ? raw : decrypt(raw);
            JSONObject obj = new JSONObject(json);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String bank = it.next();
                JSONArray arr = obj.optJSONArray(bank);
                List<Reconcile.Entry> list = new ArrayList<>();
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject e = arr.getJSONObject(i);
                        list.add(new Reconcile.Entry(e.getLong("d"), e.getLong("a"), e.getLong("b"),
                            e.isNull("s") ? null : e.optString("s", null), e.optString("delivery", null)));
                    }
                }
                map.put(bank, list);
            }
            if (legacy) saveRecentMovements(context, map);
        } catch (Exception e) {
            Log.w(TAG, "loadRecentMovements failed", e);
        }
        return map;
    }

    /** Persists the recent-movements window, encrypted like the rest of the data store. */
    private static boolean saveRecentMovements(Context context, Map<String, List<Reconcile.Entry>> map) {
        try {
            ScanFailure.at(Operation.SAVE_RECENT_MOVEMENTS);
            if (map.isEmpty()) {
                return DataGeneration.dataPrefs(context).edit()
                    .remove(KEY_RECENT_MOVEMENTS).commit();
            }
            JSONObject obj = new JSONObject();
            for (Map.Entry<String, List<Reconcile.Entry>> e : map.entrySet()) {
                JSONArray arr = new JSONArray();
                for (Reconcile.Entry en : e.getValue()) {
                    JSONObject je = new JSONObject().put("d", en.date).put("a", en.amount).put("b", en.balance);
                    je.put("s", en.sig != null ? en.sig : JSONObject.NULL);
                    if (en.delivery != null) je.put("delivery", en.delivery);
                    arr.put(je);
                }
                obj.put(e.getKey(), arr);
            }
            return DataGeneration.dataPrefs(context).edit()
                .putString(KEY_RECENT_MOVEMENTS, encrypt(obj.toString())).commit();
        } catch (Exception e) {
            ScanFailure.caught(e);
            Log.w(TAG, "saveRecentMovements failed", e);
            return false;
        }
    }

    /** The last stated balance per bank, persisted so an incremental scan can delta the first new
     *  message against it instead of the very first message in the scan window. */
    private static Map<String, Long> loadLastBalances(Context context) {
        Map<String, Long> map = new HashMap<>();
        try {
            String raw = DataGeneration.dataPrefs(context).getString(KEY_HISTORY_LAST_BALANCE, null);
            if (raw == null) return map;
            boolean legacy = raw.indexOf('{') == 0;
            String json = legacy ? raw : decrypt(raw);
            JSONObject obj = new JSONObject(json);
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String b = it.next();
                JSONObject entry = obj.optJSONObject(b);
                map.put(b, entry == null ? obj.getLong(b) : entry.getLong("b"));
            }
            if (legacy) encryptLegacyScanCache(context, KEY_HISTORY_LAST_BALANCE);
        } catch (Exception e) {
            Log.w(TAG, "loadLastBalances failed", e);
        }
        return map;
    }

    private static Map<String, Long> loadLastBalanceDates(Context context) {
        Map<String, Long> dates = new HashMap<>();
        try {
            String raw = DataGeneration.dataPrefs(context).getString(KEY_HISTORY_LAST_BALANCE, null);
            if (raw == null) return dates;
            JSONObject object = new JSONObject(raw.startsWith("{") ? raw : decrypt(raw));
            Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                JSONObject entry = object.optJSONObject(key);
                if (entry != null && entry.has("d")) dates.put(key, entry.getLong("d"));
            }
        } catch (Exception e) { Log.w(TAG, "loadLastBalanceDates failed", e); }
        return dates;
    }

    private static boolean saveLastBalances(Context context, Map<String, Long> map,
            Map<String, Long> dates) {
        try {
            JSONObject obj = new JSONObject();
            ScanFailure.at(Operation.HISTORY_SAVE_SEEDS);
            for (Map.Entry<String, Long> e : map.entrySet()) {
                Long date = dates.get(e.getKey());
                obj.put(e.getKey(), date == null ? e.getValue().longValue()
                    : new JSONObject().put("b", e.getValue().longValue()).put("d", date));
            }
            if (map.isEmpty()) {
                return DataGeneration.dataPrefs(context).edit()
                    .remove(KEY_HISTORY_LAST_BALANCE).commit();
            }
            return DataGeneration.dataPrefs(context).edit()
                .putString(KEY_HISTORY_LAST_BALANCE, encrypt(obj.toString())).commit();
        } catch (Exception ex) {
            ScanFailure.caught(ex);
            Log.w(TAG, "saveLastBalances failed", ex);
            return false;
        }
    }

    /** Folds the two letter forms Persian text arrives in onto one: the Arabic yeh and kaf onto their
     *  Persian counterparts, so a word the sender spelled either way is the same word to every matcher
     *  and caption table in the app. */
    static String normalizeLetters(String s) {
        return TextNormalizer.normalize(s);
    }

    static String digits(String s) {
        return Digits.ascii(s);
    }

    /** Formats a rial amount as toman using the app language (Persian digits for Persian). */
    static String toman(Context context, long n) {
        return CurrencyHelper.display(context, n / 10);
    }
}
