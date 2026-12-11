package com.aiverse.feature.plugins.presentation

import android.content.Context
import com.aiverse.feature.agent.domain.tool.browser.BrowserUserAgentPreset

/**
 * 应用内登录页（`webview.login`）的按插件记忆。
 *
 * 只存一个东西：浏览器标识预设。每个插件各存一份，互不干扰——同一个插件下次再打开登录页，
 * 用的还是上次选的标识；没选过就从桌面电脑开始。存的是预设 id 而不是 UA 串，
 * 这样预设定义升级（例如内核升级换 UA）时所有插件一起跟上。
 *
 * 不涉及凭据：Cookie / localStorage 仍然只走内存，登录页关闭即清。
 */
internal object PluginLoginPreferences {

    private const val PREFS = "plugin_login_prefs"
    private const val KEY_UA_PREFIX = "ua_preset:"

    /** 读某插件上次选的标识预设；没记录或记录失效时返回 null（由调用方决定默认值）。 */
    fun userAgentPresetOrNull(context: Context, pluginId: String): BrowserUserAgentPreset? {
        if (pluginId.isBlank()) return null
        val stored = runCatching {
            prefs(context).getString(KEY_UA_PREFIX + pluginId, null)
        }.getOrNull() ?: return null
        return BrowserUserAgentPreset.entries.firstOrNull { it.id == stored && it.userAgentString != null }
    }

    /** 读某插件的标识预设；没记录时回落桌面电脑。 */
    fun userAgentPreset(context: Context, pluginId: String): BrowserUserAgentPreset =
        userAgentPresetOrNull(context, pluginId) ?: DEFAULT_PRESET

    /** 记下某插件这次选的标识预设；写失败只影响下次的默认值，不影响本次登录。 */
    fun saveUserAgentPreset(context: Context, pluginId: String, preset: BrowserUserAgentPreset) {
        if (pluginId.isBlank() || preset.userAgentString == null) return
        runCatching {
            prefs(context).edit().putString(KEY_UA_PREFIX + pluginId, preset.id).apply()
        }
    }

    /** 卸载插件时清掉它的记录，避免 id 复用后继承上一个插件的选择。 */
    fun clear(context: Context, pluginId: String) {
        if (pluginId.isBlank()) return
        runCatching { prefs(context).edit().remove(KEY_UA_PREFIX + pluginId).apply() }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val DEFAULT_PRESET = BrowserUserAgentPreset.DESKTOP_PC
}
