package com.droiddeck.launcher.runtime

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Future Magic Deck: Box64 as a fallback x86-64 emulator next to FEX. Uses a box64 already in the rootfs or
 * the user's component folder; otherwise stages the bundled pack (if this build ships one) where
 * `droiddeck-box64-install` unpacks it on first use.
 */
object Box64Component {
    const val ASSET = "packs/box64.tar.zst"
    const val GUEST_BIN = "root/.local/share/droiddeck-components/box64/box64"
    const val GUEST_PACK = "usr/share/droiddeck/components/box64.tar.zst"
    private const val TAG = "Box64Component"

    /** The installed box64 binary, the staged pack, or null when neither exists and no pack is bundled. */
    fun ensure(context: Context, root: File = LinuxRuntime.rootDir(context)): File? {
        listOf(File(root, "usr/local/bin/box64"), File(root, "usr/bin/box64"), File(root, GUEST_BIN))
            .firstOrNull { it.isFile && it.canExecute() }?.let { return it }
        val pack = File(root, GUEST_PACK)
        if (pack.isFile && pack.length() > 0) return pack
        if (!packAvailable(context)) return null
        pack.parentFile!!.mkdirs()
        val tmp = File(pack.parentFile, pack.name + ".tmp")
        context.assets.open(ASSET).use { input -> tmp.outputStream().use { input.copyTo(it) } }
        check(tmp.renameTo(pack) || (pack.isFile && tmp.delete())) { "Could not stage the Box64 pack" }
        Log.i(TAG, "staged Box64 pack at ${pack.path}")
        return pack
    }

    fun packAvailable(context: Context): Boolean = runCatching { context.assets.open(ASSET).close(); true }.getOrDefault(false)
}
