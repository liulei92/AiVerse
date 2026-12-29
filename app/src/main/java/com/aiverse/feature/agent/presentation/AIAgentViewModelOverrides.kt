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
import com.aiverse.feature.agent.domain.model.injectedMetaJson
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

// 从 AIAgentViewModel 拆出的扩展函数：接口回调实现

    /** /init —— 触发 agent 回合，分析代码库并生成/改进项目规则文件。 */
internal fun AIAgentViewModel.initProjectImpl(prompt: String) {
        val sid = _currentSessionId.value ?: return
        enqueueAgentRequest(
            request = prompt,
            projectRoot = _currentWorkspace.value,
            targetSessionId = sid,
            isAutoTrigger = true
        )
}

    /** /help —— 触发 agent 回合，智能检索官网文档并附来源回答。 */
internal fun AIAgentViewModel.showHelpImpl(prompt: String) {
        val sid = _currentSessionId.value ?: return
        enqueueAgentRequest(
            request = prompt,
            projectRoot = _currentWorkspace.value,
            targetSessionId = sid,
            isAutoTrigger = true
        )
}

/** 技能轮请求入队：[sid] 为命令行解析时锁定的会话，避免执行间隙切换会话把模板落错地方。 */
internal fun AIAgentViewModel.enqueueSkillRequest(skill: Skill, args: String, sid: String, workspacePath: String) {
        enqueueAgentRequest(
            request = SlashCommandRegistry.buildSkillPrompt(skill, args),
            projectRoot = workspacePath,
            targetSessionId = sid,
            isAutoTrigger = true,
            metaJson = injectedMetaJson("/${skill.name} ${args.trim()}".trim())
        )
}

    /** /usage —— 以 Markdown 表格输出今日与累计的调用次数、token 用量与预估费用。 */
internal fun AIAgentViewModel.showUsageImpl() {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val todayStart = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val today = loadUsageSummary(todayStart)
            val allTime = loadUsageSummary(0L)
            val table = buildString {
                appendLine(context.getString(R.string.usage_table_header))
                appendLine("|---|---|---|")
                appendLine(usageTableRow(R.string.usage_table_calls, today.calls.toString(), allTime.calls.toString()))
                appendLine(usageTableRow(R.string.usage_table_input_tokens, formatTokenCount(today.inputTokens), formatTokenCount(allTime.inputTokens)))
                appendLine(usageTableRow(R.string.usage_table_output_tokens, formatTokenCount(today.outputTokens), formatTokenCount(allTime.outputTokens)))
                appendLine(usageTableRow(R.string.usage_table_cache_hit_tokens, formatTokenCount(today.cachedInputTokens), formatTokenCount(allTime.cachedInputTokens)))
                appendLine(usageTableRow(R.string.usage_table_estimated_cost, formatCostUsd(today.costUsd), formatCostUsd(allTime.costUsd)))
            }
            sessionUseCase.touch(sid, messagePersistenceUseCase.nextTimestamp())
            messagePersistenceUseCase.persist(sid, MessageRole.ASSISTANT, table.trimEnd(), isContextExcluded = true)
        }
}

    /** /result —— 汇总最近一轮或整个会话的文件改动与失败工具调用，并插入结果卡片。 */
internal fun AIAgentViewModel.showTaskResultImpl(rawArgs: String) {
        val sid = _currentSessionId.value ?: return
        val scope = TaskResultScope.fromArgument(rawArgs)
        viewModelScope.launch {
            if (scope == null) {
                messagePersistenceUseCase.persist(
                    sid,
                    MessageRole.ASSISTANT,
                    context.getString(R.string.chat_task_result_usage),
                    isContextExcluded = true
                )
                return@launch
            }
            val busy = agentRunManager.isSessionRunning(sid) ||
                agentState.value is AgentUIState.Loading ||
                agentState.value is AgentUIState.Streaming
            if (busy) {
                messagePersistenceUseCase.persist(
                    sid,
                    MessageRole.ASSISTANT,
                    context.getString(R.string.chat_task_result_busy),
                    isContextExcluded = true
                )
                return@launch
            }
            val records = runCatching {
                agentMessageDao.getMessagesBySessionOnce(sid).map { message ->
                    ResultRecord(
                        role = message.role,
                        content = message.content,
                        toolName = message.toolName,
                        isError = message.isError,
                        isSyntheticUser = if (message.role == MessageRole.USER.name) {
                            message.isCompactionMarker ||
                                message.isContextSummary ||
                                message.content == CONTEXT_COMPACTION_MARKER ||
                                message.content.startsWith(BACKGROUND_NOTIFICATION_PREFIX)
                        } else {
                            false
                        },
                        isCompactionFailure = message.role == MessageRole.TOOL.name &&
                            message.toolName == COMPACTION_FAILURE_TOOL_NAME
                    )
                }
            }.getOrElse { error ->
                messagePersistenceUseCase.persist(
                    sid,
                    MessageRole.ASSISTANT,
                    context.getString(
                        R.string.chat_task_result_read_failed,
                        error.message ?: context.getString(R.string.common_error_unknown)
                    ),
                    isContextExcluded = true
                )
                return@launch
            }
            val summary = collectTaskResults(records, scope)
            val body = if (summary.hasTask) {
                encodeTaskResultCard(summary)
            } else {
                context.getString(R.string.chat_task_result_no_task)
            }
            sessionUseCase.touch(sid, messagePersistenceUseCase.nextTimestamp())
            messagePersistenceUseCase.persist(
                sid,
                MessageRole.ASSISTANT,
                body,
                isContextExcluded = true
            )
        }
}

    /** /goal —— 管理当前会话的持续目标。 */
internal fun AIAgentViewModel.setSessionGoalImpl(rawArgs: String) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            val session = sessionUseCase.getSessionById(sid) ?: return@launch
            val arg = rawArgs.trim()
            when {
                arg.isEmpty() -> persistGoalNotice(sid, goalSummary(session))
                arg.equals("clear", ignoreCase = true) || arg.equals("off", ignoreCase = true) -> clearGoal(sid)
                arg.equals("pause", ignoreCase = true) -> pauseGoal(sid)
                arg.equals("resume", ignoreCase = true) -> resumeGoal(sid)
                else -> setGoalText(sid, session, arg)
            }
        }
}

    /** /schedule —— 管理定时任务（#318 P1）。 */
internal fun AIAgentViewModel.manageScheduledTaskImpl(rawArgs: String) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            // 插件关闭时统一门控：放在最外层一次性覆盖 list/create/enable/disable/
            // delete/logs/export/import/tag 全部子命令，避免各分支遗漏（#429）。
            if (!schedulerToggleRepository.isEnabled()) {
                persistScheduleNotice(sid, context.getString(R.string.scheduler_disabled_hint))
                return@launch
            }
            val tokens = rawArgs.trim().split("\\s+".toRegex())
            when (tokens.firstOrNull()?.lowercase().orEmpty()) {
                "", "list" -> persistScheduleNotice(sid, formatScheduledTasks())
                "create" -> createScheduledTask(sid, rawArgs.trim().removePrefix("create").trim())
                "enable" -> toggleScheduledTask(sid, tokens.getOrNull(1), enabled = true)
                "disable" -> toggleScheduledTask(sid, tokens.getOrNull(1), enabled = false)
                "delete" -> {
                    val id = tokens.getOrNull(1)
                    if (id.isNullOrBlank()) {
                        persistScheduleNotice(sid, "用法：/schedule delete <id>")
                        return@launch
                    }
                    scheduledTaskDao.delete(id)
                    persistScheduleNotice(sid, "已删除定时任务 $id")
                }
                "logs" -> {
                    val id = tokens.getOrNull(1)
                    if (id.isNullOrBlank()) {
                        persistScheduleNotice(sid, "用法：/schedule logs <id>")
                        return@launch
                    }
                    persistScheduleNotice(sid, formatTaskLogs(id))
                }
                "export" -> persistScheduleNotice(sid, scheduledTaskRepository.exportJson())
                "import" -> {
                    val body = rawArgs.trim().removePrefix("import").trim()
                    if (body.isBlank()) {
                        persistScheduleNotice(sid, "用法：/schedule import <JSON>")
                        return@launch
                    }
                    runCatching { scheduledTaskRepository.importJson(body) }
                        .onSuccess { persistScheduleNotice(sid, "已导入 ${it.size} 条定时任务") }
                        .onFailure { persistScheduleNotice(sid, "导入失败：${it.message ?: "JSON 格式无效"}") }
                }
                "tag" -> {
                    val action = tokens.getOrNull(1)?.lowercase().orEmpty()
                    val tag = tokens.getOrNull(2)
                    if (tag.isNullOrBlank() || action !in listOf("enable", "disable", "delete")) {
                        persistScheduleNotice(sid, "用法：/schedule tag <enable|disable|delete> <标签>")
                        return@launch
                    }
                    val count = when (action) {
                        "enable" -> scheduledTaskRepository.setEnabledByTag(tag, true)
                        "disable" -> scheduledTaskRepository.setEnabledByTag(tag, false)
                        else -> scheduledTaskRepository.deleteByTag(tag)
                    }
                    persistScheduleNotice(sid, "标签「$tag」已处理 $count 条定时任务")
                }
                else -> persistScheduleNotice(sid, "未知子命令。可用：list / create / enable / disable / delete / logs / export / import / tag")
            }
        }
}

    /** /new —— 新建当前会话。 */
internal fun AIAgentViewModel.openNewSessionImpl() {
        newSession()
}

    /** /web-search —— 切换联网搜索开关，并回一条结果提示（仅命令路径；输入栏按钮的静默切换不受影响）。 */
internal fun AIAgentViewModel.toggleWebSearchCommandImpl() {
        toggleWebSearch()
        val sid = _currentSessionId.value ?: return
        val notice = context.getString(
            if (_webSearchEnabled.value) R.string.slash_web_search_enabled
            else R.string.slash_web_search_disabled
        )
        viewModelScope.launch {
            sessionUseCase.touch(sid, messagePersistenceUseCase.nextTimestamp())
            messagePersistenceUseCase.persist(sid, MessageRole.ASSISTANT, notice, isContextExcluded = true)
        }
}

    /** 导航类命令：把目标转成一次性导航事件，由面板/主页接到现有打开回调。 */
internal fun AIAgentViewModel.requestNavigationImpl(target: SlashNavTarget) {
        _navEvents.tryEmit(target)
}

    /** /export —— 导出当前会话全量消息为 Markdown，落到工作区 `.aiverse/export/`。 */
internal fun AIAgentViewModel.exportCurrentSessionImpl() {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            val ws = _currentWorkspace.value
            // 工作区未就绪时 File("") 会落到进程 CWD，把导出写到用户找不到的地方；
            // 直接拦下并提示，避免「点了没反应」或写错位置。
            if (ws.isBlank()) {
                messagePersistenceUseCase.persist(
                    sid,
                    MessageRole.ASSISTANT,
                    context.getString(R.string.chat_export_workspace_not_ready),
                    isContextExcluded = true
                )
                return@launch
            }
            runCatching {
                val history = messagePersistenceUseCase.buildHistory(sid, "")
                val session = sessionUseCase.getSessionById(sid)
                val title = session?.title?.takeIf { it.isNotBlank() } ?: sid.take(8)
                val markdown = buildSessionMarkdown(title, history)
                val dir = java.io.File(ws, ".aiverse/export")
                dir.mkdirs()
                val file = java.io.File(dir, "session-${sid.take(8)}.md")
                file.writeText(markdown, Charsets.UTF_8)
                // 相对工作区路径：渲染成可点击链接后，点击可落到内置编辑器打开该 md。
                val relativePath = ".aiverse/export/${file.name}"
                val notice = context.getString(R.string.chat_export_session_done_path, relativePath)
                messagePersistenceUseCase.persist(sid, MessageRole.ASSISTANT, notice, isContextExcluded = true)
            }.onFailure { e ->
                messagePersistenceUseCase.persist(
                    sid,
                    MessageRole.ASSISTANT,
                    context.getString(
                        R.string.chat_export_session_failed_reason,
                        e.message ?: context.getString(R.string.common_error_unknown)
                    ),
                    isContextExcluded = true
                )
            }
        }
}

    /** /git 子命令：把仓库协作操作指令转交 agent 回合执行。 */
internal fun AIAgentViewModel.runGitActionImpl(instruction: String) {
        val sid = _currentSessionId.value ?: return
        enqueueAgentRequest(
            request = instruction,
            projectRoot = _currentWorkspace.value,
            targetSessionId = sid,
            isAutoTrigger = true
        )
}

    /** /compress —— 手动触发当前会话的上下文压缩。 */
internal fun AIAgentViewModel.compactCurrentSessionImpl() {
        val sid = _currentSessionId.value ?: return
        agentRunManager.compactSession(sid)
}

