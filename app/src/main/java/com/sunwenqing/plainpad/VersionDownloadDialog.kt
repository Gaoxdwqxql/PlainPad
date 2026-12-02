package com.sunwenqing.plainpad

import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 版本提示只负责把用户带到独立的版本中心页面。
 * 版本列表、下载渠道、SHA 校验都在 VersionCenterActivity 中完成。
 */
object VersionDownloadDialog {

    fun open(activity: AppCompatActivity) {
        try {
            activity.startActivity(Intent(activity, VersionCenterActivity::class.java))
        } catch (e: Exception) {
            Toast.makeText(activity, R.string.update_failed, Toast.LENGTH_SHORT).show()
        }
    }

    fun showVersionCenter(activity: AppCompatActivity, currentVersion: String) {
        open(activity)
    }

    fun showUpdate(
        activity: AppCompatActivity,
        latest: AppVersion,
        all: List<AppVersion>
    ) {
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("发现新版本 v${latest.version}")
            .setMessage(
                buildString {
                    append("当前版本：").append(BuildConfig.VERSION_NAME).append('\n')
                    if (latest.note.isNotBlank()) {
                        append(latest.note.lineSequence().first().take(240))
                    }
                }
            )
            .setPositiveButton("查看版本中心") { _, _ -> open(activity) }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener { EinkStyler.applyDialog(dialog) }
        dialog.show()
    }

    fun showVersions(
        activity: AppCompatActivity,
        currentVersion: String,
        releases: List<AppVersion>
    ) {
        open(activity)
    }
}
