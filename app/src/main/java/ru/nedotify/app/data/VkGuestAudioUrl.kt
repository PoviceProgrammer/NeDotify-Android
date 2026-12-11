package ru.nedotify.app.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLDecoder
import java.util.Base64
import kotlin.math.abs

private const val VK_AUDIO_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN0PQRSTUVWXYZO123456789+/"
private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

internal fun decodeVkGuestAudioUrl(url: HttpUrl): HttpUrl? {
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.host !in setOf("vk.com", "www.vk.com", "vk.ru", "www.vk.ru") ||
        url.encodedPath != "/mp3/audio_api_unavailable.mp3"
    ) return null
    val query = url.encodedQuery?.takeIf { it.startsWith("extra=") && '&' !in it } ?: return null
    val source = decodeVkAudioBase64(query.removePrefix("extra=")) ?: return null
    val operation = decodeVkAudioBase64(url.encodedFragment.orEmpty()) ?: return null
    // Operation i uses the public web player's guest identity (zero).
    val seed = operation.takeIf { it.startsWith("i\u000B") }?.substring(2)
        ?.takeIf { it.length <= 16 }?.toLongOrNull() ?: return null

    val decoded = source.toCharArray()
    val size = decoded.size
    val positions = IntArray(size)
    var state = abs(seed)
    for (index in positions.lastIndex downTo 0) {
        state = ((size.toLong() * (index + 1)) xor (state + index)) % size
        positions[index] = state.toInt()
    }
    for (index in 1 until size) {
        val other = positions[size - 1 - index]
        val previous = decoded[index]
        decoded[index] = decoded[other]
        decoded[other] = previous
    }
    return decoded.concatToString().toHttpUrlOrNull()?.takeIf { MediaUrlPolicy.accepts("vk", it) }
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
        String(Base64.getDecoder().decode(base64), Charsets.US_ASCII)
    } catch (_: IllegalArgumentException) {
        null
    }
}
