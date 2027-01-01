package app.ding.sync

import android.content.Context
import app.ding.R
import app.ding.core.DingException
import app.ding.core.RunningTimer
import app.ding.core.offerLastsSecs
import app.ding.core.sentTimerMessage
import app.ding.data.ViewerCache
import app.ding.runningTimers
import app.ding.ui.userMessage
import com.google.firebase.FirebaseException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Sending a running timer to the household: the core writes the offer, and Ding's relay
 * (`relay/`) pushes it to the other person's phones. The relay checks who is sending, so
 * it gets the user's Firebase ID token.
 */
object SentTimers {
    /** How sending went. */
    sealed interface Outcome {
        /** Pushed to [phones] of the other person's phones (none: they have no phone Ding can reach yet). */
        data class Sent(val phones: Int) : Outcome

        /** Not signed in, or in no household: there is nobody to send to. */
        data object NoHousehold : Outcome

        /** The core refused (the timer is ringing, say): its message. */
        data class Refused(val message: String) : Outcome

        data object Offline : Outcome
    }

    /** Whether there is a household to send to: signed in, and in one. */
    fun canSend(context: Context): Boolean {
        val user = Account.current(context) ?: return false
        return ViewerCache.read(context)?.takeIf { it.uid == user.uid }?.households.orEmpty().isNotEmpty()
    }

    /** Sends [timer] to the rest of the household. */
    suspend fun send(context: Context, timer: RunningTimer): Outcome {
        val user = Account.current(context) ?: return Outcome.NoHousehold
        val household = ViewerCache.read(context)?.takeIf { it.uid == user.uid }?.households?.firstOrNull()
            ?: return Outcome.NoHousehold
        val runs = context.runningTimers() ?: return Outcome.NoHousehold
        val from = user.displayName?.takeIf { it.isNotBlank() } ?: user.email.orEmpty()
        val sent = try {
            runs.send(timer.runId, from)
        } catch (e: DingException) {
            return Outcome.Refused(e.userMessage)
        }
        val body = JSONObject()
            .put("household", household)
            .put("timer", sentTimerMessage(sent).toString(Charsets.UTF_8))
            .put("ttlSecs", offerLastsSecs(sent, System.currentTimeMillis().toDouble()).toLong())
        return try {
            val idToken = user.getIdToken(false).await().token ?: return Outcome.NoHousehold
            post(context.getString(R.string.relay_url), idToken, body)
        } catch (_: FirebaseException) {
            Outcome.Offline
        } catch (_: IOException) {
            Outcome.Offline
        }
    }

    private suspend fun post(url: String, idToken: String, body: JSONObject): Outcome = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $idToken")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            when (connection.responseCode) {
                HttpURLConnection.HTTP_OK -> Outcome.Sent(
                    JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).optInt("reached")
                )

                // Not in the household after all (left, or the last known list is stale).
                HttpURLConnection.HTTP_FORBIDDEN, HttpURLConnection.HTTP_UNAUTHORIZED -> Outcome.NoHousehold

                else -> Outcome.Offline
            }
        } finally {
            connection.disconnect()
        }
    }

    private const val TIMEOUT_MS = 15_000
}
