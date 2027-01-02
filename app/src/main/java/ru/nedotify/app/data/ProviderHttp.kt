package ru.nedotify.app.data

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class SourceConnectionFailure(message: String, cause: Throwable) : SourceFailure(message) {
    init { initCause(cause) }
}

internal class OAuthFailure(
    message: String,
    httpCode: Int?,
    val oauthError: String? = null,
    retryAfter: String? = null,
) : SourceFailure(message, httpCode, retryAfter)

internal fun Response.retryAfterHeader(): String? =
    if (code in setOf(429, 503)) header("Retry-After")?.takeIf { it.length in 1..128 } else null

data class ProviderEndpoints(
    val spotifyApi:HttpUrl="https://api.spotify.com/v1/".toHttpUrl(),
    val spotifyToken:HttpUrl="https://accounts.spotify.com/api/token".toHttpUrl(),
    val spotifyAuthorize:HttpUrl="https://accounts.spotify.com/authorize".toHttpUrl(),
    val yandexApi:HttpUrl="https://api.music.yandex.net/".toHttpUrl()
) {
    init {
        listOf(spotifyApi,spotifyToken,spotifyAuthorize,yandexApi).forEach {
            require(it.isHttps || it.host in setOf("127.0.0.1","::1","localhost")) {"Providers require HTTPS"}
            require(it.username.isEmpty() && it.password.isEmpty() && it.fragment==null && it.query==null) {"Provider origins must not contain credentials or query parameters"}
        }
    }
}

/**
 * The transport of the provider path.
 *
 * No global auth interceptor, redirects or response-body errors: credentials
 * stay on their origin. The class reads the **body** and nothing else - the
 * JSON of a provider document is read by the one reader of the area
 * (`ProviderPayload`), with the size limit of the endpoint.
 */
class ProviderHttp(http:OkHttpClient) {
    private val client=http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    private sealed interface RedirectStep {
        data class Body(val text: String) : RedirectStep
        data class Next(val url: HttpUrl, val code: Int) : RedirectStep
    }

    suspend fun text(request:Request,maxBytes:Int=2*1024*1024):String=textResponse(request,maxBytes).second

    internal suspend fun textResponse(request:Request,maxBytes:Int):Pair<HttpUrl,String> = suspendCancellableCoroutine {continuation->
        if (continuation.context[SearchTransport.Key] != null && SearchSourcePolicy.forbiddenHost(request.url.host)) {
            continuation.resumeWithException(SourceFailure("Источник исключён из глобального поиска"))
            return@suspendCancellableCoroutine
        }
        val call=client.newCall(request)
        continuation.invokeOnCancellation {call.cancel()}
        call.enqueue(object:Callback {
            override fun onFailure(call:Call,e:IOException) {
                // A classified failure keeps its classification: the media
                // client rejects a forbidden host and an expired signature
                // with a `SourceFailure`, and the message must survive.
                if(continuation.isActive)continuation.resumeWithException(
                    if(e is SourceFailure || ru.nedotify.app.downloads.isMeteredDeferredError(e))e else SourceConnectionFailure("Сервис недоступен. Проверьте подключение и повторите", e))
            }
            override fun onResponse(call:Call,response:Response) {
                val result=runCatching {response.use {value->
                    if(!value.isSuccessful)throw SourceFailure(httpErrorMessage(value.code),value.code,value.retryAfterHeader())
                    value.request.url to readBoundedUtf8(value,maxBytes)
                }}
                if(continuation.isActive)result.fold(continuation::resume) { error ->
                    continuation.resumeWithException(mapReadError(error))
                }
            }
        })
    }

    internal suspend fun textWithValidatedRedirects(
        request: Request,
        maxBytes: Int = 2 * 1024 * 1024,
        maxRedirects: Int = 4,
        validateRedirect: (HttpUrl) -> Unit,
    ): String {
        val allowedRedirects = maxRedirects.coerceAtLeast(0)
        var currentRequest = request
        repeat(allowedRedirects + 1) { hop ->
            val step = suspendCancellableCoroutine<RedirectStep> { continuation ->
                if (continuation.context[SearchTransport.Key] != null && SearchSourcePolicy.forbiddenHost(currentRequest.url.host)) {
                    continuation.resumeWithException(SourceFailure("Источник исключён из глобального поиска"))
                    return@suspendCancellableCoroutine
                }
                val call = client.newCall(currentRequest)
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                if (e is SourceFailure || ru.nedotify.app.downloads.isMeteredDeferredError(e)) e
                                else SourceConnectionFailure("Сервис недоступен. Проверьте подключение и повторите", e)
                            )
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val result = runCatching {
                            response.use { value ->
                                if (value.code in REDIRECT_CODES) {
                                    val location = value.header("Location")?.takeIf(String::isNotBlank)
                                        ?: throw SourceFailure(httpErrorMessage(value.code), value.code, value.retryAfterHeader())
                                    if (hop >= allowedRedirects) {
                                        throw SourceFailure("Слишком много перенаправлений сервиса", value.code)
                                    }
                                    val next = currentRequest.url.resolve(location)
                                        ?: throw SourceFailure("Сервис вернул неверный адрес перенаправления", value.code)
                                    validateRedirect(next)
                                    RedirectStep.Next(next, value.code)
                                } else {
                                    if (!value.isSuccessful) {
                                        throw SourceFailure(httpErrorMessage(value.code), value.code, value.retryAfterHeader())
                                    }
                                    RedirectStep.Body(readBoundedUtf8(value, maxBytes))
                                }
                            }
                        }
                        if (continuation.isActive) {
                            result.fold(continuation::resume) { error ->
                                continuation.resumeWithException(mapReadError(error))
                            }
                        }
                    }
                })
            }
            when (step) {
                is RedirectStep.Body -> return step.text
                is RedirectStep.Next -> {
                    val nextBuilder = currentRequest.newBuilder().url(step.url)
                    if (step.url.scheme != currentRequest.url.scheme ||
                        step.url.host != currentRequest.url.host ||
                        step.url.port != currentRequest.url.port
                    ) {
                        nextBuilder.removeHeader("Authorization")
                        nextBuilder.removeHeader("Cookie")
                    }
                    val convertToGet = (step.code in setOf(301, 302) && currentRequest.method == "POST") ||
                        (step.code == 303 && currentRequest.method != "GET" && currentRequest.method != "HEAD")
                    if (convertToGet) {
                        nextBuilder.get()
                        nextBuilder.removeHeader("Transfer-Encoding")
                        nextBuilder.removeHeader("Content-Length")
                        nextBuilder.removeHeader("Content-Type")
                    }
                    currentRequest = nextBuilder.build()
                }
            }
        }
        throw SourceFailure("Слишком много перенаправлений сервиса")
    }

    internal suspend fun oauthJson(
        request: Request,
        maxBytes: Int = ProviderPayload.DEFAULT_MAX_BYTES,
    ): JSONObject {
        val body = suspendCancellableCoroutine<String> { continuation ->
            if (continuation.context[SearchTransport.Key] != null && SearchSourcePolicy.forbiddenHost(request.url.host)) {
                continuation.resumeWithException(SourceFailure("Источник исключён из глобального поиска"))
                return@suspendCancellableCoroutine
            }
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            if (e is SourceFailure || ru.nedotify.app.downloads.isMeteredDeferredError(e)) e
                            else SourceConnectionFailure("Сервис недоступен. Проверьте подключение и повторите", e)
                        )
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { value ->
                            if (value.code == 400) {
                                val oauthError = value.body?.let { readBoundedUtf8OrNull(it, OAUTH_ERROR_MAX_BYTES) }
                                    ?.let { raw ->
                                        runCatching {
                                            ProviderPayload.parse(raw).optText("error").trim().lowercase(Locale.ROOT)
                                                .ifBlank { null }
                                        }.getOrNull()
                                    }
                                throw OAuthFailure("Сервис ответил HTTP 400", 400, oauthError, value.retryAfterHeader())
                            }
                            if (!value.isSuccessful) {
                                throw SourceFailure(httpErrorMessage(value.code), value.code, value.retryAfterHeader())
                            }
                            readBoundedUtf8(value, maxBytes)
                        }
                    }
                    if (continuation.isActive) {
                        result.fold(continuation::resume) { error ->
                            continuation.resumeWithException(mapReadError(error))
                        }
                    }
                }
            })
        }
        return ProviderPayload.parse(body)
    }

    private fun httpErrorMessage(code: Int): String = when (code) {
        401 -> "Срок входа истёк. Подключите сервис заново"
        403 -> "Сервис ограничил доступ для этого аккаунта или приложения"
        429 -> "Слишком много запросов. Повторите позже"
        else -> "Сервис ответил HTTP $code"
    }

    private fun mapReadError(error: Throwable): Throwable = when (error) {
        is SourceFailure -> error
        is IOException -> if (ru.nedotify.app.downloads.isMeteredDeferredError(error)) error
            else SourceConnectionFailure("Не удалось прочитать ответ сервиса", error)
        else -> error
    }

    private fun readBoundedUtf8(response: Response, maxBytes: Int): String {
        val body = response.body ?: throw SourceFailure("Сервис вернул пустой ответ")
        if (body.contentLength() > maxBytes) throw SourceFailure("Ответ сервиса слишком большой")
        return body.byteStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (output.size() + n > maxBytes) throw SourceFailure("Ответ сервиса слишком большой")
                output.write(buffer, 0, n)
            }
            output.toString("UTF-8")
        }
    }

    private fun readBoundedUtf8OrNull(body: ResponseBody, limit: Int): String? {
        if (body.contentLength() > limit) return null
        return runCatching {
            body.byteStream().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(minOf(limit, 8192))
                while (true) {
                    val remaining = limit - output.size()
                    if (remaining <= 0) {
                        return@runCatching if (input.read() < 0) output.toString("UTF-8") else null
                    }
                    val n = input.read(buffer, 0, minOf(buffer.size, remaining))
                    if (n < 0) break
                    output.write(buffer, 0, n)
                }
                output.toString("UTF-8")
            }
        }.getOrNull()
    }

    private companion object {
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        const val OAUTH_ERROR_MAX_BYTES = 8 * 1024
    }
}
