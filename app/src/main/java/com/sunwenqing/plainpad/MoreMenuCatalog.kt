package com.sunwenqing.plainpad

import androidx.annotation.StringRes

/** “更多”菜单里可配置显示的项目。顺序即菜单顺序。 */
data class MoreMenuItem(
    val key: String,
    @StringRes val titleRes: Int
)

object MoreMenuCatalog {

    val ALL = listOf(
        MoreMenuItem("new", R.string.menu_new),
        MoreMenuItem("open", R.string.menu_open),
        MoreMenuItem("open_folder", R.string.menu_open_folder),
        MoreMenuItem("reopen_encoding", R.string.menu_reopen_encoding),
        MoreMenuItem("recent", R.string.menu_recent),
        MoreMenuItem("close_tab", R.string.menu_close_tab),
        MoreMenuItem("goto_line", R.string.menu_goto_line),
        MoreMenuItem("tools", R.string.menu_tools),
        MoreMenuItem("bookmarks", R.string.menu_bookmarks),
        MoreMenuItem("drafts", R.string.menu_drafts),
        MoreMenuItem("encrypt", R.string.menu_encrypt_file),
        MoreMenuItem("remove_encryption", R.string.menu_remove_encryption),
        MoreMenuItem("immersive", R.string.menu_immersive),
        MoreMenuItem("default_apps", R.string.menu_default),
        MoreMenuItem("typewriter", R.string.menu_typewriter),
        MoreMenuItem("check_update", R.string.menu_check_update),
        MoreMenuItem("versions", R.string.menu_versions),
        MoreMenuItem("auto_update", R.string.menu_auto_update),
        MoreMenuItem("help", R.string.menu_help),
        MoreMenuItem("about", R.string.menu_about)
    )

    val keys: Set<String> = ALL.mapTo(LinkedHashSet()) { it.key }

    /** 新安装默认隐藏的高级项，保持更多菜单简短。 */
    val DEFAULT_HIDDEN: Set<String> = linkedSetOf(
        "open_folder",
        "reopen_encoding",
        "close_tab",
        "goto_line",
        "default_apps",
        "typewriter",
        "check_update",
        "auto_update",
        "help"
    )
}
