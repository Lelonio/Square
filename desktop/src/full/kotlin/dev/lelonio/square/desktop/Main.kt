package dev.lelonio.square.desktop

import androidx.activity.compose.Back
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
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
import androidx.compose.ui.window.WindowPosition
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

/** Android's short messages, drawn over the app. */
@Composable
private fun Toasts(modifier: Modifier) {
    val message by android.widget.Toast.shown.collectAsState()
    var visible by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(message) {
        visible = message?.text
        kotlinx.coroutines.delay(3000)
        visible = null
    }
    visible?.let {
        Text(
            it,
            color = Color.White,
            modifier = modifier.padding(start = 24.dp, end = 24.dp, bottom = 140.dp)
                .background(Color(0xE6202124), RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 12.dp),
        )
    }
}

/** The counterpart of the phone's Application and MainActivity: the same screens, in a window. */
fun main() {
    // The mouse's side button goes back, as it does in a browser.
    java.awt.Toolkit.getDefaultToolkit().addAWTEventListener({ event ->
        if (event is java.awt.event.MouseEvent && event.id == java.awt.event.MouseEvent.MOUSE_RELEASED && event.button == 4) {
            Back.press()
        }
    }, java.awt.AWTEvent.MOUSE_EVENT_MASK)
    // What Android does before any screen is shown.
    val app = SquareApplication()
    app.onCreate()
    val factory = viewModelFactory { initializer { MainViewModel(app) } }
    val owner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    // As tall as a phone, but never taller than the screen: the tabs are at the bottom.
    val height = minOf(920, java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds.height)
    application {
        Window(
            onCloseRequest = {
                PlaybackService.save()
                // Told to Spotify, so the account stops listing this computer.
                runBlocking(Dispatchers.IO) { runCatching { NativeBridge.shutdown() } }
                exitApplication()
            },
            title = "Square",
            // After what has the keyboard, so that a field can take Escape first.
            onKeyEvent = { it.type == KeyEventType.KeyUp && it.key == Key.Escape && Back.press() },
            // The phone's shape, which is what these screens are laid out for.
            state = rememberWindowState(size = DpSize(440.dp, height.dp), position = WindowPosition(Alignment.Center)),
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
                    val language by app.language.tag.collectAsState()
                    androidx.compose.runtime.key(language) {
                    ChosenTheme {
                        Box(Modifier.fillMaxSize()) {
                        SquareApp(
                            player = player,
                            onPlay = actions::play,
                            onEnqueue = actions::enqueue,
                            onEnqueueAll = actions::enqueueAll,
                            viewModel = model,
                        )
                        Toasts(Modifier.align(Alignment.BottomCenter))
                        }
                    }
                    }
                }
            }
        }
    }
}
