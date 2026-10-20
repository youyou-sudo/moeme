package com.moemo.app.media

import java.io.File
import java.security.MessageDigest

const val DEFAULT_BUFFER = 64 * 1024

private const val HEX_DIGITS = "0123456789abcdef"

private fun ByteArray.toHex(): String {
    val hex = CharArray(size * 2)
    forEachIndexed { index, byte ->
        val value = byte.toInt() and 0xff
        hex[index * 2] = HEX_DIGITS[value ushr 4]
        hex[index * 2 + 1] = HEX_DIGITS[value and 0x0f]
    }
    return String(hex)
}

fun MessageDigest.hex(): String = digest().toHex()

// I have nothing but my burger and I want nothing more
fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.hex()
}
