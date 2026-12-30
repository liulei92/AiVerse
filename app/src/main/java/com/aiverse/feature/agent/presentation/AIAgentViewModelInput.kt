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

// 从 AIAgentViewModel 拆出的扩展函数：输入草稿、附件、优化与余额

    internal fun AIAgentViewModel.updateInputDraft(text: String) {
        val id = _currentSessionId.value ?: return
        updateInputDraftFor(id, text)
    }

    /** 指定会话的草稿写入：优化输入在 A 启动后切到 B，增量仍必须回填 A，不能串到 B。 */
    internal fun AIAgentViewModel.updateInputDraftFor(id: String, text: String) {
        chatDraftStore.updateText(id, text)
    }

    internal fun AIAgentViewModel.clearInputDraft() {
        val id = _currentSessionId.value ?: return
        chatDraftStore.clearText(id)
    }

    /**
     * 输入框完成一次外部插入后消费信号，避免重进页面时把同一段文本再插一次（#582）。
     * 信号归零后，即使 LaunchedEffect 因重新组合再跑一次，也会被开头的 0 判断挡住。
     */
    internal fun AIAgentViewModel.consumeDraftInsert() {
        _draftInsertSignal.value = 0
    }

    /** 聊天页挂载/卸载时登记，供 [insertInputDraft] 判断走原位插入还是末尾追加。 */
    internal fun AIAgentViewModel.setChatInputMounted(mounted: Boolean) {
        chatInputMounted = mounted
    }

    /**
     * 在当前会话草稿末尾追加一段文本（如文件树「发送至聊天」的 @引用）。
     * 复用 handleUiRequest 的 SetDraft append 分支语义：原草稿为空则直接写入，
     * 否则与原草稿隔一个空行拼接；始终基于最新草稿，避免与优化输入的流式回填相互覆盖。
     */
    /**
     * 外部入口（文件树「发送至聊天」）把文本插到输入框当前光标/选区处：
     * 有选区替换选区，无选区插在光标处，写完光标停在插入内容末尾（#641）。
     * 聊天页不在前台（窄窗从终端/Git 页拉开侧栏）时退回 [appendInputDraft]，内容不丢。
     */
    internal fun AIAgentViewModel.insertInputDraft(text: String) {
        if (text.isEmpty()) return
        if (chatInputMounted && _currentSessionId.value != null) {
            _draftInsertText.value = text
            _draftInsertSignal.value = _draftInsertSignal.value + 1
        } else {
            appendInputDraft(text)
        }
    }

    internal fun AIAgentViewModel.appendInputDraft(text: String) {
        val id = _currentSessionId.value ?: return
        val existing = chatDraftStore.getText(id)
        val next = if (existing.isBlank()) text else existing.trimEnd() + "\n\n" + text
        updateInputDraft(next)
    }

    /**
     * 追加文本到当前会话草稿；当前没有会话时先建一个。
     * 供 Git 页「让 AI 审查 PR / 修复 CI」等外部入口把结构化 prompt 交给聊天页。
     */
    internal fun AIAgentViewModel.appendInputDraftCreatingSession(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val id = _currentSessionId.value ?: ensureSession()
            if (id.isBlank()) return@launch
            val existing = chatDraftStore.getText(id)
            val next = if (existing.isBlank()) text else existing.trimEnd() + "\n\n" + text
            updateInputDraft(next)
        }
    }

    internal fun AIAgentViewModel.setUserQuestionSelection(questionId: String, index: Int, selected: List<String>) {
        val current = userQuestionDrafts[questionId] ?: UserQuestionDraft()
        userQuestionDrafts[questionId] = current.copy(selected = current.selected + (index to selected))
    }

    internal fun AIAgentViewModel.setUserQuestionCustomText(questionId: String, index: Int, text: String) {
        val current = userQuestionDrafts[questionId] ?: UserQuestionDraft()
        userQuestionDrafts[questionId] = current.copy(customTexts = current.customTexts + (index to text))
    }

    internal fun AIAgentViewModel.setUserQuestionExpanded(questionId: String, expanded: Boolean) {
        val current = userQuestionDrafts[questionId] ?: UserQuestionDraft()
        userQuestionDrafts[questionId] = current.copy(expanded = expanded)
    }

    /** 记录一次手动展开/收起（取值由调用方按当前可见态取反后传入）。 */
    internal fun AIAgentViewModel.setToolExpanded(key: String, expanded: Boolean) {
        toolExpansionOverrides[key] = expanded
    }

    /** 记录一次整轮折叠的手动展开/收起。 */
    internal fun AIAgentViewModel.setTurnExpanded(key: String, expanded: Boolean) {
        turnExpansionOverrides[key] = expanded
    }

    /** 记录一次思考卡片的展开/收起。 */
    internal fun AIAgentViewModel.setReasoningExpanded(messageId: String, expanded: Boolean) {
        reasoningExpansionOverrides[messageId] = expanded
    }

    /**
     * 「优化输入」：把当前输入框草稿交给模型润色后回填（空草稿不发请求，失败保留原文本）。
     * 配置了优化输入专用模型则用之，否则跟随当前聊天模型（见 AgentWorkflow.optimizeInput）。
     */
    internal fun AIAgentViewModel.optimizeInput() {
        val id = _currentSessionId.value ?: return
        val text = inputDraft.value
        if (text.isBlank()) return
        // 优化进行中再次点击 = 取消当前任务（既可中途停止，也防重复并发）。
        optimizeJob?.cancel()
        _optimizingSessionId.value = id
        optimizeJob = viewModelScope.launch {
            // 流式回填：模型逐字吐增量，这里累积并以 ~60ms 窗口节流后写草稿，避免每次增量都 apply 磁盘
            //（仿 StatefulAgentWorkflow.StreamAccumulator.DELTA_THROTTLE_MS）。
            val streamed = StringBuilder()
            var pendingDraft: String? = null
            var lastEmitAt = 0L
            fun flushDraft() {
                val t = pendingDraft ?: return
                pendingDraft = null
                updateInputDraftFor(id, t)
            }
            val onDelta: suspend (String) -> Unit = { delta ->
                if (delta.isEmpty()) {
                    // 重试/换 Key 会从零重放：清空累积缓冲（含节流待发），让新流从头覆盖；
                    // 不清空输入框——重试最终失败时保留最后一次推送的文本，不把草稿清掉。
                    streamed.setLength(0)
                    pendingDraft = null
                    lastEmitAt = 0L
                } else {
                    streamed.append(delta)
                    pendingDraft = streamed.toString()
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastEmitAt >= AIAgentViewModel.OPTIMIZE_DELTA_THROTTLE_MS) {
                        flushDraft()
                        lastEmitAt = now
                    }
                }
            }
            try {
                when (val result = agentWorkflow.optimizeInput(id, text, onDelta)) {
                    is OptimizeResult.Success -> {
                        // 以权威全文兜底回填一次：节流窗口内可能还压着最新增量，确保最终与模型输出一致。
                        _optimizedOriginals.value = _optimizedOriginals.value +
                            (id to ((_optimizedOriginals.value[id] ?: emptyList()) + text))
                        updateInputDraftFor(id, result.text)
                        // 成功不再弹「已优化」Snackbar：撤销改为输入栏常驻小按钮（见 canUndoOptimize）。
                    }
                    OptimizeResult.NoChange -> Unit // 无实质改动，不打扰
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(AIAgentViewModel.TAG, "优化输入失败", e)
                // 失败提示只发给发起优化的会话：A 优化失败时已切到 B，不应在 B 弹「优化失败」。
                if (_currentSessionId.value == id) {
                    _optimizeEvents.tryEmit(OptimizeEvent.Failure(e.message ?: e.javaClass.simpleName))
                }
            } finally {
                // 仅当仍是当前 job 时清除标志：连点取消后新 job 接管，旧 job 的 finally 不误清。
                if (optimizeJob == coroutineContext[Job]) {
                    _optimizingSessionId.value = null
                }
            }
        }
    }

    /** 取消正在进行的「优化输入」任务（按钮停止态）。 */
    internal fun AIAgentViewModel.cancelOptimize() {
        optimizeJob?.cancel()
    }

    /** 撤销当前会话最近一次「优化输入」回填，恢复被覆盖的旧草稿。 */
    internal fun AIAgentViewModel.undoOptimize() {
        val id = _currentSessionId.value ?: return
        val stack = _optimizedOriginals.value[id] ?: return
        if (stack.isEmpty()) return
        // 弹出最近一层快照（栈顶）恢复，剩余层保留：连续点 ↺ 可逐步退回更早版本，直到退回未优化前。
        val original = stack.last()
        val remaining = stack.dropLast(1)
        _optimizedOriginals.value = if (remaining.isEmpty()) {
            _optimizedOriginals.value - id
        } else {
            _optimizedOriginals.value + (id to remaining)
        }
        updateInputDraft(original)
    }

    /**
     * 清除当前会话的「优化输入」撤销快照（消息发出后调用）。
     * 一旦消息已经发出，被覆盖的旧草稿已无恢复意义，此时保留快照只会让撤销按钮常驻、
     * 误导用户以为还能撤回到优化前。直接丢弃快照即可让 `canUndoOptimize` 回落为 false。
     */
    internal fun AIAgentViewModel.clearUndoOptimize() {
        val id = _currentSessionId.value ?: return
        _optimizedOriginals.value = _optimizedOriginals.value - id
    }

    /** 追加一个已落盘的待发送附件到当前会话；当前工作流不支持附件时拒绝并保留现有草稿。 */
    internal fun AIAgentViewModel.addPendingAttachment(attachment: PendingUploadAttachment): Boolean {
        val id = _currentSessionId.value ?: return false
        if (currentSessionRejectsAttachments()) return false
        _pendingAttachments.value = _pendingAttachments.value +
            (id to (_pendingAttachments.value[id].orEmpty() + attachment))
        return true
    }

    /** 幂等追加待发送附件；已存在同内容附件或不支持附件的工作流时返回 false，不重复占用名额（issue #448）。 */
    internal fun AIAgentViewModel.addPendingAttachmentIfAbsent(attachment: PendingUploadAttachment): Boolean {
        val id = _currentSessionId.value ?: return false
        if (currentSessionRejectsAttachments()) return false
        val existing = _pendingAttachments.value[id].orEmpty()
        val key = attachment.dedupKey()
        if (existing.any { it.dedupKey() == key }) return false
        _pendingAttachments.value = _pendingAttachments.value +
            (id to (existing + attachment))
        return true
    }

    /** 按下标移除当前会话的一个待发送附件。 */
    internal fun AIAgentViewModel.removePendingAttachment(index: Int) {
        val id = _currentSessionId.value ?: return
        val remaining = _pendingAttachments.value[id].orEmpty().filterIndexed { i, _ -> i != index }
        _pendingAttachments.value = if (remaining.isEmpty()) {
            _pendingAttachments.value - id
        } else {
            _pendingAttachments.value + (id to remaining)
        }
    }

    /** 整体替换当前会话的待发送附件（rewind 回填用）。 */
    internal fun AIAgentViewModel.setPendingAttachments(attachments: List<PendingUploadAttachment>) {
        val id = _currentSessionId.value ?: return
        _pendingAttachments.value = if (attachments.isEmpty()) {
            _pendingAttachments.value - id
        } else {
            _pendingAttachments.value + (id to attachments)
        }
    }

    /** 清空当前会话的待发送附件（发送成功后）。 */
    internal fun AIAgentViewModel.clearPendingAttachments() {
        val id = _currentSessionId.value ?: return
        _pendingAttachments.value = _pendingAttachments.value - id
    }

    internal fun AIAgentViewModel.streamingReasoningKey(sessionId: String): String = "reasoning:stream:$sessionId"

    /** 思考过程耗时（毫秒）：key = 助手消息 id。记录流式思考的实际耗时，供落库后的卡片展示一位小数秒数。 */

    internal fun AIAgentViewModel.setStreamingText(sessionId: String, text: String?) {
        _streamingTexts.value = if (text == null) _streamingTexts.value - sessionId else _streamingTexts.value + (sessionId to text)
    }

    internal fun AIAgentViewModel.setStreamingReasoning(sessionId: String, text: String?) {
        if (text == null) {
            _reasoningTimings.value = _reasoningTimings.value - sessionId
            reasoningExpansionOverrides.remove(streamingReasoningKey(sessionId))
        }
        _streamingReasonings.value = if (text == null) _streamingReasonings.value - sessionId else _streamingReasonings.value + (sessionId to text)
    }

    /** 清除消息高亮（由聊天流在短暂展示后调用）。 */
    internal fun AIAgentViewModel.clearHighlightedMessage() {
        _highlightedMessageId.value = null
    }

    /**
     * 定位到指定会话的某条消息：切到该会话，把该会话分页上限抬到足够包含目标消息，登记待定位消息并高亮。
     * 实际滚动由聊天页在消息就绪后完成。
     */
    internal fun AIAgentViewModel.locateMessage(sessionId: String, messageId: String) {
        selectSession(sessionId)
        viewModelScope.launch {
            val timestamp = withContext(Dispatchers.IO) {
                agentMessageDao.getMessageById(messageId)?.timestamp
            }
            if (timestamp != null) {
                val needed = withContext(Dispatchers.IO) {
                    agentMessageDao.countMessagesFromTimestamp(sessionId, timestamp)
                } + messageLimitMargin
                val current = _messageLimit.value[sessionId] ?: defaultLimit
                if (needed > current) {
                    _messageLimit.value = _messageLimit.value +
                        (sessionId to needed.coerceAtMost(maxMessageLimit))
                }
            }
            _pendingScrollMessage.value = sessionId to messageId
            _highlightedMessageId.value = messageId
        }
    }

    /** 切换联网搜索工具启用状态（输入框快捷栏开关）。 */
    internal fun AIAgentViewModel.toggleWebSearch() {
        val new = !_webSearchEnabled.value
        _webSearchEnabled.value = new
        inputBarSettingsRepository.webSearchEnabled = new
    }

    /** 取某提供商余额状态；不适配（非 deepseek/硅基流动）或当前未开启时仍返回（UI 可显示胶囊）。 */
    internal fun AIAgentViewModel.balanceStateFor(provider: AIProviderConfig?): BalanceCapsuleState? {
        if (provider == null) return null
        val config = balanceSettingsRepository.configFor(provider) ?: return null
        return _balanceStates.value[provider.id] ?: BalanceCapsuleState(
            providerId = provider.id,
            enabled = config.enabled,
            text = null,
            loading = false,
            error = null,
            config = config
        )
    }

    /** 切换某提供商「获取余额」开关（胶囊左右滑动）。 */
    internal fun AIAgentViewModel.toggleBalanceEnabled(provider: AIProviderConfig, enabled: Boolean) {
        val config = balanceSettingsRepository.configFor(provider) ?: return
        val updated = config.copy(enabled = enabled)
        balanceSettingsRepository.updateConfig(provider.id, updated)
        val cur = _balanceStates.value[provider.id]
            ?: BalanceCapsuleState(provider.id, updated.enabled, null, false, null, updated)
        _balanceStates.value = _balanceStates.value + (provider.id to cur.copy(
            enabled = enabled,
            config = updated,
            text = if (enabled) cur.text else null,
            error = if (enabled) cur.error else null
        ))
        if (enabled) refreshBalance(provider)
    }

    /** 刷新某提供商余额（点击胶囊；显示由模型编辑页「余额信息」开关决定，不再受 config.enabled 拦截）。 */
    internal fun AIAgentViewModel.refreshBalance(provider: AIProviderConfig) {
        val config = balanceSettingsRepository.configFor(provider) ?: return
        val id = provider.id
        val cur = _balanceStates.value[id]
            ?: BalanceCapsuleState(id, config.enabled, null, false, null, config)
        _balanceStates.value = _balanceStates.value + (id to cur.copy(loading = true, error = null))
        viewModelScope.launch {
            val result = balanceFetcher.fetchBalance(config, provider)
            _balanceStates.value = _balanceStates.value + (id to cur.copy(
                loading = false,
                text = result.getOrNull(),
                error = result.exceptionOrNull()?.message
            ))
        }
    }

    /** 保存某提供商余额配置（自定义弹窗保存）。 */
    internal fun AIAgentViewModel.saveBalanceConfig(provider: AIProviderConfig, config: BalanceConfig) {
        balanceSettingsRepository.updateConfig(provider.id, config)
        val cur = _balanceStates.value[provider.id]
            ?: BalanceCapsuleState(provider.id, config.enabled, null, false, null, config)
        _balanceStates.value = _balanceStates.value + (provider.id to cur.copy(
            config = config,
            enabled = config.enabled
        ))
        if (config.enabled) refreshBalance(provider)
    }

    /** 用户选择继续反馈，唤醒 workflow 回滚到 PLAN 模式。绑定请求 id，理由同 [approvePlanAndBuild]。 */
    internal fun AIAgentViewModel.refinePlan(id: String) {
        planApprovalManager.resolve(id, PlanApprovalChoice.REFINE)
    }

    /**
     * 打开 `@` 菜单：当前无清单时拉取一次；一次 `@` 会话内（[dismissFileMention] 前）不重复拉取。
     */
    internal fun AIAgentViewModel.requestFileMention() {
        val current = _fileMentionState.value
        if (current is FileMentionState.Ready || current is FileMentionState.Loading) return
        fileMentionJob?.cancel()
        _fileMentionState.value = FileMentionState.Loading
        fileMentionJob = viewModelScope.launch {
            // @ 文件清单与侧栏文件树共用「显示隐藏文件」偏好，避免关掉后仍能选到点文件。
            val showHidden = appearanceSettingsRepository.fileTreeDisplayPrefsFlow.first().showHiddenFiles
            val result = fileMentionRepository.loadFiles(
                _currentWorkspace.value,
                showHiddenFiles = showHidden
            )
            _fileMentionState.value = when (result) {
                is FileMentionRepository.LoadResult.Success -> FileMentionState.Ready(result.files)
                FileMentionRepository.LoadResult.Unavailable -> FileMentionState.Unavailable
                is FileMentionRepository.LoadResult.Failed -> FileMentionState.Error(result.message)
            }
        }
    }

    /** 关闭 `@` 菜单：丢弃清单，下次打开重新拉取，保证拿到最新文件列表。 */
    internal fun AIAgentViewModel.dismissFileMention() {
        fileMentionJob?.cancel()
        fileMentionJob = null
        _fileMentionState.value = FileMentionState.Idle
    }

    /** 在已就绪的清单里匹配当前查询；未就绪返回空。 */
    internal fun AIAgentViewModel.matchFileMentions(query: String): List<String> {
        val files = (_fileMentionState.value as? FileMentionState.Ready)?.files ?: return emptyList()
        return fileMentionRepository.match(files, query)
    }

    /** 重新扫描技能并刷新命令菜单；进入 `/` 菜单时调用，反映技能的增删改。 */
    internal fun AIAgentViewModel.refreshSlashCommands() {
        viewModelScope.launch { slashCommandRegistry.refresh(force = true) }
    }
