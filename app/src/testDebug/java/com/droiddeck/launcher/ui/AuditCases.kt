package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.droiddeck.launcher.session.LoadingState
import com.droiddeck.launcher.session.UsbLink

/** Screens shared with upstream DroidDeck that the visual audit draws on top of [previewCases]. */
internal val sharedAuditCases: List<PreviewCase> = listOf(
    PreviewCase("loading") {
        PreviewHost {
            LoadingOverlay(step = "", percent = 42, elapsed = "0:12", hint = "", ended = false,
                topic = LoadingState.Topic.STEAM_STARTING, readable = false, onCancel = {})
        }
    },
    PreviewCase("loading-failed") {
        PreviewHost {
            LoadingOverlay(step = "", percent = -1, elapsed = "1:02", hint = "", ended = true,
                topic = LoadingState.Topic.STEAM, readable = false,
                onRetry = {}, onRepair = {}, onShareLogs = {}, onClose = {})
        }
    },
    PreviewCase("slow-usb-dialog") {
        PreviewHost { SlowUsbDialog(UsbLink.SlowDrive("k", "SanDisk Ultra Fit", 480.0, null), false, {}, {}) }
    },
)

@Composable
internal fun ScrollHost(content: @Composable () -> Unit) = PreviewHost {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { content() }
}
