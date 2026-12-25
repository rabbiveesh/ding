package app.ding.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ding.R
import app.ding.sync.Partings

/**
 * Tells the person who stays that the other one stopped sharing, and whether sync went off
 * with them, until they dismiss it. Shows nothing otherwise.
 */
@Composable
fun PartingNotice(onOpenSync: () -> Unit) {
    val context = LocalContext.current
    val partings by remember { Partings.updates(context) }.collectAsStateWithLifecycle()
    val now = partings.orEmpty().takeIf { it.isNotEmpty() } ?: return
    val lostSync = now.any { it.lostSync }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.parting_left, now.joinToString { it.email }),
                style = MaterialTheme.typography.titleMedium
            )
            Text(stringResource(R.string.parting_what_changes))
            if (lostSync) Text(stringResource(R.string.parting_lost_sync))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (lostSync) {
                    TextButton(onClick = {
                        Partings.dismiss(context)
                        onOpenSync()
                    }) { Text(stringResource(R.string.parting_open_sync)) }
                }
                TextButton(onClick = { Partings.dismiss(context) }) { Text(stringResource(R.string.parting_ok)) }
            }
        }
    }
}
