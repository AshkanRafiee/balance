package com.ashkanrafiee.balance;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.util.Base64;
import android.util.JsonReader;
import android.util.JsonToken;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.CipherInputStream;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Strict, bounded-memory restore for the authenticated framed backup format.
 *
 * <p>The authenticated stream is consumed into a disposable SQLite database. Every staged value is
 * encrypted with a fresh row codec; the database contains only ordering columns and keyed indexes.
 * The database is committed only after the JSON document and the authenticated footer have both
 * been consumed. A separate {@link DataGeneration.Stage} receives the merge and is published only
 * after every store operation succeeds.
 */
final class BackupV2Restore {
    private static final int BALANCE = 1;
    private static final int TRANSACTION = 2;
    private static final int NOTES = 3;
    private static final int REASONS = 4;
    private static final int CHANNELS = 5;
    private static final int TAGS = 6;
    private static final int MERCHANTS = 7;

    private static final int SOURCE = 8;
    private static final int RESIDUAL_NOTE_PROVENANCE = 9;
    private static final int CASH = 10;
    private static final int TRANSFER_DECISION = 11;
    private static final String CASH_METADATA_PREFIX = "s:" + CashStore.SIGNATURE_PREFIX;

    private static final int SECTION_SCHEMA = 1;
    private static final int SECTION_BALANCES = 1 << 1;
    private static final int SECTION_TRANSACTIONS = 1 << 2;
    private static final int SECTION_METADATA = 1 << 3;
    private static final int SECTION_COMMITMENTS = 1 << 4;
    private static final int SECTION_SOURCES = 1 << 5;
    /** Tombstones of explicitly deleted commitments. Optional like sources: backups written
     *  before deletions were recorded carry no such section. */
    private static final int SECTION_COMMITMENT_DELETIONS = 1 << 6;
    /** Numeric producer metadata; optional for framed backups written before version metadata. */
    private static final int SECTION_APP_VERSION = 1 << 7;
    /** Optional note context added without changing the framed schema or older backup requirements. */
    private static final int SECTION_RESIDUAL_NOTE_PROVENANCE = 1 << 8;
    private static final int SECTION_CASH = 1 << 9;
    private static final int ALL_SECTIONS = SECTION_SCHEMA | SECTION_BALANCES
        | SECTION_TRANSACTIONS | SECTION_METADATA | SECTION_COMMITMENTS;

    private static final int COMMITMENT_ID = 1;
    private static final int COMMITMENT_NAME = 1 << 1;
    private static final int COMMITMENT_AMOUNT = 1 << 2;
    private static final int COMMITMENT_FREQUENCY = 1 << 3;
    private static final int COMMITMENT_START = 1 << 4;
    private static final int COMMITMENT_END = 1 << 5;
    private static final int COMMITMENT_DONE = 1 << 6;
    private static final int COMMITMENT_PAID_THROUGH = 1 << 7;
    private static final int COMMITMENT_REMIND = 1 << 8;
    private static final int COMMITMENT_REMIND_BEFORE = 1 << 9;
    private static final int COMMITMENT_PAID = 1 << 10;
    private static final int COMMITMENT_UNPAID = 1 << 11;
    private static final int COMMITMENT_SCHEDULE = 1 << 12;
    private static final int COMMITMENT_OCCURRENCE_AMOUNTS = 1 << 13;

    private static final int TRANSACTION_BANK = 1;
    private static final int TRANSACTION_DATE = 1 << 1;
    private static final int TRANSACTION_AMOUNT = 1 << 2;
    private static final int TRANSACTION_ACCOUNT = 1 << 3;
    private static final int TRANSACTION_BALANCE = 1 << 4;
    private static final int TRANSACTION_SIG = 1 << 5;
    private static final int TRANSACTION_CONTENT = 1 << 6;

    private static final String DB_PREFIX = "balance_backup_stage_";
    private static final String INDEX_DOMAIN = "backup-stage-index";

    private static final byte[] LEGACY_MAGIC = {
        'B', 'A', 'L', 'N', 'C', 'E', 'B', 'K'
    };
    private static final int LEGACY_FORMAT_VERSION = 1;
    private static final String LEGACY_KDF = "PBKDF2WithHmacSHA256";
    private static final String LEGACY_CIPHER = "AES/GCM/NoPadding";
    private static final int LEGACY_IV_BYTES = 12;
    private static final int LEGACY_TAG_BYTES = 16;
    private static final int LEGACY_MAX_HEADER_BYTES = 4 * 1024 * 1024;
    private static final int LEGACY_MAX_ITERATIONS = 6_000_000;
    private static final int LEGACY_MAX_SALT_BYTES = 256;
    private static final byte[] PLAINTEXT_STAGE_MAGIC = {
        'B', 'A', 'L', 'S', 'T', 'G', '0', '1'
    };
    private static final int PLAINTEXT_STAGE_IV_BYTES = 12;

    private static volatile DataGeneration.PublishHook publishHookForTests;

    private BackupV2Restore() {}

    static void setPublishHookForTests(DataGeneration.PublishHook hook) {
        publishHookForTests = hook;
    }

    static BackupManager.RestoreResult restore(Context context, Uri uri, String password)
            throws Exception {
        return restore(context, uri, password, null);
    }

    /** Same as {@link #restore(Context, Uri, String)} with advisory progress. */
    static BackupManager.RestoreResult restore(Context context, Uri uri, String password,
            WorkProgress progress) throws Exception {
        return restore(context, uri, password, progress, BackupManager.allSections());
    }

    /** Same with a section selection; unselected local data is left untouched. */
    static BackupManager.RestoreResult restore(Context context, Uri uri, String password,
            WorkProgress progress, java.util.Set<BackupManager.Section> selection)
            throws Exception {
        return restore(context, uri, password, progress, selection, false);
    }

    /**
     * Same with a deletion policy. When {@code includeDeleted} is false (the default),
     * explicitly deleted commitments stay deleted; when true, the restore brings them back
     * and forgets their tombstones.
     */
    static BackupManager.RestoreResult restore(Context context, Uri uri, String password,
            WorkProgress progress, java.util.Set<BackupManager.Section> selection,
            boolean includeDeleted) throws Exception {
        if (password == null) throw new IllegalArgumentException("password");

        Context application = context.getApplicationContext();
        if (application == null) application = context;
        char[] chars = password.toCharArray();
        InputStage input = null;
        try {
            if (progress != null) progress.stage(R.string.backup_progress_restoring);
            input = new InputStage(application);
            readAuthenticated(application, uri, chars, input);
            input.commitInput();

            final BackupManager.RestoreResult result;
            synchronized (BalanceData.class) {
                // DataGeneration copies the committed local selection into an isolated generation.
                // No BalanceData, transaction, metadata or commitment write below may use the live
                // context. Stage.publish() is the only operation that makes the merge visible.
                try (DataGeneration.Stage generation = DataGeneration.beginStage(application)) {
                    generation.setPublishHookForTests(publishHookForTests);
                    if (progress != null) progress.stage(R.string.backup_stage_merging);
                    result = apply(generation.context(), input, selection, includeDeleted);
                    generation.publish();
                }
            }
            // Alarm scheduling is an external side effect, not durable application data. It is done
            // only after the selected generation has been published successfully.
            CommitmentReminders.scheduleAll(application);
            return result;
        } catch (BackupFrames.InvalidBackupException e) {
            // Authentication, a missing footer, a damaged late frame and physical trailing bytes all
            // have the same user-facing meaning. The disposable input stage is never published.
            throw new BackupManager.BackupException(R.string.backup_error_password);
        } finally {
            if (input != null) input.close();
            Arrays.fill(chars, '\0');
        }
    }

    /**
     * Imports the original AES-GCM backup formats 1 through 7. The old ciphertext is consumed in
     * bounded chunks. Plaintext is first written to an encrypted disposable file and is not parsed
     * until the old GCM tag has been authenticated; parsing then feeds the same encrypted row stage
     * and generation publisher used by framed restore.
     */
    static BackupManager.RestoreResult restoreLegacy(Context context, Uri uri, String password)
            throws Exception {
        return restoreLegacy(context, uri, password, null);
    }

    /** Same as {@link #restoreLegacy(Context, Uri, String)} with advisory progress. */
    static BackupManager.RestoreResult restoreLegacy(Context context, Uri uri, String password,
            WorkProgress progress) throws Exception {
        return restoreLegacy(context, uri, password, progress, BackupManager.allSections());
    }

    /** Same with a section selection; unselected local data is left untouched. */
    static BackupManager.RestoreResult restoreLegacy(Context context, Uri uri, String password,
            WorkProgress progress, java.util.Set<BackupManager.Section> selection)
            throws Exception {
        return restoreLegacy(context, uri, password, progress, selection, false);
    }

    /** Same with a deletion policy; see {@link #restore} for {@code includeDeleted}. */
    static BackupManager.RestoreResult restoreLegacy(Context context, Uri uri, String password,
            WorkProgress progress, java.util.Set<BackupManager.Section> selection,
            boolean includeDeleted) throws Exception {
        if (password == null) throw new IllegalArgumentException("password");
        Context application = context.getApplicationContext();
        if (application == null) application = context;
        char[] chars = password.toCharArray();
        byte[] stageKey = randomBytes(32);
        byte[] stageIv = randomBytes(PLAINTEXT_STAGE_IV_BYTES);
        File plaintext = File.createTempFile("balance-legacy-", ".stage", application.getCacheDir());
        InputStage input = null;
        try {
            if (progress != null) progress.stage(R.string.backup_progress_restoring);
            decryptLegacy(application, uri, chars, plaintext, stageKey, stageIv);
            input = new InputStage(application);
            try (InputStream staged = openPlaintextStage(plaintext, stageKey, stageIv);
                    InputStreamReader reader = new InputStreamReader(staged,
                        StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT));
                    JsonReader json = new JsonReader(reader)) {
                json.setLenient(false);
                parseLegacyPayload(json, input);
                if (json.peek() != JsonToken.END_DOCUMENT)
                    throw invalid("trailing legacy payload");
            }
            input.commitInput();

            BackupManager.RestoreResult result;
            synchronized (BalanceData.class) {
                try (DataGeneration.Stage generation = DataGeneration.beginStage(application)) {
                    generation.setPublishHookForTests(publishHookForTests);
                    if (progress != null) progress.stage(R.string.backup_stage_merging);
                    result = apply(generation.context(), input, selection, includeDeleted);
                    generation.publish();
                }
            }
            CommitmentReminders.scheduleAll(application);
            return result;
        } finally {
            if (input != null) input.close();
            plaintext.delete();
            Arrays.fill(chars, '\0');
            Arrays.fill(stageKey, (byte) 0);
            Arrays.fill(stageIv, (byte) 0);
        }
    }

    private static void decryptLegacy(Context context, Uri uri, char[] password, File target,
            byte[] stageKey, byte[] stageIv) throws Exception {
        try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new Exception("null input stream");
            byte[] magic = new byte[LEGACY_MAGIC.length];
            if (!readFully(raw, magic)) throw new BackupManager.BackupException(
                R.string.backup_error_not_backup);
            if (!Arrays.equals(magic, LEGACY_MAGIC))
                throw new BackupManager.BackupException(R.string.backup_error_not_backup);

            int version = readUnsignedByte(raw);
            if (version < 0) throw new BackupManager.BackupException(
                R.string.backup_error_not_backup);
            if (version != LEGACY_FORMAT_VERSION)
                throw new BackupManager.BackupException(R.string.backup_error_unsupported);
            byte[] length = new byte[4];
            if (!readFully(raw, length)) throw new BackupManager.BackupException(
                R.string.backup_error_not_backup);
            int headerLength = fromIntBytes(length, 0);
            if (headerLength <= 0 || headerLength > LEGACY_MAX_HEADER_BYTES)
                throw new BackupManager.BackupException(R.string.backup_error_not_backup);
            byte[] headerBytes = new byte[headerLength];
            if (!readFully(raw, headerBytes)) throw new BackupManager.BackupException(
                R.string.backup_error_not_backup);

            JSONObject header;
            try {
                header = new JSONObject(new String(headerBytes, StandardCharsets.UTF_8));
            } catch (Throwable failure) {
                throw new BackupManager.BackupException(R.string.backup_error_not_backup);
            }
            // The format marker is authenticated as part of the header AAD: it is checked only
            // after the GCM tag verifies, so a tampered header reports an authentication failure
            // while a genuinely newer (validly encrypted) format reports unsupported.

            String kdfAlgorithm;
            int iterations;
            byte[] salt;
            int keyBits;
            String cipherAlgorithm;
            byte[] iv;
            int tagBits;
            try {
                JSONObject kdf = header.getJSONObject("kdf");
                kdfAlgorithm = kdf.getString("algorithm");
                iterations = kdf.getInt("iterations");
                salt = Base64.decode(kdf.getString("salt"), Base64.NO_WRAP);
                keyBits = kdf.optInt("keyBits", 256);
                JSONObject cipher = header.getJSONObject("cipher");
                cipherAlgorithm = cipher.getString("algorithm");
                iv = Base64.decode(cipher.getString("iv"), Base64.NO_WRAP);
                tagBits = cipher.getInt("tagBits");
            } catch (Exception failure) {
                throw new BackupManager.BackupException(R.string.backup_error_not_backup);
            }
            if (!LEGACY_KDF.equals(kdfAlgorithm) || !LEGACY_CIPHER.equals(cipherAlgorithm))
                throw new BackupManager.BackupException(R.string.backup_error_unsupported);
            if (iterations <= 0 || iterations > LEGACY_MAX_ITERATIONS || keyBits != 256
                    || tagBits != 128 || iv.length != LEGACY_IV_BYTES || salt.length == 0
                    || salt.length > LEGACY_MAX_SALT_BYTES) {
                throw new BackupManager.BackupException(R.string.backup_error_unsupported);
            }

            SecretKey oldKey = deriveLegacyKey(password, salt, iterations, keyBits);
            Cipher oldCipher = Cipher.getInstance(LEGACY_CIPHER);
            oldCipher.init(Cipher.DECRYPT_MODE, oldKey, new GCMParameterSpec(tagBits, iv));
            oldCipher.updateAAD(headerBytes);

            Cipher stageCipher = Cipher.getInstance(LEGACY_CIPHER);
            stageCipher.init(Cipher.ENCRYPT_MODE,
                new SecretKeySpec(stageKey, "AES"), new GCMParameterSpec(128, stageIv));
            try (FileOutputStream output = new FileOutputStream(target)) {
                output.write(PLAINTEXT_STAGE_MAGIC);
                output.write(stageIv);
                byte[] input = new byte[16 * 1024];
                byte[] tail = new byte[LEGACY_TAG_BYTES];
                int tailLength = 0;
                int count;
                while ((count = raw.read(input)) != -1) {
                    if (count == 0) continue;
                    byte[] combined = new byte[tailLength + count];
                    System.arraycopy(tail, 0, combined, 0, tailLength);
                    System.arraycopy(input, 0, combined, tailLength, count);
                    int ciphertextLength = combined.length - LEGACY_TAG_BYTES;
                    if (ciphertextLength > 0) {
                        writeStageBytes(output, stageCipher,
                            oldCipher.update(combined, 0, ciphertextLength));
                    }
                    tailLength = Math.min(LEGACY_TAG_BYTES, combined.length);
                    System.arraycopy(combined, combined.length - tailLength, tail, 0, tailLength);
                }
                if (tailLength != LEGACY_TAG_BYTES)
                    throw new javax.crypto.AEADBadTagException("legacy ciphertext is truncated");
                writeStageBytes(output, stageCipher, oldCipher.doFinal(tail, 0, tailLength));
                if (header.optInt("format", -1) != LEGACY_FORMAT_VERSION)
                    throw new BackupManager.BackupException(R.string.backup_error_unsupported);
                validateLegacyProducerVersion(context, header);
                byte[] stageTag = stageCipher.doFinal();
                if (stageTag != null && stageTag.length != 0) output.write(stageTag);
                output.getFD().sync();
            } catch (javax.crypto.AEADBadTagException failure) {
                throw new BackupManager.BackupException(R.string.backup_error_password);
            } catch (javax.crypto.BadPaddingException failure) {
                throw new BackupManager.BackupException(R.string.backup_error_password);
            }
        }
    }

    private static InputStream openPlaintextStage(File file, byte[] key, byte[] iv)
            throws Exception {
        FileInputStream input = new FileInputStream(file);
        try {
            byte[] magic = new byte[PLAINTEXT_STAGE_MAGIC.length];
            if (!readFully(input, magic) || !Arrays.equals(magic, PLAINTEXT_STAGE_MAGIC))
                throw new Exception("invalid plaintext stage");
            byte[] storedIv = new byte[PLAINTEXT_STAGE_IV_BYTES];
            if (!readFully(input, storedIv) || !Arrays.equals(storedIv, iv))
                throw new Exception("invalid plaintext stage iv");
            Cipher cipher = Cipher.getInstance(LEGACY_CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, storedIv));
            return new CipherInputStream(input, cipher);
        } catch (Exception failure) {
            input.close();
            throw failure;
        }
    }

    private static void writeStageBytes(OutputStream output, Cipher cipher, byte[] bytes)
            throws Exception {
        if (bytes == null || bytes.length == 0) return;
        byte[] encrypted = cipher.update(bytes);
        if (encrypted != null && encrypted.length != 0) output.write(encrypted);
    }

    private static SecretKey deriveLegacyKey(char[] password, byte[] salt, int iterations,
            int keyBits) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyBits);
        SecretKeyFactory factory = SecretKeyFactory.getInstance(LEGACY_KDF);
        return new SecretKeySpec(factory.generateSecret(spec).getEncoded(), "AES");
    }

    private static int readUnsignedByte(InputStream input) throws Exception {
        return input.read();
    }

    private static boolean readFully(InputStream input, byte[] destination) throws Exception {
        int offset = 0;
        while (offset < destination.length) {
            int count = input.read(destination, offset, destination.length - offset);
            if (count < 0) return false;
            if (count == 0) continue;
            offset += count;
        }
        return true;
    }

    private static byte[] randomBytes(int count) {
        byte[] bytes = new byte[count];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    private static int fromIntBytes(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24) | ((bytes[offset + 1] & 0xFF) << 16)
            | ((bytes[offset + 2] & 0xFF) << 8) | (bytes[offset + 3] & 0xFF);
    }

    private static void readAuthenticated(Context context, Uri uri, char[] password, InputStage stage)
            throws Exception {
        try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new Exception("null input stream");
            try (BackupFrames.AuthenticatedInputStream authenticated =
                         BackupFrames.openInputStream(raw, password);
                    InputStreamReader utf8 = new InputStreamReader(authenticated,
                         StandardCharsets.UTF_8.newDecoder()
                             .onMalformedInput(CodingErrorAction.REPORT)
                             .onUnmappableCharacter(CodingErrorAction.REPORT));
                    FramedPayloadReader reader = new FramedPayloadReader(utf8);
                    JsonReader json = new JsonReader(reader)) {
                json.setLenient(false);
                parsePayload(context, json, reader, stage);

                // Parsing an object is not enough. JsonReader must observe END_DOCUMENT so it reads
                // through all plaintext, and the frame reader must then authenticate the footer and
                // verify physical EOF. A valid JSON prefix is never sufficient.
                if (json.peek() != JsonToken.END_DOCUMENT)
                    throw new Exception("trailing JSON in backup");
                authenticated.finish();
            }
        }
    }

    private static void parseLegacyPayload(JsonReader json, InputStage stage) throws Exception {
        int seen = 0;
        int format = -1;
        json.beginObject();
        while (json.hasNext()) {
            String name = json.nextName();
            int bit;
            switch (name) {
                case "payloadFormat":
                    bit = 1;
                    if ((seen & bit) != 0) throw invalid("duplicate legacy payload format");
                    seen |= bit;
                    long value = exactLong(json);
                    if (value < 1 || value > 8) throw invalid("unsupported legacy payload format");
                    format = (int) value;
                    break;
                case "balances":
                    bit = 1 << 1;
                    if ((seen & bit) != 0) throw invalid("duplicate legacy balances");
                    seen |= bit;
                    parseLegacyBalances(json, stage);
                    break;
                case "transactions":
                    bit = 1 << 2;
                    if ((seen & bit) != 0) throw invalid("duplicate legacy transactions");
                    seen |= bit;
                    parseLegacyTransactions(json, stage);
                    break;
                case "txNotes":
                    bit = 1 << 3;
                    if ((seen & bit) != 0) throw invalid("duplicate legacy notes");
                    seen |= bit;
                    parseLegacyTextMap(json, stage, NOTES);
                    break;
                case "txReasons":
                    bit = 1 << 4;
                    if ((seen & bit) != 0) throw invalid("duplicate legacy reasons");
                    seen |= bit;
                    parseLegacyTextMap(json, stage, REASONS);
                    break;
                case "txChannels":
                    bit = 1 << 5;
                    if ((seen & bit) != 0) throw invalid("duplicate legacy channels");
                    seen |= bit;
                    parseLegacyTextMap(json, stage, CHANNELS);
                    break;
                case "txMerchants":
                    bit = 1 << 7;
                    if ((seen & bit) != 0) throw invalid("duplicate legacy merchants");
                    seen |= bit;
                    parseLegacyTextMap(json, stage, MERCHANTS);
                    break;
                case "txTags":
                    bit = 1 << 6;
                    if ((seen & bit) != 0) throw invalid("duplicate legacy tags");
                    seen |= bit;
                    parseLegacyTags(json, stage);
                    break;
                case "accountRepairState":
                    bit = 1 << 9;
                    if ((seen & bit) != 0) throw invalid("duplicate account repair state");
                    seen |= bit;
                    parseAccountRepairState(json, stage);
                    break;
                case "commitments":
                    bit = 1 << 8;
                    if ((seen & bit) != 0) throw invalid("duplicate legacy commitments");
                    seen |= bit;
                    parseLegacyCommitments(json, stage);
                    break;
                default:
                    throw invalid("unknown legacy payload field");
            }
        }
        json.endObject();
        // Like the original importer, a section the payload omits leaves the local store
        // untouched. Only the format marker and balances are mandatory; unknown fields were
        // already rejected above, and the GCM tag guarantees the payload is complete.
        if (format < 1 || (seen & (1 | (1 << 1))) != (1 | (1 << 1)))
            throw invalid("incomplete legacy payload");
    }

    private static void parseLegacyBalances(JsonReader json, InputStage stage) throws Exception {
        json.beginObject();
        while (json.hasNext()) {
            String key = json.nextName();
            String name = null;
            String sender = null;
            String account = null;
            long amount = 0;
            long date = 0;
            int seen = 0;
            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                switch (field) {
                    case "amount":
                        seen = once(seen, 1, "duplicate legacy balance amount");
                        amount = exactLong(json);
                        break;
                    case "date":
                        seen = once(seen, 1 << 1, "duplicate legacy balance date");
                        date = exactLong(json);
                        break;
                    case "sender":
                        seen = once(seen, 1 << 2, "duplicate legacy balance sender");
                        sender = requiredString(json);
                        break;
                    case "account":
                        seen = once(seen, 1 << 3, "duplicate legacy balance account");
                        account = optionalString(json);
                        break;
                    case "name":
                        seen = once(seen, 1 << 4, "duplicate legacy balance name");
                        name = requiredString(json);
                        break;
                    default:
                        throw invalid("unknown legacy balance field");
                }
            }
            json.endObject();
            if ((seen & 7) != 7) throw invalid("missing legacy balance field");
            if (name == null) name = BalanceData.bankOfKey(key);
            if (account == null && key != null) account = accountFromStorageKey(key);
            requireBalanceIdentity(key, name, account, sender, date);
            JSONObject row = new JSONObject().put("key", key).put("name", name)
                .put("amount", amount).put("date", date).put("sender", sender);
            if (account != null) row.put("account", account);
            stage.addBalance(key, row.toString());
        }
        json.endObject();
    }

    private static void parseLegacyTransactions(JsonReader json, InputStage stage) throws Exception {
        int seen = 0;
        json.beginObject();
        while (json.hasNext()) {
            String field = json.nextName();
            if (!"transactions".equals(field)) throw invalid("unknown legacy transaction field");
            seen = once(seen, 1, "duplicate legacy transaction array");
            parseTransactionsArray(json, stage);
        }
        json.endObject();
        // An empty object carries no movements, mirroring the original importer.
    }

    private static void parseLegacyTextMap(JsonReader json, InputStage stage, int kind)
            throws Exception {
        json.beginObject();
        while (json.hasNext()) {
            String key = json.nextName();
            requireMetadataKey(key);
            String text = requiredString(json);
            if (text.isEmpty()) throw invalid("empty legacy metadata text");
            stage.addMetadata(kind, key, new JSONObject().put("key", key)
                .put("text", text).toString());
        }
        json.endObject();
    }

    private static void parseLegacyTags(JsonReader json, InputStage stage) throws Exception {
        json.beginObject();
        while (json.hasNext()) {
            String key = json.nextName();
            requireMetadataKey(key);
            List<String> tags = readTags(json);
            if (tags.isEmpty()) throw invalid("empty legacy metadata tags");
            JSONArray values = new JSONArray();
            for (String tag : tags) values.put(tag);
            stage.addMetadata(TAGS, key, new JSONObject().put("key", key)
                .put("tags", values).toString());
        }
        json.endObject();
    }

    private static void requireMetadataKey(String key) throws Exception {
        if (key == null || key.isEmpty() || key.length() > 1024)
            throw invalid("invalid metadata key");
    }

    private static String accountFromStorageKey(String key) throws Exception {
        int separator = key.indexOf('|');
        if (separator < 0) return null;
        if (separator == 0 || separator != key.lastIndexOf('|') || separator == key.length() - 1)
            throw invalid("invalid balance key");
        return key.substring(separator + 1);
    }

    private static void parsePayload(Context context, JsonReader json, FramedPayloadReader reader,
            InputStage stage)
            throws Exception {
        int seen = 0;
        json.beginObject();
        while (json.hasNext()) {
            String name = json.nextName();
            int bit;
            switch (name) {
                case "schema":
                    bit = SECTION_SCHEMA;
                    if ((seen & bit) != 0) throw invalid("duplicate schema");
                    seen |= bit;
                    if (exactLong(json) != 2) throw invalid("unsupported backup schema");
                    break;
                case "appVersionCode":
                    bit = SECTION_APP_VERSION;
                    if ((seen & bit) != 0) throw invalid("duplicate app version code");
                    seen |= bit;
                    BackupManager.validateProducerVersionCode(context, exactLong(json));
                    break;
                case "balances":
                    bit = SECTION_BALANCES;
                    if ((seen & bit) != 0) throw invalid("duplicate balances section");
                    seen |= bit;
                    parseBalances(json, stage);
                    break;
                case "transactions":
                    bit = SECTION_TRANSACTIONS;
                    if ((seen & bit) != 0) throw invalid("duplicate transactions section");
                    seen |= bit;
                    parseTransactions(json, stage);
                    break;
                case "metadata":
                    bit = SECTION_METADATA;
                    if ((seen & bit) != 0) throw invalid("duplicate metadata section");
                    seen |= bit;
                    parseMetadata(json, stage);
                    break;
                case "residualNoteProvenance":
                    bit = SECTION_RESIDUAL_NOTE_PROVENANCE;
                    if ((seen & bit) != 0) throw invalid("duplicate residual note provenance");
                    seen |= bit;
                    parseResidualNoteProvenance(json, stage);
                    break;
                case "commitments":
                    bit = SECTION_COMMITMENTS;
                    if ((seen & bit) != 0) throw invalid("duplicate commitments section");
                    seen |= bit;
                    parseCommitments(json, stage);
                    break;
                case "sources":
                    bit = SECTION_SOURCES;
                    if ((seen & bit) != 0) throw invalid("duplicate sources section");
                    seen |= bit;
                    parseSources(json, stage);
                    break;
                case "commitmentDeletions":
                    bit = SECTION_COMMITMENT_DELETIONS;
                    if ((seen & bit) != 0) throw invalid("duplicate commitment deletions");
                    seen |= bit;
                    parseCommitmentDeletions(json, stage);
                    break;
                case "cash":
                    seen = once(seen, SECTION_CASH, "duplicate cash ledger");
                    String cash = reader.readCash(json);
                    try {
                        // The receiving clock only matters when applying selected Cash.
                        CashStore.validateData(cash);
                    } catch (Exception malformed) {
                        // A JSON parser may include the input text in its diagnostic.
                        throw invalid("invalid cash snapshot");
                    }
                    stage.add(CASH, cash);
                    break;
                default:
                    throw invalid("unknown backup section");
            }
        }
        json.endObject();
        if ((seen & ALL_SECTIONS) != ALL_SECTIONS
                || (seen & ~(ALL_SECTIONS | SECTION_SOURCES | SECTION_COMMITMENT_DELETIONS
                    | SECTION_APP_VERSION | SECTION_RESIDUAL_NOTE_PROVENANCE | SECTION_CASH)) != 0)
            throw invalid("incomplete backup sections");
    }

    /** Limits each raw Cash token before JsonReader can allocate an arbitrarily large string. */
    private static final class FramedPayloadReader extends FilterReader {
        private int remaining = -1;

        FramedPayloadReader(InputStreamReader input) {
            super(input);
        }

        String readCash(JsonReader json) throws Exception {
            // A UTF-16 code unit can take six JSON characters when escaped. Allow room for the
            // brackets, separators and the reader's lookahead within each chunk budget.
            int budget = 6 * BackupManager.CASH_CHUNK_CHARS + 2048;
            remaining = budget;
            try {
                StringBuilder cash = new StringBuilder();
                json.beginArray();
                int previousLength = BackupManager.CASH_CHUNK_CHARS;
                while (json.hasNext()) {
                    String chunk = requiredString(json);
                    if (previousLength < BackupManager.CASH_CHUNK_CHARS - 1
                            || chunk.isEmpty() || chunk.length() > BackupManager.CASH_CHUNK_CHARS
                            || chunk.length() > CashStore.MAX_SNAPSHOT_CHARS - cash.length())
                        throw invalid("invalid cash snapshot chunk");
                    cash.append(chunk);
                    previousLength = chunk.length();
                    remaining = budget;
                }
                json.endArray();
                return cash.toString();
            } finally {
                remaining = -1;
            }
        }

        @Override public int read(char[] buffer, int offset, int length) throws IOException {
            if (remaining < 0 || length == 0) return super.read(buffer, offset, length);
            if (remaining == 0) throw new IOException("cash snapshot too large");
            int count = super.read(buffer, offset, Math.min(length, remaining));
            if (count > 0) remaining -= count;
            return count;
        }
    }

    private static void parseBalances(JsonReader json, InputStage stage) throws Exception {
        json.beginArray();
        while (json.hasNext()) {
            String key = null;
            String name = null;
            String sender = null;
            String account = null;
            long amount = 0;
            long date = 0;
            int seen = 0;

            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                switch (field) {
                    case "key":
                        seen = once(seen, 1, "duplicate balance key");
                        key = requiredString(json);
                        break;
                    case "name":
                        seen = once(seen, 1 << 1, "duplicate balance name");
                        name = requiredString(json);
                        break;
                    case "amount":
                        seen = once(seen, 1 << 2, "duplicate balance amount");
                        amount = exactLong(json);
                        break;
                    case "date":
                        seen = once(seen, 1 << 3, "duplicate balance date");
                        date = exactLong(json);
                        break;
                    case "sender":
                        seen = once(seen, 1 << 4, "duplicate balance sender");
                        sender = requiredString(json);
                        break;
                    case "account":
                        seen = once(seen, 1 << 5, "duplicate balance account");
                        account = optionalString(json);
                        break;
                    default:
                        throw invalid("unknown balance field");
                }
            }
            json.endObject();
            if ((seen & 0x1f) != 0x1f) throw invalid("missing balance field");
            requireBalanceIdentity(key, name, account, sender, date);

            JSONObject row = new JSONObject().put("key", key).put("name", name)
                .put("amount", amount).put("date", date).put("sender", sender);
            if (account != null) row.put("account", account);
            stage.addBalance(key, row.toString());
        }
        json.endArray();
    }

    private static void parseTransactions(JsonReader json, InputStage stage) throws Exception {
        parseTransactionsArray(json, stage);
    }

    private static void parseTransactionsArray(JsonReader json, InputStage stage) throws Exception {
        json.beginArray();
        while (json.hasNext()) {
            String bank = null;
            String account = null;
            String sig = null;
            String content = null;
            long date = 0;
            long amount = 0;
            Long balance = null;
            int seen = 0;

            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                int bit;
                switch (field) {
                    case "bank": bit = TRANSACTION_BANK; break;
                    case "date": bit = TRANSACTION_DATE; break;
                    case "amount": bit = TRANSACTION_AMOUNT; break;
                    case "account": bit = TRANSACTION_ACCOUNT; break;
                    case "bal": bit = TRANSACTION_BALANCE; break;
                    case "sig": bit = TRANSACTION_SIG; break;
                    case "content": bit = TRANSACTION_CONTENT; break;
                    default: throw invalid("unknown transaction field");
                }
                if ((seen & bit) != 0) throw invalid("duplicate transaction field");
                seen |= bit;
                switch (field) {
                    case "bank": bank = requiredString(json); break;
                    case "date": date = exactLong(json); break;
                    case "amount": amount = exactLong(json); break;
                    case "account": account = optionalString(json); break;
                    case "bal":
                        balance = optionalLong(json);
                        break;
                    case "sig": sig = optionalString(json); break;
                    case "content": content = optionalString(json); break;
                    default: throw new AssertionError(field);
                }
            }
            json.endObject();
            if ((seen & (TRANSACTION_BANK | TRANSACTION_DATE | TRANSACTION_AMOUNT))
                    != (TRANSACTION_BANK | TRANSACTION_DATE | TRANSACTION_AMOUNT)) {
                throw invalid("missing transaction field");
            }
            requireTransaction(bank, account, date, sig, content);
            stage.add(TRANSACTION,
                BalanceData.transactionJson(new Transaction(bank, account, date, amount,
                    balance, sig, content)).toString());
        }
        json.endArray();
    }

    private static void parseMetadata(JsonReader json, InputStage stage) throws Exception {
        int seen = 0;
        json.beginObject();
        while (json.hasNext()) {
            String kind = json.nextName();
            int bit;
            int stageKind;
            if ("transferDecisions".equals(kind)) {
                seen = once(seen, 1 << 6, "duplicate transfer decisions");
                parseTransferDecisions(json, stage);
                continue;
            }
            if ("accountRepairState".equals(kind)) {
                if ((seen & (1 << 5)) != 0) throw invalid("duplicate account repair state");
                seen |= 1 << 5;
                parseAccountRepairState(json, stage);
                continue;
            }
            if ("notes".equals(kind)) { bit = 1; stageKind = NOTES; }
            else if ("reasons".equals(kind)) { bit = 1 << 1; stageKind = REASONS; }
            else if ("channels".equals(kind)) { bit = 1 << 2; stageKind = CHANNELS; }
            else if ("tags".equals(kind)) { bit = 1 << 3; stageKind = TAGS; }
            else if ("merchants".equals(kind)) { bit = 1 << 4; stageKind = MERCHANTS; }
            else throw invalid("unknown metadata kind");
            if ((seen & bit) != 0) throw invalid("duplicate metadata kind");
            seen |= bit;
            parseMetadataRows(json, stage, stageKind, stageKind == TAGS);
        }
        json.endObject();
        // Merchant metadata was added after framed schema 2 was already deployed. Older valid
        // backups omit it; absence must leave local merchant rows untouched during restore.
        if ((seen & 0x0f) != 0x0f) throw invalid("incomplete metadata");
    }

    private static Transaction transferIdentity(JsonReader json) throws Exception {
        json.beginArray();
        String bank = requiredString(json), account = optionalString(json);
        long date = exactLong(json), amount = exactLong(json);
        String sig = optionalString(json);
        json.endArray();
        requireTransaction(bank, account, date, sig, null);
        return DottedAccountMigration.transaction(new Transaction(bank, account, date, amount, sig));
    }

    private static void parseTransferDecisions(JsonReader json, InputStage stage) throws Exception {
        json.beginArray();
        while (json.hasNext()) {
            json.beginArray();
            Transaction debit = transferIdentity(json), credit = transferIdentity(json);
            String status = requiredString(json);
            json.endArray();
            if (!"CONFIRMED".equals(status) && !"REJECTED".equals(status))
                throw invalid("invalid transfer decision");
            String pair = TransferDecisions.pair(debit, credit);
            if (debit.amount >= 0 || pair == null)
                throw invalid("invalid transfer pair");
            // Individual encrypted metadata values must fit a cursor window. An oversized
            // link must not prevent recovery of the underlying transactions.
            if (pair.length() > 256 * 1024) continue;
            boolean confirmed = "CONFIRMED".equals(status);
            stage.claimTransfer(debit, confirmed);
            stage.claimTransfer(credit, confirmed);
            stage.addMetadata(TRANSFER_DECISION, pair, new JSONObject()
                .put("debit", BalanceData.transactionJson(debit))
                .put("credit", BalanceData.transactionJson(credit)).put("status", status).toString());
        }
        json.endArray();
    }

    private static void parseAccountRepairState(JsonReader json, InputStage stage) throws Exception {
        json.beginArray();
        while (json.hasNext()) {
            int seen = 0;
            int kind = 0;
            String key = null;
            boolean archived = false;
            json.beginObject();
            while (json.hasNext()) {
                switch (json.nextName()) {
                    case "kind":
                        seen = once(seen, 1, "duplicate repair kind");
                        long value = exactLong(json);
                        if (value < MetadataStore.NOTES || value > MetadataStore.MERCHANTS)
                            throw invalid("invalid repair kind");
                        kind = (int) value;
                        break;
                    case "key":
                        seen = once(seen, 2, "duplicate repair key");
                        key = requiredString(json);
                        requireMetadataKey(key);
                        break;
                    case "archived":
                        seen = once(seen, 4, "duplicate repair archive state");
                        if (json.peek() != JsonToken.BOOLEAN) throw invalid("invalid repair archive state");
                        archived = json.nextBoolean();
                        break;
                    default: throw invalid("unknown account repair field");
                }
            }
            json.endObject();
            if (seen != 7) throw invalid("incomplete account repair state");
            stage.addAccountRepairState(kind, key, archived);
        }
        json.endArray();
    }

    private static void parseMetadataRows(JsonReader json, InputStage stage, int kind,
            boolean tags) throws Exception {
        json.beginArray();
        while (json.hasNext()) {
            String key = null;
            String text = null;
            List<String> tagValues = null;
            int seen = 0;
            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                if ("key".equals(field)) {
                    seen = once(seen, 1, "duplicate metadata key");
                    key = requiredString(json);
                } else if (!tags && "text".equals(field)) {
                    seen = once(seen, 1 << 1, "duplicate metadata text");
                    text = requiredString(json);
                } else if (tags && "tags".equals(field)) {
                    seen = once(seen, 1 << 1, "duplicate metadata tags");
                    tagValues = readTags(json);
                } else {
                    throw invalid("unknown metadata field");
                }
            }
            json.endObject();
            if ((seen & 3) != 3) throw invalid("invalid metadata row");
            requireMetadataKey(key);
            JSONObject row = new JSONObject().put("key", key);
            if (tags) {
                if (tagValues == null || tagValues.isEmpty()) throw invalid("empty metadata tags");
                JSONArray values = new JSONArray();
                for (String tag : tagValues) values.put(tag);
                row.put("tags", values);
            } else {
                if (text.isEmpty()) throw invalid("empty metadata text");
                row.put("text", text);
            }
            stage.addMetadata(kind, key, row.toString());
        }
        json.endArray();
    }

    private static List<String> readTags(JsonReader json) throws Exception {
        List<String> values = new ArrayList<>();
        json.beginArray();
        while (json.hasNext()) {
            String tag = requiredString(json);
            if (tag.trim().isEmpty()) throw invalid("empty metadata tag");
            values.add(tag);
        }
        json.endArray();
        return values;
    }

    private static void parseResidualNoteProvenance(JsonReader json, InputStage stage)
            throws Exception {
        json.beginArray();
        while (json.hasNext()) {
            String key = null;
            String bank = null;
            String account = null;
            long from = 0;
            long to = 0;
            long amount = 0;
            long movements = 0;
            int seen = 0;
            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                switch (field) {
                    case "key":
                        seen = once(seen, 1, "duplicate residual note key");
                        key = requiredString(json);
                        break;
                    case "bank":
                        seen = once(seen, 1 << 1, "duplicate residual bank");
                        bank = requiredString(json);
                        break;
                    case "from":
                        seen = once(seen, 1 << 2, "duplicate residual start");
                        from = exactLong(json);
                        break;
                    case "to":
                        seen = once(seen, 1 << 3, "duplicate residual end");
                        to = exactLong(json);
                        break;
                    case "amount":
                        seen = once(seen, 1 << 4, "duplicate residual amount");
                        amount = exactLong(json);
                        break;
                    case "movements":
                        seen = once(seen, 1 << 5, "duplicate residual movement count");
                        movements = exactLong(json);
                        break;
                    case "account":
                        seen = once(seen, 1 << 6, "duplicate residual account");
                        account = optionalString(json);
                        break;
                    default:
                        throw invalid("unknown residual note provenance field");
                }
            }
            json.endObject();
            if ((seen & 0x3f) != 0x3f || from >= to || amount == 0
                    || movements < 0 || movements > Integer.MAX_VALUE)
                throw invalid("invalid residual note provenance");
            requireTransaction(bank, account, from, null, null);
            Residual residual = new Residual(bank, account, from, to, amount, (int) movements);
            if (!BalanceData.residualNoteKey(residual).equals(key))
                throw invalid("residual note key mismatch");
            JSONObject row = new JSONObject().put("bank", bank).put("from", from)
                .put("to", to).put("amount", amount).put("movements", movements);
            if (account != null) row.put("account", account);
            stage.addMetadata(RESIDUAL_NOTE_PROVENANCE, key, row.toString());
        }
        json.endArray();
    }

    private static void parseCommitments(JsonReader json, InputStage stage) throws Exception {
        json.beginArray();
        while (json.hasNext()) parseCommitment(json, stage);
        json.endArray();
    }

    /** Reads explicitly deleted commitment ids into encrypted staging. */
    private static void parseCommitmentDeletions(JsonReader json, InputStage stage) throws Exception {
        json.beginArray();
        while (json.hasNext()) {
            String id = requiredString(json);
            if (id.isEmpty()) throw invalid("invalid commitment deletion");
            stage.addCommitmentDeletion(id);
        }
        json.endArray();
    }

    /** Reads legacy commitments in either envelope shape: the {@code {"commitments":[...]}} object
     *  written by old releases and the bare array used by some fixtures. Entries share the v2 shape. */
    private static void parseLegacyCommitments(JsonReader json, InputStage stage) throws Exception {
        if (json.peek() == JsonToken.BEGIN_ARRAY) {
            json.beginArray();
            while (json.hasNext()) parseCommitment(json, stage);
            json.endArray();
            return;
        }
        json.beginObject();
        if (!json.hasNext() || !"commitments".equals(json.nextName()))
            throw invalid("invalid legacy commitments");
        json.beginArray();
        while (json.hasNext()) parseCommitment(json, stage);
        json.endArray();
        if (json.hasNext()) throw invalid("unexpected legacy commitments field");
        json.endObject();
    }

    /** Reads one definition while emitting each settlement date immediately to encrypted staging. */
    private static void parseCommitment(JsonReader json, InputStage stage) throws Exception {
        long ordinal = stage.beginCommitment();
        String id = null;
        String name = null;
        long amount = 0;
        long frequency = 0;
        long start = 0;
        Long end = null;
        boolean done = false;
        long paidThrough = 0;
        boolean remind = false;
        long remindBefore = 0;
        boolean hasPaid = false;
        boolean hasUnpaid = false;
        CommitmentSchedule schedule = null;
        Map<Long, Long> occurrenceAmounts = Collections.emptyMap();
        int seen = 0;

        json.beginObject();
        while (json.hasNext()) {
            String field = json.nextName();
            int bit;
            switch (field) {
                case "id": bit = COMMITMENT_ID; break;
                case "name": bit = COMMITMENT_NAME; break;
                case "amount": bit = COMMITMENT_AMOUNT; break;
                case "freq": bit = COMMITMENT_FREQUENCY; break;
                case "start": bit = COMMITMENT_START; break;
                case "end": bit = COMMITMENT_END; break;
                case "done": bit = COMMITMENT_DONE; break;
                case "paidThrough": bit = COMMITMENT_PAID_THROUGH; break;
                case "remind": bit = COMMITMENT_REMIND; break;
                case "remindBefore": bit = COMMITMENT_REMIND_BEFORE; break;
                case "paid": bit = COMMITMENT_PAID; break;
                case "unpaid": bit = COMMITMENT_UNPAID; break;
                case "schedule": bit = COMMITMENT_SCHEDULE; break;
                case "occurrenceAmounts": bit = COMMITMENT_OCCURRENCE_AMOUNTS; break;
                default: throw invalid("unknown commitment field");
            }
            if ((seen & bit) != 0) throw invalid("duplicate commitment field");
            seen |= bit;
            switch (field) {
                case "id": id = requiredString(json); break;
                case "name": name = requiredString(json); break;
                case "amount": amount = exactLong(json); break;
                case "freq": frequency = exactLong(json); break;
                case "start": start = exactLong(json); break;
                case "end": end = optionalLong(json); break;
                case "done": done = requiredBoolean(json); break;
                case "paidThrough": paidThrough = exactLong(json); break;
                case "remind": remind = requiredBoolean(json); break;
                case "remindBefore": remindBefore = exactLong(json); break;
                case "schedule": schedule = readCommitmentSchedule(json); break;
                case "occurrenceAmounts": occurrenceAmounts = readOccurrenceAmounts(json); break;
                case "paid":
                    hasPaid = readSettlementDates(json, stage, ordinal, true);
                    break;
                case "unpaid":
                    hasUnpaid = readSettlementDates(json, stage, ordinal, false);
                    break;
                default: throw new AssertionError(field);
            }
        }
        json.endObject();

        int required = COMMITMENT_ID | COMMITMENT_NAME | COMMITMENT_AMOUNT
            | COMMITMENT_FREQUENCY | COMMITMENT_START;
        if ((seen & required) != required) throw invalid("missing commitment field");
        if (id.isEmpty() || name.trim().isEmpty() || frequency < Commitment.ONCE
                || frequency > Commitment.YEARLY || frequency > Integer.MAX_VALUE
                || start <= 0 || paidThrough < 0 || remindBefore < 0) {
            throw invalid("invalid commitment definition");
        }
        if (frequency == Commitment.ONCE && (hasPaid || hasUnpaid
                || paidThrough != 0)) {
            throw invalid("one-time commitment has recurring settlement state");
        }
        if (frequency != Commitment.ONCE && done) {
            throw invalid("recurring commitment has one-time state");
        }

        // Dates and signs that no longer match the current recurrence remain stored. This also
        // keeps old edit identities readable after a time-zone rules update.
        Commitment definition = Commitment.normalized(new Commitment(id, name, amount,
            (int) frequency, start, end, done, Collections.emptyList(), paidThrough,
            Collections.emptyList(), remind, remindBefore, schedule)
            .withOccurrenceAmounts(occurrenceAmounts));
        if (definition == null) throw invalid("invalid commitment definition");
        stage.addCommitmentDefinition(ordinal, definition);
    }

    private static Map<Long, Long> readOccurrenceAmounts(JsonReader json) throws Exception {
        Map<Long, Long> amounts = new LinkedHashMap<>();
        json.beginArray();
        while (json.hasNext()) {
            if (amounts.size() == Commitment.MAX_OCCURRENCE_AMOUNTS)
                throw invalid("too many occurrence amounts");
            json.beginArray();
            long due = exactLong(json);
            long amount = exactLong(json);
            if (json.hasNext() || due <= 0 || amount == 0)
                throw invalid("invalid occurrence amount");
            json.endArray();
            if (amounts.put(due, amount) != null) throw invalid("duplicate occurrence amount date");
        }
        json.endArray();
        return amounts;
    }

    private static CommitmentSchedule readCommitmentSchedule(JsonReader json) throws Exception {
        JSONObject object = new JSONObject();
        java.util.Set<String> seen = new java.util.HashSet<>();
        json.beginObject();
        while (json.hasNext()) {
            String field = json.nextName();
            if (!seen.add(field)) throw invalid("duplicate schedule field");
            switch (field) {
                case "version": object.put(field, exactLong(json)); break;
                case "calendar": case "zone": case "first":
                    object.put(field, requiredString(json)); break;
                case "last":
                    if (json.peek() == JsonToken.NULL) json.nextNull();
                    else object.put(field, requiredString(json));
                    break;
                default: throw invalid("unknown schedule field");
            }
        }
        json.endObject();
        return CommitmentSchedule.fromJson(object);
    }

    private static boolean readSettlementDates(JsonReader json, InputStage stage, long ordinal,
            boolean settled) throws Exception {
        boolean hasDate = false;
        json.beginArray();
        while (json.hasNext()) {
            long date = exactLong(json);
            if (date <= 0) throw invalid("invalid settlement date");
            hasDate = true;
            stage.addCommitmentEvent(ordinal, date, settled);
        }
        json.endArray();
        return hasDate;
    }

    private static void parseSources(JsonReader json, InputStage stage) throws Exception {
        json.beginArray();
        while (json.hasNext()) {
            String sender = null;
            String body = null;
            long arrival = -1;
            int rule = -1;
            org.json.JSONObject row = new org.json.JSONObject();
            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                switch (field) {
                    case "sender": sender = requiredString(json); row.put("sender", sender); break;
                    case "body":
                        if (json.peek() == JsonToken.NULL) { json.nextNull(); body = null; }
                        else { body = requiredString(json); }
                        row.put("body", body == null ? org.json.JSONObject.NULL : body);
                        break;
                    case "arrival": arrival = exactLong(json); row.put("arrival", arrival); break;
                    case "rule": rule = (int) exactLong(json); row.put("rule", rule); break;
                    case "transactions":
                        row.put("transactions", readSourceTransactions(json));
                        break;
                    case "balances":
                        row.put("balances", readSourceBalances(json));
                        break;
                    default: throw invalid("unknown source field");
                }
            }
            json.endObject();
            if (sender == null || sender.isEmpty() || arrival < 0 || rule < 0)
                throw invalid("invalid source row");
            stage.add(SOURCE, row.toString());
        }
        json.endArray();
    }

    private static org.json.JSONArray readSourceTransactions(JsonReader json) throws Exception {
        org.json.JSONArray out = new org.json.JSONArray();
        json.beginArray();
        while (json.hasNext()) {
            org.json.JSONObject row = new org.json.JSONObject();
            boolean parser = false, bank = false, date = false, amount = false;
            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                switch (field) {
                    case "parser": row.put("parser", exactLong(json)); parser = true; break;
                    case "bank": row.put("bank", requiredString(json)); bank = true; break;
                    case "date": row.put("date", exactLong(json)); date = true; break;
                    case "amount": row.put("amount", exactLong(json)); amount = true; break;
                    case "account": row.put("account", optionalString(json)); break;
                    case "bal": row.put("bal", optionalLong(json)); break;
                    case "sig": row.put("sig", optionalString(json)); break;
                    case "content": row.put("content", optionalString(json)); break;
                    default: throw invalid("unknown source transaction field");
                }
            }
            json.endObject();
            if (!parser || !bank || !date || !amount) throw invalid("invalid source transaction");
            out.put(row);
        }
        json.endArray();
        return out;
    }

    private static org.json.JSONArray readSourceBalances(JsonReader json) throws Exception {
        org.json.JSONArray out = new org.json.JSONArray();
        json.beginArray();
        while (json.hasNext()) {
            org.json.JSONObject row = new org.json.JSONObject();
            boolean parser = false, bank = false, date = false, balance = false;
            json.beginObject();
            while (json.hasNext()) {
                String field = json.nextName();
                switch (field) {
                    case "parser": row.put("parser", exactLong(json)); parser = true; break;
                    case "bank": row.put("bank", requiredString(json)); bank = true; break;
                    case "date": row.put("date", exactLong(json)); date = true; break;
                    case "balance": row.put("balance", exactLong(json)); balance = true; break;
                    case "account": row.put("account", optionalString(json)); break;
                    default: throw invalid("unknown source balance field");
                }
            }
            json.endObject();
            if (!parser || !bank || !date || !balance) throw invalid("invalid source balance");
            out.put(row);
        }
        json.endArray();
        return out;
    }

    private static BackupManager.RestoreResult apply(Context context, InputStage stage,
            java.util.Set<BackupManager.Section> selection, boolean includeDeleted)
            throws Exception {
        if (selection == null) selection = BackupManager.allSections();
        BackupManager.RestoreResult result = new BackupManager.RestoreResult();
        // Local account repair and imported aliases share restore's atomic generation. An older
        // backup may reintroduce legacy bank names or padding even after local migration.
        if (!DataGeneration.dataPrefs(context).getBoolean(DottedAccountMigration.KEY_COMPLETE, false))
            result.metadataChanged = DottedAccountMigration.normalizeStage(context);
        boolean bluSourceImported = selection.contains(BackupManager.Section.SOURCES)
            && mergeSources(context, stage, result);
        boolean repairBluBalance = selection.contains(BackupManager.Section.BALANCES)
            && mergeBalances(context, stage, result);
        if (selection.contains(BackupManager.Section.CASH)) {
            stage.forEach(CASH, payload -> {
                CashStore.RestoreResult cash = CashStore.restoreData(context, payload);
                result.cashImported = cash == CashStore.RestoreResult.IMPORTED;
                result.cashConflict = cash == CashStore.RestoreResult.CONFLICT;
            });
        }

        boolean metadataSelected = selection.contains(BackupManager.Section.NOTES)
            || selection.contains(BackupManager.Section.REASONS)
            || selection.contains(BackupManager.Section.CHANNELS)
            || selection.contains(BackupManager.Section.TAGS)
            || selection.contains(BackupManager.Section.MERCHANTS);
        // A selective restore can use the backup's sender evidence for matching without
        // importing that section. The lookup is lazy and only needed for tied movements.
        PasargadDeliveries deliveries = new PasargadDeliveries(context, evidence ->
            stage.forEach(SOURCE, payload -> {
                JSONObject message = new JSONObject(payload);
                evidence.remember(message.getString("sender"), message.optString("body", null));
            }));
        if (metadataSelected && !selection.contains(BackupManager.Section.TRANSACTIONS)) {
            // A metadata-only restore must still follow the same incoming-key to local-key alias
            // that a transaction import would have produced. It must not, however, import the
            // unselected transaction rows.
            TransactionStore.collectAliases(context,
                visitor -> stage.forEach(TRANSACTION,
                    payload -> visitor.accept(readTransaction(payload))),
                stage::addAlias, stage::addRepairedAlias, deliveries);
        }

        boolean repairBluHistory = false;
        if (selection.contains(BackupManager.Section.TRANSACTIONS)) {
            boolean[] hasBluBalanceHistory = {false};
            TransactionStore.MergeResult merged = TransactionStore.mergeResult(context,
                visitor -> stage.forEach(TRANSACTION, payload -> {
                    Transaction transaction = readTransaction(payload);
                    if (stage.hasTransfers) stage.countTransfer(DottedAccountMigration.transaction(transaction), true);
                    visitor.accept(transaction);
                    hasBluBalanceHistory[0] |= "Blu".equals(transaction.bank)
                        && transaction.account == null && transaction.balance != null;
                }),
                stage::addAlias, stage::addRepairedAlias, deliveries);
            result.transactionsAdded = Math.toIntExact(merged.added);
            // The merge reports an aggregate count. Track relevant rows in the same pass so a
            // duplicate-only import can skip the recheck without reading the whole history again.
            repairBluHistory = merged.added > 0 && hasBluBalanceHistory[0];
        }

        if (selection.contains(BackupManager.Section.NOTES)) {
            mergeMetadata(context, stage, NOTES, MetadataStore.NOTES, false, result);
            stage.forEach(RESIDUAL_NOTE_PROVENANCE, payload -> {
                JSONObject row = new JSONObject(payload);
                Residual residual = new Residual(row.getString("bank"),
                    row.has("account") ? row.getString("account") : null,
                    row.getLong("from"), row.getLong("to"), row.getLong("amount"),
                    row.getInt("movements"));
                result.metadataChanged |= BalanceData.mergeResidualNoteProvenance(context, residual);
                if (stage.hasMetadata(NOTES, BalanceData.noteKey(residual)))
                    result.metadataChanged |= DottedAccountMigration.importResidual(context, residual,
                        stage.accountRepairState(MetadataStore.NOTES, BalanceData.noteKey(residual)));
            });
        }
        if (selection.contains(BackupManager.Section.REASONS))
            mergeMetadata(context, stage, REASONS, MetadataStore.REASONS, false, result);
        if (selection.contains(BackupManager.Section.CHANNELS))
            mergeMetadata(context, stage, CHANNELS, MetadataStore.CHANNELS, false, result);
        if (selection.contains(BackupManager.Section.TAGS))
            mergeMetadata(context, stage, TAGS, MetadataStore.TAGS, true, result);
        if (selection.contains(BackupManager.Section.MERCHANTS))
            mergeMetadata(context, stage, MERCHANTS, MetadataStore.MERCHANTS, false, result);

        if (selection.contains(BackupManager.Section.COMMITMENTS)) {
            mergeCommitments(context, stage, result, includeDeleted);
            mergeCommitmentDeletions(context, stage, result, includeDeleted);
        }
        result.metadataChanged |= DottedAccountMigration.normalizeStage(context);
        if (stage.hasTransfers && selection.contains(BackupManager.Section.TRANSACTIONS))
            mergeTransferDecisions(context, stage, result);
        BalanceData.requestBluRepairAfterRestore(context, bluSourceImported || repairBluBalance,
            bluSourceImported || repairBluHistory);
        return result;
    }

    private static void mergeTransferDecisions(Context context, InputStage stage,
            BackupManager.RestoreResult result) throws Exception {
        // Do not infer a new link from an amount, note alias or parser replacement. Both exact
        // identities must be unique before deduplication and in the final merged generation.
        TransactionStore.forEach(context, 256, t -> stage.countTransfer(t, false));
        TransferDecisions local = TransferDecisions.load(context);
        stage.forEach(TRANSFER_DECISION, payload -> {
            JSONObject row = new JSONObject(payload);
            Transaction debit = readTransaction(row.getJSONObject("debit").toString());
            Transaction credit = readTransaction(row.getJSONObject("credit").toString());
            if (local.hasDecision(debit) || local.hasDecision(credit)
                    || !stage.uniqueTransfer(debit) || !stage.uniqueTransfer(credit)) return;
            MetadataStore.setTransferDecision(context, TransferDecisions.pair(debit, credit),
                row.getString("status"));
            result.metadataChanged = true;
        });
    }

    private static boolean mergeSources(Context context, InputStage stage,
            BackupManager.RestoreResult result) throws Exception {
        boolean[] bluSourceImported = {false};
        stage.forEach(SOURCE, payload -> {
            org.json.JSONObject row = new org.json.JSONObject(payload);
            String sender = row.getString("sender");
            String body = row.isNull("body") ? null : row.getString("body");
            long arrival = row.getLong("arrival");
            int rule = row.getInt("rule");
            SourceStore.Source source = SourceStore.capture(context, sender, body, arrival, rule);
            if (source == null) return;
            org.json.JSONArray transactions = row.optJSONArray("transactions");
            if (transactions != null) {
                for (int i = 0; i < transactions.length(); i++) {
                    org.json.JSONObject tx = transactions.getJSONObject(i);
                    Long bal = tx.isNull("bal") ? null : tx.getLong("bal");
                    Transaction transaction = new Transaction(tx.getString("bank"),
                        tx.isNull("account") ? null : tx.getString("account"),
                        tx.getLong("date"), tx.getLong("amount"), bal,
                        tx.isNull("sig") ? null : tx.getString("sig"),
                        tx.isNull("content") ? null : tx.getString("content"));
                    SourceStore.observeTransaction(context, source, tx.getInt("parser"),
                        transaction);
                }
            }
            org.json.JSONArray balances = row.optJSONArray("balances");
            if (balances != null) {
                for (int i = 0; i < balances.length(); i++) {
                    org.json.JSONObject bal = balances.getJSONObject(i);
                    SourceStore.observeBalance(context, source, bal.getInt("parser"),
                        bal.getString("bank"),
                        bal.isNull("account") ? null : bal.getString("account"),
                        bal.getLong("date"), bal.getLong("balance"));
                }
            }
            result.metadataChanged = true;
            bluSourceImported[0] |= "Blu".equals(source.bank);
        });
        return bluSourceImported[0];
    }

    private static boolean mergeBalances(Context context, InputStage stage,
            BackupManager.RestoreResult result) throws Exception {
        LinkedHashMap<String, Bank> current = BalanceData.read(context);
        LinkedHashMap<String, Bank> merged = new LinkedHashMap<>(current);
        java.util.Set<String> importedWepod = new java.util.HashSet<>();
        stage.forEach(BALANCE, payload -> {
            JSONObject row = new JSONObject(payload);
            // Validate the original identity on input, then merge both the slot and its value
            // under the canonical bank so an older Wepod row cannot bypass a newer Pasargad row.
            String key = DottedAccountMigration.storageKey(row.getString("key"));
            String name = row.getString("name");
            String account = row.has("account") && !row.isNull("account")
                ? row.getString("account") : null;
            account = DottedAccountMigration.account(name, account);
            name = BankIdentity.bank(name, account);
            Bank incoming = new Bank(name, row.getLong("amount"), row.getLong("date"),
                row.getString("sender"), account);
            Bank old = merged.get(key);
            // A local tie stays local. Between two imported aliases prefer Pasargad, as on upgrade.
            boolean wepod = row.getString("key").startsWith("Wepod|");
            if (old == null || incoming.date > old.date
                    || (incoming.date == old.date && !wepod && importedWepod.contains(key))) {
                merged.put(key, incoming);
                if (wepod) importedWepod.add(key);
                else importedWepod.remove(key);
            }
        });

        for (java.util.Map.Entry<String, Bank> entry : merged.entrySet()) {
            String key = entry.getKey();
            Bank incoming = entry.getValue();
            Bank old = current.get(key);
            if (old == null) {
                result.added = Math.incrementExact(result.added);
            } else if (incoming.date > old.date) {
                result.updated = Math.incrementExact(result.updated);
            }
        }
        if (result.added == 0 && result.updated == 0) return false;
        BalanceData.write(context, merged);
        LinkedHashMap<String, Bank> written = BalanceData.read(context);
        if (!sameBalances(merged, written)) throw new Exception("balance merge was not persisted");
        Bank blu = merged.get("Blu");
        return blu != null && blu != current.get("Blu") && "Blu".equals(BankRules.resolve(blu.sender));
    }

    private static boolean sameBalances(LinkedHashMap<String, Bank> expected,
            LinkedHashMap<String, Bank> actual) {
        if (expected.size() != actual.size()) return false;
        for (java.util.Map.Entry<String, Bank> entry : expected.entrySet()) {
            Bank a = entry.getValue();
            Bank b = actual.get(entry.getKey());
            if (b == null || !same(a.name, b.name) || !same(a.sender, b.sender)
                    || !same(a.account, b.account) || a.amount != b.amount || a.date != b.date) {
                return false;
            }
        }
        return true;
    }

    private static void mergeMetadata(Context context, InputStage stage, int inputKind,
            int storeKind, boolean tags, BackupManager.RestoreResult result) throws Exception {
        // A rejected ledger may reuse a local movement's ID with different data. Leave its
        // annotations alone, including when the user previously cleared them. If Cash was not
        // selected, there is no ledger conflict and the selected annotations merge as usual.
        boolean skipCash = result.cashConflict && (inputKind == NOTES || inputKind == TAGS);
        // All annotations converging on one repaired survivor belong to the same repair. Plan
        // this per selected kind in the encrypted input stage, independent of backup row order.
        // Otherwise an ordinary canonical-to-signed alias could still discard its original text
        // when the signed survivor already has a conflicting local value.
        stage.forEach(inputKind, payload -> {
            String original = new JSONObject(payload).getString("key");
            if (skipCash && original.startsWith(CASH_METADATA_PREFIX)) return;
            String repaired = stage.repairedDestination(original);
            String normalized = DottedAccountMigration.metadataKey(original);
            if (repaired != null || !normalized.equals(original)
                    || stage.accountRepairState(storeKind, original) != null) {
                String destination = metadataDestination(stage, original, repaired, normalized);
                if (!skipCash || !destination.startsWith(CASH_METADATA_PREFIX))
                    stage.markMetadataRepairDestination(storeKind, destination);
            }
        });
        // Bounded passes: preserve original repair rows first, then ordinary parser aliases, then
        // protected canonical aliases, and finally legacy aliases. In particular, optional repair
        // state also puts active canonical rows on the repair path; those must reach a signed
        // survivor before any legacy copy can occupy it. Every text merge remains local-first.
        for (int pass = 0; pass < 4; pass++) {
            final int phase = pass;
            stage.forEach(inputKind, payload -> {
                JSONObject row = new JSONObject(payload);
                String original = row.getString("key");
                if (skipCash && original.startsWith(CASH_METADATA_PREFIX)) return;
                String repaired = stage.repairedDestination(original);
                String normalized = DottedAccountMigration.metadataKey(original);
                Boolean archived = stage.accountRepairState(storeKind, original);
                String destination = metadataDestination(stage, original, repaired, normalized);
                if (skipCash && destination.startsWith(CASH_METADATA_PREFIX)) return;
                boolean legacyAlias = repaired != null || !normalized.equals(original);
                boolean repair = archived != null || legacyAlias
                    || stage.metadataRepairDestination(storeKind, destination);
                if (repair && phase == (legacyAlias ? 3 : 2)) {
                    result.metadataChanged |= MetadataStore.copyImportedDottedEntry(context,
                        storeKind, original, destination, archived == null);
                    return;
                }
                // Unrepaired parser aliases retain their established destination-only import
                // policy, but only after every destination's own original row has been imported.
                boolean importOriginal = phase == 0 && (repair || destination.equals(original));
                boolean importAlias = phase == 1 && !repair && !destination.equals(original);
                if (!importOriginal && !importAlias) return;
                if (tags) {
                    JSONArray values = row.getJSONArray("tags");
                    List<String> incoming = new ArrayList<>(values.length());
                    for (int i = 0; i < values.length(); i++) incoming.add(values.getString(i));
                    if (repair)
                        result.metadataChanged |= MetadataStore.importDottedEntry(context, storeKind,
                            original, null, incoming, archived);
                    else result.metadataChanged |= MetadataStore.mergeTagsEntry(context, destination, incoming);
                } else {
                    if (repair)
                        result.metadataChanged |= MetadataStore.importDottedEntry(context, storeKind,
                            original, row.getString("text"), null, archived);
                    else result.metadataChanged |= MetadataStore.mergeTextEntry(context, storeKind,
                            destination, row.getString("text"));
                }
            });
        }
    }

    private static String metadataDestination(InputStage stage, String original, String repaired,
            String normalized) throws Exception {
        if (repaired != null) return repaired;
        String ordinary = stage.resolveAlias(original);
        if (!ordinary.equals(original)) return ordinary;
        // Orphan legacy annotations may have no incoming transaction of their own. The canonical
        // transaction can nevertheless prove the direct route to an existing signed survivor.
        String canonical = stage.repairedDestination(normalized);
        return canonical != null ? canonical : stage.resolveAlias(normalized);
    }

    /**
     * Merges definitions and settlement events without ever constructing a paid/unpaid history
     * list. The coordinator's streaming helper is intentionally called on the editor: it must
     * inspect only the explicit settlement row for this date, preserving a local explicit state and
     * adding an incoming mark only when no local explicit state exists. A legacy paidThrough
     * watermark is not expanded into history. Occurrence amounts belong to the definition and
     * stay entirely local for an existing ID, including dates reset to the default.
     */
    private static void mergeCommitments(Context context, InputStage stage,
            BackupManager.RestoreResult result, boolean includeDeleted) throws Exception {
        CommitmentStore.runInTransaction(context, editor -> {
            stage.forEachCommitment((ordinal, definition) -> {
                final boolean[] changed = {false};
                Commitment local = editor.get(definition.id);
                // An explicitly deleted definition stays deleted: delete wins over any older
                // backup, and tombstones travel forward in every newer backup — unless the
                // restore was asked to bring deleted items back.
                if (local == null && editor.isDeleted(definition.id) && !includeDeleted) return;
                if (includeDeleted && editor.clearDeletion(definition.id)) changed[0] = true;
                boolean newDefinition = local == null;
                if (local == null) {
                    editor.upsert(definition);
                    changed[0] = true;
                    local = editor.get(definition.id);
                } else if (local.frequency != Commitment.ONCE
                        && definition.frequency != Commitment.ONCE
                        && definition.legacyPaidThrough > local.legacyPaidThrough) {
                    // Keep every local definition field and explicit lazy settlement list, but do
                    // preserve an older backup's recurring watermark additively. The store reuses
                    // the lazy lists rather than materializing them during this upsert.
                    Commitment watermark = new Commitment(local.id, local.name, local.amount,
                        local.frequency, local.start, local.end, local.done, local.paid,
                        definition.legacyPaidThrough, local.unpaid, local.remind,
                        local.remindBeforeMs, local.schedule)
                        .withOccurrenceAmounts(local.occurrenceAmounts);
                    editor.upsert(watermark);
                    changed[0] = true;
                    local = watermark;
                }
                // An existing one-time definition is local-owned even if the incoming definition
                // has a different frequency. There are no valid events for a new one-time row; skip
                // incompatible incoming events rather than changing the local definition's meaning.
                if (local.frequency != Commitment.ONCE) {
                    final Commitment target = local;
                    stage.forEachCommitmentEvent(ordinal, (date, settled) -> {
                        // Legacy marks name civil days in the current migration interpretation.
                        // Stable backups already carry exact schedule-zone identities.
                        long identity = definition.schedule == null
                            ? target.schedule.instant(CommitmentSchedule.day(date,
                                java.time.ZoneId.systemDefault()))
                            : date;
                        if (newDefinition ? editor.restoreNewSettlement(definition.id, identity, settled)
                                : editor.mergeSettlementIfAbsent(definition.id, identity, settled))
                            changed[0] = true;
                    });
                }
                if (newDefinition) result.commitmentsAdded =
                    Math.incrementExact(result.commitmentsAdded);
                if (changed[0]) result.metadataChanged = true;
            });
            return null;
        });
    }

    /**
     * Unions the backup's deletion tombstones into the local store after definitions merge,
     * removing any local definition the tombstone covers. Delete wins: a definition the user
     * erased is never resurrected by an older backup, and the tombstone is kept so still-older
     * backups cannot resurrect it either.
     */
    private static void mergeCommitmentDeletions(Context context, InputStage stage,
            BackupManager.RestoreResult result, boolean includeDeleted) throws Exception {
        // Bringing deleted items back means their tombstones are forgotten too: neither the
        // backup's deletions nor its tombstone union apply.
        if (includeDeleted) return;
        CommitmentStore.runInTransaction(context, editor -> {
            final boolean[] changed = {false};
            stage.forEachCommitmentDeletion(id -> {
                if (editor.delete(id)) changed[0] = true;
                if (editor.noteDeletion(id)) changed[0] = true;
            });
            if (changed[0]) result.metadataChanged = true;
            return null;
        });
    }

    private static Transaction readTransaction(String payload) throws Exception {
        JSONObject row = new JSONObject(payload);
        String bank = row.getString("bank");
        String account = row.has("account") && !row.isNull("account")
            ? row.getString("account") : null;
        Long balance = row.has("bal") && !row.isNull("bal") ? row.getLong("bal") : null;
        String sig = row.has("sig") && !row.isNull("sig") ? row.getString("sig") : null;
        String content = row.has("content") && !row.isNull("content")
            ? row.getString("content") : null;
        long date = row.getLong("date");
        long amount = row.getLong("amount");
        requireTransaction(bank, account, date, sig, content);
        return new Transaction(bank, account, date, amount, balance, sig, content);
    }

    private static void requireBalanceIdentity(String key, String name, String account,
            String sender, long date) throws Exception {
        if (key == null || key.isEmpty() || name == null || name.isEmpty() || sender == null
                || sender.isEmpty() || date < 0 || name.indexOf('|') >= 0
                || account != null && (account.isEmpty() || account.indexOf('|') >= 0)
                || !key.equals(BalanceData.storageKey(name, account))) {
            throw invalid("invalid balance identity");
        }
    }

    private static void validateLegacyProducerVersion(Context context, JSONObject header)
            throws BackupManager.BackupException {
        if (!header.has("appVersionCode")) return;
        Object value;
        try {
            value = header.get("appVersionCode");
        } catch (Exception failure) {
            throw new BackupManager.BackupException(R.string.backup_error_unsupported);
        }
        // JSONObject represents integral JSON values as Integer or Long. Requiring that shape
        // keeps a decimal or string version from being silently truncated.
        if (!(value instanceof Integer) && !(value instanceof Long))
            throw new BackupManager.BackupException(R.string.backup_error_unsupported);
        BackupManager.validateProducerVersionCode(context, ((Number) value).longValue());
    }

    private static void requireTransaction(String bank, String account, long date, String sig,
            String content) throws Exception {
        if (bank == null || bank.isEmpty()) {
            throw invalid("invalid transaction");
        }
        try {
            TransactionStore.requireFieldLength(bank);
            TransactionStore.requireFieldLength(account);
            TransactionStore.requireFieldLength(sig);
            TransactionStore.requireFieldLength(content);
        } catch (IllegalArgumentException e) {
            throw invalid("transaction field too large");
        }
    }

    private static int once(int seen, int bit, String message) throws Exception {
        if ((seen & bit) != 0) throw invalid(message);
        return seen | bit;
    }

    private static String requiredString(JsonReader json) throws Exception {
        if (json.peek() != JsonToken.STRING) throw invalid("expected string");
        return json.nextString();
    }

    private static String optionalString(JsonReader json) throws Exception {
        if (json.peek() == JsonToken.NULL) {
            json.nextNull();
            return null;
        }
        return requiredString(json);
    }

    /** Accepts only the JSON integer grammar and a value representable by Java long. */
    private static long exactLong(JsonReader json) throws Exception {
        if (json.peek() != JsonToken.NUMBER) throw invalid("expected integer");
        String value = json.nextString();
        if (!value.matches("-?(0|[1-9][0-9]*)")) throw invalid("expected exact integer");
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw invalid("integer out of range");
        }
    }

    private static Long optionalLong(JsonReader json) throws Exception {
        if (json.peek() == JsonToken.NULL) {
            json.nextNull();
            return null;
        }
        return exactLong(json);
    }

    private static boolean requiredBoolean(JsonReader json) throws Exception {
        if (json.peek() != JsonToken.BOOLEAN) throw invalid("expected boolean");
        return json.nextBoolean();
    }

    private static Exception invalid(String message) {
        return new IllegalArgumentException(message);
    }

    private static boolean same(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private interface RowVisitor { void accept(String payload) throws Exception; }
    private interface CommitmentVisitor {
        void accept(long ordinal, Commitment definition) throws Exception;
    }
    private interface EventVisitor {
        void accept(long date, boolean settled) throws Exception;
    }
    private interface DeletionVisitor { void accept(String id) throws Exception; }

    /** Disposable encrypted input rows. Its only plaintext lifetime is one parser row. */
    private static final class InputStage implements AutoCloseable {
        final Context context;
        final String name;
        final Helper helper;
        final SQLiteDatabase db;
        final EncryptedRowCodec codec;
        final byte[] indexKey;
        final Mac index;
        long nextRow;
        long nextCommitment;
        long nextEvent;
        boolean hasTransfers;
        boolean inputCommitted;
        boolean closed;

        InputStage(Context context) throws Exception {
            this.context = context;
            name = DB_PREFIX + java.util.UUID.randomUUID().toString().replace('-', '_');
            helper = new Helper(context, name);
            SQLiteDatabase opened = null;
            EncryptedRowCodec openedCodec = null;
            byte[] secret = new byte[32];
            try {
                opened = helper.getWritableDatabase();
                opened.beginTransaction();
                openedCodec = EncryptedRowCodec.open(EncryptedRowCodec.createWrappedKey(),
                    INDEX_DOMAIN);
                new SecureRandom().nextBytes(secret);
                Mac madeIndex = Mac.getInstance("HmacSHA256");
                madeIndex.init(new SecretKeySpec(secret, "HmacSHA256"));
                db = opened;
                codec = openedCodec;
                indexKey = secret;
                index = madeIndex;
            } catch (Exception failure) {
                if (openedCodec != null) openedCodec.close();
                Arrays.fill(secret, (byte) 0);
                if (opened != null && opened.inTransaction()) opened.endTransaction();
                helper.close();
                context.deleteDatabase(name);
                throw failure;
            }
        }

        /** Rows larger than a cursor window are split into chunks and reassembled on read, so
         *  one very large record cannot overflow the cursor window. */
        void add(int kind, String payload) throws Exception {
            long ordinal = nextRow;
            nextRow = Math.incrementExact(nextRow);
            int start = 0;
            int seq = 0;
            do {
                int end = Math.min(payload.length(), start + ROW_CHUNK_CHARS);
                ContentValues values = new ContentValues();
                values.put("kind", kind);
                values.put("ordinal", ordinal);
                values.put("seq", seq);
                values.put("payload", codec.encrypt(payload.substring(start, end),
                    rowIdentity(kind, ordinal, seq)));
                db.insertOrThrow("rows", null, values);
                start = end;
                seq = Math.incrementExact(seq);
            } while (start < payload.length());
        }

        void addBalance(String key, String payload) throws Exception {
            ContentValues unique = new ContentValues();
            unique.put("key_digest", digest("balance\n" + key));
            try {
                db.insertOrThrow("balance_keys", null, unique);
            } catch (SQLiteConstraintException e) {
                throw invalid("duplicate balance key");
            }
            add(BALANCE, payload);
        }

        private String transferKey(Transaction t) {
            return digest("transfer\n" + TransferDecisions.identity(t));
        }

        void claimTransfer(Transaction t, boolean confirmed) {
            hasTransfers = true;
            String[] key = {transferKey(t)};
            db.execSQL("INSERT OR IGNORE INTO transfer_keys(id) VALUES (?)", key);
            if (confirmed) db.execSQL("UPDATE transfer_keys SET claims=claims+1 WHERE id=?", key);
        }

        void countTransfer(Transaction t, boolean incoming) {
            db.execSQL(incoming ? "UPDATE transfer_keys SET incoming=incoming+1 WHERE id=?"
                : "UPDATE transfer_keys SET merged=merged+1 WHERE id=?", new String[]{transferKey(t)});
        }

        boolean uniqueTransfer(Transaction t) {
            try (Cursor c = db.rawQuery("SELECT 1 FROM transfer_keys WHERE id=? AND claims<=1"
                    + " AND incoming=1 AND merged=1", new String[]{transferKey(t)})) {
                return c.moveToFirst();
            }
        }

        void addMetadata(int kind, String key, String payload) throws Exception {
            ContentValues unique = new ContentValues();
            unique.put("kind", kind);
            unique.put("key_digest", digest("metadata\n" + kind + "\n" + key));
            try {
                db.insertOrThrow("metadata_keys", null, unique);
            } catch (SQLiteConstraintException e) {
                throw invalid("duplicate metadata key");
            }
            add(kind, payload);
        }

        boolean hasMetadata(int kind, String key) {
            try (Cursor cursor = db.query("metadata_keys", new String[]{"kind"},
                    "kind=? AND key_digest=?", new String[]{Integer.toString(kind),
                        digest("metadata\n" + kind + "\n" + key)}, null, null, null, "1")) {
                return cursor.moveToFirst();
            }
        }

        long beginCommitment() throws Exception {
            long ordinal = nextCommitment;
            nextCommitment = Math.incrementExact(nextCommitment);
            return ordinal;
        }

        void addCommitmentDefinition(long ordinal, Commitment definition) throws Exception {
            ContentValues values = new ContentValues();
            values.put("ordinal", ordinal);
            values.put("id_digest", digest("commitment\n" + definition.id));
            String payload = codec.encrypt(definition.definitionJson().toString(),
                commitmentIdentity(ordinal));
            if (!definition.occurrenceAmounts.isEmpty()
                    && payload.length() > CommitmentStore.MAX_EDITED_DEFINITION_PAYLOAD)
                throw invalid("edited commitment definition too large");
            values.put("payload", payload);
            try {
                db.insertOrThrow("commitment_definitions", null, values);
            } catch (SQLiteConstraintException e) {
                throw invalid("duplicate commitment id");
            }
        }

        void addCommitmentEvent(long commitmentOrdinal, long date, boolean settled)
                throws Exception {
            String eventDigest = digest("event\n" + commitmentOrdinal + "\n" + date);
            try (Cursor cursor = db.query("commitment_events", new String[]{"payload"},
                    "event_digest=?", new String[]{eventDigest}, null, null, null, "1")) {
                if (cursor.moveToFirst()) {
                    JSONObject old = new JSONObject(codec.decrypt(cursor.getString(0),
                        eventIdentity(commitmentOrdinal, eventDigest)));
                    if (old.getLong("date") != date || old.getBoolean("settled") != settled)
                        throw invalid("conflicting settlement date");
                    return;
                }
            }
            JSONObject event = new JSONObject().put("date", date).put("settled", settled);
            ContentValues values = new ContentValues();
            long eventOrdinal = nextEvent;
            nextEvent = Math.incrementExact(nextEvent);
            values.put("commitment_ordinal", commitmentOrdinal);
            values.put("ordinal", eventOrdinal);
            values.put("event_digest", eventDigest);
            values.put("payload", codec.encrypt(event.toString(),
                eventIdentity(commitmentOrdinal, eventDigest)));
            db.insertOrThrow("commitment_events", null, values);
        }

        void addCommitmentDeletion(String id) throws Exception {
            ContentValues values = new ContentValues();
            String idDigest = digest("commitment_deletion\n" + id);
            values.put("id_digest", idDigest);
            values.put("payload", codec.encrypt(id, deletionIdentity(idDigest)));
            try {
                db.insertOrThrow("commitment_deletions", null, values);
            } catch (SQLiteConstraintException e) {
                throw invalid("duplicate commitment deletion");
            }
        }

        void addAlias(String from, String to) throws Exception {
            addAlias(from, to, false);
        }

        void addAccountRepairState(int kind, String key, boolean archived) throws Exception {
            String digest = digest("account-repair\n" + kind + "\n" + key);
            ContentValues values = new ContentValues();
            values.put("source_digest", digest);
            values.put("payload", codec.encrypt(new JSONObject().put("kind", kind)
                .put("key", key).put("archived", archived).toString(), aliasIdentity(digest)));
            try {
                db.insertOrThrow("aliases", null, values);
            } catch (SQLiteConstraintException duplicate) {
                throw invalid("duplicate account repair identity");
            }
        }

        Boolean accountRepairState(int kind, String key) throws Exception {
            String digest = digest("account-repair\n" + kind + "\n" + key);
            try (Cursor cursor = db.query("aliases", new String[]{"payload"}, "source_digest=?",
                    new String[]{digest}, null, null, null, "1")) {
                if (!cursor.moveToFirst()) return null;
                JSONObject row = new JSONObject(codec.decrypt(cursor.getString(0), aliasIdentity(digest)));
                if (row.getInt("kind") != kind || !key.equals(row.getString("key")))
                    throw invalid("account repair identity mismatch");
                return row.getBoolean("archived");
            }
        }

        void markMetadataRepairDestination(int kind, String key) throws Exception {
            if (metadataRepairDestination(kind, key)) return;
            String digest = digest("metadata-repair-destination\n" + kind + "\n" + key);
            ContentValues values = new ContentValues();
            values.put("source_digest", digest);
            values.put("payload", codec.encrypt(new JSONObject().put("kind", kind)
                .put("key", key).toString(), aliasIdentity(digest)));
            db.insertOrThrow("aliases", null, values);
        }

        boolean metadataRepairDestination(int kind, String key) throws Exception {
            String digest = digest("metadata-repair-destination\n" + kind + "\n" + key);
            try (Cursor cursor = db.query("aliases", new String[]{"payload"}, "source_digest=?",
                    new String[]{digest}, null, null, null, "1")) {
                if (!cursor.moveToFirst()) return false;
                JSONObject row = new JSONObject(codec.decrypt(cursor.getString(0), aliasIdentity(digest)));
                if (row.getInt("kind") != kind || !key.equals(row.getString("key")))
                    throw invalid("metadata repair destination mismatch");
                return true;
            }
        }

        void addRepairedAlias(String from, String to) throws Exception {
            addAlias(from, to, true);
        }

        private void addAlias(String from, String to, boolean repaired) throws Exception {
            if (from == null || to == null || from.isEmpty() || to.isEmpty())
                throw invalid("invalid transaction alias");
            if (from.equals(to) && !repaired) return;
            String sourceDigest = digest("alias\n" + from);
            boolean replace = false;
            try (Cursor cursor = db.query("aliases", new String[]{"payload"},
                    "source_digest=?", new String[]{sourceDigest}, null, null, null, "1")) {
                if (cursor.moveToFirst()) {
                    JSONObject old = new JSONObject(codec.decrypt(cursor.getString(0),
                        aliasIdentity(sourceDigest)));
                    if (!to.equals(old.getString("to")))
                        throw invalid("conflicting transaction alias");
                    // Two old interpretations can prove the same survivor. The additive route is
                    // the stronger preservation requirement, irrespective of callback order.
                    if (old.optBoolean("repaired") || !repaired) return;
                    replace = true;
                }
            }
            ContentValues values = new ContentValues();
            values.put("source_digest", sourceDigest);
            values.put("payload", codec.encrypt(new JSONObject().put("from", from)
                .put("to", to).put("repaired", repaired).toString(), aliasIdentity(sourceDigest)));
            if (replace) db.update("aliases", values, "source_digest=?", new String[]{sourceDigest});
            else db.insertOrThrow("aliases", null, values);
        }

        String resolveAlias(String source) throws Exception {
            return aliasDestination(source, false);
        }

        String repairedDestination(String source) throws Exception {
            return aliasDestination(source, true);
        }

        private String aliasDestination(String source, boolean repaired) throws Exception {
            // A merge alias targets the surviving stored row directly. TransactionStore never
            // replaces a survivor, so following chains or retaining an in-memory alias set would
            // both be unnecessary and could remap a valid survivor's own metadata incorrectly.
            String sourceDigest = digest("alias\n" + source);
            try (Cursor cursor = db.query("aliases", new String[]{"payload"},
                    "source_digest=?", new String[]{sourceDigest}, null, null, null, "1")) {
                if (!cursor.moveToFirst()) return repaired ? null : source;
                JSONObject alias = new JSONObject(codec.decrypt(cursor.getString(0),
                    aliasIdentity(sourceDigest)));
                if (!source.equals(alias.getString("from")))
                    throw invalid("transaction alias mismatch");
                if (alias.optBoolean("repaired") != repaired) return repaired ? null : source;
                return alias.getString("to");
            }
        }

        void commitInput() {
            if (inputCommitted) return;
            db.setTransactionSuccessful();
            db.endTransaction();
            inputCommitted = true;
        }

        void forEach(int kind, RowVisitor visitor) throws Exception {
            try (Cursor cursor = db.query("rows", new String[]{"ordinal", "seq", "payload"}, "kind=?",
                    new String[]{Integer.toString(kind)}, null, null, "ordinal ASC, seq ASC")) {
                long current = Long.MIN_VALUE;
                StringBuilder assembled = new StringBuilder();
                int expectedSeq = 0;
                while (cursor.moveToNext()) {
                    long ordinal = cursor.getLong(0);
                    int seq = cursor.getInt(1);
                    if (ordinal != current) {
                        if (current != Long.MIN_VALUE) throw invalid("missing staged row chunk");
                        current = ordinal;
                        expectedSeq = 0;
                    }
                    if (seq != expectedSeq) throw invalid("missing staged row chunk");
                    expectedSeq = Math.incrementExact(expectedSeq);
                    assembled.append(codec.decrypt(cursor.getString(2),
                        rowIdentity(kind, ordinal, seq)));
                    if (cursor.isLast() || peekOrdinal(cursor) != current) {
                        visitor.accept(assembled.toString());
                        assembled.setLength(0);
                        current = Long.MIN_VALUE;
                    }
                }
                if (current != Long.MIN_VALUE) throw invalid("missing staged row chunk");
            }
        }

        private static long peekOrdinal(Cursor cursor) throws Exception {
            if (!cursor.moveToNext()) return Long.MIN_VALUE;
            long next = cursor.getLong(0);
            cursor.moveToPrevious();
            return next;
        }

        void forEachCommitment(CommitmentVisitor visitor) throws Exception {
            try (Cursor cursor = db.query("commitment_definitions",
                    new String[]{"ordinal", "payload"}, null, null, null, null, "ordinal ASC")) {
                while (cursor.moveToNext()) {
                    long ordinal = cursor.getLong(0);
                    JSONObject payload = new JSONObject(codec.decrypt(cursor.getString(1),
                        commitmentIdentity(ordinal)));
                    Commitment definition = Commitment.fromJson(payload);
                    if (definition == null) throw invalid("invalid staged commitment");
                    visitor.accept(ordinal, definition);
                }
            }
        }

        void forEachCommitmentDeletion(DeletionVisitor visitor) throws Exception {
            try (Cursor cursor = db.query("commitment_deletions",
                    new String[]{"id_digest", "payload"}, null, null, null, null,
                    "rowid ASC")) {
                while (cursor.moveToNext()) {
                    String idDigest = cursor.getString(0);
                    String id = codec.decrypt(cursor.getString(1), deletionIdentity(idDigest));
                    if (id == null || id.isEmpty()
                            || !idDigest.equals(digest("commitment_deletion\n" + id)))
                        throw invalid("invalid staged commitment deletion");
                    visitor.accept(id);
                }
            }
        }

        void forEachCommitmentEvent(long commitmentOrdinal, EventVisitor visitor) throws Exception {
            try (Cursor cursor = db.query("commitment_events",
                    new String[]{"event_digest", "payload"},
                    "commitment_ordinal=?", new String[]{Long.toString(commitmentOrdinal)},
                    null, null, "ordinal ASC")) {
                while (cursor.moveToNext()) {
                    String eventDigest = cursor.getString(0);
                    JSONObject event = new JSONObject(codec.decrypt(cursor.getString(1),
                        eventIdentity(commitmentOrdinal, eventDigest)));
                    long date = Commitment.exactLong(event.get("date"));
                    Object state = event.get("settled");
                    if (date <= 0 || !(state instanceof Boolean) || !eventDigest.equals(
                            digest("event\n" + commitmentOrdinal + "\n" + date)))
                        throw invalid("invalid staged settlement");
                    visitor.accept(date, (Boolean) state);
                }
            }
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            if (!inputCommitted) {
                try { db.endTransaction(); } catch (Exception ignored) { }
            }
            codec.close();
            Arrays.fill(indexKey, (byte) 0);
            helper.close();
            context.deleteDatabase(name);
        }

        private String digest(String value) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            try {
                return Base64.encodeToString(index.doFinal(bytes), Base64.NO_WRAP);
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }

    }

    /** Staged row chunks stay well under the cursor window; rows reassemble per ordinal. */
    private static final int ROW_CHUNK_CHARS = 256 * 1024;

    private static String rowIdentity(int kind, long ordinal) {
        return "row\n" + kind + "\n" + ordinal + "\n0";
    }

    private static String rowIdentity(int kind, long ordinal, int seq) {
        return "row\n" + kind + "\n" + ordinal + "\n" + seq;
    }

    private static String commitmentIdentity(long ordinal) {
        return "commitment\n" + ordinal;
    }

    private static String eventIdentity(long ordinal, String digest) {
        return "event\n" + ordinal + "\n" + digest;
    }

    private static String deletionIdentity(String digest) {
        return "commitment_deletion\n" + digest;
    }

    private static String aliasIdentity(String digest) {
        return "alias\n" + digest;
    }

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context, String name) { super(context, name, null, 1); }

        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE rows (kind INTEGER NOT NULL, ordinal INTEGER NOT NULL,"
                + " seq INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(kind, ordinal, seq))");
            db.execSQL("CREATE TABLE balance_keys (key_digest TEXT PRIMARY KEY)");
            db.execSQL("CREATE TABLE transfer_keys (id TEXT PRIMARY KEY, claims INTEGER DEFAULT 0,"
                + " incoming INTEGER DEFAULT 0, merged INTEGER DEFAULT 0)");
            db.execSQL("CREATE TABLE metadata_keys (kind INTEGER NOT NULL,"
                + " key_digest TEXT NOT NULL, PRIMARY KEY(kind, key_digest))");
            db.execSQL("CREATE TABLE commitment_definitions (ordinal INTEGER PRIMARY KEY,"
                + " id_digest TEXT NOT NULL UNIQUE, payload TEXT NOT NULL)");
            db.execSQL("CREATE TABLE commitment_events (commitment_ordinal INTEGER NOT NULL,"
                + " ordinal INTEGER NOT NULL, event_digest TEXT NOT NULL UNIQUE,"
                + " payload TEXT NOT NULL, PRIMARY KEY(commitment_ordinal, ordinal))");
            db.execSQL("CREATE TABLE commitment_deletions (id_digest TEXT PRIMARY KEY,"
                + " payload TEXT NOT NULL)");
            db.execSQL("CREATE INDEX commitment_events_owner ON commitment_events(commitment_ordinal, ordinal)");
            db.execSQL("CREATE TABLE aliases (source_digest TEXT PRIMARY KEY, payload TEXT NOT NULL)");
        }

        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            throw new IllegalStateException("unsupported backup staging schema");
        }
    }
}
