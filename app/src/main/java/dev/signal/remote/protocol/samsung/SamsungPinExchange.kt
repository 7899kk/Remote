package dev.signal.remote.protocol.samsung

import dev.signal.remote.protocol.IncorrectCode
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Samsung's SPC pairing wire format. These are the fixed interoperability parameters used
 * by the legacy TV firmware. The on-screen PIN and peer proof authorize the session.
 */
internal object SamsungPinExchange {
    private const val USER_ID = "654321"
    private val generator = decodeHex(
        "2cb12bb2cbf7cec713c0fff7b59ae68a96784ae517f41d259a45d20556177c0ffe9" +
            "51ca60ec03a990c9412619d1bee30adc7773088c5721664cffcedacf6d251cb4b7" +
            "6e2fd7aef09b3ae9f9496ac8d94ed2b262eee37291c8b237e880cc7c021fb1be0" +
            "881f3d0bffa4234d3b8e6a61530c00473ce169c025f47fcc001d9b8051"
    )
    private val exponent = BigInteger(
        "2fd6334713816fae018cdee4656c5033a8d6b00e8eaea07b3624999242e962471" +
            "12dcd019c4191f4643c3ce1605002b2e506e7f1d1ef8d9b8044e46d37c0d5263" +
            "216a87cd783aa185490436c4a0cb2c524e15bc1bfeae703bcbc4b74a0540202e" +
            "8d79cadaae85c6f9c218bc1107d1f5b4b9bd87160e782f4e436eeb17485ab4d", 16
    )
    private val modulus = BigInteger(
        "b361eb0ab01c3439f2c16ffda7b05e3e320701ebee3e249123c3586765fd5bf6c" +
            "1dfa88bb6bb5da3fde74737cd88b6a26c5ca31d81d18e3515533d08df61931706" +
            "3224cf0943a2f29a5fe60c1c31ddf28334ed76a6478a1122fb24c4a94c871161" +
            "7ddfe90cf02e643cd82d4748d6d4a7ca2f47d88563aa2baf6482e124acd7dd", 16
    )
    private val blockKey = decodeHex("abbb120c09e7114243d1fa0102163b27")
    private val transformKey = decodeHex("6c9474469ddf7578f3e5ad8a4c703d99")
    private val user = USER_ID.encodeToByteArray()

    class Challenge(pin: String) {
        private val pinKey = sha1(pin.encodeToByteArray()).copyOf(16)

        fun hello(): String {
            val protected = aes(blockKey, "ECB/NoPadding", Cipher.ENCRYPT_MODE,
                aes(pinKey, "CBC/NoPadding", Cipher.ENCRYPT_MODE, generator))
            return ByteBuffer.allocate(148 + user.size)
                .put(1).put(2).put(ByteArray(5)).putInt(user.size + 132)
                .putInt(user.size).put(user).put(protected).put(ByteArray(5))
                .array().hex()
        }

        fun verify(clientHello: String): Proof {
            val buffer = ByteBuffer.wrap(decodeHex(clientHello))
            if (buffer.limit() < 168 || buffer.get(0).toInt() != 1 || buffer.get(1).toInt() != 1) throw IncorrectCode()
            val peerSize = buffer.getInt(11)
            if (peerSize !in 1..256 || buffer.limit() < 168 + peerSize) throw IncorrectCode()
            buffer.position(15)
            val peer = ByteArray(peerSize).also { buffer.get(it) }
            val protected = ByteArray(128).also { buffer.get(it) }
            val expected = ByteArray(20).also { buffer.get(it) }
            if (buffer.get().toInt() != 0 || buffer.int != 0) throw IncorrectCode()
            val peerKey = aes(pinKey, "CBC/NoPadding", Cipher.DECRYPT_MODE,
                aes(blockKey, "ECB/NoPadding", Cipher.DECRYPT_MODE, protected))
            val peerInteger = BigInteger(1, peerKey)
            if (peerInteger <= BigInteger.ONE || peerInteger >= modulus - BigInteger.ONE) throw IncorrectCode()
            val secret = peerInteger.modPow(exponent, modulus).toByteArray()
                .dropWhile { it == 0.toByte() }.toByteArray()
            if (!MessageDigest.isEqual(expected, sha1(peer, secret))) throw IncorrectCode()
            return Proof(sha1(peer, user, peerKey, generator, secret))
        }
    }

    class Proof(private val sharedKey: ByteArray) {
        fun serverAck() = "0103000000000000000014" + sha1(sharedKey, byteArrayOf(1)).hex() + "0000000000"
        fun verifyClientAck(value: String): Boolean {
            val expected = "0104000000000000000014" + sha1(sharedKey, byteArrayOf(2)).hex() + "0000000000"
            return MessageDigest.isEqual(expected.encodeToByteArray(), value.uppercase().encodeToByteArray())
        }
        fun token() = transform(sha1(sharedKey, byteArrayOf(0)).copyOf(16)).hex()
    }

    fun command(token: ByteArray, data: ByteArray) = aes(token, "ECB/PKCS5Padding", Cipher.ENCRYPT_MODE, data)

    private fun aes(key: ByteArray, mode: String, direction: Int, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/$mode")
        val secret = SecretKeySpec(key, "AES")
        if (mode.startsWith("CBC")) cipher.init(direction, secret, IvParameterSpec(ByteArray(16)))
        else cipher.init(direction, secret)
        return cipher.doFinal(data)
    }

    private fun sha1(vararg chunks: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-1").apply { chunks.forEach { update(it) } }.digest()

    // SPC applies three AES rounds with its fixed key. JCA only exposes full AES.
    private fun transform(input: ByteArray): ByteArray {
        var key = transformKey.map { it.toInt() and 255 }.toIntArray()
        var state = IntArray(16) { index -> (input[index].toInt() and 255) xor key[index] }
        for (round in 1..3) {
            val last = intArrayOf(sbox[key[13]], sbox[key[14]], sbox[key[15]], sbox[key[12]])
            last[0] = last[0] xor (1 shl (round - 1))
            key = IntArray(16).also { next ->
                for (i in next.indices) next[i] = key[i] xor if (i < 4) last[i] else next[i - 4]
            }
            state = IntArray(16) { i ->
                val row = i % 4
                sbox[state[((i / 4 + row) % 4) * 4 + row]]
            }
            if (round < 3) {
                for (column in 0..3) {
                    val i = column * 4
                    val values = state.copyOfRange(i, i + 4)
                    val sum = values.reduce { a, b -> a xor b }
                    for (row in 0..3) {
                        state[i + row] = values[row] xor sum xor timesTwo(values[row] xor values[(row + 1) % 4])
                    }
                }
            }
            state = IntArray(16) { i -> state[i] xor key[i] }
        }
        return state.map(Int::toByte).toByteArray()
    }

    private fun timesTwo(value: Int) = ((value shl 1) and 255) xor if (value and 128 != 0) 27 else 0

    // AES S-box. It is a fixed public table, not a hidden payload or a key.
    private val sbox = decodeHex(
        "637c777bf26b6fc53001672bfed7ab76ca82c97dfa5947f0add4a2af9ca472c0" +
            "b7fd9326363ff7cc34a5e5f171d8311504c723c31896059a071280e2eb27b275" +
            "09832c1a1b6e5aa0523bd6b329e32f8453d100ed20fcb15b6acbbe394a4c58cf" +
            "d0efaafb434d338545f9027f503c9fa851a3408f929d38f5bcb6da2110fff3d2" +
            "cd0c13ec5f974417c4a77e3d645d197360814fdc222a908846eeb814de5e0bdb" +
            "e0323a0a4906245cc2d3ac629195e479e7c8376d8dd54ea96c56f4ea657aae08" +
            "ba78252e1ca6b4c6e8dd741f4bbd8b8a703eb5664803f60e613557b986c11d9e" +
            "e1f8981169d98e949b1e87e9ce5528df8ca1890dbfe6426841992d0fb054bb16"
    ).map { it.toInt() and 255 }.toIntArray()
}

internal fun decodeHex(value: String): ByteArray {
    require(value.length % 2 == 0) { "Invalid hex length" }
    return ByteArray(value.length / 2) { i -> value.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
}

private fun ByteArray.hex() = joinToString("") { "%02X".format(it.toInt() and 255) }
