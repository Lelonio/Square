package dev.lelonio.square.desktop

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.lelonio.square.SquareApplication
import dev.lelonio.square.nativecore.NativeBridge
import dev.lelonio.square.playback.PlaybackService
import dev.lelonio.square.ui.MainViewModel
import dev.lelonio.square.ui.SquareApp
import dev.lelonio.square.ui.theme.ChosenTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** The counterpart of the phone's Application and MainActivity: the same screens, in a window. */
fun main() {
    // What Android does before any screen is shown.
    val app = SquareApplication()
    app.onCreate()
    val factory = viewModelFactory { initializer { MainViewModel(app) } }
    val owner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    application {
        Window(
            onCloseRequest = {
                // Told to Spotify, so the account stops listing this computer.
                runBlocking(Dispatchers.IO) { runCatching { NativeBridge.shutdown() } }
                exitApplication()
            },
            title = "Square",
            // The phone's shape, which is what these screens are laid out for.
            state = rememberWindowState(size = DpSize(440.dp, 920.dp)),
        ) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val configuration = android.content.res.Configuration().apply {
                    screenWidthDp = maxWidth.value.toInt()
                    screenHeightDp = maxHeight.value.toInt()
                    orientation = if (maxWidth > maxHeight) {
                        android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    } else {
                        android.content.res.Configuration.ORIENTATION_PORTRAIT
                    }
                }
                CompositionLocalProvider(
                    LocalContext provides app,
                    LocalView provides remember { android.view.View(android.app.Activity(app)) },
                    LocalConfiguration provides configuration,
                    LocalViewModelStoreOwner provides owner,
                ) {
                    val model: MainViewModel = viewModel(factory = factory)
                    val player = remember { PlaybackService.player(app) }
                    val actions = remember { PlayActions(app, player) }
                    ChosenTheme {
                        SquareApp(
                            player = player,
                            onPlay = actions::play,
                            onEnqueue = actions::enqueue,
                            onEnqueueAll = actions::enqueueAll,
                            viewModel = model,
                        )
                    }
                }
            }
        }
    }
}
