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
        val book = (application as DingApp).timerBook
        setContent {
            DingTheme {
                when (book) {
                    is OpenedTimerBook.Ready -> TimersScreen(viewModel { TimersViewModel(book.book) })
                    is OpenedTimerBook.Failed -> CantOpenScreen(book.error.userMessage())
                }
            }
        }
    }
}
