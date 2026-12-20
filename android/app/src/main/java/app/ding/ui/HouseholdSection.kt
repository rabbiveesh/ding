package app.ding.ui

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.ding.DingApp
import app.ding.R
import app.ding.core.DingException
import app.ding.sync.Household
import app.ding.sync.Households
import app.ding.sync.Invite
import app.ding.sync.SyncSchedule
import app.ding.sync.leaveHousehold
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.firestore
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the user stands with sharing: their household, and invites either way. */
private data class Sharing(val household: Household?, val sent: Invite?, val invited: Invite?)

/** Sharing sets with a second person: inviting them by email, joining, leaving. */
@Composable
fun HouseholdSection(user: FirebaseUser) {
    val context = LocalContext.current
    val app = context.applicationContext as DingApp
    val scope = rememberCoroutineScope()
    val households = remember(user.uid) { Households(Firebase.firestore, user.uid, user.email.orEmpty()) }
    var sharing by remember { mutableStateOf<Sharing?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    // Does [action] off the main thread, then reads where things stand again.
    fun act(action: () -> Unit) {
        scope.launch {
            busy = true
            // The action, then where things stand (read again even if the action failed).
            val (failed, result) = withContext(Dispatchers.IO) {
                val failed = attempt(context, action).exceptionOrNull()
                val read = attempt(context) {
                    val household = households.mine().firstOrNull()
                    Sharing(household, households.sent(), households.invited())
                }
                failed to read
            }
            result.getOrNull()?.let {
                sharing = it
                app.viewAs(user.uid, listOfNotNull(it.household?.id))
            }
            problem = (failed ?: result.exceptionOrNull())?.message
            busy = false
            SyncSchedule.now(context)
        }
    }
    LaunchedEffect(user.uid) { act {} }

    Text(stringResource(R.string.household), style = MaterialTheme.typography.titleMedium)
    val now = sharing
    when {
        now == null -> if (busy) Text(stringResource(R.string.household_loading))
        // An invite shows unless the user already shares with someone (a household they
        // started alone, say by inviting someone else first, doesn't count).
        now.invited != null &&
            now.household?.emails.orEmpty().keys.all {
                it == user.uid
            } -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.household_invited, now.invited.fromEmail))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(shape = MaterialTheme.shapes.small, onClick = {
                    act { households.join(now.invited) }
                }, enabled = !busy) {
                    Text(stringResource(R.string.household_join))
                }
                OutlinedButton(shape = MaterialTheme.shapes.small, onClick = {
                    act { households.drop(now.invited) }
                }, enabled = !busy) {
                    Text(stringResource(R.string.household_decline))
                }
            }
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val others = now.household?.emails?.filterKeys { it != user.uid }?.values.orEmpty()
            if (others.isNotEmpty()) {
                Text(stringResource(R.string.household_sharing_with, others.joinToString()))
                Text(stringResource(R.string.household_how_to_share), style = MaterialTheme.typography.bodySmall)
            }
            if (now.sent != null) {
                Text(stringResource(R.string.household_waiting, now.sent.email))
                OutlinedButton(shape = MaterialTheme.shapes.small, onClick = {
                    act { households.drop(now.sent) }
                }, enabled = !busy) {
                    Text(stringResource(R.string.household_cancel_invite))
                }
            } else if (others.isEmpty()) {
                var email by rememberSaveable { mutableStateOf("") }
                Text(stringResource(R.string.household_why))
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text(stringResource(R.string.household_email)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    shape = MaterialTheme.shapes.small,
                    onClick = {
                        // The address as typed now: the field is cleared before the invite
                        // goes out on another thread.
                        val to = email
                        act { households.invite(to) }
                        email = ""
                    },
                    enabled = !busy && email.contains('@') && !email.trim().equals(user.email, ignoreCase = true)
                ) { Text(stringResource(R.string.household_invite)) }
            }
            now.household?.takeIf { others.isNotEmpty() }?.let { household ->
                Text(stringResource(R.string.household_leave_why), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(shape = MaterialTheme.shapes.small, onClick = {
                    act { leaveHousehold(app, user, households, household) }
                }, enabled = !busy) {
                    Text(stringResource(R.string.household_leave))
                }
            }
        }
    }
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

/** A failure talking to the cloud about sharing, with what to tell the user as its message. */
private class SharingProblem(message: String, cause: Throwable) : Exception(message, cause)

/**
 * Runs [block], turning what can go wrong talking to the cloud into a [SharingProblem] that
 * says what happened: no connection, refused, or something else. Logged for diagnosis.
 */
private fun <T> attempt(context: Context, block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: ExecutionException) {
    Result.failure(problem(context, e.cause ?: e))
} catch (e: TimeoutException) {
    Result.failure(problem(context, e))
} catch (e: DingException) {
    Result.failure(SharingProblem(e.userMessage, e))
}

private fun problem(context: Context, e: Throwable): SharingProblem {
    Log.w("Ding", "Sharing failed", e)
    val words = when ((e as? FirebaseFirestoreException)?.code) {
        FirebaseFirestoreException.Code.UNAVAILABLE,
        FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> R.string.household_offline
        FirebaseFirestoreException.Code.PERMISSION_DENIED,
        FirebaseFirestoreException.Code.UNAUTHENTICATED -> R.string.household_refused
        null -> if (e is TimeoutException) R.string.household_offline else R.string.household_failed
        else -> R.string.household_failed
    }
    return SharingProblem(context.getString(words), e)
}
