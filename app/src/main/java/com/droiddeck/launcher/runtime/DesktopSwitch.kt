package com.droiddeck.launcher.runtime

import android.content.Context

/**
 * Future Magic Deck Test 14: Switch to Desktop. Steam's power menu (steamos-session-select) or the
 * Settings button opens the KDE Plasma desktop; when the desktop pack is not installed the player is
 * asked first, with the download size, instead of a silent multi-gigabyte download.
 */
object DesktopSwitch {
    /** True when the desktop must be downloaded and the player has not agreed yet. A repair never asks. */
    fun needsPrompt(needDesktop: Boolean, repair: Boolean, confirmed: Boolean): Boolean =
        needDesktop && !repair && !confirmed

    /** The desktop pack's download size in bytes, or 0 when the catalog does not say. */
    fun downloadBytes(context: Context): Long =
        runCatching { DesktopCatalog.desktopEntry(context).size }.getOrDefault(0L).coerceAtLeast(0L)
}
