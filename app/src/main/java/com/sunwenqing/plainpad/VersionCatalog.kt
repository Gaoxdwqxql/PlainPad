package com.sunwenqing.plainpad

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/**
 * 版本信息来自官网 API：
 * https://api2.sunwe.dpdns.org/api/releases
 *
 * APK 渠道：
 * - GitHub Releases 官方直链
 * - 官网镜像（has_mirror=1）
 * - 蓝奏云页面（lanzou_url 非空）
 */
data class AppVersion(
    val version: String,
    val pre: Boolean,
    val mirror: Boolean,
    val pages: Boolean,
    val lanzou: String?,
    val sha256: String,
    val note: String = "",
    val releaseDate: String = "",
    val id: Int = 0
)

object VersionCatalog {

    const val REPO_DL = "https://github.com/Gaoxdwqxql/PlainPad/releases/download"
    const val MIRROR = "https://sunwe.dpdns.org/download/file"
    const val PAGES_BASE = "https://plainpad-files.pages.dev"
    const val API_RELEASES = "https://api2.sunwe.dpdns.org/api/releases"
    const val LANZOU_PASSWORD = "ppad"
    const val RELEASES_PAGE = "https://github.com/Gaoxdwqxql/PlainPad/releases"

    fun fetch(): List<AppVersion>? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(API_RELEASES).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "PlainPad-Android")
            }
            if (connection.responseCode != 200) return null
            val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val array = JSONArray(text)
            val list = ArrayList<AppVersion>(array.length())
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val version = o.optString("version", "").trim()
                if (version.isBlank()) continue
                val lanzou = if (o.isNull("lanzou_url")) {
                    null
                } else {
                    o.optString("lanzou_url", "").trim().takeIf { it.isNotEmpty() }
                }
                list.add(
                    AppVersion(
                        version = version,
                        pre = o.optInt("is_pre", 0) == 1,
                        mirror = o.optInt("has_mirror", 0) == 1,
                        pages = o.optInt("has_pages", 0) == 1,
                        lanzou = lanzou,
                        sha256 = o.optString("sha256", "").trim(),
                        note = o.optString("note", "").trim(),
                        releaseDate = o.optString("release_date", "").trim(),
                        id = o.optInt("id", 0)
                    )
                )
            }
            list
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    fun latestOfficial(list: List<AppVersion>): AppVersion? =
        list.firstOrNull { !it.pre } ?: list.firstOrNull()

    fun find(list: List<AppVersion>, version: String): AppVersion? =
        list.firstOrNull { it.version == version }

    fun githubApkUrl(version: String): String =
        "$REPO_DL/v$version/PlainPad-v$version.apk"

    fun mirrorApkUrl(version: String): String =
        "$MIRROR/PlainPad-v$version.apk"

    fun pagesApkUrl(version: String): String =
        "$PAGES_BASE/PlainPad-v$version.apk"
}
