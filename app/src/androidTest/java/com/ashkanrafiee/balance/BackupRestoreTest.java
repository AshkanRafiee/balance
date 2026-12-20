package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.security.spec.KeySpec;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Tests for the encrypted backup / restore feature: file format, tamper and wrong-password
 * rejection, and the newest-wins merge used on restore.
 */
@RunWith(AndroidJUnit4.class)
public class BackupRestoreTest {

    private static final long T = 1_000_000_000L;
    private static final String PASSWORD = "correct horse battery staple";
    private static byte[] productionBackup;

    private Context ctx;

    @Before public void setUp() throws Exception {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        DataGeneration.clearForTests(ctx);
        BalanceData.reset(ctx, true);
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After public void tearDown() throws Exception {
        BalanceData.reset(ctx, true);
        DataGeneration.clearForTests(ctx);
    }

    private File file(String name) {
        File f = new File(ctx.getCacheDir(), name);
        f.delete();
        return f;
    }

    private Uri uri(String name) {
        return Uri.fromFile(file(name));
    }

    private static Bank bank(String name, long amount, long date) {
        return new Bank(name, amount, date, name);
    }

    private LinkedHashMap<String, Bank> map(Bank... banks) {
        LinkedHashMap<String, Bank> m = new LinkedHashMap<>();
        for (Bank b : banks) m.put(b.name, b);
        return m;
    }

    private byte[] readFile(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            assertEquals(buf.length, off);
            return buf;
        }
    }

    /** Callers seed the same Tejarat snapshot; only cloned production ciphertext is shared. */
    private byte[] productionBackupBytes() throws Exception {
        synchronized (BackupRestoreTest.class) {
            if (productionBackup == null) {
                File fixture = file("production-header-fixture.balance");
                try {
                    BackupManager.create(ctx, Uri.fromFile(fixture), PASSWORD);
                    productionBackup = readFile(fixture);
                } finally {
                    fixture.delete();
                }
            }
            return productionBackup.clone();
        }
    }

    private File productionBackupFile(String name) throws Exception {
        File f = file(name);
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(productionBackupBytes());
        }
        return f;
    }

    // ============================================================
    // Round trip
    // ============================================================

    @Test public void roundTrip_restoresAllBalances() throws Exception {
        BalanceData.write(ctx, map(
            bank("Tejarat", 1_000_000L, T + 1000),
            bank("Saman", 5_000_000L, T + 2000),
            bank("Pasargad", 3_000_000L, T + 3000)));

        Uri u = uri("roundtrip.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);

        BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);
        assertEquals(3, res.added);
        assertEquals(0, res.updated);

        LinkedHashMap<String, Bank> out = BalanceData.read(ctx);
        assertEquals(3, out.size());
        assertEquals(1_000_000L, out.get("Tejarat").amount);
        assertEquals(T + 1000, out.get("Tejarat").date);
        assertEquals(5_000_000L, out.get("Saman").amount);
        assertEquals(3_000_000L, out.get("Pasargad").amount);
    }

    @Test public void roundTrip_emptyDataCreatesRestorableFile() throws Exception {
        Uri u = uri("empty.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);
        assertEquals(0, res.added);
        assertEquals(0, res.updated);
        assertTrue(BalanceData.read(ctx).isEmpty());
    }

    @Test public void roundTrip_accountCompositeKeys_survive() throws Exception {
        LinkedHashMap<String, Bank> m = new LinkedHashMap<>();
        m.put("Mellat|1110000222", new Bank("Mellat", 2_000_000L, T + 1000, "x", "1110000222"));
        BalanceData.write(ctx, m);

        LinkedHashMap<String, Bank> out = BalanceData.read(ctx);
        assertEquals(1, out.size());
        Bank b = out.get("Mellat|1110000222");
        assertEquals("Mellat", b.name);
        assertEquals("1110000222", b.account);
        assertEquals(2_000_000L, b.amount);

        LinkedHashMap<String, Bank> parsed =
            BalanceData.deserialize(BalanceData.serialize(out));
        assertEquals("Mellat", parsed.get("Mellat|1110000222").name);
        assertEquals("1110000222", parsed.get("Mellat|1110000222").account);
    }

    @Test public void roundTrip_accountLessBank_keepsPlainKey() throws Exception {
        LinkedHashMap<String, Bank> m = new LinkedHashMap<>();
        m.put("Tejarat", new Bank("Tejarat", 1_000_000L, T + 1000, "x"));
        BalanceData.write(ctx, m);

        LinkedHashMap<String, Bank> out = BalanceData.read(ctx);
        assertEquals(1, out.size());
        assertNull(out.get("Tejarat").account);
        assertNull(BalanceData.deserialize(BalanceData.serialize(out))
            .get("Tejarat").account);
    }

    @Test public void roundTrip_transactions_withAccount() throws Exception {
        List<Transaction> txs = new ArrayList<>();
        txs.add(new Transaction("Mellat", "1110000222", T + 1000, -500_000L, null));
        BalanceData.writeTransactions(ctx, txs);

        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(1, out.size());
        assertEquals("Mellat", out.get(0).bank);
        assertEquals("1110000222", out.get(0).account);

        List<Transaction> parsed = BalanceData.deserializeTransactions(
            BalanceData.serializeTransactions(out));
        assertEquals("1110000222", parsed.get(0).account);
    }

    @Test public void roundTrip_reportedBalance_isStoredAndReadBack() throws Exception {
        // The reported balance is what makes unaccounted money detectable at all, so it has to
        // survive the store intact — including its exact value at the scale banks report.
        List<Transaction> txs = new ArrayList<>();
        txs.add(new Transaction("Mellat", "1110000222", T + 1000, -500_000L, 1_234_567_890L,
            "sig", "content"));
        txs.add(new Transaction("Mellat", "1110000222", T + 2000, 5_000_000L, 1_229_567_890L,
            "sig2", "content2"));
        BalanceData.writeTransactions(ctx, txs);

        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(2, out.size());
        assertEquals(Long.valueOf(1_234_567_890L), out.get(0).balance);
        assertEquals(Long.valueOf(1_229_567_890L), out.get(1).balance);

        List<Transaction> parsed = BalanceData.deserializeTransactions(
            BalanceData.serializeTransactions(out));
        assertEquals(Long.valueOf(1_234_567_890L), parsed.get(0).balance);
        assertEquals(Long.valueOf(1_229_567_890L), parsed.get(1).balance);
    }

    @Test public void roundTrip_zeroAndNegativeBalances_areNotMistakenForAbsent() throws Exception {
        // Zero and negative balances are ordinary states of an account, and a `!= 0` test anywhere
        // would quietly drop the very statements that prove a gap.
        List<Transaction> txs = new ArrayList<>();
        txs.add(new Transaction("Mellat", "1", T + 1000, 0L, 0L, "a", null));
        txs.add(new Transaction("Mellat", "1", T + 2000, -1L, -1L, "b", null));
        BalanceData.writeTransactions(ctx, txs);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(Long.valueOf(0L), out.get(0).balance);
        assertEquals(Long.valueOf(-1L), out.get(1).balance);
        assertEquals(Long.valueOf(0L), BalanceData.deserializeTransactions(
            BalanceData.serializeTransactions(out)).get(0).balance);
    }

    @Test public void roundTrip_transactionWithoutBalance_staysAbsent() throws Exception {
        // A message that stated no balance must keep stating none: inventing a zero here would
        // make every such message look like a balance witness and fabricate gaps between them.
        List<Transaction> txs = new ArrayList<>();
        txs.add(new Transaction("Mellat", "1110000222", T + 1000, -500_000L, null));
        BalanceData.writeTransactions(ctx, txs);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertNull(out.get(0).balance);
        assertNull(BalanceData.deserializeTransactions(
            BalanceData.serializeTransactions(out)).get(0).balance);
    }

    @Test public void roundTrip_jsonWithoutTheBalanceField_stillParses() throws Exception {
        // A backup written by an older build has no "bal" key at all. It has to load as before,
        // which is what keeps existing backups restorable across this upgrade.
        String legacy = "{\"transactions\":[{\"bank\":\"Mellat\",\"account\":\"1110000222\","
            + "\"date\":" + (T + 1000) + ",\"amount\":-500000,\"sig\":\"abc\",\"content\":\"c\"}]}";
        List<Transaction> out = BalanceData.deserializeTransactions(legacy);
        assertEquals(1, out.size());
        assertEquals("Mellat", out.get(0).bank);
        assertEquals("1110000222", out.get(0).account);
        assertEquals(-500_000L, out.get(0).amount);
        assertNull(out.get(0).balance);
    }

    @Test public void roundTrip_reportedBalance_survivesAnEncryptedBackup() throws Exception {
        // Backup and restore go through the same serializer, so a balance has to come back through
        // the encrypted file too — otherwise a restored install would lose the ability to detect
        // anything until the next full rescan.
        List<Transaction> txs = new ArrayList<>();
        txs.add(new Transaction("Mellat", "1110000222", T + 1000, -500_000L, 987_654_321L,
            "sig", "content"));
        BalanceData.writeTransactions(ctx, txs);
        Uri u = uri("withbalance.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        assertTrue(BalanceData.readTransactions(ctx).isEmpty());

        BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(1, out.size());
        assertEquals(Long.valueOf(987_654_321L), out.get(0).balance);
        assertEquals("sig", out.get(0).sig);
    }

    @Test public void headerCarriesSelfDescribingEncryptionParameters() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        byte[] bytes = productionBackupBytes();
        assertEquals("BALNCEBK", new String(bytes, 0, 8, StandardCharsets.US_ASCII));
        assertEquals(1, bytes[8] & 0xFF);
        int headerLen = ((bytes[9] & 0xFF) << 24) | ((bytes[10] & 0xFF) << 16)
            | ((bytes[11] & 0xFF) << 8) | (bytes[12] & 0xFF);
        String header = new String(bytes, 13, headerLen, StandardCharsets.UTF_8);
        android.util.Log.i("BackupRestoreTest", "header JSON bytes=" + header.length());
        org.json.JSONObject h = new org.json.JSONObject(header);
        assertEquals(1, h.getInt("format"));
        assertEquals(600000, h.getJSONObject("kdf").getInt("iterations"));
        assertEquals("PBKDF2WithHmacSHA256", h.getJSONObject("kdf").getString("algorithm"));
        assertEquals(256, h.getJSONObject("kdf").getInt("keyBits"));
        assertEquals("AES/GCM/NoPadding", h.getJSONObject("cipher").getString("algorithm"));
        assertEquals(128, h.getJSONObject("cipher").getInt("tagBits"));
        assertTrue(h.getJSONObject("kdf").has("salt"));
        assertTrue(h.getJSONObject("cipher").has("iv"));
        assertEquals(BackupManager.appVersionCode(ctx), h.getInt("appVersionCode"));
        assertTrue(bytes.length > 13 + headerLen);
    }

    @Test public void newLegacyHeaderCarriesNumericProducerVersionCode() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        byte[] bytes = productionBackupBytes();
        int headerLen = ((bytes[9] & 0xFF) << 24) | ((bytes[10] & 0xFF) << 16)
            | ((bytes[11] & 0xFF) << 8) | (bytes[12] & 0xFF);
        org.json.JSONObject header = new org.json.JSONObject(
            new String(bytes, 13, headerLen, StandardCharsets.UTF_8));
        assertEquals(BackupManager.appVersionCode(ctx), header.getInt("appVersionCode"));
    }

    // ============================================================
    // Rejection paths
    // ============================================================

    @Test public void wrongPassword_isRejected() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        Uri u = uri("wrongpw.balance");
        BackupManager.create(ctx, u, PASSWORD);

        try {
            BackupManager.restore(ctx, u, "not the password");
            fail("wrong password must fail");
        } catch (BackupManager.BackupException e) {
            assertEquals(R.string.backup_error_password, e.resId);
        }
        // The pre-existing balance must be untouched (restore is rejected, nothing merged).
        assertEquals(1, BalanceData.read(ctx).size());
    }

    @Test public void randomFile_isRejected() throws Exception {
        File f = file("random.balance");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write("this is not a balance backup file".getBytes(StandardCharsets.UTF_8));
        }
        try {
            BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
            fail("non-backup file must be rejected");
        } catch (BackupManager.BackupException e) {
            assertEquals(R.string.backup_error_not_backup, e.resId);
        }
    }

    @Test public void newerFormatVersion_isRejected() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("futuristic.balance");
        byte[] bytes = readFile(f);
        bytes[8] = 99;
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(bytes);
        }
        try {
            BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
            fail("future format must be rejected");
        } catch (BackupManager.BackupException e) {
            assertEquals(R.string.backup_error_unsupported, e.resId);
        }
    }

    @Test public void newerLegacyProducerVersion_isRejectedBeforePublication() throws Exception {
        BalanceData.write(ctx, map(bank("Local", 7L, T + 1000)));
        String payload = "{\"payloadFormat\":1,\"balances\":{"
            + "\"Tejarat\":{\"amount\":1000000,\"date\":" + (T + 2000)
            + ",\"sender\":\"Tejarat\"}}}";
        File f = file("newer-legacy-producer.balance");
        writeLegacyBackup(f, payload, PASSWORD, BackupManager.appVersionCode(ctx) + 1);

        try {
            BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
            fail("a newer legacy producer must be rejected");
        } catch (BackupManager.BackupException e) {
            assertEquals(R.string.backup_error_newer_version, e.resId);
        }
        assertEquals(1, BalanceData.read(ctx).size());
        assertEquals(7L, BalanceData.read(ctx).get("Local").amount);
    }

    @Test public void tamperedCiphertext_isRejected() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("tampered.balance");
        byte[] bytes = readFile(f);
        int last = bytes.length - 1;
        bytes[last] ^= 0xFF;
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(bytes);
        }
        try {
            BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
            fail("tampered ciphertext must be rejected");
        } catch (BackupManager.BackupException e) {
            assertEquals(R.string.backup_error_password, e.resId);
        }
    }

    @Test public void tamperedHeader_isRejected() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("tamperedHeader.balance");
        byte[] bytes = readFile(f);
        int headerLen = ((bytes[9] & 0xFF) << 24) | ((bytes[10] & 0xFF) << 16)
            | ((bytes[11] & 0xFF) << 8) | (bytes[12] & 0xFF);
        // Change exactly the iterations field to another accepted work factor. The header remains
        // structurally valid, so rejection must come from authentication rather than validation.
        String header = new String(bytes, 13, headerLen, StandardCharsets.UTF_8);
        String target = "\"iterations\":600000";
        int pos = header.indexOf(target);
        assertTrue("production header must contain the intended mutation target", pos >= 0);
        int digit = 13 + header.substring(0, pos).getBytes(StandardCharsets.UTF_8).length
            + target.length() - 1;
        assertEquals('0', bytes[digit]);
        bytes[digit] = '1';
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(bytes);
        }
        try {
            BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
            fail("tampered header must be rejected");
        } catch (BackupManager.BackupException e) {
            assertEquals(R.string.backup_error_password, e.resId);
        }
    }

    // ---- hostile header parameters must be bounded before any key derivation runs -------

    private BackupManager.BackupException restoreExpecting(Mutator mutate, File f) throws Exception {
        byte[] bytes = readFile(f);
        byte[] mutated = mutate.apply(bytes);
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(mutated);
        }
        try {
            BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
            fail("hostile header must be rejected as unsupported");
        } catch (BackupManager.BackupException e) {
            return e;
        }
        return null;
    }

    private interface Mutator { byte[] apply(byte[] b) throws Exception; }

    /** Rewrites a field inside one header section (e.g. "kdf"/"iterations") and re-serializes it. */
    private byte[] rewriteHeaderField(byte[] bytes, String section, String field, Object value) throws Exception {
        int headerLen = ((bytes[9] & 0xFF) << 24) | ((bytes[10] & 0xFF) << 16)
            | ((bytes[11] & 0xFF) << 8) | (bytes[12] & 0xFF);
        org.json.JSONObject h = new org.json.JSONObject(
            new String(bytes, 13, headerLen, StandardCharsets.UTF_8));
        h.getJSONObject(section).put(field, value);
        byte[] newHeader = h.toString().getBytes(StandardCharsets.UTF_8);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(bytes, 0, 9);
        out.write((newHeader.length >> 24) & 0xFF);
        out.write((newHeader.length >> 16) & 0xFF);
        out.write((newHeader.length >> 8) & 0xFF);
        out.write(newHeader.length & 0xFF);
        out.write(newHeader);
        out.write(bytes, 13 + headerLen, bytes.length - (13 + headerLen));
        return out.toByteArray();
    }

    @Test public void hostileIterations_aboveCap_isRejectedBeforeDerivation() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("hostileIter.balance");
        BackupManager.BackupException e = restoreExpecting(
            b -> rewriteHeaderField(b, "kdf", "iterations", Integer.MAX_VALUE / 2), f);
        assertEquals(R.string.backup_error_unsupported, e.resId);
    }

    @Test public void hostileZeroIterations_isRejected() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("hostileZeroIter.balance");
        assertEquals(R.string.backup_error_unsupported,
            restoreExpecting(b -> rewriteHeaderField(b, "kdf", "iterations", 0), f).resId);
    }

    @Test public void hostileHugeKeyBits_isRejectedBeforeDerivation() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("hostileKeyBits.balance");
        assertEquals(R.string.backup_error_unsupported,
            restoreExpecting(b -> rewriteHeaderField(b, "kdf", "keyBits", Integer.MAX_VALUE), f).resId);
    }

    @Test public void hostileOddKeyBits_isRejected() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("hostileOddKeyBits.balance");
        assertEquals(R.string.backup_error_unsupported,
            restoreExpecting(b -> rewriteHeaderField(b, "kdf", "keyBits", 123), f).resId);
    }

    @Test public void hostileTagBits_isRejected() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("hostileTagBits.balance");
        assertEquals(R.string.backup_error_unsupported,
            restoreExpecting(b -> rewriteHeaderField(b, "cipher", "tagBits", 256), f).resId);
    }

    @Test public void hostileIvLength_isRejected() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("hostileIv.balance");
        assertEquals(R.string.backup_error_unsupported,
            restoreExpecting(b -> rewriteHeaderField(b, "cipher", "iv",
                android.util.Base64.encodeToString(new byte[16], android.util.Base64.NO_WRAP)), f).resId);
    }

    @Test public void hostileOversizedSalt_isRejectedBeforeDerivation() throws Exception {
        // A 1 MB KDF salt would multiply the PBKDF2 work factor enormously if it ever reached
        // derivation, so it must be rejected up front, before any key is derived.
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        File f = productionBackupFile("hostileSalt.balance");
        byte[] huge = new byte[1024 * 1024];
        new java.security.SecureRandom().nextBytes(huge);
        String b64 = android.util.Base64.encodeToString(huge, android.util.Base64.NO_WRAP);
        assertEquals(R.string.backup_error_unsupported,
            restoreExpecting(b -> rewriteHeaderField(b, "kdf", "salt", b64), f).resId);
    }

    @Test public void legacyPayloadWithLargeField_restoresItsLargeRecord() throws Exception {
        // A single SMS-derived value stays far below the 1 MiB per-field memory-safety bound
        // while still spanning many 64 KiB frames and staged row chunks; total history size
        // remains uncapped.
        String content = repeated('x', 512 * 1024);
        String payload = "{\"payloadFormat\":2,\"balances\":{},\"transactions\":{"
            + "\"transactions\":[{\"bank\":\"LargeBank\",\"date\":" + (T + 1)
            + ",\"amount\":-1,\"content\":\"" + content + "\"}]}}";
        File f = file("large-legacy.balance");
        writeLegacyBackup(f, payload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        List<Transaction> restored = BalanceData.readTransactions(ctx);
        assertEquals(1, restored.size());
        assertEquals(content, restored.get(0).content);
    }

    // ============================================================
    // Merge semantics (newest wins per bank, never summed)
    // ============================================================

    @Test public void merge_keepsNewestPerBank_addsUnknownBanks() throws Exception {
        // Backup holds: a bank never seen before (Saman, Pasargad) and one older than current (Tejarat).
        {
            BalanceData.write(ctx, map(
                bank("Tejarat", 2_000_000L, T + 2000),
                bank("Saman", 9_000_000L, T + 3000),
                bank("Pasargad", 3_000_000L, T + 1500)));
            Uri u = uri("merge1.balance");
            BackupManager.create(ctx, u, PASSWORD);

            BalanceData.reset(ctx, true);
            // Current holds: an older Tejarat (backup is newer) and a bank missing from the backup.
            BalanceData.write(ctx, map(
                bank("Tejarat", 1_000_000L, T + 1000),
                bank("Melat", 4_000_000L, T + 2500)));

            BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);

            assertEquals(2, res.added);    // Saman + Pasargad appear from the backup
            assertEquals(1, res.updated);  // Tejarat updated to the newer backup value
            LinkedHashMap<String, Bank> out = BalanceData.read(ctx);
            assertEquals(4, out.size());
            assertEquals(2_000_000L, out.get("Tejarat").amount);  // NOT 1M+2M summed
            assertEquals(T + 2000, out.get("Tejarat").date);
            assertEquals(9_000_000L, out.get("Saman").amount);
            assertEquals(3_000_000L, out.get("Pasargad").amount);
            assertEquals(4_000_000L, out.get("Melat").amount);    // current bank untouched
        }
    }

    @Test public void merge_backupNewerThanCurrent_wins() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        Uri u = uri("merge2.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        BalanceData.write(ctx, map(bank("Tejarat", 500_000L, T + 500)));

        BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);
        assertEquals(0, res.added);
        assertEquals(1, res.updated);
        assertEquals(1_000_000L, BalanceData.read(ctx).get("Tejarat").amount);
    }

    @Test public void merge_currentNewerThanBackup_keepsCurrent() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000)));
        Uri u = uri("merge3.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        BalanceData.write(ctx, map(bank("Tejarat", 7_000_000L, T + 9999)));

        BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);
        assertEquals(0, res.added);
        assertEquals(0, res.updated);
        assertTrue(!res.changed());
        assertEquals(7_000_000L, BalanceData.read(ctx).get("Tejarat").amount);
    }

    @Test public void merge_sameDate_keepsCurrent() throws Exception {
        BalanceData.write(ctx, map(bank("Tejarat", 1_000_000L, T + 1000),
            bank("Saman", 2_000_000L, T + 2000)));
        Uri u = uri("merge4.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        BalanceData.write(ctx, map(new Bank("Tejarat", 7_000_000L, T + 1000, "local-sender")));

        BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);
        assertEquals(1, res.added);
        assertEquals(0, res.updated);
        LinkedHashMap<String, Bank> restored = BalanceData.read(ctx);
        assertEquals(2, restored.size());
        assertEquals(7_000_000L, restored.get("Tejarat").amount);
        assertEquals("local-sender", restored.get("Tejarat").sender);
        assertEquals(T + 1000, restored.get("Tejarat").date);
        assertEquals(2_000_000L, restored.get("Saman").amount);
    }

    @Test public void merge_accountCompositeKeys_keepsAccountsSeparate() throws Exception {
        // Accounts of one bank are distinct storage keys, so a restore must never conflate them:
        // a newer backup of account 222 updates only that composite key, while another account of the
        // same bank, and the bank's account-less slot, remain their own entries.
        LinkedHashMap<String, Bank> backupMap = new LinkedHashMap<>();
        backupMap.put("Mellat|1110000222", new Bank("Mellat", 2_000_000L, T + 3000, "x", "1110000222"));
        backupMap.put("Mellat|1110000333", new Bank("Mellat", 9_000_000L, T + 2500, "x", "1110000333"));
        BalanceData.write(ctx, backupMap);
        Uri u = uri("composite.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        LinkedHashMap<String, Bank> current = new LinkedHashMap<>();
        current.put("Mellat|1110000222", new Bank("Mellat", 1_000_000L, T + 1000, "x", "1110000222"));
        current.put("Mellat", new Bank("Mellat", 4_000_000L, T + 2000, "x"));
        BalanceData.write(ctx, current);

        BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);

        assertEquals(1, res.added);     // account 333 never seen before
        assertEquals(1, res.updated);   // account 222 replaced by the newer backup value
        LinkedHashMap<String, Bank> out = BalanceData.read(ctx);
        assertEquals(3, out.size());
        assertEquals(2_000_000L, out.get("Mellat|1110000222").amount);
        assertEquals(9_000_000L, out.get("Mellat|1110000333").amount);
        assertEquals(4_000_000L, out.get("Mellat").amount);  // account-less slot kept
    }

    @Test public void restore_legacyWepodBalancesMergeByAccountBeforeCountingChanges()
            throws Exception {
        LinkedHashMap<String, Bank> local = new LinkedHashMap<>();
        local.put("Pasargad|123", new Bank("Pasargad", 10, T, "local", "123"));
        local.put("Pasargad", bank("Pasargad", 20, T));
        BalanceData.write(ctx, local);
        File backup = file("legacy-wepod.balance");
        // Old payloads inferred both the name and account from the key.
        writeLegacyBackup(backup, "{\"payloadFormat\":1,\"balances\":{"
            + "\"Wepod|123\":{\"amount\":30,\"date\":" + (T + 2) + ",\"sender\":\"wp\"},"
            + "\"Pasargad|123\":{\"amount\":40,\"date\":" + (T + 1) + ",\"sender\":\"p\"},"
            + "\"Wepod|456\":{\"amount\":90,\"date\":" + T + ",\"sender\":\"wp\"},"
            + "\"Pasargad|456\":{\"amount\":0,\"date\":" + T + ",\"sender\":\"p\"},"
            + "\"Wepod\":{\"amount\":50,\"date\":" + (T + 3) + ",\"sender\":\"wp\"}}}",
            PASSWORD);

        Uri uri = Uri.fromFile(backup);
        BackupManager.RestoreResult result = BackupManager.restore(ctx, uri, PASSWORD);
        assertEquals(1, result.updated);
        assertEquals(2, result.added);
        LinkedHashMap<String, Bank> balances = BalanceData.read(ctx);
        assertEquals(4, balances.size());
        assertEquals(0, balances.get("Pasargad|456").amount);
        Bank identified = balances.get("Pasargad|123");
        assertEquals("Pasargad", identified.name);
        assertEquals("123", identified.account);
        assertEquals("wp", identified.sender);
        assertEquals(30L, identified.amount);
        assertEquals(20L, balances.get("Pasargad").amount);
        assertEquals(50L, balances.get("Wepod").amount);
        assertFalse(BackupManager.restore(ctx, uri, PASSWORD).changed());
    }

    @Test public void restore_legacyPayloadWithoutTransactions_restoresBalancesOnly() throws Exception {
        // Versions before transactions were recorded wrote payloads with only a "balances" object
        // (payloadFormat 1). A restore must still accept them, restore the balances, and leave any
        // locally scanned history untouched.
        String legacyPayload = "{\"payloadFormat\":1,\"balances\":{"
            + "\"Tejarat\":{\"amount\":1000000,\"date\":" + (T + 1000)
            + ",\"sender\":\"x\"}}}";
        File f = file("legacy.balance");
        writeLegacyBackup(f, legacyPayload, PASSWORD);

        BalanceData.writeTransactions(ctx, Arrays.asList(
            new Transaction("Melat", T + 200, -50_000L, "sig-local")));

        BackupManager.RestoreResult res = BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        assertEquals(1, res.added);
        assertEquals(0, res.updated);
        LinkedHashMap<String, Bank> out = BalanceData.read(ctx);
        assertEquals(1, out.size());
        assertEquals(1_000_000L, out.get("Tejarat").amount);

        List<Transaction> txs = BalanceData.readTransactions(ctx);
        assertEquals(1, txs.size());
        assertEquals(-50_000L, txs.get(0).amount);
        assertEquals("Melat", txs.get(0).bank);
    }

    private static String repeated(char value, int count) {
        char[] out = new char[count];
        java.util.Arrays.fill(out, value);
        return new String(out);
    }

    /** Writes a balances-only (payloadFormat 1) backup exactly as older releases produced them:
     *  same header shape, KDF and cipher, but no "transactions" section in the payload. */
    private void writeLegacyBackup(File f, String payloadJson, String password) throws Exception {
        writeLegacyBackup(f, payloadJson, password, null);
    }

    private void writeLegacyBackup(File f, String payloadJson, String password,
            Integer producerVersionCode) throws Exception {
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(salt);
        new SecureRandom().nextBytes(iv);
        org.json.JSONObject header = new org.json.JSONObject()
            .put("format", 1)
            .put("createdAt", 1_000_000_000L)
            .put("appVersion", "1.0.0")
            .put("kdf", new org.json.JSONObject()
                .put("algorithm", "PBKDF2WithHmacSHA256")
                .put("iterations", 600000)
                .put("salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
                .put("keyBits", 256))
            .put("cipher", new org.json.JSONObject()
                .put("algorithm", "AES/GCM/NoPadding")
                .put("iv", android.util.Base64.encodeToString(iv, android.util.Base64.NO_WRAP))
                .put("tagBits", 128));
        if (producerVersionCode != null) header.put("appVersionCode", producerVersionCode);
        byte[] headerBytes = header.toString().getBytes(StandardCharsets.UTF_8);
        KeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 600000, 256);
        SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        SecretKey key = new SecretKeySpec(factory.generateSecret(spec).getEncoded(), "AES");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
        cipher.updateAAD(headerBytes);
        byte[] ct = cipher.doFinal(payloadJson.getBytes(StandardCharsets.UTF_8));

        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write("BALNCEBK".getBytes(StandardCharsets.US_ASCII));
        out.write(1);
        out.write((headerBytes.length >> 24) & 0xFF);
        out.write((headerBytes.length >> 16) & 0xFF);
        out.write((headerBytes.length >> 8) & 0xFF);
        out.write(headerBytes.length & 0xFF);
        out.write(headerBytes);
        out.write(ct);
        try (java.io.FileOutputStream fo = new java.io.FileOutputStream(f)) {
            fo.write(out.toByteArray());
        }
    }

    // ============================================================
    // Transaction history merge on restore (union, deduped)
    // ============================================================

    @Test public void merge_transactions_dedupesDuplicateSiglessEntries() throws Exception {
        // A backup can hold identical legacy entries (same bank/date/amount, no fingerprint. Restore
        // must not double them even though they carry no identity fingerprint.
        List<Transaction> backupTxs = new ArrayList<>();
        backupTxs.add(new Transaction("Tejarat", T + 1000, -500_000L));
        backupTxs.add(new Transaction("Tejarat", T + 1000, -500_000L));
        BalanceData.writeTransactions(ctx, backupTxs);
        Uri u = uri("txn1.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);

        BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(1, out.size());
        assertEquals(-500_000L, out.get(0).amount);
    }

    @Test public void merge_transactions_unionKeepsCurrentAndAddsNewMovements() throws Exception {
        // Backup device history: a Tejarat deposit (fingerprinted) that the current device also has,
        // plus a Pasargad movement the current device has never scanned.
        List<Transaction> backupTxs = new ArrayList<>();
        backupTxs.add(new Transaction("Tejarat", T + 100, 200_000L, "sig-A"));
        backupTxs.add(new Transaction("Pasargad", T + 400, 300_000L, "sig-B"));
        BalanceData.writeTransactions(ctx, backupTxs);
        Uri u = uri("txn2.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        // Current device history: the same Tejarat deposit (same fingerprint) and a local-only Melat
        // withdrawal. Restore must not duplicate Tejarat and must keep Melat.
        BalanceData.writeTransactions(ctx, Arrays.asList(
            new Transaction("Tejarat", T + 100, 200_000L, "sig-A"),
            new Transaction("Melat", T + 200, -50_000L, "sig-C")));

        BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);

        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(3, out.size());
        long tejarat = 0, pasargad = 0, melat = 0;
        for (Transaction t : out) {
            switch (t.bank) {
                case "Tejarat": tejarat++; break;
                case "Pasargad": pasargad++; break;
                case "Melat": melat++; break;
            }
        }
        assertEquals(1, tejarat);   // deduped across device and backup
        assertEquals(1, pasargad);  // new movement added from the backup
        assertEquals(1, melat);     // current history never dropped
    }

    @Test public void merge_transactions_sameContentWithNewAccountDoesNotDuplicate() throws Exception {
        // A parser update can add an account to a transaction that an older build stored without
        // one. The content digest identifies the same physical SMS even though its parsed signature
        // and account-aware identity changed.
        Transaction backupTx = new Transaction("Refah", "123456789", T + 100,
            -200_000L, "new-signature", "same-sms-content");
        BalanceData.writeTransactions(ctx, Arrays.asList(backupTx));
        Uri u = uri("content-dedup.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        Transaction localTx = new Transaction("Refah", null, T + 100,
            -200_000L, "old-signature", "same-sms-content");
        BalanceData.writeTransactions(ctx, Arrays.asList(localTx));

        BackupManager.RestoreResult res = BackupManager.restore(ctx, u, PASSWORD);
        assertEquals(0, res.transactionsAdded);
        assertEquals(1, BalanceData.readTransactions(ctx).size());
    }

    @Test public void restore_legacyCommitmentsHasNoLifetimeCapacityCap() throws Exception {
        List<Commitment> backup = new ArrayList<>();
        for (int i = 0; i < Commitment.MAX_COMMITMENTS + 1; i++) {
            backup.add(Commitment.create("backup-" + i, -100, Commitment.ONCE,
                T + 100 + i, null, false, 0));
        }
        String commitments = new org.json.JSONObject(BalanceData.serializeCommitments(backup))
            .getJSONArray("commitments").toString();
        String payload = "{\"payloadFormat\":7,\"balances\":{},"
            + "\"transactions\":{\"transactions\":[]},\"txNotes\":{},"
            + "\"txReasons\":{},\"txChannels\":{},\"txTags\":{},"
            + "\"commitments\":" + commitments + "}";
        File f = file("commitment-uncapped-legacy.balance");
        writeLegacyBackup(f, payload, PASSWORD);

        BackupManager.RestoreResult res = BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        assertEquals(Commitment.MAX_COMMITMENTS + 1, res.commitmentsAdded);
        assertEquals(Commitment.MAX_COMMITMENTS + 1, BalanceData.readCommitments(ctx).size());
    }

    @Test public void merge_transactions_sameAmountSameTimeDifferentAccounts_staySeparate() throws Exception {
        // Two accounts of one bank moved the same amount at the same moment; without an account-aware
        // identity the restore merge would collapse them into a single history row.
        List<Transaction> backupTxs = new ArrayList<>();
        backupTxs.add(new Transaction("Mellat", "1110000222", T + 1000, -500_000L, null));
        backupTxs.add(new Transaction("Mellat", "1110000333", T + 1000, -500_000L, null));
        BalanceData.writeTransactions(ctx, backupTxs);
        Uri u = uri("txn3.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);

        BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(2, out.size());
    }

    // ============================================================
    // Transaction notes in backups (payload format 3)
    // ============================================================

    private Transaction txByContent(List<Transaction> txs, String content) {
        for (Transaction t : txs)
            if (t.content != null && t.content.equals(content)) return t;
        throw new AssertionError("no transaction with content " + content);
    }

    @Test public void roundTrip_notes_restoredWithTheirTransactions() throws Exception {
        Transaction t = new Transaction("Tejarat", null, T + 100, 200_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.setNote(ctx, t, "birthday gift from father");
        BalanceData.mergeMerchants(ctx, java.util.Collections.singletonMap(
            BalanceData.noteKey(t), "merchant from authorization"));
        Uri u = uri("notes-roundtrip.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);

        BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(1, out.size());
        assertEquals("birthday gift from father", BalanceData.getNote(ctx, out.get(0)));
        assertEquals("merchant from authorization",
            BalanceData.readMerchants(ctx).get(BalanceData.noteKey(out.get(0))));
    }

    @Test public void restore_backupWithoutNotes_preservesLocalNotes() throws Exception {
        // Backups written before notes existed (payload formats 1 and 2) carry no "txNotes" section.
        // Restoring one must leave the notes the user typed since then completely untouched.
        Transaction t = new Transaction("Tejarat", null, T + 100, 200_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.setNote(ctx, t, "my private note");
        BalanceData.mergeMerchants(ctx, java.util.Collections.singletonMap(
            BalanceData.noteKey(t), "existing merchant"));

        String legacyPayload = "{\"payloadFormat\":2,\"balances\":{},"
            + "\"transactions\":{\"transactions\":[{\"bank\":\"Tejarat\",\"date\":" + (T + 100)
            + ",\"amount\":200000,\"sig\":\"sig-A\",\"content\":\"content-A\"}]}}";
        File f = file("notes-legacy.balance");
        writeLegacyBackup(f, legacyPayload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        assertEquals("my private note",
            BalanceData.getNote(ctx, txByContent(BalanceData.readTransactions(ctx), "content-A")));
        assertEquals("existing merchant", BalanceData.readMerchants(ctx).get(
            BalanceData.noteKey(txByContent(BalanceData.readTransactions(ctx), "content-A"))));
    }

    @Test public void restore_legacyFullMetadataAliasIncludesMerchants() throws Exception {
        Transaction incoming = new Transaction("AliasBank", "account", T + 100,
            -42L, null, null, null);
        String incomingKey = BalanceData.noteKey(incoming);
        Transaction local = new Transaction("AliasBank", "account", T + 100,
            -42L, null, null, "parser-v2-content");
        BalanceData.writeTransactions(ctx, Arrays.asList(local));
        String localKey = BalanceData.noteKey(local);
        BalanceData.setNote(ctx, local, "local note");
        BalanceData.mergeReasons(ctx, reasonsFor(local, "local reason"));
        BalanceData.mergeChannels(ctx, channelsFor(local, "local channel"));
        BalanceData.mergeMerchants(ctx, java.util.Collections.singletonMap(localKey,
            "local merchant"));
        BalanceData.setTags(ctx, local, Arrays.asList("local", "SHARED"));

        java.util.Map<String, String> notes = new LinkedHashMap<>();
        notes.put(incomingKey, "backup note");
        java.util.Map<String, String> reasons = new LinkedHashMap<>();
        reasons.put(incomingKey, "backup reason");
        java.util.Map<String, String> channels = new LinkedHashMap<>();
        channels.put(incomingKey, "backup channel");
        java.util.Map<String, String> merchants = new LinkedHashMap<>();
        merchants.put(incomingKey, "backup merchant");
        java.util.Map<String, List<String>> tags = new LinkedHashMap<>();
        tags.put(incomingKey, Arrays.asList("backup", "shared"));
        org.json.JSONArray transactions = new org.json.JSONArray()
            .put(BalanceData.transactionJson(incoming));
        String payload = new org.json.JSONObject()
            .put("payloadFormat", 8)
            .put("balances", new org.json.JSONObject())
            .put("transactions", new org.json.JSONObject().put("transactions", transactions))
            .put("txNotes", new org.json.JSONObject(BalanceData.serializeTextMap(notes)))
            .put("txReasons", new org.json.JSONObject(BalanceData.serializeTextMap(reasons)))
            .put("txChannels", new org.json.JSONObject(BalanceData.serializeTextMap(channels)))
            .put("txMerchants", new org.json.JSONObject(BalanceData.serializeTextMap(merchants)))
            .put("txTags", new org.json.JSONObject(BalanceData.serializeTagsMap(tags)))
            .toString();
        File f = file("legacy-full-metadata-alias.balance");
        writeLegacyBackup(f, payload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        assertEquals(1, BalanceData.readTransactions(ctx).size());
        assertEquals("local note", BalanceData.getNote(ctx, local));
        assertEquals("local reason", BalanceData.readReasons(ctx).get(localKey));
        assertEquals("local channel", BalanceData.readChannels(ctx).get(localKey));
        assertEquals("local merchant", BalanceData.readMerchants(ctx).get(localKey));
        assertEquals(Arrays.asList("local", "SHARED", "backup"),
            BalanceData.getTags(ctx, local));
        assertFalse(BalanceData.readNotes(ctx).containsKey(incomingKey));
        assertFalse(BalanceData.readReasons(ctx).containsKey(incomingKey));
        assertFalse(BalanceData.readChannels(ctx).containsKey(incomingKey));
        assertFalse(BalanceData.readMerchants(ctx).containsKey(incomingKey));
        assertFalse(BalanceData.readTags(ctx).containsKey(incomingKey));
    }

    @Test public void restore_notes_mergeUnionWithLocalWins() throws Exception {
        // Restore unions the notes exactly like it unions the transactions: a note the current device
        // already has stays, and a note that only exists in the backup (for a movement brought in by
        // the restore) is filled in. Local edits are never clobbered by the backup.
        Transaction backupA = new Transaction("Tejarat", null, T + 100, 200_000L, "sig-A", "content-A");
        Transaction backupC = new Transaction("Pasargad", null, T + 400, 300_000L, "sig-C", "content-C");
        BalanceData.writeTransactions(ctx, Arrays.asList(backupA, backupC));
        BalanceData.setNote(ctx, backupA, "backup-A");
        BalanceData.setNote(ctx, backupC, "backup-C");
        Uri u = uri("notes-merge.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        Transaction localA = new Transaction("Tejarat", null, T + 100, 200_000L, "sig-A", "content-A");
        Transaction localB = new Transaction("Melat", null, T + 200, -50_000L, "sig-B", "content-B");
        BalanceData.writeTransactions(ctx, Arrays.asList(localA, localB));
        BalanceData.setNote(ctx, localA, "local-A");

        BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals("local-A", BalanceData.getNote(ctx, txByContent(out, "content-A")));
        assertEquals("backup-C", BalanceData.getNote(ctx, txByContent(out, "content-C")));
        assertNull(BalanceData.getNote(ctx, txByContent(out, "content-B")));
    }

    // ============================================================
    // Stated reasons in backups (payload format 4)
    // ============================================================

    private static final String TOPUP = "شارژ شدی";

    private static java.util.Map<String, String> reasonsFor(Transaction t, String reason) {
        java.util.Map<String, String> reasons = new java.util.HashMap<>();
        reasons.put(BalanceData.noteKey(t), reason);
        return reasons;
    }

    @Test public void roundTrip_reasons_restoredWithTheirTransactions() throws Exception {
        // A movement the bank explained stays explained across a device change: the reason travels
        // with the transaction it belongs to, so the restored history reads the same way.
        Transaction t = new Transaction("Blu", null, T + 100, -220_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.mergeReasons(ctx, reasonsFor(t, TOPUP));
        Uri u = uri("reasons-roundtrip.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);

        BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(1, out.size());
        assertEquals(TOPUP, BalanceData.readReasons(ctx).get(BalanceData.noteKey(out.get(0))));
    }

    @Test public void restore_backupWithoutReasons_preservesTheLocalOnes() throws Exception {
        // Backups written before reasons existed (payload formats 1 to 3) carry no "txReasons"
        // section. Restoring one must leave the reasons the local scans found completely untouched,
        // and the notes with them.
        Transaction t = new Transaction("Blu", null, T + 100, -220_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.mergeReasons(ctx, reasonsFor(t, TOPUP));
        BalanceData.setNote(ctx, t, "my private note");

        String legacyPayload = "{\"payloadFormat\":3,\"balances\":{},"
            + "\"transactions\":{\"transactions\":[{\"bank\":\"Blu\",\"date\":" + (T + 100)
            + ",\"amount\":-220000,\"sig\":\"sig-A\",\"content\":\"content-A\"}]}}";
        File f = file("reasons-legacy.balance");
        writeLegacyBackup(f, legacyPayload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        Transaction out = txByContent(BalanceData.readTransactions(ctx), "content-A");
        assertEquals(TOPUP, BalanceData.readReasons(ctx).get(BalanceData.noteKey(out)));
        assertEquals("my private note", BalanceData.getNote(ctx, out));
    }

    @Test public void restore_reasons_mergeUnionWithLocalWins() throws Exception {
        // Restore unions the reasons exactly like the notes: the reason the current device already
        // has stays, and one that only exists in the backup is filled in for the movement the
        // restore brought with it.
        Transaction backupA = new Transaction("Blu", null, T + 100, -220_000L, "sig-A", "content-A");
        Transaction backupC = new Transaction("Blu", null, T + 400, 540_000L, "sig-C", "content-C");
        BalanceData.writeTransactions(ctx, Arrays.asList(backupA, backupC));
        BalanceData.mergeReasons(ctx, reasonsFor(backupA, TOPUP));
        BalanceData.mergeReasons(ctx, reasonsFor(backupC, "پرداخت قبض"));
        Uri u = uri("reasons-merge.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        Transaction localA = new Transaction("Blu", null, T + 100, -220_000L, "sig-A", "content-A");
        Transaction localB = new Transaction("Blu", null, T + 200, 50_000L, "sig-B", "content-B");
        BalanceData.writeTransactions(ctx, Arrays.asList(localA, localB));
        BalanceData.mergeReasons(ctx, reasonsFor(localA, "برگشت پول"));
        BalanceData.setNote(ctx, localB, "local note");

        BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        java.util.Map<String, String> reasons = BalanceData.readReasons(ctx);
        assertEquals("local reason wins", "برگشت پول",
            reasons.get(BalanceData.noteKey(txByContent(out, "content-A"))));
        assertEquals("پرداخت قبض", reasons.get(BalanceData.noteKey(txByContent(out, "content-C"))));
        assertNull(reasons.get(BalanceData.noteKey(txByContent(out, "content-B"))));
        // The union is per-store: restoring reasons must not disturb the notes either.
        assertEquals("local note", BalanceData.getNote(ctx, txByContent(out, "content-B")));
    }

    @Test public void restore_ofABackupWithNoTransactions_leavesTheReasonsAlone() throws Exception {
        Transaction t = new Transaction("Blu", null, T + 100, -220_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.mergeReasons(ctx, reasonsFor(t, TOPUP));
        BalanceData.setNote(ctx, t, "my private note");

        BalanceData.reset(ctx, false);            // keep the note, drop the transactions
        assertTrue(BalanceData.readReasons(ctx).isEmpty());
        BalanceData.mergeReasons(ctx, reasonsFor(t, TOPUP));
        String emptyPayload = "{\"payloadFormat\":4,\"balances\":{},\"transactions\":{}"
            + ",\"txNotes\":{},\"txReasons\":{}}";
        File f = file("reasons-empty.balance");
        writeLegacyBackup(f, emptyPayload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        assertEquals("my private note", BalanceData.getNote(ctx, t));
        assertEquals(TOPUP, BalanceData.readReasons(ctx).get(BalanceData.noteKey(t)));
    }

    // ============================================================
    // Stated channels in backups (payload format 5)
    // ============================================================

    private static final String SHETAB = "شتاب";
    private static final String BRANCH = "شعبه";
    private static final String POS = "پایانه فروش";

    private static java.util.Map<String, String> channelsFor(Transaction t, String channel) {
        java.util.Map<String, String> channels = new java.util.HashMap<>();
        channels.put(BalanceData.noteKey(t), channel);
        return channels;
    }

    @Test public void roundTrip_channels_restoredWithTheirTransactions() throws Exception {
        // A movement stays as it was read across a device change: the channel travels with the
        // transaction it belongs to, so the restored history reads the same way.
        Transaction t = new Transaction("Tejarat", "01350000000", T + 100, -220_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.mergeChannels(ctx, channelsFor(t, SHETAB));
        Uri u = uri("channels-roundtrip.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);

        BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(1, out.size());
        assertEquals(SHETAB, BalanceData.readChannels(ctx).get(BalanceData.noteKey(out.get(0))));
    }

    @Test public void restore_backupWithoutChannels_preservesTheLocalOnes() throws Exception {
        // Backups written before channels existed (payload formats 1 to 4) carry no "txChannels"
        // section. Restoring one must leave the channels the local scans found completely untouched,
        // and the notes and reasons with them.
        Transaction t = new Transaction("Tejarat", "01350000000", T + 100, -220_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.mergeChannels(ctx, channelsFor(t, SHETAB));
        BalanceData.mergeReasons(ctx, reasonsFor(t, TOPUP));
        BalanceData.setNote(ctx, t, "my private note");

        String legacyPayload = "{\"payloadFormat\":4,\"balances\":{},"
            + "\"transactions\":{\"transactions\":[{\"bank\":\"Tejarat\",\"account\":\"01350000000\","
            + "\"date\":" + (T + 100)
            + ",\"amount\":-220000,\"sig\":\"sig-A\",\"content\":\"content-A\"}]},"
            + "\"txNotes\":{},\"txReasons\":{}}";
        File f = file("channels-legacy.balance");
        writeLegacyBackup(f, legacyPayload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        Transaction out = txByContent(BalanceData.readTransactions(ctx), "content-A");
        assertEquals(SHETAB, BalanceData.readChannels(ctx).get(BalanceData.noteKey(out)));
        assertEquals(TOPUP, BalanceData.readReasons(ctx).get(BalanceData.noteKey(out)));
        assertEquals("my private note", BalanceData.getNote(ctx, out));
    }

    @Test public void restore_channels_mergeUnionWithLocalWins() throws Exception {
        // Restore unions the channels exactly like the notes and the reasons: the channel the current
        // device already has stays, and one that only exists in the backup is filled in for the
        // movement the restore brought with it.
        Transaction backupA = new Transaction("Tejarat", "01350000000", T + 100, -220_000L, "sig-A", "content-A");
        Transaction backupC = new Transaction("Tejarat", "01350000000", T + 400, 540_000L, "sig-C", "content-C");
        BalanceData.writeTransactions(ctx, Arrays.asList(backupA, backupC));
        BalanceData.mergeChannels(ctx, channelsFor(backupA, SHETAB));
        BalanceData.mergeChannels(ctx, channelsFor(backupC, BRANCH));
        Uri u = uri("channels-merge.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        Transaction localA = new Transaction("Tejarat", "01350000000", T + 100, -220_000L, "sig-A", "content-A");
        Transaction localB = new Transaction("Tejarat", "01350000000", T + 200, 50_000L, "sig-B", "content-B");
        BalanceData.writeTransactions(ctx, Arrays.asList(localA, localB));
        BalanceData.mergeChannels(ctx, channelsFor(localA, POS));
        BalanceData.setNote(ctx, localB, "local note");

        BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        java.util.Map<String, String> channels = BalanceData.readChannels(ctx);
        assertEquals("local channel wins", POS,
            channels.get(BalanceData.noteKey(txByContent(out, "content-A"))));
        assertEquals(BRANCH, channels.get(BalanceData.noteKey(txByContent(out, "content-C"))));
        assertNull(channels.get(BalanceData.noteKey(txByContent(out, "content-B"))));
        // The union is per-store: restoring channels must not disturb the notes or the reasons.
        assertEquals("local note", BalanceData.getNote(ctx, txByContent(out, "content-B")));
    }

    @Test public void restore_ofABackupWithNoTransactions_leavesTheChannelsAlone() throws Exception {
        Transaction t = new Transaction("Tejarat", "01350000000", T + 100, -220_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.mergeChannels(ctx, channelsFor(t, SHETAB));
        BalanceData.setNote(ctx, t, "my private note");

        BalanceData.reset(ctx, false);            // keep the note, drop the transactions
        assertTrue(BalanceData.readChannels(ctx).isEmpty());
        BalanceData.mergeChannels(ctx, channelsFor(t, SHETAB));
        String emptyPayload = "{\"payloadFormat\":5,\"balances\":{},\"transactions\":{}"
            + ",\"txNotes\":{},\"txReasons\":{},\"txChannels\":{}}";
        File f = file("channels-empty.balance");
        writeLegacyBackup(f, emptyPayload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        assertEquals("my private note", BalanceData.getNote(ctx, t));
        assertEquals(SHETAB, BalanceData.readChannels(ctx).get(BalanceData.noteKey(t)));
    }

    // ============================================================
    // User-created transaction tags in backups (payload format 6)
    // ============================================================

    @Test public void roundTrip_tags_restoredWithTheirTransactions() throws Exception {
        Transaction t = new Transaction("Tejarat", null, T + 100, 200_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.setTags(ctx, t, Arrays.asList("groceries", "reimbursable"));
        Uri u = uri("tags-roundtrip.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);

        BackupManager.restore(ctx, u, PASSWORD);
        Transaction out = txByContent(BalanceData.readTransactions(ctx), "content-A");
        assertEquals(Arrays.asList("groceries", "reimbursable"), BalanceData.getTags(ctx, out));
    }

    @Test public void restore_backupWithoutTags_preservesLocalTags() throws Exception {
        Transaction t = new Transaction("Tejarat", null, T + 100, 200_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(t));
        BalanceData.setTags(ctx, t, Arrays.asList("keep"));

        String legacyPayload = "{\"payloadFormat\":5,\"balances\":{},"
            + "\"transactions\":{\"transactions\":[{\"bank\":\"Tejarat\",\"date\":" + (T + 100)
            + ",\"amount\":200000,\"sig\":\"sig-A\",\"content\":\"content-A\"}]},"
            + "\"txNotes\":{},\"txReasons\":{},\"txChannels\":{}}";
        File f = file("tags-legacy.balance");
        writeLegacyBackup(f, legacyPayload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        assertEquals(Arrays.asList("keep"), BalanceData.getTags(ctx, t));
    }

    @Test public void restore_tags_unionsLocalAndBackupAssignments() throws Exception {
        Transaction backupA = new Transaction("Tejarat", null, T + 100, 200_000L, "sig-A", "content-A");
        Transaction backupC = new Transaction("Pasargad", null, T + 400, 300_000L, "sig-C", "content-C");
        BalanceData.writeTransactions(ctx, Arrays.asList(backupA, backupC));
        BalanceData.setTags(ctx, backupA, Arrays.asList("backup", "shared"));
        BalanceData.setTags(ctx, backupC, Arrays.asList("travel"));
        Uri u = uri("tags-merge.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        Transaction localA = new Transaction("Tejarat", null, T + 100, 200_000L, "sig-A", "content-A");
        Transaction localB = new Transaction("Melat", null, T + 200, -50_000L, "sig-B", "content-B");
        BalanceData.writeTransactions(ctx, Arrays.asList(localA, localB));
        BalanceData.setTags(ctx, localA, Arrays.asList("local", "SHARED"));

        BackupManager.restore(ctx, u, PASSWORD);
        List<Transaction> out = BalanceData.readTransactions(ctx);
        assertEquals(Arrays.asList("local", "SHARED", "backup"),
            BalanceData.getTags(ctx, txByContent(out, "content-A")));
        assertEquals(Arrays.asList("travel"),
            BalanceData.getTags(ctx, txByContent(out, "content-C")));
        assertTrue(BalanceData.getTags(ctx, txByContent(out, "content-B")).isEmpty());
    }

    @Test public void restore_legacyTagKey_followsTheSurvivingContentTransaction() throws Exception {
        Transaction local = new Transaction("Tejarat", null, T + 100, 200_000L, "sig-A", "content-A");
        BalanceData.writeTransactions(ctx, Arrays.asList(local));
        BalanceData.setTags(ctx, local, Arrays.asList("local"));

        String legacyPayload = "{\"payloadFormat\":6,\"balances\":{},"
            + "\"transactions\":{\"transactions\":[{\"bank\":\"Tejarat\",\"date\":" + (T + 100)
            + ",\"amount\":200000,\"sig\":\"sig-A\"}]},"
            + "\"txNotes\":{},\"txReasons\":{},\"txChannels\":{},"
            + "\"txTags\":{\"s:sig-A\":[\"backup\"]}}";
        File f = file("tags-legacy-key.balance");
        writeLegacyBackup(f, legacyPayload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        assertEquals(Arrays.asList("local", "backup"), BalanceData.getTags(ctx, local));
        assertTrue(BalanceData.readTags(ctx).get("s:sig-A") == null);
    }

    // ============================================================
    // User-created commitments in backups (payload format 7)
    // ============================================================

    private static Commitment commitment(String id, String name) {
        return new Commitment(id, name, -5000, Commitment.MONTHLY, T + 100, null, false, null,
            true, 86400000L);
    }

    private static Commitment commitmentById(List<Commitment> commitments, String id) {
        for (Commitment c : commitments) if (c.id.equals(id)) return c;
        return null;
    }

    @Test public void roundTrip_commitments_restoredWithReminders() throws Exception {
        List<Commitment> commitments = new ArrayList<>();
        commitments.add(commitment("id-rent", "rent"));
        commitments.add(commitment("id-gym", "gym"));
        BalanceData.writeCommitments(ctx, commitments);
        Uri u = uri("commitments-roundtrip.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);

        BackupManager.restore(ctx, u, PASSWORD);
        List<Commitment> out = BalanceData.readCommitments(ctx);
        assertEquals(2, out.size());
        assertEquals("rent", commitmentById(out, "id-rent").name);
        assertEquals(-5000, commitmentById(out, "id-rent").amount);
        assertTrue(commitmentById(out, "id-rent").remind);
        assertEquals(86400000L, commitmentById(out, "id-rent").remindBeforeMs);
    }

    @Test public void restore_backupWithoutCommitments_preservesLocal() throws Exception {
        BalanceData.writeCommitments(ctx,
            new ArrayList<>(Arrays.asList(commitment("id-local", "local"))));

        String legacyPayload = "{\"payloadFormat\":6,\"balances\":{},\"transactions\":"
            + "{\"transactions\":[]},\"txNotes\":{},\"txReasons\":{},\"txChannels\":{},"
            + "\"txTags\":{}}";
        File f = file("commitments-legacy.balance");
        writeLegacyBackup(f, legacyPayload, PASSWORD);

        BackupManager.restore(ctx, Uri.fromFile(f), PASSWORD);
        List<Commitment> out = BalanceData.readCommitments(ctx);
        assertEquals(1, out.size());
        assertEquals("local", out.get(0).name);
    }

    @Test public void restore_commitments_unionByIdLocalWins() throws Exception {
        List<Commitment> backup = new ArrayList<>();
        backup.add(commitment("id-shared", "backup-name"));
        backup.add(commitment("id-new", "new"));
        BalanceData.writeCommitments(ctx, backup);
        Uri u = uri("commitments-merge.balance");
        BackupManager.create(ctx, u, PASSWORD);

        BalanceData.reset(ctx, true);
        List<Commitment> local = new ArrayList<>();
        local.add(commitment("id-shared", "local-name"));
        BalanceData.writeCommitments(ctx, local);

        BackupManager.restore(ctx, u, PASSWORD);
        List<Commitment> out = BalanceData.readCommitments(ctx);
        assertEquals(2, out.size());
        assertEquals("local-name", commitmentById(out, "id-shared").name);
        assertEquals("new", commitmentById(out, "id-new").name);
    }
}
