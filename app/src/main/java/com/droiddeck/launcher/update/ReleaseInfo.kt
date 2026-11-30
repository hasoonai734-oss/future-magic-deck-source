package com.droiddeck.launcher.update

import com.droiddeck.launcher.BuildConfig

/**
 * Stable vs test builds. A stable Future Magic Deck version name is plain numbers ("0.1", "0.2.1");
 * test builds carry a suffix ("0.1-test24"). Stable builds draw no build-label watermark and hide
 * updater channels the catalog does not offer. Future Magic Deck, GPL-3.0 (DroidDeck fork).
 */
object ReleaseInfo {
    private val STABLE_NAME = Regex("^v?\\d+(\\.\\d+)*$")

    fun isStableName(versionName: String): Boolean = STABLE_NAME.matches(versionName.trim())

    val stable: Boolean get() = isStableName(BuildConfig.VERSION_NAME) && BuildConfig.PR_NUMBER <= 0
}
