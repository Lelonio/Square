package dev.lelonio.square.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Bold
import com.adamglin.phosphoricons.bold.Check
import com.adamglin.phosphoricons.bold.X
import dev.lelonio.square.data.SpotifyUploads
import dev.lelonio.square.ui.glass.pressable

/**
 * A file on its way to the Spotify library, over what is playing: which, how
 * much of it is sent, and for a few seconds how it went. In the pane the bar
 * and the mini player are made of ([glass], over [film]).
 */
@Composable
fun ImportBubble(glass: Modifier, film: Color, ink: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val now by SpotifyUploads.progress.collectAsStateWithLifecycle()
    // What it said last, for as long as it takes to leave.
    var last by remember { mutableStateOf(now) }
    if (now != null) last = now
    AnimatedVisibility(
        visible = now != null,
        enter = fadeIn(tween(260)) + expandVertically(tween(300), expandFrom = Alignment.Bottom),
        exit = fadeOut(tween(200)) + shrinkVertically(tween(260), shrinkTowards = Alignment.Bottom),
        modifier = modifier,
    ) {
        val progress = last ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(percent = 50)
        Row(
            Modifier
                .padding(bottom = 8.dp)
                .fillMaxWidth()
                .height(56.dp)
                .background(film, shape)
                .then(glass)
                .pressable(onClick, shape = shape, pressedScale = 0.98f)
                .padding(start = 10.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(percent = 50)).background(ink.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    when {
                        !progress.over -> dev.lelonio.square.ui.icons.CreateIcons.Import
                        progress.failed > 0 -> PhosphorIcons.Bold.X
                        else -> PhosphorIcons.Bold.Check
                    },
                    contentDescription = null,
                    tint = ink,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    progress.title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    progress.says(LocalContext.current),
                    style = MaterialTheme.typography.labelSmall,
                    color = ink.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!progress.over) {
                    Spacer(Modifier.height(5.dp))
                    SentBar(progress.sent, ink)
                }
            }
        }
    }
}

/** How much is sent; a glint going along it while there is no telling how much is left. */
@Composable
private fun SentBar(sent: Float?, ink: Color) {
    if (sent != null) {
        val shown by animateFloatAsState(sent, tween(300, easing = LinearEasing), label = "sent")
        Canvas(Modifier.fillMaxWidth().height(3.dp)) {
            val radius = CornerRadius(size.height / 2)
            drawRoundRect(ink.copy(alpha = 0.2f), cornerRadius = radius)
            drawRoundRect(ink, size = Size((size.width * shown).coerceAtLeast(size.height), size.height), cornerRadius = radius)
        }
    } else {
        val along by rememberInfiniteTransition(label = "waiting")
            .animateFloat(0f, 1f, infiniteRepeatable(tween(1_300, easing = LinearEasing), RepeatMode.Restart), label = "along")
        Canvas(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(percent = 50))) {
            val radius = CornerRadius(size.height / 2)
            val piece = size.width * 0.3f
            drawRoundRect(ink.copy(alpha = 0.2f), cornerRadius = radius)
            drawRoundRect(
                ink,
                topLeft = Offset(-piece + (size.width + piece) * along, 0f),
                size = Size(piece, size.height),
                cornerRadius = radius,
            )
        }
    }
}
