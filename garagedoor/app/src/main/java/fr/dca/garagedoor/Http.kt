package fr.dca.garagedoor

import java.net.HttpURLConnection
import java.net.URL

data class HttpResult(val code: Int, val body: String, val cookies: List<String>)

object Http {
    private const val UA = "Mozilla/5.0 (compatible; GarageDoor/1.0)"

    fun request(
        url: String,
        method: String = "GET",
        body: String? = null,
        contentType: String? = null,
        cookie: String? = null,
        headers: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 10_000,
        readTimeoutMs: Int = 15_000,
    ): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            conn.setRequestProperty("Accept", "application/json")
            if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
            if (!cookie.isNullOrEmpty()) conn.setRequestProperty("Cookie", cookie)
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            val cookies = conn.headerFields.entries
                .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
                .flatMap { it.value }
                .map { it.substringBefore(';').trim() }
                .filter { it.isNotEmpty() }
            return HttpResult(code, text, cookies)
        } finally {
            conn.disconnect()
        }
    }
}
