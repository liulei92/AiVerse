package com.aiverse.feature.backup.data

import android.content.Context
import com.aiverse.R
import com.aiverse.core.security.KeystoreCipher
import com.aiverse.core.util.FileLogger
import com.aiverse.core.util.GitIgnoreMatcher
import com.aiverse.feature.agent.data.local.dao.AgentMessageDao
import com.aiverse.feature.agent.data.local.dao.ChatSessionDao
import com.aiverse.feature.agent.data.local.dao.RoleDao
import com.aiverse.feature.agent.data.local.dao.TodoItemDao
import com.aiverse.feature.agent.data.local.database.AgentDatabase
import com.aiverse.feature.agent.data.repository.FavoriteItem
import com.aiverse.feature.agent.data.repository.FavoriteRepository
import com.aiverse.feature.agent.data.local.entity.AgentMessageEntity
import com.aiverse.feature.agent.data.local.entity.ChatSessionEntity
import com.aiverse.feature.agent.data.local.entity.RoleEntity
import com.aiverse.feature.agent.data.local.entity.TodoItemEntity
import com.aiverse.feature.agent.domain.container.ContainerInstaller
import com.aiverse.feature.agent.domain.model.Role
import com.aiverse.feature.agent.domain.mcp.McpConfigRepository
import com.aiverse.feature.agent.domain.mcp.McpManager
import com.aiverse.feature.agent.domain.memory.MemoryRepository
import com.aiverse.feature.agent.domain.memory.MemoryScope
import com.aiverse.feature.agent.domain.permission.PermissionRulesRepository
import com.aiverse.feature.agent.domain.skill.SkillRepository
import com.aiverse.feature.agent.domain.skill.SkillScope
import com.aiverse.feature.agent.domain.subagent.AgentDefinitionRepository
import com.aiverse.feature.backup.domain.AgentMessageDto
import com.aiverse.feature.backup.domain.BackupCrypto
import com.aiverse.feature.backup.domain.BackupDecryptionException
import com.aiverse.feature.backup.domain.BackupManager
import com.aiverse.feature.backup.domain.BackupMetadata
import com.aiverse.feature.backup.domain.BackupOptions
import com.aiverse.feature.backup.domain.BackupSnapshot
import com.aiverse.feature.backup.domain.ChatSessionDto
import com.aiverse.feature.backup.domain.FavoriteItemDto
import com.aiverse.feature.backup.domain.ImportPreview
import com.aiverse.feature.backup.domain.InputBarPrefsDto
import com.aiverse.feature.backup.domain.MemoryDto
import com.aiverse.feature.backup.domain.PluginBackupMeta
import com.aiverse.feature.backup.domain.ProviderDto
import com.aiverse.feature.backup.domain.RemoteConnectionDto
import com.aiverse.feature.backup.domain.RemoteMountDto
import com.aiverse.feature.backup.domain.RestoreStats
import com.aiverse.feature.backup.domain.RoleDto
import com.aiverse.feature.backup.domain.SkillBackupMeta
import com.aiverse.feature.backup.domain.TodoItemDto
import com.aiverse.feature.backup.domain.WorkspaceBackupMeta
import com.aiverse.feature.backup.domain.toMetadata
import com.aiverse.feature.credentials.data.repository.FileCredentialRepository
import com.aiverse.feature.plugins.domain.PluginManager
import com.aiverse.feature.plugins.runtime.PluginBackupArchiveService
import java.util.Locale
import com.aiverse.feature.settings.data.local.dao.AIProviderDao
import com.aiverse.feature.settings.data.local.entity.AIProviderEntity
import com.aiverse.feature.settings.data.repository.AppearanceSettingsRepository
import com.aiverse.feature.settings.data.repository.BackgroundSettingsRepository
import com.aiverse.feature.settings.data.repository.CompactionModelSettingsRepository
import com.aiverse.feature.settings.data.repository.AgentSoundSettingsRepository
import com.aiverse.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aiverse.feature.settings.data.repository.GeneralSettingsRepository
import com.aiverse.feature.settings.data.repository.InputBarPrefs
import com.aiverse.feature.settings.data.repository.InputBarSettingsRepository
import com.aiverse.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aiverse.feature.settings.data.repository.LiveNotificationSettingsRepository
import com.aiverse.feature.settings.data.repository.ApprovalNotificationSettingsRepository
import com.aiverse.feature.settings.data.repository.ScreenOnSettingsRepository
import com.aiverse.feature.settings.data.repository.LanguageSettingsRepository
import com.aiverse.feature.settings.data.repository.LogSettingsRepository
import com.aiverse.feature.settings.data.repository.SyncSettingsRepository
import com.aiverse.feature.settings.data.repository.ThemeSettingsRepository
import com.aiverse.feature.settings.data.repository.WelcomeEntriesRepository
import com.aiverse.feature.settings.data.repository.VisionModelSettingsRepository
import com.aiverse.feature.settings.data.repository.OptimizeInputModelSettingsRepository
import com.aiverse.feature.settings.domain.model.WelcomeEntry
import com.aiverse.feature.settings.domain.model.DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS
import com.aiverse.feature.settings.domain.model.WelcomeIconKind
import com.aiverse.feature.workspace.data.local.dao.RemoteConnectionDao
import com.aiverse.feature.workspace.data.local.entity.RemoteConnectionEntity
import com.aiverse.feature.workspace.data.local.entity.RemoteMountEntity
import com.aiverse.feature.workspace.data.repository.WorkspaceRepository
import com.aiverse.feature.workspace.domain.model.RemoteProtocol
import com.aiverse.feature.workspace.domain.model.Workspace
import com.aiverse.feature.workspace.domain.model.WorkspaceType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BackupManagerImpl @Inject constructor(
    @param:ApplicationContext internal val context: Context,
    internal val aiProviderDao: AIProviderDao,
    internal val remoteConnectionDao: RemoteConnectionDao,
    internal val chatSessionDao: ChatSessionDao,
    internal val agentMessageDao: AgentMessageDao,
    internal val todoItemDao: TodoItemDao,
    internal val mcpConfigRepository: McpConfigRepository,
    internal val mcpManager: McpManager,
    internal val permissionRulesRepository: PermissionRulesRepository,
    internal val themeSettingsRepository: ThemeSettingsRepository,
    internal val appearanceSettingsRepository: AppearanceSettingsRepository,
    internal val keepaliveSettingsRepository: KeepaliveSettingsRepository,
    internal val liveNotificationSettingsRepository: LiveNotificationSettingsRepository,
    internal val approvalNotificationSettingsRepository: ApprovalNotificationSettingsRepository,
    internal val screenOnSettingsRepository: ScreenOnSettingsRepository,
    internal val agentSoundSettingsRepository: AgentSoundSettingsRepository,
    internal val generalSettingsRepository: GeneralSettingsRepository,
    internal val logSettingsRepository: LogSettingsRepository,
    internal val visionModelSettingsRepository: VisionModelSettingsRepository,
    internal val compactionModelSettingsRepository: CompactionModelSettingsRepository,
    internal val optimizeInputModelSettingsRepository: OptimizeInputModelSettingsRepository,
    internal val syncSettingsRepository: SyncSettingsRepository,
    internal val workspaceRepository: WorkspaceRepository,
    internal val credentialRepository: FileCredentialRepository,
    internal val memoryRepository: MemoryRepository,
    internal val favoriteRepository: FavoriteRepository,
    internal val skillRepository: SkillRepository,
    internal val agentDefinitionRepository: AgentDefinitionRepository,
    internal val pluginManager: PluginManager,
    internal val pluginArchive: PluginBackupArchiveService,
    internal val welcomeEntriesRepository: WelcomeEntriesRepository,
    internal val roleDao: RoleDao,
    internal val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    internal val languageSettingsRepository: LanguageSettingsRepository,
    internal val inputBarSettingsRepository: InputBarSettingsRepository,
    internal val backgroundSettingsRepository: BackgroundSettingsRepository,
    internal val containerInstaller: ContainerInstaller
) : BackupManager {

    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    internal fun currentSchemaVersion(): Int = AgentDatabase.SCHEMA_VERSION

    internal fun appVersionName(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    override suspend fun export(
        password: CharArray?,
        options: BackupOptions,
        output: OutputStream,
        pluginIds: Set<String>
    ) {
        withContext(Dispatchers.IO) {
            val pw = password?.takeIf { it.isNotEmpty() }
            val sections = pluginArchive.prepareExport(pluginIds)
            try {
                if (pw == null) {
                    writeTarGz(output, options, sections)
                    return@withContext
                }
                val temp = createTempFile()
                try {
                    FileOutputStream(temp).buffered().use { writeTarGz(it, options, sections) }
                    FileInputStream(temp).buffered().use { input ->
                        BackupCrypto.encryptStream(input, output, pw)
                    }
                } finally {
                    temp.delete()
                }
            } finally {
                pluginArchive.cleanupExport(sections)
            }
        }
    }

    override suspend fun prepareImport(input: InputStream, password: CharArray?): File = withContext(Dispatchers.IO) {
        val temp = createTempFile()
        try {
            FileOutputStream(temp).buffered().use { output ->
                val source = input.buffered()
                val pw = password?.takeIf { it.isNotEmpty() }
                if (pw == null) source.copyTo(output) else BackupCrypto.decryptStream(source, output, pw)
            }
            temp
        } catch (e: Throwable) {
            temp.delete()
            throw e
        }
    }

    override suspend fun exportSession(sessionId: String, output: OutputStream) {
        withContext(Dispatchers.IO) {
            val session = chatSessionDao.getById(sessionId) ?: error("Session not found: $sessionId")
            val temp = createTempFile()
            try {
                FileOutputStream(temp).use { fos ->
                    GzipCompressorOutputStream(fos).use { gz ->
                        TarArchiveOutputStream(gz).use { tar ->
                            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU)
                            writeMetadataEntry(tar, BackupMetadata(
                                schemaVersion = currentSchemaVersion(),
                                appVersion = appVersionName(),
                                createdAt = System.currentTimeMillis()
                            ))
                            writeJsonlFileEntry(tar, FILE_SESSIONS) { writer ->
                                writer.writeLine(json.encodeToString(ChatSessionDto.serializer(), session.toDto()))
                            }
                            writeJsonlFileEntry(tar, FILE_MESSAGES) { writer ->
                                var lastTs = 0L
                                var lastId = ""
                                while (true) {
                                    val batch = agentMessageDao.getPageBySessionAfter(sessionId, lastTs, lastId, PAGE_SIZE)
                                    if (batch.isEmpty()) break
                                    batch.forEach { writer.writeLine(json.encodeToString(AgentMessageDto.serializer(), it.toDto())) }
                                    lastTs = batch.last().timestamp
                                    lastId = batch.last().id
                                }
                            }
                            writeJsonlFileEntry(tar, FILE_TODOS) { writer ->
                                var lastTs = 0L
                                var lastId = ""
                                while (true) {
                                    val batch = todoItemDao.getBySessionPageAfter(sessionId, lastTs, lastId, PAGE_SIZE)
                                    if (batch.isEmpty()) break
                                    batch.forEach { writer.writeLine(json.encodeToString(TodoItemDto.serializer(), it.toDto())) }
                                    lastTs = batch.last().createdAt
                                    lastId = batch.last().id
                                }
                            }
                        }
                    }
                }
                FileInputStream(temp).use { it.copyTo(output) }
            } finally {
                temp.delete()
            }
        }
    }

    override suspend fun import(
        input: InputStream,
        password: CharArray?,
        selectedWorkspaces: Set<String>?
    ): Result<RestoreStats> {
        val pw = password?.takeIf { it.isNotEmpty() }
        return withContext(Dispatchers.IO) {
            FileLogger.i(TAG, "导入备份开始（${if (pw != null) "加密" else "明文"}${if (selectedWorkspaces != null) "，勾选工作区=${selectedWorkspaces.size}个" else "，全量"}）")
            runCatching {
                openTar(input, pw).use { source ->
                    restoreFromTar(source.tar, selectedWorkspaces)
                }
            }
            .onSuccess { FileLogger.i(TAG, "导入备份完成：$it") }
            .onFailure { FileLogger.e(TAG, "导入备份失败", it) }
            .recoverCatching { e -> mapImportError(e, pw) }
        }
    }

    override suspend fun previewImport(input: InputStream, password: CharArray?): Result<ImportPreview> {
        val pw = password?.takeIf { it.isNotEmpty() }
        return withContext(Dispatchers.IO) {
            FileLogger.i(TAG, "导入预览开始（${if (pw != null) "加密" else "明文"}）")
            runCatching {
                openTar(input, pw).use { source ->
                    val tar = source.tar
                    var workspaces: List<WorkspaceBackupMeta> = emptyList()
                    var entry = tar.nextEntry
                    while (entry != null) {
                        if (entry.name == FILE_METADATA) {
                            val plain = tar.readBytes()
                            val metadata = json.decodeFromString(BackupMetadata.serializer(), String(plain, Charsets.UTF_8))
                            checkVersion(metadata.schemaVersion)
                            workspaces = metadata.workspaces
                            // 导出时 metadata.json 为首个条目，读到即可停，避免遍历大段 jsonl
                            break
                        }
                        entry = tar.nextEntry
                    }
                    ImportPreview(workspaces)
                }
            }
            .onSuccess { FileLogger.i(TAG, "导入预览完成：${it.workspaces.size} 个工作区") }
            .onFailure { FileLogger.e(TAG, "导入预览失败", it) }
            .recoverCatching { e -> mapImportError(e, pw) }
        }
    }

    /** 把导入异常映射为用户可读的 IllegalArgumentException（解密异常原样抛出）。 */
    internal fun mapImportError(e: Throwable, pw: CharArray?): Nothing {
        when (e) {
            is BackupDecryptionException -> throw e
            is IllegalStateException -> throw e
            else -> throw IllegalArgumentException(
                if (pw != null) {
                    context.getString(R.string.backup_import_corrupted_or_wrong_password)
                } else {
                    context.getString(R.string.backup_import_not_aicode_backup)
                },
                e
            )
        }
    }


    // ── 导出辅助 ──────────────────────────────────────────────







    // ── 供应商自定义面板脚本备份 ──────────────────────────────

    /** 本地 `~/.aiverse/scripts` 目录；本地容器内由 proot 绑定到宿主机 filesDir/aiverse/scripts。 */
    internal val providerScriptsDir: File
        get() = File(containerInstaller.aiverseDir, "scripts")




    // ── 工作区文件备份 ──────────────────────────────────────────




    // ── 技能备份 ─────────────────────────────────────────────



    // ── 脚本插件备份 ─────────────────────────────────────────



    /** DataStore 文件目录：`filesDir/datastore`。 */
    internal val datastoreDir: File
        get() = File(context.filesDir, "datastore")

    /** SharedPreferences 目录：与 filesDir 同级的 `shared_prefs`。 */
    internal val sharedPrefsDir: File
        get() = File(context.filesDir.parentFile, "shared_prefs")

    /** 插件自带的数据目录：`filesDir/aiverse/plugins/data`。 */
    internal val pluginDataDir: File
        get() = File(File(context.filesDir, "aiverse"), "plugins/data")



    // ── 自定义提示词备份（prompts.custom 整目录） ─────────────────

    internal val promptsCustomDir: File
        get() = File(containerInstaller.aiverseDir, "prompts.custom")



    // ── 媒体文件备份（快捷入口图标 + 聊天背景图） ──────────────────



    internal val welcomeIconsDir: File
        get() = File(context.filesDir, WELCOME_ICON_DIR)

    internal val backgroundsDir: File
        get() = File(context.filesDir, BACKGROUND_DIR)





    // ── 导入辅助 ──────────────────────────────────────────────



    /** 逐行解析 jsonl 条目，每 [PAGE_SIZE] 条回调一次批量插入；返回该文件的总条数。 */
    /** 逐行恢复的结果：成功写入多少条、因格式异常跳过多少条。 */
    internal data class JsonlRestore(val inserted: Int, val skipped: Int)




















    // ── Entity ↔ DTO 转换 ──────────────────────────────────────

    internal fun AIProviderEntity.toDto() = ProviderDto(
        id = id,
        name = name,
        type = type,
        apiKey = KeystoreCipher.decryptString(apiKey),
        baseUrl = baseUrl,
        defaultModel = defaultModel,
        models = models,
        selectedModel = selectedModel,
        isEnabled = isEnabled,
        useFullUrl = useFullUrl,
        useResponseApi = useResponseApi,
        useResponseWebSocket = useResponseWebSocket,
        anthropicCacheBreakpoints = anthropicCacheBreakpoints,
        openaiChatCacheKey = openaiChatCacheKey,
        dashboardScriptPath = dashboardScriptPath,
        dashboardRefreshInterval = dashboardRefreshInterval,
        sortOrder = sortOrder,
        pinned = pinned,
        multiKeyEnabled = multiKeyEnabled,
        apiKeys = KeystoreCipher.decryptString(apiKeys),
        keyRotationStrategy = keyRotationStrategy,
        keyFailoverThreshold = keyFailoverThreshold,
        keyCooldownMinutes = keyCooldownMinutes,
        scriptParams = KeystoreCipher.decryptString(scriptParams),
        keySwitchStatusCodes = keySwitchStatusCodes,
        maxConcurrentRequests = maxConcurrentRequests,
        subscriptionAccessToken = KeystoreCipher.decryptString(subscriptionAccessToken),
        subscriptionRefreshToken = KeystoreCipher.decryptString(subscriptionRefreshToken),
        subscriptionExpiresAt = subscriptionExpiresAt,
        subscriptionAccountId = subscriptionAccountId,
        subscriptionEmail = subscriptionEmail,
        subscriptionPlan = subscriptionPlan
    )

    internal fun ProviderDto.toEntity() = AIProviderEntity(
        id = id,
        name = name,
        type = type,
        apiKey = KeystoreCipher.encryptString(apiKey),
        baseUrl = baseUrl,
        defaultModel = defaultModel,
        models = models,
        selectedModel = selectedModel,
        isEnabled = isEnabled,
        useFullUrl = useFullUrl,
        useResponseApi = useResponseApi,
        useResponseWebSocket = useResponseWebSocket,
        anthropicCacheBreakpoints = anthropicCacheBreakpoints ?: true,
        openaiChatCacheKey = openaiChatCacheKey ?: false,
        dashboardScriptPath = dashboardScriptPath ?: "",
        dashboardRefreshInterval = dashboardRefreshInterval ?: 5,
        sortOrder = sortOrder ?: 0,
        pinned = pinned ?: false,
        multiKeyEnabled = multiKeyEnabled ?: false,
        apiKeys = KeystoreCipher.encryptString(apiKeys ?: ""),
        keyRotationStrategy = keyRotationStrategy ?: "SEQUENTIAL",
        keyFailoverThreshold = keyFailoverThreshold ?: 2,
        keyCooldownMinutes = keyCooldownMinutes ?: 5,
        scriptParams = KeystoreCipher.encryptString(scriptParams ?: ""),
        keySwitchStatusCodes = keySwitchStatusCodes ?: "",
        maxConcurrentRequests = (maxConcurrentRequests ?: DEFAULT_PROVIDER_MAX_CONCURRENT_REQUESTS)
            .coerceAtLeast(0),
        subscriptionAccessToken = KeystoreCipher.encryptString(subscriptionAccessToken ?: ""),
        subscriptionRefreshToken = KeystoreCipher.encryptString(subscriptionRefreshToken ?: ""),
        subscriptionExpiresAt = subscriptionExpiresAt ?: 0L,
        subscriptionAccountId = subscriptionAccountId ?: "",
        subscriptionEmail = subscriptionEmail ?: "",
        subscriptionPlan = subscriptionPlan ?: ""
    )

    internal fun RemoteConnectionEntity.toDto() = RemoteConnectionDto(
        id, name, protocol.name, host, port, username, authType,
        KeystoreCipher.decryptString(authData), passphrase?.let { KeystoreCipher.decryptString(it) },
        sortOrder
    )

    /** 旧备份可能含已移除的协议（本地通道），此类记录跳过不恢复。 */
    internal fun RemoteConnectionDto.toEntity(): RemoteConnectionEntity? {
        val parsed = runCatching { RemoteProtocol.valueOf(protocol) }.getOrNull() ?: return null
        return RemoteConnectionEntity(
            id, name, parsed, host, port, username, authType,
            if (authType.equals("PASSWORD", ignoreCase = true)) KeystoreCipher.encryptString(authData) else authData,
            passphrase?.let { KeystoreCipher.encryptString(it) },
            sortOrder = sortOrder ?: 0
        )
    }

    internal fun RemoteMountEntity.toDto() = RemoteMountDto(id, connectionId, remotePath, localMountPath, isActive, autoConnect)
    internal fun RemoteMountDto.toEntity() = RemoteMountEntity(id, connectionId, remotePath, localMountPath, isActive, autoConnect)

    internal fun ChatSessionEntity.toDto() = ChatSessionDto(
        id = id, title = title, createdAt = createdAt, updatedAt = updatedAt, workspacePath = workspacePath,
        mode = mode, modeBeforePlan = modeBeforePlan, reasoningEffort = reasoningEffort, serviceTier = serviceTier, providerId = providerId,
        model = model, isPinned = isPinned, parentId = parentId, subagentType = subagentType,
        lastInputTokens = lastInputTokens, roleId = roleId
    )

    internal fun ChatSessionDto.toEntity() = ChatSessionEntity(
        id = id, title = title, createdAt = createdAt, updatedAt = updatedAt, workspacePath = workspacePath,
        mode = mode, modeBeforePlan = modeBeforePlan, reasoningEffort = reasoningEffort, serviceTier = serviceTier, providerId = providerId,
        model = model, isPinned = isPinned, parentId = parentId, subagentType = subagentType,
        lastInputTokens = lastInputTokens, roleId = roleId
    )

    internal fun RoleEntity.toDto() = RoleDto(
        id = id, name = name, description = description, identityPrompt = identityPrompt, tags = tags,
        avatarKind = avatarKind, avatarValue = avatarValue, enabled = enabled, isBuiltin = isBuiltin,
        sortOrder = sortOrder, createdAt = createdAt, updatedAt = updatedAt, workspaceId = workspaceId
    )

    internal fun RoleDto.toEntity() = RoleEntity(
        id = id, name = name, description = description, identityPrompt = identityPrompt, tags = tags,
        avatarKind = avatarKind, avatarValue = avatarValue, enabled = enabled, isBuiltin = isBuiltin,
        sortOrder = sortOrder, createdAt = createdAt, updatedAt = updatedAt, workspaceId = workspaceId
    )

    internal fun AgentMessageEntity.toDto() = AgentMessageDto(
        id = id,
        sessionId = sessionId,
        role = role,
        content = content,
        timestamp = timestamp,
        toolCallsJson = toolCallsJson,
        toolCallId = toolCallId,
        toolName = toolName,
        toolArgs = toolArgs,
        isError = isError,
        reasoning = reasoning,
        signature = signature,
        attachmentsJson = attachmentsJson,
        isCompacted = isCompacted,
        isContextSummary = isContextSummary,
        isCompactionMarker = isCompactionMarker,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        cachedInputTokens = cachedInputTokens,
        thinkingBlocksJson = thinkingBlocksJson,
        isContextExcluded = isContextExcluded,
        compactedBySummaryId = compactedBySummaryId,
        ttfbMillis = ttfbMillis,
        generationMillis = generationMillis,
        isPinned = isPinned,
        metaJson = metaJson
    )

    internal fun AgentMessageDto.toEntity(): AgentMessageEntity {
        val summary = isContextSummary || (role == "ASSISTANT" && content.startsWith(
            com.aiverse.feature.agent.domain.model.CONTEXT_SUMMARY_LEGACY_PREFIX
        ))
        val excluded = isContextExcluded || (
            isCompacted && !summary && !isCompactionMarker && role == "ASSISTANT" &&
                toolCallsJson == null && compactedBySummaryId == null && isLegacyUsageTable(content)
        )
        return AgentMessageEntity(
            id, sessionId, role, content, timestamp, toolCallsJson, toolCallId, toolName, toolArgs,
            isError, reasoning, signature, attachmentsJson, isCompacted && !excluded, summary, isCompactionMarker,
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            cachedInputTokens = cachedInputTokens,
            thinkingBlocksJson = thinkingBlocksJson,
            isContextExcluded = excluded,
            compactedBySummaryId = if (excluded) null else compactedBySummaryId,
            ttfbMillis = ttfbMillis,
            generationMillis = generationMillis,
            isPinned = isPinned,
            metaJson = metaJson
        )
    }


    internal fun TodoItemEntity.toDto() = TodoItemDto(id, sessionId, subject, description, status, priority, order, createdAt, updatedAt)
    internal fun TodoItemDto.toEntity() = TodoItemEntity(id, sessionId, subject, description, status, priority, order, createdAt, updatedAt)

    internal fun FavoriteItem.toDto() = FavoriteItemDto(id, content, sessionTitle, createdAt)
    internal fun FavoriteItemDto.toEntity() = FavoriteItem(id, content, sessionTitle, createdAt)

    internal companion object {
        const val TAG = "BackupManager"
        const val PAGE_SIZE = 500
        const val FILE_METADATA = "metadata.json"
        const val FILE_SESSIONS = "chatSessions.jsonl"
        const val FILE_MESSAGES = "messages.jsonl"
        const val FILE_TODOS = "todoItems.jsonl"
        const val FILE_LEGACY_SNAPSHOT = "snapshot.json"
        const val FILE_ROLES = "roles.jsonl"
        const val WORKSPACE_PREFIX = "workspaces/"
        const val SKILL_PREFIX = "skills/"
        const val AGENT_PREFIX = "agents/"
        const val PLUGIN_PREFIX = "plugins/"
        const val PLUGIN_FILE_PREFIX = "plugin-files/"
        const val MAX_PLUGIN_FILE_BYTES = 8L * 1024 * 1024
        const val MAX_PLUGIN_TOTAL_BYTES = 64L * 1024 * 1024
        const val CUSTOM_PROMPT_PREFIX = "customPrompts/"
        const val MEDIA_PREFIX = "media/"
        /** 供应商自定义面板引用的本地脚本，按 `~/.aiverse/scripts` 下的相对路径入包。 */
        const val PROVIDER_SCRIPT_PREFIX = "providerScripts/"
        const val FILE_GIT_CREDENTIALS = "credentials/git-credentials"
        /** 本地设置文件：DataStore / SharedPreferences / 插件注册表 / 插件数据，整体入包。 */
        const val SETTINGS_PREFIX = "settings/"
        const val SETTINGS_DATASTORE_PREFIX = "settings/datastore/"
        const val SETTINGS_SHARED_PREFS_PREFIX = "settings/shared_prefs/"
        const val SETTINGS_PLUGIN_REGISTRY = "settings/plugin-registry.json"
        const val SETTINGS_PLUGIN_DATA_PREFIX = "settings/plugin-data/"
        /** 插件注册表文件名（与 PluginManager 中的 REGISTRY_FILE 保持一致）。 */
        const val PLUGIN_REGISTRY_FILE = "plugin-registry.json"
        const val WELCOME_ICON_DIR = "welcome_icons"
        const val BACKGROUND_DIR = "backgrounds"
    }
}

/** 带内部缓冲的 jsonl 写入器：行缓冲满 64KB 时刷入 tar 流，避免逐行写系统调用。 */
internal class JsonlWriter(internal val out: OutputStream) {
    internal val buffer = ByteArrayOutputStream(64 * 1024)

    fun writeLine(line: String) {
        buffer.write(line.toByteArray(Charsets.UTF_8))
        buffer.write('\n'.code)
        if (buffer.size() >= 64 * 1024) flush()
    }

    fun flush() {
        buffer.writeTo(out)
        buffer.reset()
    }
}

/** 打开的 tar 流封装：加密导入时附带解密用的临时文件，关闭时一并清理。 */
internal class TarSource(
    val tar: TarArchiveInputStream,
    internal val temp: File?
) : AutoCloseable {
    override fun close() {
        runCatching { tar.close() }
        temp?.delete()
    }
}
