package com.droiddeck.launcher.runtime

import android.util.Log
import java.io.File
import java.nio.file.Files

/**
 * Future Magic Deck: one-time trim of the Linux rootfs (about 1 GB) — locales and translations other than
 * English and Arabic, documentation, man pages, and eSpeak voices for other languages. Fonts, Orca, eSpeak
 * and speech-dispatcher are never touched, and nothing outside [root] is followed. Runs once per [VERSION].
 */
object RootfsPrune {
    const val VERSION = 1
    const val MARKER = "usr/share/droiddeck/prune-version"
    private const val TAG = "RootfsPrune"
    private val KEPT_LOCALES = setOf("C", "C.UTF-8", "C.utf8", "C.utf-8", "POSIX", "en_US", "ar_AE")
    private val EMPTIED = listOf("usr/share/doc", "usr/share/man", "usr/share/info", "usr/share/gtk-doc")

    /** Returns true when something was pruned (false when already done or [root] is missing). */
    fun apply(root: File): Boolean {
        if (!root.isDirectory) return false
        val marker = File(root, MARKER)
        if (marker.isFile && marker.readText().trim() == VERSION.toString()) return false
        pruneChildren(File(root, "usr/lib/locale"), ::keptLocale)
        deleteSafely(File(root, "usr/lib/locale/locale-archive"), root)
        pruneChildren(File(root, "usr/share/i18n/locales"), ::keptLocale)
        pruneChildren(File(root, "usr/share/locale-langpack"), ::keptLocale)
        pruneChildren(File(root, "usr/share/locale"), ::keptLang)
        for (path in EMPTIED) {
            deleteSafely(File(root, path), root)
            File(root, path).mkdirs()
        }
        pruneEspeak(File(root, "usr/share/espeak-ng-data"), root)
        pruneEspeak(File(root, "usr/share/espeak-data"), root)
        File(root, "usr/lib").takeIf { it.isDirectory && !isSymlink(it) }?.listFiles()?.forEach { arch ->
            pruneEspeak(File(arch, "espeak-ng-data"), root)
            pruneEspeak(File(arch, "espeak-data"), root)
        }
        if (!marker.parentFile!!.isDirectory) check(marker.parentFile!!.mkdirs()) { "Could not create prune marker directory" }
        marker.writeText("$VERSION\n")
        Log.i(TAG, "pruned rootfs to version $VERSION under ${root.name}")
        return true
    }

    internal fun keptLocale(name: String): Boolean =
        name in KEPT_LOCALES || name.startsWith("en_US.") || name.startsWith("ar_AE.")

    internal fun keptLang(name: String): Boolean =
        name == "ar" || name == "en" || listOf("ar_", "en_", "ar.", "en.", "ar-", "en-").any { name.startsWith(it) }

    private fun pruneEspeak(base: File, root: File) {
        if (!base.isDirectory || isSymlink(base)) return
        val voices = File(base, "voices")
        if (voices.isDirectory && !isSymlink(voices)) {
            pruneChildren(voices) { it == "!v" || it == "mbrola" || keptLang(it) }
            File(voices, "!v").takeIf { it.isDirectory && !isSymlink(it) }?.let { pruneChildren(it, ::keptLang) }
            File(voices, "mbrola").takeIf { it.isDirectory && !isSymlink(it) }?.let { pruneChildren(it, ::keptLang) }
        }
        File(base, "lang").takeIf { it.isDirectory && !isSymlink(it) }?.let { pruneChildren(it, ::keptLang) }
        base.listFiles()?.forEach { file ->
            if (file.name.endsWith("_dict") && !keptLang(file.name.removeSuffix("_dict"))) deleteSafely(file, root)
        }
    }

    private fun pruneChildren(dir: File, keep: (String) -> Boolean) {
        if (!dir.isDirectory || isSymlink(dir)) return
        dir.listFiles()?.forEach { if (!keep(it.name)) deleteSafely(it, dir) }
    }

    private fun deleteSafely(file: File, root: File) {
        if (!file.exists() && !isSymlink(file)) return
        val rootPath = runCatching { root.canonicalFile.path }.getOrElse { root.absolutePath }
        // A symlink itself is removed, never followed, so check where the link lives, not its target.
        val path = if (isSymlink(file)) runCatching { File(file.parentFile!!.canonicalFile, file.name).path }.getOrElse { file.absolutePath }
        else runCatching { file.canonicalFile.path }.getOrElse { file.absolutePath }
        if (path != rootPath && !path.startsWith(rootPath + File.separator)) return
        if (protectedPath(path)) return
        when {
            isSymlink(file) -> file.delete()
            file.isDirectory -> file.deleteRecursively()
            else -> file.delete()
        }
    }

    private fun protectedPath(path: String): Boolean {
        val p = path.replace('\\', '/')
        return "/usr/share/fonts/" in p || "/usr/local/share/fonts/" in p || "/usr/share/orca/" in p ||
            "/dist-packages/orca/" in p || p.endsWith("/usr/bin/orca") || p.endsWith("/usr/bin/espeak-ng") ||
            p.endsWith("/usr/bin/espeak") || p.endsWith("/usr/bin/speech-dispatcher") || "/speech-dispatcher/" in p
    }

    private fun isSymlink(file: File): Boolean = runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
}
