package dev.lelonio.square.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.R
import dev.lelonio.square.data.ConnectControl
import dev.lelonio.square.ui.MainViewModel
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.Fill
import com.adamglin.phosphoricons.fill.Play
import com.adamglin.phosphoricons.fill.Pause
import com.adamglin.phosphoricons.fill.SkipBack
import com.adamglin.phosphoricons.fill.SkipForward
import com.adamglin.phosphoricons.regular.ArrowClockwise
import com.adamglin.phosphoricons.regular.Desktop
import com.adamglin.phosphoricons.regular.DeviceMobile
import com.adamglin.phosphoricons.regular.SpeakerHifi
import com.adamglin.phosphoricons.regular.Television

/** The Spotify Connect device picker. */
@Composable
fun DevicePicker(
    state: MainViewModel.DevicesState,
    backdrop: Backdrop,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            // Catches the tap that closes it, and dims what is behind so the
            // sheet reads as being in front rather than as another panel.
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(interactionSource = null, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        GlassSurface(
            backdrop = backdrop,
            shape = RoundedCornerShape(28.dp),
            surfaceColor = GlassFilm,
            modifier = Modifier
                .padding(16.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                // Swallows taps so one inside the sheet does not dismiss it.
                .clickable(interactionSource = null, indication = null) {},
        ) {
            Column(Modifier.padding(vertical = 18.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 22.dp, end = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.play_on),
                        style = MaterialTheme.typography.titleLarge,
                        color = GlassInk,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(50))
                            .clickable(onClick = onRefresh),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            PhosphorIcons.Regular.ArrowClockwise,
                            contentDescription = stringResource(R.string.refresh),
                            tint = GlassInkDim,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                when {
                    state.loading && state.devices.isEmpty() -> Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 26.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = GlassInkDim, strokeWidth = 2.dp)
                    }

                    state.error != null -> Text(
                        state.error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = GlassInkDim,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
                    )

                    state.devices.isEmpty() -> Text(
                        stringResource(R.string.no_devices),
                        style = MaterialTheme.typography.bodyMedium,
                        color = GlassInkDim,
                        modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
                    )

                    else -> Column(
                        Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        state.devices.forEach { device ->
                            DeviceRow(device, switching = state.switchingTo == device.id) {
                                onSelect(device.id)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The Connect panel inside the player. */
@Composable
fun DeviceList(
    state: MainViewModel.DevicesState,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onControl: (String, ConnectControl) -> Unit,
) {
    Column(Modifier.padding(vertical = 18.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 22.dp, end = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.play_on),
                style = MaterialTheme.typography.titleLarge,
                color = GlassInk,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onRefresh) {
                Icon(
                    PhosphorIcons.Regular.ArrowClockwise,
                    contentDescription = stringResource(R.string.refresh),
                    tint = GlassInkDim,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        val message = state.error ?: stringResource(R.string.no_devices)
            .takeIf { !state.loading && state.devices.isEmpty() }
        if (message != null) {
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = GlassInkDim,
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
            )
        }
        if (state.loading && state.devices.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().padding(vertical = 26.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = GlassInkDim, strokeWidth = 2.dp)
            }
        }
        Column(
            Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            state.devices.forEach { device ->
                DeviceRow(device, switching = state.switchingTo == device.id) {
                    if (state.switchingTo == null && (!device.webOnly || !state.loading)) onSelect(device.id)
                }
                // Only for a device found through the Web API alone: the
                // player's own controls do not reach it. One the player
                // drives (a Connect device of the account's cluster) had the
                // same transport twice, here and below.
                if (device.isActive && device.canControlViaWebApi && device.webOnly) {
                    ConnectTransport(enabled = !state.loading && state.switchingTo == null) {
                        onControl(device.id, it)
                    }
                }
            }
        }
        JamSection()
    }
}

@Composable
private fun ConnectTransport(enabled: Boolean, onControl: (ConnectControl) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 22.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        ConnectTransportButton(PhosphorIcons.Fill.SkipBack, R.string.previous, enabled) {
            onControl(ConnectControl.PREVIOUS)
        }
        ConnectTransportButton(PhosphorIcons.Fill.Play, R.string.play, enabled) {
            onControl(ConnectControl.PLAY)
        }
        ConnectTransportButton(PhosphorIcons.Fill.Pause, R.string.pause, enabled) {
            onControl(ConnectControl.PAUSE)
        }
        ConnectTransportButton(PhosphorIcons.Fill.SkipForward, R.string.next, enabled) {
            onControl(ConnectControl.NEXT)
        }
    }
}

@Composable
private fun ConnectTransportButton(icon: ImageVector, label: Int, enabled: Boolean, onClick: () -> Unit) {
    IconButton(enabled = enabled, onClick = onClick) {
        Icon(icon, contentDescription = stringResource(label))
    }
}

@Composable
private fun DeviceRow(
    device: MainViewModel.SpotifyDevice,
    /** Whether this is the row the playback is moving to right now. */
    switching: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = !device.isActive && !device.restricted && !switching, onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            iconFor(device.type),
            contentDescription = null,
            // The playing device is the accent's one job on this sheet: every
            // other row has to stay legible over whatever is behind the glass.
            tint = if (device.isActive) dev.lelonio.square.ui.theme.Accent else GlassInkDim,
            modifier = Modifier.size(22.dp),
        )
        Column(
            Modifier
                .padding(start = 16.dp)
                .weight(1f),
        ) {
            Text(
                device.name,
                style = MaterialTheme.typography.titleMedium,
                color = if (device.isActive) dev.lelonio.square.ui.theme.Accent else GlassInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                when {
                    switching -> stringResource(R.string.switching)
                    device.restricted -> stringResource(R.string.connect_device_restricted)
                    device.isActive -> stringResource(R.string.now_playing)
                    else -> kindOf(device.type)?.let { stringResource(it) } ?: device.type
                },
                style = MaterialTheme.typography.bodySmall,
                color = GlassInkDim,
                maxLines = 1,
            )
        }

        // The one piece of feedback a handover has. Moving playback takes a
        // moment, and without this the row simply sat there, so it was pressed
        // again and again.
        if (switching) {
            CircularProgressIndicator(
                color = GlassInkDim,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** Spotify's device types as words; null for one there is none for here. */
@androidx.annotation.StringRes
private fun kindOf(type: String): Int? = when (type.lowercase()) {
    "computer", "chromebook" -> R.string.device_computer
    "smartphone" -> R.string.device_phone
    "tablet" -> R.string.device_tablet
    "speaker", "avr", "audiodongle", "castaudio" -> R.string.device_speaker
    "tv", "stb", "castvideo" -> R.string.device_tv
    "gameconsole" -> R.string.device_console
    "automobile", "carthing" -> R.string.device_car
    "smartwatch" -> R.string.device_watch
    else -> null
}

/** Spotify's device types, as far as they map onto icons worth telling apart. */
private fun iconFor(type: String): ImageVector = when (type.lowercase()) {
    "computer" -> PhosphorIcons.Regular.Desktop
    "smartphone", "tablet" -> PhosphorIcons.Regular.DeviceMobile
    "tv", "castvideo" -> PhosphorIcons.Regular.Television
    else -> PhosphorIcons.Regular.SpeakerHifi
}
