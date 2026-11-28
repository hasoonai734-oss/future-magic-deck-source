package com.droiddeck.launcher.session

/**
 * Future Magic Deck: frame caps that keep the phone cool. Each source gives a cap (0 = none) and the lowest
 * one wins: Steam's own menus (Big Picture, app 769 or nothing focused) at the chosen menu rate, Android's
 * thermal status (moderate 60, severe 30), Power saving (30) and the Smart thermal controller.
 */
object ThermalPolicy {
    const val STATUS_NONE = 0
    const val STATUS_LIGHT = 1
    const val STATUS_MODERATE = 2
    const val STATUS_SEVERE = 3
    const val STATUS_MODERATE_FPS = 60
    const val STATUS_SEVERE_FPS = 30
    const val POWER_SAVING_FPS = 30
    const val STEAM_UI_FPS_DEFAULT = 60
    val STEAM_UI_FPS_CHOICES = listOf(0, 30, 60)
    private const val BIG_PICTURE_APP = 769L

    fun steamUiFocused(focusedApp: Long?): Boolean = focusedApp == null || focusedApp <= 0 || focusedApp == BIG_PICTURE_APP

    fun statusCap(status: Int): Int = when {
        status >= STATUS_SEVERE -> STATUS_SEVERE_FPS
        status >= STATUS_MODERATE -> STATUS_MODERATE_FPS
        else -> 0
    }

    fun combine(vararg caps: Int): Int = caps.filter { it > 0 }.minOrNull() ?: 0

    /** [tensorCap] is Tensor mode's game cap (Test 13); it never changes the saved Power saving / Smart thermal switches. */
    fun extraCap(steamUiFocused: Boolean, steamUiFps: Int, thermalStatus: Int, powerSaving: Boolean, smartCap: Int, tensorCap: Int = 0): Int =
        combine(if (steamUiFocused) steamUiFps else 0, statusCap(thermalStatus), if (powerSaving) POWER_SAVING_FPS else 0, smartCap, tensorCap)

    /** GPU boost only while nothing is holding the phone back. */
    fun boostAllowed(steamUiFocused: Boolean, thermalStatus: Int, powerSaving: Boolean, smartLevel: Int): Boolean =
        !steamUiFocused && !powerSaving && smartLevel == 0 && thermalStatus < STATUS_MODERATE

    /** The largest whole divisor of the refresh rate at or under [target], so frames are paced evenly. */
    fun evenShare(refreshHz: Float, target: Int): Int {
        if (target <= 0 || refreshHz <= 1f) return 0
        val limit = target + 0.5f
        if (refreshHz <= limit) return 0
        var divisor = 2
        while (true) {
            val share = refreshHz / divisor
            if (share <= limit) return (share + 0.01f).toInt().coerceAtLeast(1)
            divisor++
        }
    }

    fun pacingLimit(ownLimit: Int, extraCap: Int, refreshHz: Float): Int {
        if (extraCap <= 0) return ownLimit
        val share = evenShare(refreshHz, extraCap)
        if (share <= 0) return ownLimit
        return if (ownLimit > 0) minOf(ownLimit, share) else share
    }
}
