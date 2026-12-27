package dev.lelonio.square.ui.player

import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.CaretDown
import com.adamglin.phosphoricons.regular.Check
import com.adamglin.phosphoricons.regular.Gear
import com.adamglin.phosphoricons.regular.X
import dev.lelonio.square.R
import dev.lelonio.square.backend.lyrics.LyricsLibrary
import dev.lelonio.square.backend.lyrics.LyricsQuery
import dev.lelonio.square.backend.lyrics.LyricsSource
import dev.lelonio.square.data.Lyrics
import dev.lelonio.square.data.PreferencesStore.LyricsStyle
import dev.lelonio.square.data.PreferencesStore.LyricsSyncMode
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.ui.glass.pressable
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * The way to the other sources, styles, and Lyricofy visual/animation controls.
 */
@Composable
fun LyricsSourceChip(source: String?, backdrop: Backdrop, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = LyricsSource.entries.firstOrNull { it.name == source }?.label
        ?: stringResource(R.string.lyrics_sources)
    GlassSurface(
        backdrop = backdrop,
        shape = androidx.compose.foundation.shape.CircleShape,
        modifier = modifier
            .size(44.dp)
            .pressable(onClick, shape = androidx.compose.foundation.shape.CircleShape),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                PhosphorIcons.Regular.Gear,
                contentDescription = label,
                tint = GlassInk,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Every source asked at once for this song, plus lyrics style, sync mode,
 * multi-active overlapping lines, and Lyricofy visual animation presets & sliders.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LyricsOptionsPanel(
    query: LyricsQuery,
    current: String?,
    style: LyricsStyle,
    onStyle: (LyricsStyle) -> Unit,
    syncMode: LyricsSyncMode = LyricsSyncMode.SYLLABLE,
    onSyncMode: (LyricsSyncMode) -> Unit = {},
    multiActiveLines: Boolean = true,
    onMultiActiveLines: (Boolean) -> Unit = {},
    inNotification: Boolean = true,
    onInNotification: (Boolean) -> Unit = {},
    visualSettings: LyricVisualSettings = LyricVisualSettings.DEFAULT,
    onVisualSettings: (LyricVisualSettings) -> Unit = {},
    onChoose: (Lyrics) -> Unit,
    onDismiss: () -> Unit,
    backdrop: Backdrop,
) {
    BackHandler(onBack = onDismiss)
    val offline by dev.lelonio.square.playback.OfflineMode.active.collectAsStateWithLifecycle()
    val sources = remember(query.uri, offline) {
        if (offline) LyricsLibrary.sourcesFor(query.uri)
        else LyricsLibrary.survey(query).keys.toList()
    }
    val answers = remember(query, offline) { mutableStateMapOf<LyricsSource, Lyrics?>() }
    val asked = remember(query, offline) { mutableStateMapOf<LyricsSource, Boolean>() }

    LaunchedEffect(query, offline) {
        if (offline) {
            val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            val download = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                dev.lelonio.square.download.DownloadExtras.lyrics(query.uri)
                    ?.let { runCatching { json.decodeFromString<Lyrics>(it) }.getOrNull() }
            }
            val cached = LyricsLibrary.cachedLyrics(query.uri)
            val keptBySource = listOfNotNull(download, cached).associateBy { it.source }
            sources.forEach { source ->
                answers[source] = keptBySource[source.name]
                asked[source] = true
            }
        } else {
            LyricsLibrary.survey(query).forEach { (source, answer) ->
                launch {
                    answers[source] = runCatching { answer.await() }.getOrNull()
                    asked[source] = true
                }
            }
        }
    }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 22.dp, end = 10.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.lyrics_options),
                style = MaterialTheme.typography.titleLarge,
                color = GlassInk,
                modifier = Modifier.weight(1f),
            )
            Icon(
                PhosphorIcons.Regular.X,
                contentDescription = stringResource(R.string.close),
                tint = GlassInk,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .pressable(onDismiss, shape = RoundedCornerShape(50))
                    .padding(10.dp)
                    .size(20.dp),
            )
        }
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(top = 10.dp, bottom = 28.dp),
        ) {
            Heading(stringResource(R.string.lyrics_source_title))
            val row: @Composable (LyricsSource) -> Unit = { source ->
                val done = asked[source] == true
                val found = answers[source]
                SourceRow(
                    name = source.label,
                    status = when {
                        !done -> null
                        found == null -> stringResource(R.string.lyrics_nothing)
                        found.lines.any { it.hasTrueSyllableSync } -> stringResource(R.string.lyrics_syllable)
                        found.lines.any { it.hasTrueWordSync } -> stringResource(R.string.lyrics_word)
                        found.synced -> stringResource(R.string.lyrics_line)
                        else -> stringResource(R.string.lyrics_unsynced)
                    },
                    selected = source.name == current,
                    enabled = found != null,
                ) {
                    val chosen = found ?: return@SourceRow
                    scope.launch {
                        LyricsLibrary.choose(query.uri, chosen)
                        onChoose(chosen)
                        onDismiss()
                    }
                }
            }
            sources.forEach { source ->
                AnimatedVisibility(
                    visible = answers[source] != null,
                    enter = fadeIn(tween(220)) + expandVertically(tween(220)),
                    exit = fadeOut(tween(160)) + shrinkVertically(tween(160)),
                ) { row(source) }
            }
            val others = sources.filter { answers[it] == null }
            if (others.isNotEmpty()) {
                var expanded by remember(query.uri) { mutableStateOf(false) }
                val turn by animateFloatAsState(if (expanded) 180f else 0f, tween(220), label = "caret")
                Row(
                    Modifier
                        .fillMaxWidth()
                        .pressable({ expanded = !expanded })
                        .padding(horizontal = 22.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(R.string.lyrics_more_sources),
                        style = MaterialTheme.typography.bodyLarge,
                        color = GlassInkDim,
                        modifier = Modifier.weight(1f),
                    )
                    if (!expanded && others.any { asked[it] != true }) {
                        CircularProgressIndicator(
                            color = GlassInkDim,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Icon(
                        PhosphorIcons.Regular.CaretDown,
                        contentDescription = null,
                        tint = GlassInkDim,
                        modifier = Modifier.size(18.dp).rotate(turn),
                    )
                }
                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn(tween(220)) + expandVertically(tween(220)),
                    exit = fadeOut(tween(160)) + shrinkVertically(tween(160)),
                ) {
                    Column { others.forEach { row(it) } }
                }
            }

            Heading(stringResource(R.string.lyrics_style_title), top = 10.dp)
            Row(
                Modifier.padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LyricsStyle.entries.forEach { option ->
                    val chosen = option == style
                    Text(
                        stringResource(
                            when (option) {
                                LyricsStyle.ANIMATED -> R.string.lyrics_style_animated
                                LyricsStyle.CLASSIC -> R.string.lyrics_style_classic
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (chosen) FontWeight.SemiBold else null,
                        color = if (chosen) Color.Black else GlassInk,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .background(if (chosen) GlassInk else GlassInk.copy(alpha = 0.12f))
                            .pressable({ onStyle(option) }, shape = RoundedCornerShape(50))
                            .padding(vertical = 9.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            SwitchRow(
                title = stringResource(R.string.lyrics_in_notification),
                summary = stringResource(R.string.lyrics_in_notification_summary),
                checked = inNotification,
                onChange = onInNotification,
            )

            if (style == LyricsStyle.ANIMATED) {
                Heading(stringResource(R.string.lyrics_sync_mode), top = 12.dp)
                Row(
                    Modifier.padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LyricsSyncMode.entries.forEach { mode ->
                        val chosen = mode == syncMode
                        val label = when (mode) {
                            LyricsSyncMode.SYLLABLE -> stringResource(R.string.lyrics_sync_syllable)
                            LyricsSyncMode.WORD -> stringResource(R.string.lyrics_sync_word)
                            LyricsSyncMode.LINE -> stringResource(R.string.lyrics_sync_line)
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (chosen) FontWeight.SemiBold else null,
                            color = if (chosen) Color.Black else GlassInk,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(50))
                                .background(if (chosen) GlassInk else GlassInk.copy(alpha = 0.12f))
                                .pressable({ onSyncMode(mode) }, shape = RoundedCornerShape(50))
                                .padding(vertical = 8.dp),
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.lyrics_overlapping),
                            style = MaterialTheme.typography.bodyLarge,
                            color = GlassInk,
                        )
                        Text(
                            text = stringResource(R.string.lyrics_overlapping_summary),
                            style = MaterialTheme.typography.bodySmall,
                            color = GlassInkDim,
                        )
                    }
                    Switch(
                        checked = multiActiveLines,
                        onCheckedChange = onMultiActiveLines,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.Black,
                            checkedTrackColor = GlassInk,
                            uncheckedThumbColor = GlassInk,
                            uncheckedTrackColor = GlassInk.copy(alpha = 0.2f),
                        ),
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 22.dp, end = 18.dp, top = 4.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.lyrics_presets).uppercase(),
                        style = MaterialTheme.typography.labelLarge,
                        color = GlassInkDim,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(R.string.reset),
                        style = MaterialTheme.typography.labelMedium,
                        color = GlassInk,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(GlassInk.copy(alpha = 0.14f))
                            .pressable({ onVisualSettings(LyricVisualSettings.DEFAULT) }, shape = RoundedCornerShape(50))
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }

                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val presets = listOf(
                        stringResource(R.string.lyrics_preset_default) to LyricVisualSettings.DEFAULT,
                        stringResource(R.string.lyrics_preset_energy) to LyricVisualSettings.HIGH_ENERGY,
                        stringResource(R.string.lyrics_preset_dreamy) to LyricVisualSettings.DREAMY_BLOOM,
                        stringResource(R.string.lyrics_preset_minimal) to LyricVisualSettings.MINIMAL,
                    )
                    presets.forEach { (name, preset) ->
                        val active = visualSettings == preset
                        Text(
                            text = name,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) Color.Black else GlassInk,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (active) GlassInk else GlassInk.copy(alpha = 0.12f))
                                .pressable({ onVisualSettings(preset) }, shape = RoundedCornerShape(50))
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                VisualSliderRow(
                    label = stringResource(R.string.lyrics_inactive_blur),
                    backdrop = backdrop,
                    valueText = String.format(Locale.US, "%.1f dp", visualSettings.inactiveBlur),
                    value = visualSettings.inactiveBlur,
                    valueRange = 0f..16f,
                    onValueChange = { onVisualSettings(visualSettings.copy(inactiveBlur = it)) },
                )
                VisualSliderRow(
                    label = stringResource(R.string.lyrics_glow_intensity),
                    backdrop = backdrop,
                    valueText = String.format(Locale.US, "%.1fx", visualSettings.glowIntensity),
                    value = visualSettings.glowIntensity,
                    valueRange = 0f..2.5f,
                    onValueChange = { onVisualSettings(visualSettings.copy(glowIntensity = it)) },
                )
                VisualSliderRow(
                    label = stringResource(R.string.lyrics_glow_radius),
                    backdrop = backdrop,
                    valueText = String.format(Locale.US, "%.1fx", visualSettings.glowRadius),
                    value = visualSettings.glowRadius,
                    valueRange = 0f..3.0f,
                    onValueChange = { onVisualSettings(visualSettings.copy(glowRadius = it)) },
                )
                VisualSliderRow(
                    label = stringResource(R.string.lyrics_jump),
                    backdrop = backdrop,
                    valueText = String.format(Locale.US, "%.1fx", visualSettings.jumpStrength),
                    value = visualSettings.jumpStrength,
                    valueRange = 0f..2.5f,
                    onValueChange = { onVisualSettings(visualSettings.copy(jumpStrength = it)) },
                )
                VisualSliderRow(
                    label = stringResource(R.string.lyrics_size),
                    backdrop = backdrop,
                    valueText = String.format(Locale.US, "%.0f%%", visualSettings.lyricsSize * 100f),
                    value = visualSettings.lyricsSize,
                    valueRange = 0.5f..1.5f,
                    onValueChange = { onVisualSettings(visualSettings.copy(lyricsSize = it)) },
                )
            }
        }
    }
}

/** A visual setting, drawn like the sliders in the player's effects tab. */
@Composable
private fun VisualSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    backdrop: Backdrop,
    onValueChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label.uppercase(),
                style = MaterialTheme.typography.labelLarge,
                color = GlassInkDim,
                modifier = Modifier.weight(1f),
            )
            Text(valueText, style = MaterialTheme.typography.titleMedium, color = GlassInk)
        }
        dev.lelonio.square.ui.glass.LiquidSlider(
            value = { value.coerceIn(valueRange.start, valueRange.endInclusive) },
            onValueChange = onValueChange,
            valueRange = valueRange,
            visibilityThreshold = 0.001f,
            backdrop = backdrop,
            accentColor = dev.lelonio.square.ui.theme.Accent,
            trackColor = GlassInk.copy(alpha = 0.22f),
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun SwitchRow(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = GlassInk)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = GlassInkDim)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = GlassInk,
                uncheckedThumbColor = GlassInk,
                uncheckedTrackColor = GlassInk.copy(alpha = 0.2f),
            ),
        )
    }
}

@Composable
private fun Heading(text: String, top: androidx.compose.ui.unit.Dp = 0.dp) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelLarge,
        color = GlassInkDim,
        modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = top + 4.dp, bottom = 6.dp),
    )
}

@Composable
private fun SourceRow(name: String, status: String?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .pressable(onClick, enabled = enabled)
            .padding(horizontal = 22.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else null,
            color = if (enabled) GlassInk else GlassInkDim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        when {
            status == null -> CircularProgressIndicator(
                color = GlassInkDim,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp),
            )
            status.isNotEmpty() -> Text(status, style = MaterialTheme.typography.bodySmall, color = GlassInkDim, maxLines = 1)
        }
        if (selected) {
            Icon(
                PhosphorIcons.Regular.Check,
                contentDescription = null,
                tint = GlassInk,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/**
 * "Lyrics from Spicy Lyrics · uploaded by …, made by …", each name a link to
 * the person's page, as the source asks; the names only when it gives them.
 */
@Composable
fun LyricsCreditLine(credit: dev.lelonio.square.data.LyricsCredit, modifier: Modifier = Modifier) {
    val from = stringResource(R.string.lyrics_from, credit.provider)
    val uploadedBy = stringResource(R.string.lyrics_uploaded_by)
    val madeBy = stringResource(R.string.lyrics_made_by)
    val text = androidx.compose.ui.text.buildAnnotatedString {
        append(from)
        fun person(label: String, name: String?, url: String?) {
            if (name == null) return
            append(" · ")
            append(label)
            append(" ")
            if (url != null) {
                withLink(
                    androidx.compose.ui.text.LinkAnnotation.Url(
                        url,
                        androidx.compose.ui.text.TextLinkStyles(
                            androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold),
                        ),
                    ),
                ) { append(name) }
            } else {
                append(name)
            }
        }
        person(uploadedBy, credit.uploader, credit.uploaderUrl)
        person(madeBy, credit.maker, credit.makerUrl)
    }
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = GlassInkDim,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}
