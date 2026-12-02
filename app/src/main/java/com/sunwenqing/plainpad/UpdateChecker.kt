package com.sunwenqing.plainpad

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 从官网版本 API 读取版本列表，自动/手动检查只负责提示；
 * 下载由用户在选择渠道后触发。
 */
object UpdateChecker {

    private const val DAY_MS = 24L * 60 * 60 * 1000

    @Volatile
    private var running = false

    fun check(activity: AppCompatActivity, prefs: Prefs, manual: Boolean) {
        if (running) return
        if (!manual) {
            if (!prefs.autoCheckUpdates) return
            val now = System.currentTimeMillis()
            if (now - prefs.lastUpdateCheckAt < DAY_MS) return
        }

        if (manual) {
            Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show()
        }

        running = true
        activity.lifecycleScope.launch {
            try {
                val releases = withContext(Dispatchers.IO) { VersionCatalog.fetch() }
                if (activity.isFinishing || activity.isDestroyed) return@launch
                if (releases.isNullOrEmpty()) {
                    if (manual) {
                        Toast.makeText(activity, R.string.update_failed, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                // 只有成功拿到版本列表才写入节流时间；失败后下次启动可以重试。
                prefs.lastUpdateCheckAt = System.currentTimeMillis()
                val latest = VersionCatalog.latestOfficial(releases)
                if (latest == null) {
                    if (manual) {
                        Toast.makeText(activity, R.string.update_failed, Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                if (isNewer(latest.version, BuildConfig.VERSION_NAME)) {
                    VersionDownloadDialog.showUpdate(activity, latest, releases)
                } else if (manual) {
                    VersionDownloadDialog.showVersions(
                        activity,
                        BuildConfig.VERSION_NAME,
                        releases
                    )
                }
            } finally {
                running = false
            }
        }
    }

    private fun isNewer(remote: String, current: String): Boolean {
        fun parts(v: String): List<Int> = v.substringBefore('-')
            .split('.')
            .map { it.toIntOrNull() ?: 0 }

        val a = parts(remote)
        val b = parts(current)
        val size = maxOf(a.size, b.size)
        for (i in 0 until size) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }
}
