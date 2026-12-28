package dev.lelonio.square.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Fill
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.fill.Pause
import com.adamglin.phosphoricons.fill.Play
import com.adamglin.phosphoricons.fill.SkipBack
import com.adamglin.phosphoricons.fill.SkipForward
import com.adamglin.phosphoricons.regular.Repeat
import com.adamglin.phosphoricons.regular.RepeatOnce
import com.adamglin.phosphoricons.regular.Shuffle
import dev.lelonio.square.ui.glass.LiquidButton
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.ui.glass.backdrop.backdrops.layerBackdrop
import dev.lelonio.square.ui.glass.backdrop.backdrops.rememberLayerBackdrop
import dev.lelonio.square.ui.theme.InkDim
import dev.lelonio.square.ui.theme.softShadow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The full-screen player, laid out after the phone app's ui/player/PlayerScreen.kt:
// the cover, the names, the bar, and a row of glass discs. A wide window puts the
// lyrics beside them.

@Composable
fun PlayerScreen(state: AppState, onClose: () -> Unit) {
    val track = state.current ?: return
    val backdrop = rememberLayerBackdrop()
    var lyrics by remember(track.uri) { mutableStateOf<List<LyricLine>?>(null) }
    LaunchedEffect(track.uri) {
        lyrics = withContext(Dispatchers.IO) { runCatching { Spotify.lyrics(track.uri) }.getOrDefault(emptyList()) }
    }
    // Takes every click, so none reaches the page underneath.
    Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null) {}) {
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(Color(0xFF0D0E11))) {
            Cover(track.artworkUrl, Modifier.fillMaxSize().blur(70.dp).alpha(0.6f))
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(24.dp)) {
            val wide = maxWidth >= 760.dp
            val art = minOf(maxHeight - 300.dp, 440.dp).coerceAtLeast(160.dp)
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally)) {
                Column(
                    Modifier.fillMaxHeight().width(440.dp),
                    Arrangement.Center,
                    Alignment.CenterHorizontally,
                ) {
                    val shape = RoundedCornerShape(24.dp)
                    Cover(track.artworkUrl, Modifier.size(art).softShadow(shape, 30.dp).clip(shape))
                    Column(Modifier.fillMaxWidth().padding(top = 22.dp)) {
                        Text(track.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(track.artist, color = InkDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Progress(state, track)
                    Controls(state, backdrop)
                }
                if (wide) Lyrics(state, lyrics, Modifier.weight(1f, fill = false).widthIn(max = 560.dp).fillMaxSize())
            }
        }
        IconButton(onClose, Modifier.align(Alignment.TopStart).padding(12.dp)) {
            Icon(Icons.Default.KeyboardArrowDown, "Close the player")
        }
    }
}

@Composable
private fun Progress(state: AppState, track: Track) {
    var dragged by remember { mutableStateOf<Float?>(null) }
    val length = track.durationMs.coerceAtLeast(1)
    val at = dragged?.toLong() ?: state.positionMs.coerceAtMost(length)
    Slider(
        value = at.toFloat(),
        onValueChange = { dragged = it },
        onValueChangeFinished = {
            dragged?.let { state.seek(it.toLong()) }
            dragged = null
        },
        valueRange = 0f..length.toFloat(),
        modifier = Modifier.padding(top = 8.dp),
    )
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(time(at), style = MaterialTheme.typography.bodySmall, color = InkDim)
        Text(time(length), style = MaterialTheme.typography.bodySmall, color = InkDim)
    }
}

@Composable
private fun Controls(state: AppState, backdrop: Backdrop) {
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp),
        Arrangement.SpaceEvenly,
        Alignment.CenterVertically,
    ) {
        Toggle(PhosphorIcons.Regular.Shuffle, "Shuffle", state.shuffle, state::toggleShuffle)
        Disc(PhosphorIcons.Fill.SkipBack, "Previous", 62.dp, 30.dp, backdrop, state::previous)
        Disc(
            if (state.playing) PhosphorIcons.Fill.Pause else PhosphorIcons.Fill.Play,
            "Play or pause", 76.dp, 34.dp, backdrop, state::toggle,
        )
        Disc(PhosphorIcons.Fill.SkipForward, "Next", 62.dp, 30.dp, backdrop, state::next)
        Toggle(
            if (state.repeat == Repeat.ONE) PhosphorIcons.Regular.RepeatOnce else PhosphorIcons.Regular.Repeat,
            "Repeat", state.repeat != Repeat.OFF, state::cycleRepeat,
        )
    }
}

@Composable
private fun Disc(icon: ImageVector, label: String, size: Dp, mark: Dp, backdrop: Backdrop, onClick: () -> Unit) {
    LiquidButton(onClick, backdrop, Modifier.size(size)) {
        Icon(icon, label, Modifier.size(mark), tint = Color.White)
    }
}

@Composable
private fun Toggle(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    IconButton(onClick) {
        Icon(icon, label, tint = if (active) MaterialTheme.colorScheme.primary else InkDim)
    }
}

/** The line being sung is lit and kept in view; a click on a line goes to it. */
@Composable
private fun Lyrics(state: AppState, lines: List<LyricLine>?, modifier: Modifier) {
    if (lines.isNullOrEmpty()) {
        Box(modifier, Alignment.Center) {
            Text(if (lines == null) "Looking for lyrics…" else "No lyrics for this song", color = InkDim)
        }
        return
    }
    val timed = lines.any { it.startMs > 0 }
    val current = if (timed) lines.indexOfLast { it.startMs <= state.positionMs } else -1
    val list = rememberLazyListState()
    LaunchedEffect(lines, current) { if (current >= 0) list.animateScrollToItem((current - 2).coerceAtLeast(0)) }
    LazyColumn(modifier, list, PaddingValues(vertical = 40.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        itemsIndexed(lines) { index, line ->
            Text(
                line.words,
                Modifier.fillMaxWidth()
                    .clickable(enabled = timed) { state.seek(line.startMs) }
                    .alpha(if (!timed || index == current) 1f else 0.4f),
                style = MaterialTheme.typography.headlineMedium,
            )
        }
    }
}
