package com.droiddeck.launcher.storage

import java.io.File

/** Walks Steam libraries and compatibilitytools.d into the shape [CompatToolPrune] decides on. */
object CompatToolInventory {

    fun scan(
        steamRoots: List<File>,
        mappings: Map<String, String> = emptyMap(),
        runningAppIds: Set<String> = emptySet(),
        x64Roots: Set<File> = emptySet(),
        // FileOps.totalSize skips links: a tool folder's dosdevices/z: -> / must not be counted (or walked) as the tool.
        measure: (File) -> Long = { dir -> com.droiddeck.launcher.files.FileOps.totalSize(dir) },
    ): List<CompatToolPrune.Tool> {
        val tools = ArrayList<CompatToolPrune.Tool>()
        for (root in steamRoots.distinctBy { it.canonicalPath }) {
            val x64 = root in x64Roots || root.path.contains("droiddeck-x64")
            val apps = File(root, "steamapps")
            val names = apps.list() ?: emptyArray()
            for (name in names.sorted()) {
                if (!name.startsWith("appmanifest_") || !name.endsWith(".acf")) continue
                val file = File(apps, name)
                val text = runCatching { file.readText() }.getOrNull() ?: continue
                val manifest = SteamStorage.parseManifest(file, text) ?: continue
                if (!SteamStorage.isTool(manifest)) continue
                val dirName = manifest.installDir ?: continue
                // Test 17: installdir comes from a file anything in the guest can write; it must name one folder
                // under steamapps/common, or removal and the old-tool cleanup could delete outside it.
                val dir = safeCommonDir(apps, dirName) ?: continue
                val dirs = listOf(dir).filter { it.exists() }
                val family = CompatToolPrune.familyOf(dirName.ifBlank { manifest.name }, manifest.appId, customDir = false)
                if (family == CompatToolPrune.Family.OTHER && CompatToolPrune.KNOWN[manifest.appId] == null) continue
                val known = CompatToolPrune.KNOWN[manifest.appId]
                val display = manifest.name.ifBlank { known?.display ?: dirName }
                val require = dirs.firstNotNullOfOrNull { CompatToolPrune.readRequireToolAppId(it) }
                    ?: CompatToolPrune.impliedRequireToolAppId(display, manifest.appId, family)
                val size = SteamStorage.sizeOnDisk(text)
                    ?: dirs.sumOf(measure)
                val aliases = CompatToolPrune.aliases(display, dirName, manifest.appId)
                val mappedDefault = mappings["0"] != null && aliases.any { it.equals(mappings["0"], ignoreCase = true) }
                val games = mappings.filter { (app, tool) -> app != "0" && aliases.any { it.equals(tool, ignoreCase = true) } }.keys
                tools.add(
                    CompatToolPrune.Tool(
                        key = if (x64) "x64:app:${manifest.appId}" else "app:${manifest.appId}",
                        name = display,
                        appId = manifest.appId,
                        family = if (family == CompatToolPrune.Family.OTHER) known?.family ?: family else family,
                        kind = CompatToolPrune.kindOf(if (family == CompatToolPrune.Family.OTHER) known?.family ?: family else family),
                        version = CompatToolPrune.parseVersion(display, manifest.appId),
                        sizeBytes = size,
                        requireToolAppId = require,
                        mappedDefault = mappedDefault,
                        mappedGames = games,
                        usedByRunning = CompatToolPrune.usedByRunning(display, dirName, manifest.appId, mappings, runningAppIds),
                        shippedArmOrCustom = CompatToolPrune.shippedArmOrCustom(display, manifest.appId, false),
                        x64Client = x64,
                        dirs = dirs,
                        manifests = listOf(file),
                    ),
                )
            }
            val extras = File(root, "compatibilitytools.d")
            extras.listFiles()?.sortedBy { it.name }?.forEach { dir ->
                if (!dir.isDirectory || dir.name.startsWith(".") || dir.name.startsWith("droiddeck-") ||
                    dir.name.startsWith("bannerlator-")) return@forEach
                if (!File(dir, "toolmanifest.vdf").isFile && !File(dir, "toolmanifest.toml").isFile) return@forEach
                val name = runCatching { SteamStorage.compatToolName(File(dir, "compatibilitytool.vdf").readText()) }
                    .getOrNull() ?: dir.name
                val family = CompatToolPrune.familyOf(name, null, customDir = true)
                val require = CompatToolPrune.readRequireToolAppId(dir)
                    ?: CompatToolPrune.impliedRequireToolAppId(name, null, family)
                val aliases = CompatToolPrune.aliases(name, dir.name, null)
                val mappedDefault = mappings["0"] != null && aliases.any { it.equals(mappings["0"], ignoreCase = true) }
                val games = mappings.filter { (app, tool) -> app != "0" && aliases.any { it.equals(tool, ignoreCase = true) } }.keys
                tools.add(
                    CompatToolPrune.Tool(
                        key = "dir:${dir.name}",
                        name = name,
                        appId = null,
                        family = family,
                        kind = CompatToolPrune.kindOf(family),
                        version = CompatToolPrune.parseVersion(name, null),
                        sizeBytes = measure(dir),
                        requireToolAppId = require,
                        mappedDefault = mappedDefault,
                        mappedGames = games,
                        usedByRunning = CompatToolPrune.usedByRunning(name, dir.name, null, mappings, runningAppIds),
                        shippedArmOrCustom = CompatToolPrune.shippedArmOrCustom(name, null, true),
                        x64Client = x64,
                        dirs = listOf(dir),
                    ),
                )
            }
        }
        return tools
    }

    /** steamapps/common/<name> when [name] is one plain folder name that stays inside common, else null. */
    internal fun safeCommonDir(apps: File, name: String): File? {
        if (!(com.droiddeck.launcher.core.FmdCore.installDirOk(name) ?: installDirOkKotlin(name))) return null
        val common = File(apps, "common")
        val dir = File(common, name)
        val inside = runCatching { dir.canonicalFile.parentFile == common.canonicalFile }.getOrDefault(false)
        return dir.takeIf { inside || !dir.exists() }
    }

    /** The lexical half of [safeCommonDir] (Test 18: Rust when loaded). */
    internal fun installDirOkKotlin(name: String): Boolean =
        !(name.isBlank() || name == "." || name == ".." || name.contains('/') || name.contains('\\') || name.contains('\u0000'))
}
