package app.ding.sync

import android.content.Context
import android.os.UserManager
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.appCheck
import com.google.firebase.firestore.firestore
import com.google.firebase.firestore.firestoreSettings
import com.google.firebase.firestore.memoryCacheSettings

/**
 * Firebase, set up once the phone has been unlocked: sign-in and the cloud's settings live
 * in credential-protected storage, which isn't there right after a reboot, when Ding may
 * already be running to ring an alarm.
 */
object CloudSetup {
    @Volatile private var done = false

    /** Sets Firebase up if it can be; false while the phone hasn't been unlocked since it started. */
    fun ready(context: Context): Boolean {
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return false
        if (done) return true
        synchronized(this) {
            if (!done) {
                if (FirebaseApp.getApps(context).isEmpty()) FirebaseApp.initializeApp(context.applicationContext)
                Firebase.appCheck.installAppCheckProviderFactory(appCheckProvider())
                // Every save is on the phone already; the cloud's own offline copy would only duplicate it.
                Firebase.firestore.firestoreSettings = firestoreSettings {
                    setLocalCacheSettings(memoryCacheSettings {})
                }
                done = true
            }
        }
        return true
    }
}
