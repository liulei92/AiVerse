package com.aiverse.feature.plugins.presentation

import android.content.Intent
import android.net.Uri
import android.os.Build

/** 从外部意图解析出的插件导入请求：深链直链或分享 / 打开方式传入的 zip 文件。 */
sealed interface PluginImportRequest {
    /** `aiverse://plugin?url=<zip 直链>` 深链。 */
    data class Url(val url: String) : PluginImportRequest

    /** 文件管理器「打开方式」或其它应用分享进来的 zip 包 URI。 */
    data class File(val uri: Uri) : PluginImportRequest
}

/**
 * 解析插件导入意图。
 *
 * - `aiverse://plugin?url=` 保持原有直链导入行为；
 * - `ACTION_VIEW` 只接收 `content://` / `file://` 的 zip 文件；
 * - `ACTION_SEND` 从 `EXTRA_STREAM` 取 zip，部分发送方只写入 `ClipData`，作为兜底。
 */
internal fun parsePluginImportRequest(intent: Intent?): PluginImportRequest? {
    if (intent == null) return null
    val data = intent.data
    if (intent.action == Intent.ACTION_VIEW &&
        data?.scheme == "aiverse" &&
        data.host == "plugin"
    ) {
        return PluginImportRequest.Url(data.getQueryParameter("url")?.trim().orEmpty())
    }
    return when (intent.action) {
        Intent.ACTION_VIEW -> data
            ?.takeIf { it.scheme == "content" || it.scheme == "file" }
            ?.let { PluginImportRequest.File(it) }
        Intent.ACTION_SEND -> extractStreamUri(intent)?.let { PluginImportRequest.File(it) }
        else -> null
    }
}

private fun extractStreamUri(intent: Intent): Uri? {
    val stream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(Intent.EXTRA_STREAM)
    }
    if (stream != null) return stream
    val clip = intent.clipData ?: return null
    return if (clip.itemCount > 0) clip.getItemAt(0).uri else null
}
