package com.sahl.maps.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Shared lightweight zero-dependency HTTP helper with coroutine cancellation support
 * and bounded transient 5xx/timeout retries.
 */
object SahlHttpClient {

    data class Response(
        val code: Int,
        val body: String
    )

    suspend fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
        connectTimeoutMs: Int = 6_000,
        readTimeoutMs: Int = 8_000,
        maxRetries: Int = 1
    ): Response {
        var attempt = 0
        while (true) {
            try {
                val res = executeOnce(url, method, headers, body, connectTimeoutMs, readTimeoutMs)
                if (res.code in 500..599 && attempt < maxRetries) {
                    attempt++
                    delay(250L * attempt)
                    continue
                }
                return res
            } catch (e: SocketTimeoutException) {
                if (attempt < maxRetries) {
                    attempt++
                    delay(250L * attempt)
                    continue
                }
                throw e
            }
        }
    }

    private suspend fun executeOnce(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): Response = suspendCancellableCoroutine { cont ->
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
            }
        }
        cont.invokeOnCancellation {
            runCatching { conn.disconnect() }
        }
        try {
            if (body != null) {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body)
                    writer.flush()
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()
            if (cont.isActive) cont.resume(Response(code, text))
        } catch (t: Throwable) {
            if (cont.isActive) cont.resumeWithException(t)
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}
