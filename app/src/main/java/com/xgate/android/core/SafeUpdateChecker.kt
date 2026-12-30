package com.xgate.android.core

import com.xgate.android.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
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
 * (no trust-all SSL, no APK downloads, no FileProvider, no REQUEST_INSTALL_PACKAGES).
 * If a newer release exists, the UI opens the release page in the user's browser via ACTION_VIEW.
 */
object SafeUpdateChecker {
    private const val MANIFEST_URL = "https://api.github.com/repos/AliSalehiH2/XGate-Android/releases/latest"
    const val DEFAULT_PAGE_URL = "https://github.com/AliSalehiH2/XGate-Android/releases/latest"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    suspend fun checkForUpdate(): AvailableUpdate? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(MANIFEST_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "XGate-Android/${BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val body = resp.body?.string().orEmpty()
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
            AvailableUpdate(
                versionName = remoteName,
                versionCode = remoteCode,
                changelog = json.optString("body", json.optString("changelog", "")).trim().take(220),
                downloadPageUrl = safePage
            )
        }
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
