package app.ding.ui

import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ding.R
import app.ding.core.SyncAccess
import app.ding.sync.Households
import app.ding.sync.SyncSchedule
import app.ding.unlock.SyncUnlock
import app.ding.unlock.TryOutUnlockStore
import app.ding.unlock.UnlockStore
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.firestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The household sync unlock, in a build where sync is a one-time purchase: whether sync is
 * unlocked, and if not, the button that buys it. Shows nothing in a build where sync is free.
 */
@Composable
fun UnlockSection(user: FirebaseUser) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val store = remember { UnlockStore.of(context) } ?: return
    val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf<SyncAccess?>(null) }
    var price by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }

    // Asks the store and the cloud where sync stands (recording a purchase the cloud is
    // still missing), then lets sync run if it may.
    suspend fun check() {
        access = withContext(Dispatchers.IO) {
            runCatching {
                val households = Households(Firebase.firestore, user.uid, user.email.orEmpty()).mine()
                SyncUnlock.access(context, user.uid, households)
            }.onFailure { Log.w("Ding", "Couldn't check the sync unlock", it) }.getOrNull()
        }
        if (access == null) message = R.string.sync_offline
        if (access != null && access != SyncAccess.Locked) SyncSchedule.now(context)
    }
    LaunchedEffect(user.uid) {
        price = store.price()
        check()
    }

    Text(stringResource(R.string.unlock_title), style = MaterialTheme.typography.titleMedium)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (val now = access) {
            null -> if (message == null) Text(stringResource(R.string.unlock_checking))
            SyncAccess.Free, SyncAccess.Unlocked -> Text(stringResource(R.string.unlock_done))
            is SyncAccess.UnlockedByHousehold -> Text(stringResource(R.string.unlock_by_household))
            SyncAccess.Locked -> {
                Text(stringResource(R.string.unlock_why))
                if (store is TryOutUnlockStore) {
                    Text(stringResource(R.string.unlock_try_out), style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    shape = MaterialTheme.shapes.small,
                    enabled = !busy && activity != null,
                    onClick = {
                        message = null
                        activity?.let {
                            scope.launch {
                                busy = true
                                when (val bought = store.buy(it)) {
                                    UnlockStore.Bought.Done -> check()
                                    UnlockStore.Bought.Cancelled -> Unit
                                    UnlockStore.Bought.Pending -> message = R.string.unlock_pending
                                    is UnlockStore.Bought.Failed -> message = bought.message
                                }
                                busy = false
                            }
                        }
                    }
                ) {
                    Text(
                        price?.let { stringResource(R.string.unlock_buy, it) }
                            ?: stringResource(R.string.unlock_buy_no_price)
                    )
                }
            }
        }
        message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    }
}
