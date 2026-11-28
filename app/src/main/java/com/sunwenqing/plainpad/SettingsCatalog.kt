package com.sunwenqing.plainpad

import androidx.annotation.StringRes

data class SettingsItem(
    val key: String,
    @StringRes val titleRes: Int,
    @StringRes val descRes: Int,   // 0 表示无描述
    val section: String            // editing / save / appearance / tabs
)

object SettingsCatalog {

    val ALL = listOf(
        // 编辑体验
        SettingsItem("font_size", R.string.settings_font_size_title, R.string.settings_font_size_desc, "editing"),
        SettingsItem("wrap", R.string.menu_wrap, R.string.settings_wrap_desc, "editing"),
        SettingsItem("line_numbers", R.string.menu_show_line_numbers, 0, "editing"),
        SettingsItem("show_special_chars", R.string.settings_show_special_chars, R.string.settings_show_special_chars_hint, "editing"),
        SettingsItem("allow_zalgo", R.string.settings_allow_zalgo, R.string.settings_allow_zalgo_hint, "editing"),
        SettingsItem("current_line", R.string.settings_current_line_highlight, R.string.settings_current_line_highlight_hint, "editing"),
        SettingsItem("replace_rules", R.string.special_chars_replace_rules_title, R.string.settings_replace_rules_desc, "editing"),
        SettingsItem("status_bar", R.string.settings_status_bar, R.string.status_bar_hint, "editing"),

        // 保存
        SettingsItem("auto_save", R.string.settings_auto_save, R.string.auto_save_hint, "save"),
        SettingsItem("auto_save_on_pause", R.string.auto_save_on_pause, 0, "save"),
        SettingsItem("auto_save_on_tab_switch", R.string.auto_save_on_tab_switch, 0, "save"),
        SettingsItem("auto_save_on_edit", R.string.auto_save_on_edit, R.string.auto_save_on_edit_hint, "save"),
        SettingsItem("auto_save_interval", R.string.auto_save_interval, 0, "save"),
        SettingsItem("utf8_bom", R.string.settings_utf8_bom, R.string.settings_utf8_bom_hint, "save"),

        // 外观
        SettingsItem("editor_theme", R.string.settings_editor_theme, R.string.settings_editor_theme_desc, "appearance"),
        SettingsItem("editor_font", R.string.settings_editor_font, R.string.settings_editor_font_desc, "appearance"),
        SettingsItem("eink_mode", R.string.settings_eink_mode, R.string.settings_eink_mode_desc, "appearance"),
        SettingsItem("eink_optimize", R.string.settings_eink_optimize, R.string.settings_eink_optimize_desc, "appearance"),
        SettingsItem("app_theme", R.string.settings_theme, R.string.settings_theme_desc, "appearance"),

        // 标签页
        SettingsItem("plus_reuse", R.string.settings_plus_behavior, R.string.plus_reuse_empty, "tabs"),
        SettingsItem("startup_mode", R.string.settings_startup_mode, R.string.settings_startup_hint, "tabs"),

        // 其他
        SettingsItem("more_menu", R.string.settings_more_menu, R.string.settings_more_menu_desc, "other"),
        SettingsItem("version_center", R.string.menu_versions, 0, "other")
    )

    /**
     * 应用内语言选项。空 tag 表示「跟随系统」。
     * 设置页和开发者选项共用这一份，新增语言只改这里。
     */
    val LANGUAGES = listOf(
        "" to R.string.language_system,
        "zh" to R.string.language_zh,
        "en" to R.string.language_en,
        "de" to R.string.language_de,
        "fr" to R.string.language_fr,
        "ru" to R.string.language_ru,
        "ja" to R.string.language_ja
    )

    fun sectionNameRes(section: String): Int = when (section) {
        "editing" -> R.string.section_editing
        "save" -> R.string.section_save
        "appearance" -> R.string.section_appearance
        "tabs" -> R.string.section_tabs
        "other" -> R.string.section_other
        else -> R.string.settings_title
    }
}