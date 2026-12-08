package com.aiverse.feature.plugins.domain.session

/**
 * 宿主随用户消息一起转交给插件的附件描述。
 *
 * 只带最小元信息与一个只读路径：插件侧拿到后可按需用 `host.fs.readBinary(path)` 读取内容，
 * 宿主不把文件字节塞进 handler 参数，避免大文件把 IPC 参数撑爆。
 *
 * [path] 是宿主本地绝对路径；图片之外的附件由输入框上传流程落到工作区后给出，插件只应读取，
 * 生命周期由宿主在会话结束时回收。
 */
data class PluginSessionAttachment(
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val path: String
)
