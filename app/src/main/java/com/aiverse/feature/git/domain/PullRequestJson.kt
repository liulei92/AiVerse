package com.aiverse.feature.git.domain

import com.aiverse.feature.git.domain.model.GitHubCommitAuthor
import com.aiverse.feature.git.domain.model.GitHubCommitDetail
import com.aiverse.feature.git.domain.model.GitHubCommitFile
import com.aiverse.feature.git.domain.model.GitHubCommitInfo
import com.aiverse.feature.git.domain.model.GitHubCommitSha
import com.aiverse.feature.git.domain.model.GitHubIssueUser
import com.aiverse.feature.git.domain.model.GitHubPullRequest
import com.aiverse.feature.git.domain.model.GitHubPullRequestCommit
import com.aiverse.feature.git.domain.model.GitHubPullRequestFile
import com.aiverse.feature.git.domain.model.GitHubPullRequestRef
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * PR 响应的归一化：GitHub / Gitee / GitCode 的 JSON 字段名与取值范围互有出入，
 * 这里统一映射到现有模型，调用方只面对一份结构。
 *
 * 三家的差异主要在三处：已合并的 PR（Gitee / GitCode 的 state 会是 `merged`）、
 * 分支引用（`head.label` 可能缺省）、以及计数类字段在列表接口上常常不返回。
 */

/** PR 在网页端的浏览地址；各平台路径不同（GitHub 是 `/pull`，Gitee / GitCode 是 `/pulls`）。 */
internal fun pullWebBase(target: IssueTarget): String = when (target.platform) {
    IssuePlatform.GITHUB -> "https://github.com/${target.owner}/${target.repo}/pull"
    IssuePlatform.GITEE -> "https://gitee.com/${target.owner}/${target.repo}/pulls"
    IssuePlatform.GITCODE -> "https://gitcode.com/${target.owner}/${target.repo}/pulls"
}

/** 已合并的 PR 在 Gitee / GitCode 上 state 仍是 `merged`，统一收敛成 closed + merged=true。 */
private fun normalizePullState(raw: String?): String = when (raw?.lowercase()) {
    "merged", "closed", "rejected", "finished" -> "closed"
    else -> "open"
}

private fun refOf(element: JsonElement?): GitHubPullRequestRef {
    val obj = element as? JsonObject ?: return GitHubPullRequestRef()
    val ref = obj.str("ref", "branch").orEmpty()
    return GitHubPullRequestRef(
        ref = ref,
        sha = obj.str("sha", "commit_id").orEmpty(),
        label = obj.str("label") ?: ref
    )
}

internal fun parsePullRequest(element: JsonElement, target: IssueTarget): GitHubPullRequest {
    val obj = element as JsonObject
    val rawState = obj.str("state")
    val number = obj.str("number", "id")?.toLongOrNull() ?: 0L
    val assignees = mutableListOf<GitHubIssueUser>()
    (obj.get("assignees") as? JsonArray)?.forEach { item ->
        userOf(item)?.let { assignees += it }
    }
    userOf(obj.get("assignee"))?.let { if (assignees.isEmpty()) assignees += it }
    return GitHubPullRequest(
        number = number,
        title = obj.str("title").orEmpty(),
        body = obj.str("body", "description"),
        state = normalizePullState(rawState),
        draft = obj.boolOrFalse("draft"),
        merged = obj.boolOrFalse("merged") || rawState.equals("merged", ignoreCase = true),
        mergedAt = obj.str("merged_at"),
        user = userOf(obj.get("user")),
        createdAt = obj.str("created_at") ?: "",
        updatedAt = obj.str("updated_at") ?: "",
        closedAt = obj.str("closed_at"),
        comments = obj.intOrNull("comments") ?: 0,
        reviewComments = obj.intOrNull("review_comments") ?: 0,
        commits = obj.intOrNull("commits") ?: 0,
        additions = obj.intOrNull("additions") ?: 0,
        deletions = obj.intOrNull("deletions") ?: 0,
        changedFiles = obj.intOrNull("changed_files", "changed_files_count") ?: 0,
        labels = labelsOf(obj.get("labels")),
        assignees = assignees,
        head = refOf(obj.get("head")),
        base = refOf(obj.get("base")),
        htmlUrl = obj.str("html_url") ?: "${pullWebBase(target)}/$number"
    )
}

internal fun parsePullRequests(array: JsonArray, target: IssueTarget): List<GitHubPullRequest> =
    array.mapNotNull { item -> runCatching { parsePullRequest(item, target) }.getOrNull() }

internal fun parsePullRequestCommits(array: JsonArray): List<GitHubPullRequestCommit> =
    array.mapNotNull { item -> runCatching { parsePullRequestCommit(item) }.getOrNull() }

private fun parsePullRequestCommit(element: JsonElement): GitHubPullRequestCommit {
    val obj = element as JsonObject
    val commit = obj.get("commit") as? JsonObject
    return GitHubPullRequestCommit(
        sha = obj.str("sha", "id").orEmpty(),
        commit = GitHubCommitInfo(
            message = commit?.str("message").orEmpty(),
            author = commit?.get("author")?.let { authorOf(it) }
        ),
        author = userOf(obj.get("author"))
    )
}

private fun authorOf(element: JsonElement): GitHubCommitAuthor? {
    val obj = element as? JsonObject ?: return null
    return GitHubCommitAuthor(
        name = obj.str("name").orEmpty(),
        date = obj.str("date").orEmpty()
    )
}

internal fun parsePullRequestFiles(array: JsonArray): List<GitHubPullRequestFile> =
    array.mapNotNull { item -> runCatching { parsePullRequestFile(item) }.getOrNull() }

private fun parsePullRequestFile(element: JsonElement): GitHubPullRequestFile {
    val obj = element as JsonObject
    return GitHubPullRequestFile(
        filename = obj.str("filename", "new_path", "newPath").orEmpty(),
        status = obj.str("status").orEmpty(),
        additions = obj.intOrNull("additions") ?: 0,
        deletions = obj.intOrNull("deletions") ?: 0,
        changes = obj.intOrNull("changes") ?: 0,
        previousFilename = obj.str("previous_filename", "old_path", "oldPath")
    )
}

internal fun parseCommitDetail(element: JsonElement): GitHubCommitDetail {
    val obj = element as JsonObject
    val commit = obj.get("commit") as? JsonObject
    val parents = (obj.get("parents") as? JsonArray)
        ?.mapNotNull { (it as? JsonObject)?.str("sha") }
        ?.filter { it.isNotBlank() }
        .orEmpty()
    val files = (obj.get("files") as? JsonArray)
        ?.mapNotNull { item ->
            runCatching {
                val file = item as JsonObject
                GitHubCommitFile(
                    filename = file.str("filename", "new_path", "newPath").orEmpty(),
                    status = file.str("status").orEmpty(),
                    additions = file.intOrNull("additions") ?: 0,
                    deletions = file.intOrNull("deletions") ?: 0,
                    changes = file.intOrNull("changes") ?: 0,
                    previousFilename = file.str("previous_filename", "old_path", "oldPath"),
                    patch = file.str("patch")
                )
            }.getOrNull()
        }
        .orEmpty()
    return GitHubCommitDetail(
        sha = obj.str("sha", "id").orEmpty(),
        commit = GitHubCommitInfo(
            message = commit?.str("message").orEmpty(),
            author = commit?.get("author")?.let { authorOf(it) }
        ),
        author = userOf(obj.get("author")),
        parents = parents.map { GitHubCommitSha(it) },
        files = files
    )
}
