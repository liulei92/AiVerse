package com.aiverse.feature.plugins.presentation

import com.aiverse.core.util.FileLogger
import com.aiverse.feature.plugins.data.PluginDevSettingsRepository
import com.aiverse.feature.plugins.data.SOURCE_DEVELOPMENT
import com.aiverse.feature.plugins.domain.InstalledPlugin
import com.aiverse.feature.plugins.domain.ManifestParseResult
import com.aiverse.feature.plugins.domain.PluginManifestParser
import com.aiverse.feature.plugins.domain.PluginManager
import com.aiverse.feature.plugins.runtime.PluginDevCommandResult
import com.aiverse.feature.plugins.runtime.PluginDevCommandRunner
import com.aiverse.feature.plugins.runtime.PluginDevPageServer
import com.aiverse.feature.plugins.runtime.PluginDevPageServerState
import com.aiverse.feature.plugins.runtime.PluginRuntimeManager
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 插件本地调试桥使用的开发项目协调器：扫描 `~/.aiverse/plugin-dev` 下的项目，
 * 并提供立即重扫与重载能力。界面里的开发项目列表仍由 [PluginsViewModel] 管理，
 * 这里只负责给调试桥一个不依赖 ViewModel 生命周期的入口。
 */
@Singleton
class PluginDevProjectsCoordinator @Inject constructor(
    private val manager: PluginManager,
    private val devSettingsRepository: PluginDevSettingsRepository,
    private val commandRunner: PluginDevCommandRunner,
    private val pageServer: PluginDevPageServer,
    private val pluginRuntimeManager: PluginRuntimeManager
) {
    /** 调试桥状态里展示的开发项目。 */
    data class DevProjectInfo(
        val dirName: String,
        val manifestId: String,
        val version: String,
        val installed: Boolean,
        val enabled: Boolean,
        val active: Boolean,
        val error: String?,
        val installedPlugin: InstalledPlugin?,
        val dir: File
    )

    private val _devProjects = MutableStateFlow<List<DevProjectInfo>>(emptyList())
    val devProjects: StateFlow<List<DevProjectInfo>> = _devProjects.asStateFlow()

    private val _devMode = MutableStateFlow(false)
    val devMode: StateFlow<Boolean> = _devMode.asStateFlow()

    /** 侧载开关用于调试桥判断当前是否允许开启。 */
    val settings: PluginDevSettingsRepository get() = devSettingsRepository

    /** 立即重扫开发目录并刷新列表。 */
    suspend fun refreshNow() {
        _devProjects.value = withContext(Dispatchers.IO) { scan() }
    }

    /** 重新构建并重载指定开发项目；成功返回 null，失败返回错误文案。 */
    suspend fun reloadDevProject(dirName: String): String? = withContext(Dispatchers.IO) {
        val project = _devProjects.value.firstOrNull { it.dirName == dirName }
            ?: scan().firstOrNull { it.dirName == dirName }
            ?: return@withContext "开发项目不存在: $dirName"
        try {
            val id = PluginManifestParser.developmentPluginId(project.manifestId)
            if (commandRunner.needsBuild(project.dir)) {
                val build = commandRunner.build(
                    dir = project.dir,
                    pluginId = id,
                    skipPages = pageServer.supports(project.dir)
                )
                if (build is PluginDevCommandResult.Failed) {
                    return@withContext build.message.take(MAX_ERROR_DETAIL_CHARS)
                }
            }
            if (!manager.reloadDevelopment(dirName)) {
                return@withContext "重载开发插件失败: $dirName"
            }
            pluginRuntimeManager.closePlugin(id)
            reconcilePageServer(id, project.dir)
            _devProjects.value = scan()
            null
        } catch (e: Exception) {
            FileLogger.w(TAG, "重载开发插件失败: $dirName", e)
            e.message ?: e.javaClass.simpleName
        }
    }

    private fun scan(): List<DevProjectInfo> {
        manager.ensureLoaded()
        val registered = manager.plugins.value.associateBy { it.record.devDirName }
        return manager.devDir.listFiles().orEmpty()
            .filter { it.isDirectory }
            .map { dir ->
                val manifestFile = File(dir, "plugin.json")
                val parsed = runCatching {
                    if (manifestFile.isFile) PluginManifestParser.parse(manifestFile.readText()) else null
                }.getOrNull()
                when (parsed) {
                    is ManifestParseResult.Success -> {
                        val id = PluginManifestParser.developmentPluginId(parsed.manifest.id)
                        val installed = registered[dir.name]?.takeIf { it.id == id }
                        DevProjectInfo(
                            dirName = dir.name,
                            manifestId = parsed.manifest.id,
                            version = parsed.manifest.version.toString(),
                            installed = installed != null,
                            enabled = installed?.enabled == true,
                            active = installed?.isActive == true,
                            error = null,
                            installedPlugin = installed,
                            dir = dir
                        )
                    }
                    else -> DevProjectInfo(
                        dirName = dir.name,
                        manifestId = "",
                        version = "",
                        installed = false,
                        enabled = false,
                        active = false,
                        error = "manifest",
                        installedPlugin = null,
                        dir = dir
                    )
                }
            }
            .sortedBy { it.dirName }
    }

    private fun reconcilePageServer(pluginId: String, dir: File) {
        if (pageServer.supports(dir)) pageServer.start(pluginId, dir) else pageServer.stop(pluginId)
    }

    private companion object {
        const val TAG = "PluginDevProjectsCoordinator"
        const val MAX_ERROR_DETAIL_CHARS = 600
    }
}
