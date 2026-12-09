package com.songguomusic.app.data.remote

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.InflaterInputStream

/** Decodes only the hex/zlib lyric fields delivered by QQ Music's same-song lyrics response. */
internal object QqQrcDecoder {
    private const val BLOCK_BYTES = 8
    private const val MAX_ENCODED_CHARS = 512 * 1024
    private const val MAX_TEXT_BYTES = 1024 * 1024
    private val hex = Regex("^[0-9a-fA-F]+$")

    fun decode(value: String?): String? {
        val encoded = value?.trim() ?: return null
        if (encoded.length !in 16..MAX_ENCODED_CHARS || encoded.length % 16 != 0 || !hex.matches(encoded)) return null
        return runCatching {
            val data = ByteArray(encoded.length / 2) { i ->
                ((encoded[i * 2].digitToInt(16) shl 4) or encoded[i * 2 + 1].digitToInt(16)).toByte()
            }
            for (offset in data.indices step BLOCK_BYTES) {
                val block = readLittleEndian(data, offset).toLong().shl(32) or
                    (readLittleEndian(data, offset + 4).toLong() and 0xFFFFFFFFL)
                val decoded = decryptBlock(decryptBlock(decryptBlock(block, schedules[0]), schedules[1]), schedules[2])
                writeLittleEndian(data, offset, (decoded ushr 32).toInt())
                writeLittleEndian(data, offset + 4, decoded.toInt())
            }
            InflaterInputStream(ByteArrayInputStream(data)).use { stream ->
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    if (result.size() + read > MAX_TEXT_BYTES) return null
                    result.write(buffer, 0, read)
                }
                String(result.toByteArray(), Charsets.UTF_8).removePrefix("\uFEFF")
            }
        }.getOrNull()
    }

    private fun readLittleEndian(bytes: ByteArray, offset: Int): Int {
        var result = 0
        for (i in 0..3) result = result or ((bytes[offset + i].toInt() and 0xFF) shl (8 * i))
        return result
    }

    private fun writeLittleEndian(bytes: ByteArray, offset: Int, value: Int) {
        for (i in 0..3) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    private fun permute(input: Long, bits: Int, table: IntArray): Long {
        var output = 0L
        for (position in table) output = (output shl 1) or (input ushr (bits - position) and 1L)
        return output
    }

    private fun decryptBlock(block: Long, schedule: LongArray): Long {
        val initial = permute(block, 64, initialPermutation)
        var left = (initial ushr 32).toInt()
        var right = initial.toInt()
        for (subkey in schedule) {
            val expanded = permute(right.toLong(), 32, expansion) xor subkey
            var transformed = 0
            for (index in substituteAndPermute.indices) {
                val group = (expanded ushr (42 - 6 * index)).toInt() and 63
                transformed = transformed or substituteAndPermute[index][group]
            }
            val next = left xor transformed
            left = right
            right = next
        }
        return permute((right.toLong() shl 32) or (left.toLong() and 0xFFFFFFFFL), 64, finalPermutation)
    }

    private fun schedule(key: ByteArray, offset: Int, reverse: Boolean): LongArray {
        val input = (readLittleEndian(key, offset).toLong() shl 32) or
            (readLittleEndian(key, offset + 4).toLong() and 0xFFFFFFFFL)
        val selected = permute(input, 64, keySelection)
        var left = (selected ushr 28).toInt()
        var right = (selected and 0xFFFFFFFL).toInt()
        return LongArray(16) { index ->
            val shift = keyRotations[index]
            left = ((left shl shift) or (left ushr (28 - shift))) and 0xFFFFFFF
            right = ((right shl shift) or (right ushr (28 - shift))) and 0xFFFFFFF
            // QQ's right-half selections are one bit farther right than standard DES.
            permute((left.toLong() shl 29) or (right.toLong() shl 1), 57, subkeySelection)
        }.also { if (reverse) it.reverse() }
    }

    private val initialPermutation = intArrayOf(
        58, 50, 42, 34, 26, 18, 10, 2, 60, 52, 44, 36, 28, 20, 12, 4,
        62, 54, 46, 38, 30, 22, 14, 6, 64, 56, 48, 40, 32, 24, 16, 8,
        57, 49, 41, 33, 25, 17, 9, 1, 59, 51, 43, 35, 27, 19, 11, 3,
        61, 53, 45, 37, 29, 21, 13, 5, 63, 55, 47, 39, 31, 23, 15, 7,
    )
    private val finalPermutation = IntArray(64).also { inverse ->
        initialPermutation.forEachIndexed { index, position -> inverse[position - 1] = index + 1 }
    }
    private val expansion = intArrayOf(
        32, 1, 2, 3, 4, 5, 4, 5, 6, 7, 8, 9, 8, 9, 10, 11, 12, 13, 12, 13, 14, 15, 16, 17,
        16, 17, 18, 19, 20, 21, 20, 21, 22, 23, 24, 25, 24, 25, 26, 27, 28, 29, 28, 29, 30, 31, 32, 1,
    )
    private val roundPermutation = intArrayOf(
        16, 7, 20, 21, 29, 12, 28, 17, 1, 15, 23, 26, 5, 18, 31, 10,
        2, 8, 24, 14, 32, 27, 3, 9, 19, 13, 30, 6, 22, 11, 4, 25,
    )
    private val keySelection = intArrayOf(
        57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18,
        10, 2, 59, 51, 43, 35, 27, 19, 11, 3, 60, 52, 44, 36,
        63, 55, 47, 39, 31, 23, 15, 7, 62, 54, 46, 38, 30, 22,
        14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 28, 20, 12, 4,
    )
    private val subkeySelection = intArrayOf(
        14, 17, 11, 24, 1, 5, 3, 28, 15, 6, 21, 10, 23, 19, 12, 4, 26, 8, 16, 7, 27, 20, 13, 2,
        42, 53, 32, 38, 48, 56, 31, 41, 52, 46, 34, 49, 45, 50, 40, 57, 35, 54, 47, 43, 51, 37, 30, 33,
    )
    private val keyRotations = intArrayOf(1, 1, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 1)

    // The two nonstandard values in S2/S4 are required by QQ's format.
    private val substitutionBoxes = arrayOf(
        "E4D12FB83A6C5907" + "0F74E2D1A6CB9538" + "41E8D62BFC973A50" + "FC8249175B3EA06D",
        "F18E6B34972DC05A" + "3D47F28FC01A69B5" + "0E7BA4D158C6932F" + "D8A13F42B67C05E9",
        "A09E63F51DC7B428" + "D709346A285ECBF1" + "D6498F30B12C5AE7" + "1AD069874FE3B52C",
        "7DE3069A1285BC4F" + "D8B56F03472C1AE9" + "A690CB7DF13E5284" + "3F06AAD8945BC72E",
        "2C417AB6853FD0E9" + "EB2C47D150FA3986" + "421BAD78F9C5630E" + "B8C71E2D6F09A453",
        "C1AF92680D34E75B" + "AF427C9561DE0B38" + "9EF528C3704A1DB6" + "432C95FABE17608D",
        "4B2EF08D3C975A61" + "D0B7491AE35C2F86" + "14BDC37EAF680592" + "6BD814A7950FE23C",
        "D2846FB1A93E50C7" + "1FD8A374C56B0E92" + "7B419CE206ADF358" + "21E74A8DFC90356B",
    )
    private val substituteAndPermute = Array(8) { box ->
        IntArray(64) { value ->
            val row = ((value and 32) ushr 4) or (value and 1)
            val column = (value ushr 1) and 15
            val nibble = substitutionBoxes[box][row * 16 + column].digitToInt(16)
            permute(nibble.toLong() shl (28 - box * 4), 32, roundPermutation).toInt()
        }
    }
    private val schedules by lazy {
        val key = "!@#)(*\$%123ZXC!@!@#)(NHL".toByteArray(Charsets.US_ASCII)
        arrayOf(schedule(key, 16, true), schedule(key, 8, false), schedule(key, 0, true))
    }
}
