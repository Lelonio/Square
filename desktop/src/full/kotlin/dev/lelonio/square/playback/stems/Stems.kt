package dev.lelonio.square.playback.stems

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The karaoke's vocal separation runs on Android's machine-learning library. */
object Stems {
    enum class Choice(val size: Long) { QUALITY(14_905_600L), LIGHT(39_339_964L) }
    enum class State { ABSENT, DOWNLOADING, LOADING, READY, FAILED }

    val state: StateFlow<State> = MutableStateFlow(State.ABSENT)
    val progress: StateFlow<Float> = MutableStateFlow(0f)
    val choice: StateFlow<Choice> = MutableStateFlow(Choice.QUALITY)

    fun init(context: android.content.Context) = Unit
    fun choose(choice: Choice) = Unit
    fun ready() = Unit
    fun want() = Unit
}
