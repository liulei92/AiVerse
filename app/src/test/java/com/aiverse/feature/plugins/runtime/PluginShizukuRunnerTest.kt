package com.aiverse.feature.plugins.runtime

import com.aiverse.feature.agent.domain.shizuku.ShizukuCommandResult
import com.aiverse.feature.agent.domain.shizuku.ShizukuFileTransferRunner
import com.aiverse.feature.agent.domain.shizuku.ShizukuManager
import com.aiverse.feature.agent.domain.shizuku.ShizukuState
import com.aiverse.feature.agent.domain.shizuku.ShizukuTransferException
import com.aiverse.feature.agent.domain.shizuku.ShizukuTransferFile
import com.aiverse.feature.plugins.data.PluginRecord
import com.aiverse.feature.plugins.data.PluginShizukuPermissionRepository
import com.aiverse.feature.plugins.domain.InstalledPlugin
import com.aiverse.feature.plugins.domain.PluginInstallOrigin
import com.aiverse.feature.plugins.domain.PluginManager
import com.aiverse.feature.plugins.domain.PluginManifest
import com.aiverse.feature.plugins.domain.newmodel.PluginContent
import com.aiverse.feature.plugins.domain.newmodel.PluginShizukuDefinition
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class PluginShizukuRunnerTest {

    private val pluginId = "demo.shizuku"

    private val pluginManager: PluginManager = mockk()
    private val shizukuManager: ShizukuManager = mockk(relaxed = true)
    private val permissionRepository: PluginShizukuPermissionRepository = mockk(relaxed = true)
    private val fileTransfer: ShizukuFileTransferRunner = mockk(relaxed = true)

    private val runner = PluginShizukuRunner(
        pluginManager = pluginManager,
        shizukuManager = shizukuManager,
        permissionRepository = permissionRepository,
        fileTransfer = fileTransfer
    )

    private fun activePlugin(declared: Boolean): InstalledPlugin {
        val manifest = mockk<PluginManifest> { every { id } returns pluginId }
        val content = if (declared) {
            PluginContent(shizuku = PluginShizukuDefinition(pluginId = pluginId, purpose = "run commands"))
        } else {
            PluginContent()
        }
        return InstalledPlugin(
            manifest = manifest,
            installDir = File("/tmp/demo.shizuku"),
            enabled = true,
            content = content,
            source = PluginInstallOrigin(kind = PluginInstallOrigin.KIND_LOCAL),
            record = PluginRecord(
                id = pluginId,
                version = "1.0.0",
                enabled = true,
                installedAt = 0L,
                origin = "local",
                archiveSha256 = "",
                manifestSha256 = ""
            )
        )
    }

    private fun givenPlugin(declared: Boolean = true, state: ShizukuState = ShizukuState.READY) {
        every { pluginManager.plugins } returns MutableStateFlow(listOf(activePlugin(declared)))
        every { pluginManager.ensureLoaded() } returns Unit
        every { shizukuManager.state } returns MutableStateFlow(state)
        coEvery { shizukuManager.runCommand(any(), any()) } returns ShizukuCommandResult("ok", 0)
        coEvery { fileTransfer.run(any(), any(), any(), any()) } returns ShizukuCommandResult("ok", 0)
    }

    private suspend fun assertRejected(code: String, block: suspend () -> Unit) {
        try {
            block()
            throw AssertionError("应抛 PluginShizukuException($code)，但成功返回")
        } catch (e: PluginShizukuException) {
            assertEquals(code, e.code)
        }
    }

    @Test
    fun requireGrant_passesWhenDeclaredAndGranted() = runTest {
        givenPlugin()
        coEvery { permissionRepository.isGranted(pluginId) } returns true

        runner.requireGrant(pluginId)

        coVerify(exactly = 1) { permissionRepository.isGranted(pluginId) }
    }

    @Test
    fun exec_runsCommandAfterGrant() = runTest {
        givenPlugin()
        coEvery { permissionRepository.isGranted(pluginId) } returns true

        val result = runner.exec(pluginId, "pm list packages", 30)

        assertEquals("ok", result.output)
        coVerify { shizukuManager.runCommand("pm list packages", 30_000L) }
        coVerify(exactly = 0) { fileTransfer.run(any(), any(), any(), any()) }
    }

    @Test
    fun exec_rejectsWithoutUserGrant() = runTest {
        givenPlugin()
        coEvery { permissionRepository.isGranted(pluginId) } returns false

        assertRejected("SHIZUKU_NOT_AUTHORIZED") {
            runner.exec(pluginId, "settings get global zen_mode", 30)
        }
    }

    @Test
    fun exec_rejectsWithoutDeclarationEvenWhenGranted() = runTest {
        givenPlugin(declared = false)
        coEvery { permissionRepository.isGranted(pluginId) } returns true

        assertRejected("SHIZUKU_NOT_DECLARED") {
            runner.exec(pluginId, "settings get global zen_mode", 30)
        }
    }

    @Test
    fun exec_rejectsInactivePlugin() = runTest {
        every { pluginManager.plugins } returns MutableStateFlow(emptyList())
        every { pluginManager.ensureLoaded() } returns Unit

        assertRejected("PLUGIN_INACTIVE") {
            runner.exec(pluginId, "settings get global zen_mode", 30)
        }
    }

    @Test
    fun exec_reportsNotReadyState() = runTest {
        givenPlugin(state = ShizukuState.NOT_RUNNING)
        coEvery { permissionRepository.isGranted(pluginId) } returns true

        assertRejected("SHIZUKU_NOT_READY") {
            runner.exec(pluginId, "settings get global zen_mode", 30)
        }
    }

    @Test
    fun exec_rejectsEmptyCommand() = runTest {
        givenPlugin()
        coEvery { permissionRepository.isGranted(pluginId) } returns true

        assertRejected("PARAM_INVALID") {
            runner.exec(pluginId, "   ", 30)
        }
    }

    @Test
    fun exec_withPushPull_delegatesToFileTransferRunner() = runTest {
        givenPlugin()
        coEvery { permissionRepository.isGranted(pluginId) } returns true
        coEvery { fileTransfer.run(any(), any(), any(), any()) } returns ShizukuCommandResult("transferred", 0)
        val push = listOf(ShizukuTransferFile("/tmp/a.sh", "a.sh"))
        val pull = listOf(ShizukuTransferFile("/tmp/out.txt", "out.txt"))

        val result = runner.exec(
            pluginId,
            "sh /data/local/tmp/aiverse-shizuku/a.sh",
            30,
            push,
            pull
        )

        assertEquals("transferred", result.output)
        coVerify {
            fileTransfer.run("sh /data/local/tmp/aiverse-shizuku/a.sh", 30_000L, push, pull)
        }
        coVerify(exactly = 0) { shizukuManager.runCommand(any(), any()) }
    }

    @Test
    fun exec_mapsInvalidTransferFileToParamInvalid() = runTest {
        givenPlugin()
        coEvery { permissionRepository.isGranted(pluginId) } returns true
        coEvery { fileTransfer.run(any(), any(), any(), any()) } throws
            ShizukuTransferException("INVALID_FILE", "推送失败：工作区文件不存在")

        assertRejected("PARAM_INVALID") {
            runner.exec(pluginId, "id", 30, listOf(ShizukuTransferFile("/tmp/x", "x")), emptyList())
        }
    }
}
