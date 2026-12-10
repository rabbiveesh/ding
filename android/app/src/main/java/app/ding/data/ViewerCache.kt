package app.ding.data

import android.content.Context
import androidx.core.content.edit

/**
 * Who last looked at this phone's data (the signed-in user's uid) and their households, kept
 * in device-protected storage, so the right things show (and ring) from the start, even
 * right after a reboot before the phone is first unlocked, when sign-in isn't readable yet.
 */
object ViewerCache {
    private const val PREFS = "viewer"

    data class Viewer(val uid: String, val households: List<String>)

    fun read(context: Context): Viewer? {
        val prefs = PhoneStorage.of(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val uid = prefs.getString("uid", null) ?: return null
        return Viewer(uid, prefs.getStringSet("households", null)?.sorted().orEmpty())
    }

    fun write(context: Context, viewer: Viewer?) =
        PhoneStorage.of(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            if (viewer == null) {
                clear()
            } else {
                putString("uid", viewer.uid)
                putStringSet("households", viewer.households.toSet())
            }
        }
}
