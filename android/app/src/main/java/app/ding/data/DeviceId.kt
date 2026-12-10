package app.ding.data

import android.content.Context
import androidx.core.content.edit
import java.util.UUID

/** This phone's id in every change it records. Made once, then kept on the phone. */
object DeviceId {
    /** The preferences file it is kept in (never backed up: see the backup rules). */
    const val PREFS = "device"

    fun of(context: Context): String {
        val prefs = PhoneStorage.of(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getString("id", null)
            ?: UUID.randomUUID().toString().also { prefs.edit { putString("id", it) } }
    }
}
