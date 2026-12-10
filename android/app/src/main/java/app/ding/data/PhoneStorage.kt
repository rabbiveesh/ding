package app.ding.data

import android.content.Context
import android.os.UserManager
import java.io.File
import java.nio.file.Files

/**
 * Where Ding keeps its data on the phone: device-protected storage, which is readable right
 * after a reboot, before the phone is first unlocked, so timers and alarms ring then too
 * (the same choice the phone's own clock app makes).
 */
object PhoneStorage {
    /** The context whose files and preferences are device-protected. */
    fun of(context: Context): Context = context.createDeviceProtectedStorageContext()

    /** The change log's folder. */
    fun changes(context: Context) = File(of(context).filesDir, CHANGES)

    /**
     * Moves what older versions kept in credential-protected storage into device-protected
     * storage. Only possible while the phone is unlocked; it runs on every start until
     * there is nothing left to move. Nothing is overwritten: change files are unique by name.
     */
    fun moveOldData(context: Context) {
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return
        val deviceProtected = of(context)
        deviceProtected.moveSharedPreferencesFrom(context, DeviceId.PREFS)
        val old = File(context.filesDir, CHANGES)
        val files = old.listFiles() ?: return
        val new = changes(context).apply { mkdirs() }
        files.filter { it.isFile }.forEach { file ->
            val target = File(new, file.name)
            if (target.exists()) file.delete() else Files.move(file.toPath(), target.toPath())
        }
        old.delete()
    }

    private const val CHANGES = "changes"
}
