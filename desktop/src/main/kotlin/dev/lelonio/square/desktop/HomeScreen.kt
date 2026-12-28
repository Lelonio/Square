package dev.lelonio.square.desktop

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lelonio.square.data.CatalogPlaylist
import dev.lelonio.square.ui.glass.pressable
import dev.lelonio.square.ui.theme.InkDim
import dev.lelonio.square.ui.theme.softShadow
import kotlinx.coroutines.launch
import java.time.LocalTime

// The layout, headings and tiles of the phone app's ui/home/HomeScreen.kt.

private fun greeting(): String = when (LocalTime.now().hour) {
    in 5..12 -> "Good morning"
    in 13..17 -> "Good afternoon"
    else -> "Good evening"
}

@Composable
fun HomeScreen(state: AppState, onOpen: (Playlist) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 200.dp)) {
        item {
            Text(
                greeting(),
                Modifier.padding(start = 24.dp, top = 20.dp),
                style = MaterialTheme.typography.displaySmall,
            )
        }
        if (state.playlists.isNotEmpty()) {
            item {
                val tiles = state.playlists.map { CatalogPlaylist(it.uri, it.name, it.artworkUrl) }
                Shelf("Your playlists", tiles, onOpen)
            }
        }
        items(state.shelves) { shelf -> Shelf(shelf.title, shelf.items, onOpen) }
    }
}

/** A heading and its row. A mouse cannot swipe a row, so arrows page through it. */
@Composable
private fun Shelf(title: String, entries: List<CatalogPlaylist>, onOpen: (Playlist) -> Unit) {
    val row = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val page = with(LocalDensity.current) { 492.dp.toPx() }
    Column {
        Row(Modifier.padding(start = 24.dp, end = 16.dp, top = 30.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
            IconButton({ scope.launch { row.animateScrollBy(-page) } }, enabled = row.canScrollBackward) {
                Icon(Icons.Default.ChevronLeft, "Scroll back")
            }
            IconButton({ scope.launch { row.animateScrollBy(page) } }, enabled = row.canScrollForward) {
                Icon(Icons.Default.ChevronRight, "Scroll on")
            }
        }
        LazyRow(
            state = row,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(top = 14.dp),
        ) {
            // Spotify can send the same playlist twice in a shelf, and a lazy row throws on a repeated key.
            items(entries.distinctBy { it.uri }, key = { it.uri }) { Tile(it, onOpen) }
        }
    }
}

@Composable
private fun Tile(item: CatalogPlaylist, onOpen: (Playlist) -> Unit) {
    val shape = RoundedCornerShape(if (item.uri.startsWith("spotify:artist:")) 76.dp else 20.dp)
    Column(Modifier.width(152.dp).pressable({ onOpen(Playlist(item.uri, item.name, item.artworkUrl)) })) {
        Cover(item.artworkUrl, Modifier.size(152.dp).softShadow(shape, elevation = 18.dp).clip(shape))
        Text(
            item.name,
            Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        item.subtitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = InkDim, maxLines = 1)
        }
    }
}
