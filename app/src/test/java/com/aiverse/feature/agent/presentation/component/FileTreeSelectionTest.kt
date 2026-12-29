package com.aiverse.feature.agent.presentation.component

import com.aiverse.feature.agent.presentation.FileTreeNode
import com.aiverse.feature.agent.presentation.FileTreeRoot
import com.aiverse.feature.workspace.domain.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 文件树多选：父目录整选后取消子项、半选态、折叠态与批量路径汇总。 */
class FileTreeSelectionTest {

    private fun file(name: String): FileEntry = FileEntry(
        name = name,
        isDirectory = false,
        size = 0,
        lastModified = 0
    )

    private fun dir(name: String): FileEntry = FileEntry(
        name = name,
        isDirectory = true,
        size = 0,
        lastModified = 0
    )

    private fun node(
        path: String,
        name: String,
        depth: Int,
        isDirectory: Boolean,
        root: FileTreeRoot? = null,
        expanded: Boolean = false
    ) = FileTreeNode(
        entry = if (isDirectory) dir(name) else file(name),
        path = path,
        depth = depth,
        root = root,
        isExpanded = expanded
    )

    private val workspaceRoot = "~/workspace"
    private val rootPath = "$workspaceRoot/a"
    private val keepPath = "$rootPath/keep.txt"
    private val subPath = "$rootPath/sub"
    private val deepPath = "$subPath/deep.txt"
    private val otherPath = "$rootPath/other"
    private val otherXPath = "$otherPath/x.txt"
    private val otherYPath = "$otherPath/y.txt"

    private fun tree(includeRootChildren: Boolean = true): List<FileTreeNode> {
        val nodes = mutableListOf(
            node(workspaceRoot, "workspace", 0, true, FileTreeRoot.Workspace, expanded = true),
            node(rootPath, "a", 1, true, expanded = true)
        )
        if (includeRootChildren) {
            nodes += node(keepPath, "keep.txt", 2, false)
            nodes += node(subPath, "sub", 2, true, expanded = true)
            nodes += node(deepPath, "deep.txt", 3, false)
            nodes += node(otherPath, "other", 2, true, expanded = true)
            nodes += node(otherXPath, "x.txt", 3, false)
            nodes += node(otherYPath, "y.txt", 3, false)
        }
        return nodes
    }

    private fun states(
        selected: Set<String>,
        nodes: List<FileTreeNode> = tree()
    ) = fileTreeSelectionStates(selected, nodes)

    @Test
    fun `取消大文件夹里的子文件_父目录半选且兄弟保留`() {
        val nodes = tree()
        val root = nodes.first { it.path == rootPath }
        var selected = fileTreeToggleSelection(root, emptySet(), nodes)
        assertEquals(setOf(rootPath), selected)
        assertEquals(FileTreeSelectionState.FULL, states(selected, nodes)[rootPath])

        val keep = nodes.first { it.path == keepPath }
        selected = fileTreeToggleSelection(keep, selected, nodes)

        assertEquals(setOf(subPath, otherPath), selected)
        assertEquals(FileTreeSelectionState.NONE, states(selected, nodes)[keepPath])
        assertEquals(FileTreeSelectionState.PARTIAL, states(selected, nodes)[rootPath])
        assertEquals(FileTreeSelectionState.FULL, states(selected, nodes)[otherPath])
    }

    @Test
    fun `取消大文件夹里的子文件夹_整棵子树排除且父目录半选`() {
        val nodes = tree()
        val root = nodes.first { it.path == rootPath }
        val sub = nodes.first { it.path == subPath }
        var selected = fileTreeToggleSelection(root, emptySet(), nodes)
        selected = fileTreeToggleSelection(sub, selected, nodes)

        assertEquals(setOf(keepPath, otherPath), selected)
        assertFalse(deepPath in selected)
        assertEquals(FileTreeSelectionState.NONE, states(selected, nodes)[subPath])
        assertEquals(FileTreeSelectionState.NONE, states(selected, nodes)[deepPath])
        assertEquals(FileTreeSelectionState.PARTIAL, states(selected, nodes)[rootPath])
    }

    @Test
    fun `取消大文件夹里的深层文件_逐层拆成兄弟节点`() {
        val nodes = tree()
        val root = nodes.first { it.path == rootPath }
        val deep = nodes.first { it.path == deepPath }
        var selected = fileTreeToggleSelection(root, emptySet(), nodes)
        selected = fileTreeToggleSelection(deep, selected, nodes)

        assertEquals(setOf(keepPath, otherPath), selected)
        assertEquals(FileTreeSelectionState.PARTIAL, states(selected, nodes)[rootPath])
        assertEquals(FileTreeSelectionState.NONE, states(selected, nodes)[subPath])
        assertEquals(FileTreeSelectionState.NONE, states(selected, nodes)[deepPath])
    }

    @Test
    fun `部分选中文件夹点一下全选_再点一下全部取消`() {
        val nodes = tree()
        val root = nodes.first { it.path == rootPath }
        val sub = nodes.first { it.path == subPath }
        val other = nodes.first { it.path == otherPath }
        val otherX = nodes.first { it.path == otherXPath }
        val otherY = nodes.first { it.path == otherYPath }

        var selected = fileTreeToggleSelection(root, emptySet(), nodes)
        // other 目录整选后取消一个子文件：other 半选、根目录半选。
        selected = fileTreeToggleSelection(otherX, selected, nodes)
        assertEquals(setOf(keepPath, subPath, otherYPath), selected)
        assertEquals(FileTreeSelectionState.PARTIAL, states(selected, nodes)[otherPath])
        assertEquals(FileTreeSelectionState.PARTIAL, states(selected, nodes)[rootPath])

        // 半选的 other 点一下 -> 选满整个 other。
        selected = fileTreeToggleSelection(other, selected, nodes)
        assertEquals(setOf(keepPath, subPath, otherPath), selected)
        assertEquals(FileTreeSelectionState.FULL, states(selected, nodes)[otherPath])
        assertEquals(FileTreeSelectionState.FULL, states(selected, nodes)[rootPath])

        // 再取消一个子目录，让 root 回到半选后点一下 -> 选满整个 root。
        selected = fileTreeToggleSelection(sub, selected, nodes)
        assertEquals(setOf(keepPath, otherPath), selected)
        assertEquals(FileTreeSelectionState.PARTIAL, states(selected, nodes)[rootPath])
        selected = fileTreeToggleSelection(root, selected, nodes)
        assertEquals(setOf(rootPath), selected)
        assertEquals(FileTreeSelectionState.FULL, states(selected, nodes)[rootPath])

        // 全选的 root 再点一下 -> 全部取消。
        selected = fileTreeToggleSelection(root, selected, nodes)
        assertTrue(selected.isEmpty())
        assertEquals(FileTreeSelectionState.NONE, states(selected, nodes)[rootPath])
    }

    @Test
    fun `折叠后的半选目录仍显示半选_再点可重新全选`() {
        val nodes = tree()
        val root = nodes.first { it.path == rootPath }
        val sub = nodes.first { it.path == subPath }
        var selected = fileTreeToggleSelection(root, emptySet(), nodes)
        selected = fileTreeToggleSelection(sub, selected, nodes)
        assertEquals(setOf(keepPath, otherPath), selected)

        // 折叠后子节点不在 visible 列表里，仍要保留父目录半选态。
        val collapsed = tree(includeRootChildren = false)
        val collapsedRoot = collapsed.first { it.path == rootPath }
        assertEquals(FileTreeSelectionState.PARTIAL, states(selected, collapsed)[rootPath])

        selected = fileTreeToggleSelection(collapsedRoot, selected, collapsed)
        assertEquals(setOf(rootPath), selected)
    }

    @Test
    fun `全选包含目录且空列表不清空已有选择`() {
        val nodes = tree()
        val visible = nodes.filter { it.path != workspaceRoot }
        val selected = fileTreeToggleSelectAll(visible, emptySet(), nodes)
        assertEquals(setOf(rootPath), selected)

        val cleared = fileTreeToggleSelectAll(visible, selected, nodes)
        assertTrue(cleared.isEmpty())

        val unchanged = fileTreeToggleSelectAll(emptyList(), setOf(rootPath), nodes)
        assertEquals(setOf(rootPath), unchanged)
    }

    @Test
    fun `隐藏文件判断忽略本机与远程虚拟路径前缀`() {
        assertFalse(isFileTreeHiddenPath("/mnt/.aiverse-local-fs/storage/emulated/0/Download"))
        assertTrue(isFileTreeHiddenPath("/mnt/.aiverse-local-fs/storage/emulated/0/.secret"))
        assertFalse(isFileTreeHiddenPath("/mnt/.aiverse-remote-sftp/conn/home/user"))
        assertTrue(isFileTreeHiddenPath("/mnt/.aiverse-remote-sftp/conn/home/user/.config"))
        assertFalse(isFileTreeHiddenPath("~/workspace/src/main"))
        assertTrue(isFileTreeHiddenPath("~/workspace/.github/workflows"))
        assertFalse(isFileTreeHiddenPath("/"))
        assertTrue(isFileTreeHiddenPath("/etc/.hidden"))
    }

    @Test
    fun `容器根与挂载根不可选_容器子项路径正常`() {
        val containerRoot = node("/", "/", 0, true, FileTreeRoot.Container("alpine", null, false), expanded = true)
        val etc = node("/etc", "etc", 1, true, expanded = true)
        val conf = node("/etc/conf", "conf", 2, false)
        val localRoot = node(
            "/mnt/.aiverse-local-fs/storage",
            "storage",
            0,
            true,
            FileTreeRoot.LocalFolder("/storage"),
            expanded = true
        )
        val localFile = node("/mnt/.aiverse-local-fs/storage/a.txt", "a.txt", 1, false)
        val remoteRoot = node(
            "/mnt/.aiverse-remote-sftp/1",
            "server",
            0,
            true,
            FileTreeRoot.RemoteServer("1", "server"),
            expanded = true
        )
        val remoteFile = node("/mnt/.aiverse-remote-sftp/1/a.txt", "a.txt", 1, false)
        val nodes = listOf(containerRoot, etc, conf, localRoot, localFile, remoteRoot, remoteFile)

        assertFalse(isFileTreeSelectable(containerRoot))
        assertFalse(isFileTreeSelectable(localRoot))
        assertFalse(isFileTreeSelectable(remoteRoot))
        assertTrue(isFileTreeSelectable(etc))
        assertTrue(isFileTreeSelectable(conf))
        assertTrue(isFileTreeSelectable(localFile))
        assertTrue(isFileTreeSelectable(remoteFile))

        val selected = fileTreeToggleSelection(etc, emptySet(), nodes)
        assertEquals(setOf("/etc"), selected)
        assertEquals(FileTreeSelectionState.FULL, states(selected, nodes)["/etc/conf"])
        assertEquals("/", fileTreeParentPath("/etc"))
        assertNull(fileTreeParentPath("/"))
    }

    @Test
    fun `批量删除父目录列表排除根节点与被祖先覆盖的目录`() {
        val nodes = tree()
        val root = nodes.first { it.path == workspaceRoot }

        // 普通子目录 a 的子项全选时应出现；工作区根即使子项全选也不进入候选。
        val childrenSelected = setOf(keepPath, subPath, otherPath)
        val parents = fileTreeFullySelectedParents(childrenSelected, nodes)
        assertEquals(listOf(rootPath), parents.map { it.path })

        // 选中 a 整个目录后它被祖先根覆盖，不应再作为“保留的父文件夹”出现。
        val covered = fileTreeFullySelectedParents(setOf(rootPath), nodes)
        assertTrue(covered.isEmpty())
    }
}