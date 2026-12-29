package com.aiverse.feature.agent.presentation

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.OpenableColumns
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aiverse.MainActivity
import com.aiverse.R
import com.aiverse.core.util.FileLogger
import com.aiverse.core.util.GitIgnoreMatcher
import com.aiverse.core.util.toUserMessage
import com.aiverse.core.util.formatCostUsd
import com.aiverse.feature.agent.data.local.dao.AgentMessageDao
import com.aiverse.feature.agent.domain.checkpoint.CheckpointManager
import com.aiverse.feature.agent.data.local.dao.CheckpointDao
import com.aiverse.feature.agent.data.local.dao.ChatSessionDao
import com.aiverse.feature.agent.data.local.dao.LlmCallRecordDao
import com.aiverse.feature.agent.data.local.dao.TodoItemDao
import com.aiverse.feature.scheduler.data.local.dao.ScheduledTaskDao
import com.aiverse.feature.scheduler.data.local.entity.ScheduledTaskEntity
import com.aiverse.feature.scheduler.domain.model.LogStatus
import com.aiverse.feature.scheduler.domain.model.ScheduledTask
import com.aiverse.feature.scheduler.domain.parser.ScheduleParser
import com.aiverse.feature.scheduler.data.repository.ScheduledTaskRepository
import com.aiverse.feature.agent.domain.model.TodoItem
import com.aiverse.feature.agent.data.local.entity.AgentMessageEntity
import com.aiverse.feature.agent.data.local.entity.ChatSessionEntity
import com.aiverse.feature.agent.domain.container.ContainerInitState
import com.aiverse.feature.agent.domain.container.ContainerOsDetector
import com.aiverse.feature.agent.domain.container.LinuxContainerEngine
import com.aiverse.feature.settings.domain.service.ModelCostCalculator
import com.aiverse.feature.settings.domain.repository.AIProviderRepository
import com.aiverse.feature.settings.data.repository.AgentSoundSettingsRepository
import com.aiverse.feature.settings.data.repository.ContainerSettingsRepository
import com.aiverse.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aiverse.feature.settings.data.repository.ExecutionModeHolder
import com.aiverse.feature.settings.data.repository.GeneralSettingsRepository
import com.aiverse.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aiverse.feature.settings.data.repository.LiveNotificationSettingsRepository
import com.aiverse.feature.settings.data.repository.ApprovalNotificationSettingsRepository
import com.aiverse.feature.settings.data.repository.ModelReasoningEffortRepository
import com.aiverse.feature.settings.data.repository.SchedulerToggleRepository
import com.aiverse.feature.settings.data.repository.TtsToggleRepository
import com.aiverse.feature.settings.data.remote.ModelMetadataService
import com.aiverse.feature.agent.domain.model.AgentMessage
import com.aiverse.feature.agent.domain.model.ChatSession
import com.aiverse.feature.agent.domain.model.CONTEXT_COMPACTION_MARKER
import com.aiverse.feature.agent.domain.model.ReasoningEffort
import com.aiverse.feature.agent.domain.model.ServiceTier
import com.aiverse.feature.agent.domain.provider.preferredOnLevel
import com.aiverse.feature.agent.domain.provider.reasoningCapabilityOf
import com.aiverse.feature.agent.domain.provider.reasoningLevelsForUi
import com.aiverse.feature.agent.domain.notification.AgentNotificationCenter
import com.aiverse.feature.agent.domain.notification.AgentNotificationFormatter
import com.aiverse.feature.agent.domain.mcp.McpManager
import com.aiverse.feature.agent.domain.subagent.AgentDefinition
import com.aiverse.feature.agent.domain.subagent.AgentDefinitionRepository
import com.aiverse.feature.agent.domain.subagent.SubAgentEventBus
import com.aiverse.core.watch.FileChangeHub
import com.aiverse.core.watch.asDirtySignal
import com.aiverse.feature.agent.domain.subagent.SubAgentDigester
import com.aiverse.feature.agent.domain.workflow.AgentWorkflow
import com.aiverse.feature.plugins.runtime.PluginChatDisplayService
import com.aiverse.feature.plugins.runtime.PluginObservationEvents
import com.aiverse.feature.terminal.domain.TabFinishedEvent
import com.aiverse.feature.terminal.domain.TerminalKeepaliveService
import com.aiverse.feature.terminal.domain.TerminalSessionManager
import com.aiverse.feature.terminal.domain.TerminalSessionProvider
import com.aiverse.feature.terminal.domain.takeTailLines
import com.aiverse.feature.workspace.data.repository.WorkspaceRepository
import com.aiverse.feature.workspace.domain.FileAccessProvider
import com.aiverse.feature.workspace.domain.RemoteServerPaths
import com.aiverse.feature.workspace.domain.UriPathResolver
import com.aiverse.feature.workspace.domain.WorkspacePathMapper
import com.aiverse.feature.workspace.domain.model.RemoteConnection
import com.aiverse.feature.workspace.domain.model.RemoteProtocol
import com.aiverse.feature.workspace.domain.repository.RemoteRepository
import com.aiverse.feature.agent.domain.tool.PendingToolPermission
import com.aiverse.feature.agent.domain.tool.ToolPermissionManager
import com.aiverse.feature.agent.domain.tool.ToolRegistry
import com.aiverse.feature.agent.domain.tool.mode.PlanApprovalManager
import com.aiverse.feature.agent.domain.tool.question.AskUserQuestionManager
import com.aiverse.feature.agent.domain.tool.picker.AskPickerManager
import com.aiverse.feature.agent.domain.tool.picker.PendingPicker
import com.aiverse.feature.agent.domain.tool.picker.PickerAnswer
import com.aiverse.feature.agent.domain.session.AgentChatRequestBus
import com.aiverse.feature.agent.domain.session.AgentRunStateStore
import com.aiverse.feature.agent.domain.session.SessionUseCase
import com.aiverse.feature.agent.domain.session.SessionSelectionStore
import com.aiverse.feature.agent.domain.session.MessagePersistenceUseCase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import com.aiverse.feature.backup.domain.BackupManager
import com.aiverse.feature.agent.domain.command.SlashCommand
import com.aiverse.feature.agent.domain.command.ResultRecord
import com.aiverse.feature.agent.domain.command.TaskResultScope
import com.aiverse.feature.agent.domain.command.collectTaskResults
import com.aiverse.feature.agent.domain.command.encodeTaskResultCard
import com.aiverse.feature.agent.domain.command.SlashCommandRegistry
import com.aiverse.feature.agent.domain.command.SlashCommandRegistry.ResolvedCommand
import com.aiverse.feature.agent.domain.command.SlashNavTarget
import com.aiverse.feature.agent.domain.mention.FileMentionRepository
import com.aiverse.feature.agent.domain.mention.FileMentionState
import com.aiverse.feature.agent.domain.skill.Skill
import com.aiverse.feature.agent.presentation.notification.AgentLiveNotificationManager
import com.aiverse.feature.agent.presentation.notification.AgentApprovalNotificationManager
import com.aiverse.feature.agent.presentation.run.AgentRunManager
import com.aiverse.feature.agent.presentation.run.ReasoningDurationEvent
import com.aiverse.feature.agent.presentation.notification.AgentApprovalNotificationManager.ApprovalKind
import com.aiverse.feature.agent.presentation.component.toolRunningLabelRes
import com.aiverse.feature.agent.presentation.component.formatTokenCount
import com.aiverse.feature.plugins.domain.session.PluginSessionAttachment
import com.aiverse.feature.plugins.domain.session.PluginSessionGroup
import com.aiverse.feature.plugins.domain.session.PluginSessionSummary
import com.aiverse.feature.plugins.presentation.PluginSessionUiMapper
import com.aiverse.feature.plugins.runtime.PluginEventBus
import com.aiverse.feature.plugins.runtime.PluginProviderIds
import com.aiverse.feature.plugins.runtime.PluginRemoteRunManager
import com.aiverse.feature.plugins.runtime.PluginSessionEventBus
import com.aiverse.feature.plugins.runtime.PluginSessionRegistry
import com.aiverse.feature.plugins.runtime.PluginSessionSourceService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.util.Calendar
import java.util.UUID
import javax.inject.Inject
import android.widget.Toast
import android.os.SystemClock
import androidx.core.content.FileProvider
import com.aiverse.core.tts.TtsController
import com.aiverse.feature.agent.data.local.dao.RoleDao
import com.aiverse.feature.settings.domain.model.AIProviderConfig
import com.aiverse.feature.settings.domain.model.BalanceConfig
import com.aiverse.feature.settings.domain.model.ModelMetadata
import com.aiverse.feature.settings.domain.model.ProviderType
import com.aiverse.feature.settings.domain.model.modelMetadataKey
import com.aiverse.feature.settings.data.repository.AppearanceSettingsRepository
import com.aiverse.feature.settings.data.repository.BalanceSettingsRepository
import com.aiverse.feature.settings.data.remote.BalanceFetcher
import com.aiverse.feature.settings.data.repository.DefaultRoleSettingsRepository
import com.aiverse.feature.settings.data.repository.ExecutionMode
import com.aiverse.feature.settings.data.repository.InputBarPrefs
import com.aiverse.feature.settings.data.repository.InputBarSettingsRepository
import com.aiverse.feature.settings.data.repository.StartupSessionMode
import com.aiverse.feature.agent.domain.model.AgentContext
import com.aiverse.feature.agent.domain.model.AgentImage
import com.aiverse.feature.agent.domain.model.AgentMode
import com.aiverse.feature.agent.domain.model.GoalStatus
import com.aiverse.feature.agent.domain.model.Role
import com.aiverse.feature.agent.domain.notification.AgentNotificationKind
import com.aiverse.feature.agent.domain.notification.NotificationOutcome
import com.aiverse.feature.agent.domain.notification.PendingNotification
import com.aiverse.feature.agent.domain.permission.PermissionChoice
import com.aiverse.feature.agent.domain.permission.ToolPermissionPolicyEngine
import com.aiverse.feature.agent.domain.subagent.SubAgentEvent
import com.aiverse.feature.agent.domain.subagent.SubAgentDigest
import com.aiverse.feature.agent.domain.subagent.SubAgentEventType
import com.aiverse.feature.workspace.domain.FileEntry
import com.aiverse.feature.workspace.domain.isValidFileEntryName
import com.aiverse.feature.agent.domain.workflow.AgentEvent
import com.aiverse.feature.agent.domain.workflow.OptimizeResult
import com.aiverse.feature.agent.domain.repository.InstalledAppRepository
import java.io.BufferedOutputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.aiverse.feature.agent.domain.tool.mode.PlanApprovalChoice
import com.aiverse.feature.agent.domain.tool.mode.PlanApprovalRequest
import com.aiverse.feature.agent.domain.tool.question.PendingUserQuestion
import com.aiverse.feature.agent.domain.tool.question.UserQuestionAnswer
import com.aiverse.feature.agent.domain.session.AgentChatRequest
import com.aiverse.feature.agent.domain.command.SlashCommandContext
import com.aiverse.feature.agent.presentation.AgentAttachment
import com.aiverse.feature.agent.presentation.component.BalanceCapsuleState
import com.aiverse.feature.agent.presentation.component.PendingUploadAttachment
import com.aiverse.feature.agent.presentation.component.dedupKey
import com.aiverse.feature.agent.presentation.component.RewindOption
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import com.aiverse.feature.agent.presentation.run.acknowledgeRenderedAssistant
import com.aiverse.feature.agent.presentation.run.clearContextUsage
import com.aiverse.feature.agent.presentation.run.clearSessionRuntimeState
import com.aiverse.feature.agent.presentation.run.compactSession
import com.aiverse.feature.agent.presentation.run.enqueueAgentRequest
import com.aiverse.feature.agent.presentation.run.hasActiveSessions
import com.aiverse.feature.agent.presentation.run.interjectQueuedRequest
import com.aiverse.feature.agent.presentation.run.isSessionRunning
import com.aiverse.feature.agent.presentation.run.markCommandStarted
import com.aiverse.feature.agent.presentation.run.moveQueuedRequest
import com.aiverse.feature.agent.presentation.run.notifyParentSubAgentStopped
import com.aiverse.feature.agent.presentation.run.onCommandFinished
import com.aiverse.feature.agent.presentation.run.removeQueuedRequest
import com.aiverse.feature.agent.presentation.run.resetGoalEmptyTurns
import com.aiverse.feature.agent.presentation.run.setSelectedLocalSession
import com.aiverse.feature.agent.presentation.run.start
import com.aiverse.feature.agent.presentation.run.stopAgentSession
import com.aiverse.feature.agent.presentation.run.stopAllAgents
import com.aiverse.feature.agent.presentation.run.suspendSessionForRewind
import com.aiverse.feature.agent.presentation.run.updateQueuedRequest

// 从 AIAgentViewModel 拆出的扩展函数：文件浏览批量操作、分享与导入导出

    /** 设置文件树同级排序方式。 */
    internal fun AIAgentViewModel.setBrowseSortMode(mode: BrowseSortMode) {
        _browseSortMode.value = mode
    }

    /** 多选剪切：把 [paths] 存入批量剪切板（类型=移动），清空单条剪切板避免混淆。 */
    internal fun AIAgentViewModel.cutEntries(paths: Set<String>) {
        if (paths.isEmpty()) return
        _browseBatchCut.value = paths
        _browseBatchCutIsCut.value = true
        _browseClipboard.value = null
        runCatching {
            Toast.makeText(
                context,
                context.getString(R.string.file_browser_move_cut_hint, paths.size),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /** 多选复制：把 [paths] 存入批量剪切板（类型=复制），清空单条剪切板避免混淆。 */
    internal fun AIAgentViewModel.copyEntries(paths: Set<String>) {
        if (paths.isEmpty()) return
        _browseBatchCut.value = paths
        _browseBatchCutIsCut.value = false
        _browseClipboard.value = null
        runCatching {
            Toast.makeText(
                context,
                context.getString(R.string.file_browser_copy_hint, paths.size),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    internal fun AIAgentViewModel.clearBatchCut() {
        _browseBatchCut.value = emptySet()
        _browseBatchCutIsCut.value = true
    }

    /** 把批量剪切板内容粘贴到 [targetDir]；复制不删源，移动粘贴后删源；逐条处理，部分失败不影响其余。 */
    internal fun AIAgentViewModel.pasteEntries(targetDir: String, onResult: (Boolean) -> Unit) = mutateBrowse(
        busyPaths = _browseBatchCut.value,
        onResult = onResult
    ) {
        val sources = _browseBatchCut.value
        if (sources.isEmpty()) {
            false
        } else {
            val isCut = _browseBatchCutIsCut.value
            var allOk = true
            var doneCount = 0
            for (src in sources) {
                val name = src.substringAfterLast('/')
                if (name.isEmpty()) continue
                val target = childPathPrefix(targetDir) + name
                if (target == src || target.startsWith("${src.trimEnd('/')}/")) continue
                runCatching {
                    if (isCut) fileAccess.move(src, target, overwrite = false)
                    else fileAccess.copy(src, target, overwrite = false)
                }.onSuccess { doneCount++ }.onFailure { allOk = false }
            }
            _browseBatchCut.value = emptySet()
            _browseBatchCutIsCut.value = true
            if (doneCount > 0) {
                runCatching {
                    val msgRes = if (isCut) R.string.file_browser_move_success
                    else R.string.file_browser_copy_success
                    Toast.makeText(context, context.getString(msgRes, doneCount), Toast.LENGTH_SHORT).show()
                }
            }
            allOk
        }
    }

    /** 分享条目：单文件直接 FileProvider 授权；多文件/文件夹打包 zip 后分享。 */
    internal fun AIAgentViewModel.shareEntries(paths: Set<String>) {
        if (paths.isEmpty()) return
        viewModelScope.launch {
            val payload = withContext(Dispatchers.IO) {
                runCatching {
                    val directFile = paths.size == 1 && !fileAccess.isDirectory(paths.first())
                    val uris = buildShareUris(paths)
                    val mimeType = if (directFile) shareMimeType(paths) else "application/zip"
                    uris to mimeType
                }.getOrNull()
            } ?: run {
                Toast.makeText(context, context.getString(R.string.file_browser_share_failed), Toast.LENGTH_SHORT).show()
                return@launch
            }
            val (uris, mimeType) = payload
            if (uris.isEmpty()) {
                Toast.makeText(context, context.getString(R.string.file_browser_share_failed), Toast.LENGTH_SHORT).show()
                return@launch
            }
            val intent = if (uris.size == 1) {
                Intent(Intent.ACTION_SEND).apply {
                    type = mimeType
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } else {
                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            runCatching {
                context.startActivity(
                    Intent.createChooser(intent, context.getString(R.string.file_browser_share))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                Toast.makeText(context, context.getString(R.string.file_browser_share_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    internal fun AIAgentViewModel.buildShareUris(paths: Set<String>): List<Uri> {
        val authority = "${context.packageName}.fileprovider"
        // 单文件：直接授权（不打包）
        if (paths.size == 1) {
            val p = paths.first()
            if (!fileAccess.isDirectory(p)) {
                val local = fileAccess.copyToLocal(p)
                return listOf(FileProvider.getUriForFile(context, authority, local))
            }
        }
        // 多文件或含文件夹：打包 zip
        val zipFile = File(context.cacheDir, "share_${System.currentTimeMillis()}.zip")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            addSelectedPathsToZip(zos, paths)
        }
        return listOf(FileProvider.getUriForFile(context, authority, zipFile))
    }

    /** 把选中的多条路径写入 zip；顶层同名项自动加序号，避免同名文件来自不同目录时撞坏 zip。 */
    internal fun AIAgentViewModel.addSelectedPathsToZip(zos: ZipOutputStream, paths: Set<String>) {
        val usedNames = mutableSetOf<String>()
        for (p in paths.sorted()) {
            val rawName = p.substringAfterLast('/').ifEmpty { "root" }
            val entryName = uniqueZipEntryName(rawName, usedNames)
            addToZip(zos, p, entryName)
        }
    }

    private fun uniqueZipEntryName(rawName: String, usedNames: MutableSet<String>): String {
        if (usedNames.add(rawName)) return rawName
        val dot = rawName.lastIndexOf('.')
        val stem = if (dot > 0) rawName.substring(0, dot) else rawName
        val extension = if (dot > 0) rawName.substring(dot) else ""
        var index = 2
        while (true) {
            val candidate = "$stem ($index)$extension"
            if (usedNames.add(candidate)) return candidate
            index++
        }
    }

    internal fun AIAgentViewModel.addToZip(zos: ZipOutputStream, path: String, entryName: String) {
        if (fileAccess.isDirectory(path)) {
            val children = runCatching { fileAccess.listFiles(path) }.getOrDefault(emptyList())
            if (children.isEmpty()) {
                runCatching { zos.putNextEntry(ZipEntry("$entryName/")); zos.closeEntry() }
            } else {
                for (child in children) {
                    addToZip(zos, childPathPrefix(path) + child.name, "$entryName/${child.name}")
                }
            }
        } else {
            runCatching {
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(fileAccess.readBytes(path))
                zos.closeEntry()
            }
        }
    }

    internal fun AIAgentViewModel.shareMimeType(paths: Set<String>): String {
        val p = paths.first()
        if (fileAccess.isDirectory(p)) return "application/zip"
        return when (p.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "md" -> "text/markdown"
            "txt" -> "text/plain"
            "json" -> "application/json"
            "zip" -> "application/zip"
            else -> "*/*"
        }
    }

    /** 导入：从 SAF Uri 列表读取并写入 [targetDir]。返回导入成功数。 */
    internal fun AIAgentViewModel.importFiles(uris: List<Uri>, targetDir: String, onResult: (Int) -> Unit) = viewModelScope.launch {
        var count = 0
        withContext(Dispatchers.IO) {
            for (uri in uris) {
                val name = queryUriFileName(uri) ?: continue
                if (!isValidFileEntryName(name)) continue
                val target = childPathPrefix(targetDir) + name
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        fileAccess.writeStream(target, input, overwrite = true)
                        count++
                    }
                }
            }
        }
        if (count > 0) refreshBrowse()
        onResult(count)
    }

    internal fun AIAgentViewModel.queryUriFileName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    /** 导出：把 [paths] 打包 zip 写入 SAF 目标 [destUri]。 */
    internal fun AIAgentViewModel.exportEntries(paths: Set<String>, destUri: Uri, onResult: (Boolean) -> Unit) = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    ZipOutputStream(BufferedOutputStream(out)).use { zos ->
                        addSelectedPathsToZip(zos, paths)
                    }
                    true
                } ?: false
            }.getOrDefault(false)
        }
        onResult(ok)
    }
