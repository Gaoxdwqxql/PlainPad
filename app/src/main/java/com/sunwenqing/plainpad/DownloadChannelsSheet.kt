package com.sunwenqing.plainpad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.sunwenqing.plainpad.databinding.SheetDownloadChannelsBinding

/** 下载渠道底部面板，版本页和版本提示共用。 */
object DownloadChannelsSheet {

    fun show(activity: AppCompatActivity, info: AppVersion) {
        val b = SheetDownloadChannelsBinding.inflate(activity.layoutInflater)
        b.tvSheetTitle.text = "v${info.version}"
        b.tvSheetNote.text = info.note.ifBlank { "包含最新的功能与修复" }
        b.tvSheetSha.text = if (info.sha256.isBlank()) {
            "SHA-256：未提供"
        } else {
            "SHA-256：${info.sha256}"
        }

        b.btnMirror.visibility = if (info.mirror) View.VISIBLE else View.GONE
        b.btnPages.visibility = if (info.pages) View.VISIBLE else View.GONE
        b.btnLanzou.visibility = if (info.lanzou.isNullOrBlank()) View.GONE else View.VISIBLE

        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(b.root)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            sheet?.layoutParams?.let {
                it.width = WideScreen.sheetWidth(activity)
                sheet.layoutParams = it
                sheet.requestLayout()
            }
            EinkStyler.applyDialog(dialog)
        }

        b.btnGithub.setOnClickListener {
            dialog.dismiss()
            ApkDownloader.start(
                activity,
                VersionCatalog.githubApkUrl(info.version),
                info.version,
                info.sha256
            )
        }
        b.btnMirror.setOnClickListener {
            dialog.dismiss()
            ApkDownloader.start(
                activity,
                VersionCatalog.mirrorApkUrl(info.version),
                info.version,
                info.sha256,
                fallbackUrl = VersionCatalog.githubApkUrl(info.version)
            )
        }
        b.btnPages.setOnClickListener {
            dialog.dismiss()
            ApkDownloader.start(
                activity,
                VersionCatalog.pagesApkUrl(info.version),
                info.version,
                info.sha256,
                fallbackUrl = VersionCatalog.githubApkUrl(info.version)
            )
        }
        b.btnLanzou.setOnClickListener {
            dialog.dismiss()
            copyText(activity, "PlainPad Lanzou password", VersionCatalog.LANZOU_PASSWORD)
            Toast.makeText(activity, "蓝奏云密码已复制：ppad", Toast.LENGTH_SHORT).show()
            openUrl(activity, info.lanzou)
        }
        b.btnCopySha.setOnClickListener {
            copyText(
                activity,
                "PlainPad SHA-256 v${info.version}",
                info.sha256.ifBlank { "未提供" }
            )
            Toast.makeText(activity, "SHA-256 已复制", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    private fun openUrl(activity: Context, url: String?) {
        if (url.isNullOrBlank()) return
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
        }
    }

    private fun copyText(activity: Context, label: String, text: String) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
