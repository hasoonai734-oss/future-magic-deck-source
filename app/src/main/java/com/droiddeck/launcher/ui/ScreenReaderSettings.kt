package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import com.droiddeck.launcher.R
import com.droiddeck.launcher.a11y.A11yCues
import com.droiddeck.launcher.a11y.SteamScreenReader
import kotlinx.coroutines.launch

/**
 * Future Magic Deck: the single, clearly labelled control for Steam's Gaming Mode screen reader,
 * shown in the app's own Settings (Overview tab). One switch, persisted in DataStore, plus
 * optional rate/pitch/volume for the Arabic eSpeak-NG voice. The switch role and on/off state are
 * announced; the status line is a live region. See SteamScreenReader for how the value reaches
 * the guest ScreenReader0 service (at session start and live during a session).
 */
@Composable
internal fun ScreenReaderSettingsGroup() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = rememberMenuHost()
    val settings by SteamScreenReader.settings(context).collectAsState(SteamScreenReader.Settings())
    var guestStatus by remember { mutableStateOf<SteamScreenReader.GuestState?>(null) }

    // Adopt any change made from Steam's own Accessibility page while a session runs.
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { SteamScreenReader.syncFromGuest(context) }
            guestStatus = SteamScreenReader.guestState(context)
            kotlinx.coroutines.delay(2_000)
        }
    }

    val statusText = when {
        guestStatus?.orcaRunning == true && settings.enabled -> stringResource(R.string.sr_status_running)
        !settings.enabled -> stringResource(R.string.sr_status_off)
        guestStatus?.status == "installing" -> stringResource(R.string.sr_status_installing)
        guestStatus?.orcaInstalled == false -> stringResource(R.string.sr_status_missing)
        else -> stringResource(R.string.sr_status_installed)
    }

    SettingsGroup(stringResource(R.string.sr_group)) {
        ToggleRow(
            host, "sr-steam-enabled",
            stringResource(R.string.sr_steam_toggle),
            stringResource(R.string.sr_steam_toggle_hint),
            checked = settings.enabled,
        ) { on ->
            scope.launch { SteamScreenReader.update(context) { it.copy(enabled = on) } }
            A11yCues.play(context, if (on) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
        }
        // Status line as an assertive live region so the screen reader announces state changes.
        Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
            SettingsRow(stringResource(R.string.sr_status_label), statusText, stacked = true) {}
        }
        if (settings.enabled) {
            SliderRow(
                stringResource(R.string.sr_rate), stringResource(R.string.sr_rate_hint),
                value = settings.rate, range = 0..100, step = 5,
            ) { v -> scope.launch { SteamScreenReader.update(context) { it.copy(rate = v) } } }
            SliderRow(
                stringResource(R.string.sr_pitch), null,
                value = settings.pitch, range = 0..10,
            ) { v -> scope.launch { SteamScreenReader.update(context) { it.copy(pitch = v) } } }
            SliderRow(
                stringResource(R.string.sr_volume), null,
                value = settings.volume, range = 0..10,
            ) { v -> scope.launch { SteamScreenReader.update(context) { it.copy(volume = v) } } }
        }
    }
}
