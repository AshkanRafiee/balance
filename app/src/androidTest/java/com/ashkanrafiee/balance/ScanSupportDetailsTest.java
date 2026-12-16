package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.ashkanrafiee.balance.BalanceData.ScanOutcome;
import com.ashkanrafiee.balance.BalanceData.ScanOutcome.Status;
import com.ashkanrafiee.balance.ScanSupportDetails.Attempt;
import com.ashkanrafiee.balance.ScanSupportDetails.Pass;
import com.ashkanrafiee.balance.ScanSupportDetails.Stage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

@RunWith(AndroidJUnit4.class)
public class ScanSupportDetailsTest {
    private Context context;
    private SharedPreferences prefs;

    @Before public void setUp() {
        Context targetContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context = new ContextWrapper(targetContext) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return targetContext.getSharedPreferences("test_" + name, mode);
            }
        };
        prefs = context.getSharedPreferences("scan_support_details", Context.MODE_PRIVATE);
        assertTrue(prefs.edit().clear().commit());
    }

    @After public void tearDown() {
        assertTrue(prefs.edit().clear().commit());
    }

    @Test public void noSavedResultsMeansNoReport() {
        assertNull(ScanSupportDetails.report(context));
    }

    @Test public void nestedFailureRetainsOnlyAllowlistedTechnicalContext() {
        ScanFailure.begin();
        try {
            ScanFailure.at(ScanFailure.Operation.DOTTED_BEGIN_STAGE);
            ScanFailure.begin();
            try {
                ScanFailure.at(ScanFailure.Operation.GENERATION_DB_OPEN);
                ScanFailure.caught(new android.database.sqlite.SQLiteFullException("private"));
                new Attempt(context, Pass.HISTORY).finish(new ScanOutcome(Status.SAVE_ERROR, 0));
            } finally {
                ScanFailure.clear();
            }
            ScanFailure.caught(new java.io.IOException("private SMS /data/private/123456",
                new android.system.ErrnoException("private", android.system.OsConstants.EACCES)));
            new Attempt(context, Pass.BALANCE).finish(new ScanOutcome(Status.SAVE_ERROR, 0));
        } finally {
            ScanFailure.clear();
        }
        new Attempt(context, Pass.BALANCE).finish(new ScanOutcome(Status.SUCCESS, 0));
        String report = ScanSupportDetails.report(context);
        assertTrue(report.contains("operation=GENERATION_DB_OPEN, causes=SQLiteFullException"));
        assertTrue(report.contains("caller=DOTTED_BEGIN_STAGE"));
        assertTrue(report.contains("operation=DOTTED_BEGIN_STAGE, causes=IOException>ErrnoException:"
            + android.system.OsConstants.EACCES));
        assertTrue(report.contains("failure_build=" + ScanDiagnostics.appVersionCode(context)));
        assertTrue(report.contains("failure_api=" + Build.VERSION.SDK_INT));
        assertTrue(report.contains("Device:"));
        assertFalse(report.contains("private"));
        assertFalse(prefs.getAll().toString().contains("private"));
        assertTrue(ScanDiagnostics.reportText(Collections.emptyList(), context)
            .contains("operation=DOTTED_BEGIN_STAGE, causes=IOException>ErrnoException:"));
    }

    @Test public void bankSmsReportsIncludeTheLatestResultsAndLastValidFailure() {
        List<ScanDiagnostics.Message> samples = Collections.singletonList(
            new ScanDiagnostics.Message("Selected sample", 0));
        assertFalse(ScanDiagnostics.senderReport("Synthetic sender", 1, samples, null,
            Collections.emptyList(), context).contains("### Saved scan details"));
        new Attempt(context, Pass.BALANCE).finish(new ScanOutcome(Status.SUCCESS, 0));
        String successful = ScanDiagnostics.senderReport("Synthetic sender", 1, samples, null,
            Collections.emptyList(), context);
        assertTrue(successful.contains("Latest Balance: result=SUCCESS"));
        assertFalse(successful.contains("Last failure"));

        Attempt history = new Attempt(context, Pass.HISTORY);
        history.mode(true);
        history.stage(Stage.RECONCILING);
        history.finish(new ScanOutcome(Status.PROVIDER_ERROR, 654321));
        new Attempt(context, Pass.HISTORY).finish(new ScanOutcome(Status.SUCCESS, 0));
        String expected = "Last failure (History): error_category=PROVIDER_ERROR,"
            + " failed_stage=RECONCILING, mode=FULL";
        String report = ScanDiagnostics.senderReport("Synthetic sender", 1, samples, null,
            Collections.emptyList(), context);
        assertTrue(report.contains("Selected sample"));
        assertTrue(report.contains(expected));
        assertTrue(report.contains("may be unrelated to the selected samples"));
        assertTrue(report.contains("Latest Balance: result=SUCCESS, mode=UNKNOWN"));
        assertTrue(report.contains("Latest History: result=SUCCESS, mode=UNKNOWN"));
        assertFalse(report.contains("654321"));
        assertTrue(ScanDiagnostics.reportText(Collections.emptyList(), context).contains(expected));

        assertTrue(prefs.edit().putString("last_failure", "unrecognized payload").commit());
        String invalidFailure = ScanDiagnostics.reportText(Collections.emptyList(), context);
        assertTrue(invalidFailure.contains("Latest History: result=SUCCESS"));
        assertFalse(invalidFailure.contains("Last failure"));
        assertFalse(invalidFailure.contains("unrecognized payload"));
    }

    @Test public void bothScannersRecordAnAccessFailureForReport() {
        Context denied = new ContextWrapper(context) {
            @Override public int checkSelfPermission(String permission) {
                return Manifest.permission.READ_SMS.equals(permission)
                    ? PackageManager.PERMISSION_DENIED : super.checkSelfPermission(permission);
            }
        };
        assertEquals(Status.NO_ACCESS,
            BalanceData.scanSmsOutcome(denied, new LinkedHashMap<>(), null).status);
        assertEquals(Status.NO_ACCESS, BalanceData.scanHistoryOutcome(denied, null).status);
        String report = ScanSupportDetails.report(context);
        assertNotNull(report);
        assertTrue(report.contains("Latest Balance: error_category=NO_ACCESS, failed_stage=PREPARING"));
        assertTrue(report.contains("Latest History: error_category=NO_ACCESS, failed_stage=PREPARING"));
    }

    @Test public void successReplacesLatestResultButPreservesLastFailure() {
        Attempt failed = new Attempt(context, Pass.BALANCE);
        failed.mode(true);
        failed.stage(Stage.READING_INBOX);
        ScanOutcome providerError = new ScanOutcome(Status.PROVIDER_ERROR, 234567);
        assertSame(providerError, failed.finish(providerError));

        Attempt history = new Attempt(context, Pass.HISTORY);
        history.mode(true);
        ScanOutcome historySuccess = new ScanOutcome(Status.SUCCESS, 123456).fromHistoryPass(0);
        assertSame(historySuccess, history.finish(historySuccess));

        Attempt refreshed = new Attempt(context, Pass.BALANCE);
        refreshed.mode(false);
        ScanOutcome success = new ScanOutcome(Status.SUCCESS, 345678);
        assertSame(success, refreshed.finish(success));

        String report = ScanSupportDetails.report(context);
        assertNotNull(report);
        assertTrue(report.contains("App version: " + ScanDiagnostics.appVersion(context)));
        assertTrue(report.contains("API " + Build.VERSION.SDK_INT));
        assertTrue(report.contains("Latest Balance: result=SUCCESS, mode=INCREMENTAL"));
        assertTrue(report.contains("Latest History: result=SUCCESS, mode=FULL"));
        assertTrue(report.contains("Last failure (Balance): error_category=PROVIDER_ERROR,"
            + " failed_stage=READING_INBOX, mode=FULL"));
        assertEquals(3, prefs.getAll().size());
        assertEquals("BALANCE,SUCCESS,INCREMENTAL,PREPARING", prefs.getString("BALANCE", null));
        assertEquals("HISTORY,SUCCESS,FULL,PREPARING", prefs.getString("HISTORY", null));
        assertEquals("BALANCE,PROVIDER_ERROR,FULL,READING_INBOX", prefs.getString("last_failure", null));
    }

    @Test public void specificFailuresUseTheirOwnStageAndBusyDoesNotReplaceLastFailure() {
        Attempt source = new Attempt(context, Pass.HISTORY);
        source.mode(false);
        source.stage(Stage.WRITING_DATA);
        source.finish(new ScanOutcome(Status.SOURCE_ERROR, 0));
        String report = ScanSupportDetails.report(context);
        assertNotNull(report);
        assertTrue(report.contains("Latest History: error_category=SOURCE_ERROR,"
            + " failed_stage=VERIFYING_SOURCE, mode=INCREMENTAL"));
        assertTrue(report.contains("Last failure (History):"));

        Attempt scratch = new Attempt(context, Pass.BALANCE);
        scratch.stage(Stage.RECONCILING);
        scratch.finish(new ScanOutcome(Status.SCRATCH_ERROR, 0));
        new Attempt(context, Pass.HISTORY).finish(new ScanOutcome(Status.BUSY, 0));

        report = ScanSupportDetails.report(context);
        assertNotNull(report);
        assertTrue(report.contains("Latest History: result=BUSY, mode=UNKNOWN"));
        assertTrue(report.contains("Last failure (Balance): error_category=SCRATCH_ERROR,"
            + " failed_stage=TEMPORARY_STORAGE, mode=UNKNOWN"));
        assertFalse(report.contains("SOURCE_ERROR"));
    }

    @Test public void malformedRecordsAreOmittedAndCannotInjectReportText() {
        String[] malformed = {
            "HISTORY,SAVE_ERROR,FULL,WRITING_DATA",
            "BALANCE,sensitive,FULL,WRITING_DATA",
            "BALANCE,SAVE_ERROR,sensitive,WRITING_DATA",
            "BALANCE,SAVE_ERROR,FULL,WRITING_DATA\nsensitive",
            "BALANCE,SAVE_ERROR,FULL,WRITING_DATA,sensitive",
            "BALANCE,SAVE_ERROR,FULL,WRITING_DATA,PRIVATE,IOException,36003,36,LOW,UNKNOWN",
            "BALANCE,SAVE_ERROR,FULL,WRITING_DATA,DOTTED_RESOLVE,IOException>private,36003,36,LOW,UNKNOWN"
        };
        for (String value : malformed) {
            assertTrue(prefs.edit().putString("BALANCE", value).commit());
            assertNull(ScanSupportDetails.report(context));
        }

        assertTrue(prefs.edit()
            .putInt("BALANCE", 1)
            .putString("last_failure", "HISTORY,BUSY,UNKNOWN,PREPARING")
            .putString("unrecognized", "sensitive")
            .commit());
        new Attempt(context, Pass.HISTORY).finish(new ScanOutcome(Status.SUCCESS, 0));

        String report = ScanSupportDetails.report(context);
        assertNotNull(report);
        assertTrue(report.contains("Latest History: result=SUCCESS, mode=UNKNOWN"));
        assertFalse(report.contains("Latest Balance:"));
        assertFalse(report.contains("Last failure"));
        assertFalse(report.contains("sensitive"));
    }

    @Test public void unavailablePreferencesDoNotChangeOutcomeOrProduceAReport() {
        Context unavailable = new ContextWrapper(context) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                throw new SecurityException("Preferences unavailable");
            }
        };
        ScanOutcome failure = new ScanOutcome(Status.SAVE_ERROR, 0);
        assertSame(failure, new Attempt(unavailable, Pass.BALANCE).finish(failure));
        assertNull(ScanSupportDetails.report(unavailable));
    }
}
