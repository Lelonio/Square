package dev.lelonio.square.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.R
import dev.lelonio.square.ui.MainViewModel
import dev.lelonio.square.ui.glass.LiquidButton

/**
 * An application of one's own for the Web API: optional.
 *
 * Square reads and changes everything through Spotify's own services with the
 * session signing in opens; the Web API is where it turns when one of those
 * fails. That API meters requests per application, and librespot's shared id,
 * the one the session is, has no quota left, since every librespot-based client
 * spends it. So the fallback needs an application the user owns, and this is
 * where it is connected, for whoever wants it.
 */
@Composable
internal fun WebApiSetup(
    state: MainViewModel.WebApiState,
    backdrop: Backdrop,
    onClientIdChange: (String) -> Unit,
    onConnect: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.web_api_optional), style = MaterialTheme.typography.labelLarge, color = dev.lelonio.square.ui.theme.Accent)
        Text(
            stringResource(R.string.web_api_fallback_explainer),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
        TextButton(
            onClick = { runCatching { uriHandler.openUri(dev.lelonio.square.ui.onboarding.DASHBOARD_URL) } },
            modifier = Modifier.padding(top = 4.dp),
        ) {
            Text(stringResource(R.string.onboarding_open_dashboard))
        }

        Text(
            stringResource(R.string.redirect_uri_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 18.dp),
        )
        Row(
            Modifier.padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                state.redirectUri,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { clipboard.setText(AnnotatedString(state.redirectUri)) }) {
                Text(stringResource(R.string.copy))
            }
        }

        WebApiSetupInline(state, backdrop, onClientIdChange, onConnect)
    }
}

/**
 * Just the field and the button.
 *
 * Split out for the welcome tutorial, which has already spent two screens
 * explaining why this is needed and where the id comes from, and would
 * otherwise say all of it twice on the screen that asks for it.
 */
@Composable
internal fun WebApiSetupInline(
    state: MainViewModel.WebApiState,
    backdrop: Backdrop,
    onClientIdChange: (String) -> Unit,
    onConnect: () -> Unit,
) {
    Column {
        OutlinedTextField(
            value = state.clientId,
            onValueChange = onClientIdChange,
            label = { Text(stringResource(R.string.client_id)) },
            singleLine = true,
            enabled = !state.connecting,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp),
        )

        if (state.error != null) {
            Text(
                state.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        LiquidButton(
            onClick = { if (!state.connecting) onConnect() },
            backdrop = backdrop,
            tint = dev.lelonio.square.ui.theme.Accent,
            modifier = Modifier
                .padding(top = 16.dp)
                .height(50.dp),
        ) {
            if (state.connecting) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Text(stringResource(R.string.connect), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
