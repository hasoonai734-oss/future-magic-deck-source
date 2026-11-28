package com.droiddeck.launcher.ui

import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.SessionActivity
import com.droiddeck.launcher.a11y.A11yCues
import com.droiddeck.launcher.gpu.DeviceMode
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.session.SessionService

/**
 * Future Magic Deck Test 14: Settings → Overview → Steam Gaming Mode (off by default) and Switch to Desktop.
 */
@Composable
internal fun GamingModeSettingsGroup() {
    val context = LocalContext.current
    val host = rememberMenuHost()
    var on by remember { mutableStateOf(SessionPrefs.steamGamingMode(context)) }
    val tensor = remember(on) { SessionPrefs.deviceMode(context) == DeviceMode.TENSOR }
    SettingsGroup(stringResource(R.string.gaming_mode_group)) {
        ToggleRow(host, "steam-gaming-mode", stringResource(R.string.gaming_mode_title), stringResource(R.string.gaming_mode_hint), on) {
            on = it
            SessionPrefs.setSteamGamingMode(context, it)
            A11yCues.play(context, if (it) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
        }
        if (on) {
            Text(
                stringResource(R.string.gaming_mode_limits),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp).testTag("gaming-mode-limits"),
            )
            if (tensor) {
                Text(
                    stringResource(R.string.gaming_mode_tensor_note),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).testTag("gaming-mode-tensor-note"),
                )
            }
        }
        ActionRow(
            stringResource(R.string.desktop_switch_title), stringResource(R.string.desktop_switch_hint),
            stringResource(R.string.desktop_switch_button),
            onClick = {
                context.startActivity(
                    Intent(context, SessionActivity::class.java)
                        .putExtra(SessionService.EXTRA_MODE, SessionService.MODE_DESKTOP)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            },
            modifier = Modifier.testTag("desktop-switch"),
        )
    }
}
