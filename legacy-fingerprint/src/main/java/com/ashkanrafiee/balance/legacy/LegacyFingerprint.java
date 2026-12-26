package com.ashkanrafiee.balance.legacy;

import android.content.Context;
import android.hardware.fingerprint.FingerprintManager;
import android.os.CancellationSignal;

import java.security.Signature;

/** Platform fingerprint API for Android 8–10. Never expose removed SDK types to callers. */
@SuppressWarnings("deprecation")
public final class LegacyFingerprint {
    private LegacyFingerprint() {}

    public interface Callback {
        void authenticated(Signature signer);
        void failed(boolean canceled);
    }

    public static boolean available(Context context) {
        FingerprintManager manager = context.getSystemService(FingerprintManager.class);
        return manager != null && manager.isHardwareDetected() && manager.hasEnrolledFingerprints();
    }

    public static boolean start(Context context, Signature signer, CancellationSignal cancel,
                                Callback callback) {
        FingerprintManager manager = context.getSystemService(FingerprintManager.class);
        if (manager == null) return false;
        manager.authenticate(new FingerprintManager.CryptoObject(signer), cancel, 0,
            new FingerprintManager.AuthenticationCallback() {
                @Override public void onAuthenticationSucceeded(
                        FingerprintManager.AuthenticationResult result) {
                    Signature authorized = null;
                    try {
                        if (result != null && result.getCryptoObject() != null)
                            authorized = result.getCryptoObject().getSignature();
                    } catch (RuntimeException ignored) {
                        // A malformed result must fail the challenge.
                    }
                    callback.authenticated(authorized);
                }

                @Override public void onAuthenticationFailed() {
                    callback.failed(false);
                }

                @Override public void onAuthenticationError(int code, CharSequence message) {
                    callback.failed(code == FingerprintManager.FINGERPRINT_ERROR_CANCELED
                        || code == FingerprintManager.FINGERPRINT_ERROR_USER_CANCELED);
                }
            }, null);
        return true;
    }
}
