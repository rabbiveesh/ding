package app.ding

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.ding.sync.SyncSchedule
import app.ding.ui.AlarmsScreen
import app.ding.ui.AlarmsViewModel
import app.ding.ui.CantOpenScreen
import app.ding.ui.DingTheme
import app.ding.ui.SetsScreen
import app.ding.ui.SetsViewModel
import app.ding.ui.SyncScreen
import app.ding.ui.TimersScreen
import app.ding.ui.TimersViewModel
import app.ding.ui.userMessage

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val books = (application as DingApp).books
        // Heals what the phone may have forgotten (alarms cleared by a force stop, say).
        if (books is OpenedBooks.Ready) books.rings.refresh()
        setContent {
            DingTheme {
                when (books) {
                    is OpenedBooks.Ready -> {
                        val nav = rememberNavController()
                        NavHost(nav, startDestination = TIMERS) {
                            composable(TIMERS) {
                                TimersScreen(
                                    viewModel {
                                        TimersViewModel(
                                            books.timers,
                                            books.sets,
                                            books.running,
                                            books.rings,
                                            books.recents,
                                            books.sharing,
                                            tookInUpdates()
                                        )
                                    },
                                    onOpenSets = { nav.navigate(SETS) },
                                    onOpenAlarms = { nav.navigate(ALARMS) },
                                    onOpenSync = { nav.navigate(SYNC) }
                                )
                            }
                            composable(ALARMS) {
                                AlarmsScreen(
                                    viewModel {
                                        AlarmsViewModel(books.alarms, books.sets, books.sharing, tookInUpdates())
                                    },
                                    onBack = { nav.popBackStack() }
                                )
                            }
                            composable(SETS) {
                                SetsScreen(
                                    viewModel { SetsViewModel(books.sets, books.sharing, tookInUpdates()) },
                                    onBack = { nav.popBackStack() }
                                )
                            }
                            composable(SYNC) {
                                SyncScreen(onBack = { nav.popBackStack() })
                            }
                        }
                    }
                    is OpenedBooks.Failed -> CantOpenScreen(books.error.userMessage)
                }
            }
        }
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

    private companion object {
        const val TIMERS = "timers"
        const val SETS = "sets"
        const val ALARMS = "alarms"
        const val SYNC = "sync"
    }
}
