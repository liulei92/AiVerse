package com.aiverse.feature.settings

import com.aiverse.feature.settings.domain.model.ProviderKey
import com.aiverse.feature.settings.domain.model.ProviderKeyImportError
import com.aiverse.feature.settings.domain.model.ProviderKeyImportResult
import com.aiverse.feature.settings.domain.model.ProviderKeyImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderKeyImportTest {

    @Test
    fun `换行分隔的 key 默认权重都是 1`() {
        val result = ProviderKeyImporter.parse("sk-a\nsk-b\nsk-c")

        val success = result as ProviderKeyImportResult.Success
        assertEquals(listOf("sk-a", "sk-b", "sk-c"), success.keys.map { it.value })
        assertEquals(listOf(1, 1, 1), success.keys.map { it.weight })
        assertEquals(0, success.skippedDuplicates)
    }

    @Test
    fun `空行与首尾空白被忽略且不计入行号`() {
        val result = ProviderKeyImporter.parse("\n  sk-a  \n\n   \nsk-b\n")

        val success = result as ProviderKeyImportResult.Success
        assertEquals(listOf("sk-a", "sk-b"), success.keys.map { it.value })
        assertEquals(listOf(1, 1), success.keys.map { it.weight })
    }

    @Test
    fun `已有的 key 不再重复导入`() {
        val existing = listOf(
            ProviderKey("sk-a", weight = 1, name = "主号"),
            ProviderKey("sk-b", weight = 2),
            ProviderKey("sk-c", weight = 3)
        )

        val result = ProviderKeyImporter.parse("sk-a\nsk-b\nsk-c\nsk-d", existing)

        val success = result as ProviderKeyImportResult.Success
        assertEquals(listOf("sk-d"), success.keys.map { it.value })
        assertEquals(3, success.skippedDuplicates)
        // 已有条目的权重不受影响，新条目默认 1
        assertEquals(1, success.keys.single().weight)
    }

    @Test
    fun `同一批里重复的 key 只收第一条`() {
        val result = ProviderKeyImporter.parse("sk-a\nsk-a\nsk-b")

        val success = result as ProviderKeyImportResult.Success
        assertEquals(listOf("sk-a", "sk-b"), success.keys.map { it.value })
        assertEquals(1, success.skippedDuplicates)
    }

    @Test
    fun `全重复时返回空列表`() {
        val result = ProviderKeyImporter.parse("sk-a", listOf(ProviderKey("sk-a")))

        val success = result as ProviderKeyImportResult.Success
        assertTrue(success.keys.isEmpty())
    }

    @Test
    fun `可带名称与权重第三列`() {
        val result = ProviderKeyImporter.parse("sk-a,主号,0\nsk-b,备用")

        val success = result as ProviderKeyImportResult.Success
        assertEquals(listOf("主号", "备用"), success.keys.map { it.name })
        assertEquals(listOf(0, 1), success.keys.map { it.weight })
    }

    @Test
    fun `非法字符导致整批失败并给出行号`() {
        val result = ProviderKeyImporter.parse("sk-a\nsk b\nsk-c")

        val failure = result as ProviderKeyImportResult.Failure
        assertEquals(2, failure.lineNumber)
        assertEquals(ProviderKeyImportError.INVALID_KEY, failure.reason)
    }

    @Test
    fun `空 key 报格式错误`() {
        val result = ProviderKeyImporter.parse("sk-a\n,名称")

        val failure = result as ProviderKeyImportResult.Failure
        assertEquals(2, failure.lineNumber)
        assertEquals(ProviderKeyImportError.EMPTY_KEY, failure.reason)
    }

    @Test
    fun `权重超出范围报错`() {
        val result = ProviderKeyImporter.parse("sk-a,主号,abc")

        val failure = result as ProviderKeyImportResult.Failure
        assertEquals(1, failure.lineNumber)
        assertEquals(ProviderKeyImportError.INVALID_WEIGHT, failure.reason)
    }

    @Test
    fun `超过三列报错`() {
        val result = ProviderKeyImporter.parse("sk-a,主号,1,多余")

        val failure = result as ProviderKeyImportResult.Failure
        assertEquals(ProviderKeyImportError.TOO_MANY_COLUMNS, failure.reason)
    }

    @Test
    fun `允许点横线下划线与数字组成的 key`() {
        val result = ProviderKeyImporter.parse("sk-proj_1.2.3")

        val success = result as ProviderKeyImportResult.Success
        assertEquals("sk-proj_1.2.3", success.keys.single().value)
    }
}
