package com.xgate.android.core

import com.xgate.android.model.ProxyProtocol
import com.xgate.android.model.ServerNode
import com.xgate.android.model.SubscriptionInfo
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

object SubscriptionParser {

    const val DEFAULT_SUBSCRIPTION_URL = ""
    const val MAX_RESPONSE_BYTES = 5 * 1024 * 1024
    const val MAX_NODES = 2_000
    const val MAX_REDIRECTS = 5

    private val directClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    fun isSafeRedirect(fromUrl: String, toUrl: String, allowInsecureHttp: Boolean): Boolean {
        val fromScheme = runCatching { URI(fromUrl).scheme?.lowercase() }.getOrNull() ?: return false
        val toScheme = runCatching { URI(toUrl).scheme?.lowercase() }.getOrNull() ?: return false
        if (toScheme != "http" && toScheme != "https") return false
        if (!allowInsecureHttp && toScheme != "https") return false
        if (fromScheme == "https" && toScheme == "http" && !allowInsecureHttp) return false
        return true
    }

    fun fetchAndParse(url: String, allowInsecureHttp: Boolean = false): SubscriptionInfo {
        var currentUrl = url.trim()
        require(currentUrl.startsWith("http://", true) || currentUrl.startsWith("https://", true)) {
            "Enter a valid https:// subscription link."
        }
        require(allowInsecureHttp || currentUrl.startsWith("https://", true)) {
            "Plain http:// subscription links are blocked to prevent hijacking on untrusted networks. Use https://."
        }

        for (hop in 0..MAX_REDIRECTS) {
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "XGate-Android/1.7.0")
                .get()
                .build()

            directClient.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) {
                    val location = resp.header("Location")?.trim().orEmpty()
                    if (location.isBlank() || hop == MAX_REDIRECTS) {
                        throw IllegalStateException("Subscription server returned too many redirects.")
                    }
                    val resolved = URI(currentUrl).resolve(location).toString()
                    if (!isSafeRedirect(currentUrl, resolved, allowInsecureHttp)) {
                        throw IllegalStateException("Subscription redirect attempted an unsafe scheme downgrade.")
                    }
                    currentUrl = resolved
                    return@use
                }
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Subscription server returned HTTP ${resp.code}")
                }
                val respBody = resp.body ?: throw IllegalStateException("Subscription server returned an empty response.")
                val contentLength = respBody.contentLength()
                if (contentLength > MAX_RESPONSE_BYTES) {
                    throw IllegalStateException("Subscription response exceeded the 5 MB safety limit.")
                }
                val bytes = respBody.byteStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_RESPONSE_BYTES) {
                            throw IllegalStateException("Subscription response exceeded the 5 MB safety limit.")
                        }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                val body = String(bytes, StandardCharsets.UTF_8).trim()
                val userInfoHeader = resp.headers("Subscription-Userinfo").joinToString(";")
                val parsedMeta = parseUserInfo(userInfoHeader)
                val rawExpire = parsedMeta["expire"] ?: 0L
                val normalizedExpire = if (rawExpire > 10_000_000_000L) rawExpire / 1000L else rawExpire
                val planTitle = parseProfileTitle(resp.header("profile-title"))
                val nodes = parseSubscriptionText(body).take(MAX_NODES)
                if (nodes.isEmpty()) {
                    throw IllegalStateException("No supported VLESS, Shadowsocks, Trojan, or VMess nodes were found.")
                }
                return SubscriptionInfo(
                    url = url.trim(),
                    lastSyncedUnix = System.currentTimeMillis() / 1000L,
                    uploadBytes = parsedMeta["upload"] ?: 0L,
                    downloadBytes = parsedMeta["download"] ?: 0L,
                    totalBytes = parsedMeta["total"] ?: 0L,
                    expireUnix = normalizedExpire,
                    nodes = nodes,
                    planName = planTitle
                )
            }
        }
        throw IllegalStateException("Subscription server returned too many redirects.")
    }

    fun sanitizeDisplayName(raw: String, maxLen: Int = 128): String {
        val cleaned = buildString(raw.length.coerceAtMost(maxLen * 2)) {
            for (ch in raw) {
                if (ch == '\r' || ch == '\n' || ch == '\t') {
                    append(' ')
                } else if (ch.isISOControl() || ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069') {
                    continue
                } else {
                    append(ch)
                }
            }
        }.trim().replace(Regex("\\s{2,}"), " ")
        return if (cleaned.length > maxLen) cleaned.take(maxLen).trimEnd() else cleaned
    }

    private fun parseProfileTitle(raw: String?): String {
        val t = raw?.trim().orEmpty()
        if (t.isBlank()) return ""
        if (t.startsWith("base64:", ignoreCase = true)) {
            val decoded = tryDecodeBase64(t.substring("base64:".length))
            if (!decoded.isNullOrBlank()) return sanitizeDisplayName(decoded)
        }
        return sanitizeDisplayName(t)
    }

    private fun parseUserInfo(header: String): Map<String, Long> {
        val map = mutableMapOf<String, Long>()
        header.split(';').forEach { part ->
            val kv = part.trim().split('=', limit = 2)
            if (kv.size == 2) {
                val rawVal = kv[1].trim()
                val parsed = rawVal.toLongOrNull() ?: rawVal.toDoubleOrNull()?.toLong()
                if (parsed != null && parsed >= 0L) {
                    map[kv[0].trim().lowercase()] = parsed
                }
            }
        }
        return map
    }

    fun parseSubscriptionText(raw: String): List<ServerNode> {
        var text = raw.trim()
        if (!text.contains("://")) {
            val decoded = tryDecodeBase64(text)
            if (!decoded.isNullOrBlank() && decoded.contains("://")) {
                text = decoded
            }
        }
        val out = ArrayList<ServerNode>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val parsed = tryParseUri(trimmed)
            if (parsed != null) {
                out.add(parsed)
                if (out.size >= MAX_NODES) break
            }
        }
        return out
    }

    fun tryParseUri(line: String): ServerNode? {
        val t = line.trim()
        return when {
            t.startsWith("vless://", true) -> parseVless(t)
            t.startsWith("ss://", true) -> parseShadowsocks(t)
            t.startsWith("trojan://", true) -> parseTrojan(t)
            t.startsWith("vmess://", true) -> parseVmess(t)
            else -> null
        }
    }

    private fun isValidPort(port: Int): Boolean = port in 1..65535

    private fun extractExplicitPort(rawUri: String): Int? {
        val schemeEnd = rawUri.indexOf("://")
        if (schemeEnd < 0) return null
        val rest = rawUri.substring(schemeEnd + 3)
        val end = rest.indexOfAny(charArrayOf('/', '?', '#'))
        val authority = if (end >= 0) rest.substring(0, end) else rest
        val at = authority.lastIndexOf('@')
        val hostPort = if (at >= 0) authority.substring(at + 1) else authority
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close < 0) return null
            val after = hostPort.substring(close + 1)
            if (after.isEmpty()) return null
            if (!after.startsWith(":")) return -1
            return after.substring(1).toIntOrNull() ?: -1
        }
        val colon = hostPort.lastIndexOf(':')
        if (colon < 0) return null
        return hostPort.substring(colon + 1).toIntOrNull() ?: -1
    }

    private fun parseVless(raw: String): ServerNode? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val explicitPort = extractExplicitPort(raw)
        val port = explicitPort ?: if (uri.port > 0) uri.port else 443
        if (!isValidPort(port)) return null
        val q = parseQuery(uri.rawQuery)
        val remark = sanitizeDisplayName(unescape(uri.rawFragment)).ifBlank { "$host:$port" }
        val userInfo = unescape(uri.rawUserInfo)

        return ServerNode(
            id = stableId(raw),
            name = remark,
            protocol = ProxyProtocol.VLESS,
            host = host,
            port = port,
            rawUri = raw,
            uuidOrPassword = userInfo,
            encryption = q["encryption"] ?: "none",
            flow = q["flow"] ?: "",
            network = (q["type"] ?: "tcp").lowercase(),
            security = (q["security"] ?: "none").lowercase(),
            sni = q["sni"] ?: "",
            fingerprint = q["fp"] ?: "chrome",
            realityPublicKey = q["pbk"] ?: "",
            realityShortId = q["sid"] ?: "",
            realitySpiderX = q["spx"] ?: "/",
            alpn = q["alpn"] ?: "",
            wsHost = q["host"] ?: "",
            wsPath = q["path"] ?: "/",
            grpcServiceName = q["serviceName"] ?: "",
            allowInsecure = (q["allowInsecure"] ?: "") in setOf("1", "true"),
            pinnedPeerCertSha256 = q["pcs"] ?: "",
            verifyPeerCertByName = q["vcn"] ?: ""
        )
    }

    private fun parseShadowsocks(raw: String): ServerNode? {
        var body = raw.substring("ss://".length)
        var remark = ""
        val hashIdx = body.indexOf('#')
        if (hashIdx >= 0) {
            remark = unescape(body.substring(hashIdx + 1))
            body = body.substring(0, hashIdx)
        }

        var queryStr = ""
        val qIdx = body.indexOf('?')
        if (qIdx >= 0) {
            queryStr = body.substring(qIdx + 1)
            body = body.substring(0, qIdx)
        }

        val methodAndPass: String
        val hostPort: String

        val atIdx = body.lastIndexOf('@')
        if (atIdx >= 0) {
            val userPart = unescape(body.substring(0, atIdx))
            hostPort = body.substring(atIdx + 1)
            methodAndPass = if (userPart.contains(':')) userPart else (tryDecodeBase64(userPart) ?: userPart)
        } else {
            val decoded = tryDecodeBase64(body) ?: return null
            val at2 = decoded.lastIndexOf('@')
            if (at2 < 0) return null
            methodAndPass = decoded.substring(0, at2)
            hostPort = decoded.substring(at2 + 1)
        }

        val firstColon = methodAndPass.indexOf(':')
        if (firstColon <= 0) return null
        val method = methodAndPass.substring(0, firstColon)
        val password = methodAndPass.substring(firstColon + 1)

        val (host, port) = splitHostPort(hostPort) ?: return null
        if (host.isBlank() || !isValidPort(port)) return null
        val q = parseQuery(queryStr)

        return ServerNode(
            id = stableId(raw),
            name = sanitizeDisplayName(remark).ifBlank { "$host:$port" },
            protocol = ProxyProtocol.SHADOWSOCKS,
            host = host,
            port = port,
            rawUri = raw,
            ssMethod = method,
            ssPlugin = q["plugin"] ?: "",
            uuidOrPassword = password,
            network = (q["type"] ?: "tcp").lowercase(),
            security = (q["security"] ?: "none").lowercase(),
            wsHost = q["host"] ?: "",
            wsPath = q["path"] ?: "/"
        )
    }

    private fun parseTrojan(raw: String): ServerNode? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val explicitPort = extractExplicitPort(raw)
        val port = explicitPort ?: if (uri.port > 0) uri.port else 443
        if (!isValidPort(port)) return null
        val q = parseQuery(uri.rawQuery)
        val remark = sanitizeDisplayName(unescape(uri.rawFragment)).ifBlank { "$host:$port" }

        return ServerNode(
            id = stableId(raw),
            name = remark,
            protocol = ProxyProtocol.TROJAN,
            host = host,
            port = port,
            rawUri = raw,
            uuidOrPassword = unescape(uri.rawUserInfo),
            network = (q["type"] ?: "tcp").lowercase(),
            security = (q["security"] ?: "tls").lowercase(),
            sni = q["sni"] ?: host,
            fingerprint = q["fp"] ?: "chrome",
            alpn = q["alpn"] ?: "",
            wsHost = q["host"] ?: "",
            wsPath = q["path"] ?: "/",
            grpcServiceName = q["serviceName"] ?: "",
            allowInsecure = (q["allowInsecure"] ?: "") in setOf("1", "true"),
            pinnedPeerCertSha256 = q["pcs"] ?: "",
            verifyPeerCertByName = q["vcn"] ?: ""
        )
    }

    private fun parseVmess(raw: String): ServerNode? {
        val b64 = raw.substring("vmess://".length).trim()
        val jsonStr = tryDecodeBase64(b64) ?: return null
        return runCatching {
            val r = JSONObject(jsonStr)
            val host = r.optString("add", "")
            if (host.isBlank()) return@runCatching null
            val port = r.opt("port")?.toString()?.toIntOrNull() ?: return@runCatching null
            if (!isValidPort(port)) return@runCatching null
            val aid = r.opt("aid")?.toString()?.toIntOrNull() ?: 0
            ServerNode(
                id = stableId(raw),
                name = sanitizeDisplayName(r.optString("ps", "$host:$port")).ifBlank { "$host:$port" },
                protocol = ProxyProtocol.VMESS,
                host = host,
                port = port,
                rawUri = raw,
                uuidOrPassword = r.optString("id", ""),
                alterId = aid,
                encryption = r.optString("scy", "auto"),
                network = r.optString("net", "tcp").lowercase(),
                security = if (r.optString("tls", "none").equals("tls", true)) "tls" else "none",
                sni = r.optString("sni", ""),
                wsHost = r.optString("host", ""),
                wsPath = r.optString("path", "/")
            )
        }.getOrNull()
    }

    private fun splitHostPort(input: String): Pair<String, Int>? {
        val clean = input.trim().trimEnd('/')
        if (clean.startsWith("[")) {
            val close = clean.indexOf(']')
            if (close < 0) return null
            val host = clean.substring(1, close)
            val port = clean.substring(close + 1).trimStart(':').toIntOrNull() ?: return null
            return host to port
        }
        val colon = clean.lastIndexOf(':')
        if (colon <= 0) return null
        val host = clean.substring(0, colon)
        val port = clean.substring(colon + 1).toIntOrNull() ?: return null
        return host to port
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val map = mutableMapOf<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            if (idx >= 0) {
                val k = unescape(pair.substring(0, idx))
                val v = unescape(pair.substring(idx + 1))
                map[k] = v
            }
        }
        return map
    }

    private fun unescape(value: String?): String {
        if (value.isNullOrEmpty()) return ""
        return runCatching {
            URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(value).trim()
    }

    private fun tryDecodeBase64(input: String): String? {
        return runCatching {
            var s = input.trim().replace('-', '+').replace('_', '/').filterNot { it.isWhitespace() }
            val mod = s.length % 4
            if (mod > 0) s += "=".repeat(4 - mod)
            String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private fun stableId(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(StandardCharsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }
}
