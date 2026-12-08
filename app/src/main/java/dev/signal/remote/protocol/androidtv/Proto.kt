package dev.signal.remote.protocol.androidtv

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The Remote v2 and Polo envelopes use protobuf with a varint length prefix. */
internal class Proto {
    private val output = ByteArrayOutputStream()
    fun number(tag: Int, value: Int) {
        output.writeVarint(tag.toLong() shl 3)
        output.writeVarint(value.toLong())
    }
    fun string(tag: Int, value: String) = bytes(tag, value.encodeToByteArray())
    fun message(tag: Int, block: Proto.() -> Unit = {}) = bytes(tag, proto(block))
    fun bytes(tag: Int, value: ByteArray) {
        output.writeVarint((tag.toLong() shl 3) or 2)
        output.writeVarint(value.size.toLong())
        output.write(value)
    }
    fun encode(): ByteArray = output.toByteArray()
}

internal inline fun proto(block: Proto.() -> Unit) = Proto().apply(block).encode()

internal class Fields(data: ByteArray) {
    private val numbers = mutableMapOf<Int, Int>()
    private val messages = mutableMapOf<Int, ByteArray>()
    init {
        val input = ByteArrayInputStream(data)
        while (input.available() > 0) {
            val key = input.readVarint()
            val tag = (key ushr 3).toInt()
            require(tag > 0) { "Invalid protobuf field" }
            when ((key and 7).toInt()) {
                0 -> numbers[tag] = input.readVarint().toInt()
                1 -> input.readExact(8)
                2 -> messages[tag] = input.readExact(input.readVarint().checkedLength())
                5 -> input.readExact(4)
                else -> throw IOException("Unsupported protobuf field type")
            }
        }
    }
    fun number(tag: Int) = numbers[tag] ?: 0
    fun hasNumber(tag: Int) = tag in numbers
    fun has(tag: Int) = tag in messages
    fun string(tag: Int): String? = messages[tag]?.decodeToString()
    fun message(tag: Int): Fields? = messages[tag]?.let(::Fields)
}

internal fun InputStream.readFrame(): Fields = Fields(readExact(readVarint().checkedLength()))

internal fun OutputStream.writeFrame(data: ByteArray) {
    writeVarint(data.size.toLong())
    write(data)
    flush()
}

private fun Long.checkedLength(): Int {
    if (this !in 0..1_048_576) throw IOException("Invalid TV frame length")
    return toInt()
}

private fun InputStream.readExact(length: Int): ByteArray {
    val result = ByteArray(length)
    var offset = 0
    while (offset < length) {
        val count = read(result, offset, length - offset)
        if (count < 0) throw EOFException("TV closed the connection")
        offset += count
    }
    return result
}

private fun InputStream.readVarint(): Long {
    var result = 0L
    for (shift in 0..63 step 7) {
        val next = read()
        if (next < 0) throw EOFException("TV closed the connection")
        if (shift == 63 && next > 1) throw IOException("Invalid protobuf integer")
        result = result or ((next and 127).toLong() shl shift)
        if (next and 128 == 0) return result
    }
    throw IOException("Invalid protobuf integer")
}

private fun OutputStream.writeVarint(input: Long) {
    var value = input
    while (value ushr 7 != 0L) {
        write((value.toInt() and 127) or 128)
        value = value ushr 7
    }
    write(value.toInt())
}
