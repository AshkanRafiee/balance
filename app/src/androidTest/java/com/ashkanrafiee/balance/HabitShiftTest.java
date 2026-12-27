package com.ashkanrafiee.balance;

import static org.junit.Assert.*;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class HabitShiftTest {
    private final LocalDate today = LocalDate.of(2026, 3, 10);
    private final ZoneId zone = ZoneId.of("America/New_York");
    private final List<Transaction> rows = new ArrayList<>();

    private void add(int age, long amount) {
        rows.add(new Transaction("A", today.minusDays(age).atStartOfDay(zone).toInstant().toEpochMilli(), amount));
    }

    private void week(int index, int count, long size) {
        for (int i = 0; i < count; i++) add(7 * (index + 1), -size);
    }

    private HabitShift detect() { return HabitShift.detect(rows, today, zone); }

    @Test public void minimumHistoryAndLocalDateBoundaries() {
        for (int i = 0; i < 11; i++) week(i, i < 4 ? 6 : 2, 100);
        add(0, -900);
        add(82, -100);
        assertNull(detect());
        add(84, -100);
        HabitShift change = detect();
        assertTrue(change.frequency);
        assertEquals(today.minusWeeks(4), change.since);
        assertEquals(2, change.before, 0);
        assertEquals(6, change.after, 0);
        assertEquals(4, change.sustained);
    }

    @Test public void sizeUsesWeeklyMediansAndIgnoresOutliers() {
        for (int i = 0; i < 24; i++) {
            week(i, 2, i < 7 ? 400 : 1000);
            add(i * 7 + 1, Long.MIN_VALUE);
            add(i * 7 + 1, 2000);
        }
        add(200, -500);
        HabitShift change = detect();
        assertFalse(change.frequency);
        assertEquals(1000, change.before, 0);
        assertEquals(400, change.after, 0);
        assertEquals(7, change.weeks);
        assertEquals(17, change.baseline);
    }

    @Test public void rejectsSpikesSmallChangesAndReversals() {
        for (int i = 0; i < 24; i++) week(i, i < 6 ? 11 : 10, i < 6 ? 120 : 100);
        week(0, 100, 9000);
        assertNull(detect());
        rows.clear();
        for (int i = 0; i < 24; i++) week(i, i > 0 && i < 8 ? 8 : 2, 100);
        assertNull(detect());
    }

    @Test public void gapPreventsInferenceEvenWithOldMarker() {
        for (int i = 0; i < 24; i++) if (i != 9) week(i, i < 5 ? 2 : 8, 100);
        add(190, 100);
        assertNull(detect());
    }

    @Test public void splitSearchCorrectionRejectsNominallySignificantCluster() {
        // Four high weeks out of seven land first: P = C(7,4)/C(24,4) before correction.
        for (int i = 0; i < 24; i++) week(i, i < 4 || i == 11 || i == 17 || i == 23 ? 8 : 2, 100);
        assertNull(detect());
    }
}
