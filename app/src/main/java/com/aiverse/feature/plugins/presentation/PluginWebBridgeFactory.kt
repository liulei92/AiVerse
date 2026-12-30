package com.aiverse.feature.plugins.presentation

import android.content.Context
import com.aiverse.feature.agent.domain.container.CommandEngine
import com.aiverse.feature.agent.domain.session.AgentRunStateStore
import com.aiverse.feature.plugins.data.PluginStyleOverrideStore
import com.aiverse.feature.plugins.domain.PluginManager
import com.aiverse.feature.plugins.domain.newmodel.PluginPage
import com.aiverse.feature.plugins.overlay.AppForegroundMonitor
import com.aiverse.feature.plugins.overlay.PluginOverlayManager
import com.aiverse.feature.plugins.runtime.PluginChatService
import com.aiverse.feature.plugins.runtime.PluginEventBus
import com.aiverse.feature.plugins.runtime.PluginExecutionChannelResolver
import com.aiverse.feature.plugins.runtime.PluginFilePickerService
import com.aiverse.feature.plugins.runtime.PluginHttpService
import com.aiverse.feature.plugins.runtime.PluginIntrospectionService
import com.aiverse.feature.plugins.runtime.PluginModelService
import com.aiverse.feature.plugins.runtime.PluginObservationEvents
import com.aiverse.feature.plugins.runtime.PluginPermissionService
import com.aiverse.feature.plugins.runtime.PluginProviderService
import com.aiverse.feature.plugins.runtime.PluginRuntimeManager
import com.aiverse.feature.plugins.runtime.PluginSecretStore
import com.aiverse.feature.plugins.runtime.PluginSessionHostService
import com.aiverse.feature.plugins.runtime.PluginShizukuRunner
import com.aiverse.feature.plugins.runtime.PluginSshRunner
import com.aiverse.feature.plugins.runtime.PluginSystemService
import com.aiverse.feature.plugins.runtime.PluginTerminalRunner
import com.aiverse.feature.plugins.runtime.PluginTipManager
import com.aiverse.feature.plugins.runtime.PluginToolService
import com.aiverse.feature.workspace.data.repository.WorkspaceRepository
import com.aiverse.feature.workspace.domain.FileAccessProvider
import com.aiverse.feature.workspace.domain.PathHomeResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** 不依赖 ViewModel 的插件页面桥工厂，供本地调试桥的无头 WebView 复用真实宿主接口。 */
@Singleton
class PluginWebBridgeFactory @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val fileAccess: FileAccessProvider,
    private val pathHomeResolver: PathHomeResolver,
    private val commandEngine: CommandEngine,
    private val workspaceRepository: WorkspaceRepository,
    private val eventBus: PluginEventBus,
    private val pluginManager: PluginManager,
    private val pluginRuntimeManager: PluginRuntimeManager,
    private val terminalRunner: PluginTerminalRunner,
    private val shizukuRunner: PluginShizukuRunner,
    private val sshRunner: PluginSshRunner,
    private val tipManager: PluginTipManager,
    private val foregroundMonitor: AppForegroundMonitor,
    private val overlayManager: PluginOverlayManager,
    private val chatService: PluginChatService,
    private val filePickerService: PluginFilePickerService,
    private val modelService: PluginModelService,
    private val agentRunStateStore: AgentRunStateStore,
    private val secretStore: PluginSecretStore,
    private val systemService: PluginSystemService,
    private val introspectionService: PluginIntrospectionService,
    private val toolService: PluginToolService,
    private val permissionService: PluginPermissionService,
    private val sessionSourceService: PluginSessionHostService,
    private val httpService: PluginHttpService,
    private val providerService: PluginProviderService,
    private val styleOverrideStore: PluginStyleOverrideStore,
    private val pluginObservationEvents: PluginObservationEvents,
    private val pageEnvironment: PluginPageEnvironment,
    private val executionChannelResolver: PluginExecutionChannelResolver
) {
    fun create(
        page: PluginPage,
        pluginVersion: String,
        languageTag: String,
        theme: () -> String,
        onClosePage: () -> Unit,
        post: (String) -> Unit,
        pageContext: () -> PluginEntryContext = { PluginEntryContext() },
        onSheetHeight: (Float) -> Unit = {}
    ): PluginWebBridge = PluginWebBridge(
        context = context,
        page = page,
        pluginVersion = pluginVersion,
        languageTag = languageTag,
        fileAccess = fileAccess,
        homeResolver = pathHomeResolver,
        commandEngine = commandEngine,
        workspacePath = { workspaceRepository.currentPath() },
        eventBus = eventBus,
        pluginManager = pluginManager,
        pluginRuntimeManager = pluginRuntimeManager,
        terminalRunner = terminalRunner,
        shizukuRunner = shizukuRunner,
        sshRunner = sshRunner,
        tipManager = tipManager,
        foregroundMonitor = foregroundMonitor,
        overlayManager = overlayManager,
        chatService = chatService,
        filePickerService = filePickerService,
        modelService = modelService,
        agentRunStateStore = agentRunStateStore,
        secretStore = secretStore,
        systemService = systemService,
        introspectionService = introspectionService,
        toolService = toolService,
        permissionService = permissionService,
        sessionSourceService = sessionSourceService,
        httpService = httpService,
        providerService = providerService,
        styleOverrideStore = styleOverrideStore,
        pluginObservations = pluginObservationEvents,
        environment = pageEnvironment,
        executionChannelResolver = executionChannelResolver,
        theme = theme,
        onClosePage = onClosePage,
        post = post,
        pageContext = pageContext,
        onSheetHeight = onSheetHeight
    )
}
