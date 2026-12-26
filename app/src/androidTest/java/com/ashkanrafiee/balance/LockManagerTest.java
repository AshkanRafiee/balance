package com.ashkanrafiee.balance;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Base64;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Covers the in-app lock: PIN/password hashing, fingerprint binding state, and the app-wide
 *  session locking that re-engages whenever the last screen leaves the foreground. */
@RunWith(AndroidJUnit4.class)
public class LockManagerTest {

    private Context ctx;

    @Before public void setUp() {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit().clear().commit();
        LockManager.resetSessionForTest();
    }

    @After public void tearDown() {
        LockManager.disable(ctx);
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit().clear().commit();
        LockManager.resetSessionForTest();
    }

    @Test public void fingerprintWithoutBinding_failsClosedAndKeepsPinAvailable() {
        LockManager.enable(ctx, "1234", true, false);
        LockManager.setFingerprintEnabled(ctx, false);
        assertEquals(LockManager.FP_UNAVAILABLE, LockManager.fpStatus(ctx));
        List<Integer> errors = new ArrayList<>();
        org.junit.Assert.assertNull(LockManager.startFingerprint(ctx, new LockManager.FpCallback() {
            @Override public void onFpSucceeded() { org.junit.Assert.fail("No fingerprint binding"); }
            @Override public void onFpFailed(int error) { errors.add(error); }
        }));
        assertEquals(java.util.Collections.singletonList(R.string.lock_error_fingerprint_unavailable), errors);
        assertTrue(LockManager.verify(ctx, "1234"));
    }

    @Test public void enableThenVerify_acceptsOnlyTheRightCode() {
        LockManager.enable(ctx, "1234", true, false);
        assertTrue(LockManager.isEnabled(ctx));
        assertTrue(LockManager.isPinMode(ctx));
        assertTrue(LockManager.verify(ctx, "1234"));
        assertFalse(LockManager.verify(ctx, "0000"));
    }

    @Test public void changeCode_invalidatesThePreviousCode() {
        LockManager.enable(ctx, "1234", true, false);
        LockManager.changeCode(ctx, "5678", true);
        assertTrue(LockManager.isPinMode(ctx));
        assertTrue(LockManager.verify(ctx, "5678"));
        assertFalse(LockManager.verify(ctx, "1234"));
    }

    @Test public void changeToPassword_togglesToPasswordMode() {
        LockManager.enable(ctx, "1234", true, false);
        LockManager.changeCode(ctx, "MyPassw0rd", false);
        assertFalse(LockManager.isPinMode(ctx));
        assertTrue(LockManager.verify(ctx, "MyPassw0rd"));
        assertFalse(LockManager.verify(ctx, "1234"));
    }

    /** A lock written by an older build at a different work factor must keep verifying at its own
     *  factor first, then be re-derived to the current factor in the background. */
    @Test public void legacyFactorLock_rehashesToTheCurrentFactorAfterVerify() {
        LockManager.enable(ctx, "1234", true, false);
        byte[] salt = new byte[16];
        byte[] legacy = pbkdf2("1234", salt, 30_000);
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putString(LockManager.KEY_LOCK_SALT, Base64.encodeToString(salt, Base64.NO_WRAP))
            .putInt(LockManager.KEY_LOCK_ITERATIONS, 30_000)
            .putString(LockManager.KEY_LOCK_HASH, Base64.encodeToString(legacy, Base64.NO_WRAP))
            .commit();
        assertTrue("Legacy factor must still verify", LockManager.verify(ctx, "1234"));
        assertFalse(LockManager.verify(ctx, "0000"));

        android.content.SharedPreferences p =
            ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        long deadline = SystemClock.uptimeMillis() + 5000;
        int iterations;
        while ((iterations = p.getInt(LockManager.KEY_LOCK_ITERATIONS, 0))
                != LockManager.LOCK_ITERATIONS && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50);
        }
        assertEquals("The lock must be re-derived to the current factor", LockManager.LOCK_ITERATIONS, iterations);
        assertTrue(LockManager.verify(ctx, "1234"));
    }

    @Test public void legacyRehash_cannotReplaceAChangedCode() throws Exception {
        LockManager.enable(ctx, "1234", true, false);
        byte[] salt = new byte[16];
        String saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP);
        String legacyHashB64 = Base64.encodeToString(pbkdf2("1234", salt, 30_000), Base64.NO_WRAP);
        SharedPreferences p = ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        p.edit()
            .putString(LockManager.KEY_LOCK_SALT, saltB64)
            .putInt(LockManager.KEY_LOCK_ITERATIONS, 30_000)
            .putString(LockManager.KEY_LOCK_HASH, legacyHashB64)
            .commit();

        LockManager.changeCode(ctx, "5678", true);
        assertFalse("A stale rehash must lose the compare-and-set", invokeReplaceHash(
            p, saltB64, legacyHashB64, 30_000, "stale-replacement"));
        assertTrue(LockManager.verify(ctx, "5678"));
        assertFalse(LockManager.verify(ctx, "1234"));
    }

    @Test public void legacyRehash_cannotReenableADisabledLock() throws Exception {
        LockManager.enable(ctx, "1234", true, false);
        byte[] salt = new byte[16];
        String saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP);
        String legacyHashB64 = Base64.encodeToString(pbkdf2("1234", salt, 30_000), Base64.NO_WRAP);
        SharedPreferences p = ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        p.edit()
            .putString(LockManager.KEY_LOCK_SALT, saltB64)
            .putInt(LockManager.KEY_LOCK_ITERATIONS, 30_000)
            .putString(LockManager.KEY_LOCK_HASH, legacyHashB64)
            .commit();

        LockManager.disable(ctx);
        assertFalse("A stale rehash must not restore a disabled lock", invokeReplaceHash(
            p, saltB64, legacyHashB64, 30_000, "stale-replacement"));
        assertTrue(LockManager.verify(ctx, "anything"));
        assertFalse(LockManager.isEnabled(ctx));
    }

    @Test public void disable_forgetsEverything() {
        LockManager.enable(ctx, "1234", true, false);
        LockManager.disable(ctx);
        assertFalse(LockManager.isEnabled(ctx));
        assertTrue("Disabled lock must never block", LockManager.verify(ctx, "whatever"));
        assertTrue(LockManager.verify(ctx, ""));
    }

    @Test public void verify_whenDisabled_alwaysSucceeds() {
        assertTrue(LockManager.verify(ctx, "anything"));
        assertTrue(LockManager.verify(ctx, null));
    }

    @Test public void wrongEntries_countDownAndStillRefusedDuringWhatTheyTrigger() {
        LockManager.enable(ctx, "1234", true, false);
        for (int i = 0; i < LockManager.MAX_ATTEMPTS - 1; i++) {
            assertFalse(LockManager.verify(ctx, "9999"));
            assertEquals(LockManager.MAX_ATTEMPTS - (i + 1), LockManager.attemptsRemaining(ctx));
        }
        assertFalse(LockManager.verify(ctx, "9999"));
        assertEquals("Five wrong codes leave no attempts on the counter", 0,
            LockManager.attemptsRemaining(ctx));
        long cooldown = LockManager.cooldownRemainingMs(ctx);
        assertTrue("The fifth wrong code must start a cooldown", cooldown > 0);
        assertFalse("The right code is still refused while the cooldown runs",
            LockManager.verify(ctx, "1234"));
        long after = LockManager.cooldownRemainingMs(ctx);
        assertTrue("The cooldown is still running",
            after > 0);
        assertTrue("A refused check must not extend the cooldown",
            after <= cooldown);
    }

    @Test public void successfulVerify_clearsTheAttemptAccounting() {
        LockManager.enable(ctx, "1234", true, false);
        assertFalse(LockManager.verify(ctx, "9999"));
        assertFalse(LockManager.verify(ctx, "8888"));
        assertEquals(LockManager.MAX_ATTEMPTS - 2, LockManager.attemptsRemaining(ctx));
        assertTrue(LockManager.verify(ctx, "1234"));
        assertEquals("A success gives a fresh set of attempts",
            LockManager.MAX_ATTEMPTS, LockManager.attemptsRemaining(ctx));
    }

    @Test public void expiredCooldown_restoresFreshAttempts() {
        LockManager.enable(ctx, "1234", true, false);
        for (int i = 0; i < LockManager.MAX_ATTEMPTS; i++) LockManager.verify(ctx, "9999");
        assertTrue(LockManager.cooldownRemainingMs(ctx) > 0);

        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putLong(LockManager.KEY_LOCK_UNTIL, System.currentTimeMillis() - 1000).commit();
        assertEquals(0, LockManager.cooldownRemainingMs(ctx));
        assertEquals("An expired cooldown restores a fresh set of attempts",
            LockManager.MAX_ATTEMPTS, LockManager.attemptsRemaining(ctx));
        assertTrue("The right code unlocks again once the cooldown is over",
            LockManager.verify(ctx, "1234"));
    }

    /** The cooldown deadline is stored on the monotonic clock, so changing the device clock can
     *  neither skip nor extend the lockout: an era past its deadline reads as an expired cooldown. */
    @Test public void cooldown_isStoredOnTheMonotonicClock() {
        LockManager.enable(ctx, "1234", true, false);
        for (int i = 0; i < LockManager.MAX_ATTEMPTS; i++) LockManager.verify(ctx, "9999");
        long stored = ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE)
            .getLong(LockManager.KEY_LOCK_UNTIL, 0);
        assertTrue("The fifth wrong code must write a cooldown deadline", stored > 0);
        assertTrue("The deadline must be monotonic uptime, not an epoch wall-clock value",
            stored < 1_000_000_000_000L);
        long remaining = LockManager.cooldownRemainingMs(ctx);
        assertTrue("The stored deadline must still read as an active cooldown", remaining > 0);

        // Aging the deadline out must restore the attempts (as a real reader would observe).
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putLong(LockManager.KEY_LOCK_UNTIL, SystemClock.elapsedRealtime() - 1000).commit();
        assertEquals("An aged monotonic deadline must read as expired", 0,
            LockManager.cooldownRemainingMs(ctx));
    }

    /** A cooldown written by an older build as an epoch-millis deadline must still be honoured: a
     *  still-running lockout stays wedged, and an expired one clears. */
    @Test public void legacyEpochCooldown_isStillHonoured() {
        LockManager.enable(ctx, "1234", true, false);
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putLong(LockManager.KEY_LOCK_UNTIL, System.currentTimeMillis() + 3000).commit();
        long remaining = LockManager.cooldownRemainingMs(ctx);
        assertTrue("A legacy epoch deadline in the future must still run", remaining > 0);
        assertTrue("It must run for as long as the stored deadline implies", remaining <= 3000);
        assertFalse("The lock must stay refused under a legacy epoch cooldown",
            LockManager.verify(ctx, "1234"));

        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putLong(LockManager.KEY_LOCK_UNTIL, System.currentTimeMillis() - 1000).commit();
        assertEquals("An expired legacy deadline must clear the cooldown", 0,
            LockManager.cooldownRemainingMs(ctx));
        assertTrue("The right code unlocks once a legacy cooldown lapses",
            LockManager.verify(ctx, "1234"));
    }

    /** A reboot changes uptime's origin. The persisted wall deadline carries the remaining bounded
     *  cooldown across that change, then the new boot returns to monotonic time. */
    @Test public void cooldown_survivesRebootWithABoundedWallClockFallback() throws Exception {
        SharedPreferences p = ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        p.edit().putLong(LockManager.KEY_LOCK_UNTIL, 80_000L).commit();

        long first = invokeLockoutRemaining(p, 50_000L, 2_000_000_000_000L, 11L);
        assertEquals(30_000L, first);

        long afterReboot = invokeLockoutRemaining(p, 100L, 2_000_000_005_000L, 12L);
        assertEquals("The wall-clock fallback preserves the remaining cooldown",
            25_000L, afterReboot);
        assertTrue("A fallback must be bounded by the maximum cooldown",
            afterReboot <= 10 * 60_000L);

        long onSameBoot = invokeLockoutRemaining(p, 10_000L, 2_000_000_006_000L, 12L);
        assertEquals("The reanchored deadline returns to monotonic time", 15_100L, onSameBoot);
    }

    @Test public void secondLockout_outlastsTheFirst() {
        LockManager.enable(ctx, "1234", true, false);
        for (int i = 0; i < LockManager.MAX_ATTEMPTS; i++) LockManager.verify(ctx, "9999");
        long first = LockManager.cooldownRemainingMs(ctx);
        assertTrue(first > 0);

        // Age the first cooldown out, then fail to the lockout again without any success in between.
        ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE).edit()
            .putLong(LockManager.KEY_LOCK_UNTIL, System.currentTimeMillis() - 1000).commit();
        for (int i = 0; i < LockManager.MAX_ATTEMPTS; i++) LockManager.verify(ctx, "9999");
        long second = LockManager.cooldownRemainingMs(ctx);
        assertTrue("The repeated lockout must last longer than the first", second > first);
        assertFalse("The lock must stay wedged until the second cooldown expires",
            LockManager.verify(ctx, "1234"));
    }

    @Test public void validCode_enforcesLengthsAndDigits() {
        assertTrue(LockManager.validCode("1234", true));
        assertTrue(LockManager.validCode("123456", true));
        assertFalse(LockManager.validCode("123", true));
        assertFalse(LockManager.validCode("1234567", true));
        assertFalse("PINs are digits only", LockManager.validCode("12a4", true));
        assertFalse(LockManager.validCode("", true));
        assertTrue(LockManager.validCode("abcdef", false));
        assertTrue(LockManager.validCode("a1b2c3", false));
        assertFalse("Passwords need at least 6 chars", LockManager.validCode("abcde", false));
        assertFalse(LockManager.validCode(null, false));
    }

    @Test public void session_engagesWhenNoScreenIsForeground() {
        LockManager.enable(ctx, "1234", true, false);
        assertFalse("Setting the lock in a live session must not lock it", LockManager.isSessionLocked());
        LockManager.unlockSession();

        // First screen arriving after the app was backgrounded locks the session.
        LockManager.registerActivityStart(ctx);
        assertTrue("Reopening the app must lock", LockManager.isSessionLocked());

        // Navigating to a second screen (still foreground) must not re-lock.
        LockManager.unlockSession();
        LockManager.registerActivityStart(ctx);
        assertFalse("Second screen must not re-lock", LockManager.isSessionLocked());

        // Leaving one screen, with another still up, keeps the session open.
        assertFalse("One screen still foreground: stay open",
            LockManager.registerActivityStop());

        // The last screen leaving the foreground locks, ready for the next entry.
        assertTrue("Last screen gone: the stop reports the end of the session",
            LockManager.registerActivityStop());
        assertTrue("No screen left: session locks", LockManager.isSessionLocked());
    }

    /** When the app hands over to a system activity (the backup/restore file picker) the session
     *  must stay open; the moment the user returns the hold is consumed, so a genuine background
     *  after that locks again immediately rather than riding out the grace window. */
    @Test public void holdUnlock_keepsTheSessionOpenAcrossASystemPicker() {
        LockManager.enable(ctx, "1234", true, false);
        LockManager.unlockSession();
        LockManager.registerActivityStart(ctx);
        LockManager.unlockSession();

        // Launching the picker: the only screen stops but the session must not lock.
        LockManager.holdUnlock();
        assertFalse("Picker takeover must not lock the session",
            LockManager.registerActivityStop());
        assertFalse(LockManager.isSessionLocked());

        // Returning within the grace window stays open.
        LockManager.registerActivityStart(ctx);
        assertFalse("Returning from the picker must not lock within the grace window",
            LockManager.isSessionLocked());

        // The hold was consumed on return, so backgrounding right away locks again.
        assertTrue("A stop right after returning must end the session",
            LockManager.registerActivityStop());
        assertTrue("Session must lock as soon as the hold is consumed",
            LockManager.isSessionLocked());

        // Reopening asks for the code: the old behavior still holds on a real background.
        LockManager.unlockSession();
        LockManager.expireHoldForTest();
        LockManager.registerActivityStart(ctx);
        assertTrue("Reopening after a real background must lock", LockManager.isSessionLocked());
    }

    /** A pause arms the lock; with no screen coming back it must engage shortly after, covering
     *  ROMs whose {@code onStop} is delayed or never delivered. */
    @Test public void scheduledLock_engagesWhenTheAppLeavesTheForeground() {
        LockManager.enable(ctx, "1234", true, false);
        LockManager.unlockSession();
        LockManager.registerActivityStart(ctx);
        LockManager.unlockSession();
        assertFalse("Foreground session starts open", LockManager.isSessionLocked());

        LockManager.scheduleLock(ctx);
        SystemClock.sleep(LockManager.LOCK_DELAY_MS + 250);
        assertTrue("A pause with no resume must lock the session", LockManager.isSessionLocked());
    }

    /** Navigating between our own screens pauses one and starts another; the start must cancel the
     *  armed lock so the app never flashes the lock screen on an in-app hand-off. */
    @Test public void scheduledLock_isCancelledByTheNextScreen() {
        LockManager.enable(ctx, "1234", true, false);
        LockManager.unlockSession();
        LockManager.registerActivityStart(ctx);
        LockManager.unlockSession();

        LockManager.scheduleLock(ctx);
        LockManager.registerActivityStart(ctx);
        assertFalse("The start must cancel the arm immediately", LockManager.isSessionLocked());
        SystemClock.sleep(LockManager.LOCK_DELAY_MS + 250);
        assertFalse("Navigating between our own screens must not lock",
            LockManager.isSessionLocked());
    }

    /** A ROM that skips one onStop leaves the start count skewed; the armed fallback must still
     *  lock on the next real background instead of being cancelled by that stop. */
    @Test public void skippedStop_doesNotDefeatTheArmedLock() {
        LockManager.enable(ctx, "1234", true, false);
        LockManager.unlockSession();
        LockManager.registerActivityStart(ctx);
        LockManager.unlockSession();

        // Background with onStop skipped: the armed lock fires, then a return skews the count to 2.
        LockManager.scheduleLock(ctx);
        SystemClock.sleep(LockManager.LOCK_DELAY_MS + 250);
        LockManager.registerActivityStart(ctx);
        LockManager.unlockSession();
        assertFalse(LockManager.isSessionLocked());

        // The next background delivers onStop (count 2 -> 1, not the last); the arm must survive it.
        LockManager.scheduleLock(ctx);
        LockManager.registerActivityStop();
        SystemClock.sleep(LockManager.LOCK_DELAY_MS + 250);
        assertTrue("A skewed start count must not defeat the fallback lock", LockManager.isSessionLocked());
    }

    @Test public void fingerprint_state_isUnavailableWithoutBinding() {
        assertFalse(LockManager.isFingerprintEnabled(ctx));
        assertTrue(LockManager.fpStatus(ctx) == LockManager.FP_UNAVAILABLE);
    }

    @Test public void fingerprintBinding_togglesCleanly() {
        LockManager.enable(ctx, "1234", true, false);
        // Some devices (software-keymaster emulators without a fingerprint template) cannot
        // authorise a keystore key at all; the app must degrade gracefully either way.
        boolean canBind = LockManager.setFingerprintEnabled(ctx, true);
        assertTrue("Binding state must mirror the outcome", LockManager.isFingerprintEnabled(ctx) == canBind);
        assertTrue(LockManager.setFingerprintEnabled(ctx, false));
        assertFalse(LockManager.isFingerprintEnabled(ctx));
        assertTrue(LockManager.fpStatus(ctx) == LockManager.FP_UNAVAILABLE);
    }

    @Test public void legacyFingerprint_requiresReenrollmentButKeepsPin() {
        LockManager.enable(ctx, "1234", true, false);
        SharedPreferences preferences = ctx.getSharedPreferences(BalanceData.PREFS_PREF, Context.MODE_PRIVATE);
        preferences.edit().putString("lock_fp_chain", "legacy")
            .putString("lock_fp_challenge", "legacy").commit();
        assertFalse(LockManager.isFingerprintEnabled(ctx));
        assertEquals(LockManager.FP_UNAVAILABLE, LockManager.fpStatus(ctx));
        assertTrue(LockManager.verify(ctx, "1234"));
        LockManager.setFingerprintEnabled(ctx, false);
        assertFalse(preferences.contains("lock_fp_chain"));
        assertFalse(preferences.contains("lock_fp_challenge"));
    }

    @Test public void fingerprintKey_requiresAuthenticationForEverySignature() {
        android.security.keystore.KeyGenParameterSpec spec = LockManager.fingerprintKeySpec();
        assertTrue(spec.isUserAuthenticationRequired());
        assertTrue(spec.isInvalidatedByBiometricEnrollment());
        assertEquals(android.security.keystore.KeyProperties.PURPOSE_SIGN, spec.getPurposes());
        assertTrue(spec.getUserAuthenticationValidityDurationSeconds() <= 0);
        if (android.os.Build.VERSION.SDK_INT >= 30)
            assertEquals(android.security.keystore.KeyProperties.AUTH_BIOMETRIC_STRONG,
                spec.getUserAuthenticationType());
    }

    @Test public void fingerprintProof_requiresTheBoundKey() throws Exception {
        java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("EC");
        generator.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
        java.security.KeyPair bound = generator.generateKeyPair();
        java.security.Signature signer = java.security.Signature.getInstance("SHA256withECDSA");
        signer.initSign(bound.getPrivate());
        assertTrue(LockManager.verifyFingerprint(signer, bound.getPublic()));
        signer.initSign(generator.generateKeyPair().getPrivate());
        assertFalse(LockManager.verifyFingerprint(signer, bound.getPublic()));
    }

    @Test public void disabling_removesTheFingerprintBinding() {
        LockManager.enable(ctx, "1234", true, true);
        LockManager.disable(ctx);
        assertFalse("Fingerprint material must be cleared with the lock", LockManager.isFingerprintEnabled(ctx));
        assertTrue(LockManager.fpStatus(ctx) == LockManager.FP_UNAVAILABLE);
    }

    /** While the lock is enabled the widget trades the balances for the lock glyph and message. */
    @Test public void widget_showsLockInsteadOfBalancesWhileEnabled() {
        Context c = LocaleHelper.wrap(ctx);
        LockManager.enable(ctx, "1234", true, false);
        RemoteViews views = BalanceWidgetProvider.buildViews(ctx);
        LinearLayout root = (LinearLayout) views.apply(ctx, new FrameLayout(ctx));
        List<String> texts = new ArrayList<>();
        collectText(root, texts);
        boolean hasIcon = hasImage(root);
        assertTrue(texts.contains(c.getString(R.string.widget_locked_message)));
        assertTrue("Locked widget must draw the lock glyph", hasIcon);

        LockManager.disable(ctx);
        views = BalanceWidgetProvider.buildViews(ctx);
        LinearLayout normal = (LinearLayout) views.apply(ctx, new FrameLayout(ctx));
        List<String> normalTexts = new ArrayList<>();
        collectText(normal, normalTexts);
        assertFalse("Unlocked widget hides the locked message",
            normalTexts.contains(c.getString(R.string.widget_locked_message)));
    }

    private static void collectText(LinearLayout root, List<String> out) {
        for (int i = 0; i < root.getChildCount(); i++) {
            android.view.View v = root.getChildAt(i);
            if (v instanceof TextView) out.add(((TextView) v).getText().toString());
            else if (v instanceof LinearLayout) collectText((LinearLayout) v, out);
        }
    }

    private static boolean hasImage(LinearLayout root) {
        for (int i = 0; i < root.getChildCount(); i++) {
            android.view.View v = root.getChildAt(i);
            if (v instanceof ImageView) return true;
            if (v instanceof LinearLayout && hasImage((LinearLayout) v)) return true;
        }
        return false;
    }

    /** PBKDF2-SHA256 on the caller's behalf, to fabricate a lock hash at an arbitrary factor. */
    private static byte[] pbkdf2(String code, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(code.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static boolean invokeReplaceHash(SharedPreferences p, String saltB64,
            String hashB64, int iterations, String replacement) throws Exception {
        Method method = LockManager.class.getDeclaredMethod("replaceHashIfUnchanged",
            SharedPreferences.class, String.class, String.class, int.class, String.class);
        method.setAccessible(true);
        return (Boolean) method.invoke(null, p, saltB64, hashB64, iterations, replacement);
    }

    private static long invokeLockoutRemaining(SharedPreferences p, long elapsed, long wall,
            long boot) throws Exception {
        Method method = LockManager.class.getDeclaredMethod("lockoutRemainingMs",
            SharedPreferences.class, long.class, long.class, long.class);
        method.setAccessible(true);
        return (Long) method.invoke(null, p, elapsed, wall, boot);
    }
}
