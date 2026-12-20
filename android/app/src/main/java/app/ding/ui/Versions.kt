package app.ding.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.ding.R

/*
 * Two versions of one thing, made on two phones that hadn't seen each other's change. The
 * newest shows; a small marker offers the choice. The same for timers, sets and alarms.
 */

/** The "two versions" marker; tap it to choose. */
@Composable
fun VersionsMarker(onClick: () -> Unit) {
    AssistChip(onClick = onClick, label = { Text(stringResource(R.string.two_versions)) })
}

/**
 * Lets the user pick one of [versions], newest first, each shown by [describe] (none:
 * the version where it was deleted).
 */
@Composable
fun <V, T> VersionsDialog(
    versions: List<V>,
    record: (V) -> T?,
    describe: @Composable (T) -> String,
    onPick: (V) -> Unit,
    onDismiss: () -> Unit
) {
    DingDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.pick_a_version),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.pick_a_version_why))
                versions.forEachIndexed { n, version ->
                    val label = record(version)?.let { describe(it) } ?: stringResource(R.string.version_deleted)
                    OutlinedButton(shape = MaterialTheme.shapes.small, onClick = {
                        onPick(version)
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (n == 0) stringResource(R.string.version_showing, label) else label)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/** Something deleted on one phone while it was being changed on another: keep it deleted, or bring it back? */
@Composable
fun DeletedWhileEdited(name: String, onKeepDeleted: () -> Unit, onRestore: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.deleted_while_edited, name))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(shape = MaterialTheme.shapes.small, onClick = onKeepDeleted) {
                    Text(stringResource(R.string.keep_deleted))
                }
                Button(shape = MaterialTheme.shapes.small, onClick = onRestore) {
                    Text(stringResource(R.string.bring_back))
                }
            }
        }
    }
}

/** Marks something the other person added or changed since the user last looked. */
@Composable
fun NewMark() {
    Text(
        stringResource(R.string.new_mark),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary
    )
}

/** A button's [label], with a dot when there is something new from the other person behind it. */
@Composable
fun withNewMark(label: String, new: Boolean): String = if (new) stringResource(R.string.with_new_mark, label) else label
