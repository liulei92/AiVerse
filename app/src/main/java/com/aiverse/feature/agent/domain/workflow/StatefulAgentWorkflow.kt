package com.aiverse.feature.agent.domain.workflow

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import com.aiverse.R
import com.aiverse.core.util.FileLogger
import com.aiverse.core.util.runCancellationSafeTail
import dagger.hilt.android.qualifiers.ApplicationContext
import com.aiverse.feature.agent.data.local.dao.LlmCallRecordDao
import com.aiverse.feature.agent.data.local.entity.LlmCallRecordEntity
import com.aiverse.feature.agent.data.remote.anthropic.AnthropicApi
import com.aiverse.feature.agent.data.remote.gemini.GeminiApi
import com.aiverse.feature.agent.data.remote.openai.OpenAIApi
import com.aiverse.feature.agent.domain.model.AgentContext
import com.aiverse.feature.agent.domain.model.AgentImage
import com.aiverse.feature.agent.domain.model.AgentMessage
import com.aiverse.feature.agent.domain.model.ReasoningEffort
import com.aiverse.feature.agent.domain.model.AgentMode
import com.aiverse.feature.agent.domain.model.id
import com.aiverse.feature.agent.domain.notification.AgentEventInjector
import com.aiverse.feature.agent.domain.notification.AgentNotificationCenter
import com.aiverse.feature.agent.domain.notification.AgentNotificationKind
import com.aiverse.feature.agent.domain.notification.PendingNotification
import com.aiverse.feature.agent.domain.session.ChatObservationEvents
import com.aiverse.feature.agent.domain.session.SessionUseCase
import com.aiverse.feature.agent.domain.session.MessagePersistenceUseCase
import com.aiverse.feature.agent.domain.checkpoint.CheckpointManager
import com.aiverse.feature.agent.domain.permission.PermissionChoice
import com.aiverse.feature.agent.domain.permission.PermissionScope
import com.aiverse.feature.agent.domain.permission.ToolPermissionPolicyEngine
import com.aiverse.feature.agent.domain.prompt.SystemPromptProvider
import com.aiverse.feature.agent.domain.provider.AgentHttpRequestContext
import com.aiverse.feature.agent.domain.provider.AIProvider
import com.aiverse.feature.agent.domain.provider.AIResponse
import com.aiverse.feature.agent.domain.provider.AIStreamChunk
import com.aiverse.feature.agent.domain.provider.ProviderRequestConcurrencyLimiter
import com.aiverse.feature.agent.domain.provider.ThinkingSignatureInvalidException
import com.aiverse.feature.agent.domain.tool.AgentTool
import com.aiverse.feature.agent.domain.tool.StreamingAgentTool
import com.aiverse.feature.agent.domain.tool.ToolCall
import com.aiverse.feature.agent.domain.tool.mode.PlanApprovalChoice
import com.aiverse.feature.agent.domain.tool.mode.PlanApprovalManager
import com.aiverse.feature.agent.domain.tool.ToolPermissionManager
import com.aiverse.feature.agent.domain.tool.ToolPermissionPolicy
import com.aiverse.feature.agent.domain.tool.ToolRegistry
import com.aiverse.feature.agent.domain.tool.ToolResult
import com.aiverse.feature.agent.domain.tool.ToolOutputStore
import com.aiverse.feature.agent.domain.tool.ToolStreamEvent
import com.aiverse.feature.agent.domain.tool.modelToolResultText
import com.aiverse.feature.agent.domain.tool.toTransportString
import com.aiverse.feature.plugins.runtime.PermissionReviewDecision
import com.aiverse.feature.plugins.runtime.PluginHookDispatcher
import com.aiverse.feature.plugins.runtime.PluginProviderIds
import com.aiverse.feature.plugins.runtime.PluginWorkspaceModelRegistry
import com.aiverse.feature.plugins.runtime.ToolDelegation
import com.aiverse.feature.agent.presentation.AgentAttachment
import com.aiverse.feature.settings.data.remote.ModelMetadataService
import com.aiverse.feature.settings.data.repository.CompactionModelSettingsRepository
import com.aiverse.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aiverse.feature.settings.data.repository.GeneralSettingsRepository
import com.aiverse.feature.settings.data.repository.OptimizeInputModelSettingsRepository
import com.aiverse.feature.settings.data.repository.ProviderKeyRotator
import com.aiverse.feature.settings.data.repository.TitleModelSettingsRepository
import com.aiverse.feature.settings.domain.model.AIProviderConfig
import com.aiverse.feature.agent.domain.provider.AnthropicAdapter
import com.aiverse.feature.agent.domain.provider.fixedTemperature
import com.aiverse.feature.agent.domain.provider.GeminiAdapter
import com.aiverse.feature.agent.domain.provider.AllKeysFailedException
import com.aiverse.feature.agent.domain.provider.KeySwitchOutcome
import com.aiverse.feature.agent.domain.provider.isKeySwitchFailure
import com.aiverse.feature.agent.domain.provider.OpenAIAdapter
import com.aiverse.feature.settings.domain.model.ProviderType
import com.aiverse.feature.settings.domain.model.ModelContextPolicy
import com.aiverse.feature.settings.domain.model.ModelMetadata
import com.aiverse.feature.agent.domain.provider.StreamApiException
import com.aiverse.feature.agent.domain.provider.clampedFrom
import com.aiverse.feature.agent.domain.provider.reasoningPlanFor
import com.aiverse.feature.agent.domain.provider.toReasoningCapability
import com.aiverse.feature.agent.domain.provider.wireSummary
import com.aiverse.feature.settings.domain.repository.AIProviderRepository
import com.aiverse.feature.workspace.domain.FileAccessProvider
import com.aiverse.feature.workspace.data.repository.WorkspaceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import com.aiverse.feature.settings.data.auth.SubscriptionAuthManager
import com.aiverse.feature.agent.domain.provider.applySubscriptionConfig

/**
 * 阶段三重构 (完全版)：基于不可变状态 (Immutable State) 与 MVI 架构的 Agent 工作流引擎。
 * 通过定义明确的 AgentSessionState, AgentAction 与 AgentSideEffect，
 * 采用 Reducer 来进行状态扭转，将纯函数的业务逻辑与带有副作用的外部环境操作完全解耦。
 */
class StatefulAgentWorkflow @Inject constructor(
    internal val toolRegistry: ToolRegistry,
    internal val aiProviderRepository: AIProviderRepository,
    internal val openAIApi: OpenAIApi,
    internal val anthropicApi: AnthropicApi,
    internal val geminiApi: GeminiApi,
    internal val promptProvider: SystemPromptProvider,
    internal val permissionManager: ToolPermissionManager,
    internal val policyEngine: ToolPermissionPolicyEngine,
    internal val contextCompactor: ContextCompactor,
    internal val planApprovalManager: PlanApprovalManager,
    internal val toolOutputStore: ToolOutputStore,
    internal val modelMetadataService: ModelMetadataService,
    internal val compactionModelSettingsRepository: CompactionModelSettingsRepository,
    internal val titleModelSettingsRepository: TitleModelSettingsRepository,
    internal val optimizeInputModelSettingsRepository: OptimizeInputModelSettingsRepository,
    internal val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    internal val pluginWorkspaceModelRegistry: PluginWorkspaceModelRegistry,
    internal val workspaceRepository: WorkspaceRepository,
    internal val generalSettingsRepository: GeneralSettingsRepository,
    internal val sessionUseCase: SessionUseCase,
    internal val messagePersistenceUseCase: MessagePersistenceUseCase,
    internal val checkpointManager: CheckpointManager,
    internal val llmCallRecordDao: LlmCallRecordDao,
    internal val keyRotator: ProviderKeyRotator,
    internal val requestConcurrencyLimiter: ProviderRequestConcurrencyLimiter,
    internal val agentNotificationCenter: AgentNotificationCenter,
    internal val eventInjector: AgentEventInjector,
    internal val fileAccess: FileAccessProvider,
    internal val pluginHookDispatcher: PluginHookDispatcher,
    internal val observationEvents: ChatObservationEvents,
    internal val subscriptionAuthManager: SubscriptionAuthManager,
    @param:ApplicationContext internal val appContext: Context
) : AgentWorkflow {

    internal companion object {
        const val TAG = "StatefulAgentWorkflow"
        const val LIVE_TAIL_CHARS = 4_000
        const val PROGRESS_INTERVAL_MS = 250L
        const val USER_REJECTED_CODE = "USER_REJECTED"
        const val PLUGIN_HOOK_DENIED = "PLUGIN_HOOK_DENIED"
        const val PLUGIN_REVIEW_DENIED = "PLUGIN_REVIEW_DENIED"
        const val TOOL_NOT_AVAILABLE = "TOOL_NOT_AVAILABLE"
        const val PLUGIN_DELEGATION_FAILED = "PLUGIN_DELEGATION_FAILED"
        const val TITLE_GENERATOR_FILE = "agent/title-generator.md"
        const val TITLE_MAX_CHARS = 50
        const val COMMIT_GENERATOR_FILE = "agent/commit-generator.md"
        const val OPTIMIZE_INPUT_FILE = "agent/input-optimizer.md"
        /** 模式提醒提示词：复用 prompts 目录文件（用户可自定义覆盖），切换时随消息注入而非进 system。 */
        const val MODE_REMINDER_PLAN_FILE = "agent/plan-mode.md"
        const val MODE_REMINDER_AUTO_FILE = "agent/auto-mode.md"
        const val MODE_REMINDER_EXPERT_FILE = "agent/expert-mode.md"
        val LEADING_COMMENT = Regex("(?s)^\\s*<!--.*?-->\\s*")
        /** 模型直出图片落盘目录（与 GenerateImageTool 保持一致）。 */
        const val GENERATED_IMAGE_DIR = "~/.aiverse/generated-images"
        const val MAX_GENERATED_IMAGE_BYTES = 20L * 1024 * 1024
        /** 结果里带 `files` 数组（文件卡片元数据）的展示型工具：附件挂在工具消息上供 UI 渲染。 */
        val ATTACHMENT_TOOL_NAMES = setOf("sendFile", "generateImage", "editImage")
    }

    /**
     * 每会话「上次已注入模式提醒的模式」。模式提醒只在变化时注入，避免每轮把同一段文本
     * 重复拼到最新用户消息上——那样下一轮重建历史时该位置（Anthropic 缓存断点）内容不一致，
     * 会白白丢掉一段前缀缓存。进程内缓存，重启后首轮再注入一次（无害）。
     */
    internal val lastInjectedMode = java.util.concurrent.ConcurrentHashMap<String, AgentMode>()

    /** 不可变状态树 */
    data class AgentSessionState(
        val messages: List<AgentMessage> = emptyList(),
        val iterations: Int = 0,
        val isFinished: Boolean = false,
        val error: String? = null,
        /** 错误类型码（如服务端 stop_reason），供 UI 换成本地化文案；null 表示直接展示 [error]。 */
        val errorCode: String? = null,
        /** 本批模型返回的 toolCalls（原始顺序，用于最后按序组装 tool 响应） */
        val batchToolCalls: List<ToolCall> = emptyList(),
        /** 待请求权限的 toolCall（逐个弹窗收集） */
        val pendingPermissionCalls: List<ToolCall> = emptyList(),
        /** 已批准、待并行执行的 toolCall */
        val approvedToolCalls: List<ToolCall> = emptyList(),
        /** 被策略/系统拒绝（非用户拒绝）的 tool 结果，key = toolCall.id */
        val rejectedToolResults: Map<String, ToolBatchResult> = emptyMap()
    )

    /** 改变状态的动作 (Action) */
    sealed interface AgentAction {
        data class InitRequest(val initialMessages: List<AgentMessage>) : AgentAction
        data class LlmResponse(val response: AIResponse, val messageId: String) : AgentAction
        data class LlmError(val error: String, val reasonCode: String? = null) : AgentAction
        data class PermissionEvaluated(
            val toolCall: ToolCall,
            val approved: Boolean,
            val argsPreview: String,
            val denyReason: String = "用户拒绝执行该工具",
            val errorCode: String = "USER_REJECTED"
        ) : AgentAction
        data class ToolBatchFinished(
            val results: List<ToolBatchResult>
        ) : AgentAction
    }

    internal data class PermissionCheckResult(
        val approved: Boolean,
        val denyReason: String = "用户拒绝执行该工具",
        val errorCode: String = "USER_REJECTED"
    )

    internal data class ToolRunResult(
        val raw: String,
        val isError: Boolean,
        /** 仅 sendFile 等展示型工具：随结果附带的文件卡片元数据，供 UI 渲染，不回放进模型上下文。 */
        val attachments: List<AgentAttachment> = emptyList(),
        val images: List<AgentImage> = emptyList()
    )

    /** 批量工具执行结果：携带 toolCall 元信息，供最后按原始顺序组装 ToolResultMessage。 */
    data class ToolBatchResult(
        val id: String,
        val toolName: String,
        val result: String,
        val isError: Boolean,
        /** 仅 sendFile 等展示型工具：随结果附带的文件卡片元数据，供 UI 渲染，不回放进模型上下文。 */
        val attachments: List<AgentAttachment> = emptyList(),
        val images: List<AgentImage> = emptyList()
    )

    /** 需要在外部环境中执行的副作用 (SideEffect) */
    sealed interface AgentSideEffect {
        object CallLlm : AgentSideEffect
        data class PersistUser(val message: AgentMessage.UserMessage) : AgentSideEffect
        data class RequestPermission(val toolCall: ToolCall) : AgentSideEffect
        /** 批量并行执行已批准的工具；传入空列表表示本批无工具可执行，直接进入收尾。 */
        data class ExecuteToolBatch(val toolCalls: List<ToolCall>) : AgentSideEffect
        /** 整批取消（用户拒绝批次中某个调用）：补发已启动工具的完成事件，清理 UI「执行中」状态。 */
        data class CancelToolBatch(val toolCalls: List<ToolCall>) : AgentSideEffect
    }



    override suspend fun compactSession(sessionId: String, onEvent: suspend (AgentEvent) -> Unit): Boolean {
        val config = resolveProviderConfig(sessionId)
            ?: throw IllegalStateException("当前会话未配置模型，请先选择一个模型")
        if (!config.hasUsableApiKey) throw IllegalStateException(
            if (config.type.isSubscription) "请先登录「${config.name}」订阅账号" else "「${config.name}」未填写 API Key"
        )
        if (config.effectiveModel.isBlank()) throw IllegalStateException("「${config.name}」未选择模型")
        val provider = createStandaloneProvider(config, sessionId)
        val history = messagePersistenceUseCase.buildHistory(sessionId, "__manual_compress__")
        if (history.size <= 2) return false
        val compactionProvider = resolveCompactionFallbackProvider(sessionId) ?: provider
        // 摘要仍用专用压缩模型（尊重用户选择），但保留最近消息的窗口预算按主聊天模型算，
        // 与自动压缩一致——否则小窗口的压缩模型会让手动压缩保留的最近上下文偏少。
        val result = contextCompactor.compactIfNeeded(history, compactionProvider, sessionId, force = true, windowProvider = provider, onEvent = onEvent)
        return result.compacted
    }




    override fun executeEvents(
        userRequest: String,
        context: AgentContext,
        tools: List<AgentTool>
    ): Flow<AgentEvent> {
        val hookSessionId = context.sessionId
        var hookRunId = ""
        var hookStarted = false
        var hookCompleted = false
        var hookTerminalError = false
        var hookErrorCode: String? = null
        var hookToolCalls = 0
        var hookMode = context.mode.name
        val hookScope = if (context.agentDefinition != null) "subagent" else "main"
        val hookAgentName = context.agentDefinition?.name

        return channelFlow {
            // 工具委托：本批内 callId → 选定执行方。仅当宿主按最终参数批准后才记录，
            // 委托失败/超时/取消不回退本地工具（executeDelegatedTool 自身负责错误语义）。
            val delegations = mutableMapOf<String, ToolDelegation>()
            if (hookSessionId != null) {
                hookRunId = UUID.randomUUID().toString()
                hookStarted = true
                pluginHookDispatcher.dispatchRunStarted(
                    sessionId = hookSessionId,
                    runId = hookRunId,
                    mode = hookMode,
                    scope = hookScope,
                    agentName = hookAgentName
                )
            }
        var currentContext = context
        var state = AgentSessionState()
        var currentTools = tools
        val actionQueue = ArrayDeque<AgentAction>()
        // 模式提醒仅在模式变化时随最新用户消息注入一次（不进 system，避免切换时 system 前缀变化打断缓存）。
        val modeReminder = takeModeReminderIfChanged(currentContext.sessionId, currentContext.mode)
        actionQueue.addLast(
            AgentAction.InitRequest(
                currentContext.history + AgentMessage.UserMessage(
                    id = currentContext.inputMessageId,
                    content = if (modeReminder == null) userRequest else "$userRequest\n\n$modeReminder",
                    images = currentContext.inputImages
                )
            )
        )

        // 提示词构建会读取技能/子代理/记忆等文件（远程模式经 SFTP），必须离开收集本工作流的线程（Main），
        // 否则远程模式下每次会话首次发消息都会在主线程做多次文件/网络往返。
        val promptStartedNs = System.nanoTime()
        FileLogger.memoryCheckpoint(TAG, "prompt.start", details = "operation=$promptStartedNs")
        val systemPrompt = withContext(Dispatchers.IO) { promptProvider.build(currentContext) }
        FileLogger.memoryCheckpoint(
            TAG,
            "prompt.ready",
            elapsedMs = (System.nanoTime() - promptStartedNs) / 1_000_000,
            details = "operation=$promptStartedNs promptChars=${systemPrompt.length}"
        )
        val providerStartedNs = System.nanoTime()
        FileLogger.memoryCheckpoint(TAG, "provider.start", details = "operation=$providerStartedNs")
        val aiProvider = getEffectiveProvider(currentContext.sessionId)
        FileLogger.memoryCheckpoint(
            TAG,
            "provider.ready",
            elapsedMs = (System.nanoTime() - providerStartedNs) / 1_000_000,
            details = "operation=$providerStartedNs"
        )
        // 压缩失败后本轮（本次用户请求内）不再重复尝试压缩，避免每次 LLM 调用都白试一次。
        var compactionAttemptFailed = false
        val metadata = modelMetadataService.resolve(aiProvider.providerId, when (aiProvider) {
            is AnthropicAdapter -> ProviderType.ANTHROPIC
            is GeminiAdapter -> ProviderType.GEMINI
            else -> ProviderType.OPENAI
        }, aiProvider.model)
        // 思考能力随模型走：每次请求刷新，切模型后档位集合立即变化（resolver 用它判断能否关闭与降级目标）。
        aiProvider.reasoningCapability = metadata.toReasoningCapability()
        val inputBudget = ModelContextPolicy.effectiveInputBudget(metadata)
        val lastAssistantIndex = currentContext.history.indexOfLast { it is AgentMessage.AssistantMessage && it.inputTokens > 0 }
        var baselineEstimate = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            ContextTokenEstimator.estimate(systemPrompt,
                currentContext.history.take(lastAssistantIndex.coerceAtLeast(0)), currentTools)
        }
        var baselineUsage = if (currentContext.lastInputTokens > 0 && lastAssistantIndex >= 0) {
            (currentContext.history[lastAssistantIndex] as AgentMessage.AssistantMessage).inputTokens
        } else 0
        var overflowRecoveryAttempted = false

        while (!state.isFinished && actionQueue.isNotEmpty()) {
            val action = actionQueue.removeFirst()
            val (newState, effects) = reduce(state, action)
            state = newState

            for (effect in effects) {
                when (effect) {
                    is AgentSideEffect.PersistUser -> {
                        currentContext.sessionId?.let { sessionId ->
                            messagePersistenceUseCase.persist(sessionId, com.aiverse.feature.agent.presentation.MessageRole.USER,
                                effect.message.content, id = effect.message.id)
                            messagePersistenceUseCase.invalidateHistory(sessionId)
                        }
                    }
                    is AgentSideEffect.CallLlm -> {
                        val providerInUse = aiProvider
                        val compactionProvider = resolveCompactionFallbackProvider(currentContext.sessionId) ?: providerInUse
                        val outcome = LlmRequestPipeline(
                            initialState = state,
                            context = currentContext,
                            tools = currentTools,
                            provider = providerInUse,
                            compactionProvider = compactionProvider,
                            systemPrompt = systemPrompt,
                            metadata = metadata,
                            inputBudget = inputBudget,
                            baselineEstimate = baselineEstimate,
                            baselineUsage = baselineUsage,
                            compactionAttemptFailed = compactionAttemptFailed,
                            overflowRecoveryAttempted = overflowRecoveryAttempted,
                            hookSessionId = hookSessionId,
                            hookRunId = hookRunId,
                            hookScope = hookScope,
                            hookAgentName = hookAgentName,
                            sendEvent = { send(it) }
                        ).run()
                        state = outcome.state
                        baselineEstimate = outcome.baselineEstimate
                        baselineUsage = outcome.baselineUsage
                        compactionAttemptFailed = outcome.compactionAttemptFailed
                        overflowRecoveryAttempted = outcome.overflowRecoveryAttempted
                        hookToolCalls += outcome.hookToolCalls
                        actionQueue.addLast(outcome.nextAction)
                    }
                    is AgentSideEffect.RequestPermission -> {
                        val tool = toolRegistry.getTool(effect.toolCall.name)
                        var toolCall = effect.toolCall
                        val unavailable = toolCall.name !in currentTools.map { it.name }.toSet()
                        val hookDecision = if (tool != null && hookSessionId != null && !unavailable) {
                            pluginHookDispatcher.beforeToolCall(
                                sessionId = hookSessionId,
                                runId = hookRunId,
                                callId = toolCall.id,
                                toolName = toolCall.name,
                                mode = currentContext.mode.name,
                                scope = hookScope,
                                agentName = hookAgentName,
                                arguments = JsonObject(toolCall.arguments)
                            )
                        } else {
                            null
                        }
                        if (hookDecision != null) {
                            toolCall = toolCall.copy(
                                arguments = hookDecision.arguments ?: JsonObject(toolCall.arguments)
                            )
                        }
                        val argsPreview = JsonObject(toolCall.arguments).toString().take(500)
                        val isSub = currentContext.sessionId?.let { sid ->
                            sessionUseCase.getSessionById(sid)?.parentId != null
                        } ?: false
                        // 参数可能已被插件改写：必须按最终参数重新走完整权限判断，原批准不沿用。
                        val checkResult = when {
                            unavailable -> PermissionCheckResult(
                                approved = false,
                                denyReason = "工具 ${toolCall.name} 未启用，本轮不可调用",
                                errorCode = TOOL_NOT_AVAILABLE
                            )
                            hookDecision?.denied == true -> PermissionCheckResult(
                                approved = false,
                                denyReason = hookDecision.denyReason ?: appContext.getString(R.string.plugin_tool_hook_denied),
                                errorCode = PLUGIN_HOOK_DENIED
                            )
                            else -> requestPermissionIfNeeded(
                                tool = tool,
                                callId = toolCall.id,
                                arguments = toolCall.arguments,
                                argsPreview = argsPreview,
                                mode = currentContext.permissionMode,
                                sessionId = currentContext.sessionId,
                                runId = hookRunId,
                                scope = hookScope,
                                agentName = hookAgentName,
                                // 已被某插件选定执行方的调用，不再让该插件代审自己。
                                excludedPluginId = hookDecision?.delegation?.hook?.pluginId,
                                isSub = isSub
                            )
                        }

                        // 仅在宿主按最终参数批准后固定委托归属；未批准的调用不记录委托。
                        delegations.remove(toolCall.id)
                        if (checkResult.approved) {
                            hookDecision?.delegation?.let { delegations[toolCall.id] = it }
                        }
                        if (!checkResult.approved) {
                            val rawResult = ToolResult.Error(checkResult.denyReason, checkResult.errorCode).toTransportString()
                            send(AgentEvent.ToolCallFinished(toolCall.id, toolCall.name, rawResult, true, argsPreview))
                        } else {
                            send(AgentEvent.ToolCallStarted(toolCall.id, toolCall.name, argsPreview))
                        }
                        actionQueue.addLast(AgentAction.PermissionEvaluated(toolCall, checkResult.approved, argsPreview, checkResult.denyReason, checkResult.errorCode))
                    }
                    is AgentSideEffect.CancelToolBatch -> {
                        // 整批取消：已批准未执行的工具补发完成事件（内容为未执行），
                        // 让 ViewModel 清理 runningTool 并 REPLACE 掉「执行中」占位消息。
                        effect.toolCalls.forEach { toolCall ->
                            delegations.remove(toolCall.id)
                            send(
                                AgentEvent.ToolCallFinished(
                                    id = toolCall.id,
                                    toolName = toolCall.name,
                                    result = ToolResult.Error(
                                        "用户拒绝了本轮工具调用，该调用未执行。",
                                        USER_REJECTED_CODE
                                    ).toTransportString(),
                                    isError = true
                                )
                            )
                        }
                    }
                    is AgentSideEffect.ExecuteToolBatch -> {
                        // 并行执行本批已批准的工具。先统一记录 checkpoint（editFile/writeFile 修改前快照），
                        // 再并行执行；mode 切换检查在结果收集后于主协程串行处理（planApproval 单例）。
                        val toolCalls = effect.toolCalls
                        val toolStartedAt = ConcurrentHashMap<String, Long>()
                        toolCalls.forEach { toolCall ->
                            // 委托执行不产生本地文件修改，不建检查点（避免同一操作记两次）。
                            if (toolCall.id !in delegations && (toolCall.name == "editFile" || toolCall.name == "writeFile")) {
                                (toolCall.arguments["path"] as? JsonPrimitive)?.contentOrNull?.let { path ->
                                    currentContext.sessionId?.let { sid ->
                                        checkpointManager.beforeFileModified(sid, path)
                                    }
                                }
                            }
                        }

                        val runResults = if (toolCalls.isEmpty()) {
                            emptyList()
                        } else {
                            coroutineScope {
                                val pathLocks = ConcurrentHashMap<String, Mutex>()
                                toolCalls.map { toolCall ->
                                    async {
                                        toolStartedAt[toolCall.id] = SystemClock.elapsedRealtime()
                                        pluginHookDispatcher.dispatchToolStarted(
                                            sessionId = hookSessionId,
                                            runId = hookRunId,
                                            callId = toolCall.id,
                                            toolName = toolCall.name,
                                            mode = currentContext.mode.name,
                                            scope = hookScope,
                                            agentName = hookAgentName
                                        )
                                        val run: suspend () -> ToolRunResult = {
                                            val delegation = delegations[toolCall.id]
                                            val tool = toolRegistry.getTool(toolCall.name)
                                            if (delegation != null) {
                                                runToolDelegate(delegation, hookRunId, toolCall) { send(it) }
                                            } else if (tool is StreamingAgentTool) {
                                                runToolStream(tool, toolCall, currentContext) { send(it) }
                                            } else {
                                                runToolSync(tool, toolCall, currentContext)
                                            }
                                        }
                                        // 同一批里针对同一路径的调用必须串行：并行会让「读-改-写」互相覆盖，
                                        // 并让写入方的回读校验看到别人的内容而误报失败。不同路径仍并行。
                                        val path = (toolCall.arguments["path"] as? JsonPrimitive)?.contentOrNull
                                        if (path.isNullOrBlank()) run()
                                        else pathLocks.computeIfAbsent(path) { Mutex() }.withLock { run() }
                                    }
                                }.awaitAll()
                            }
                        }

                        // 串行处理 mode 切换并组装批量结果。
                        val batchResults = mutableListOf<ToolBatchResult>()
                        toolCalls.forEachIndexed { index, toolCall ->
                            delegations.remove(toolCall.id)
                            val runResult = runResults.getOrNull(index)
                                ?: ToolRunResult(ToolResult.Error("工具未执行", "TOOL_NOT_EXECUTED").toTransportString(), true)
                            var rawResult = runResult.raw
                            var isError = runResult.isError
                            val (newCtx, updated) = checkAndUpdateMode(toolCall, isError, currentContext)
                            if (updated) {
                                val previousMode = currentContext.mode
                                val reason = (toolCall.arguments["reason"] as? JsonPrimitive)?.content?.trim()
                                    ?: toolCall.arguments["reason"]?.toString()?.replace("\"", "")?.trim()
                                    ?: ""
                                send(AgentEvent.ModeChanged(newCtx.mode, reason))

                                // 退出 PLAN 时挂起 workflow，等待用户在计划审查面板批准后才继续
                                if (currentContext.mode == AgentMode.PLAN && newCtx.mode != AgentMode.PLAN) {
                                    val choice = planApprovalManager.awaitApproval(reason, currentContext.sessionId)
                                    if (choice == PlanApprovalChoice.APPROVE) {
                                        currentContext = newCtx
                                        // system 与 mode 已解耦（SystemPromptProvider 不再注入模式提示词），
                                        // 切换不重建 systemPrompt，避免 system 前缀变化打断缓存；模式状态通过工具结果与下轮消息提醒告知。
                                        rawResult = appendPlanModeNotice(rawResult, buildModeSwitchNotice(newCtx.mode))
                                    } else {
                                        // 用户选择继续反馈，回滚到 PLAN 模式，修正工具结果让 AI 知道切换被取消并等待用户反馈
                                        currentContext = currentContext.copy(mode = AgentMode.PLAN)
                                        rawResult = ToolResult.Error(
                                            appContext.getString(R.string.plan_mode_refinement_requested),
                                            "MODE_SWITCH_REJECTED"
                                        ).toTransportString()
                                        isError = true
                                    }
                                } else {
                                    currentContext = newCtx
                                    rawResult = appendPlanModeNotice(rawResult, buildModeSwitchNotice(newCtx.mode))
                                }
                                if (!isError) {
                                    observationEvents.modeChanged(
                                        hookSessionId ?: currentContext.sessionId,
                                        previousMode.name,
                                        currentContext.mode.name,
                                        source = "agent"
                                    )
                                }
                            }
                            if (!isError && hookSessionId != null) {
                                // data 改为懒求值 lambda：dispatcher 内部先判有无可写 hook，
                                // 没有目标就不解析 rawResult，省掉每次工具结果的 JSON 解析开销。
                                val transform = pluginHookDispatcher.afterToolCall(
                                    sessionId = hookSessionId,
                                    runId = hookRunId,
                                    callId = toolCall.id,
                                    toolName = toolCall.name,
                                    mode = currentContext.mode.name,
                                    scope = hookScope,
                                    agentName = hookAgentName,
                                    data = { toolResultSuccessData(rawResult) }
                                )
                                transform.data?.let { rawResult = replaceToolResultData(rawResult, it) }
                            }
                            batchResults.add(ToolBatchResult(toolCall.id, toolCall.name, rawResult, isError, runResult.attachments, runResult.images))
                        }

                        batchResults.forEach { result ->
                            val startedAt = toolStartedAt.remove(result.id)
                            val duration = startedAt?.let { (SystemClock.elapsedRealtime() - it).toInt() } ?: 0
                            pluginHookDispatcher.dispatchToolFinished(
                                sessionId = hookSessionId,
                                runId = hookRunId,
                                callId = result.id,
                                toolName = result.toolName,
                                mode = currentContext.mode.name,
                                scope = hookScope,
                                agentName = hookAgentName,
                                status = if (result.isError) "error" else "success",
                                durationMs = duration
                            )
                        }

                        // 本轮内到达的后台任务/子代理完成通知：搭在本批最后一条工具结果上立即送达，
                        // AI 当轮即可感知，不必等本轮结束再起新一轮。ack 放到完成事件发出（结果已落库）之后：
                        // 中途被取消时通知仍留在队列里，由后续批次或本轮结束的兜底路径送达。
                        val notifySessionId = currentContext.sessionId
                        val notifications = if (notifySessionId != null && batchResults.isNotEmpty()) {
                            agentNotificationCenter.peek(notifySessionId)
                        } else {
                            emptyList()
                        }
                        if (notifications.isNotEmpty()) {
                            val modeChange = notifications.lastOrNull { it.kind == AgentNotificationKind.MODE_CHANGE }
                            val newMode = modeChange?.newMode
                            if (newMode != null) {
                                // 用户在工作期间切换模式：本轮后续批次的权限判定立即改用新模式。
                                // 与 SessionUseCase.updateMode 保持同一套语义：进入 PLAN 记下进入前的模式，其余情况清空。
                                val prevMode = currentContext.mode
                                currentContext = if (newMode == AgentMode.PLAN) {
                                    currentContext.copy(
                                        mode = AgentMode.PLAN,
                                        modeBeforePlan = if (prevMode != AgentMode.PLAN) prevMode else currentContext.modeBeforePlan
                                    )
                                } else {
                                    currentContext.copy(mode = newMode, modeBeforePlan = null)
                                }
                            }
                            val last = batchResults.last()
                            val outgoingNotifications = if (newMode != null) {
                                notifications.map { item ->
                                    if (item === modeChange) {
                                        item.copy(detail = listOfNotNull(
                                            item.detail?.takeIf { it.isNotBlank() },
                                            buildExternalModeSwitchNotice(newMode).trim()
                                        ).joinToString("\n\n"))
                                    } else item
                                }
                            } else notifications
                            val injected = eventInjector.inject(last.result, outgoingNotifications)
                            batchResults[batchResults.lastIndex] = last.copy(result = injected)
                        }

                        // 逐个推送完成事件（保持与 batchToolCalls 一致顺序），并进入收尾。
                        batchResults.forEach { br ->
                            val persisted = kotlinx.coroutines.CompletableDeferred<Unit>()
                            send(AgentEvent.ToolCallFinished(br.id, br.toolName, br.result, br.isError,
                                attachments = br.attachments, persisted = persisted))
                            persisted.await()
                        }
                        if (notifySessionId != null && notifications.isNotEmpty()) {
                            agentNotificationCenter.ack(notifySessionId, notifications.map { it.seq })
                        }
                        actionQueue.addLast(AgentAction.ToolBatchFinished(batchResults))
                    }
                }
            }
        }
        
        // Issue #446：终态事件必须唯一——有 error 只发 Failed，无 error 才发 Completed。
        // 之前无论有没有错误都会再发 Completed，下游据此把失败通知/卡片翻转为已完成。
        val terminal = terminalEvents(state.error, state.errorCode)
        for (event in terminal) {
            when (event) {
                is AgentEvent.Failed -> {
                    hookTerminalError = true
                    hookErrorCode = event.reasonCode
                }
                AgentEvent.Completed -> Unit
                else -> Unit
            }
            send(event)
        }
        hookMode = currentContext.mode.name
        hookCompleted = true
    }.onCompletion { cause ->
        if (!hookStarted || hookSessionId == null) return@onCompletion
        // 本任务结束（完成/取消/出错）即清除手机控制「本任务免确认」记录，
        // 避免下个任务沿用本次的免确认；未走到此清理的极端情况由 LRU 上限兼底。
        if (hookRunId.isNotEmpty()) {
            policyEngine.clearPhoneControlTask(hookRunId)
        }
        val status = when {
            hookCompleted -> if (hookTerminalError) "error" else "success"
            cause is CancellationException -> "cancelled"
            cause != null -> "error"
            hookTerminalError -> "error"
            else -> "success"
        }
        val code = if (status == "error" && hookErrorCode == null) {
            cause?.javaClass?.simpleName
        } else {
            hookErrorCode
        }
        pluginHookDispatcher.dispatchRunFinished(
            sessionId = hookSessionId,
            runId = hookRunId,
            mode = hookMode,
            scope = hookScope,
            agentName = hookAgentName,
            status = status,
            toolCalls = hookToolCalls,
            errorCode = code
        )
    }
    }

    internal class LlmCallResult(
        val state: AgentSessionState,
        val baselineEstimate: Int,
        val baselineUsage: Int,
        val compactionAttemptFailed: Boolean,
        val overflowRecoveryAttempted: Boolean,
        val hookToolCalls: Int,
        val nextAction: AgentAction
    )

    /**
     * 单次模型请求的流水线：请求前压缩与输入预算判定、派发请求级 hook、流式调用与用量结算、
     * 签名失效 / 上下文超限的恢复重发、失败时部分输出落库，以及调用统计记录与模型直出图片落盘。
     *
     * 状态放在成员字段上，各阶段拆成独立挂起函数，避免整个 `executeEvents` 的协程状态机
     * 因包含大段请求逻辑而被 ART 长期交给解释器执行（取消恢复时会触发原生崩溃）。
     */
    private inner class LlmRequestPipeline(
        initialState: AgentSessionState,
        private val context: AgentContext,
        private val tools: List<AgentTool>,
        private val provider: AIProvider,
        private val compactionProvider: AIProvider,
        private val systemPrompt: String,
        private val metadata: ModelMetadata,
        private val inputBudget: Int,
        baselineEstimate: Int,
        baselineUsage: Int,
        compactionAttemptFailed: Boolean,
        overflowRecoveryAttempted: Boolean,
        private val hookSessionId: String?,
        private val hookRunId: String,
        private val hookScope: String,
        private val hookAgentName: String?,
        private val sendEvent: suspend (AgentEvent) -> Unit
    ) {
        private class RequestPreparation(
            val state: AgentSessionState,
            val baselineEstimate: Int,
            val baselineUsage: Int,
            val compactionAttemptFailed: Boolean,
            val messages: List<AgentMessage>,
            val requestEstimate: Int,
            val predictedInput: Int
        )

        private class StreamAttempt(
            val response: AIResponse,
            val persistedImages: List<AgentImage>,
            val attachments: List<AgentAttachment>
        )

        private var currentState = initialState
        private var currentBaselineEstimate = baselineEstimate
        private var currentBaselineUsage = baselineUsage
        private var didCompactionAttemptFail = compactionAttemptFailed
        private var didAttemptOverflowRecovery = overflowRecoveryAttempted
        private var nextAction: AgentAction? = null
        private var callError: String? = null
        private var callCompleted = false
        private var hookToolCalls = 0
        private var callDurationMillis: Int? = null
        private var messageUsage: ContextTokenEstimator.TokenUsageResolution? = null
        private var messageUsageStatus: String? = null
        private var callStartElapsed = 0L
        private var callStartWall = 0L
        private var responseMessageId = ""
        private var requestId = ""
        private var httpContext: AgentHttpRequestContext? = null
        private lateinit var stream: StreamAccumulator

        suspend fun run(): LlmCallResult {
            val preparation = prepareRequest()
            sendEvent(AgentEvent.ContextUsage(preparation.predictedInput, inputBudget, true))
            if (preparation.predictedInput >= inputBudget) {
                return result(AgentAction.LlmError("", "input_budget_exceeded"))
            }
            requestId = UUID.randomUUID().toString()
            pluginHookDispatcher.dispatchRequestStarted(
                sessionId = hookSessionId,
                runId = hookRunId,
                requestId = requestId,
                mode = context.mode.name,
                scope = hookScope,
                agentName = hookAgentName,
                messageCount = preparation.messages.size,
                toolCount = tools.size,
                estimatedInputTokens = preparation.predictedInput
            )
            // 让 agent.http.before 能拿到会话身份：与 agent.request.started 用同一个 requestId。
            httpContext = hookSessionId?.let { session ->
                AgentHttpRequestContext(
                    runId = hookRunId,
                    sessionId = session,
                    scope = hookScope,
                    agentName = hookAgentName,
                    mode = context.mode.name,
                    requestId = requestId
                )
            }
            callStartElapsed = SystemClock.elapsedRealtime()
            callStartWall = System.currentTimeMillis()
            responseMessageId = UUID.randomUUID().toString()
            stream = StreamAccumulator(callStartElapsed, responseMessageId) { sendEvent(it) }
            try {
                finishSuccessfulResponse(performModelCall(preparation), preparation)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                handleFailure(error, preparation)
            } finally {
                recordRequestFinished(preparation)
            }
            return result(checkNotNull(nextAction) { "missing next action after LLM request" })
        }

        private fun result(action: AgentAction): LlmCallResult = LlmCallResult(
            state = currentState,
            baselineEstimate = currentBaselineEstimate,
            baselineUsage = currentBaselineUsage,
            compactionAttemptFailed = didCompactionAttemptFail,
            overflowRecoveryAttempted = didAttemptOverflowRecovery,
            hookToolCalls = hookToolCalls,
            nextAction = action
        )

        private suspend fun prepareRequest(): RequestPreparation {
            var compactedMessages = currentState.messages
            if (!didCompactionAttemptFail) {
                val estimate = withContext(Dispatchers.Default) {
                    ContextTokenEstimator.estimate(systemPrompt, currentState.messages, tools)
                }
                val predictedInput = ContextTokenEstimator.calibrated(
                    estimate,
                    currentBaselineEstimate,
                    currentBaselineUsage
                )
                val compaction = contextCompactor.compactIfNeeded(
                    currentState.messages, compactionProvider, context.sessionId,
                    windowProvider = provider, systemPrompt = systemPrompt, tools = tools,
                    currentInputTokens = predictedInput
                ) { event ->
                    if (event is AgentEvent.CompactionFailed) didCompactionAttemptFail = true
                    sendEvent(event)
                }
                compactedMessages = compaction.messages
                if (compaction.compacted) {
                    currentState = currentState.copy(messages = compaction.messages)
                    currentBaselineUsage = 0
                    currentBaselineEstimate = 0
                    pluginHookDispatcher.dispatchCompaction(
                        sessionId = hookSessionId,
                        runId = hookRunId,
                        mode = context.mode.name,
                        scope = hookScope,
                        agentName = hookAgentName,
                        estimatedInputTokens = predictedInput
                    )
                }
            }
            val requestEstimate = withContext(Dispatchers.Default) {
                ContextTokenEstimator.estimate(systemPrompt, compactedMessages, tools)
            }
            return RequestPreparation(
                state = currentState,
                baselineEstimate = currentBaselineEstimate,
                baselineUsage = currentBaselineUsage,
                compactionAttemptFailed = didCompactionAttemptFail,
                messages = compactedMessages,
                requestEstimate = requestEstimate,
                predictedInput = ContextTokenEstimator.calibrated(
                    requestEstimate,
                    currentBaselineEstimate,
                    currentBaselineUsage
                )
            )
        }

        private suspend fun performModelCall(preparation: RequestPreparation): StreamAttempt {
            // 发送前按实际模型的视觉能力处理图片（同 execute 路径）。
            val supportsVision = this@StatefulAgentWorkflow.activeModelSupportsVision(context.sessionId)
            val messagesToSend = this@StatefulAgentWorkflow.sanitizeImagesForModel(preparation.messages, supportsVision)
            // Anthropic 的 max_tokens 含 thinking 预算，部分 Messages 端点会在生成前
            // 校验输入与 max_tokens 的总和。这里按本次请求的实际输入收紧上限，
            // 请求结束恢复原值，不影响后续调用。
            val anthropic = provider as? AnthropicAdapter
            val modelOutputLimit = provider.maxOutputTokens
            if (anthropic != null) {
                val contextWindow = metadata.contextTokens.takeIf { it > 0 }
                    ?: ModelContextPolicy.DEFAULT_CONTEXT_TOKENS
                val reserve = ModelContextPolicy.outputReserveTokens(metadata)
                // 目录里查不到的模型（自建网关、新模型）拿到的是 64k 推断值，第三方兼容
                // 端点未必接受这么大的 max_tokens，这类来源仍按 reserve 封顶。
                val catalogOutput = modelOutputLimit?.takeIf { it > 0 }
                val outputLimit = when {
                    catalogOutput == null -> reserve
                    metadata.source == ModelMetadata.Source.INFERRED ->
                        minOf(catalogOutput, reserve)
                    else -> catalogOutput
                }
                // 剩余上下文兜底为正：预测输入接近/超过窗口时差值可能为 0 或负，
                // 不能把 max_tokens 压到非法值；thinking 场景会在 resolveMaxTokens 再抬回预算 + 正文保底。
                val remainingForOutput = (contextWindow - preparation.predictedInput).coerceAtLeast(1)
                anthropic.maxOutputTokens = outputLimit.coerceAtMost(remainingForOutput)
            }
            try {
                provider.completeStream(
                    systemPrompt,
                    messagesToSend,
                    tools,
                    context.reasoningEffort,
                    context.serviceTier,
                    httpContext
                ).collect { stream.onChunk(it) }
            } finally {
                if (anthropic != null) {
                    anthropic.maxOutputTokens = modelOutputLimit
                }
            }
            // 节流窗口内可能还压着最新累积文本：补发，保证 UI 尾巴拿到完整文本再交接落库。
            stream.flush()
            val aiResponse = stream.finalResponse ?: AIResponse(content = stream.text.toString())
            hookToolCalls = aiResponse.toolCalls.size
            // 模型直出图片（Gemini 图像模型）不随流式增量到达，整块在 Final 里：
            // 先把 base64 落盘到 ~/.aiverse/generated-images/ 并构造 UI 附件（只存路径不存 base64），
            // 再随 LlmResponse 把带 path 的 images 交 reduce 挂上 AssistantMessage 供下一回放。
            val (persistedImages, attachments) =
                if (aiResponse.images.isNotEmpty()) {
                    this@StatefulAgentWorkflow.persistModelImages(aiResponse.images)
                } else {
                    emptyList<AgentImage>() to emptyList()
                }
            callCompleted = true
            return StreamAttempt(aiResponse, persistedImages, attachments)
        }

        private suspend fun finishSuccessfulResponse(attempt: StreamAttempt, preparation: RequestPreparation) {
            val aiResponse = attempt.response
            if (aiResponse.stopReason == "model_context_window_exceeded" && !didAttemptOverflowRecovery) {
                didAttemptOverflowRecovery = true
                val recovery = contextCompactor.compactIfNeeded(
                    currentState.messages, compactionProvider, context.sessionId, force = true,
                    windowProvider = provider, systemPrompt = systemPrompt, tools = tools,
                    currentInputTokens = preparation.predictedInput
                ) { event -> sendEvent(event) }
                if (recovery.compacted) {
                    currentState = currentState.copy(messages = recovery.messages)
                    currentBaselineUsage = 0
                    currentBaselineEstimate = 0
                    nextAction = AgentAction.InitRequest(recovery.messages)
                }
            }
            if (nextAction != null) return
            val successUsage = resolveMessageUsage(
                reported = aiResponse,
                status = "success",
                content = aiResponse.content,
                reasoning = stream.reasoning.toString(),
                toolCalls = aiResponse.toolCalls,
                preparation = preparation
            )
            messageUsage = successUsage
            messageUsageStatus = "success"
            currentBaselineEstimate = preparation.requestEstimate
            currentBaselineUsage = aiResponse.inputTokens
            sendEvent(AgentEvent.ContextUsage(
                if (currentBaselineUsage > 0) currentBaselineUsage else successUsage.inputTokens,
                inputBudget,
                currentBaselineUsage <= 0
            ))
            val responseWithReasoning = if (stream.reasoning.isNotEmpty()) {
                aiResponse.copy(reasoning = stream.reasoning.toString())
            } else aiResponse

            if (aiResponse.content.isNotBlank() || aiResponse.toolCalls.isNotEmpty() || attempt.attachments.isNotEmpty()) {
                val persisted = kotlinx.coroutines.CompletableDeferred<Unit>()
                sendEvent(
                    AgentEvent.AssistantText(
                        aiResponse.content,
                        aiResponse.toolCalls,
                        stream.reasoning.toString(),
                        aiResponse.signature ?: "",
                        successUsage.inputTokens,
                        successUsage.outputTokens,
                        aiResponse.cachedInputTokens,
                        aiResponse.thinkingBlocksJson ?: "",
                        attachments = attempt.attachments,
                        messageId = responseMessageId,
                        persisted = persisted
                    )
                )
                persisted.await()
            }
            nextAction = AgentAction.LlmResponse(
                if (attempt.persistedImages.isNotEmpty()) responseWithReasoning.copy(images = attempt.persistedImages)
                else responseWithReasoning,
                messageId = responseMessageId
            )
        }

        private suspend fun handleFailure(error: Exception, preparation: RequestPreparation) {
            callDurationMillis = (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            // 签名校验失败：按官方恢复步骤清掉报错位置及其后的 thinking 快照、落库，再重发一次。
            if (error is ThinkingSignatureInvalidException && stream.text.isEmpty() && stream.reasoning.isEmpty()) {
                val (stripped, changedIds) = this@StatefulAgentWorkflow.stripThinkingSnapshots(
                    currentState.messages,
                    error.fromMessageId
                )
                if (changedIds.isNotEmpty()) {
                    currentState = currentState.copy(messages = stripped)
                    context.sessionId?.let { sid ->
                        runCatching { messagePersistenceUseCase.clearThinkingSnapshots(sid, changedIds) }
                    }
                    nextAction = AgentAction.InitRequest(stripped)
                    callError = error.message
                    return
                }
            }
            if (!didAttemptOverflowRecovery && stream.text.isEmpty() && stream.reasoning.isEmpty() &&
                this@StatefulAgentWorkflow.isContextOverflow(error)
            ) {
                didAttemptOverflowRecovery = true
                val recovery = contextCompactor.compactIfNeeded(
                    currentState.messages, compactionProvider, context.sessionId, force = true,
                    windowProvider = provider, systemPrompt = systemPrompt, tools = tools,
                    currentInputTokens = preparation.predictedInput
                ) { event -> sendEvent(event) }
                if (recovery.compacted) {
                    currentState = currentState.copy(messages = recovery.messages)
                    currentBaselineUsage = 0
                    currentBaselineEstimate = 0
                    nextAction = AgentAction.InitRequest(recovery.messages)
                    callError = error.message
                    return
                }
            }
            val partial = stream.text.toString()
            val reasoning = stream.reasoning.toString()
            // 流式被中断时也要落库已收到的思考：否则下方 finally 会清空流式思考气泡，
            // 而落库的接力消息又没产生，表现为「思考显示后凭空消失且无报错」。
            // 有正文或有思考其一即落库；两者皆空则不写空消息。
            if (partial.isNotEmpty() || reasoning.isNotBlank()) {
                val partialUsage = resolveMessageUsage(
                    reported = stream.finalResponse,
                    status = "error",
                    content = partial,
                    reasoning = reasoning,
                    toolCalls = emptyList(),
                    preparation = preparation
                )
                messageUsage = partialUsage
                messageUsageStatus = "error"
                sendEvent(AgentEvent.AssistantText(
                    partial,
                    emptyList(),
                    reasoning,
                    inputTokens = partialUsage.inputTokens,
                    outputTokens = partialUsage.outputTokens,
                    messageId = responseMessageId
                ))
            }
            // 多 Key 的自动切换与重发已在 adapter 内完成（见 AIProvider.keySwitcher）；
            // 走到这里说明不是 Key 问题、或候选 Key 已全部失败，直接上报原始错误。
            val errorText = "LLM 调用失败: ${error.message}"
            nextAction = AgentAction.LlmError(errorText)
            callError = error.message ?: error.javaClass.simpleName
        }

        private suspend fun recordRequestFinished(preparation: RequestPreparation) {
            val durationMillis = callDurationMillis
                ?: (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            val usage = stream.finalResponse
            val status = when {
                callCompleted -> "success"
                callError != null -> "error"
                else -> "cancelled"
            }
            // 事件里已经算过就直接复用（同一状态），否则按 finally 时刻的内容补算一次。
            val resolvedUsage = messageUsage?.takeIf { messageUsageStatus == status }
                ?: resolveMessageUsage(
                    reported = usage,
                    status = status,
                    content = usage?.content?.takeIf { it.isNotEmpty() } ?: stream.text.toString(),
                    reasoning = usage?.reasoning?.takeIf { it.isNotEmpty() } ?: stream.reasoning.toString(),
                    toolCalls = usage?.toolCalls.orEmpty(),
                    preparation = preparation
                )
            pluginHookDispatcher.dispatchRequestFinished(
                sessionId = hookSessionId,
                runId = hookRunId,
                requestId = requestId,
                mode = context.mode.name,
                scope = hookScope,
                agentName = hookAgentName,
                status = status,
                inputTokens = usage?.inputTokens ?: 0,
                outputTokens = usage?.outputTokens ?: 0,
                toolCalls = usage?.toolCalls?.size ?: 0,
                durationMs = durationMillis,
                stopReason = usage?.stopReason,
                errorCode = callError
            )
            // 速度采样同时走内存事件与消息字段：当前回合即时展示，历史消息重启后仍可读。
            // 分母必须从首个内容块（含思考）算起：usage.outputTokens 含思考 token，
            // 若从首段正文起算，思考阶段生成的 token 会被塞进极短的正文窗口，均速虚高。
            // 纯工具调用轮没有正文/思考，不产生速度采样，避免把工具轮也算成生成。
            val hasContent = stream.text.isNotEmpty() || stream.reasoning.isNotEmpty()
            val ttfb = stream.ttfbElapsed
            if (hasContent && ttfb != null) {
                val generationMs = (durationMillis.toLong() - ttfb).coerceAtLeast(0L)
                val outputTokens = usage?.outputTokens ?: 0
                if (generationMs > 0 && outputTokens > 0) {
                    runCatching {
                        sendEvent(
                            AgentEvent.ModelCallTiming(
                                messageId = responseMessageId,
                                ttfbMs = ttfb,
                                generationMs = generationMs,
                                outputTokens = outputTokens
                            )
                        )
                    }
                }
            }
            // 用户中途取消也要把这一条记下来：已取消的协程在 finally 里再挂起会触发
            // ART 原生崩溃，改用 runCancellationSafeTail 就地收尾。
            runCancellationSafeTail {
                runCatching {
                    // 与适配器同源算一次「实际会发什么」：落库后能在统计页分辨
                    // 「选了但没生效」「被降级」这些静默问题。
                    val reasoningPlan = reasoningPlanFor(provider, context.reasoningEffort)
                    llmCallRecordDao.insert(
                        LlmCallRecordEntity(
                            sessionId = context.sessionId,
                            providerId = provider.providerId.ifBlank { null },
                            model = provider.model,
                            reasoningEffort = context.reasoningEffort,
                            reasoningWire = reasoningPlan.wireSummary(),
                            reasoningClampedFrom = reasoningPlan.clampedFrom(context.reasoningEffort),
                            kind = "chat",
                            inputTokens = resolvedUsage.inputTokens,
                            outputTokens = resolvedUsage.outputTokens,
                            cachedInputTokens = usage?.cachedInputTokens ?: 0,
                            cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                            ttfbMillis = stream.ttfbElapsed?.toInt(),
                            durationMillis = durationMillis,
                            status = status,
                            errorMessage = callError,
                            stopReason = usage?.stopReason,
                            retryCount = stream.retryAttempts,
                            tokensEstimated = resolvedUsage.estimated,
                            createdAt = callStartWall
                        )
                    )
                }
            }
        }

        private fun resolveMessageUsage(
            reported: AIResponse?,
            status: String,
            content: String,
            reasoning: String,
            toolCalls: List<ToolCall>,
            preparation: RequestPreparation
        ): ContextTokenEstimator.TokenUsageResolution = ContextTokenEstimator.resolveUsage(
            reported = reported,
            status = status,
            hasOutputContent = content.isNotEmpty() || reasoning.isNotEmpty() || toolCalls.isNotEmpty(),
            estimateInput = {
                ContextTokenEstimator.estimateRequest(systemPrompt, preparation.messages, tools, provider.model)
            },
            estimateOutput = {
                ContextTokenEstimator.estimateAssistantOutput(content, reasoning, toolCalls, provider.model)
            }
        )
    }


    /**
     * 流式响应累计器：把 [AIProvider.completeStream] 的增量按时间窗口节流后推送，并保留最终响应与调用统计。
     *
     * 独立成类是为了不让 [executeEvents] 的协程状态机为每个增量都插入挂起点——那个 `channelFlow` 主体
     * 是本工程最大的协程方法，规模过大会被 ART 长期交给解释器执行。
     *
     * 节流：上游每个 chunk 都携带完整累积文本，逐条推送会让 ViewModel 端每秒重建几十次状态、
     * UI 端反复重启打字机协程。按时间窗口合并，窗口内只保留最新累积文本，到窗口边界才发送，
     * 把下游事件频率压到 ~16/s；打字机渲染本身有 100ms 节流，少发中间态无感知。
     */
    internal class StreamAccumulator(
        internal val callStartElapsed: Long,
        internal val responseMessageId: String,
        internal val materialize: (StringBuilder) -> String = { it.toString() },
        internal val emit: suspend (AgentEvent) -> Unit
    ) {
        internal companion object {
            // 流式增量推送节流：上游每个 chunk 都携带完整累积文本，逐条推送会让 ViewModel 端每秒重建几十次状态。
            // 按时间窗口合并，窗口内只保留最新累积文本，到窗口边界才发送。
            // 60ms 在长表格/大段流式时会显得滞后（表格行快速到达但 UI 要等窗口边界才重绘，
            // 且 MutableStateFlow 的 conflate 会进一步推迟重组，导致“等输出完/调用工具才渲染”的卡顿感）。
            // 降到 30ms 提高渲染频率，让表格行到达后尽快渲染、其余内容保持边写边渲。
            const val DELTA_THROTTLE_MS = 30L
        }

        /** 累积正文（节流推送与最终落库都用它）。 */
        val text = StringBuilder()

        /** 累积思考内容。 */
        val reasoning = StringBuilder()

        var finalResponse: AIResponse? = null
        /** 请求发出到首个内容块的时间（思考与正文都算），速度采样的统一起点。 */
        var ttfbElapsed: Long? = null
        internal var requestStartElapsed = callStartElapsed
        var retryAttempts = 0

        // 只记脏标记、推送时才物化字符串：中间态不再每次增量都整串复制一份（长文本流式的内存抖动根因），
        // 到窗口边界/结束才经 materialize 生成一份交给下游。
        internal var textDirty = false
        internal var reasoningDirty = false
        internal var lastTextSentAt = 0L
        internal var lastReasoningSentAt = 0L

        suspend fun onChunk(chunk: AIStreamChunk) {
            when (chunk) {
                is AIStreamChunk.RequestQueued -> emit(AgentEvent.RequestQueued(chunk.requestsAhead))
                AIStreamChunk.RequestStarted -> {
                    requestStartElapsed = SystemClock.elapsedRealtime()
                    emit(AgentEvent.RequestStarted)
                }
                is AIStreamChunk.TextDelta -> {
                    markTtfb()
                    text.append(chunk.text)
                    textDirty = true
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTextSentAt >= DELTA_THROTTLE_MS) {
                        flushText()
                        lastTextSentAt = now
                    }
                }
                is AIStreamChunk.ReasoningDelta -> {
                    // 思考内容也算首字（推理模型先吐思考再吐正文）
                    markTtfb()
                    reasoning.append(chunk.text)
                    reasoningDirty = true
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastReasoningSentAt >= DELTA_THROTTLE_MS) {
                        flushReasoning()
                        lastReasoningSentAt = now
                    }
                }
                is AIStreamChunk.Retrying -> {
                    retryAttempts = maxOf(retryAttempts, chunk.attempt)
                    reset()
                    emit(AgentEvent.Retrying(chunk.attempt, chunk.maxRetries, chunk.error))
                }
                is AIStreamChunk.KeySwitched -> {
                    reset()
                    emit(AgentEvent.KeySwitched(chunk.newIndex, chunk.total))
                }
                is AIStreamChunk.Final -> {
                    // 纯工具调用轮没有文本/思考增量，Final 是首个内容事件，兜底记为 TTFB
                    markTtfb()
                    finalResponse = chunk.response
                }
                is AIStreamChunk.ToolCallDeclared -> {
                    // 工具名先于参数到达：立刻告诉 UI「模型准备调什么」，
                    // 免得长参数流式期间一直停在「正在思考」。
                    markTtfb()
                    emit(AgentEvent.ToolCallPreparing(chunk.name))
                }
            }
        }

        /** 补发窗口内压着的最后一段文本（流结束时调用）。 */
        suspend fun flush() {
            flushText()
            flushReasoning()
        }

        internal fun markTtfb() {
            if (ttfbElapsed == null) ttfbElapsed = SystemClock.elapsedRealtime() - requestStartElapsed
        }

        /** 重试/换 Key 后重放：丢弃已推送内容，避免新旧文本拼接。 */
        internal fun reset() {
            text.setLength(0)
            reasoning.setLength(0)
            textDirty = false
            reasoningDirty = false
            lastTextSentAt = 0L
            lastReasoningSentAt = 0L
            // 重试后要重新计首内容块，别把上一段失败流的时间带进来。
            ttfbElapsed = null
        }

        internal suspend fun flushText() {
            if (!textDirty) return
            textDirty = false
            emit(AgentEvent.AssistantDelta(materialize(text), responseMessageId))
        }

        internal suspend fun flushReasoning() {
            if (!reasoningDirty) return
            reasoningDirty = false
            emit(AgentEvent.ReasoningDelta(materialize(reasoning), responseMessageId))
        }
    }









    /**
     * 为新建会话生成标题：默认跟随当前聊天模型，配置了标题总结专用模型则用之。
     * 提示词来自 [SystemPromptProvider] 的 `agent/title-generator.md`。
     * 生成失败或取不到标题时返回 null（调用方保留临时标题）。
     */
    override suspend fun generateTitle(sessionId: String, request: String): String? = runCatching {
        val provider = resolveTitleFallbackProvider(sessionId) ?: getEffectiveProvider(sessionId)
        val prompt = promptProvider.resolvePrompt(TITLE_GENERATOR_FILE)
            .replace(LEADING_COMMENT, "")
        val callStartWall = System.currentTimeMillis()
        val callStartElapsed = SystemClock.elapsedRealtime()
        var callCompleted = false
        var callError: String? = null
        var usage: AIResponse? = null
        val titleMessages = listOf(AgentMessage.UserMessage(content = request))
        val response = try {
            val resp = provider.complete(
                systemPrompt = prompt,
                messages = titleMessages,
                tools = emptyList()
            )
            usage = resp
            callCompleted = true
            resp
        } catch (e: CancellationException) {
            callError = "cancelled"
            throw e
        } catch (e: Exception) {
            callError = e.message ?: e.javaClass.simpleName
            throw e
        } finally {
            val durationMillis = (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            val status = if (callCompleted) "success" else "error"
            val resolution = ContextTokenEstimator.resolveUsage(
                reported = usage,
                status = status,
                hasOutputContent = !usage?.content.isNullOrEmpty() ||
                    !usage?.reasoning.isNullOrEmpty() ||
                    usage?.toolCalls?.isNotEmpty() == true,
                estimateInput = { ContextTokenEstimator.estimateRequest(prompt, titleMessages, emptyList(), provider.model) },
                estimateOutput = {
                    ContextTokenEstimator.estimateAssistantOutput(
                        usage?.content.orEmpty(),
                        usage?.reasoning.orEmpty(),
                        usage?.toolCalls.orEmpty(),
                        provider.model
                    )
                }
            )
            runCancellationSafeTail {
                runCatching {
                    llmCallRecordDao.insert(
                        LlmCallRecordEntity(
                            sessionId = sessionId,
                            providerId = provider.providerId.ifBlank { null },
                            model = provider.model,
                            kind = "title",
                            inputTokens = resolution.inputTokens,
                            outputTokens = resolution.outputTokens,
                            cachedInputTokens = usage?.cachedInputTokens ?: 0,
                            cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                            ttfbMillis = null,
                            durationMillis = durationMillis,
                            status = status,
                            errorMessage = callError,
                            stopReason = usage?.stopReason,
                            tokensEstimated = resolution.estimated,
                            createdAt = callStartWall
                        )
                    )
                }
            }
        }
        response.content.trim().take(TITLE_MAX_CHARS).ifBlank { null }
    }.onFailure { e ->
        FileLogger.w(TAG, "生成会话标题失败", e)
    }.getOrNull()

    override suspend fun generateCommitMessage(diff: String): String? = runCatching {
        if (diff.isBlank()) return@runCatching null
        val provider = getEffectiveProvider(sessionId = null)
        val prompt = promptProvider.resolvePrompt(COMMIT_GENERATOR_FILE)
            .replace(LEADING_COMMENT, "")
        val truncatedDiff = diff.take(12000)
        val resp = provider.complete(
            systemPrompt = prompt,
            messages = listOf(AgentMessage.UserMessage(content = "git diff:\n```diff\n$truncatedDiff\n```")),
            tools = emptyList()
        )
        val line = resp.content.lines().firstOrNull { it.isNotBlank() }?.trim()
            ?.removeSurrounding("`")
            ?.removePrefix("\"")
            ?.removeSuffix("\"")
            ?.trim()
        line?.take(100)?.ifBlank { null }
    }.onFailure { e ->
        FileLogger.w(TAG, "生成提交信息失败", e)
    }.getOrNull()

    /**
     * 把输入框内容交给模型润色后返回润色结果（供「优化输入」快捷按钮）。
     * 默认跟随当前聊天模型；配置了优化输入专用模型且可用时用之。
     * 输入为空或模型返回空文本返回 [OptimizeResult.NoChange]；润色成功返回 [OptimizeResult.Success]。
     * 请求失败通过异常上抛（调用方捕获后转为用户提示），不在此静默。
     */
    override suspend fun optimizeInput(
        sessionId: String,
        text: String,
        onDelta: suspend (String) -> Unit
    ): OptimizeResult {
        if (text.isBlank()) return OptimizeResult.NoChange
        val provider = resolveOptimizeFallbackProvider(sessionId) ?: getEffectiveProvider(sessionId)
        val prompt = promptProvider.resolvePrompt(OPTIMIZE_INPUT_FILE)
            .replace(LEADING_COMMENT, "")
        val callStartWall = System.currentTimeMillis()
        val callStartElapsed = SystemClock.elapsedRealtime()
        var callCompleted = false
        var callError: String? = null
        var finalResponse: AIResponse? = null
        // 流式增量经 onDelta 逐字推给调用方回填输入框；这里再累积一份本地文本，作为 Final 缺失时的兜底
        //（同 executeEvents 里 StreamAccumulator.text 的用法）。重试/换 Key 会从零重放流，必须清空本地累积，
        // 并通过 onDelta("") 通知调用方清空其累积缓冲，否则重试后新旧 delta 拼接错乱。
        val streamed = StringBuilder()
        val messages = listOf(AgentMessage.UserMessage(content = "Draft prompt to enhance, not answer:\n$text"))
        try {
            provider.completeStream(
                systemPrompt = prompt,
                messages = messages,
                tools = emptyList(),
                reasoningEffort = ReasoningEffort.NONE.apiValue
            ).collect { chunk ->
                when (chunk) {
                    is AIStreamChunk.RequestQueued, AIStreamChunk.RequestStarted -> Unit
                    is AIStreamChunk.TextDelta -> {
                        streamed.append(chunk.text)
                        onDelta(chunk.text)
                    }
                    is AIStreamChunk.ReasoningDelta -> Unit // 优化输入只关心正文，思考不展示
                    is AIStreamChunk.Retrying -> {
                        // 重试会从零重放：清空本地累积并通知调用方清空其累积缓冲，避免新旧文本拼接。
                        streamed.setLength(0)
                        onDelta("")
                    }
                    is AIStreamChunk.KeySwitched -> {
                        // 换 Key 会从零重放：同上。
                        streamed.setLength(0)
                        onDelta("")
                    }
                    is AIStreamChunk.Final -> finalResponse = chunk.response
                    is AIStreamChunk.ToolCallDeclared -> Unit // 优化输入不会产生工具调用
                }
            }
            callCompleted = true
        } catch (e: CancellationException) {
            callError = "cancelled"
            throw e
        } catch (e: Exception) {
            callError = e.message ?: e.javaClass.simpleName
            FileLogger.w(TAG, "优化输入失败", e)
            throw e
        } finally {
            val durationMillis = (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            val usage = finalResponse
            val status = if (callCompleted) "success" else "error"
            val resolution = ContextTokenEstimator.resolveUsage(
                reported = usage,
                status = status,
                hasOutputContent = streamed.isNotEmpty() || !usage?.content.isNullOrEmpty(),
                estimateInput = { ContextTokenEstimator.estimateRequest(prompt, messages, emptyList(), provider.model) },
                estimateOutput = {
                    ContextTokenEstimator.estimateAssistantOutput(
                        usage?.content?.takeIf { it.isNotEmpty() } ?: streamed.toString(),
                        usage?.reasoning.orEmpty(),
                        usage?.toolCalls.orEmpty(),
                        provider.model
                    )
                }
            )
            runCatching {
                llmCallRecordDao.insert(
                    LlmCallRecordEntity(
                        sessionId = sessionId,
                        providerId = provider.providerId.ifBlank { null },
                        model = provider.model,
                        kind = "optimize_input",
                        inputTokens = resolution.inputTokens,
                        outputTokens = resolution.outputTokens,
                        cachedInputTokens = usage?.cachedInputTokens ?: 0,
                        cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                        ttfbMillis = null,
                        durationMillis = durationMillis,
                        status = status,
                        errorMessage = callError,
                        stopReason = usage?.stopReason,
                        tokensEstimated = resolution.estimated,
                        createdAt = callStartWall
                    )
                )
            }
        }
        val result = (finalResponse?.content ?: streamed.toString()).trim()
        return if (result.isNotBlank()) OptimizeResult.Success(result) else OptimizeResult.NoChange
    }









    /**
     * 从展示型工具（sendFile / generateImage / editImage）结果的 `files` 数组提取文件卡片元数据
     * （含宿主本地路径，供 UI 打开文件用）。三者字段形状一致，均出自 AbstractImageTool.persistImageBytes
     * 与 SendFileTool 的同名构造。
     * 任一文件缺关键字段则整体返回空（与 sendFile 的原子语义一致）。
     */
    internal fun extractAttachments(result: ToolResult): List<AgentAttachment> {
        val data = (result as? ToolResult.Success)?.data as? JsonObject ?: return emptyList()
        val files = data["files"] as? JsonArray ?: return emptyList()
        val attachments = files.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val localPath = obj["local_path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: path.substringAfterLast('/')
            val mimeType = obj["mime_type"]?.jsonPrimitive?.contentOrNull ?: "application/octet-stream"
            AgentAttachment(
                fileName = name,
                containerPath = path,
                localPath = localPath,
                mimeType = mimeType,
                sizeBytes = obj["size_bytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                isImage = obj["is_image"]?.jsonPrimitive?.booleanOrNull ?: mimeType.startsWith("image/")
            )
        }
        return if (attachments.size == files.size) attachments else emptyList()
    }





}

internal fun appendPlanModeNotice(rawToolResult: String, notice: String): String {
    val result = Json.parseToJsonElement(rawToolResult).jsonObject
    val data = result.getValue("data").jsonPrimitive.content
    return JsonObject(result + ("data" to JsonPrimitive("$data\n\n${notice.trim()}"))).toString()
}

/**
 * Issue #446：整条流程末尾只产生一个终态事件——有错误则 [AgentEvent.Failed]，否则 [AgentEvent.Completed]。
 * 抽成纯函数供单测覆盖「双终态」回归：任何输入下两个终态事件总数恒为 1。
 */
internal fun terminalEvents(error: String?, errorCode: String?): List<AgentEvent> =
    if (error != null) listOf(AgentEvent.Failed(error, errorCode)) else listOf(AgentEvent.Completed)
