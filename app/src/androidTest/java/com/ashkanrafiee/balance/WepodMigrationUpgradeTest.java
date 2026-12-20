package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.LinkedHashMap;

@RunWith(AndroidJUnit4.class)
public class WepodMigrationUpgradeTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Before @After public void clearStores() throws Exception {
        BalanceData.reset(context, true);
        DataGeneration.clearForTests(context);
    }

    @Test public void failedPublishPreservesPreferencesAndRetryUsesWinningOwner() throws Exception {
        LinkedHashMap<String, Bank> slots = new LinkedHashMap<>();
        for (String id : new String[]{"one", "two"}) {
            slots.put("Wepod|" + id, new Bank("Wepod", 100, id.equals("one") ? 1 : 3, "5000114", id));
            slots.put("Pasargad|" + id, new Bank("Pasargad", 0, 2, "B.Pasargad", id));
        }
        assertTrue(BalanceData.write(context, slots));
        String old = "[\"Wepod|one\",\"Wepod|two\"]";
        android.content.SharedPreferences prefs = context.getSharedPreferences(BalanceData.PREFS_PREF, 0);
        assertTrue(prefs.edit().putString(BalanceData.KEY_EXCLUDED, old).commit());
        assertTrue(DataGeneration.dataPrefs(context).edit().remove(DottedAccountMigration.KEY_COMPLETE).commit());
        try {
            DottedAccountMigration.ensure(context, point -> {
                if (point == DataGeneration.PublishPoint.BEFORE_MANIFEST)
                    throw new java.io.IOException("abort");
            });
            org.junit.Assert.fail("expected publication failure");
        } catch (java.io.IOException expected) { }
        assertEquals(old, prefs.getString(BalanceData.KEY_EXCLUDED, null));
        assertEquals(4, BalanceData.read(context).size());
        assertTrue(DottedAccountMigration.ensure(context));
        assertEquals(Collections.singleton("Pasargad|two"), BalanceData.getExcluded(context));
        BalanceData.toggleExcluded(context, "Pasargad|two");
        assertTrue(BalanceData.getExcluded(context).isEmpty());
    }

    @Test public void whitespaceUpgradeCopiesLiveKindsWithoutRevivingClearedNotes() throws Exception {
        String account = "1.2.123456.3";
        String live = "Wepod|100|-10|" + account;
        String destination = "Pasargad|100|-10|" + account;
        // A v1 store with only the padded archive left for notes, but a live edited tag.
        MetadataStore.setNote(context, live + " ", "retired");
        MetadataStore.setTags(context, live + " ", Collections.singletonList("Old"));
        MetadataStore.setTags(context, live, Collections.singletonList("Current"));
        Residual archived = new Residual("Wepod", account + " ", 100, 200, -10, 1);
        Residual active = new Residual("Wepod", account, 200, 300, -20, 1);
        for (Residual gap : new Residual[]{archived, active}) {
            MetadataStore.setNote(context, gap.noteKey(), "gap " + gap.fromDate);
            assertTrue(BalanceData.mergeResidualNoteProvenance(context, gap));
        }
        assertTrue(DataGeneration.dataPrefs(context).edit()
            .remove(DottedAccountMigration.KEY_COMPLETE)
            .putBoolean("dotted_account_whitespace_v1", true).commit());

        assertTrue(DottedAccountMigration.ensure(context));
        assertNull(MetadataStore.getNote(context, destination));
        assertEquals("retired", MetadataStore.getNote(context, live + " "));
        assertEquals(Collections.singletonList("Current"), MetadataStore.getTags(context, destination));
        Residual cleared = new Residual("Pasargad", account, 100, 200, -10, 1);
        Residual copied = new Residual("Pasargad", account, 200, 300, -20, 1);
        assertNull(MetadataStore.getNote(context, cleared.noteKey()));
        assertEquals("gap 100", MetadataStore.getNote(context, archived.noteKey()));
        assertEquals("gap 200", MetadataStore.getNote(context, copied.noteKey()));
        assertEquals("Pasargad", BalanceData.readResidualNoteProvenance(context).get(copied.noteKey()).bank);
        assertFalse(DottedAccountMigration.ensure(context));
    }
}
