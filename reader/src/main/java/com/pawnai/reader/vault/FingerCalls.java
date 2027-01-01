package com.pawnai.reader.vault;

import androidx.core.hardware.fingerprint.FingerprintManagerCompat;

/**
 * In Java on purpose: AndroidX declares the texts as never null, but the system passes null for an error it does not
 * know, and Kotlin would crash on that before the first line runs.
 */
@SuppressWarnings("deprecation")
abstract class FingerCalls extends FingerprintManagerCompat.AuthenticationCallback {
    abstract void help(int code, String text);

    abstract void error(int code);

    @Override public final void onAuthenticationHelp(int code, CharSequence text) { help(code, text == null ? "" : text.toString()); }

    @Override public final void onAuthenticationError(int code, CharSequence text) { error(code); }
}
