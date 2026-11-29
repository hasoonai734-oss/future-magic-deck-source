package com.droiddeck.launcher.steamauth

import java.io.ByteArrayOutputStream

/** The few protobuf wire-format pieces Steam's IAuthenticationService messages need. */
internal class ProtoWriter {
    private val out = ByteArrayOutputStream()

    private fun varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())

    fun uint(field: Int, value: Long) = apply { tag(field, 0); varint(value) }
    fun int32(field: Int, value: Int) = apply { tag(field, 0); varint(value.toLong()) }
    fun bool(field: Int, value: Boolean) = apply { tag(field, 0); varint(if (value) 1 else 0) }
    fun fixed64(field: Int, value: Long) = apply {
        tag(field, 1)
        for (i in 0 until 8) out.write(((value ushr (8 * i)) and 0xFF).toInt())
    }
    fun bytes(field: Int, value: ByteArray) = apply { tag(field, 2); varint(value.size.toLong()); out.write(value) }
    fun string(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))
    fun message(field: Int, value: ProtoWriter) = bytes(field, value.toByteArray())

    fun toByteArray(): ByteArray = out.toByteArray()
}

internal class ProtoMessage(private val fields: Map<Int, List<Any>>) {
    fun long(field: Int): Long? = fields[field]?.firstOrNull() as? Long
    fun bytes(field: Int): ByteArray? = fields[field]?.firstOrNull() as? ByteArray
    fun string(field: Int): String? = bytes(field)?.toString(Charsets.UTF_8)
    fun all(field: Int): List<Any> = fields[field].orEmpty()
    fun messages(field: Int): List<ProtoMessage> = all(field).filterIsInstance<ByteArray>().map(::parse)
    fun float(field: Int): Float? = (fields[field]?.firstOrNull() as? Int)?.let(java.lang.Float::intBitsToFloat)

    companion object {
        /** Rust since Test 22 (same fields, same IllegalArgumentException messages). */
        fun parse(data: ByteArray): ProtoMessage =
            com.droiddeck.launcher.core.FmdCore.protoParse(data)?.let { ProtoMessage(it.getOrThrow()) } ?: parseKotlin(data)

        /** The reference implementation. */
        internal fun parseKotlin(data: ByteArray): ProtoMessage {
            val fields = linkedMapOf<Int, MutableList<Any>>()
            var i = 0
            fun varint(): Long {
                var shift = 0
                var result = 0L
                while (true) {
                    require(i < data.size) { "truncated varint" }
                    val b = data[i++].toInt() and 0xFF
                    result = result or ((b and 0x7F).toLong() shl shift)
                    if (b and 0x80 == 0) return result
                    shift += 7
                    require(shift < 70) { "varint too long" }
                }
            }
            while (i < data.size) {
                val key = varint()
                val field = (key ushr 3).toInt()
                val value: Any = when ((key and 7).toInt()) {
                    0 -> varint()
                    1 -> { require(i + 8 <= data.size); var v = 0L; for (k in 0 until 8) v = v or ((data[i + k].toLong() and 0xFF) shl (8 * k)); i += 8; v }
                    2 -> {
                        // A14: check the 64-bit length against what is left before narrowing it.
                        val len = varint()
                        require(len >= 0 && len <= (data.size - i).toLong()) { "bad length" }
                        val n = len.toInt()
                        data.copyOfRange(i, i + n).also { i += n }
                    }
                    5 -> { require(i + 4 <= data.size); var v = 0; for (k in 0 until 4) v = v or ((data[i + k].toInt() and 0xFF) shl (8 * k)); i += 4; v }
                    else -> throw IllegalArgumentException("unsupported wire type")
                }
                fields.getOrPut(field) { mutableListOf() }.add(value)
            }
            return ProtoMessage(fields)
        }
    }
}
