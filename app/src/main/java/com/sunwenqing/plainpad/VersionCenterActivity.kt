package com.sunwenqing.plainpad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sunwenqing.plainpad.databinding.ActivityVersionCenterBinding
import com.sunwenqing.plainpad.databinding.ItemVersionBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class VersionCenterActivity : EinkActivity() {

    private lateinit var binding: ActivityVersionCenterBinding
    private lateinit var prefs: Prefs
    private lateinit var adapter: VersionAdapter
    private var latest: AppVersion? = null
    private var releases: List<AppVersion> = emptyList()
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = Prefs(this)
        ThemeColorHelper.apply(this, prefs.themeColor)
        AppCompatDelegate.setDefaultNightMode(prefs.themeMode)
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        binding = ActivityVersionCenterBinding.inflate(layoutInflater)
        setContentView(binding.root)
        WideScreen.applyContentWidth(binding.content)
        binding.statusBarFill.setStatusBarHeight()
        ThemeColorHelper.applySystemBars(this)

        adapter = VersionAdapter(
            onDownload = { DownloadChannelsSheet.show(this, it) },
            onCopySha = { copySha(it) }
        )
        binding.recycler.layoutManager = LinearLayoutManager(this)
        binding.recycler.adapter = adapter

        binding.btnBack.setOnClickListener { finish() }
        binding.btnRefresh.setOnClickListener { load(manual = true) }
        binding.btnRetry.setOnClickListener { load(manual = true) }
        binding.btnHeroDownload.setOnClickListener {
            latest?.let { DownloadChannelsSheet.show(this, it) }
        }
        binding.btnHeroSha.setOnClickListener {
            latest?.let { copySha(it) }
        }
        binding.etVersionSearch.doAfterTextChanged {
            applyFilter(it?.toString().orEmpty())
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finish()
            }
        })

        load(manual = false)
    }

    private fun load(manual: Boolean) {
        if (loading) return
        loading = true
        binding.loadingBox.visibility = View.VISIBLE
        binding.errorBox.visibility = View.GONE
        binding.btnRefresh.isEnabled = false

        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) { VersionCatalog.fetch() }
            loading = false
            binding.btnRefresh.isEnabled = true
            if (isFinishing || isDestroyed) return@launch
            binding.loadingBox.visibility = View.GONE

            if (data.isNullOrEmpty()) {
                if (releases.isEmpty()) {
                    binding.errorBox.visibility = View.VISIBLE
                } else {
                    showTip("获取版本信息失败")
                }
                return@launch
            }

            releases = data
            latest = VersionCatalog.latestOfficial(data)
            render(data)
            binding.errorBox.visibility = View.GONE
        }
    }

    private fun render(data: List<AppVersion>) {
        val info = latest ?: return
        val current = BuildConfig.VERSION_NAME
        val hasNew = isNewer(info.version, current)

        binding.cardHero.visibility = View.VISIBLE
        binding.tvLatestVersion.text = "v${info.version}"
        binding.tvStatusBadge.text = when {
            hasNew -> "发现新版本"
            info.version == current -> "已是最新"
            else -> "本地版本较新"
        }
        binding.tvCurrent.text = "当前版本 v$current"
        binding.tvHeroNote.text = info.note.ifBlank { "包含最新的功能与修复" }
        binding.tvHeroSha.text = if (info.sha256.isBlank()) {
            "SHA-256：未提供"
        } else {
            "SHA-256：${info.sha256}"
        }
        binding.btnHeroDownload.isEnabled = true
        applyFilter(binding.etVersionSearch.text?.toString().orEmpty())
    }

    private fun applyFilter(raw: String) {
        val query = raw.trim()
        val current = BuildConfig.VERSION_NAME
        val latestVersion = latest?.version.orEmpty()
        val filtered = if (query.isEmpty()) {
            releases
        } else {
            val q = query.lowercase()
            releases.filter { v ->
                val tags = buildString {
                    if (v.version == current) append("当前 ")
                    if (v.version == latestVersion) append("最新 ")
                    if (v.pre) append("预览 预发布 ")
                }
                "${v.version} ${v.note} ${v.releaseDate} $tags"
                    .lowercase()
                    .contains(q)
            }
        }

        adapter.submit(filtered, current, latestVersion)
        binding.tvVersionCount.text = if (query.isEmpty()) {
            "${releases.size} 个版本"
        } else {
            "${filtered.size} / ${releases.size} 个版本"
        }
        binding.tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun copySha(info: AppVersion) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("PlainPad SHA-256", info.sha256.ifBlank { "未提供" }))
        showTip("SHA-256 已复制")
    }

    private fun showTip(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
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

    private class VersionAdapter(
        private val onDownload: (AppVersion) -> Unit,
        private val onCopySha: (AppVersion) -> Unit
    ) : RecyclerView.Adapter<VersionAdapter.VH>() {

        private val items = mutableListOf<AppVersion>()
        private var currentVersion = ""
        private var latestVersion = ""

        fun submit(list: List<AppVersion>, current: String, latest: String) {
            items.clear()
            items.addAll(list)
            currentVersion = current
            latestVersion = latest
            notifyDataSetChanged()
        }

        inner class VH(val b: ItemVersionBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemVersionBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val info = items[position]
            val b = holder.b
            b.tvVersion.text = "v${info.version}"

            val tags = mutableListOf<String>()
            if (info.version == currentVersion) tags.add("当前")
            if (info.version == latestVersion) tags.add("最新")
            if (info.pre) tags.add("预览")
            b.tvBadge.text = tags.joinToString(" · ")
            b.tvBadge.visibility = if (tags.isEmpty()) View.GONE else View.VISIBLE

            b.tvDate.text = info.releaseDate.substringBefore(' ').takeIf { it.isNotBlank() }.orEmpty()
            if (info.note.isBlank()) {
                b.tvNote.visibility = View.GONE
            } else {
                b.tvNote.visibility = View.VISIBLE
                b.tvNote.text = info.note
            }
            b.tvSha.text = if (info.sha256.isBlank()) {
                "SHA-256：未提供"
            } else {
                "SHA-256：${info.sha256.take(16)}…"
            }

            b.root.setOnClickListener { onDownload(info) }
            b.btnDownload.setOnClickListener { onDownload(info) }
            b.btnSha.setOnClickListener { onCopySha(info) }
            EinkStyler.apply(b.root)
        }

        override fun getItemCount(): Int = items.size
    }
}
