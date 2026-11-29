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
    // Test 22, batch K1 (ABI 2)
    @JvmStatic external fun elfSeccompPatch(data: ByteArray): Int
    @JvmStatic external fun elfRunpath(path: CharArray): CharArray?
    @JvmStatic external fun peVersionInfo(path: CharArray): CharArray?
    @JvmStatic external fun protoParse(data: ByteArray): ByteArray?

    // Test 22, batch K2 (ABI 3)
    @JvmStatic external fun deviceProbe(parts: CharArray): Int
    @JvmStatic external fun compareVersions(pair: CharArray): Int
    @JvmStatic external fun isTurnipKey(key: CharArray): Int
    @JvmStatic external fun mergeDxvk(pair: CharArray): CharArray?
    @JvmStatic external fun littleCoreCount(generation: Int, cpu: Int): Int
    @JvmStatic external fun thermalUpdate(state: LongArray, longs: LongArray, floats: FloatArray, flags: Int, now: Long, status: Int): Int
    @JvmStatic external fun batteryCelsius(tenths: Int): Float
    @JvmStatic external fun toMicroamps(raw: Long): Long
    @JvmStatic external fun secondsFromHours(hours: Double): Long
    @JvmStatic external fun formatDuration(hours: Double): CharArray?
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
    const val ABI_VERSION = 3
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

    // ---- Test 22, batch K1: untrusted binary formats ---------------------------------------------------------

    /** Sites patched (the array is patched in place), or null: Kotlin runs (and the array is untouched). */
    fun elfSeccompPatch(data: ByteArray): Int? = call { FmdCoreNative.elfSeccompPatch(data).takeIf { it >= 0 } }

    fun elfRunpath(file: java.io.File): List<String>? = call {
        FmdCoreNative.elfRunpath(file.path.toCharArray())?.let(::fields)?.map { it ?: return@call null }
    }

    /** Result.success(map or null), or null when Rust is not used. */
    fun peVersionInfo(file: java.io.File): Result<Map<String, String>?>? = call {
        val f = FmdCoreNative.peVersionInfo(file.path.toCharArray())?.let(::fields) ?: return@call null
        if (f.size == 1 && f[0] == null) return@call Result.success(null)
        if (f.size % 2 != 0 || f.isEmpty()) return@call null
        val map = LinkedHashMap<String, String>()
        for (i in f.indices step 2) map[f[i] ?: return@call null] = f[i + 1] ?: return@call null
        Result.success(map)
    }

    /** The decoded fields (values Long, ByteArray or Int, as ProtoMessage keeps them), or a failure
     *  carrying the IllegalArgumentException Kotlin throws; null when Rust is not used. */
    fun protoParse(data: ByteArray): Result<Map<Int, List<Any>>>? = call {
        val out = FmdCoreNative.protoParse(data) ?: return@call null
        if (out.isEmpty()) return@call null
        if (out[0] == 0xFF.toByte()) {
            return@call Result.failure(IllegalArgumentException(String(out, 1, out.size - 1, Charsets.UTF_8)))
        }
        if (out[0] != 0.toByte()) return@call null
        val buffer = java.nio.ByteBuffer.wrap(out, 1, out.size - 1).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val fields = LinkedHashMap<Int, MutableList<Any>>()
        while (buffer.hasRemaining()) {
            if (buffer.remaining() < 9) return@call null
            val field = buffer.getInt()
            val kind = buffer.get().toInt()
            val len = buffer.getInt()
            if (len < 0 || len > buffer.remaining()) return@call null
            val value: Any = when (kind) {
                0 -> if (len == 8) buffer.getLong() else return@call null
                1 -> ByteArray(len).also { buffer.get(it) }
                2 -> if (len == 4) buffer.getInt() else return@call null
                else -> return@call null
            }
            fields.getOrPut(field) { mutableListOf() }.add(value)
        }
        Result.success(fields)
    }

    /** Test hook: true when a Rust panic came back as the failure value instead of crashing. */
    // ---- Test 22, batch K2: device-mode / Tensor and session decisions ----

    private fun joined(vararg parts: String): CharArray? =
        if (parts.any { '\u0000' in it }) null else parts.joinToString("\u0000").toCharArray()

    /** DeviceModeProbe on 11 Build/Vulkan strings: TensorGeneration ordinal to recommended (-1 null, 0 Snapdragon, 1 Tensor). */
    fun deviceProbe(parts: List<String>): Pair<Int, Int>? = call {
        val arr = joined(*parts.toTypedArray()) ?: return@call null
        FmdCoreNative.deviceProbe(arr).takeIf { it >= 0 }?.let { it / 4 to (it % 4) - 1 }
    }

    /** -1, 0, 1, or 9 when either side is not a version. */
    fun compareVersions(a: String, b: String): Int? = call {
        FmdCoreNative.compareVersions(joined(a, b) ?: return@call null).takeIf { it in -1..1 || it == 9 }
    }

    fun isTurnipKey(key: String): Boolean? = call {
        when (FmdCoreNative.isTurnipKey(key.toCharArray())) { 1 -> true; 0 -> false; else -> null }
    }

    fun mergeDxvk(existing: String, tensor: String): String? = call {
        FmdCoreNative.mergeDxvk(joined(existing, tensor) ?: return@call null)?.let { String(it) }
    }

    fun littleCoreCount(generation: Int, cpu: Int): Int? = call { FmdCoreNative.littleCoreCount(generation, cpu).takeIf { it > 0 } }

    /** 1 THROTTLED, 0 NONE; [state] is written back only on success. */
    fun thermalUpdate(state: LongArray, longs: LongArray, floats: FloatArray, flags: Int, now: Long, status: Int): Int? = call {
        val copy = state.copyOf()
        FmdCoreNative.thermalUpdate(copy, longs, floats, flags, now, status).takeIf { it == 0 || it == 1 }
            ?.also { copy.copyInto(state) }
    }

    /** Celsius, NaN for "no reading"; null to use Kotlin. */
    fun batteryCelsius(tenths: Int): Float? = call { FmdCoreNative.batteryCelsius(tenths).takeIf { it != -1000f } }

    fun toMicroamps(raw: Long): Long? = call { FmdCoreNative.toMicroamps(raw).takeIf { it != Long.MIN_VALUE } }

    fun secondsFromHours(hours: Double): Long? = call { FmdCoreNative.secondsFromHours(hours).takeIf { it >= 0 } }

    fun formatDuration(hours: Double): Result<String?>? = call {
        FmdCoreNative.formatDuration(hours)?.let(::fields)?.takeIf { it.size == 1 }?.let { Result.success(it[0]) }
    }

    internal fun panicIsContained(): Boolean = active && FmdCoreNative.panicProbe(charArrayOf('x')) == -2L
}
