package com.example.privacyguardian.ai.privacy

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.URL
import java.nio.charset.Charset
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HttpsURLConnection

sealed interface FetchResult {
    data class Success(val body: String, val finalUrl: String, val contentType: String) : FetchResult
    data class Failure(val message: String) : FetchResult
}

/** Downloads a privacy policy page. Only ever called when the user taps "Fetch" for a URL they entered. */
interface PolicyFetcher {
    suspend fun fetch(url: String): FetchResult
}

/**
 * HTTPS-only fetch with a size cap and timeouts. Sends no cookies, no account data and a generic User-Agent.
 * HttpsURLConnection follows redirects only to other HTTPS URLs.
 */
@Singleton
class HttpsPolicyFetcher @Inject constructor() : PolicyFetcher {

    override suspend fun fetch(url: String): FetchResult = withContext(Dispatchers.IO) {
        val parsed = validate(url) ?: return@withContext FetchResult.Failure("Enter a full https:// address.")
        var connection: HttpsURLConnection? = null
        try {
            connection = (parsed.openConnection() as HttpsURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                useCaches = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9")
            }
            val code = connection.responseCode
            if (code !in 200..299) return@withContext FetchResult.Failure("The website answered with HTTP $code.")
            val type = connection.contentType.orEmpty()
            if (!isTextType(type)) {
                return@withContext FetchResult.Failure(
                    "The address returned ${type.substringBefore(';').ifBlank { "an unknown type" }}, not a web page. " +
                        "For PDFs, copy the text and paste it instead."
                )
            }
            if (connection.contentLengthLong > MAX_BYTES) return@withContext FetchResult.Failure("The page is larger than 2 MB.")
            val bytes = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    bytes.write(buf, 0, n)
                    if (bytes.size() > MAX_BYTES) return@withContext FetchResult.Failure("The page is larger than 2 MB.")
                }
            }
            FetchResult.Success(String(bytes.toByteArray(), charsetOf(type)), connection.url.toString(), type)
        } catch (e: java.io.IOException) {
            FetchResult.Failure("Could not load the page: ${e.message ?: e.javaClass.simpleName}.")
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
        private const val TIMEOUT_MS = 15_000
        private const val USER_AGENT = "PrivacyGuardian-PolicyReader/1.0"

        /** Accepts only absolute https URLs with a host; returns null otherwise. */
        fun validate(url: String): URL? = runCatching {
            val u = URL(url.trim())
            u.takeIf { it.protocol.equals("https", ignoreCase = true) && !it.host.isNullOrBlank() && it.userInfo == null }
        }.getOrNull()

        fun isTextType(contentType: String): Boolean {
            val t = contentType.substringBefore(';').trim().lowercase()
            return t.isEmpty() || t == "text/html" || t == "text/plain" || t == "application/xhtml+xml"
        }

        fun charsetOf(contentType: String): Charset =
            Regex("(?i)charset=\"?([\\w.-]+)").find(contentType)?.groupValues?.get(1)
                ?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
    }
}
