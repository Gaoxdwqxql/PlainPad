package com.sunwenqing.plainpad

import android.content.Context
import android.view.View
import kotlin.math.min

/**
 * 宽屏约束：平板/折叠屏上不让内容无限拉宽。
 * 只处理水平方向，保留视图原有的内边距。
 */
object WideScreen {

    const val CONTENT_MAX_DP = 720
    const val SHEET_MAX_DP = 560

    fun applyContentWidth(view: View, maxDp: Int = CONTENT_MAX_DP) {
        val dm = view.resources.displayMetrics
        val maxPx = (maxDp * dm.density).toInt()
        val extra = ((dm.widthPixels - maxPx) / 2).coerceAtLeast(0)
        if (extra == 0) return
        view.setPaddingRelative(
            view.paddingStart + extra,
            view.paddingTop,
            view.paddingEnd + extra,
            view.paddingBottom
        )
    }

    fun sheetWidth(context: Context, maxDp: Int = SHEET_MAX_DP): Int {
        val dm = context.resources.displayMetrics
        val maxPx = (maxDp * dm.density).toInt()
        val margin = (24 * dm.density).toInt()
        return min(dm.widthPixels - margin, maxPx)
    }
}
