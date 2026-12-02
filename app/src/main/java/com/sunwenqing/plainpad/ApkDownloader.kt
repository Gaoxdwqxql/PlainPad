package com.sunwenqing.plainpad

import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.sunwenqing.plainpad.databinding.DialogDownloadBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 应用内下载 APK，下载完成后校验 SHA-256。
 * Android 10+ 写入公共 Downloads（MediaStore，不需要存储权限）；
 * Android 7-9 写入应用专属外部目录（同样不需要存储权限）。
 * 只保存文件，不调用安装器。
 */
object ApkDownloader {

    private data class Result(
        val size: Long,
        val sha256: String,
        val location: String
    )

    private data class Progress(
        val percent: Int,
        val downloaded: Long,
        val total: Long,
        val bytesPerSecond: Long,
        val etaSeconds: Long
    )

    private class Target(
        val uri: Uri?,
        val part: File?,
        val finalFile: File?,
        val output: OutputStream,
        val location: String,
        val resolver: android.content.ContentResolver
    ) {
        var finished = false

        fun commit() {
            if (finished) return
            output.flush()
            output.close()
            if (uri != null) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, values, null, null)
            } else if (part != null && finalFile != null) {
                if (finalFile.exists()) finalFile.delete()
                if (!part.renameTo(finalFile)) {
                    part.copyTo(finalFile, overwrite = true)
                    part.delete()
                }
            }
            finished = true
        }

        fun abort() {
            if (finished) return
            finished = true
            try {
                output.close()
            } catch (_: Exception) {
            }
            if (uri != null) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Exception) {
                }
            }
            if (part != null) {
                try {
                    part.delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    fun start(
        activity: AppCompatActivity,
        url: String,
        version: String,
        expectedSha256: String,
        fallbackUrl: String? = null
    ) {
        val b = DialogDownloadBinding.inflate(activity.layoutInflater)
        b.tvDownloadTitle.text = "下载 PlainPad v$version"
        b.tvDownloadStatus.text = "正在连接下载渠道…"
        b.tvDownloadPercent.text = ""
        b.tvDownloadSpeed.text = "--"
        b.tvDownloadEta.text = ""
        b.pbDownload.isIndeterminate = true

        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(b.root)
            .setCancelable(false)
            .create()

        var job: Job? = null
        var cancelled = false

        b.btnDownloadCancel.setOnClickListener {
            cancelled = true
            job?.cancel()
            dialog.dismiss()
        }

        dialog.show()
        EinkStyler.applyDialog(dialog)

        job = activity.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    download(activity, url, version, expectedSha256) { progress ->
                        activity.runOnUiThread {
                            if (dialog.isShowing) {
                                b.pbDownload.isIndeterminate = progress.percent < 0
                                if (progress.percent >= 0) b.pbDownload.progress = progress.percent
                                b.tvDownloadPercent.text =
                                    if (progress.percent >= 0) "${progress.percent}%" else ""
                                b.tvDownloadStatus.text = when {
                                    progress.total > 0 ->
                                        "${formatBytes(progress.downloaded)} / ${formatBytes(progress.total)}"
                                    progress.downloaded > 0 -> formatBytes(progress.downloaded)
                                    else -> "正在连接下载渠道…"
                                }
                                b.tvDownloadSpeed.text = if (progress.bytesPerSecond > 0) {
                                    "${formatBytes(progress.bytesPerSecond)}/s"
                                } else {
                                    "--"
                                }
                                b.tvDownloadEta.text = when {
                                    progress.etaSeconds >= 0 -> activity.getString(
                                        R.string.download_eta,
                                        formatDuration(progress.etaSeconds)
                                    )
                                    progress.total > 0 -> activity.getString(R.string.download_eta_calculating)
                                    else -> ""
                                }
                            }
                        }
                    }
                }
                if (dialog.isShowing) dialog.dismiss()
                if (activity.isFinishing || activity.isDestroyed) return@launch
                showSuccess(activity, version, result, expectedSha256)
            } catch (_: CancellationException) {
                // 用户取消，文件在下载函数 finally 中清理
            } catch (e: Exception) {
                if (dialog.isShowing) dialog.dismiss()
                if (!cancelled && !activity.isFinishing && !activity.isDestroyed) {
                    if (!fallbackUrl.isNullOrBlank()) {
                        MaterialAlertDialogBuilder(activity)
                            .setTitle("下载渠道不可用")
                            .setMessage((e.message ?: "网络或渠道异常") + "\n\n改用 GitHub 官方下载？")
                            .setPositiveButton("改用 GitHub") { _, _ ->
                                start(activity, fallbackUrl, version, expectedSha256)
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    } else {
                        MaterialAlertDialogBuilder(activity)
                            .setTitle("下载失败")
                            .setMessage(e.message ?: "网络或渠道异常")
                            .setPositiveButton(R.string.close, null)
                            .show()
                    }
                }
            }
        }
    }

    private suspend fun download(
        activity: AppCompatActivity,
        url: String,
        version: String,
        expectedSha256: String,
        onProgress: (Progress) -> Unit
    ): Result {
        val fileName = "PlainPad-v$version.apk"
        val target = createTarget(activity, fileName)
        var connection: HttpURLConnection? = null
        var success = false

        try {
            onProgress(Progress(-1, 0, 0, 0, -1))
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", "PlainPad-Android")
            }
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("下载渠道返回 HTTP $code")

            val type = connection.contentType.orEmpty()
            if (type.contains("text/html", ignoreCase = true)) {
                throw IOException("该渠道返回的是网页，不是 APK")
            }

            val total = connection.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastPercent = -2
            val startedNs = System.nanoTime()
            var lastSampleNs = startedNs
            var lastSampleBytes = 0L
            var lastUiNs = startedNs
            var speed = 0.0
            onProgress(Progress(0, 0, total, 0, -1))

            connection.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    target.output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    downloaded += read

                    val now = System.nanoTime()
                    val sampleElapsed = now - lastSampleNs
                    if (sampleElapsed >= 500_000_000L) {
                        val instant = (downloaded - lastSampleBytes) * 1_000_000_000.0 / sampleElapsed
                        speed = if (speed <= 0.0) instant else speed * 0.7 + instant * 0.3
                        lastSampleNs = now
                        lastSampleBytes = downloaded
                    }

                    val percent = if (total > 0) {
                        ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                    } else {
                        -1
                    }
                    if (percent != lastPercent || now - lastUiNs >= 500_000_000L) {
                        lastPercent = percent
                        lastUiNs = now
                        val eta = if (total > 0 && speed > 1.0) {
                            ((total - downloaded) / speed).toLong().coerceAtLeast(0)
                        } else {
                            -1L
                        }
                        onProgress(Progress(percent, downloaded, total, speed.toLong(), eta))
                    }
                }
            }

            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha256.isNotBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
                throw IOException(
                    "SHA-256 校验失败，文件已删除\n" +
                        "期望：${expectedSha256.take(16)}…\n实际：${actualSha.take(16)}…"
                )
            }

            target.commit()
            success = true
            return Result(downloaded, actualSha, target.location)
        } finally {
            connection?.disconnect()
            if (!success) target.abort()
        }
    }

    private fun createTarget(activity: AppCompatActivity, fileName: String): Target {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = activity.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("无法在 Downloads 创建文件")
            val output = resolver.openOutputStream(uri)
                ?: throw IOException("无法写入 Downloads")
            return Target(
                uri = uri,
                part = null,
                finalFile = null,
                output = output,
                location = "Downloads/$fileName",
                resolver = resolver
            )
        }

        val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(activity.filesDir, "downloads").apply { mkdirs() }
        dir.mkdirs()
        val finalFile = File(dir, fileName)
        val part = File(dir, "$fileName.part")
        part.delete()
        return Target(
            uri = null,
            part = part,
            finalFile = finalFile,
            output = FileOutputStream(part),
            location = finalFile.absolutePath,
            resolver = activity.contentResolver
        )
    }

    private fun showSuccess(
        activity: AppCompatActivity,
        version: String,
        result: Result,
        expectedSha256: String
    ) {
        val verify = if (expectedSha256.isBlank()) "未提供期望 SHA-256" else "SHA-256 校验通过"
        MaterialAlertDialogBuilder(activity)
            .setTitle("下载完成")
            .setMessage(
                "版本：v$version\n" +
                    "大小：${formatBytes(result.size)}\n" +
                    "校验：$verify\n" +
                    "SHA-256：${result.sha256}\n\n" +
                    "文件位置：\n${result.location}\n\n" +
                    "PlainPad 不会自动安装。需要安装时请自行在文件管理器中打开该 APK。"
            )
            .setPositiveButton(R.string.close, null)
            .show()
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format("%.1f KB", kb)
        return String.format("%.1f MB", kb / 1024.0)
    }

    private fun formatDuration(seconds: Long): String {
        val safe = seconds.coerceAtLeast(0)
        val h = safe / 3600
        val m = (safe % 3600) / 60
        val s = safe % 60
        return if (h > 0) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", m, s)
        }
    }
}
