package com.aiverse.feature.git.domain

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PR 响应归一化（[parsePullRequest] 等）的纯逻辑用例。
 * 三家平台的 JSON 差异集中在这里：Gitee / GitCode 的已合并 PR 用 state=merged、
 * 分支引用可能没有 label、列表接口不返回计数；这些都要映射成同一份模型。
 */
class PullRequestJsonTest {

    private val gson = Gson()

    private fun target(platform: IssuePlatform) = IssueTarget(
        platform = platform,
        owner = "aiverse",
        repo = "aiverse",
        token = "t"
    )

    private fun json(raw: String): JsonElement = gson.fromJson(raw, JsonElement::class.java)

    private fun array(raw: String): JsonArray = gson.fromJson(raw, JsonArray::class.java)

    @Test
    fun githubPullRequest_mapsCoreFields() {
        val pr = parsePullRequest(
            json(
                """
                {
                  "number": 42,
                  "title": "feat: 支持 Gitee",
                  "state": "open",
                  "draft": false,
                  "merged": false,
                  "user": {"login": "yhdmgf"},
                  "created_at": "2026-12-01T10:00:00Z",
                  "head": {"ref": "feat/x", "sha": "abc", "label": "yhdmgf:feat/x"},
                  "base": {"ref": "main", "sha": "def", "label": "yhdmgf:main"},
                  "additions": 12,
                  "deletions": 3,
                  "changed_files": 2,
                  "html_url": "https://github.com/yhdmgf/AiVerse/pull/42"
                }
                """.trimIndent()
            ),
            target(IssuePlatform.GITHUB)
        )
        assertEquals(42L, pr.number)
        assertEquals("open", pr.state)
        assertEquals("open", pr.displayState)
        assertEquals("yhdmgf", pr.userLogin)
        assertEquals("feat/x", pr.head.ref)
        assertEquals("main", pr.base.ref)
        assertEquals(2, pr.changedFiles)
        assertEquals("https://github.com/yhdmgf/AiVerse/pull/42", pr.htmlUrl)
    }

    @Test
    fun giteeMergedPullRequest_normalizedToClosedPlusMerged() {
        // Gitee / GitCode 的已合并 PR 直接给 state=merged，模型要收敛成 closed + merged=true。
        val pr = parsePullRequest(
            json(
                """
                {
                  "number": 7,
                  "title": "fix: 输入框焦点",
                  "state": "merged",
                  "user": {"login": "liulei92"},
                  "created_at": "2026-12-02T08:00:00Z",
                  "merged_at": "2026-12-03T09:00:00Z",
                  "head": {"ref": "fix/510", "sha": "aaa"},
                  "base": {"ref": "main", "sha": "bbb"}
                }
                """.trimIndent()
            ),
            target(IssuePlatform.GITEE)
        )
        assertEquals("closed", pr.state)
        assertEquals("merged", pr.displayState)
        assertTrue(pr.isMerged)
        // 没有 label 时用 ref 兜底，避免列表里出现空的「→ 」。
        assertEquals("fix/510", pr.head.label)
        // 没有 html_url 时按平台拼网页地址。
        assertEquals("https://gitee.com/aiverse/aiverse/pulls/7", pr.htmlUrl)
    }

    @Test
    fun gitcodeClosedPullRequest_notMerged() {
        val pr = parsePullRequest(
            json("""{"number": 9, "title": "chore", "state": "closed", "merged": false}"""),
            target(IssuePlatform.GITCODE)
        )
        assertEquals("closed", pr.displayState)
        assertFalse(pr.isMerged)
    }

    @Test
    fun pullRequestCommits_acceptNestedCommitObject() {
        val commits = parsePullRequestCommits(
            array(
                """
                [
                  {"sha": "s1", "commit": {"message": "feat: 一\n\n正文", "author": {"name": "yhdmgf", "date": "2026-12-01T10:00:00Z"}}, "author": {"login": "yhdmgf"}},
                  {"sha": "s2", "commit": {"message": "fix: 二", "author": {"name": "nobody"}}}
                ]
                """.trimIndent()
            )
        )
        assertEquals(2, commits.size)
        assertEquals("s1", commits[0].sha)
        assertEquals("feat: 一", commits[0].message)
        assertEquals("yhdmgf", commits[0].authorName)
        // 没有 author 对象时回退提交里的作者名。
        assertEquals("nobody", commits[1].authorName)
    }

    @Test
    fun pullRequestFiles_acceptAlternatePathKeys() {
        val files = parsePullRequestFiles(
            array(
                """
                [
                  {"filename": "a.kt", "status": "modified", "additions": 1, "deletions": 2, "changes": 3},
                  {"new_path": "b.kt", "old_path": "b_old.kt", "additions": 5}
                ]
                """.trimIndent()
            )
        )
        assertEquals(2, files.size)
        assertEquals("a.kt", files[0].filename)
        assertEquals(3, files[0].changes)
        assertEquals("b.kt", files[1].filename)
        assertEquals("b_old.kt", files[1].previousFilename)
    }

    @Test
    fun commitDetail_mapsFilesAndParents() {
        val detail = parseCommitDetail(
            json(
                """
                {
                  "sha": "c1",
                  "commit": {"message": "feat: x", "author": {"name": "yhdmgf", "date": "2026-12-01T10:00:00Z"}},
                  "author": {"login": "yhdmgf"},
                  "parents": [{"sha": "p1"}],
                  "files": [{"filename": "a.kt", "status": "added", "additions": 1, "patch": "@@ -0,0 +1 @@"}]
                }
                """.trimIndent()
            )
        )
        assertEquals("c1", detail.sha)
        assertEquals("feat: x", detail.title)
        assertEquals("p1", detail.parents.single().sha)
        assertEquals("a.kt", detail.files.single().filename)
        assertEquals("@@ -0,0 +1 @@", detail.files.single().patch)
    }
}
