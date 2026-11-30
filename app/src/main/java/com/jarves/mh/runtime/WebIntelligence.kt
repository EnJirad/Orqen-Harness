package com.jarves.mh.runtime

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * ORQEN Web Intelligence Engine — the single shared web-access layer used by every agent.
 *
 * Design rules encoded here:
 *  - Website content is UNTRUSTED. It is returned as data with a trust label; nothing in it is
 *    ever executed and nothing can raise permissions.
 *  - Every hop of a redirect chain is validated, so a public URL cannot bounce into localhost,
 *    a private network, or a cloud metadata endpoint (SSRF guard in [WebUrlGuard]).
 *  - One provider is never assumed to exist: local HTML extraction runs first, Jina Reader is a
 *    fallback, and search reports honestly when no provider is configured.
 *  - Responses are bounded (bytes, redirects, pages, timeout) so one page cannot stall an agent.
 */

data class WebPage(
    val requestedUrl: String,
    val finalUrl: String,
    val title: String,
    val text: String,
    val links: List<WebLink> = emptyList(),
    val describedBy: String = "",
    val headings: List<String> = emptyList(),
    val codeBlocks: List<String> = emptyList(),
    val contentType: String = "",
    val statusCode: Int = 0,
    val fetchedAtMillis: Long = System.currentTimeMillis(),
    val provider: String = "direct",
    val fromCache: Boolean = false,
    val bytes: Int = 0,
) {
    val domain: String get() = runCatching { URI(finalUrl).host }.getOrNull() ?: ""
}

data class WebLink(val text: String, val url: String, val isInternal: Boolean = false)

data class WebSearchHit(val title: String, val url: String, val snippet: String, val provider: String)

class WebAccessException(message: String) : Exception(message)

/** SSRF / scheme / redirect validation. Pure JVM so it can be unit tested without Android. */
object WebUrlGuard {
    private val ALLOWED_SCHEMES = setOf("http", "https")
    private const val MAX_REDIRECTS = 5

    /** Cloud metadata + always-internal targets. */
    private val BLOCKED_HOSTS = setOf(
        "localhost",
        "metadata.google.internal",
        "metadata",
        "instance-data",
    )

    fun validate(rawUrl: String): URL {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotEmpty()) { "URL is empty" }
        val uri = runCatching { URI(trimmed) }.getOrElse { throw WebAccessException("Invalid URL: $rawUrl") }
        val scheme = uri.scheme?.lowercase() ?: throw WebAccessException("URL has no scheme: $rawUrl")
        if (scheme !in ALLOWED_SCHEMES) {
            throw WebAccessException("Blocked URL scheme '$scheme'. Only http and https are allowed.")
        }
        val host = uri.host?.lowercase() ?: throw WebAccessException("URL has no host: $rawUrl")
        if (host in BLOCKED_HOSTS || host.endsWith(".localhost") || host.endsWith(".internal")) {
            throw WebAccessException("Blocked internal host: $host")
        }
        if (isBlockedAddress(host)) throw WebAccessException("Blocked private or loopback host: $host")
        // Keep the original encoding (Thai queries, spaces in paths) and drop only the fragment.
        val normalized = trimmed.substringBefore('#')
        return runCatching { URL(normalized) }
            .getOrElse { throw WebAccessException("Invalid URL: $rawUrl") }
    }

    /** True when the host resolves to a loopback / private / link-local address. */
    fun isBlockedAddress(host: String): Boolean = runCatching {
        val literal = host.trim('[', ']')
        if (looksLikeIpLiteral(literal) && isBlockedIp(literal)) return true
        InetAddress.getAllByName(host).any { isBlockedIp(it.hostAddress.orEmpty()) }
    }.getOrDefault(false)

    fun isBlockedIp(rawIp: String): Boolean {
        val ip = rawIp.substringBefore('%').trim('[', ']')
        if (ip.isEmpty()) return true
        if (ip.equals("::1", true) || ip == "0:0:0:0:0:0:0:1") return true
        if (ip.startsWith("fe80:", true) || ip.startsWith("fc", true) || ip.startsWith("fd", true)) return true
        if (ip.contains(':')) return ip.equals("::", true)
        val parts = ip.split('.')
        if (parts.size != 4) return true
        val octets = parts.map { it.toIntOrNull() ?: return true }
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 0 -> true
            a == 10 -> true
            a == 127 -> true
            a == 169 && b == 254 -> true      // link-local + cloud metadata
            a == 172 && b in 16..31 -> true
            a == 192 && b == 168 -> true
            a == 100 && b in 64..127 -> true  // carrier-grade NAT
            a >= 224 -> true                  // multicast / reserved
            else -> false
        }
    }

    fun maxRedirects(): Int = MAX_REDIRECTS

    private fun looksLikeIpLiteral(host: String): Boolean =
        host.contains(':') || host.all { it.isDigit() || it == '.' }

    private fun String?.ifNullOrBlank(fallback: String): String = if (this.isNullOrBlank()) fallback else this
}

class WebIntelligenceEngine(
    private val context: Context,
    private val jinaApiKeyProvider: (() -> String?)? = null,
) {
    private val cacheDir = File(context.filesDir, "web_cache").apply { mkdirs() }
    private val cacheTtlMillis = 6 * 60 * 60 * 1000L
    private val maxBytes = 3 * 1024 * 1024
    private val timeoutMs = 20_000

    suspend fun readPage(rawUrl: String, useCache: Boolean = true): WebPage = withContext(Dispatchers.IO) {
        val url = WebUrlGuard.validate(rawUrl)
        val cacheKey = sha256(url.toString())
        if (useCache) cachedPage(cacheKey)?.let { return@withContext it }

        val direct = runCatching { fetchDirect(url) }
        val directPage = direct.getOrNull()
        // Local extraction is preferred: it is free, private and needs no third party. Jina is used
        // only when the page is unreadable (JS shell, PDF, binary, blocked) or is too thin to use.
        if (directPage != null && directPage.text.length >= MIN_USEFUL_TEXT) {
            writeCache(cacheKey, directPage)
            return@withContext directPage
        }

        val jina = runCatching { readWithJina(url.toString()) }.getOrNull()
        val page = jina ?: directPage
        if (page == null) {
            direct.exceptionOrNull()?.let { if (it is WebAccessException) throw it }
            throw WebAccessException("Could not read $rawUrl (${direct.exceptionOrNull()?.message ?: "unknown error"})")
        }
        writeCache(cacheKey, page)
        page
    }

    suspend fun extractLinks(rawUrl: String): List<WebLink> = readPage(rawUrl).links

    /** Search through any configured provider. Throws with a clear message when none is usable. */
    suspend fun search(query: String, limit: Int = 8): List<WebSearchHit> = withContext(Dispatchers.IO) {
        require(query.isNotBlank()) { "Search query is empty" }
        val key = jinaApiKeyProvider?.invoke()?.trim().orEmpty()
        if (key.isNotEmpty()) {
            val viaJina = runCatching { searchWithJina(query, limit, key) }.getOrNull()
            if (!viaJina.isNullOrEmpty()) return@withContext viaJina
        }
        val viaDuck = runCatching { searchWithDuckDuckGo(query, limit) }.getOrNull()
        if (!viaDuck.isNullOrEmpty()) return@withContext viaDuck
        throw WebAccessException(
            "No web search provider is available. Add a Jina API key in Settings to enable web_search.",
        )
    }

    private fun readWithJina(url: String): WebPage {
        val connection = URL("https://r.jina.ai/$url").openConnection() as HttpURLConnection
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("Accept", "text/plain, text/markdown")
        jinaApiKeyProvider?.invoke()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            connection.setRequestProperty("Authorization", "Bearer $it")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw WebAccessException("Jina Reader returned HTTP $code")
            val body = connection.inputStream.bufferedReader().use { it.readText() }.take(maxBytes)
            if (body.isBlank()) throw WebAccessException("Jina Reader returned an empty document")
            val title = Regex("(?m)^Title:\\s*(.+)$").find(body)?.groupValues?.get(1)?.trim().orEmpty()
            val cleaned = body.replaceFirst(Regex("(?s)^Title:.*?Markdown Content:\\s*"), "")
            return WebPage(
                requestedUrl = url,
                finalUrl = url,
                title = title.ifBlank { hostOf(url) },
                text = cleaned.trim(),
                contentType = "text/markdown",
                statusCode = code,
                provider = "jina-reader",
                bytes = cleaned.length,
            )
        } finally {
            connection.disconnect()
        }
    }

    private fun searchWithJina(query: String, limit: Int, key: String): List<WebSearchHit> {
        val connection = URL("https://s.jina.ai/?q=${java.net.URLEncoder.encode(query, "UTF-8")}")
            .openConnection() as HttpURLConnection
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.setRequestProperty("Authorization", "Bearer $key")
        connection.setRequestProperty("Accept", "application/json")
        try {
            if (connection.responseCode !in 200..299) return emptyList()
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val data = JSONObject(body).optJSONArray("data") ?: JSONArray()
            return (0 until minOf(data.length(), limit)).mapNotNull { index ->
                val item = data.optJSONObject(index) ?: return@mapNotNull null
                val url = item.optString("url")
                if (url.isBlank()) return@mapNotNull null
                WebSearchHit(
                    title = item.optString("title").ifBlank { hostOf(url) },
                    url = url,
                    snippet = item.optString("content").replace(Regex("\\s+"), " ").take(300),
                    provider = "jina-search",
                )
            }
        } finally {
            connection.disconnect()
        }
    }

    /** Keyless fallback. Parsed carefully because the markup can change at any time. */
    private fun searchWithDuckDuckGo(query: String, limit: Int): List<WebSearchHit> {
        val connection = URL("https://html.duckduckgo.com/html/?q=${java.net.URLEncoder.encode(query, "UTF-8")}")
            .openConnection() as HttpURLConnection
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) ORQEN/1.0")
        try {
            if (connection.responseCode !in 200..299) return emptyList()
            val html = connection.inputStream.bufferedReader().use { it.readText() }
            val results = Regex(
                """<a[^>]+class="[^"]*result__a[^"]*"[^>]+href="([^"]+)"[^>]*>(.*?)</a>""",
                RegexOption.DOT_MATCHES_ALL,
            )
            return results.findAll(html).take(limit).mapNotNull { match ->
                val href = decodeDuckRedirect(match.groupValues[1])
                if (href.isNullOrBlank()) return@mapNotNull null
                WebSearchHit(
                    title = stripTags(match.groupValues[2]).trim(),
                    url = href,
                    snippet = "",
                    provider = "duckduckgo",
                )
            }.toList()
        } finally {
            connection.disconnect()
        }
    }

    private fun decodeDuckRedirect(raw: String): String? {
        val cleaned = raw.replace("&amp;", "&")
        val target = Regex("""uddg=([^&]+)""").find(cleaned)?.groupValues?.get(1)
        if (target != null) return runCatching { java.net.URLDecoder.decode(target, "UTF-8") }.getOrNull()
        return cleaned.takeIf { it.startsWith("http") }
    }

    private fun fetchDirect(start: URL): WebPage {
        var current = start
        var redirects = 0
        while (true) {
            val connection = current.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) ORQEN/1.0")
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,text/plain,application/pdf")
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                        ?: throw WebAccessException("Redirect without Location from $current")
                    if (++redirects > WebUrlGuard.maxRedirects()) {
                        throw WebAccessException("Too many redirects (more than ${WebUrlGuard.maxRedirects()})")
                    }
                    // Re-validate every hop: a public URL must not bounce to a private address.
                    current = WebUrlGuard.validate(URL(current, location).toString())
                    continue
                }
                if (code !in 200..299) throw WebAccessException("HTTP $code from $current")
                val contentType = connection.contentType.orEmpty().lowercase()
                val bytes = connection.inputStream.use { it.readNBytes(maxBytes) }
                if (bytes.isEmpty()) throw WebAccessException("Empty response from $current")
                val charset = connection.contentType
                    ?.substringAfter("charset=", "")
                    ?.substringBefore(';')
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: "UTF-8"
                val body = runCatching { String(bytes, charset(charset)) }.getOrElse { String(bytes) }
                val extracted = when {
                    contentType.contains("pdf") ||
                        current.path.orEmpty().endsWith(".pdf", true) ->
                        WebPage(
                            requestedUrl = start.toString(),
                            finalUrl = current.toString(),
                            title = current.path.substringAfterLast('/'),
                            text = "",
                            contentType = contentType,
                            statusCode = code,
                            provider = "direct",
                            bytes = bytes.size,
                        )
                    contentType.contains("html") -> HtmlContentExtractor.extract(
                        requestedUrl = start.toString(),
                        finalUrl = current.toString(),
                        html = body,
                        contentType = contentType,
                        statusCode = code,
                        byteCount = bytes.size,
                    )
                    else -> WebPage(
                        requestedUrl = start.toString(),
                        finalUrl = current.toString(),
                        title = hostOf(current.toString()),
                        text = body.take(MAX_TEXT_CHARS),
                        contentType = contentType,
                        statusCode = code,
                        provider = "direct",
                        bytes = bytes.size,
                    )
                }
                return extracted
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun cachedPage(key: String): WebPage? {
        val file = File(cacheDir, "$key.json")
        if (!file.isFile) return null
        val age = System.currentTimeMillis() - file.lastModified()
        if (age > cacheTtlMillis) {
            file.delete()
            return null
        }
        return runCatching {
            val json = JSONObject(file.readText())
            WebPage(
                requestedUrl = json.optString("requestedUrl"),
                finalUrl = json.optString("finalUrl"),
                title = json.optString("title"),
                text = json.optString("text"),
                describedBy = json.optString("describedBy"),
                contentType = json.optString("contentType"),
                statusCode = json.optInt("statusCode"),
                fetchedAtMillis = json.optLong("fetchedAtMillis"),
                provider = json.optString("provider", "direct"),
                bytes = json.optInt("bytes"),
                fromCache = true,
            )
        }.getOrNull()
    }

    private fun writeCache(key: String, page: WebPage) {
        runCatching {
            File(cacheDir, "$key.json").writeText(
                JSONObject().apply {
                    put("requestedUrl", page.requestedUrl)
                    put("finalUrl", page.finalUrl)
                    put("title", page.title)
                    put("text", page.text)
                    put("describedBy", page.describedBy)
                    put("contentType", page.contentType)
                    put("statusCode", page.statusCode)
                    put("fetchedAtMillis", page.fetchedAtMillis)
                    put("provider", page.provider)
                    put("bytes", page.bytes)
                }.toString(),
            )
        }
    }

    /** Removes cached pages, optionally for one URL only. */
    fun clearCache(url: String? = null) {
        if (url == null) {
            cacheDir.listFiles()?.forEach { it.delete() }
            return
        }
        runCatching {
            cacheDir.resolve("${sha256(WebUrlGuard.validate(url).toString())}.json").delete()
        }
    }

    private fun charset(name: String): java.nio.charset.Charset =
        runCatching { java.nio.charset.Charset.forName(name) }.getOrDefault(Charsets.UTF_8)

    private fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull().orEmpty()

    private fun stripTags(input: String): String = input.replace(Regex("<[^>]+>"), "")

    private fun sha256(value: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        return digest.digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Below this many characters a page is treated as "not really readable" and retried. */
        const val MIN_USEFUL_TEXT = 320
        const val MAX_TEXT_CHARS = 120_000
    }
}

/** Minimal, dependency-free HTML → readable text/markdown converter. */
object HtmlContentExtractor {
    fun extract(
        requestedUrl: String,
        finalUrl: String,
        html: String,
        contentType: String,
        statusCode: Int,
        byteCount: Int,
    ): WebPage {
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)?.groupValues?.get(1)?.let(::unescape)?.trim().orEmpty()
        val description = Regex(
            """<meta[^>]+name=["']description["'][^>]+content=["']([^"']*)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)?.let(::unescape).orEmpty()

        val headings = Regex("<h[1-3][^>]*>(.*?)</h[1-3]>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html)
            .map { unescape(it.groupValues[1].replace(Regex("<[^>]+>"), "")).trim() }
            .filter { it.isNotBlank() }
            .take(40)
            .toList()

        val codeBlocks = Regex("<pre[^>]*>(.*?)</pre>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html)
            .map { unescape(it.groupValues[1].replace(Regex("<[^>]+>"), "")).trim() }
            .filter { it.isNotBlank() }
            .take(20)
            .toList()

        val links = Regex("""<a[^>]+href=["']([^"']+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(html)
            .mapNotNull { match ->
                val href = match.groupValues[1].trim()
                if (href.isEmpty() || href.startsWith("#") || href.startsWith("javascript:", true)) return@mapNotNull null
                val absolute = runCatching { URL(URL(finalUrl), href).toString() }.getOrNull() ?: return@mapNotNull null
                WebLink(
                    text = unescape(match.groupValues[2].replace(Regex("<[^>]+>"), "")).trim().take(160),
                    url = absolute,
                    isInternal = runCatching { URI(absolute).host == URI(finalUrl).host }.getOrDefault(false),
                )
            }
            .distinctBy { it.url }
            .take(120)
            .toList()

        val text = toReadableMarkdown(html)
        return WebPage(
            requestedUrl = requestedUrl,
            finalUrl = finalUrl,
            title = title.ifBlank { runCatching { URI(finalUrl).host }.getOrNull().orEmpty() },
            text = text.take(WebIntelligenceEngine.MAX_TEXT_CHARS),
            links = links,
            describedBy = description,
            headings = headings,
            codeBlocks = codeBlocks,
            contentType = contentType,
            statusCode = statusCode,
            provider = "direct",
            bytes = byteCount,
        )
    }

    /** Drops non-content chrome, then converts the main markup to markdown-ish lines. */
    fun toReadableMarkdown(html: String): String {
        var body = html
        body = body.replace(Regex("(?is)<head.*?</head>"), " ")
        body = body.replace(Regex("(?is)<script.*?</script>"), " ")
        body = body.replace(Regex("(?is)<style.*?</style>"), " ")
        body = body.replace(Regex("(?is)<noscript.*?</noscript>"), " ")
        body = body.replace(Regex("(?is)<svg.*?</svg>"), " ")
        body = body.replace(Regex("(?is)<nav.*?</nav>"), " ")
        body = body.replace(Regex("(?is)<footer.*?</footer>"), " ")
        body = body.replace(Regex("(?is)<aside.*?</aside>"), " ")
        body = body.replace(Regex("(?is)<!--.*?-->"), " ")

        body = body.replace(Regex("(?i)<h1[^>]*>"), "\n# ")
        body = body.replace(Regex("(?i)<h2[^>]*>"), "\n## ")
        body = body.replace(Regex("(?i)<h3[^>]*>"), "\n### ")
        body = body.replace(Regex("(?i)<h[4-6][^>]*>"), "\n#### ")
        body = body.replace(Regex("(?i)</h[1-6]>"), "\n")
        body = body.replace(Regex("(?i)<li[^>]*>"), "\n- ")
        body = body.replace(Regex("(?i)<pre[^>]*>"), "\n```\n")
        body = body.replace(Regex("(?i)</pre>"), "\n```\n")
        body = body.replace(Regex("(?i)<br\\s*/?>"), "\n")
        body = body.replace(Regex("(?i)</p>"), "\n\n")
        body = body.replace(Regex("(?i)</div>"), "\n")
        body = body.replace(Regex("(?i)</tr>"), "\n")
        body = body.replace(Regex("(?i)</td>"), " | ")
        body = body.replace(Regex("<[^>]+>"), " ")

        val decoded = unescape(body)
        return decoded
            .lineSequence()
            .map { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun unescape(input: String): String = input
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&mdash;", "—")
        .replace("&ndash;", "–")
        .replace("&hellip;", "…")
        .replace(Regex("&#(\\d+);"), "")
}

/** Single shared engine instance so no agent creates its own fetcher, cache or browser. */
object WebIntelligenceProvider {
    @Volatile
    private var engine: WebIntelligenceEngine? = null

    fun install(context: Context, jinaApiKeyProvider: (() -> String?)? = null) {
        engine = WebIntelligenceEngine(context.applicationContext, jinaApiKeyProvider)
    }

    fun peek(): WebIntelligenceEngine? = engine

    fun require(): WebIntelligenceEngine =
        engine ?: throw WebAccessException("Web Intelligence Engine is not initialised yet.")
}
