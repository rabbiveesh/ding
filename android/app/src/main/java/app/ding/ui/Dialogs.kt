package app.ding.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * Ding's dialog: an AlertDialog that keeps clear of the keyboard and the system bars, so neither
 * its fields nor its buttons end up hidden behind them, and whose content scrolls, faded at an
 * edge with more beyond it.
 */
@Composable
fun DingDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val scroll = rememberScrollState()
    val background = AlertDialogDefaults.containerColor
    AlertDialog(
        onDismissRequest = onDismissRequest,
        // The dialog's window is told about the keyboard only when it doesn't fit it by itself;
        // the padding then shrinks the dialog to the space above the keyboard.
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        title = { Text(title) },
        text = {
            Column(
                Modifier.fadedEdges(scroll, background).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) { content() }
        },
        confirmButton = confirmButton,
        dismissButton = dismissButton
    )
}

/** How far the fade reaches in from an edge that has more beyond it. */
private val FADE = 28.dp

/**
 * Fades the top or bottom edge of a scrolling column into [background] when there is more to
 * scroll to that way, so a row cut by the edge reads as "more this way", not as clipped. Goes
 * before the column's verticalScroll, so it draws over the visible part.
 */
fun Modifier.fadedEdges(scroll: ScrollState, background: Color): Modifier = drawWithContent {
    drawContent()
    val fade = FADE.toPx()
    if (scroll.canScrollBackward) {
        drawRect(Brush.verticalGradient(listOf(background, Color.Transparent), endY = fade))
    }
    if (scroll.canScrollForward) {
        drawRect(
            Brush.verticalGradient(listOf(Color.Transparent, background), startY = size.height - fade),
            topLeft = Offset(0f, size.height - fade)
        )
    }
}
