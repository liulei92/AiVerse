package com.aiverse.feature.agent.domain.tool.picker

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AskPickerManager.cancelForPlugin] 的收敛行为：插件侧调用超时后，只剩它自己的面板被收回。
 */
class AskPickerManagerTest {

    private fun request(id: String, pluginId: String, sessionId: String = "s1") = PendingPicker(
        id = id,
        title = "选一个",
        options = listOf(PickerOption("a", "A")),
        sessionId = sessionId,
        pluginId = pluginId
    )

    @Test
    fun `cancelForPlugin 撤销该插件的待决请求并 settle 成 canceled`() = runTest {
        val manager = AskPickerManager()
        val mine = async { manager.awaitPick(request("r1", "p.mine")) }
        manager.pendingPicker.first { it?.id == "r1" }

        manager.cancelForPlugin("p.mine")

        assertTrue(mine.await().canceled)
        assertNull(manager.pendingPicker.value)
    }

    @Test
    fun `cancelForPlugin 不动其它插件的请求`() = runTest {
        val manager = AskPickerManager()
        val mine = async { manager.awaitPick(request("r1", "p.mine")) }
        val other = async { manager.awaitPick(request("r2", "p.other")) }
        manager.pendingPicker.first { it != null }

        manager.cancelForPlugin("p.mine")

        assertTrue(mine.await().canceled)
        // 另一插件的请求仍在表里，面板回落到它，用户选择后照常唤醒。
        assertEquals("r2", manager.pendingPicker.value?.id)
        manager.resolve("r2", PickerAnswer(selected = "a"))
        assertEquals("a", other.await().selected)
    }

    @Test
    fun `cancelForPlugin 一次撤销同插件的多条请求`() = runTest {
        val manager = AskPickerManager()
        val first = async { manager.awaitPick(request("r1", "p.mine", "s1")) }
        val second = async { manager.awaitPick(request("r2", "p.mine", "s2")) }
        manager.pendingPicker.first { it != null }

        manager.cancelForPlugin("p.mine")

        assertTrue(first.await().canceled)
        assertTrue(second.await().canceled)
        assertNull(manager.pendingPicker.value)
    }

    @Test
    fun `cancelForPlugin 无匹配请求时保持现状`() = runTest {
        val manager = AskPickerManager()
        val mine = async { manager.awaitPick(request("r1", "p.mine")) }
        manager.pendingPicker.first { it != null }

        manager.cancelForPlugin("p.nobody")

        assertEquals("r1", manager.pendingPicker.value?.id)
        manager.resolve("r1", PickerAnswer(selected = "a"))
        assertEquals("a", mine.await().selected)
    }
}
