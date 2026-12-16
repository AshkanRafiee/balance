package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;

import java.io.File;
import java.util.LinkedHashMap;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 29)
public class FirstScanPreparationTest {
    @Test public void healthyFirstScanCreatesBalancesAndBlockedStorageStopsBeforeInbox() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        DataGeneration.clearForTests(app);
        BalanceData.reset(app, true);
        app.deleteDatabase(MetadataStore.DB_NAME);
        app.deleteDatabase(CommitmentStore.DB_NAME);
        assertTrue(DataGeneration.dataPrefs(app).edit().clear().commit());
        File unusableDirectory = File.createTempFile("first-scan", ".tmp", app.getCacheDir());
        int[] queries = {0};
        ContentProvider synthetic = new ContentProvider() {
            @Override public boolean onCreate() { return true; }
            @Override public Cursor query(Uri uri, String[] columns, String where,
                    String[] args, String order) {
                queries[0]++;
                MatrixCursor cursor = new MatrixCursor(columns);
                cursor.addRow(new Object[]{"Mellat", "مانده حساب: 1,000", 1700000000000L, 1L});
                cursor.addRow(new Object[]{"500095", "موجودی: 2,000 ریال", 1699999999000L, 2L});
                return cursor;
            }
            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
            @Override public int delete(Uri uri, String where, String[] args) { throw new UnsupportedOperationException(); }
            @Override public int update(Uri uri, ContentValues values, String where, String[] args) { throw new UnsupportedOperationException(); }
        };
        ProviderInfo info = new ProviderInfo();
        info.authority = "sms";
        synthetic.attachInfo(app, info);
        ContentResolver resolver = ContentResolver.wrap(synthetic);
        class Inbox extends ContextWrapper {
            final boolean blockStorage;
            Inbox(boolean blockStorage) { super(app); this.blockStorage = blockStorage; }
            @Override public Context getApplicationContext() { return this; }
            @Override public ContentResolver getContentResolver() { return resolver; }
            @Override public File getNoBackupFilesDir() {
                return blockStorage ? unusableDirectory : super.getNoBackupFilesDir();
            }
            @Override public int checkSelfPermission(String permission) {
                return Manifest.permission.READ_SMS.equals(permission)
                    ? PackageManager.PERMISSION_GRANTED : super.checkSelfPermission(permission);
            }
        }
        try {
            assertTrue(BalanceData.read(app).isEmpty());
            assertFalse(DataGeneration.dataPrefs(app).getBoolean(DottedAccountMigration.KEY_COMPLETE, false));
            LinkedHashMap<String, Bank> balances = new LinkedHashMap<>();
            assertEquals(BalanceData.ScanOutcome.Status.SAVE_ERROR,
                BalanceData.scanSmsOutcome(new Inbox(true), balances, null).status);
            assertTrue(balances.isEmpty());
            assertEquals(0, queries[0]);
            assertTrue(ScanSupportDetails.report(app).contains(
                "Latest Balance: error_category=SAVE_ERROR, failed_stage=PREPARING, mode=UNKNOWN"));
            String report = ScanSupportDetails.report(app);
            assertTrue(report, report.contains("operation=DOTTED_"));
            assertTrue(report, report.contains("causes=IOException"));
            assertFalse(report.contains(unusableDirectory.getName()));
            // An empty dashboard may already have opened commitments. PERSIST leaves a
            // non-empty file even after SQLite has committed and closed the database.
            assertTrue(CommitmentStore.readCommitments(app).isEmpty());
            File database = app.getDatabasePath(CommitmentStore.DB_NAME);
            try (android.database.sqlite.SQLiteDatabase db = android.database.sqlite.SQLiteDatabase
                    .openDatabase(database.getPath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)) {
                try (Cursor mode = db.rawQuery("PRAGMA journal_mode=PERSIST", null)) {
                    assertTrue(mode.moveToFirst());
                    assertEquals("persist", mode.getString(0));
                }
                db.execSQL("PRAGMA user_version=" + db.getVersion());
            }
            assertTrue(new File(database + "-journal").length() >= 28);
            assertTrue(BalanceData.scanSmsOutcome(new Inbox(false), balances, null).succeeded());
            assertEquals(1, queries[0]);
            assertEquals(2, balances.size());
            assertFalse(DataGeneration.manifestFileForTests(app).exists());
            assertTrue(ScanSupportDetails.report(app).contains("Last failure (Balance):"));
        } finally {
            assertTrue(unusableDirectory.delete());
            BalanceData.reset(app, true);
            DataGeneration.clearForTests(app);
        }
    }
}
