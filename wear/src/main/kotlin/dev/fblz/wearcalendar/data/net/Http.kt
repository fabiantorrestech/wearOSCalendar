package dev.fblz.wearcalendar.data.net

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A finished HTTP exchange. [body] is empty for 304 Not Modified. */
class HttpResponse(val code: Int, val body: String, private val headers: Map<String?, List<String>>) {
    val isSuccess: Boolean get() = code in 200..299

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

/** Non-2xx answer the caller didn't expect. */
class HttpException(val code: Int, val body: String) : IOException("HTTP $code: ${body.take(300)}")

/**
 * Minimal blocking HTTP over HttpURLConnection: Google and Microsoft need only GET, form POST,
 * JSON POST and DELETE,
 * so no extra library. Call from Dispatchers.IO.
 */
object Http {
    private const val TIMEOUT_MILLIS = 20_000

    fun get(url: String, headers: Map<String, String> = emptyMap()): HttpResponse =
        exchange(url, "GET", headers, body = null)

    fun postForm(url: String, form: Map<String, String>): HttpResponse {
        val body = form.entries.joinToString("&") { (key, value) ->
            "${encode(key)}=${encode(value)}"
        }
        return exchange(url, "POST", mapOf("Content-Type" to "application/x-www-form-urlencoded"), body)
    }

    fun postJson(url: String, json: String, headers: Map<String, String> = emptyMap()): HttpResponse =
        exchange(url, "POST", headers + ("Content-Type" to "application/json; charset=utf-8"), json)

    fun delete(url: String, headers: Map<String, String> = emptyMap()): HttpResponse =
        exchange(url, "DELETE", headers, body = null)

    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun exchange(url: String, method: String, headers: Map<String, String>, body: String?): HttpResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            connection.setRequestProperty("Accept", "application/json")
            headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            if (body != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..399) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return HttpResponse(code, text, connection.headerFields)
        } finally {
            connection.disconnect()
        }
    }
}
