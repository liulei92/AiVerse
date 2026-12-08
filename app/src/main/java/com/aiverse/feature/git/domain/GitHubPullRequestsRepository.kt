package com.aiverse.feature.git.domain

import com.aiverse.feature.credentials.domain.repository.CredentialRepository
import com.aiverse.feature.git.domain.model.GitHubCheckRun
import com.aiverse.feature.git.domain.model.GitHubCheckSummary
import com.aiverse.feature.git.domain.model.GitHubCommitDetail
import com.aiverse.feature.git.domain.model.GitHubMergeResult
import com.aiverse.feature.git.domain.model.GitHubPullRequest
import com.aiverse.feature.git.domain.model.GitHubPullRequestCommit
import com.aiverse.feature.git.domain.model.GitHubPullRequestFile
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/** Pull Request 请求失败（网络、HTTP 状态码、解析、目标不合法）。 */
class GitHubPullRequestsException(message: String) : Exception(message)

/**
 * 当前仓库的 Pull Request 读写，覆盖 GitHub / Gitee / GitCode（含 atomgit.com）。
 *
 * 三家的接口路径同形（`/pulls`、`/pulls/{n}/files`、`/pulls/{n}/merge` …），差异集中在
 * JSON 字段（见 [parsePullRequest]）、鉴权方式（GitHub 用 Bearer，另两家用 access_token）与
 * CI：只有 GitHub 有 check-runs / commit status，Gitee / GitCode 的 [getChecks] 直接返回空汇总，
 * 调用方据此隐藏 CI 相关 UI。
 *
 * 目标解析与 HTTP 执行复用 issue 侧的 [resolveIssueTarget] / [executeIssueRequest]：
 * 非受支持平台 remote 或缺 token 时返回 [Result.failure]，由 UI 展示对应提示态。
 */
@Singleton
class GitHubPullRequestsRepository @Inject constructor(
    private val client: OkHttpClient,
    private val credentialRepository: CredentialRepository,
    private val gitRepository: GitRepository
) {
    private companion object {
        const val PER_PAGE = 100
        /** CI 检查摘要截断长度：避免把整段日志塞进列表/工具结果。 */
        const val MAX_SUMMARY_CHARS = 300
        /** 按 SHA 取文件内容时的字节上限：超过则降级为「文件过大」，不拉全量文本。 */
        const val MAX_RAW_FILE_BYTES = 2L * 1024 * 1024
        val VALID_STATES = setOf("open", "closed", "all")
    }

    private val gson = Gson()

    /** 当前仓库的 PR 列表。[state] 取 open / closed / all，非法值按 open 处理。 */
    suspend fun listPullRequests(state: String = "open"): Result<List<GitHubPullRequest>> =
        runCatchingIo {
            val target = resolveTarget()
            val normalized = state.takeIf { it in VALID_STATES } ?: "open"
            val body = execute(target, "/pulls?state=$normalized&per_page=$PER_PAGE")
            parsePullRequests(jsonArray(body), target)
        }

    /** 单条 PR 详情。 */
    suspend fun getPullRequest(number: Long): Result<GitHubPullRequest> = runCatchingIo {
        val target = resolveTarget()
        parsePullRequest(jsonObject(execute(target, "/pulls/$number")), target)
    }

    /**
     * 某提交的 CI 汇总：优先读 check-runs；没有 check-runs 时回退旧版 commit status。
     * [sha] 取 PR 的 head.sha。
     *
     * Gitee / GitCode 没有等价的检查接口（也没有 GitHub Actions），直接返回空汇总，
     * 由调用方按「没有 CI 数据」处理，不再发无效请求。
     */
    suspend fun getChecks(sha: String): Result<GitHubCheckSummary> =
        withContext(Dispatchers.IO) {
            try {
                if (sha.isBlank()) return@withContext Result.success(GitHubCheckSummary.EMPTY)
                val target = resolveTarget()
                if (target.platform != IssuePlatform.GITHUB) {
                    return@withContext Result.success(GitHubCheckSummary.EMPTY)
                }
                val repoBase = target.repoBase
                val runsBody = execute(target, rawUrl = "$repoBase/commits/$sha/check-runs?per_page=$PER_PAGE")
                val runsResponse = gson.fromJson(runsBody, CheckRunsResponse::class.java)
                    ?: CheckRunsResponse()
                val runs = runsResponse.checkRuns.map { dto ->
                    GitHubCheckRun(
                        name = dto.name.ifBlank { dto.output?.title ?: "" },
                        status = dto.status,
                        conclusion = dto.conclusion,
                        htmlUrl = dto.htmlUrl,
                        summary = listOfNotNull(dto.output?.title, dto.output?.summary)
                            .filter { it.isNotBlank() }
                            .joinToString("\n")
                            .take(MAX_SUMMARY_CHARS)
                            .takeIf { it.isNotBlank() }
                    )
                }
                if (runs.isNotEmpty()) {
                    return@withContext Result.success(summarize(runs))
                }

                val statusBody = execute(target, rawUrl = "$repoBase/commits/$sha/status")
                val statusResponse = gson.fromJson(statusBody, CombinedStatusResponse::class.java)
                    ?: CombinedStatusResponse()
                val converted = statusResponse.statuses.map { status ->
                    when (status.state) {
                        "success" -> GitHubCheckRun(
                            name = status.context,
                            status = "completed",
                            conclusion = "success",
                            htmlUrl = status.targetUrl,
                            summary = status.description
                        )
                        "failure", "error" -> GitHubCheckRun(
                            name = status.context,
                            status = "completed",
                            conclusion = "failure",
                            htmlUrl = status.targetUrl,
                            summary = status.description
                        )
                        "neutral" -> GitHubCheckRun(
                            name = status.context,
                            status = "completed",
                            conclusion = "success",
                            htmlUrl = status.targetUrl,
                            summary = status.description
                        )
                        else -> GitHubCheckRun(
                            name = status.context,
                            status = "pending",
                            conclusion = null,
                            htmlUrl = status.targetUrl,
                            summary = status.description
                        )
                    }
                }
                Result.success(
                    if (converted.isEmpty()) GitHubCheckSummary.EMPTY
                    else summarize(converted, statusResponse.state.takeIf { it.isNotBlank() })
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /** 创建 PR。head 为源分支（同仓库可直接写分支名，fork 用 owner:branch），base 为目标分支。 */
    suspend fun createPullRequest(
        title: String,
        head: String,
        base: String,
        body: String? = null,
        draft: Boolean = false
    ): Result<GitHubPullRequest> = runCatchingIo {
        if (title.isBlank()) throw GitHubPullRequestsException("title is blank")
        if (head.isBlank() || base.isBlank()) throw GitHubPullRequestsException("head/base is blank")
        if (head == base) throw GitHubPullRequestsException("head and base are the same")
        val target = resolveTarget()
        val payload = HashMap<String, Any>()
        payload["title"] = title
        payload["head"] = head
        payload["base"] = base
        if (!body.isNullOrBlank()) payload["body"] = body
        // draft 是 GitHub 独有字段，Gitee / GitCode 传了会被拒，按平台筛选。
        if (draft && target.platform == IssuePlatform.GITHUB) payload["draft"] = true
        val response = execute(target, "/pulls", method = "POST", jsonBody = gson.toJson(payload))
        parsePullRequest(jsonObject(response), target)
    }

    /** 关闭（state=closed）或重开（state=open）PR。 */
    suspend fun setPullRequestState(number: Long, state: String): Result<GitHubPullRequest> =
        runCatchingIo {
            if (number <= 0) throw GitHubPullRequestsException("invalid pull request number")
            val normalized = state.takeIf { it in setOf("open", "closed") }
                ?: throw GitHubPullRequestsException("invalid pull request state")
            val target = resolveTarget()
            val response = execute(
                target,
                "/pulls/$number",
                method = "PATCH",
                jsonBody = gson.toJson(mapOf("state" to normalized))
            )
            parsePullRequest(jsonObject(response), target)
        }

    /** 关闭 PR。 */
    suspend fun closePullRequest(number: Long): Result<GitHubPullRequest> =
        setPullRequestState(number, "closed")

    /** 重开 PR。 */
    suspend fun reopenPullRequest(number: Long): Result<GitHubPullRequest> =
        setPullRequestState(number, "open")

    /**
     * 合并 PR。[method] 取 merge / squash / rebase，非法值按 merge。
     * 三家接口都是 `PUT /pulls/{n}/merge`，合并方式字段名一致。
     */
    suspend fun mergePullRequest(number: Long, method: String = "merge"): Result<GitHubMergeResult> =
        runCatchingIo {
            if (number <= 0) throw GitHubPullRequestsException("invalid pull request number")
            val normalized = method.takeIf { it in setOf("merge", "squash", "rebase") } ?: "merge"
            val target = resolveTarget()
            val response = execute(
                target,
                "/pulls/$number/merge",
                method = "PUT",
                jsonBody = gson.toJson(mapOf("merge_method" to normalized))
            )
            gson.fromJson(response, GitHubMergeResult::class.java) ?: GitHubMergeResult()
        }

    /** PR 的提交记录（最多 100 条）。 */
    suspend fun listPullRequestCommits(number: Long): Result<List<GitHubPullRequestCommit>> =
        runCatchingIo {
            if (number <= 0) throw GitHubPullRequestsException("invalid pull request number")
            val target = resolveTarget()
            val body = execute(target, "/pulls/$number/commits?per_page=$PER_PAGE")
            parsePullRequestCommits(jsonArray(body))
        }

    /** PR 变更的文件列表（最多 100 条，不含 patch 正文）。 */
    suspend fun listPullRequestFiles(number: Long): Result<List<GitHubPullRequestFile>> =
        runCatchingIo {
            if (number <= 0) throw GitHubPullRequestsException("invalid pull request number")
            val target = resolveTarget()
            val body = execute(target, "/pulls/$number/files?per_page=$PER_PAGE")
            parsePullRequestFiles(jsonArray(body))
        }

    /**
     * 单个提交的完整详情（含每个文件的 patch 正文），供 PR 提交区点开提交后看改动文件与逐行 diff。
     * [sha] 取 PR 提交列表里的提交 sha。
     */
    suspend fun getCommit(sha: String): Result<GitHubCommitDetail> = runCatchingIo {
        if (sha.isBlank()) throw GitHubPullRequestsException("invalid commit sha")
        val target = resolveTarget()
        parseCommitDetail(jsonObject(execute(target, "/commits/$sha")))
    }

    /**
     * 取某 SHA 下某文件路径的原始文本内容，作为 PR 文件 diff 的 contentProvider。
     *
     * GitHub：contents API + `Accept: application/vnd.github.raw` 直接拿原始文本。
     * Gitee / GitCode：contents API 只回 base64 的 JSON，取 `content` 解码。
     * 文件在该 SHA 下不存在（404）时返回空串，供 computeDiff 按全新增/全删除呈现；
     * 超过 [MAX_RAW_FILE_BYTES] 抛 [GitOutputTooLargeException]，走「文件过大」降级。
     */
    suspend fun fetchFileContentAt(sha: String, path: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                if (sha.isBlank() || path.isBlank()) return@withContext Result.success("")
                val target = resolveTarget()
                if (target.platform == IssuePlatform.GITHUB) {
                    fetchGitHubRawContent(target, sha, path)
                } else {
                    fetchEncodedContent(target, sha, path)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun fetchGitHubRawContent(target: IssueTarget, sha: String, path: String): Result<String> {
        // 用 HttpUrl.Builder 逐段编码 path，保留「/」分隔符；OkHttp 按 RFC 3986 编码，
        // 空格→%20、#→%23、中文→%XX，避开 URLEncoder 的 form 语义（空格→+）导致取不到。
        val url = HttpUrl.Builder()
            .scheme("https")
            .host("api.github.com")
            .addPathSegment("repos")
            .addPathSegment(target.owner)
            .addPathSegment(target.repo)
            .addPathSegment("contents")
            .addPathSegment(path)
            .addQueryParameter("ref", sha)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github.raw")
            .header("Authorization", "Bearer ${target.token}")
            .get()
            .build()
        client.newCall(request).execute().use { resp ->
            return when {
                resp.code == 404 -> Result.success("")
                !resp.isSuccessful -> throw GitHubPullRequestsException(
                    "HTTP ${resp.code} fetching path at $sha"
                )
                else -> {
                    // 流式读取并在累计超过上限时立刻中断，不整段读入内存；
                    // 不依赖 content-length（gzip 透传时常为 -1）。
                    val body = resp.body ?: return Result.success("")
                    val buffer = okio.Buffer()
                    body.source().use { source ->
                        while (true) {
                            val read = source.read(buffer, MAX_RAW_FILE_BYTES + 1 - buffer.size)
                            if (read == -1L) break
                            if (buffer.size > MAX_RAW_FILE_BYTES) throw GitOutputTooLargeException()
                        }
                    }
                    Result.success(buffer.readUtf8())
                }
            }
        }
    }

    /** Gitee / GitCode 的 contents 接口：JSON 里 `content` 是 base64，`encoding` 固定为 base64。 */
    private fun fetchEncodedContent(target: IssueTarget, sha: String, path: String): Result<String> {
        val encodedPath = path.split("/")
            .filter { it.isNotEmpty() }
            .joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val body = try {
            execute(target, rawUrl = "${target.repoBase}/contents/$encodedPath")
        } catch (e: GitHubIssuesException) {
            if (e.message?.contains("HTTP 404") == true) return Result.success("")
            throw e
        }
        val obj = jsonObject(body) as? JsonObject
            ?: throw GitHubPullRequestsException("响应不是 JSON 对象")
        val size = obj.str("size")?.toLongOrNull() ?: 0L
        if (size > MAX_RAW_FILE_BYTES) throw GitOutputTooLargeException()
        val raw = obj.str("content") ?: return Result.success("")
        val content = runCatching {
            Base64.getMimeDecoder().decode(raw.replace("\n", "").replace("\r", ""))
                .toString(Charsets.UTF_8)
        }.getOrElse { return Result.success("") }
        return Result.success(content)
    }

    /** 当前仓库是否配置了对应平台（GitHub / Gitee / GitCode）的访问令牌。 */
    suspend fun hasGitHubToken(): Boolean {
        val platform = parseIssueRepo(gitRepository.getRepoUrl())?.first ?: return false
        return platform.hosts.any { host ->
            credentialRepository.findForHost(host)?.token?.isNotBlank() == true
        }
    }

    private fun summarize(runs: List<GitHubCheckRun>, combinedState: String? = null): GitHubCheckSummary =
        GitHubCheckSummary(
            total = runs.size,
            success = runs.count { it.outcome == "success" },
            failure = runs.count { it.outcome == "failure" },
            pending = runs.count { it.outcome == "pending" },
            runs = runs,
            combinedState = combinedState
        )

    private suspend fun resolveTarget(): IssueTarget =
        resolveIssueTarget(gitRepository, credentialRepository)

    private fun jsonArray(body: String): JsonArray {
        val element = parseJsonElement(gson, body)
        return element as? JsonArray ?: throw GitHubPullRequestsException("响应不是 JSON 数组")
    }

    private fun jsonObject(body: String): JsonElement = parseJsonElement(gson, body)

    /**
     * 发起一次 PR 请求。[rawUrl] 用于 GitHub 的 check-runs / commit status 这类
     * [executeIssueRequest] 也能拼出的地址，仅在需要绕开「平台附加 access_token」时显式给出。
     */
    private fun execute(
        target: IssueTarget,
        path: String = "",
        method: String = "GET",
        jsonBody: String? = null,
        rawUrl: String? = null
    ): String {
        if (rawUrl == null) return executeIssueRequest(client, target, path, method, jsonBody)
        val url = if (target.platform == IssuePlatform.GITHUB) {
            rawUrl
        } else {
            val sep = if (rawUrl.contains('?')) "&" else "?"
            "$rawUrl${sep}access_token=${java.net.URLEncoder.encode(target.token, "UTF-8")}"
        }
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        if (target.platform == IssuePlatform.GITHUB) {
            builder.header("Accept", "application/vnd.github+json")
            builder.header("Authorization", "Bearer ${target.token}")
        }
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.method(
                method,
                (jsonBody ?: "{}").toRequestBody("application/json; charset=utf-8".toMediaType())
            )
        }
        client.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                val errBody = runCatching { resp.body?.string() }.getOrNull()
                throw GitHubIssuesException("HTTP ${resp.code}${errBody?.let { ": $it" } ?: ""}")
            }
            return resp.body?.string().orEmpty()
        }
    }

    /** IO 调度 + 统一异常收敛（取消照常抛出，不让 CancellationException 变成 failure）。 */
    private suspend fun <T> runCatchingIo(block: suspend () -> T): Result<T> =
        withContext(Dispatchers.IO) {
            try {
                Result.success(block())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private data class CheckRunsResponse(
        @SerializedName("check_runs") val checkRuns: List<CheckRunDto> = emptyList()
    )

    private data class CheckRunDto(
        val name: String = "",
        val status: String = "",
        val conclusion: String? = null,
        @SerializedName("html_url") val htmlUrl: String = "",
        val output: CheckOutputDto? = null
    )

    private data class CheckOutputDto(
        val title: String? = null,
        val summary: String? = null
    )

    private data class CombinedStatusResponse(
        val state: String = "",
        val statuses: List<StatusDto> = emptyList()
    )

    private data class StatusDto(
        val context: String = "",
        val state: String = "",
        val description: String? = null,
        @SerializedName("target_url") val targetUrl: String = ""
    )
}
