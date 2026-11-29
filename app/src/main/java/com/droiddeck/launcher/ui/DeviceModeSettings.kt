package com.droiddeck.launcher.ui

import android.system.Os
import android.system.OsConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.a11y.A11yCues
import com.droiddeck.launcher.gpu.DeviceMode
import com.droiddeck.launcher.gpu.DeviceModeProbe
import com.droiddeck.launcher.gpu.TensorMitigations
import com.droiddeck.launcher.session.SessionPrefs

/**
 * Future Magic Deck Test 13: Settings → Device mode. Snapdragon is the default; Tensor is an opt-in experimental
 * profile for Google Pixel phones. The probe only suggests; the app never switches by itself.
 */
@Composable
internal fun DeviceModeSettingsGroup() {
    val context = LocalContext.current
    val host = rememberMenuHost()
    var mode by remember { mutableStateOf(SessionPrefs.deviceMode(context)) }
    val probe = remember { DeviceModeProbe.fromDevice() }
    val pageSize = remember { runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(0L) }
    SettingsGroup(stringResource(R.string.device_mode_group)) {
        ChoiceRow(
            host, "device-mode", stringResource(R.string.device_mode_title), stringResource(R.string.device_mode_hint),
            listOf(DeviceMode.SNAPDRAGON to stringResource(R.string.device_mode_snapdragon), DeviceMode.TENSOR to stringResource(R.string.device_mode_tensor)),
            mode,
        ) { v ->
            mode = v
            SessionPrefs.setDeviceMode(context, v)
            // Turnip has no physical device on Tensor; a Turnip pick would only make Steam exit.
            if (v == DeviceMode.TENSOR && TensorMitigations.isTurnipKey(SessionPrefs.androidDriver(context))) SessionPrefs.setAndroidDriver(context, "")
            A11yCues.play(context, if (v == DeviceMode.TENSOR) A11yCues.Cue.TOGGLE_ON else A11yCues.Cue.TOGGLE_OFF)
        }
        if (mode == DeviceMode.TENSOR) {
            Notice(stringResource(R.string.device_mode_tensor_note), "device-mode-tensor-note", assertive = true)
            if (TensorMitigations.isPowerVr(probe.generation)) Notice(stringResource(R.string.device_mode_tensor_pvr_note), "device-mode-tensor-pvr-note")
            // Test 20: a Pixel 10/11 still on a driver without graphics pipeline library / robustness2 (gpuinfo #41603).
            if (TensorMitigations.isPowerVr(probe.generation)) {
                val driver = remember { com.droiddeck.launcher.gpu.VulkanInfo.cachedOrNull()?.get("driver_version").orEmpty() }
                if (TensorMitigations.pvrDriverOutdated(driver)) {
                    Notice(stringResource(R.string.device_mode_pvr_old_driver, driver), "device-mode-pvr-old-driver")
                }
            }
            when (TensorMitigations.pageSizeCheck(pageSize)) {
                TensorMitigations.PageSizeCheck.WARN_16K -> Notice(stringResource(R.string.device_mode_page_16k), "device-mode-page-size")
                TensorMitigations.PageSizeCheck.OK_4K -> Notice(stringResource(R.string.device_mode_page_4k), "device-mode-page-size")
                TensorMitigations.PageSizeCheck.UNKNOWN -> Unit
            }
        }
        if (probe.recommended == DeviceMode.TENSOR && mode == DeviceMode.SNAPDRAGON) {
            Notice(stringResource(R.string.device_mode_recommend_tensor), "device-mode-recommendation")
        }
        if (probe.recommended == DeviceMode.SNAPDRAGON && mode == DeviceMode.TENSOR) {
            Notice(stringResource(R.string.device_mode_recommend_snapdragon), "device-mode-recommendation")
        }
    }
}

@Composable
private fun Notice(text: String, tag: String, assertive: Boolean = false) {
    val pal = LocalPalette.current
    val shape = RoundedCornerShape(10.dp)
    Text(
        text,
        color = pal.onBackground,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp).clip(shape).background(pal.surfaceVariant)
            .border(1.dp, pal.signal.copy(alpha = 0.6f), shape).padding(horizontal = 14.dp, vertical = 10.dp).testTag(tag)
            .semantics { if (assertive) liveRegion = LiveRegionMode.Assertive },
    )
}
