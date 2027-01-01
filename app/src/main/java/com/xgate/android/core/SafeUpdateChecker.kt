package com.xgate.android.core

import com.xgate.android.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class AvailableUpdate(
    val versionName: String,
    val versionCode: Int,
    val changelog: String,
    val downloadPageUrl: String
)

/**
 * Play-Safe browser-only update checker (Global Edition).
 * Queries GitHub Releases over standard HTTPS using Android's system CA trust store
 * (no trust-all SSL, manual HTTPS-only redirect validation, bounded manifest reads,
 * no APK downloads, no FileProvider, no REQUEST_INSTALL_PACKAGES).
 * If a newer release exists, the UI opens the release page in the user's browser via ACTION_VIEW.
 */
object SafeUpdateChecker {
    private const val MANIFEST_URL = "https://api.github.com/repos/AliSalehiH2/XGate-Android/releases/latest"
    const val DEFAULT_PAGE_URL = "https://github.com/AliSalehiH2/XGate-Android/releases/latest"
    const val MAX_MANIFEST_BYTES = 256 * 1024
    const val MAX_REDIRECTS = 5

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun isSafeRedirect(fromUrl: String, toUrl: String): Boolean {
        val fromScheme = runCatching { URI(fromUrl).scheme?.lowercase() }.getOrNull() ?: return false
        val toScheme = runCatching { URI(toUrl).scheme?.lowercase() }.getOrNull() ?: return false
        return fromScheme == "https" && toScheme == "https"
    }

    suspend fun checkForUpdate(): AvailableUpdate? = withContext(Dispatchers.IO) {
        var currentUrl = MANIFEST_URL
        for (hop in 0..MAX_REDIRECTS) {
            val req = Request.Builder()
                .url(currentUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "XGate-Android/${BuildConfig.VERSION_NAME}")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) {
                    val location = resp.header("Location")?.trim().orEmpty()
                    if (location.isBlank() || hop == MAX_REDIRECTS) return@withContext null
                    val resolved = runCatching { URI(currentUrl).resolve(location).toString() }.getOrNull()
                        ?: return@withContext null
                    if (!isSafeRedirect(currentUrl, resolved)) return@withContext null
                    currentUrl = resolved
                    return@use
                }
                if (!resp.isSuccessful) return@withContext null
                val respBody = resp.body ?: return@withContext null
                if (respBody.contentLength() > MAX_MANIFEST_BYTES) return@withContext null
                val bytes = respBody.byteStream().use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_MANIFEST_BYTES) {
                            throw IllegalStateException("Update manifest exceeded the 256 KB safety limit.")
                        }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                val body = String(bytes, StandardCharsets.UTF_8)
                if (body.isBlank()) return@withContext null
                val json = JSONObject(body)
                val remoteCode = json.optInt("versionCode", 0)
                val remoteName = json.optString("tag_name", json.optString("versionName", ""))
                    .trim().removePrefix("v").removePrefix("V")
                if (remoteName.isBlank()) return@withContext null

                val isNewer = if (remoteCode > 0) {
                    remoteCode > BuildConfig.VERSION_CODE
                } else {
                    compareVersions(remoteName, BuildConfig.VERSION_NAME) > 0
                }
                if (!isNewer) return@withContext null

                val rawPage = json.optString("html_url", json.optString("downloadPageUrl", "")).trim()
                val safePage = if (rawPage.startsWith("https://github.com/", ignoreCase = true)) {
                    rawPage
                } else {
                    DEFAULT_PAGE_URL
                }
                return@withContext AvailableUpdate(
                    versionName = remoteName,
                    versionCode = remoteCode,
                    changelog = json.optString("body", json.optString("changelog", "")).trim().take(220),
                    downloadPageUrl = safePage
                )
            }
        }
        null
    }

    private fun compareVersions(a: String, b: String): Int {
        val pa = a.removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
