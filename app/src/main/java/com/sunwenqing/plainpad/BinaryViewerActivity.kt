package com.sunwenqing.plainpad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.sunwenqing.plainpad.databinding.ActivityBinaryViewerBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * 二进制文件只读预览：十六进制 + 尝试按探测编码解码。
 */
class BinaryViewerActivity : EinkActivity() {

    companion object {
        private const val EXTRA_NAME = "binary_name"
        private const val MAX_READ = 128 * 1024
        private const val MAX_HEX = 64 * 1024
        private const val MAX_PREVIEW_CHARS = 40_000

        fun start(context: Context, uri: Uri, name: String) {
            context.startActivity(
                Intent(context, BinaryViewerActivity::class.java)
                    .setData(uri)
                    .putExtra(EXTRA_NAME, name)
            )
        }
    }

    private lateinit var binding: ActivityBinaryViewerBinding
    private var hexText = ""
    private var previewText = ""
    private var showingHex = true

    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = Prefs(this)
        ThemeColorHelper.apply(this, prefs.themeColor)
        AppCompatDelegate.setDefaultNightMode(prefs.themeMode)
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityBinaryViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WideScreen.applyContentWidth(binding.root)
        binding.statusBarFill.setStatusBarHeight()
        ThemeColorHelper.applySystemBars(this)

        binding.btnBack.setOnClickListener { finish() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finish()
            }
        })

        binding.toggleMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            showingHex = checkedId == R.id.btnHex
            render()
        }
        binding.btnHex.isChecked = true

        binding.btnCopy.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(
                ClipData.newPlainText("PlainPad binary preview", if (showingHex) hexText else previewText)
            )
            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
        }

        load()
    }

    private fun load() {
        val uri = intent.data ?: run {
            finish()
            return
        }
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { "binary" }
        binding.tvName.text = name

        lifecycleScope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) { readCapped(uri) }
                val size = withContext(Dispatchers.IO) { EditorFileIO.querySize(contentResolver, uri) }
                if (isFinishing || isDestroyed) return@launch

                val encoding = TextCodec.detectEncoding(bytes)
                val decoded = try {
                    TextCodec.decode(bytes, encoding).text
                } catch (_: Exception) {
                    ""
                }

                hexText = buildHex(bytes)
                previewText = buildPreview(decoded)
                binding.tvMeta.text = buildString {
                    append("大小 ").append(formatSize(size.coerceAtLeast(bytes.size.toLong())))
                    append(" · 探测编码 ").append(encoding)
                    append(" · 预览上限 64 KB")
                }
                render()
            } catch (e: Exception) {
                Toast.makeText(
                    this@BinaryViewerActivity,
                    "读取失败：${FriendlyError.message(this@BinaryViewerActivity, e)}",
                    Toast.LENGTH_LONG
                ).show()
                finish()
            }
        }
    }

    private fun render() {
        binding.btnHex.isChecked = showingHex
        binding.btnPreview.isChecked = !showingHex
        binding.tvContent.text = if (showingHex) hexText else previewText
        binding.tvContent.scrollTo(0, 0)
    }

    private fun readCapped(uri: Uri): ByteArray {
        contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (total < MAX_READ) {
                val want = minOf(buffer.size, MAX_READ - total)
                val n = input.read(buffer, 0, want)
                if (n <= 0) break
                out.write(buffer, 0, n)
                total += n
            }
            return out.toByteArray()
        }
        throw IllegalStateException("无法打开文件")
    }

    private fun buildHex(bytes: ByteArray): String {
        val limit = minOf(bytes.size, MAX_HEX)
        val sb = StringBuilder(limit * 4)
        var offset = 0
        while (offset < limit) {
            val end = minOf(offset + 16, limit)
            sb.append(String.format("%08X  ", offset))
            for (i in offset until end) {
                sb.append(String.format("%02X ", bytes[i].toInt() and 0xFF))
            }
            for (i in end until offset + 16) sb.append("   ")
            sb.append(' ')
            for (i in offset until end) {
                val v = bytes[i].toInt() and 0xFF
                sb.append(if (v in 32..126) v.toChar() else '.')
            }
            sb.append('\n')
            offset = end
        }
        if (bytes.size > limit) {
            sb.append("\n…… 仅显示前 64 KB，共 ").append(bytes.size).append(" 字节")
        }
        return sb.toString()
    }

    private fun buildPreview(text: String): String {
        if (text.isEmpty()) return "（无法解码为可读文本）"
        val sb = StringBuilder(minOf(text.length, MAX_PREVIEW_CHARS))
        for (c in text.take(MAX_PREVIEW_CHARS)) {
            sb.append(
                if (c == '\n' || c == '\r' || c == '\t' || c.code >= 32) c else '·'
            )
        }
        if (text.length > MAX_PREVIEW_CHARS) sb.append("\n\n…… 预览已截断")
        return sb.toString()
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format("%.1f KB", kb)
        return String.format("%.1f MB", kb / 1024.0)
    }
}
