package app.ding.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.ding.R

/**
 * Asks for what a timer needs to ring where the user will notice: notifications, and
 * full-screen alerts over the lock screen. Shown only while one is missing.
 */
@Composable
fun AlertPermissions() {
    val context = LocalContext.current
    var checks by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        checks++
        onPauseOrDispose { }
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { checks++ }
    // Read again on every resume, since the user may have just changed them in settings.
    val notificationsAllowed = remember(checks) { notificationsAllowed(context) }
    val fullScreenAllowed = remember(checks) { fullScreenAllowed(context) }
    when {
        !notificationsAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            Ask(R.string.allow_notifications_why) { askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
        !fullScreenAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
            Ask(R.string.allow_full_screen_why) {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, "package:${context.packageName}".toUri())
                )
            }
    }
}

@Composable
private fun Ask(why: Int, onAllow: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        ChoiceRow(
            headline = stringResource(why),
            onClick = null,
            trailing = { TextButton(onClick = onAllow) { Text(stringResource(R.string.allow)) } },
            modifier = Modifier.padding(start = 16.dp, end = 8.dp)
        )
    }
}

private fun notificationsAllowed(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
    PackageManager.PERMISSION_GRANTED

private fun fullScreenAllowed(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
    context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
