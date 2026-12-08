package com.aiverse.feature.git.domain.tool

import com.aiverse.feature.agent.domain.tool.ToolResult
import com.aiverse.feature.git.domain.GitRepository
import com.aiverse.feature.workspace.domain.WorkspacePathMapper
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `gitRepo` 的路径口径、remote 脱敏与错误码。
 *
 * 路径相关逻辑分散在两个纯函数与 `WorkspacePathMapper` 之间：前者可离线断言，
 * 后者按宿主 / 容器两套路径空间打桩，验证出入参都过映射——本地模式下 PRoot 把宿主工作区
 * bind 到 `/root/workspace`，工具若直接把宿主路径回显给模型，模型拿它调文件工具会找不到路径。
 */
class GitRepoToolTest {

    // ── isWithinWorkspacePath ──────────────────────────────────

    @Test
    fun containerPathInsideWorkspace_accepted() {
        assertTrue(isWithinWorkspacePath("~/workspace/AiVerse"))
    }

    @Test
    fun workspaceRootItself_accepted() {
        assertTrue(isWithinWorkspacePath("~/workspace"))
    }

    @Test
    fun siblingPrefix_rejected() {
        assertFalse(isWithinWorkspacePath("~/workspaceX/AiVerse"))
    }

    @Test
    fun hostAbsolutePath_rejected() {
        assertFalse(isWithinWorkspacePath("/data/user/0/com.aiverse/files/projects/AiVerse"))
    }

    // ── maskUserInfo ───────────────────────────────────────────

    @Test
    fun urlWithCredentials_masked() {
        assertEquals(
            "https://***@github.com/yhdmgf/AiVerse",
            maskUserInfo("https://user:pass@github.com/yhdmgf/AiVerse")
        )
    }

    @Test
    fun urlWithoutCredentials_unchanged() {
        assertEquals(
            "https://github.com/yhdmgf/AiVerse",
            maskUserInfo("https://github.com/yhdmgf/AiVerse")
        )
    }

    @Test
    fun scpLikeRemote_unchanged() {
        assertEquals("git@github.com:yhdmgf/AiVerse.git", maskUserInfo("git@github.com:yhdmgf/AiVerse.git"))
    }

    @Test
    fun atSignInsidePath_unchanged() {
        assertEquals(
            "https://github.com/yhdmgf/a@b",
            maskUserInfo("https://github.com/yhdmgf/a@b")
        )
    }

    // ── execute ────────────────────────────────────────────────

    @Test
    fun badAction_returnsBadActionCode() = runTest {
        val tool = GitRepoTool(mockk<GitRepository>(), mockk<WorkspacePathMapper>())
        val result = tool.execute(mapOf("action" to JsonPrimitive("nope")))

        assertEquals("GIT_REPO_BAD_ACTION", (result as ToolResult.Error).code)
    }

    @Test
    fun containerNotReady_returnsUnavailable() = runTest {
        val repository = mockk<GitRepository>()
        every { repository.notReadyHint() } returns "容器未就绪，请先到终端页完成初始化"
        val tool = GitRepoTool(repository, mockk())

        val result = tool.execute(mapOf("action" to JsonPrimitive("list")))

        assertEquals("GIT_REPO_UNAVAILABLE", (result as ToolResult.Error).code)
        assertEquals("容器未就绪，请先到终端页完成初始化", result.message)
    }

    @Test
    fun switchWithJsonNullPath_returnsMissingPath() = runTest {
        val repository = mockk<GitRepository>()
        every { repository.notReadyHint() } returns null
        val tool = GitRepoTool(repository, mockk())

        val result = tool.execute(mapOf("action" to JsonPrimitive("switch"), "path" to JsonNull))

        assertEquals("GIT_REPO_MISSING_PATH", (result as ToolResult.Error).code)
    }

    @Test
    fun switchOutsideWorkspace_rejected() = runTest {
        val repository = mockk<GitRepository>()
        val mapper = mockk<WorkspacePathMapper>()
        every { repository.notReadyHint() } returns null
        every { repository.workspaceRoot() } returns "/host/workspace"
        every { mapper.toHostFile("/etc/passwd") } returns File("/etc/passwd")
        every { mapper.toContainerPath("/etc/passwd") } returns "/etc/passwd"
        every { mapper.toContainerPath("/host/workspace") } returns "~/workspace"
        val tool = GitRepoTool(repository, mapper)

        val result = tool.execute(
            mapOf("action" to JsonPrimitive("switch"), "path" to JsonPrimitive("/etc/passwd"))
        )

        assertEquals("GIT_REPO_OUT_OF_WORKSPACE", (result as ToolResult.Error).code)
    }

    @Test
    fun switchToRepoSubdirectory_rejected() = runTest {
        val repository = mockk<GitRepository>()
        val mapper = mockk<WorkspacePathMapper>()
        every { repository.notReadyHint() } returns null
        every { repository.workspaceRoot() } returns "/host/workspace"
        every { mapper.toHostFile("~/workspace/AiVerse/app") } returns File("/host/workspace/AiVerse/app")
        every { mapper.toContainerPath("/host/workspace/AiVerse/app") } returns "~/workspace/AiVerse/app"
        coEvery { repository.discoverRepos() } returns listOf("/host/workspace/AiVerse")
        val tool = GitRepoTool(repository, mapper)

        val result = tool.execute(
            mapOf("action" to JsonPrimitive("switch"), "path" to JsonPrimitive("~/workspace/AiVerse/app"))
        )

        assertEquals("GIT_REPO_NOT_FOUND", (result as ToolResult.Error).code)
    }

    @Test
    fun switchToWorkspaceRoot_switches() = runTest {
        val repository = mockk<GitRepository>()
        val mapper = mockk<WorkspacePathMapper>()
        every { repository.notReadyHint() } returns null
        every { mapper.toHostFile("~/workspace") } returns File("/host/workspace")
        every { mapper.toContainerPath("/host/workspace") } returns "~/workspace"
        coEvery { repository.discoverRepos() } returns listOf("/host/workspace")
        coEvery { repository.remoteUrlAt("/host/workspace") } returns "git@github.com:yhdmgf/AiVerse.git"
        every { repository.setRepoPath("/host/workspace") } just Runs
        val tool = GitRepoTool(repository, mapper)

        val result = tool.execute(
            mapOf("action" to JsonPrimitive("switch"), "path" to JsonPrimitive("~/workspace"))
        )

        assertTrue(result is ToolResult.Success)
        verify { repository.setRepoPath("/host/workspace") }
    }

    @Test
    fun switchWithNoDiscoveredRepos_returnsNotFound() = runTest {
        val repository = mockk<GitRepository>()
        val mapper = mockk<WorkspacePathMapper>()
        every { repository.notReadyHint() } returns null
        every { mapper.toHostFile("~/workspace/AiVerse") } returns File("/host/workspace/AiVerse")
        every { mapper.toContainerPath("/host/workspace/AiVerse") } returns "~/workspace/AiVerse"
        coEvery { repository.discoverRepos() } returns emptyList()
        val tool = GitRepoTool(repository, mapper)

        val result = tool.execute(
            mapOf("action" to JsonPrimitive("switch"), "path" to JsonPrimitive("~/workspace/AiVerse"))
        )

        assertEquals("GIT_REPO_NOT_FOUND", (result as ToolResult.Error).code)
    }

    @Test
    fun switchToDiscoveredRepo_switchesAndMasksRemote() = runTest {
        val repository = mockk<GitRepository>()
        val mapper = mockk<WorkspacePathMapper>()
        every { repository.notReadyHint() } returns null
        every { repository.workspaceRoot() } returns "/host/workspace"
        every { mapper.toHostFile("~/workspace/AiVerse") } returns File("/host/workspace/AiVerse")
        every { mapper.toContainerPath("/host/workspace/AiVerse") } returns "~/workspace/AiVerse"
        coEvery { repository.discoverRepos() } returns listOf("/host/workspace/AiVerse")
        coEvery { repository.remoteUrlAt("/host/workspace/AiVerse") } returns
            "https://user:pass@github.com/yhdmgf/AiVerse"
        every { repository.setRepoPath("/host/workspace/AiVerse") } just Runs
        val tool = GitRepoTool(repository, mapper)

        val result = tool.execute(
            mapOf("action" to JsonPrimitive("switch"), "path" to JsonPrimitive("~/workspace/AiVerse"))
        )

        assertTrue(result is ToolResult.Success)
        val data = (result as ToolResult.Success).data as JsonObject
        assertEquals("~/workspace/AiVerse", data["current"]!!.jsonPrimitive.content)
        assertEquals("https://***@github.com/yhdmgf/AiVerse", data["remote"]!!.jsonPrimitive.content)
        verify { repository.setRepoPath("/host/workspace/AiVerse") }
    }

    @Test
    fun list_reportsContainerPathsAndCurrentFlag() = runTest {
        val repository = mockk<GitRepository>()
        val mapper = mockk<WorkspacePathMapper>()
        every { repository.notReadyHint() } returns null
        every { repository.currentRepoPath } returns "/host/workspace/AiVerse"
        every { repository.workspaceRoot() } returns "/host/workspace"
        coEvery { repository.discoverRepos() } returns
            listOf("/host/workspace/AiVerse", "/host/workspace/aiverse-plugins")
        coEvery { repository.remoteUrlAt("/host/workspace/AiVerse") } returns
            "https://github.com/yhdmgf/AiVerse"
        coEvery { repository.remoteUrlAt("/host/workspace/aiverse-plugins") } returns ""
        every { mapper.toContainerPath("/host/workspace") } returns "~/workspace"
        every { mapper.toContainerPath("/host/workspace/AiVerse") } returns "~/workspace/AiVerse"
        every { mapper.toContainerPath("/host/workspace/aiverse-plugins") } returns
            "~/workspace/aiverse-plugins"
        val tool = GitRepoTool(repository, mapper)

        val result = tool.execute(mapOf("action" to JsonPrimitive("list")))

        assertTrue(result is ToolResult.Success)
        val data = (result as ToolResult.Success).data as JsonObject
        assertEquals("~/workspace", data["workspaceRoot"]!!.jsonPrimitive.content)
        assertEquals("~/workspace/AiVerse", data["current"]!!.jsonPrimitive.content)
        val repos = data["repos"] as JsonArray
        assertEquals(2, repos.size)
        val first = repos[0] as JsonObject
        assertEquals("~/workspace/AiVerse", first["path"]!!.jsonPrimitive.content)
        assertEquals(true, first["current"]!!.jsonPrimitive.content.toBoolean())
    }
}