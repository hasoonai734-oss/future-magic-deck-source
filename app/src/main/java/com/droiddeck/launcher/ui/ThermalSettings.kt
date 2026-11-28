package com.droiddeck.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.droiddeck.launcher.R
import com.droiddeck.launcher.a11y.A11yCues
import com.droiddeck.launcher.session.SessionPrefs

/** Future Magic Deck: Heat & battery — Steam menu frame rate, Power saving and Smart thermal (40/37 °C). */
@Composable
internal fun ThermalSettingsGroup() {
    val context = LocalContext.current
    val host = rememberMenuHost()
    var menuFps by remember { mutableIntStateOf(SessionPrefs.steamUiFpsCap(context)) }
    var powerSaving by remember { mutableStateOf(SessionPrefs.powerSaving(context)) }
    var smart by remember { mutableStateOf(SessionPrefs.smartThermal(context)) }

    SettingsGroup(stringResource(R.string.thermal_group)) {
        ChoiceRow(
            host, "steam-menu-fps",
            stringResource(R.string.steam_menu_fps),
            stringResource(R.string.steam_menu_fps_hint),
            options = listOf(
                60 to stringResource(R.string.steam_menu_fps_60),
                30 to stringResource(R.string.steam_menu_fps_30),
                0 to stringResource(R.string.steam_menu_fps_off),
            ),
            selected = menuFps,
        ) { v ->
            menuFps = v
            SessionPrefs.setSteamUiFpsCap(context, v)
        }
        ToggleRow(host, "power-saving", stringResource(R.string.power_saving_toggle), stringResource(R.string.power_saving_hint), checked = powerSaving) { on ->
            powerSaving = on
            SessionPrefs.setPowerSaving(context, on)
            A11yCues.play(context, if (on) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
        }
        ToggleRow(host, "smart-thermal", stringResource(R.string.smart_thermal_toggle), stringResource(R.string.smart_thermal_hint), checked = smart) { on ->
            smart = on
            SessionPrefs.setSmartThermal(context, on)
            A11yCues.play(context, if (on) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
        }
    }
}
