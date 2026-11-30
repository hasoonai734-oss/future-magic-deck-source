package com.droiddeck.launcher.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.droiddeck.launcher.R
import com.droiddeck.launcher.a11y.A11yCues
import com.droiddeck.launcher.session.SessionPrefs

/**
 * Future Magic Deck: battery and startup controls in the app's own Settings (Overview tab).
 *
 *  - "Save battery when the screen turns off" (default on): when the screen sleeps during a Steam
 *    Gaming Mode session, the session is shut down gracefully after a grace delay to stop the phone
 *    being kept awake running Steam/gamescope/FEX. The next launch announces that it was stopped.
 *  - Grace delay: immediately / 1 / 5 / 10 minutes, so a brief screen-off only suspends.
 *  - "Steam startup sound" (default on): lets Steam play its own Gaming Mode boot movie and sound.
 *
 * Every control is a labelled Switch (role and on/off state announced) or a labelled choice.
 */
@Composable
internal fun PowerStartupSettingsGroup() {
    val context = LocalContext.current
    val host = rememberMenuHost()
    var battery by remember { mutableStateOf(SessionPrefs.batterySaver(context)) }
    var grace by remember { mutableIntStateOf(SessionPrefs.batterySaverGraceMinutes(context)) }
    var background by remember { mutableStateOf(SessionPrefs.backgroundStop(context)) }
    var backgroundGrace by remember { mutableIntStateOf(SessionPrefs.backgroundStopGraceSeconds(context)) }
    var startup by remember { mutableStateOf(SessionPrefs.steamStartupSound(context)) }
    var navSounds by remember { mutableStateOf(SessionPrefs.steamNavSounds(context)) }

    SettingsGroup(stringResource(R.string.power_group)) {
        ToggleRow(
            host, "battery-saver",
            stringResource(R.string.battery_saver_toggle),
            stringResource(R.string.battery_saver_hint),
            checked = battery,
        ) { on ->
            battery = on
            SessionPrefs.setBatterySaver(context, on)
            A11yCues.play(context, if (on) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
        }
        if (battery) {
            ChoiceRow(
                host, "battery-grace",
                stringResource(R.string.battery_grace),
                stringResource(R.string.battery_grace_hint),
                options = listOf(
                    0 to stringResource(R.string.battery_grace_immediately),
                    1 to stringResource(R.string.battery_grace_1),
                    5 to stringResource(R.string.battery_grace_5),
                    10 to stringResource(R.string.battery_grace_10),
                ),
                selected = grace,
            ) { v ->
                grace = v
                SessionPrefs.setBatterySaverGraceMinutes(context, v)
            }
        }
        ToggleRow(
            host, "background-stop",
            stringResource(R.string.background_stop_toggle),
            stringResource(R.string.background_stop_hint),
            checked = background,
        ) { on ->
            background = on
            SessionPrefs.setBackgroundStop(context, on)
            A11yCues.play(context, if (on) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
        }
        if (background) {
            ChoiceRow(
                host, "background-grace",
                stringResource(R.string.background_grace),
                stringResource(R.string.background_grace_hint),
                options = listOf(
                    0 to stringResource(R.string.battery_grace_immediately),
                    30 to stringResource(R.string.background_grace_30s),
                    60 to stringResource(R.string.battery_grace_1),
                    300 to stringResource(R.string.battery_grace_5),
                ),
                selected = backgroundGrace,
            ) { v ->
                backgroundGrace = v
                SessionPrefs.setBackgroundStopGraceSeconds(context, v)
            }
        }
        ToggleRow(
            host, "steam-startup-sound",
            stringResource(R.string.startup_sound_toggle),
            stringResource(R.string.startup_sound_hint),
            checked = startup,
        ) { on ->
            startup = on
            SessionPrefs.setSteamStartupSound(context, on)
            A11yCues.play(context, if (on) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
        }
        ToggleRow(
            host, "steam-nav-sounds",
            stringResource(R.string.nav_sounds_toggle),
            stringResource(R.string.nav_sounds_hint),
            checked = navSounds,
        ) { on ->
            navSounds = on
            SessionPrefs.setSteamNavSounds(context, on)
            com.droiddeck.launcher.a11y.PadSoundCues.setEnabled(on)
            A11yCues.play(context, if (on) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
        }
    }
}

/**
 * Shown once after the battery saver stopped a running session while the screen was off. The text
 * is an assertive live region so a screen reader announces it as soon as the launcher opens.
 */
@Composable
internal fun BatterySaverStoppedBanner(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var show by remember { mutableStateOf(SessionPrefs.batterySaverStoppedPending(context)) }
    LaunchedEffect(Unit) {
        if (show) {
            SessionPrefs.setBatterySaverStoppedPending(context, false)
            kotlinx.coroutines.delay(8_000)
            show = false
        }
    }
    if (!show) return
    Box(modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.TopCenter) {
        val pal = LocalPalette.current
        Text(
            stringResource(R.string.battery_saver_stopped_notice),
            color = pal.onBackground,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(pal.surfaceVariant)
                .border(1.dp, pal.signal.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive },
        )
    }
}

/**
 * A single attribution line as required by GPL-3.0, shown in the app's own Settings. Future Magic
 * Deck is a fork of DroidDeck; this is the one place the original name is kept for users to read.
 */
@Composable
internal fun AboutSettingsGroup() {
    SettingsGroup(stringResource(R.string.about_group)) {
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            BrandLogoImage(96.dp, contentDescription = stringResource(R.string.about_logo_desc))
        }
        SettingsRow(stringResource(R.string.about_version, com.droiddeck.launcher.BuildConfig.VERSION_NAME), stringResource(R.string.about_attribution)) {}
    }
}
