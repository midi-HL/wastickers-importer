package io.github.midihl.wastickersimporter.model

import java.security.MessageDigest
import java.util.Locale

/**
 * Identifier and emoji rules live in a JVM-only object so the `test` source set can verify
 * them without an Android SDK. No Android classes are referenced here.
 */
object StickerNames {
    private val IDENTIFIER_ALLOWED = Regex("[^A-Za-z0-9._-]")
    private val EMOJI_RANGES = listOf(
        0x231A..0x231B, 0x23E9..0x23F3, 0x23F8..0x23FA, 0x25AA..0x25AB, 0x25B6..0x25B6,
        0x25C0..0x25C0, 0x25FB..0x25FE, 0x2600..0x27BF, 0x2934..0x2935, 0x2B05..0x2B07,
        0x2B1B..0x2B1C, 0x2B50..0x2B55, 0x3030..0x3030, 0x303D..0x303D, 0x3297..0x3299,
        0x1F000..0x1FAFF, 0x203C..0x203C,
        0x2049..0x2049, 0x2122..0x2122, 0x2139..0x2139,
        0x21A9..0x21AA, 0x2328..0x2328, 0x23CF..0x23CF, 0x24C2..0x24C2,
        0x25FB..0x25FE, 0x2600..0x26FF, 0x2700..0x27BF, 0x2934..0x2935,
        0x2B00..0x2BFF, 0x3030..0x3030, 0x303D..0x303D, 0x3297..0x3299
    )

    fun shortHash(bytes: ByteArray): String = digestPrefix(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun digestPrefix(digest: ByteArray): String = digest.take(6).joinToString("") { "%02x".format(Locale.ROOT, it) }

    fun identifier(name: String, sourceHash: String, suffix: String = ""): String {
        val cleaned = name.trim().replace(IDENTIFIER_ALLOWED, "_").trimStart('.')
            .take(96).trimEnd('.', '_', '-')
        val base = if (cleaned.isEmpty()) "pack-$sourceHash" else "$cleaned-$sourceHash"
        return (base + suffix).take(128)
    }

    /** Extract up to three emoji code-point clusters from a ZIP entry name. */
    fun emojisFromFileName(fileName: String, fallback: String = "😀"): List<String> {
        return graphemes(fileName).filter { isEmoji(it) }.distinct().take(3).ifEmpty { listOf(fallback) }
    }

    fun graphemes(value: String): List<String> {
        val result = mutableListOf<String>()
        var index = 0
        while (index < value.length) {
            val start = index
            val first = value.codePointAt(index)
            index += Character.charCount(first)
            if (first == 0x1F3F4) {
                while (index < value.length && value.codePointAt(index) in 0xE0061..0xE007A) index += Character.charCount(value.codePointAt(index))
                if (index < value.length && value.codePointAt(index) == 0xE007F) index++
            } else if (first in 0x1F1E6..0x1F1FF && index < value.length && value.codePointAt(index) in 0x1F1E6..0x1F1FF) {
                index += Character.charCount(value.codePointAt(index))
            }
            while (index < value.length) {
                when (val next = value.codePointAt(index)) {
                    in 0xFE00..0xFE0F, in 0x1F3FB..0x1F3FF, 0x20E3 -> index += Character.charCount(next)
                    0x200D -> {
                        index += Character.charCount(next)
                        if (index < value.length) index += Character.charCount(value.codePointAt(index))
                        else break
                    }
                    else -> break
                }
            }
            result += value.substring(start, index)
        }
        return result
    }

    private fun isEmoji(value: String): Boolean {
        val base = value.codePointAt(0)
        return base in 0x1F1E6..0x1F1FF || base == 0x1F3F4 || EMOJI_RANGES.any { base in it }
    }

    fun truncateField(value: String, fallback: String): String {
        val trimmed = value.trim()
        return when {
            trimmed.isEmpty() -> fallback
            trimmed.length > 128 -> withSuffix(trimmed, "")
            else -> trimmed
        }
    }

    fun withSuffix(name: String, suffix: String): String =
        name.take(128 - suffix.length).dropLastWhile { it.isHighSurrogate() }.trimEnd() + suffix

    /** True when WebP bytes declare the ANIM chunk (animated WebP, passed through untouched). */
    fun isAnimatedWebp(bytes: ByteArray): Boolean {
        if (bytes.size < 21) return false
        val riff = String(bytes, 0, 4, Charsets.US_ASCII)
        val webp = String(bytes, 8, 4, Charsets.US_ASCII)
        if (riff != "RIFF" || webp != "WEBP") return false
        val vp8 = String(bytes, 12, 4, Charsets.US_ASCII)
        return vp8 == "VP8X" && (bytes[20].toInt() and 0x02) != 0
    }
}
