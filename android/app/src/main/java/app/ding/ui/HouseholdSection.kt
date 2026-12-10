package app.ding.ui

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
    var problem by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }

    // Does [action] off the main thread, then reads where things stand again.
    fun act(action: () -> Unit) {
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                try {
                    action()
                    val household = households.mine().firstOrNull()
                    Sharing(household, households.sent(), households.invited())
                } catch (_: ExecutionException) {
                    null
                } catch (_: TimeoutException) {
                    null
                } catch (_: DingException) {
                    null
                }
            }
            if (result != null) {
                sharing = result
                app.viewAs(user.uid, listOfNotNull(result.household?.id))
            }
            problem = if (result == null) R.string.household_failed else null
            busy = false
            SyncSchedule.now(context)
        }
    }
    LaunchedEffect(user.uid) { act {} }

    Text(stringResource(R.string.household), style = MaterialTheme.typography.titleMedium)
    val now = sharing
    when {
        now == null -> Text(stringResource(if (busy) R.string.household_loading else R.string.household_failed))
        now.invited != null && now.household == null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.household_invited, now.invited.fromEmail))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { act { households.join(now.invited) } }, enabled = !busy) {
                    Text(stringResource(R.string.household_join))
                }
                OutlinedButton(onClick = { act { households.drop(now.invited) } }, enabled = !busy) {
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
                OutlinedButton(onClick = { act { households.drop(now.sent) } }, enabled = !busy) {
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
                    onClick = {
                        act { households.invite(email) }
                        email = ""
                    },
                    enabled = !busy && email.contains('@')
                ) { Text(stringResource(R.string.household_invite)) }
            }
            now.household?.takeIf { others.isNotEmpty() }?.let { household ->
                Text(stringResource(R.string.household_leave_why), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    act { leaveHousehold(app, user, households, household) }
                }, enabled = !busy) {
                    Text(stringResource(R.string.household_leave))
                }
            }
        }
    }
    problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
}
