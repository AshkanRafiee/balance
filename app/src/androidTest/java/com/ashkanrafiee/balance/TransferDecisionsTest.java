package com.ashkanrafiee.balance;

import static com.ashkanrafiee.balance.TransferReview.Status.CONFIRMED;
import static com.ashkanrafiee.balance.TransferReview.Status.REJECTED;
import static org.junit.Assert.*;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class TransferDecisionsTest {
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private final Transaction debit = new Transaction("Blu", "1", 1000, -1000000, "private-debit");
    private final Transaction credit = new Transaction("Melli", "2", 2000, 1000000, "private-credit");

    @Before @After public void clear() throws Exception {
        DataGeneration.clearForTests(context);
        MetadataStore.reset(context, true);
    }

    @Test public void exactPairSurvivesEnrichmentAndReversedOrder() throws Exception {
        TransferDecisions initial = TransferDecisions.load(context);
        assertNull(initial.get(debit, credit));
        TransferDecisions.set(context, credit, debit, CONFIRMED);
        TransferDecisions saved = TransferDecisions.load(context);
        Transaction enriched = new Transaction("Blu", "1", 1000, -1000000, 500L,
            debit.sig, "enriched");
        Transaction other = new Transaction("Melli", "2", 3000, 1000000, credit.sig);
        assertEquals(CONFIRMED, saved.get(enriched, new Transaction(credit, 0)));
        assertNull(saved.get(debit, other));
        assertTrue(saved.hasDecision(enriched));
        assertTrue(saved.hasDecision(credit));
        assertFalse(saved.hasDecision(other));
        assertFalse(initial.hasDecision(debit));
        String revision = MetadataStore.revision(context);
        TransferDecisions.set(context, debit, credit, REJECTED);
        assertNotEquals(revision, MetadataStore.revision(context));
        assertEquals(REJECTED, TransferDecisions.load(context).get(credit, debit));
        TransferDecisions.set(context, credit, debit, null);
        TransferDecisions cleared = TransferDecisions.load(context);
        assertNull(cleared.get(debit, credit));
        assertFalse(cleared.hasDecision(credit));
        assertFalse(cleared.hasDecision(debit));
    }

    @Test public void onlyUniqueLiveConfirmationTakesPriorityOverRejection() throws Exception {
        Transaction prior = new Transaction("Blu", "1", 900, -1000000, "prior");
        TransferDecisions.set(context, debit, credit, REJECTED);
        TransferDecisions.set(context, prior, credit, CONFIRMED);
        for (int copies = 0; copies <= 2; copies++) {
            TransferDecisions saved = TransferDecisions.load(context);
            saved.observe(debit);
            saved.observe(credit);
            for (int i = 0; i < copies; i++) saved.observe(prior);
            saved.resolvePartners();
            Transaction selected = copies == 1 ? prior : debit;
            assertEquals(selected.sig, saved.partner(credit).sig);
            assertEquals(credit.sig, saved.partner(selected).sig);
            assertNull(saved.partner(copies == 1 ? debit : prior));
            assertEquals(REJECTED, saved.get(debit, credit));
        }
    }

    @Test public void encryptedChoiceFollowsGenerationAndReset() throws Exception {
        TransferDecisions.set(context, debit, credit, REJECTED);
        synchronized (BalanceData.class) {
            try (DataGeneration.Stage stage = DataGeneration.beginStage(context)) {
                stage.publish();
            }
        }
        assertEquals(REJECTED, TransferDecisions.load(context).get(debit, credit));
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(DataGeneration.context(context)
                .getDatabasePath(MetadataStore.DB_NAME).getPath(), null, SQLiteDatabase.OPEN_READONLY);
                Cursor rows = db.rawQuery("SELECT key,value FROM store_meta WHERE key GLOB 'transfer-v1:*'", null)) {
            assertTrue(rows.moveToFirst());
            String stored = rows.getString(0) + rows.getString(1);
            assertFalse(stored.contains(debit.sig));
            assertFalse(stored.contains(credit.sig));
            assertFalse(stored.contains("REJECTED"));
        }
        MetadataStore.reset(context, false);
        assertFalse(TransferDecisions.load(context).hasDecision(debit));
    }

    @Test(expected = IllegalArgumentException.class)
    public void cannotSwapReviewedPartner() throws Exception {
        Transaction projected = new Transaction(debit, 0, new TransferReview(credit, CONFIRMED));
        Transaction replacement = new Transaction("Melli", "2", 2000, 1000000, "other-credit");
        TransferDecisions.set(context, projected, replacement, REJECTED);
    }

    @Test(expected = IllegalArgumentException.class)
    public void cannotPairMovementWithItself() throws Exception {
        TransferDecisions.set(context, debit, debit, CONFIRMED);
    }
}
