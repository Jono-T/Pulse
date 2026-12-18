package com.example.security

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The only code in Pulse that opens a network connection. It accepts HTTPS URLs on
 * [ALLOWED_HOST] (Gemini, including the upload URLs it hands back) or, when the caller passes
 * it, the one backup host the user typed into Settings. It follows no redirects, sends no
 * cookies or caches, and caps the response size. The caller must have checked that the user
 * turned online analysis on.
 */
object NetworkGate {
    const val ALLOWED_HOST = "generativelanguage.googleapis.com"
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

    class HttpError(val code: Int, val body: String) : IOException("HTTP $code")

    class Response(val code: Int, val body: String, private val headers: Map<String?, List<String>>) {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    }

    fun checkUrl(url: String, host: String = ALLOWED_HOST): URL {
        val u = URL(url)
        require(u.protocol == "https" && u.host.equals(host, ignoreCase = true) && u.userInfo == null && (u.port == -1 || u.port == 443)) {
            "Blocked request to ${u.host}"
        }
        return u
    }

    suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        body: String,
        readTimeoutMs: Int = 120_000,
        host: String = ALLOWED_HOST
    ): String =
        request("POST", url, headers, body.toByteArray(Charsets.UTF_8), "application/json; charset=utf-8", readTimeoutMs, host).body

    suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray? = null,
        contentType: String? = null,
        readTimeoutMs: Int = 120_000,
        host: String = ALLOWED_HOST
    ): Response = withContext(Dispatchers.IO) {
        val conn = open(method, url, headers, host)
        conn.readTimeout = readTimeoutMs
        try {
            if (body != null) {
                conn.doOutput = true
                contentType?.let { conn.setRequestProperty("Content-Type", it) }
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            finish(conn)
        } finally {
            conn.disconnect()
        }
    }

    /** Streams [file] as the request body, reporting progress 0..1. */
    suspend fun uploadFile(
        url: String,
        headers: Map<String, String>,
        file: File,
        host: String = ALLOWED_HOST,
        prefix: ByteArray = ByteArray(0),
        suffix: ByteArray = ByteArray(0),
        contentType: String? = null,
        onProgress: (Float) -> Unit = {}
    ): Response = withContext(Dispatchers.IO) {
        val conn = open("POST", url, headers, host)
        conn.readTimeout = 600_000
        try {
            val total = file.length()
            conn.doOutput = true
            contentType?.let { conn.setRequestProperty("Content-Type", it) }
            conn.setFixedLengthStreamingMode(prefix.size + total + suffix.size)
            conn.outputStream.use { out ->
                out.write(prefix)
                file.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var sent = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        if (total > 0) onProgress(sent.toFloat() / total)
                    }
                }
                out.write(suffix)
            }
            finish(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun open(method: String, url: String, headers: Map<String, String>, host: String): HttpsURLConnection {
        val conn = checkUrl(url, host).openConnection() as HttpsURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20_000
        conn.readTimeout = 120_000
        conn.useCaches = false
        conn.instanceFollowRedirects = false
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        return conn
    }

    private fun finish(conn: HttpsURLConnection): Response {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.use { readCapped(it) } ?: ""
        if (code !in 200..299) throw HttpError(code, text.take(500))
        return Response(code, text, conn.headerFields)
    }

    private fun readCapped(input: java.io.InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_RESPONSE_BYTES) throw IOException("Response too large")
            out.write(buf, 0, n)
        }
        return out.toString("UTF-8")
    }
}
