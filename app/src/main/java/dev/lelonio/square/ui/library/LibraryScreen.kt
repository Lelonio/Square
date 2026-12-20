package dev.lelonio.square.ui.library

import dev.lelonio.square.ui.pageFade
import dev.lelonio.square.ui.components.glassMenuTrigger
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import dev.lelonio.square.ui.pageArea
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import dev.lelonio.square.ui.components.horizontalEdgeFade
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.R
import dev.lelonio.square.data.CatalogPlaylist
import dev.lelonio.square.data.sortedByRecentlyOpened
import dev.lelonio.square.data.withLocalFilesFirst
import dev.lelonio.square.data.withLikedSecond
import dev.lelonio.square.data.withPinnedFirst
import dev.lelonio.square.ui.MainViewModel
import dev.lelonio.square.ui.components.Artwork
import dev.lelonio.square.ui.glass.LiquidButton
import dev.lelonio.square.ui.glass.pressable
import dev.lelonio.square.ui.player.GlassFilm
import dev.lelonio.square.ui.theme.Ink
import dev.lelonio.square.ui.theme.InkDim
import dev.lelonio.square.ui.theme.softShadow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import dev.lelonio.square.ui.components.CHOICE_MENU_WIDTH
import dev.lelonio.square.ui.components.GlassChoiceMenu
import dev.lelonio.square.ui.glass.backdrop.backdrops.layerBackdrop
import dev.lelonio.square.ui.glass.backdrop.backdrops.rememberCombinedBackdrop
import dev.lelonio.square.ui.glass.backdrop.backdrops.rememberLayerBackdrop
import dev.lelonio.square.ui.glass.backdrop.backdrops.rememberBackdropFreeze
import com.adamglin.PhosphorIcons
import androidx.compose.foundation.background
import androidx.compose.ui.text.font.FontWeight
import com.adamglin.phosphoricons.Fill
import com.adamglin.phosphoricons.fill.PushPin
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.ArrowsDownUp
import com.adamglin.phosphoricons.regular.DotsSixVertical
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.adamglin.phosphoricons.regular.ListBullets
import com.adamglin.phosphoricons.regular.ChartBar
import com.adamglin.phosphoricons.regular.Plus
import com.adamglin.phosphoricons.regular.Rows
import com.adamglin.phosphoricons.regular.SquaresFour

/** How the playlists are arranged. */
private enum class Layout(val key: String) {
    GRID("grid"),
    WIDE("wide"),
    LIST("list");

    fun next(): Layout = when (this) {
        GRID -> WIDE
        WIDE -> LIST
        LIST -> GRID
    }
}

/** What the library is sorted by. */
private enum class Order(val key: String, @StringRes val label: Int) {
    RECENT("recent", R.string.recently_opened),
    NAME("name", R.string.name),
    ADDED("added", R.string.spotify_order),
}

/**
 * Which kind of thing the library is showing.
 *
 * The chips used to be the sort, which put the three least-used controls in the
 * most prominent place on the screen and left no way at all to say "only
 * albums". The sort is a menu now; the chips answer the question a library is
 * actually asked, which is what am I looking at.
 */
private enum class Filter(@StringRes val label: Int, @StringRes val count: Int) {
    ALL(R.string.library_all, R.string.item_count),
    PLAYLISTS(R.string.playlists, R.string.playlist_count),
    ARTISTS(R.string.artists, R.string.artist_count),
    ALBUMS(R.string.albums, R.string.album_count),
    PODCASTS(R.string.podcasts, R.string.podcast_count),
}

/**
 * Every playlist on the account.
 *
 * Rewritten alongside the home page and for the same reason: this was a plain
 * Material list with a divider between every row, which is the one thing on
 * screen that cannot be made of glass. It is now the same material as the rest —
 * and, being the screen you come to when you know what you are looking for, it
 * gets the controls the home page has no room for: a grid, and a sort.
 */
@Composable
fun LibraryScreen(
    state: MainViewModel.UiState,
    contentPadding: PaddingValues,
    onLogIn: () -> Unit,
    onRetry: () -> Unit,
    /** Off the network by choice, from the wait; see ConnectingState. */
    onGoOffline: () -> Unit = {},
    onLogOut: () -> Unit,
    onOpenPlaylist: (CatalogPlaylist) -> Unit,
    /** URIs most recently opened first; see PlaylistOrderStore. */
    playlistOrder: List<String>,
    /** URIs the listener pinned to the top; see PinnedPlaylistStore. */
    pinned: List<String> = emptyList(),
    /** Whether the pinned rows show handles, asked for from a pin's menu. */
    reorderingPinned: Boolean = false,
    /** The pinned rows shown, in the order they were dragged into. */
    onReorderPinned: (List<String>) -> Unit = {},
    onReorderPinnedDone: () -> Unit = {},
    /** False when the source cannot be written to; see MusicBackend. */
    canEdit: Boolean = false,
    onCreatePlaylist: () -> Unit = {},
    /**
     * Whether the plus opens Spotify's "Create" choices (a playlist, one to
     * make with others, a mixed one, a Blend, a Jam) rather than making a
     * playlist straight away.
     */
    createKinds: Boolean = false,
    onCreate: (CreateKind) -> Unit = {},
    /** Long press: rename and delete live in a sheet, like a track's actions. */
    onPlaylistMenu: (CatalogPlaylist) -> Unit = {},
    /** The artists the account follows; empty leaves the shelf out entirely. */
    artists: List<dev.lelonio.square.data.SearchItem> = emptyList(),
    onOpenArtist: (dev.lelonio.square.data.SearchItem) -> Unit = {},
    /** The albums the account has saved; see MainViewModel.savedAlbums. */
    albums: List<CatalogPlaylist> = emptyList(),
    /** The podcasts the account follows; none leaves their chip out. */
    podcasts: List<CatalogPlaylist> = emptyList(),
    /** Tries the servers again from the offline banner; null hides the button. */
    onRetryOnline: (suspend () -> Boolean)? = null,
    /**
     * Suggest signing in to the source's account: the library is the page an
     * account fills, so it is the first place its absence shows.
     */
    signInHint: Boolean = false,
    onSignIn: () -> Unit = {},
    /** Signed out of Spotify: the other source, and the settings; see SignedOutOptions. */
    onUseYouTube: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    listeningEvents: List<dev.lelonio.square.data.ListeningEvent>? = null,
    /** Whether those were played from Spotify, rather than YouTube Music. */
    listeningFromSpotify: Boolean = true,
    backdrop: Backdrop,
) {
    when (state) {
        // The same page the home tab shows signed out, mark and all: the two
        // are one state reached from two tabs, and a plain title here made
        // them read as two different apps.
        MainViewModel.UiState.LoggedOut -> Centered {
            dev.lelonio.square.ui.components.AppGlyph(64.dp)
            dev.lelonio.square.ui.components.SquareWordmark(height = 28.dp)
            Text(
                stringResource(R.string.unofficial_client),
                style = MaterialTheme.typography.bodyMedium,
                color = InkDim,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 40.dp),
            )
            GlassAction(stringResource(R.string.log_in_with_spotify), backdrop, onLogIn)
            dev.lelonio.square.ui.components.SignedOutOptions(onUseYouTube, onOpenSettings)
        }

        MainViewModel.UiState.Connecting,
        MainViewModel.UiState.Loading,
        -> dev.lelonio.square.ui.components.ConnectingState(backdrop, onGoOffline)

        is MainViewModel.UiState.Failed -> Centered {
            Text(
                state.message,
                style = MaterialTheme.typography.bodyMedium,
                color = InkDim,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 40.dp),
            )
            GlassAction(stringResource(R.string.retry), backdrop, onRetry)
            GlassAction(stringResource(R.string.log_out), backdrop, onLogOut)
        }

        is MainViewModel.UiState.Ready -> {
            // Both are the listener's own decision about their library rather
            // than a mode of this screen, so they are read from where they were
            // left and written as they change; see LibraryViewStore.
            val appContext = LocalContext.current.applicationContext
            val view = remember(appContext) {
                (appContext as dev.lelonio.square.SquareApplication).libraryView
            }
            var layout by remember {
                mutableStateOf(Layout.entries.firstOrNull { it.key == view.layout } ?: Layout.GRID)
            }
            var order by remember {
                mutableStateOf(Order.entries.firstOrNull { it.key == view.order } ?: Order.RECENT)
            }
            var filter by remember { mutableStateOf(Filter.ALL) }
            var sortOpen by remember { mutableStateOf(false) }
            var recapOpen by remember { mutableStateOf(false) }
            // Recorded so the menu has the tiles behind it to blur, rather than
            // the page colour: over a flat fill glass has nothing to bend and
            // comes out looking like a hole. Safe to record — the menu is drawn
            // outside the grid, so nothing in this layer samples it.
            val listBackdrop = rememberLayerBackdrop()
            val listBackdropFreeze = rememberBackdropFreeze()
            val gridState = rememberLazyGridState()
            val wideState = rememberLazyListState()
            val listState = rememberLazyListState()
            var descending by remember { mutableStateOf(view.descending) }
            val onOrderChosen: (Order) -> Unit = {
                order = it
                view.order = it.key
            }
            // Made again as a page shrinks away over it, the library fills in a
            // few entries to a frame: all of them at once was one long frame
            // just as the page set off back. The one it is shrinking into is
            // there from the first. A mid-range phone makes it in one go.
            val stagger = remember {
                androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
                    Stagger(
                        staged = !dev.lelonio.square.ui.perf.DeviceTier.midRange &&
                            dev.lelonio.square.ui.PageMorph.shrinking(),
                        first = dev.lelonio.square.ui.PageMorph.returningTo,
                    )
                }
            }
            androidx.compose.runtime.LaunchedEffect(stagger) { stagger.run() }
            var sortAnchor by remember { mutableStateOf(androidx.compose.ui.unit.IntRect.Zero) }
            val sortTrigger = dev.lelonio.square.ui.components.rememberGlassMenuTrigger()
            var createOpen by remember { mutableStateOf(false) }
            var createAnchor by remember { mutableStateOf(androidx.compose.ui.unit.IntRect.Zero) }
            val createTrigger = dev.lelonio.square.ui.components.rememberGlassMenuTrigger()

            val artistItems = remember(artists) {
                artists.map { artist ->
                    CatalogPlaylist(
                        uri = artist.uri,
                        name = artist.title,
                        artworkUrl = artist.artworkUrl,
                    )
                }
            }

            // What the chips are asking for, before any sorting.
            val shown = remember(state.playlists, albums, artistItems, podcasts, filter) {
                when (filter) {
                    Filter.ALL -> (state.playlists + albums + podcasts).distinctBy { it.uri }
                    Filter.PODCASTS -> podcasts.distinctBy { it.uri }
                    Filter.PLAYLISTS -> state.playlists.distinctBy { it.uri }
                    Filter.ALBUMS -> albums.distinctBy { it.uri }
                    Filter.ARTISTS -> artistItems.distinctBy { it.uri }
                }
            }

            // What the field at the top of the list is asking for, on top of the
            // chips: the same act as the field inside a record, narrowing what
            // is already here rather than fetching anything.
            var query by remember { mutableStateOf("") }
            val matching = remember(shown, query) {
                if (query.isBlank()) shown
                else shown.filter { it.name.contains(query.trim(), ignoreCase = true) }
            }

            val playlists = remember(matching, playlistOrder, pinned, order, descending) {
                when (order) {
                    Order.RECENT -> matching.sortedByRecentlyOpened(playlistOrder)
                    Order.NAME -> matching.sortedWith(
                        compareBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                    )
                    // The order the account added them, which is what the
                    // rootlist arrives in.
                    Order.ADDED -> matching
                }
                    // The direction belongs to the sort rather than beside it:
                    // reversing "recently opened" is "least recently", and a
                    // separate control for that would be a second sort.
                    .let { if (descending) it.reversed() else it }
                    // The phone's own music and what is kept on it outrank
                    // the sort: they are not playlists competing for a place
                    // but fixed shelves of the library, and one nobody has
                    // opened yet would otherwise sit sixtieth among lists.
                    .withLocalFilesFirst()
                    // And pinning outranks even those: it is the one
                    // instruction the listener gave about this list
                    // themselves, and a shelf they never asked for standing
                    // above the lists they chose to keep at the top is the app
                    // overruling them (#25).
                    .withPinnedFirst(pinned)
                    // Once more at the end, because every row below is keyed
                    // on its address and a list that holds one twice does not
                    // draw, it crashes. Spotify can hand the same playlist back
                    // twice, and a paged list can repeat an item across pages.
                    .distinctBy { it.uri }
            }

            // The pins as they stand during a drag; the rest below them.
            var pinnedRows by remember(playlists, pinned) {
                mutableStateOf(playlists.filter { it.uri in pinned })
            }
            val rows = if (reorderingPinned) pinnedRows + playlists.filterNot { it.uri in pinned } else playlists
            val movePin: (Any, Any) -> Unit = { from, to ->
                val a = pinnedRows.indexOfFirst { "pl_${it.uri}" == from }
                val b = pinnedRows.indexOfFirst { "pl_${it.uri}" == to }
                if (a >= 0 && b >= 0) pinnedRows = pinnedRows.toMutableList().apply { add(b, removeAt(a)) }
            }
            // Coming back from a page: to where its entry is now, out of sight
            // behind the page still covering the list; see PageMorph.
            val returning = dev.lelonio.square.ui.PageMorph.returningTo
            androidx.compose.runtime.LaunchedEffect(returning, rows) {
                val wanted = rows.firstOrNull { it.artworkUrl != null && it.artworkUrl == returning }
                    ?: return@LaunchedEffect
                val key = "pl_${wanted.uri}"
                if (state.playlists.isNotEmpty()) {
                    // Only the one on screen has anything laid out.
                    if (layout == Layout.GRID) gridState.bring(key) else listState.bring(key)
                }
                dev.lelonio.square.ui.PageMorph.returned()
            }
            androidx.activity.compose.BackHandler(enabled = reorderingPinned, onBack = onReorderPinnedDone)
            val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            val gridReorder = rememberReorderableLazyGridState(gridState) { from, to -> movePin(from.key, to.key) }
            val listReorder = rememberReorderableLazyListState(listState) { from, to -> movePin(from.key, to.key) }
            val pinDragStarted: () -> Unit = {
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            }
            val pinDragStopped: () -> Unit = { onReorderPinned(pinnedRows.map { it.uri }) }

            // The month in music takes the library's place while it is open,
            // and gives it back as it was: the scroll positions and choices
            // above are held outside this.
            AnimatedContent(
                targetState = recapOpen && listeningEvents != null,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                label = "libraryRecap",
            ) { showRecap ->
            if (showRecap) {
                MonthlyListeningPage(
                    events = listeningEvents.orEmpty(),
                    fromSpotify = listeningFromSpotify,
                    backdrop = backdrop,
                    contentPadding = contentPadding,
                    onBack = { recapOpen = false },
                )
            } else {
            Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                // On its side the screen is short, and the heading held still
                // over the list covered half of it: there it scrolls away with
                // the list instead, as the first thing in it.
                val sideways = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
                    android.content.res.Configuration.ORIENTATION_LANDSCAPE
                // The order, a disc at the end of the filter chips, the size of
                // the header's buttons: upstream's GlassPullDownButton, which
                // the sort menu grows out of. The order chosen is ticked in it.
                val sortButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                    dev.lelonio.square.ui.components.GlassPullDownButton(
                        icon = PhosphorIcons.Regular.ArrowsDownUp,
                        semanticLabel = stringResource(R.string.sort) + ": " + stringResource(order.label),
                        onOpen = { sortOpen = true },
                        onAnchor = { sortAnchor = it },
                        backdrop = backdrop,
                        trigger = sortTrigger,
                        ink = Ink,
                        buttonSize = 42.dp,
                        modifier = buttonModifier,
                    )
                }
                val heading: @Composable () -> Unit = {
                    Header(
                        count = playlists.size,
                        layout = layout,
                        order = order,
                        filter = filter,
                        hasPodcasts = podcasts.isNotEmpty(),
                        backdrop = backdrop,
                        topPadding = contentPadding.calculateTopPadding(),
                        onLayout = {
                            layout = it
                            view.layout = it.key
                        },
                        onOrder = { onOrderChosen(it) },
                        onFilter = { filter = it },
                        sort = { sortButton(Modifier.padding(end = 20.dp)) },
                        canEdit = canEdit,
                        onCreatePlaylist = onCreatePlaylist,
                        create = if (createKinds) ({
                            // Spotify's "Create" menu, out of the plus as the
                            // sort's grows out of its disc.
                            dev.lelonio.square.ui.components.GlassPullDownButton(
                                icon = PhosphorIcons.Regular.Plus,
                                semanticLabel = stringResource(R.string.create),
                                onOpen = { createOpen = true },
                                onAnchor = { createAnchor = it },
                                backdrop = backdrop,
                                trigger = createTrigger,
                                ink = Ink,
                                buttonSize = 42.dp,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                        }) else null,
                        onOpenRecap = if (listeningEvents != null) ({ recapOpen = true }) else null,
                    )
                }
                if (!sideways) heading()


                val listPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = 8.dp,
                    bottom = contentPadding.calculateBottomPadding(),
                )

                when (layout) {
                    Layout.GRID -> LazyVerticalGrid(
                        state = gridState,
                        // As many as fit: two on a phone held upright, five or six on its side,
                        // where two filled the screen with a pair of tiles taller than it.
                        columns = GridCells.Adaptive(minSize = 150.dp),
                        contentPadding = listPadding,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .topFade { scrolledAway(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset) }
                            .nestedScroll(listBackdropFreeze.connection)
                            .layerBackdrop(
                                listBackdrop,
                                frozen = { listBackdropFreeze.frozen() || gridState.isScrollInProgress },
                            ),
                    ) {
                        if (sideways) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "heading") {
                                Box(Modifier.bleed(20.dp)) { heading() }
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }, key = "search") {
                            dev.lelonio.square.ui.components.ListSearchField(
                                query = query,
                                onQuery = { query = it },
                                placeholder = stringResource(R.string.search_library),
                                backdrop = backdrop,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }

                        // Why the library is shorter than usual, at the top
                        // of the library. Nothing at all when there is a
                        // connection; see OfflineNotice.
                        item(span = { GridItemSpan(maxLineSpan) }, key = "offline") {
                            dev.lelonio.square.ui.components.OfflineNotice(onRetry = onRetryOnline)
                        }

                        if (signInHint) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "sign-in") {
                                dev.lelonio.square.ui.components.SignInHint(onSignIn = onSignIn)
                            }
                        }

                        if (artists.isNotEmpty() && filter == Filter.ALL) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "artists") {
                                ArtistShelf(artists, onOpenArtist)
                            }
                        }

                        items(rows, key = { "pl_${it.uri}" }) { playlist ->
                            if (reorderingPinned && playlist.uri in pinned) {
                                ReorderableItem(gridReorder, key = "pl_${playlist.uri}") { dragging ->
                                    GridTile(
                                        playlist,
                                        pinned = true,
                                        onClick = { open(playlist, artists, onOpenPlaylist, onOpenArtist) },
                                        onLongClick = null,
                                        lifted = dragging,
                                        dragHandle = Modifier.draggableHandle(
                                            onDragStarted = { pinDragStarted() },
                                            onDragStopped = { pinDragStopped() },
                                        ),
                                    )
                                }
                            } else {
                                Staged(
                                    stagger,
                                    first = stagger.first != null && playlist.artworkUrl == stagger.first,
                                    bare = { BareGridTile(playlist, playlist.uri in pinned) },
                                ) {
                                    GridTile(
                                        playlist,
                                        pinned = playlist.uri in pinned,
                                        onClick = { open(playlist, artists, onOpenPlaylist, onOpenArtist) },
                                        onLongClick = if (canEdit) {
                                            { onPlaylistMenu(playlist) }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                        }
                    }

                    Layout.WIDE -> BoxWithConstraints(Modifier.fillMaxSize()) {
                        // Shorter than a full square tile so three full-width rows fit cleanly on screen.
                        val contentWidth = (maxWidth - 40.dp).coerceAtLeast(150.dp)
                        val gridColumns = maxOf((contentWidth / 150.dp).toInt(), 1)
                        val squareHeight = (contentWidth - 14.dp * (gridColumns - 1)) / gridColumns
                        val wideHeight = (squareHeight * 0.68f).coerceIn(104.dp, 124.dp)

                        LazyColumn(
                            state = wideState,
                            contentPadding = listPadding,
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .topFade { scrolledAway(wideState.firstVisibleItemIndex, wideState.firstVisibleItemScrollOffset) }
                                .nestedScroll(listBackdropFreeze.connection)
                                .layerBackdrop(
                                    listBackdrop,
                                    frozen = { listBackdropFreeze.frozen() || wideState.isScrollInProgress },
                                ),
                        ) {
                            if (sideways) {
                                item(key = "heading") { Box(Modifier.bleed(20.dp)) { heading() } }
                            }
                            item(key = "search") {
                                dev.lelonio.square.ui.components.ListSearchField(
                                    query = query,
                                    onQuery = { query = it },
                                    placeholder = stringResource(R.string.search_library),
                                    backdrop = backdrop,
                                    modifier = Modifier.padding(bottom = 4.dp),
                                )
                            }

                            item(key = "offline") {
                                dev.lelonio.square.ui.components.OfflineNotice(onRetry = onRetryOnline)
                            }

                            if (signInHint) {
                                item(key = "sign-in") {
                                    dev.lelonio.square.ui.components.SignInHint(onSignIn = onSignIn)
                                }
                            }

                            if (artists.isNotEmpty() && filter == Filter.ALL) {
                                item(key = "artists") { ArtistShelf(artists, onOpenArtist) }
                            }

                            items(playlists, key = { "pl_${it.uri}" }) { playlist ->
                                WideTile(
                                    playlist = playlist,
                                    artworkHeight = wideHeight,
                                    decodeWidth = contentWidth,
                                    pinned = playlist.uri in pinned,
                                    onClick = { open(playlist, artists, onOpenPlaylist, onOpenArtist) },
                                    onLongClick = if (canEdit) {
                                        { onPlaylistMenu(playlist) }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }

                    Layout.LIST -> LazyColumn(
                        state = listState,
                        contentPadding = listPadding,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .topFade { scrolledAway(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) }
                            .nestedScroll(listBackdropFreeze.connection)
                            .layerBackdrop(
                                listBackdrop,
                                frozen = { listBackdropFreeze.frozen() || listState.isScrollInProgress },
                            ),
                    ) {
                        if (sideways) {
                            item(key = "heading") { Box(Modifier.bleed(20.dp)) { heading() } }
                        }
                        item(key = "search") {
                            dev.lelonio.square.ui.components.ListSearchField(
                                query = query,
                                onQuery = { query = it },
                                placeholder = stringResource(R.string.search_library),
                                backdrop = backdrop,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }

                        item(key = "offline") {
                            dev.lelonio.square.ui.components.OfflineNotice(onRetry = onRetryOnline)
                        }

                        if (signInHint) {
                            item(key = "sign-in") {
                                dev.lelonio.square.ui.components.SignInHint(
                                    onSignIn = onSignIn,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                                )
                            }
                        }

                        if (artists.isNotEmpty() && filter == Filter.ALL) {
                            item(key = "artists") { ArtistShelf(artists, onOpenArtist) }
                        }

                        items(rows, key = { "pl_${it.uri}" }) { playlist ->
                            if (reorderingPinned && playlist.uri in pinned) {
                                ReorderableItem(listReorder, key = "pl_${playlist.uri}") { dragging ->
                                    ListRow(
                                        playlist,
                                        pinned = true,
                                        onClick = { open(playlist, artists, onOpenPlaylist, onOpenArtist) },
                                        onLongClick = null,
                                        lifted = dragging,
                                        dragHandle = Modifier.draggableHandle(
                                            onDragStarted = { pinDragStarted() },
                                            onDragStopped = { pinDragStopped() },
                                        ),
                                    )
                                }
                            } else {
                                Staged(
                                    stagger,
                                    first = stagger.first != null && playlist.artworkUrl == stagger.first,
                                    bare = { BareListRow(playlist, playlist.uri in pinned) },
                                ) {
                                    ListRow(
                                        playlist,
                                        pinned = playlist.uri in pinned,
                                        onClick = { open(playlist, artists, onOpenPlaylist, onOpenArtist) },
                                        onLongClick = if (canEdit) {
                                            { onPlaylistMenu(playlist) }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }


            // The app's own menu rather than Material's card: see GlassMenu.
            // The same one the track sort on a playlist page opens, for the
            // same reason — a menu that arrives from another design system is
            // the one surface on screen that says so.
            // Made the first time it is asked for, as a page's is.
            var sortAsked by remember { mutableStateOf(false) }
            if (sortOpen) sortAsked = true
            if (sortAsked) GlassChoiceMenu(
                visible = sortOpen,
                anchor = sortAnchor,
                backdrop = rememberCombinedBackdrop(backdrop, listBackdrop),
                onDismiss = { sortOpen = false },
                trigger = sortTrigger,
                // "Aperte di recente" and its tick do not fit in 200.
                width = 240.dp,
            ) {
                Order.entries.forEach { entry ->
                    dev.lelonio.square.ui.components.GlassMenuItem(
                        stringResource(entry.label),
                        selected = entry == order,
                        onClick = {
                            sortOpen = false
                            onOrderChosen(entry)
                        },
                    )
                }
                dev.lelonio.square.ui.components.GlassMenuDivider()

                // Deliberately leaves the menu open: the direction is the one
                // choice people flip back and forth to compare, and reopening
                // for each flip makes a sort feel heavy.
                dev.lelonio.square.ui.components.GlassMenuItem(
                    stringResource(R.string.sort_descending),
                    selected = descending,
                    onClick = {
                        descending = !descending
                        view.descending = descending
                    },
                )
            }

            var createAsked by remember { mutableStateOf(false) }
            if (createOpen) createAsked = true
            if (createAsked) GlassChoiceMenu(
                visible = createOpen,
                anchor = createAnchor,
                backdrop = rememberCombinedBackdrop(backdrop, listBackdrop),
                onDismiss = { createOpen = false },
                trigger = createTrigger,
                width = 300.dp,
            ) {
                CreateKind.entries.forEach { kind ->
                    dev.lelonio.square.ui.components.GlassMenuItem(
                        stringResource(kind.label),
                        icon = kind.icon,
                        subtitle = stringResource(kind.note),
                        iconInDisc = true,
                        onClick = {
                            createOpen = false
                            onCreate(kind)
                        },
                    )
                }
            }

            // Done with the pins' handles, above the bars at the bottom.
            androidx.compose.animation.AnimatedVisibility(
                visible = reorderingPinned,
                enter = fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.9f),
                exit = fadeOut() + androidx.compose.animation.scaleOut(targetScale = 0.9f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = contentPadding.calculateBottomPadding() + 16.dp),
            ) {
                LiquidButton(
                    onClick = onReorderPinnedDone,
                    backdrop = rememberCombinedBackdrop(backdrop, listBackdrop),
                    contentHeight = 44.dp,
                    contentPadding = 22.dp,
                ) {
                    Text(
                        stringResource(R.string.reorder_done),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = Ink,
                    )
                }
            }
            }
            }
            }
        }
    }
}

/** Where a menu hanging off the sort button's right edge goes. */
/**
 * Opens whatever the tile stands for.
 *
 * The grid holds playlists, albums and, under the artists chip, artists. The
 * first two are track lists and open the same way; an artist is a page of its
 * own, and the only thing that knows which is which is the URI.
 */
private fun open(
    item: CatalogPlaylist,
    artists: List<dev.lelonio.square.data.SearchItem>,
    onOpenPlaylist: (CatalogPlaylist) -> Unit,
    onOpenArtist: (dev.lelonio.square.data.SearchItem) -> Unit,
) {
    val artist = artists.firstOrNull { it.uri == item.uri }
    if (artist != null) onOpenArtist(artist) else onOpenPlaylist(item)
}

@Composable
private fun Header(
    count: Int,
    layout: Layout,
    order: Order,
    filter: Filter,
    /** Whether the podcast chip has anything under it. */
    hasPodcasts: Boolean = false,
    backdrop: Backdrop,
    topPadding: Dp,
    onLayout: (Layout) -> Unit,
    onOrder: (Order) -> Unit,
    onFilter: (Filter) -> Unit,
    /** The sort, at the end of the chips' row. */
    sort: @Composable () -> Unit,
    canEdit: Boolean,
    onCreatePlaylist: () -> Unit,
    /** In place of the plain plus: the button that opens Spotify's "Create" choices. */
    create: (@Composable () -> Unit)? = null,
    onOpenRecap: (() -> Unit)? = null,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = topPadding),
    ) {
        // Laid out as every main tab's heading is (see TabHeader): the title
        // in the wordmark's letters where the wordmark stands on the home
        // page, the count over it where the account is there.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 20.dp, top = 18.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(Modifier.weight(1f)) {
                // Counting whatever the chips are showing, and saying so: the
                // same number labelled "playlists" under the albums chip is a
                // line that contradicts the screen it sits on.
                Text(
                    stringResource(filter.count, count),
                    style = MaterialTheme.typography.labelLarge,
                    color = InkDim,
                )
                Box(
                    Modifier
                        .padding(top = 10.dp)
                        .height(44.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    dev.lelonio.square.ui.components.SquareTitle(
                        stringResource(R.string.library),
                        height = dev.lelonio.square.ui.components.TITLE_HEIGHT,
                        modifier = Modifier.offset(y = -dev.lelonio.square.ui.components.TITLE_HEIGHT * 0.15f),
                    )
                }
            }

            // Upstream's blend group: a pressed button swells into its
            // neighbour and the two melt like drops.
            dev.lelonio.square.ui.glass.GlassBlendGroup(backdrop = backdrop) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onOpenRecap != null) {
                        LiquidButton(
                            onClick = onOpenRecap, backdrop = backdrop,
                            modifier = Modifier.padding(end = 8.dp).size(42.dp),
                            contentHeight = 42.dp, contentPadding = 0.dp,
                        ) {
                            Icon(PhosphorIcons.Regular.ChartBar,
                                contentDescription = stringResource(R.string.recap_title),
                                tint = Ink, modifier = Modifier.size(20.dp))
                        }
                    }

                    // Only where a playlist can actually be made: on a source with no
                    // account signed in, a plus that always failed would be worse than
                    // no plus at all.
                    if (canEdit && create != null) {
                        create()
                    } else if (canEdit) {
                        LiquidButton(
                            onClick = onCreatePlaylist,
                            backdrop = backdrop,
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .size(42.dp),
                            contentHeight = 42.dp,
                            contentPadding = 0.dp,
                        ) {
                            Icon(
                                PhosphorIcons.Regular.Plus,
                                contentDescription = stringResource(R.string.new_playlist),
                                tint = Ink,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    // One button that cycles through the arrangements, showing the next one.
                    LiquidButton(
                        onClick = { onLayout(layout.next()) },
                        backdrop = backdrop,
                        modifier = Modifier.size(42.dp),
                        contentHeight = 42.dp,
                        contentPadding = 0.dp,
                    ) {
                        Icon(
                            when (layout) {
                                Layout.GRID -> PhosphorIcons.Regular.Rows
                                Layout.WIDE -> PhosphorIcons.Regular.ListBullets
                                Layout.LIST -> PhosphorIcons.Regular.SquaresFour
                            },
                            contentDescription = stringResource(R.string.change_layout),
                            tint = Ink,
                            modifier = Modifier.size(20.dp),
                        )
                    }
            }
            }
        }

        // The chips say what is being shown, the whole width to themselves:
        // the sort went up beside the other buttons, since it is a choice made
        // once and then left alone, and the chips need the room.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 14.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Scrolled sideways rather than squeezed, edge to edge, and fading
            // out where it runs on under the sort button (#166).
            val chipsScroll = rememberScrollState()
            Row(
                Modifier
                    .weight(1f)
                    .then(dev.lelonio.square.ui.components.SideScrollNoBack)
                    .horizontalEdgeFade(chipsScroll)
                    .horizontalScroll(chipsScroll)
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
            Filter.entries.filter { it != Filter.PODCASTS || hasPodcasts }.forEach { entry ->
                dev.lelonio.square.ui.components.FilterChip(
                backdrop = backdrop,
                    label = stringResource(entry.label),
                    selected = entry == filter,
                    onClick = { onFilter(entry) },
                )
            }
            }
            sort()
        }
    }
}

@Composable
private fun GridTile(
    playlist: CatalogPlaylist,
    pinned: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    /** Held while dragged, a little larger. */
    lifted: Boolean = false,
    /** Where it is held to drag it, while the pins are being reordered. */
    dragHandle: Modifier? = null,
) {
    dev.lelonio.square.ui.perf.PrefetchPageTint(playlist.uri, playlist.name)
    val lift by androidx.compose.animation.core.animateFloatAsState(if (lifted) 1f else 0f, label = "tile lift")
    // A tap on the name opens the page out of the cover too; see PageMorph.
    val area = remember { dev.lelonio.square.ui.PageArea() }
    androidx.compose.runtime.CompositionLocalProvider(dev.lelonio.square.ui.LocalPageArea provides area) {
    Column(
        Modifier
            .graphicsLayer {
                scaleX = 1f + 0.04f * lift
                scaleY = 1f + 0.04f * lift
            }
            .pageArea(area, corner = 20.dp, whole = false)
            .pressable(onClick, onLongClick = onLongClick),
    ) {
        Box {
        Artwork(
            url = playlist.artworkUrl,
            title = playlist.name,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .softShadow(RoundedCornerShape(20.dp), elevation = 18.dp, spot = 0.4f),
            corner = 20.dp,
            decodeSize = 220.dp,
        )
        if (dragHandle != null) {
            Icon(
                PhosphorIcons.Regular.DotsSixVertical,
                contentDescription = stringResource(R.string.queue_reorder),
                tint = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .then(dragHandle)
                    .padding(8.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f))
                    .padding(8.dp)
                    .size(18.dp),
            )
        }
        }
        Row(
            Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (pinned) PinMark(Modifier.padding(end = 6.dp))
            Text(
                playlist.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    }
}

@Composable
private fun WideTile(
    playlist: CatalogPlaylist,
    artworkHeight: Dp,
    decodeWidth: Dp,
    pinned: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .pressable(onClick, pressedScale = 0.98f, onLongClick = onLongClick),
    ) {
        Artwork(
            url = playlist.artworkUrl,
            title = playlist.name,
            modifier = Modifier
                .fillMaxWidth()
                .height(artworkHeight)
                .softShadow(RoundedCornerShape(20.dp), elevation = 18.dp, spot = 0.4f),
            corner = 20.dp,
            decodeSize = decodeWidth,
        )
        Row(
            Modifier.padding(top = 8.dp, start = 2.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (pinned) PinMark(Modifier.padding(end = 6.dp))
            Text(
                playlist.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ListRow(
    playlist: CatalogPlaylist,
    pinned: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    /** Held while dragged, on a card of its own. */
    lifted: Boolean = false,
    /** Where it is held to drag it, while the pins are being reordered. */
    dragHandle: Modifier? = null,
) {
    dev.lelonio.square.ui.perf.PrefetchPageTint(playlist.uri, playlist.name)
    val lift by androidx.compose.animation.core.animateFloatAsState(if (lifted) 1f else 0f, label = "row lift")
    // The page grows out of the whole row; see PageMorph.
    val area = remember { dev.lelonio.square.ui.PageArea() }
    androidx.compose.runtime.CompositionLocalProvider(dev.lelonio.square.ui.LocalPageArea provides area) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Ink.copy(alpha = 0.08f * lift))
            .pageArea(area, corner = 16.dp, whole = true)
            .pressable(
                onClick,
                shape = RoundedCornerShape(16.dp),
                pressedScale = 0.98f,
                onLongClick = onLongClick,
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(
            url = playlist.artworkUrl,
            title = playlist.name,
            modifier = Modifier
                .size(52.dp)
                .softShadow(RoundedCornerShape(14.dp), elevation = 10.dp),
            corner = 14.dp,
            decodeSize = 52.dp,
        )
        Text(
            playlist.name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(start = 16.dp)
                .weight(1f)
                // Carried over to the page's title; see PageMorph.
                .then(
                    area.name(
                        playlist.name,
                        MaterialTheme.typography.titleMedium,
                        androidx.compose.material3.LocalContentColor.current,
                        // Solid: the theme's own background here is clear, and
                        // the page showed through the row.
                        dev.lelonio.square.ui.theme.pageGround(),
                    ),
                ),
        )
        if (pinned) PinMark()
        if (dragHandle != null) {
            Icon(
                PhosphorIcons.Regular.DotsSixVertical,
                contentDescription = stringResource(R.string.queue_reorder),
                tint = InkDim,
                modifier = dragHandle
                    .padding(start = 4.dp)
                    .padding(8.dp)
                    .size(20.dp),
            )
        }
    }
    }
}

/** Which entries are made yet, on a library coming back from a page. */
private class Stagger(staged: Boolean, /** The picture being shrunk into. */ val first: String?) {
    var ready by mutableIntStateOf(if (staged) 0 else Int.MAX_VALUE)
        private set
    private var next = 0

    /** An entry's place in the queue; past it, there is nothing to wait for. */
    fun turn(): Int = androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
        if (ready == Int.MAX_VALUE) -1 else next++
    }

    suspend fun run() {
        if (ready == Int.MAX_VALUE) return
        while (ready < STAGED_ENTRIES) {
            androidx.compose.runtime.withFrameNanos { }
            ready += ENTRIES_PER_FRAME
        }
        ready = Int.MAX_VALUE
    }
}

private const val ENTRIES_PER_FRAME = 2
private const val STAGED_ENTRIES = 12

/** [content] once its turn has come, and [bare] in its place until then. */
@Composable
private fun Staged(
    stagger: Stagger,
    first: Boolean,
    bare: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val turn = remember { stagger.turn() }
    val due by remember(first) {
        androidx.compose.runtime.derivedStateOf { first || turn < stagger.ready }
    }
    if (due) content() else bare()
}

/** A tile without its cover: the same size, so nothing moves when it comes. */
@Composable
private fun BareGridTile(playlist: CatalogPlaylist, pinned: Boolean) {
    Column {
        Spacer(Modifier.fillMaxWidth().aspectRatio(1f))
        Row(
            Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (pinned) PinMark(Modifier.padding(end = 6.dp))
            Text(
                playlist.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A row without its cover; see [BareGridTile]. */
@Composable
private fun BareListRow(playlist: CatalogPlaylist, pinned: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.size(52.dp))
        Text(
            playlist.name,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 16.dp).weight(1f),
        )
        if (pinned) PinMark()
    }
}

/** The quiet mark on a pinned row. Small: the position is the message. */
@Composable
private fun PinMark(modifier: Modifier = Modifier) {
    Icon(
        PhosphorIcons.Fill.PushPin,
        contentDescription = stringResource(R.string.pinned),
        tint = InkDim,
        modifier = modifier.size(14.dp),
    )
}

/** A glass pill, for the handful of places that need a button at all. */
@Composable
private fun GlassAction(label: String, backdrop: Backdrop, onClick: () -> Unit) {
    LiquidButton(
        onClick = onClick,
        backdrop = backdrop,
        contentHeight = 50.dp,
        contentPadding = 26.dp,
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = Ink)
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { content() }
    }
}

/** A harder film for the chip that is on, matching the home page. */
private val SelectedFilm = Color.White.copy(alpha = 0.26f)

/**
 * The artists the account follows, along the top of the library.
 *
 * Round, and in a row that scrolls sideways: it is the shape Spotify made mean
 * "a person" and the one that keeps a long list from pushing the playlists off
 * the screen. Part of the list rather than pinned above it, so it scrolls away
 * with everything else — a shelf that will not leave is a shelf in the way.
 */
@Composable
private fun ArtistShelf(
    artists: List<dev.lelonio.square.data.SearchItem>,
    onOpen: (dev.lelonio.square.data.SearchItem) -> Unit,
) {
    val uniqueArtists = remember(artists) { artists.distinctBy { it.uri } }
    Column(Modifier.padding(bottom = 18.dp)) {
        Text(
            stringResource(R.string.artists_you_follow),
            style = MaterialTheme.typography.titleSmall,
            color = Ink,
            modifier = Modifier.padding(start = 4.dp, bottom = 10.dp),
        )
        val uniqueArtists = remember(artists) { artists.distinctBy { it.uri } }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(uniqueArtists, key = { "artist_${it.uri}" }) { artist ->
                Column(
                    Modifier
                        .width(76.dp)
                        .pressable({ onOpen(artist) }),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Artwork(
                        url = artist.artworkUrl,
                        title = artist.title,
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .softShadow(CircleShape, elevation = 10.dp),
                        corner = 36.dp,
                        decodeSize = 72.dp,
                    )
                    Text(
                        artist.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = Ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/** Out past [horizontal] of the padding it was laid out in, on both sides. */
private fun Modifier.bleed(horizontal: androidx.compose.ui.unit.Dp): Modifier =
    layout { measurable, constraints ->
        val extra = horizontal.roundToPx()
        val placeable = measurable.measure(
            constraints.copy(
                minWidth = constraints.minWidth + 2 * extra,
                maxWidth = constraints.maxWidth + 2 * extra,
            ),
        )
        layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
    }

/**
 * How far the list has gone under the header, 0 at the top and 1 once it has
 * scrolled [FADE_DISTANCE_PX]: the home page's measure.
 */
private fun scrolledAway(index: Int, offset: Int): Float =
    if (index > 0) 1f else (offset / FADE_DISTANCE_PX).coerceIn(0f, 1f)

/**
 * The list fading out as it passes under the chips, as the home page's does:
 * a mask over its top [FADE_FRACTION], coming in as it scrolls. Read while
 * drawing, so the scroll does not recompose the page.
 */
private fun Modifier.topFade(amount: () -> Float): Modifier = this
    .pageFade { FADE_FRACTION * amount() }
    .graphicsLayer(compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        val a = amount()
        if (a > 0.01f) {
            drawRect(
                brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                    0f to Color.Transparent,
                    (FADE_FRACTION * a) to Color.Black,
                ),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
        }
    }

/** The home page's: the fade's depth as a share of the list, and how soon it comes in. */
private const val FADE_FRACTION = 0.045f
private const val FADE_DISTANCE_PX = 140f

/**
 * Brings the item called [key] wholly on screen, clear of the bars: not at all
 * where it already is, and back where the list was should it not be in it.
 */
private suspend fun androidx.compose.foundation.lazy.LazyListState.bring(key: String) {
    if (layoutInfo.totalItemsCount == 0) return
    fun found() = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
    val was = firstVisibleItemIndex to firstVisibleItemScrollOffset
    if (found() == null) {
        // From the top, where what was opened last has gone to, and on down a
        // part of a screen at a time: any part of it showing is enough to stop.
        scrollToItem(0)
        var steps = 0
        while (found() == null && canScrollForward && steps++ < MAX_STEPS) {
            scrollBy(layoutInfo.viewportSize.height * 0.4f)
        }
    }
    val item = found() ?: return scrollToItem(was.first, was.second)
    val floor = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    when {
        item.offset < 0 -> scrollBy(item.offset.toFloat())
        item.offset + item.size > floor -> scrollBy((item.offset + item.size - floor).toFloat())
    }
}

private suspend fun androidx.compose.foundation.lazy.grid.LazyGridState.bring(key: String) {
    if (layoutInfo.totalItemsCount == 0) return
    fun found() = layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
    val was = firstVisibleItemIndex to firstVisibleItemScrollOffset
    if (found() == null) {
        scrollToItem(0)
        var steps = 0
        while (found() == null && canScrollForward && steps++ < MAX_STEPS) {
            scrollBy(layoutInfo.viewportSize.height * 0.4f)
        }
    }
    val item = found() ?: return scrollToItem(was.first, was.second)
    val floor = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    when {
        item.offset.y < 0 -> scrollBy(item.offset.y.toFloat())
        item.offset.y + item.size.height > floor ->
            scrollBy((item.offset.y + item.size.height - floor).toFloat())
    }
}

/** Far enough for any library, and an end where the item is not in it. */
private const val MAX_STEPS = 120

/** What Spotify's "Create" menu makes, in its order. */
enum class CreateKind(
    val label: Int,
    val note: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
) {
    PLAYLIST(R.string.create_playlist, R.string.create_playlist_note, dev.lelonio.square.ui.icons.CreateIcons.Playlist),
    COLLABORATIVE(R.string.create_collaborative, R.string.create_collaborative_note, dev.lelonio.square.ui.icons.CreateIcons.Collaborative),
    MIXED(R.string.create_mixed, R.string.create_mixed_note, dev.lelonio.square.ui.icons.CreateIcons.Mixed),
    BLEND(R.string.create_blend, R.string.create_blend_note, dev.lelonio.square.ui.icons.CreateIcons.Blend),
    JAM(R.string.create_jam, R.string.create_jam_note, dev.lelonio.square.ui.icons.CreateIcons.Jam),
}
