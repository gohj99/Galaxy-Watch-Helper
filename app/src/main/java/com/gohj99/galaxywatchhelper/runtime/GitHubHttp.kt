package com.gohj99.galaxywatchhelper.runtime

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Anonymous GitHub requests, including fresh signed release-asset redirects. */
internal object GitHubHttp {
    fun open(source: String): HttpURLConnection {
        var lastFailure: Exception? = null
        for (attempt in 0..1) {
            var target = if (attempt == 0) source else source +
                (if ('?' in source) "&" else "?") + "gwh_request=" + System.currentTimeMillis()
            for (redirect in 0..6) {
                val url = URL(target)
                check(url.protocol == "https" && url.userInfo == null) { "HTTPS is required for downloads" }
                val connection = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = false
                    useCaches = false
                    setRequestProperty("User-Agent", "GalaxyWatchHelper-Android (+https://github.com/gohj99/Galaxy-Watch-Helper)")
                    setRequestProperty("Accept", if (url.host.startsWith("api.github.")) "application/vnd.github+json" else "*/*")
                    setRequestProperty("Cache-Control", "no-cache, no-store")
                    setRequestProperty("Pragma", "no-cache")
                }
                val code = try { connection.responseCode } catch (error: Exception) {
                    connection.disconnect()
                    throw error
                }
                if (code in 200..299) return connection
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location")
                    connection.disconnect()
                    check(redirect < 6 && !location.isNullOrBlank()) { "GitHub returned an invalid redirect" }
                    target = URL(url, location).toString()
                    continue
                }
                val failure = failure(connection, source)
                connection.disconnect()
                // A cached GitHub redirect can contain an expired signed CDN URL.
                // Retry the original URL once, asking caches for a fresh redirect.
                if (attempt == 0 && code in listOf(401, 403) && url.host.endsWith(".githubusercontent.com")) {
                    lastFailure = failure
                    break
                }
                throw failure
            }
        }
        throw lastFailure ?: IllegalStateException("GitHub download failed")
    }

    private fun failure(connection: HttpURLConnection, source: String): Exception {
        val code = connection.responseCode
        val message = try {
            val bytes = ByteArray(4096)
            val count = connection.errorStream?.use { it.read(bytes) } ?: -1
            if (count > 0) JSONObject(String(bytes, 0, count, Charsets.UTF_8)).optString("message").take(200) else ""
        } catch (_: Exception) { "" }
        val rateLimited = connection.getHeaderField("X-RateLimit-Remaining") == "0"
        val detail = when {
            rateLimited -> "anonymous API rate limit reached; retry later"
            message.isNotBlank() -> message
            code == 401 -> "request rejected; public release downloads do not require a GitHub token"
            else -> connection.responseMessage.orEmpty()
        }
        // Do not include signed CDN query strings or response bodies in the UI.
        val original = URL(source)
        return IllegalStateException("HTTP $code at ${connection.url.host} for ${original.host}${original.path}: $detail")
    }
}
