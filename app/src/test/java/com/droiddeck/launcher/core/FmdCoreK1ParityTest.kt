package com.droiddeck.launcher.core

import com.droiddeck.launcher.frontend.PeVersionInfo
import com.droiddeck.launcher.runtime.ElfRunpath
import com.droiddeck.launcher.runtime.ElfSeccompPatch
import com.droiddeck.launcher.steamauth.ProtoMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * Test 22, batch K1: the Rust binary-format parsers (host libfmd_core) against the Kotlin reference
 * implementations, on built, mutated and random inputs plus real ELF files of the build machine.
 * Where the Kotlin code throws, Rust must decline (null) so the Kotlin code runs and throws the same.
 * FMD_PARITY_CASES scales the generated part (default 20,000 per format).
 */
class FmdCoreK1ParityTest {
    @get:Rule val tmp = TemporaryFolder()
    private val cases = System.getenv("FMD_PARITY_CASES")?.toIntOrNull() ?: 20_000
    private val random = Random(22)
    private val mismatches = ArrayList<String>()

    // Audit round 2: parity tests switch the Rust core on; put the JVM-wide switch back afterwards so a
    // run with -Dfmd.core.kotlin=true really tests the Kotlin fallback in every later test of this JVM.
    private val forceKotlinBefore = FmdCore.forceKotlin

    @org.junit.After
    fun restoreForceKotlin() {
        FmdCore.forceKotlin = forceKotlinBefore
    }

    private fun requireRust() {
        assumeTrue("host libfmd_core not configured", System.getProperty("fmd.core.lib") != null)
        FmdCore.forceKotlin = false
        assertTrue("libfmd_core failed to load: ${FmdCore.loadError}", FmdCore.active)
    }

    private fun mismatch(what: String) {
        if (mismatches.size < 20) mismatches += what
    }

    private fun finish(total: Int) {
        assertTrue("${mismatches.size} mismatches in $total cases:\n" + mismatches.joinToString("\n"), mismatches.isEmpty())
    }

    private fun mutate(data: ByteArray): ByteArray {
        val out = data.copyOf()
        when (random.nextInt(5)) {
            0 -> repeat(1 + random.nextInt(4)) { if (out.isNotEmpty()) out[random.nextInt(out.size)] = random.nextInt(256).toByte() }
            1 -> return out.copyOf(random.nextInt(out.size + 1))
            2 -> if (out.size >= 8) {
                val at = random.nextInt(out.size - 7)
                ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putLong(at, listOf(-1L, Long.MIN_VALUE, Int.MAX_VALUE.toLong(), 0x7fff_fff0L, random.nextLong()).random(random))
            }
            3 -> repeat(1 + random.nextInt(3)) { if (out.isNotEmpty()) { val i = random.nextInt(out.size); out[i] = (out[i].toInt() xor (1 shl random.nextInt(8))).toByte() } }
            else -> {}
        }
        return out
    }

    // ---- ELF ----------------------------------------------------------------------------------------------

    private val insns = intArrayOf(0xd2800c68.toInt(), 0xd2803668.toInt(), 0xd28024a8.toInt(), 0xd4000001.toInt(), 0x928004a0.toInt(), 0xd503201f.toInt(), 0xaa0003e8.toInt(), 0x12345678)

    private fun elf(segments: Int = 1 + random.nextInt(3), withDynamic: Boolean = random.nextBoolean()): ByteArray {
        val size = 4096
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.put(0, 0x7f); b.put(1, 'E'.code.toByte()); b.put(2, 'L'.code.toByte()); b.put(3, 'F'.code.toByte()); b.put(4, 2); b.put(5, 1)
        b.putShort(18, 183); b.putLong(32, 64); b.putShort(54, 56)
        val n = segments + if (withDynamic) 1 else 0
        b.putShort(56, n.toShort())
        for (i in 0 until segments) {
            val at = 64 + i * 56
            b.putInt(at, 1); b.putInt(at + 4, if (random.nextInt(5) == 0) 4 else 5)
            b.putLong(at + 8, 1024L * (i + 1)); b.putLong(at + 16, 0x10000L * (i + 1)); b.putLong(at + 32, 1024)
        }
        for (pos in 1024 until size step 4) b.putInt(pos, if (random.nextInt(3) == 0) insns.random(random) else random.nextInt())
        if (withDynamic) {
            val at = 64 + segments * 56
            b.putInt(at, 2); b.putLong(at + 8, 512); b.putLong(at + 32, 160)
            // DT_STRTAB in the first PT_LOAD (vaddr 0x10000 -> file 1024), then RUNPATH/RPATH names
            b.putLong(512, 5); b.putLong(520, 0x10000)
            b.putLong(528, 29); b.putLong(536, 1)
            b.putLong(544, if (random.nextBoolean()) 15 else 0); b.putLong(552, 40)
            b.putLong(560, 0)
            val names = listOf("/opt/lib:/usr/lib//:\$ORIGIN/../lib:relative", "/a", "", "/x\u00e9/y:", "/\u4e2d/\ud83d\ude00", "::/only/")
            val one = names.random(random).toByteArray(Charsets.UTF_8)
            val two = names.random(random).toByteArray(Charsets.UTF_8)
            for (i in 0 until 600) b.put(1024 + i, 0)
            for (i in one.indices) b.put(1025 + i, one[i])
            for (i in two.indices) b.put(1064 + i, two[i])
        }
        return b.array()
    }

    @Test fun elfSeccompPatchMatchesKotlin() {
        requireRust()
        var total = 0
        repeat(cases) {
            val input = if (random.nextInt(4) == 0) elf() else mutate(elf())
            val k = input.copyOf()
            val r = input.copyOf()
            val kotlin = runCatching { ElfSeccompPatch.patchKotlin(k) }
            val rust = FmdCore.elfSeccompPatch(r)
            total++
            if (kotlin.isFailure) {
                if (rust != null) mismatch("seccomp: kotlin threw ${kotlin.exceptionOrNull()} but rust gave $rust")
                if (!r.contentEquals(input)) mismatch("seccomp: rust changed the array on fallback")
            } else if (rust != kotlin.getOrNull() || !k.contentEquals(r)) {
                mismatch("seccomp: kotlin=${kotlin.getOrNull()} rust=$rust arraysEqual=${k.contentEquals(r)}")
            }
        }
        finish(total)
    }

    private fun compareRunpath(file: File) {
        val kotlin = runCatching { ElfRunpath.readKotlin(file) }
        val rust = FmdCore.elfRunpath(file)
        if (kotlin.isFailure) {
            if (rust != null) mismatch("runpath ${file.name}: kotlin threw ${kotlin.exceptionOrNull()} rust=$rust")
        } else if (rust != kotlin.getOrNull()) {
            mismatch("runpath ${file.name}: kotlin=${kotlin.getOrNull()} rust=$rust")
        }
    }

    @Test fun elfRunpathMatchesKotlin() {
        requireRust()
        var total = 0
        val dir = tmp.newFolder("elf")
        repeat(cases / 4) { i ->
            val f = File(dir, "lib$i.so")
            f.writeBytes(if (random.nextInt(4) == 0) elf(withDynamic = true) else mutate(elf(withDynamic = true)))
            compareRunpath(f)
            total++
            f.delete()
        }
        // real objects of the build machine, a directory, a missing file
        val real = listOf("/usr/lib/x86_64-linux-gnu", "/usr/lib", "/workspace/jdk17/lib").map(::File)
            .flatMap { d -> d.listFiles().orEmpty().filter { it.isFile && (it.name.contains(".so") || it.canExecute()) }.take(300) }
        real.forEach { compareRunpath(it); total++ }
        compareRunpath(dir); compareRunpath(File(dir, "missing")); total += 2
        finish(total)
    }

    // ---- PE version resources -----------------------------------------------------------------------------

    private fun utf16z(s: String) = ByteArray((s.length + 1) * 2).also { b -> s.forEachIndexed { i, c -> b[2 * i] = c.code.toByte(); b[2 * i + 1] = (c.code shr 8).toByte() } }

    private fun pad4(o: ByteArrayOutputStream) { while (o.size() % 4 != 0) o.write(0) }

    private fun node(key: String, value: ByteArray, valueLen: Int, type: Int, children: List<ByteArray>): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(ByteArray(6)); o.write(utf16z(key)); pad4(o); o.write(value); pad4(o)
        children.forEach { o.write(it); pad4(o) }
        val b = o.toByteArray()
        val len = b.size
        b[0] = len.toByte(); b[1] = (len shr 8).toByte(); b[2] = valueLen.toByte(); b[3] = (valueLen shr 8).toByte(); b[4] = type.toByte()
        return b
    }

    private val values = listOf("Game", "  Spaced Game  ", "", " ", "\u3000Wide\u3000", "Ünïcødé", "\ud83d\ude00 Emoji", "a\ud800b", "x".repeat(70), "Two Words")

    private fun versionBlob(): ByteArray {
        val strings = listOf("ProductName", "FileDescription", "CompanyName", "productname", "ProductName", "").shuffled(random).take(1 + random.nextInt(5))
            .map { k -> val v = values.random(random); node(k, utf16z(v), v.length + 1, 1, emptyList()) }
        val table = node(listOf("040904B0", "000004E4").random(random), ByteArray(0), 0, 1, strings)
        val sfi = node(if (random.nextInt(8) == 0) "VarFileInfo" else "StringFileInfo", ByteArray(0), 0, 1, listOf(table))
        return node("VS_VERSION_INFO", ByteArray(52), 52, 0, listOf(sfi))
    }

    private fun pe(): ByteArray {
        val blob = versionBlob()
        val res = ByteBuffer.allocate(0x58 + blob.size).order(ByteOrder.LITTLE_ENDIAN)
        res.putShort(14, 1); res.putInt(16, 16); res.putInt(20, 0x80000018.toInt())
        res.putShort(0x18 + 14, 1); res.putInt(0x18 + 16, 1); res.putInt(0x18 + 20, 0x80000030.toInt())
        res.putShort(0x30 + 14, 1); res.putInt(0x30 + 16, 0x409); res.putInt(0x30 + 20, 0x48)
        res.putInt(0x48, 0x1000 + 0x58); res.putInt(0x4c, blob.size)
        res.position(0x58); res.put(blob)
        val resBytes = res.array()
        val out = ByteBuffer.allocate(0x200 + resBytes.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put(0, 'M'.code.toByte()); out.put(1, 'Z'.code.toByte()); out.putInt(0x3c, 0x40)
        out.put(0x40, 'P'.code.toByte()); out.put(0x41, 'E'.code.toByte())
        out.putShort(0x40 + 6, 1); out.putShort(0x40 + 20, 0xF0)
        val opt = 0x40 + 24
        val pe32plus = random.nextBoolean()
        out.putShort(opt, if (pe32plus) 0x20B else 0x10B)
        val dd = opt + (if (pe32plus) 112 else 96) + 16
        out.putInt(dd, 0x1000); out.putInt(dd + 4, resBytes.size)
        val sec = opt + 0xF0
        out.putInt(sec + 8, resBytes.size); out.putInt(sec + 12, 0x1000); out.putInt(sec + 16, resBytes.size); out.putInt(sec + 20, 0x200)
        out.position(0x200); out.put(resBytes)
        return out.array()
    }

    @Test fun peVersionInfoMatchesKotlin() {
        requireRust()
        var total = 0
        val dir = tmp.newFolder("pe")
        repeat(cases / 4) { i ->
            val f = File(dir, "game$i.exe")
            f.writeBytes(if (random.nextInt(3) == 0) pe() else mutate(pe()))
            val kotlin = PeVersionInfo.readKotlin(f)
            val rust = FmdCore.peVersionInfo(f)?.getOrThrow()
            if (rust != kotlin) mismatch("pe $i: kotlin=$kotlin rust=$rust")
            total++
            f.delete()
        }
        assertEquals(null, FmdCore.peVersionInfo(File(dir, "missing.exe"))?.getOrThrow())
        assertEquals(null, FmdCore.peVersionInfo(dir)?.getOrThrow())
        finish(total)
    }

    @Test fun builtPeIsReadByBothWithItsNames() {
        requireRust()
        val f = tmp.newFile("named.exe")
        var found = false
        repeat(200) {
            f.writeBytes(pe())
            val k = PeVersionInfo.readKotlin(f)
            assertEquals(k, PeVersionInfo.read(f))
            if (k?.containsKey("ProductName") == true) found = true
        }
        assertTrue("the builder never produced a ProductName", found)
    }

    // ---- protobuf -----------------------------------------------------------------------------------------

    private fun show(fields: Map<Int, List<Any>>) = fields.entries.joinToString { (k, v) -> "$k=" + v.joinToString(prefix = "[", postfix = "]") { if (it is ByteArray) it.contentToString() + "b" else "$it:${it.javaClass.simpleName}" } }

    private fun proto(): ByteArray {
        val o = ByteArrayOutputStream()
        fun varint(v: Long) { var x = v; while (x and 0x7FL.inv() != 0L) { o.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }; o.write(x.toInt()) }
        repeat(random.nextInt(6)) {
            val field = listOf(1, 2, 15, 16, 2047, 536870911, random.nextInt(1, 100)).random(random)
            when (random.nextInt(5)) {
                0 -> { varint((field.toLong() shl 3) or 0); varint(listOf(0L, 1L, 300L, -1L, Long.MAX_VALUE, random.nextLong()).random(random)) }
                1 -> { varint((field.toLong() shl 3) or 1); repeat(8) { o.write(random.nextInt(256)) } }
                2 -> { varint((field.toLong() shl 3) or 2); val n = random.nextInt(20); varint(n.toLong()); repeat(n) { o.write(random.nextInt(256)) } }
                3 -> { varint((field.toLong() shl 3) or 5); repeat(4) { o.write(random.nextInt(256)) } }
                else -> varint((field.toLong() shl 3) or listOf(3L, 4L, 6L, 7L).random(random))
            }
        }
        return o.toByteArray()
    }

    @Test fun protoParseMatchesKotlin() {
        requireRust()
        var total = 0
        repeat(cases) {
            val data = when (random.nextInt(3)) { 0 -> proto(); 1 -> mutate(proto()); else -> ByteArray(random.nextInt(16)) { random.nextInt(256).toByte() } }
            val kotlin = runCatching { ProtoMessage.parseKotlin(data) }
            val rust = FmdCore.protoParse(data) ?: error("rust declined")
            total++
            if (kotlin.isFailure != rust.isFailure) {
                mismatch("proto ${data.contentToString()}: kotlin=${kotlin.exceptionOrNull()} rust=${rust.exceptionOrNull()}")
            } else if (kotlin.isFailure) {
                val ke = kotlin.exceptionOrNull()!!
                val re = rust.exceptionOrNull()!!
                if (ke.javaClass != re.javaClass || ke.message != re.message) mismatch("proto error: kotlin=$ke rust=$re")
            } else {
                val km = ProtoMessage::class.java.getDeclaredField("fields").apply { isAccessible = true }.get(kotlin.getOrThrow()) as Map<*, *>
                @Suppress("UNCHECKED_CAST")
                val ks = show(km as Map<Int, List<Any>>)
                val rs = show(rust.getOrThrow())
                if (ks != rs) mismatch("proto ${data.contentToString()}: kotlin=$ks rust=$rs")
            }
        }
        finish(total)
    }
}
