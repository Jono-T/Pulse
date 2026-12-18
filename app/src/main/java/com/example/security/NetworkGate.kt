package com.example.security

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The only code in Pulse that opens a network connection. It accepts HTTPS URLs on
 * [ALLOWED_HOST] only, sends no cookies or caches, and caps the response size. The caller must
 * have checked that the user turned online analysis on.
 */
object NetworkGate {
    const val ALLOWED_HOST = "generativelanguage.googleapis.com"
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

    class HttpError(val code: Int, val body: String) : IOException("HTTP $code")

    suspend fun postJson(url: String, headers: Map<String, String>, body: String): String = withContext(Dispatchers.IO) {
        val u = URL(url)
        require(u.protocol == "https" && u.host == ALLOWED_HOST && (u.port == -1 || u.port == 443)) {
            "Blocked request to ${u.host}"
        }
        val conn = u.openConnection() as HttpsURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 120_000
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { readCapped(it) } ?: ""
            if (code !in 200..299) throw HttpError(code, text.take(500))
            text
        } finally {
            conn.disconnect()
        }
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
