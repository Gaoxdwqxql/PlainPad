package com.sunwenqing.plainpad

import androidx.annotation.StringRes

/** 左下角状态栏可显示的统计项。 */
data class StatusBarItem(
    val key: String,
    @StringRes val titleRes: Int
)

object StatusBarItemCatalog {

    const val DEFAULT_KEYS = "chars_space,lines"

    val ALL = listOf(
        StatusBarItem("chars_space", R.string.status_item_chars_space),
        StatusBarItem("chars_nospace", R.string.status_item_chars_nospace),
        StatusBarItem("words", R.string.status_item_words),
        StatusBarItem("lines", R.string.status_item_lines),
        StatusBarItem("nonempty_lines", R.string.status_item_nonempty_lines),
        StatusBarItem("max_line", R.string.status_item_max_line),
        StatusBarItem("letters", R.string.status_item_letters),
        StatusBarItem("invisible", R.string.status_item_invisible)
    )

    fun parse(raw: String): List<String> =
        raw.split(",").map { it.trim() }.filter { key -> ALL.any { it.key == key } }

    fun titles(keys: List<String>): List<StatusBarItem> =
        ALL.filter { it.key in keys }
}
