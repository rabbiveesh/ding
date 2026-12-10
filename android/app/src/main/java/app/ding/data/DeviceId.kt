package app.ding.data

import android.content.Context
import androidx.core.content.edit
import java.util.UUID

/** This phone's id in every change it records. Made once, then kept on the phone. */
fun deviceId(context: Context): String {
    val prefs = context.getSharedPreferences("device", Context.MODE_PRIVATE)
    return prefs.getString("id", null)
        ?: UUID.randomUUID().toString().also { prefs.edit { putString("id", it) } }
}
