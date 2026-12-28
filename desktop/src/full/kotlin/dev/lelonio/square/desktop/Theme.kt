package dev.lelonio.square.desktop

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

/**
 * Compose's own question goes to Windows. The app's theme setting is written
 * into the configuration, as it is on the phone, so that is what is read.
 */
@Composable
fun isAppInDarkTheme(): Boolean =
    LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
