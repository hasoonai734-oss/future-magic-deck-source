package com.droiddeck.launcher.core

import android.content.Context
import java.io.File

/** JNI entry points of libfmd_core.so (native/fmd-core). Use [FmdCore], which falls back to Kotlin. */
internal object FmdCoreNative {
    @JvmStatic external fun abiVersion(): Int
    @JvmStatic external fun manifest(text: CharArray): CharArray?
    @JvmStatic external fun compatToolName(text: CharArray): CharArray?
    @JvmStatic external fun compatMappings(text: CharArray): CharArray?
    @JvmStatic external fun requireToolAppId(text: CharArray): Long
    @JvmStatic external fun installDirOk(name: CharArray): Int
    @JvmStatic external fun prefetchParse(line: CharArray): Long
    @JvmStatic external fun focusClean(text: CharArray): CharArray?
    @JvmStatic external fun focusIsCode(text: CharArray): Int
    @JvmStatic external fun panicProbe(text: CharArray): Long
}

/**
 * Future Magic Deck Test 18: the Steam text parsers and the screen-reader text cleaning run in Rust
 * (libfmd_core.so) when it loads. Every function here returns null when Rust is off, did not load, or failed on
 * this input; the caller then runs its own Kotlin code, which stays the reference implementation.
 *
 * Hidden switch to force the Kotlin path: the app preference `fmd_core / force_kotlin`, or an empty file
 * `fmd-core-kotlin` in the app's external files folder (Android/data/com.futuremagic.deck/files), or the JVM
 * property `fmd.core.kotlin=true`. Unit tests point `fmd.core.lib` at a host build of the library.
 */
object FmdCore {
    private const val TAG = "FmdCore"
    const val ABI_VERSION = 1
    const val PREFS = "fmd_core"
    const val KEY_FORCE_KOTLIN = "force_kotlin"
    const val FLAG_FILE = "fmd-core-kotlin"

    /** Set from the hidden setting at app start, or by tests. */
    @Volatile var forceKotlin: Boolean = System.getProperty("fmd.core.kotlin") == "true"

    @Volatile private var failureLogged = false
    @Volatile var loadError: String? = null
        private set

    private val loaded: Boolean by lazy {
        val result = runCatching {
            val path = System.getProperty("fmd.core.lib")
            if (!path.isNullOrEmpty()) System.load(path) else System.loadLibrary("fmd_core")
            val abi = FmdCoreNative.abiVersion()
            check(abi == ABI_VERSION) { "libfmd_core ABI $abi, app expects $ABI_VERSION" }
        }
        result.exceptionOrNull()?.let { e ->
            loadError = "${e.javaClass.simpleName}: ${e.message}"
            logOnce("libfmd_core unavailable, using the Kotlin parsers ($loadError)")
        }
        result.isSuccess
    }

    /** Reads the hidden switch; call once from Application.onCreate. */
    fun init(context: Context) {
        val pref = runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FORCE_KOTLIN, false) }
            .getOrDefault(false)
        val flag = runCatching { context.getExternalFilesDir(null)?.let { File(it, FLAG_FILE).exists() } == true }.getOrDefault(false)
        if (pref || flag) forceKotlin = true
    }

    /** True when calls go to Rust. */
    val active: Boolean get() = !forceKotlin && loaded

    private fun logOnce(message: String) {
        if (failureLogged) return
        failureLogged = true
        runCatching { android.util.Log.w(TAG, message) }
        if (System.getProperty("fmd.core.lib") != null) System.err.println("$TAG: $message")
    }

    private inline fun <T> call(block: () -> T?): T? {
        if (!active) return null
        return try {
            block()
        } catch (e: Throwable) {
            if (e is VirtualMachineError && e !is StackOverflowError) throw e
            logOnce("libfmd_core call failed, using Kotlin (${e.javaClass.simpleName})")
            null
        }
    }

    /** Splits the tagged field encoding of jni_api.rs. Null when malformed. */
    internal fun fields(data: CharArray): List<String?>? {
        val out = ArrayList<String?>()
        var i = 0
        while (i < data.size) {
            if (i + 3 > data.size) return null
            val tag = data[i].code
            val len = (data[i + 1].code shl 16) or data[i + 2].code
            i += 3
            when (tag) {
                0 -> out += null
                1 -> {
                    if (len < 0 || i + len > data.size) return null
                    out += String(data, i, len)
                    i += len
                }
                else -> return null
            }
        }
        return out
    }

    class Manifest(
        val appId: Int?, val name: String, val installDir: String?,
        val installed: Boolean, val lastPlayed: Long, val sizeOnDisk: Long?,
    )

    fun manifest(text: String): Manifest? = call {
        val f = FmdCoreNative.manifest(text.toCharArray())?.let(::fields)?.takeIf { it.size == 6 } ?: return@call null
        Manifest(f[0]?.toInt(), f[1].orEmpty(), f[2], f[3] == "1", f[4]?.toLong() ?: 0L, f[5]?.toLong())
    }

    /** Some(name) or Some(null) for "no name"; null when Rust is not used. */
    fun compatToolName(text: String): Result<String?>? = call {
        val f = FmdCoreNative.compatToolName(text.toCharArray())?.let(::fields)?.takeIf { it.size == 1 } ?: return@call null
        Result.success(f[0])
    }

    fun compatMappings(text: String): List<Pair<String, String>>? = call {
        val f = FmdCoreNative.compatMappings(text.toCharArray())?.let(::fields)?.takeIf { it.size % 2 == 0 } ?: return@call null
        f.chunked(2).map { (id, name) -> id.orEmpty() to name.orEmpty() }
    }

    /** Result.success(id or null), or null when Rust is not used. */
    fun requireToolAppId(text: String): Result<Int?>? = call {
        when (val v = FmdCoreNative.requireToolAppId(text.toCharArray())) {
            -1L -> Result.success(null)
            in 0..Int.MAX_VALUE.toLong() -> Result.success(v.toInt())
            else -> null
        }
    }

    fun installDirOk(name: String): Boolean? = call {
        when (FmdCoreNative.installDirOk(name.toCharArray())) { 1 -> true; 0 -> false; else -> null }
    }

    /** Result.success(percent to total or null), or null when Rust is not used. */
    fun prefetchParse(line: String): Result<Pair<Int, Int>?>? = call {
        when (val v = FmdCoreNative.prefetchParse(line.toCharArray())) {
            -1L -> Result.success(null)
            -2L -> null
            else -> Result.success((v ushr 32).toInt() to (v and 0xFFFFFFFFL).toInt())
        }
    }

    fun focusClean(text: String): String? = call { FmdCoreNative.focusClean(text.toCharArray())?.let { String(it) } }

    fun focusIsCode(text: String): Boolean? = call {
        when (FmdCoreNative.focusIsCode(text.toCharArray())) { 1 -> true; 0 -> false; else -> null }
    }

    /** Test hook: true when a Rust panic came back as the failure value instead of crashing. */
    internal fun panicIsContained(): Boolean = active && FmdCoreNative.panicProbe(charArrayOf('x')) == -2L
}
