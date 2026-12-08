package com.aiverse.feature.plugins.runtime

import com.aiverse.feature.plugins.domain.session.PluginSessionAttachment
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `sessionSource.sendMessage` 入参组装（[buildSessionSendArgs]）的纯逻辑用例。
 * 关键约束：没有附件时不出现 `attachments` 字段，老插件收到的参数形状不变。
 */
class PluginSessionSendArgsTest {

    @Test
    fun withoutAttachments_keepsLegacyShape() {
        val args = buildSessionSendArgs(
            sessionId = "s1",
            message = "hi",
            operationId = "op1",
            attachments = emptyList()
        )
        assertEquals("s1", args.string("sessionId"))
        assertEquals("hi", args.string("message"))
        assertEquals("op1", args.string("operationId"))
        assertNull(args["attachments"])
        assertEquals(3, args.size)
    }

    @Test
    fun withAttachments_emitsMetadataAndPathOnly() {
        val args = buildSessionSendArgs(
            sessionId = "s1",
            message = "看下这个",
            operationId = "op1",
            attachments = listOf(
                PluginSessionAttachment(
                    name = "report.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 2048,
                    path = "/workspace/report.pdf"
                )
            )
        )
        val attachments = args["attachments"] as JsonArray
        assertEquals(1, attachments.size)
        val item = attachments[0] as JsonObject
        assertEquals("report.pdf", item.string("name"))
        assertEquals("application/pdf", item.string("mimeType"))
        assertEquals(2048L, (item["size"] as JsonPrimitive).content.toLong())
        assertEquals("/workspace/report.pdf", item.string("path"))
        // 只传元信息：不能内联字节，否则大文件会把 IPC 参数撑爆。
        assertTrue(item.keys.none { it == "base64" || it == "data" })
    }

    @Test
    fun multipleAttachments_keepOrder() {
        val args = buildSessionSendArgs(
            sessionId = "s1",
            message = "两张图",
            operationId = "op1",
            attachments = listOf(
                PluginSessionAttachment("a.png", "image/png", 1, "/workspace/a.png"),
                PluginSessionAttachment("b.png", "image/png", 2, "/workspace/b.png")
            )
        )
        val names = (args["attachments"] as JsonArray).map {
            ((it as JsonObject)["name"] as JsonPrimitive).content
        }
        assertEquals(listOf("a.png", "b.png"), names)
    }

    private fun JsonObject.string(key: String): String =
        (this[key] as JsonPrimitive).content
}
