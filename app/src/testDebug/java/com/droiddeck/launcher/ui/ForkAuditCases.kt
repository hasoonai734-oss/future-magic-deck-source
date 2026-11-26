package com.droiddeck.launcher.ui

/** Future Magic Deck's own screens (absent upstream). */
internal val forkAuditCases: List<PreviewCase> = listOf(
    PreviewCase("fmd-screen-reader") { ScrollHost { ScreenReaderSettingsGroup() } },
    PreviewCase("fmd-power-startup") { ScrollHost { PowerStartupSettingsGroup() } },
    PreviewCase("fmd-about") { ScrollHost { AboutSettingsGroup() } },
    PreviewCase("fmd-battery-banner") {
        val ctx = androidx.compose.ui.platform.LocalContext.current
        com.droiddeck.launcher.session.SessionPrefs.setBatterySaverStoppedPending(ctx, true)
        PreviewHost { BatterySaverStoppedBanner() }
    },
    PreviewCase("fmd-steam-signin") { PreviewHost { SteamSignInDialog(onClose = {}) } },
)
