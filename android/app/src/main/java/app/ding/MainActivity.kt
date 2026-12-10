package app.ding

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import app.ding.ui.CantOpenScreen
import app.ding.ui.DingTheme
import app.ding.ui.TimersScreen
import app.ding.ui.TimersViewModel
import app.ding.ui.userMessage

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val books = (application as DingApp).books
        // Heals what the phone may have forgotten (alarms cleared by a force stop, say).
        if (books is OpenedBooks.Ready) books.running.refresh()
        setContent {
            DingTheme {
                when (books) {
                    is OpenedBooks.Ready -> TimersScreen(
                        viewModel {
                            TimersViewModel(books.timers, books.running, books.recents)
                        }
                    )
                    is OpenedBooks.Failed -> CantOpenScreen(books.error.userMessage)
                }
            }
        }
    }
}
