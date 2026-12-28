package androidx.compose.foundation

import androidx.compose.ui.Modifier

/** Keeps a row clear of Android's edge gesture, which a PC does not have. */
fun Modifier.systemGestureExclusion(): Modifier = this
