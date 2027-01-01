package app.ding.sync

import android.content.Context
import androidx.core.content.edit
import app.ding.data.DeviceId
import app.ding.data.PhoneStorage
import com.google.android.gms.tasks.Tasks
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import java.util.concurrent.TimeUnit

/**
 * Where the household can push timers to this phone: its push (FCM) token, kept for each
 * household the user is in at `households/{id}/devices/{device id}`, so Ding's relay can
 * find it. Written only when the token or the households change. Calls block.
 */
object PushAddress {
    private const val PREFS = "push"
    private const val TIMEOUT_SECS = 60L

    /** Makes sure each of [households] knows this phone's push token, as [uid]'s. */
    fun register(context: Context, db: FirebaseFirestore, uid: String, households: List<String>) {
        val token = Tasks.await(FirebaseMessaging.getInstance().token, TIMEOUT_SECS, TimeUnit.SECONDS)
        val device = DeviceId.of(context)
        val prefs = PhoneStorage.of(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val known = prefs.getStringSet("registered", null).orEmpty()
        val wanted = households.map { "$uid|$it|$token" }.toSet()
        for (household in households.filter { "$uid|$it|$token" !in known }) {
            val doc = db.collection("households").document(household).collection("devices").document(device)
            Usage.counted(db, uid, device, 0) { tx -> tx.set(doc, mapOf("uid" to uid, "token" to token)) }
        }
        prefs.edit { putStringSet("registered", wanted) }
    }

    /** The token changed: it is written again with the next sync. */
    fun forget(context: Context) =
        PhoneStorage.of(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { clear() }
}
