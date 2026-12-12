package app.ding.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.ding.R

/** The app's two tabs: what's happening now, and the sets. */
enum class Tab(val route: String, val label: Int) {
    NOW("now", R.string.now),
    SETS("sets", R.string.sets)
}

/** The tab bar: small capitals, the open tab in amber with a line above it, a dot on Sets for news. */
@Composable
fun Tabs(open: Tab, setsHaveNews: Boolean, onPick: (Tab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.background(colors.background).windowInsetsPadding(WindowInsets.navigationBars)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().height(60.dp).selectableGroup()) {
            Tab.entries.forEach { tab ->
                val selected = tab == open
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .selectable(selected = selected, role = Role.Tab, onClick = { onPick(tab) }),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(if (selected) colors.primary else Color.Transparent)
                    )
                    Text(
                        withNewMark(stringResource(tab.label).uppercase(), tab == Tab.SETS && setsHaveNews),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) colors.primary else colors.onSurfaceVariant
                    )
                }
            }
        }
    }
}
