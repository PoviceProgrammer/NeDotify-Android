package ru.nedotify.app.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLDecoder
import java.util.Base64
import kotlin.math.abs

private const val VK_AUDIO_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN0PQRSTUVWXYZO123456789+/"
private const val VK_SHIFT_ALPHABET = "$VK_AUDIO_ALPHABET="
private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
private const val MAX_VK_GUEST_OPS = 16
private val vkGuestHosts = setOf("vk.com", "www.vk.com", "m.vk.com", "vk.ru", "www.vk.ru", "m.vk.ru")

internal fun decodeVkGuestAudioUrl(url: HttpUrl): HttpUrl? {
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.host !in vkGuestHosts ||
        url.encodedPath != "/mp3/audio_api_unavailable.mp3"
    ) return null
    val query = url.encodedQuery?.takeIf { it.startsWith("extra=") && '&' !in it } ?: return null
    val source = decodeVkAudioBase64(query.removePrefix("extra=")) ?: return null
    val operation = decodeVkAudioBase64(url.encodedFragment.orEmpty()) ?: return null
    val operations = operation.split('\t')
    if (operations.isEmpty() || operations.size > MAX_VK_GUEST_OPS) return null

    var current = source
    for (op in operations.asReversed()) {
        val parts = op.split('\u000B')
        current = when (parts[0]) {
            "v" -> {
                if (parts.size > 2 || (parts.size == 2 && parts[1].isNotEmpty())) return null
                current.reversed()
            }
            "r" -> {
                if (parts.size != 2) return null
                val shift = parts[1].takeIf { it.length <= 16 }?.toLongOrNull() ?: return null
                vkShift(current, shift)
            }
            "s" -> {
                if (parts.size != 2) return null
                val seed = parts[1].takeIf { it.length <= 16 }?.toLongOrNull() ?: return null
                vkUnshuffle(current, seed)
            }
            "i" -> {
                if (parts.size != 2) return null
                // Operation i uses the public web player's guest identity (zero).
                val seed = parts[1].takeIf { it.length <= 16 }?.toLongOrNull() ?: return null
                vkUnshuffle(current, seed xor 0L)
            }
            "x" -> {
                if (parts.size != 2) return null
                val arg = parts[1].takeIf { it.isNotEmpty() } ?: return null
                vkXor(current, arg[0].code)
            }
            else -> return null
        }
    }
    return current.toHttpUrlOrNull()?.takeIf { it.isHttps && MediaUrlPolicy.accepts("vk", it) }
}

private fun vkShift(input: String, shift: Long): String {
    val len = VK_SHIFT_ALPHABET.length.toLong()
    return buildString(input.length) {
        for (ch in input) {
            val index = VK_SHIFT_ALPHABET.indexOf(ch)
            if (index >= 0) {
                val shifted = (((index.toLong() - shift) % len) + len) % len
                append(VK_SHIFT_ALPHABET[shifted.toInt()])
            } else {
                append(ch)
            }
        }
    }
}

internal fun vkUnshuffle(input: String, seed: Long): String {
    if (input.isEmpty()) return input
    val decoded = input.toCharArray()
    val size = decoded.size
    val positions = IntArray(size)
    var state = abs(seed)
    for (index in positions.lastIndex downTo 0) {
        state = Math.floorMod((size.toLong() * (index + 1)) xor (state + index), size.toLong())
        positions[index] = state.toInt()
    }
    for (index in 1 until size) {
        val other = positions[size - 1 - index]
        val previous = decoded[index]
        decoded[index] = decoded[other]
        decoded[other] = previous
    }
    return decoded.concatToString()
}

private fun vkXor(input: String, key: Int): String = buildString(input.length) {
    for (ch in input) {
        append((ch.code xor key).toChar())
    }
}

private fun decodeVkAudioBase64(value: String): String? {
    if (value.length !in 1..8192) return null
    return try {
        val unescaped = URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())
        val base64 = buildString(unescaped.length) {
            for (char in unescaped) {
                val index = VK_AUDIO_ALPHABET.indexOf(char)
                if (index >= 0) append(BASE64_ALPHABET[index])
                else if (char == '=') append(char)
                else return null
            }
        }
        String(Base64.getDecoder().decode(base64), Charsets.ISO_8859_1)
    } catch (_: IllegalArgumentException) {
        null
    }
}
