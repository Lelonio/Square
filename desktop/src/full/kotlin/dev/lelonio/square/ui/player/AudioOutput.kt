package dev.lelonio.square.ui.player

import androidx.compose.runtime.Composable

data class AudioOutput(val key: String, val name: String?)

/** Windows chooses the output itself. */
@Composable
fun rememberAudioOutput(): AudioOutput = AudioOutput("phone", null)
