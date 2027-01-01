package app.ding

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.ding.sync.SentTimers
import app.ding.sync.SyncSchedule
import app.ding.ui.AlarmsViewModel
import app.ding.ui.CantOpenScreen
import app.ding.ui.DingTheme
import app.ding.ui.NowScreen
import app.ding.ui.PadAsk
import app.ding.ui.SayItScreen
import app.ding.ui.SetsScreen
import app.ding.ui.SetsViewModel
import app.ding.ui.SyncScreen
import app.ding.ui.Tab
import app.ding.ui.Tabs
import app.ding.ui.TimersViewModel
import app.ding.ui.userMessage

class MainActivity : ComponentActivity() {
    /** The last time the app was opened to make a new timer or alarm (a widget's "+"), if it was. */
    private var padAsked by mutableStateOf<PadAsk?>(null)

    private fun askForPad(intent: Intent?) {
        val alarm = when (intent?.action) {
            NEW_ALARM -> true
            NEW_TIMER -> false
            else -> return
        }
        padAsked = PadAsk(alarm, (padAsked?.times ?: 0) + 1)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) askForPad(intent)
        // Ding's look is dark by design, so the system bars' icons are always light.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        val books = (application as DingApp).books
        // Heals what the phone may have forgotten (alarms cleared by a force stop, say).
        if (books is OpenedBooks.Ready) books.rings.refresh()
        setContent {
            DingTheme {
                when (books) {
                    is OpenedBooks.Ready -> {
                        // Shared by both tabs, for as long as the app is open.
                        val timers = viewModel {
                            TimersViewModel(
                                books.timers,
                                books.sets,
                                books.running,
                                books.rings,
                                books.recents,
                                books.sharing,
                                tookInUpdates(),
                                TimersViewModel.Household(
                                    canSend = { SentTimers.canSend(applicationContext) },
                                    send = { SentTimers.send(applicationContext, it) }
                                )
                            )
                        }
                        val sets = viewModel { SetsViewModel(books.sets, books.sharing, tookInUpdates()) }
                        val alarms = viewModel {
                            AlarmsViewModel(books.alarms, books.sets, books.sharing, tookInUpdates())
                        }
                        val nav = rememberNavController()
                        val current by nav.currentBackStackEntryAsState()
                        val setsHaveNews by timers.setsHaveNews.collectAsStateWithLifecycle()
                        val tab = Tab.entries.firstOrNull { it.route == current?.destination?.route }
                        val goTo = { picked: Tab ->
                            nav.navigate(picked.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                        // A widget's "+": to Now, where the pad opens in that mode.
                        LaunchedEffect(padAsked) { if (padAsked != null) goTo(Tab.NOW) }
                        // Each tab keeps clear of the status bar itself; the tab bar, of the navigation bar.
                        Scaffold(
                            contentWindowInsets = WindowInsets(0),
                            bottomBar = {
                                if (tab != null) {
                                    Tabs(tab, setsHaveNews, onPick = goTo)
                                }
                            }
                        ) { padding ->
                            // Tabs swap at once, with the tab bar: Navigation's default slow crossfade
                            // made the content lag behind the tab that had already lit up.
                            NavHost(
                                nav,
                                startDestination = Tab.NOW.route,
                                modifier = Modifier.padding(padding),
                                enterTransition = { EnterTransition.None },
                                exitTransition = { ExitTransition.None }
                            ) {
                                composable(Tab.NOW.route) {
                                    NowScreen(
                                        timers,
                                        alarms,
                                        onOpenSync = { nav.navigate(SYNC) },
                                        onSayIt = { nav.navigate(SAY_IT) },
                                        padAsked = padAsked
                                    )
                                }
                                composable(Tab.SETS.route) {
                                    SetsScreen(sets, timers, alarms, onShowNow = { goTo(Tab.NOW) })
                                }
                                composable(SYNC) { SyncScreen(onBack = { nav.popBackStack() }) }
                                composable(SAY_IT) { SayItScreen(timers, alarms, onDone = { nav.popBackStack() }) }
                            }
                        }
                    }

                    is OpenedBooks.Failed -> CantOpenScreen(books.error.userMessage)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        askForPad(intent)
    }

    // Pull what the other devices did when the app comes back; push what was done here when it goes.
    override fun onStart() {
        super.onStart()
        SyncSchedule.now(this)
    }

    override fun onStop() {
        super.onStop()
        SyncSchedule.now(this)
    }

    companion object {
        private const val SYNC = "sync"
        private const val SAY_IT = "say-it"

        /** Opens the app to make a new alarm. */
        const val NEW_ALARM = "app.ding.action.NEW_ALARM"

        /** Opens the app to make a new timer: the pad, open, in Timer mode. */
        const val NEW_TIMER = "app.ding.action.NEW_TIMER"
    }
}
