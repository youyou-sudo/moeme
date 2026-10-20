package com.moemo.app.media

data class AnimationInfo(val frameCount: Int, val durationMs: Long)

/**
 * Frame count and duration for GIF and WebP, walked out of the file's own structure. Anything else
 * is treated as a still. Ported from the previous native implementation.
 */
fun animationInfo(bytes: ByteArray): AnimationInfo? = parseGif(bytes) ?: parseWebp(bytes)

private fun parseGif(bytes: ByteArray): AnimationInfo? {
    if (bytes.size < 13) return null
    if (bytes[0] != 'G'.code.toByte() || bytes[1] != 'I'.code.toByte() || bytes[2] != 'F'.code.toByte()) return null

    var offset = 13
    val screenPacked = bytes[10].toInt() and 0xff
    if (screenPacked and 0x80 != 0) {
        offset += 3 * (1 shl ((screenPacked and 0x07) + 1))
    }

    var frames = 0L
    var delayCentis = 0L
    var pending = 0L
    while (offset < bytes.size) {
        val block = bytes[offset++].toInt() and 0xff
        if (block == 0x3b) break
        if (block == 0x21) {
            val label = bytes.getOrNull(offset++)?.toInt()?.and(0xff) ?: break
            var first = true
            while (offset < bytes.size) {
                val size = bytes[offset++].toInt() and 0xff
                if (size == 0) break
                if (label == 0xf9 && first && size >= 4 && offset + 2 < bytes.size) {
                    pending = (bytes[offset + 1].toInt() and 0xff).toLong() or
                        ((bytes[offset + 2].toInt() and 0xff).toLong() shl 8)
                }
                first = false
                offset += size
            }
        } else if (block == 0x2c) {
            if (offset + 9 > bytes.size) break
            val imagePacked = bytes[offset + 8].toInt() and 0xff
            offset += 9
            if (imagePacked and 0x80 != 0) {
                offset += 3 * (1 shl ((imagePacked and 0x07) + 1))
            }
            offset += 1 // LZW minimum code size
            while (offset < bytes.size) {
                val size = bytes[offset++].toInt() and 0xff
                if (size == 0) break
                offset += size
            }
            frames += 1
            delayCentis += pending
            pending = 0
        } else {
            break
        }
    }

    if (frames == 0L) return null
    return AnimationInfo(
        frameCount = frames.toInt(),
        durationMs = if (delayCentis > 0) delayCentis * 10L else 0L,
    )
}

private fun parseWebp(bytes: ByteArray): AnimationInfo? {
    if (bytes.size < 16) return null
    if (bytes[0] != 'R'.code.toByte() || bytes[1] != 'I'.code.toByte() ||
        bytes[2] != 'F'.code.toByte() || bytes[3] != 'F'.code.toByte()
    ) {
        return null
    }
    if (bytes[8] != 'W'.code.toByte() || bytes[9] != 'E'.code.toByte() ||
        bytes[10] != 'B'.code.toByte() || bytes[11] != 'P'.code.toByte()
    ) {
        return null
    }
    if (bytes[12] != 'V'.code.toByte() || bytes[13] != 'P'.code.toByte() ||
        bytes[14] != '8'.code.toByte() || bytes[15] != 'X'.code.toByte()
    ) {
        return AnimationInfo(frameCount = 1, durationMs = 0)
    }
    val flags = if (bytes.size > 20) bytes[20].toInt() and 0xff else 0
    if (flags and 0x02 == 0) return AnimationInfo(frameCount = 1, durationMs = 0)

    var cursor = 12L
    var frames = 0L
    var duration = 0L
    while (cursor + 8 <= bytes.size) {
        val at = cursor.toInt()
        val isFrame = bytes[at] == 'A'.code.toByte() && bytes[at + 1] == 'N'.code.toByte() &&
            bytes[at + 2] == 'M'.code.toByte() && bytes[at + 3] == 'F'.code.toByte()
        val size = (bytes[at + 4].toLong() and 0xff) or
            ((bytes[at + 5].toLong() and 0xff) shl 8) or
            ((bytes[at + 6].toLong() and 0xff) shl 16) or
            ((bytes[at + 7].toLong() and 0xff) shl 24)
        if (isFrame) {
            frames += 1
            val frame = at + 8
            if (frame + 15 <= bytes.size) {
                duration += (bytes[frame + 12].toLong() and 0xff) or
                    ((bytes[frame + 13].toLong() and 0xff) shl 8) or
                    ((bytes[frame + 14].toLong() and 0xff) shl 16)
            }
        }
        val step = 8 + size + (size % 2)
        if (step <= 0) break
        cursor += step
    }
    return AnimationInfo(frameCount = frames.toInt(), durationMs = duration)
}
