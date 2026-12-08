package com.aiverse.feature.git.domain.tool

import com.aiverse.feature.agent.domain.tool.AgentTool
import com.aiverse.feature.agent.domain.tool.ParameterType
import com.aiverse.feature.agent.domain.tool.ToolCapability
import com.aiverse.feature.agent.domain.tool.ToolParameter
import com.aiverse.feature.agent.domain.tool.ToolPermissionPolicy
import com.aiverse.feature.agent.domain.tool.ToolResult
import com.aiverse.feature.git.domain.GitRepository
import com.aiverse.feature.workspace.domain.WorkspacePathMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import javax.inject.Inject

/**
 * 列出工作区里的 git 仓库，或切换当前仓库。
 *
 * 存在理由：issue / PR 工具按「当前仓库」的 remote 定位平台与仓库，而该路径只存在内存里、
 * 仅由 Git 页写入（`GitRepository.setRepoPath`），冷启动后为空时这些工具一律报 remote 不可用，
 * 用户只能离开对话去 Git 页手动刷新。本工具把「看有哪些仓库」与「切换」交给模型调用。
 *
 * 路径口径：对外一律是 AI 侧容器路径（`~/workspace/...`）。`GitRepository` 内部用的是宿主路径
 * （本地模式下 PRoot 把宿主工作区 bind 到 `/root/workspace`，见 `LinuxContainerEngine`），
 * 出入都过 [WorkspacePathMapper]，与 `readFile` / `Bash` 看到的路径保持一致。
 *
 * 切换改的是全局仓库指针（影响后续所有 git 与 issue / PR 工具），有效期内 Git 页不会实时刷新
 * （手机端重进或手动刷新、平板右栏切回聊天页时才对齐）；重启后回到默认选中。
 */
class GitRepoTool @Inject constructor(
    private val repository: GitRepository,
    private val pathMapper: WorkspacePathMapper
) : AgentTool() {
    override val name = "gitRepo"
    override val description =
        "列出工作区里的 git 仓库，或切换当前仓库。issue / PR 工具报「当前目录不是 git 仓库」或 remote 不可用时，" +
            "先 list 看有哪些仓库，再按 path 切到目标仓库；路径用容器口径（如 ~/workspace/AiVerse）。" +
            "切换只改内存状态，重启后回到默认。"
    override val permissionPolicy = ToolPermissionPolicy.AUTO_APPROVE
    override val capabilities = setOf(ToolCapability.READ_WORKSPACE, ToolCapability.MODIFY_SESSION_STATE)

    override val parameters = mapOf(
        "action" to ToolParameter(
            name = "action",
            type = ParameterType.STRING,
            description = "list=列出可用仓库与当前选中；switch=切换当前仓库",
            required = true,
            enum = listOf("list", "switch")
        ),
        "path" to ToolParameter(
            name = "path",
            type = ParameterType.STRING,
            description = "switch 时必填：仓库路径，取 list 返回的 path（如 ~/workspace/AiVerse）",
            required = false
        )
    )

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        val action = (args["action"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return try {
            when (action) {
                "list" -> listRepos()
                "switch" -> switchRepo((args["path"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                else -> ToolResult.Error("action 只支持 list / switch，收到：$action", "GIT_REPO_BAD_ACTION")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.Error(e.message?.takeIf { it.isNotBlank() } ?: "git 仓库操作失败", "GIT_REPO_ERROR")
        }
    }

    private suspend fun listRepos(): ToolResult {
        repository.notReadyHint()?.let { return ToolResult.Error(it, "GIT_REPO_UNAVAILABLE") }
        val current = repository.currentRepoPath
        // 切过工作区但没刷新 Git 页时 currentRepoPath 可能还是旧工作区的宿主路径，映射后不在范围内就不回显
        val currentContainer = current?.let { pathMapper.toContainerPath(it) }?.takeIf { isWithinWorkspacePath(it) }
        // discoverRepos 逐个跑 git rev-parse 是串行的，这里只把 remote 读取改成并发
        val items = coroutineScope {
            repository.discoverRepos().map { host ->
                async {
                    JsonObject(
                        mapOf(
                            "path" to JsonPrimitive(pathMapper.toContainerPath(host)),
                            "remote" to JsonPrimitive(remoteText(host)),
                            "current" to JsonPrimitive(host == current)
                        )
                    )
                }
            }.map { it.await() }
        }
        return ToolResult.Success(
            JsonObject(
                mapOf(
                    "workspaceRoot" to JsonPrimitive(pathMapper.toContainerPath(repository.workspaceRoot())),
                    "current" to (currentContainer?.let { JsonPrimitive(it) } ?: JsonNull),
                    "repos" to JsonArray(items)
                )
            )
        )
    }

    private suspend fun switchRepo(rawPath: String): ToolResult {
        repository.notReadyHint()?.let { return ToolResult.Error(it, "GIT_REPO_UNAVAILABLE") }
        if (rawPath.isBlank()) {
            return ToolResult.Error(
                "switch 需要 path，取值见 list 返回的 repos[].path",
                "GIT_REPO_MISSING_PATH"
            )
        }
        // 过映射拿宿主路径：本地模式下 PRoot 把宿主工作区 bind 到 /root/workspace，git 命令只能用宿主路径作 cwd
        val hostPath = pathMapper.toHostFile(rawPath).absolutePath
        val containerPath = pathMapper.toContainerPath(hostPath)
        if (!isWithinWorkspacePath(containerPath)) {
            return ToolResult.Error(
                "路径不在当前工作区内：$rawPath（工作区 ${pathMapper.toContainerPath(repository.workspaceRoot())}）",
                "GIT_REPO_OUT_OF_WORKSPACE"
            )
        }
        // 只接受发现列表里的条目：仓库内子目录、嵌套仓库都不会被选中，
        // 否则 currentRepoPath 会变成子目录，Git 页刷新时按发现列表把它复位，切换被静默撤销。
        // 两侧都过 File.absolutePath 归一，避免工作区根带尾斜杠时字符串失配
        val target = repository.discoverRepos().firstOrNull { File(it).absolutePath == hostPath }
            ?: return ToolResult.Error("不是可切换的仓库：$rawPath，请用 list 返回的 path", "GIT_REPO_NOT_FOUND")
        repository.setRepoPath(target)
        return ToolResult.Success(
            JsonObject(
                mapOf(
                    "current" to JsonPrimitive(containerPath),
                    "remote" to JsonPrimitive(remoteText(target))
                )
            )
        )
    }

    /** remote 原文：本地目录或 `file://` 形式也过一遍容器口径映射，打码后再交给模型。 */
    private suspend fun remoteText(hostPath: String): String {
        val remote = repository.remoteUrlAt(hostPath)
        val mapped = if (remote.startsWith("/")) pathMapper.toContainerPath(remote) else remote
        return maskUserInfo(mapped)
    }
}

/** 容器口径路径是否落在工作区内（工作区根为 `~/workspace`，与文件工具、`Bash` 一致）。 */
internal fun isWithinWorkspacePath(containerPath: String): Boolean {
    val root = WorkspacePathMapper.CONTAINER_ROOT
    return containerPath == root || containerPath.startsWith("$root/")
}

/** 打码 remote URL 里的 userinfo（`https://user:token@host/...`），凭据不进入工具结果。 */
internal fun maskUserInfo(url: String): String {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd < 0) return url
    val at = url.indexOf('@', schemeEnd + 3)
    if (at < 0) return url
    // @ 落在首个 / 之后说明它是路径里的字符，不是 userinfo 分隔符
    val slash = url.indexOf('/', schemeEnd + 3)
    if (slash in 0 until at) return url
    return url.substring(0, schemeEnd + 3) + "***" + url.substring(at)
}