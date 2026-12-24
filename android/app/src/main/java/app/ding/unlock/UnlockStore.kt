package app.ding.unlock

import android.app.Activity
import android.content.Context
import app.ding.BuildConfig
import app.ding.core.SyncPlan

/**
 * Where this build sells the household sync unlock, if it sells it at all. Which store is a
 * build setting (`-Pding.sync=free|try-out|play`, see docs/play-billing.md), never the user's.
 */
interface UnlockStore {
    /** The store's name as the cloud records it with an unlock (`firebase/firestore.rules`). */
    val name: String

    /** Whether the unlock was bought with the store's account on this phone. Throws when the store can't be asked. */
    suspend fun bought(): Boolean

    /** The price as the store shows it, or null when the store can't say. */
    suspend fun price(): String?

    /** Asks the user to buy the unlock. */
    suspend fun buy(activity: Activity): Bought

    /** How a purchase went. */
    sealed interface Bought {
        data object Done : Bought

        data object Cancelled : Bought

        /** The purchase is waiting on payment (Play's slower payment methods); it counts once paid. */
        data object Pending : Bought

        /** It didn't go through; [message] is the string resource that says why. */
        data class Failed(val message: Int) : Bought
    }

    /** Thrown by [bought] when the store can't be reached. */
    class Unreachable(cause: Throwable? = null) : Exception(cause)

    companion object {
        /** How sync is had in this build. */
        val plan: SyncPlan = if (BuildConfig.SYNC_STORE == "free") SyncPlan.FREE else SyncPlan.UNLOCK

        /** This build's store, or null when sync is free. */
        fun of(context: Context): UnlockStore? = when (BuildConfig.SYNC_STORE) {
            "play" -> PlayUnlockStore.get(context)
            "try-out" -> TryOutUnlockStore(context)
            else -> null
        }
    }
}
