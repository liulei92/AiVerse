package com.aiverse.feature.agent.domain.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 宿主代用户发出的消息（通过桥接类 Worktree/终端/编辑器功能自动触发），这类消息没有用户自己键入的原话，
 * 改由头部标签标注来源与动作名。若动作是用户显式输入的命令（如 `/skill args`），撤销时把命令回填到输入框，
 * 而不是塞回客户端的完整指令模板。 */
@Serializable
data class InjectedPrompt(val title: String)

/**
 * 本应用代用户发出的消息的元数据，即 `{"injected":{"title":"/skill args"}}`。
 * 实际发给模型的 content 保持不变，界面展示、撤销回填只看这里。
 */
@Serializable
data class MessageMeta(val injected: InjectedPrompt? = null)

private const val INJECTED_TITLE_LIMIT = 200

/** 注入提示词超过此行数时才折叠为预览；短提示词原样展示。 */
internal const val INJECTED_PROMPT_COLLAPSE_LINES = 4

private val messageMetaJson = Json { ignoreUnknownKeys = true }

private val BLANK_LINE = Regex("\\n\\s*\\n")

/**
 * 折叠态正文：超过 [INJECTED_PROMPT_COLLAPSE_LINES] 行且含空行分段时取第一段；
 * 否则返回 null（全文照常展示，不出展开开关）。
 */
internal fun injectedPromptPreview(text: String): String? {
    val body = text.trim()
    if (body.lines().size <= INJECTED_PROMPT_COLLAPSE_LINES) return null
    val first = body.split(BLANK_LINE, limit = 2).first().trim()
    return first.takeIf { it.isNotEmpty() && it != body }
}

/**
 * 撤销/编辑时回填输入框的文本：代发消息且指令名是斜杠命令时回填命令本身（如 `/skill args`），
 * 其余代发提示词（非用户键入）回填空串。普通消息返回 null，由调用方回填原 content。
 */
internal fun injectedRestoreText(title: String?): String? {
    if (title.isNullOrBlank()) return null
    return if (title.startsWith("/")) title else ""
}

/** 序列化为 [AgentMessageEntity.metaJson]；[title] 为空时返回 null（按普通消息处理）。
 *  斜杠命令的 title 是用户输入的命令原文，超长时也不截断（撤销要原样回填），展示靠 UI 单行省略。 */
internal fun injectedMetaJson(title: String): String? {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return null
    val stored = if (trimmed.startsWith("/")) trimmed else trimmed.take(INJECTED_TITLE_LIMIT)
    return messageMetaJson.encodeToString(MessageMeta(injected = InjectedPrompt(stored)))
}

/** 读取元数据里的注入动作名；缺失或格式不对返回 null，调用方回退为普通用户消息。 */
internal fun parseInjectedTitle(metaJson: String?): String? {
    if (metaJson.isNullOrBlank()) return null
    val meta = runCatching { messageMetaJson.decodeFromString<MessageMeta>(metaJson) }.getOrNull() ?: return null
    return meta.injected?.title?.trim()?.takeIf { it.isNotEmpty() }
}
