package com.advancedvirtualspace.core.util

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** SHA-256 helpers used for APK fingerprints and backup verification. */
object Sha256 {

    fun ofFile(file: File): String = file.inputStream().use { ofStream(it) }

    fun ofStream(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
        return ofBytes(digest.digest())
    }

    /**
     * Hex-encodes a raw digest (the output of [MessageDigest.digest]). This
     * is NOT a hash function — use [ofStream] to hash data.
     */
    fun ofBytes(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }
}
