# Keep legacy references behind LockManager's SDK guard, including after R8 optimization.
-keep,allowobfuscation class com.ashkanrafiee.balance.legacy.LegacyFingerprint** { *; }
-dontwarn android.hardware.fingerprint.FingerprintManager
-dontwarn android.hardware.fingerprint.FingerprintManager$*
