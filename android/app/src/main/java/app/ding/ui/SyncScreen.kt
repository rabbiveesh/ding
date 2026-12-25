package app.ding.ui

import android.text.format.DateUtils
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ding.R
import app.ding.sync.Account
import app.ding.sync.SyncSchedule
import app.ding.sync.SyncStatus
import kotlinx.coroutines.launch

/** Signing in to sync with a Google account, and how syncing is going. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val user by remember { Account.changes(context) }.collectAsStateWithLifecycle(Account.current(context))
    val status by SyncStatus.updates.collectAsStateWithLifecycle()
    var signInProblem by remember { mutableStateOf<Int?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sync)) },
                navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.back)) } }
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val signedIn = user
            if (signedIn == null) {
                Text(stringResource(R.string.sync_why), style = MaterialTheme.typography.bodyLarge)
                Button(
                    shape = MaterialTheme.shapes.small,
                    onClick = {
                        signInProblem = null
                        activity?.let {
                            scope.launch {
                                val result = Account.signIn(it)
                                if (result is Account.SignIn.Failed) signInProblem = result.message
                            }
                        }
                    }
                ) { Text(stringResource(R.string.sign_in_with_google)) }
                signInProblem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            } else {
                Text(
                    stringResource(R.string.signed_in_as, signedIn.email ?: signedIn.uid),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(statusText(status))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(shape = MaterialTheme.shapes.small, onClick = {
                        SyncSchedule.now(context)
                    }) { Text(stringResource(R.string.sync_now)) }
                    OutlinedButton(shape = MaterialTheme.shapes.small, onClick = {
                        Account.signOut(context)
                    }) { Text(stringResource(R.string.sign_out)) }
                }
                Text(stringResource(R.string.sign_out_keeps_data), style = MaterialTheme.typography.bodySmall)
                UnlockSection(signedIn)
                HouseholdSection(signedIn)
            }
        }
    }
}

@Composable
private fun statusText(status: SyncStatus): String = when (status) {
    SyncStatus.NotYet -> stringResource(R.string.sync_not_yet)
    SyncStatus.Syncing -> stringResource(R.string.syncing)
    is SyncStatus.Synced -> stringResource(
        if (status.needsUpdate) R.string.synced_at_needs_update else R.string.synced_at,
        DateUtils.formatDateTime(LocalContext.current, status.atMs, DateUtils.FORMAT_SHOW_TIME)
    )
    SyncStatus.Locked -> stringResource(R.string.sync_locked)
    is SyncStatus.Failed -> status.message
}
