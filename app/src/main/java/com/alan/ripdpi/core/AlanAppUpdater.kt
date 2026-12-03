package com.alan.ripdpi.core

import com.alan.ripdpi.model.APP_NAME
import com.alan.ripdpi.model.APP_VERSION
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val available: Boolean = false,
    val latestTag: String = "",
    val releaseUrl: String = "https://github.com/DrAlanK/Alan-RIP-Dpi-Android/releases/latest",
    val releaseNotes: String = ""
)

object AlanAppUpdater {
    private const val RELEASES_API = "https://api.github.com/repos/DrAlanK/Alan-RIP-Dpi-Android/releases?per_page=15"

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun isRemoteVersionNewer(remoteTag: String, localVer: String): Boolean {
        val rClean = remoteTag.trim().removePrefix("v").removePrefix("V")
        val lClean = localVer.trim().removePrefix("v").removePrefix("V")
        val rNums = rClean.substringBefore("-").split(".").mapNotNull { it.toIntOrNull() }
        val lNums = lClean.substringBefore("-").split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rNums.size, lNums.size)
        for (i in 0 until maxLen) {
            val rv = rNums.getOrElse(i) { 0 }
            val lv = lNums.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        val rIsPre = rClean.contains("-")
        val lIsPre = lClean.contains("-")
        return !rIsPre && lIsPre
    }

    fun checkForAppUpdate(): AppUpdateInfo {
        return try {
            val req = Request.Builder()
                .url(RELEASES_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "$APP_NAME/$APP_VERSION")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return AppUpdateInfo()
                val arr = JSONArray(resp.body?.string().orEmpty())
                if (arr.length() == 0) return AppUpdateInfo()

                var best: JSONObject? = null
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    if (!obj.optBoolean("draft", false) && !obj.optBoolean("prerelease", false)) {
                        best = obj
                        break
                    }
                }
                val chosen = best ?: arr.getJSONObject(0)
                val tag = chosen.optString("tag_name", "").trim()
                val url = chosen.optString("html_url", "https://github.com/DrAlanK/Alan-RIP-Dpi-Android/releases/latest").trim()
                val body = chosen.optString("body", "").trim()

                if (tag.isNotBlank() && isRemoteVersionNewer(tag, APP_VERSION)) {
                    AppUpdateInfo(
                        available = true,
                        latestTag = tag,
                        releaseUrl = url,
                        releaseNotes = body.take(550)
                    )
                } else {
                    AppUpdateInfo(available = false, latestTag = tag, releaseUrl = url)
                }
            }
        } catch (_: Throwable) {
            AppUpdateInfo()
        }
    }
}
