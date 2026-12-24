package app.ding.sync

import android.content.Context
import androidx.core.content.edit
import app.ding.core.HouseholdMember
import app.ding.core.HouseholdSeen
import app.ding.core.Parting
import app.ding.core.SyncAccess
import app.ding.core.partings
import app.ding.data.PhoneStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The other person stopping sharing, for the notice on the Now tab. Kept on this phone only
 * (it is about what this phone last saw): the households and members seen at the last sync,
 * and the partings the user hasn't dismissed yet. Who counts as having left is the core's
 * rule (`partings`).
 */
object Partings {
    private const val PREFS = "partings"
    private const val SEEN_BY = "seenBy"
    private const val SEEN = "seen"
    private const val UNREAD = "unread"

    private val current = MutableStateFlow<List<Parting>?>(null)

    /** Partings not yet dismissed, again whenever that changes. */
    fun updates(context: Context): StateFlow<List<Parting>?> {
        if (current.value == null) current.value = unread(context)
        return current.asStateFlow()
    }

    /** Takes in [households] as [uid] sees them now, with sync at [access], noting anyone who left since last time. */
    fun seen(context: Context, uid: String, households: List<Household>, access: SyncAccess) {
        val prefs = prefs(context)
        val before = if (prefs.getString(SEEN_BY, null) == uid) readSeen(prefs.getString(SEEN, null)) else emptyList()
        val now = households.map { h -> HouseholdSeen(h.id, h.emails.map { (u, e) -> HouseholdMember(u, e) }) }
        val left = partings(uid, before, now, access)
        val unread = unread(context) + left
        prefs.edit {
            putString(SEEN_BY, uid)
            putString(SEEN, writeSeen(now))
            putString(UNREAD, writePartings(unread))
        }
        current.value = unread
    }

    /** The user has read the notice. */
    fun dismiss(context: Context) {
        prefs(context).edit { remove(UNREAD) }
        current.value = emptyList()
    }

    private fun prefs(context: Context) = PhoneStorage.of(context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun unread(context: Context): List<Parting> = prefs(context).getString(UNREAD, null)?.let { json ->
        JSONArray(json).let { array ->
            (0 until array.length()).map { array.getJSONObject(it) }
                .map { Parting(it.getString("email"), it.getBoolean("lostSync")) }
        }
    }.orEmpty()

    private fun writePartings(partings: List<Parting>) = JSONArray(
        partings.map { JSONObject(mapOf("email" to it.email, "lostSync" to it.lostSync)) }
    ).toString()

    private fun readSeen(json: String?): List<HouseholdSeen> = json?.let {
        JSONArray(it).let { array ->
            (0 until array.length()).map { array.getJSONObject(it) }.map { h ->
                val members = h.getJSONObject("members")
                HouseholdSeen(
                    h.getString("household"),
                    members.keys().asSequence().map { u -> HouseholdMember(u, members.getString(u)) }.toList()
                )
            }
        }
    }.orEmpty()

    private fun writeSeen(seen: List<HouseholdSeen>) = JSONArray(
        seen.map { h ->
            JSONObject(
                mapOf(
                    "household" to h.household,
                    "members" to JSONObject(h.members.associate { it.uid to it.email })
                )
            )
        }
    ).toString()
}
