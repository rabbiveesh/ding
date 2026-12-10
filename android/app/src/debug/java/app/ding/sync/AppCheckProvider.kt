package app.ding.sync

import com.google.firebase.appcheck.AppCheckProviderFactory
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

/**
 * Debug builds prove themselves to App Check with a debug token, which the phone writes to
 * the log on first use and which is registered in the Firebase console (docs/firebase-setup.md).
 */
fun appCheckProvider(): AppCheckProviderFactory = DebugAppCheckProviderFactory.getInstance()
