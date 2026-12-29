package com.aiverse.feature.agent.presentation.component

import com.aiverse.feature.agent.presentation.FileTreeNode
import com.aiverse.feature.agent.presentation.FileTreeRoot
import com.aiverse.feature.workspace.domain.RemoteServerPaths
import com.aiverse.feature.workspace.domain.WorkspacePathMapper

/** 文件树节点在多选模式下的勾选态。 */
internal enum class FileTreeSelectionState {
    NONE,
    FULL,
    PARTIAL,
}

/**
 * 按节点在所在根内的相对路径判断是否隐藏：点开头即隐藏，但本机文件夹 / SSH 根的虚拟路径前缀
 * （`/mnt/.aiverse-local-fs`、`/mnt/.aiverse-remote-sftp/<id>`）本身不是隐藏目录，不能把它们算进去。
 */
internal fun isFileTreeHiddenPath(path: String): Boolean {
    val relativePath = when {
        WorkspacePathMapper.isLocalFolderContainerPath(path) ->
            path.removePrefix(WorkspacePathMapper.LOCAL_FS_ROOT)
        RemoteServerPaths.isPath(path) ->
            path.removePrefix(RemoteServerPaths.PREFIX).trimStart('/').substringAfter('/', "")
        path == WorkspacePathMapper.CONTAINER_ROOT || path.startsWith("${WorkspacePathMapper.CONTAINER_ROOT}/") ->
            path.removePrefix(WorkspacePathMapper.CONTAINER_ROOT)
        else -> path
    }
    return relativePath.split('/').any { it.length > 1 && it.startsWith(".") }
}

/** 文件树路径前缀：容器根 `/` 本身已带尾斜杠，避免拼出 `//`。 */
internal fun fileTreePathPrefix(path: String): String =
    if (path.endsWith("/")) path else "$path/"

/** 文件树节点的父路径：容器根的子项父路径是 `/`，根节点返回 null。 */
internal fun fileTreeParentPath(path: String): String? {
    if (path.isEmpty() || path == "/") return null
    val normalized = if (path.length > 1 && path.endsWith("/")) path.trimEnd('/') else path
    val index = normalized.lastIndexOf('/')
    return when {
        index < 0 -> null
        index == 0 -> "/"
        else -> normalized.substring(0, index)
    }
}

/** [path] 是否等于 [ancestor] 或位于其子树内。 */
internal fun isFileTreeSameOrDescendant(path: String, ancestor: String): Boolean =
    path == ancestor || path.startsWith(fileTreePathPrefix(ancestor))

/**
 * 文件树里可参与多选的节点：
 * - 非根节点都可选；
 * - 工作区根可选（整棵工作区）；
 * - 容器根 `/`、本机文件夹根与 SSH 根不参与多选，避免把整个容器或真实设备目录带入批量操作。
 */
internal fun isFileTreeSelectable(node: FileTreeNode): Boolean = when (node.root) {
    null, FileTreeRoot.Workspace -> true
    else -> false
}

private fun isCoveredBySelection(path: String, selectedPaths: Set<String>): Boolean =
    selectedPaths.any { it == path || isFileTreeSameOrDescendant(path, it) }

private fun hasSelectedDescendant(path: String, selectedPaths: Set<String>): Boolean {
    val prefix = fileTreePathPrefix(path)
    return selectedPaths.any { it.startsWith(prefix) }
}

private fun childrenByParent(nodes: List<FileTreeNode>): Map<String, List<FileTreeNode>> =
    nodes.mapNotNull { node ->
        fileTreeParentPath(node.path)?.let { parent -> parent to node }
    }.groupBy({ it.first }, { it.second })

/** 嵌套去重：父子路径同时存在时只保留祖先。 */
internal fun fileTreeCollapseNested(paths: Set<String>): Set<String> =
    paths.filterTo(mutableSetOf()) { path ->
        paths.none { candidate -> candidate != path && isFileTreeSameOrDescendant(path, candidate) }
    }

/**
 * 计算每个节点的勾选态。
 *
 * 选中集合只保存“整棵被选中的根路径”（不保存被取消的例外）；取消子项时会把祖先根拆分，
 * 因此判断全选/半选不能只看祖先是否在集合里，还要结合已加载的直接子节点。
 */
internal fun fileTreeSelectionStates(
    selectedPaths: Set<String>,
    nodes: List<FileTreeNode>
): Map<String, FileTreeSelectionState> {
    if (nodes.isEmpty()) return emptyMap()
    val byParent = childrenByParent(nodes)
    val states = HashMap<String, FileTreeSelectionState>(nodes.size)
    // 子节点总比父节点深，按深度倒序保证子状态先算完；深度相同的节点互不为父子。
    for (node in nodes.sortedByDescending { it.depth }) {
        val covered = isCoveredBySelection(node.path, selectedPaths)
        if (covered) {
            states[node.path] = FileTreeSelectionState.FULL
        } else if (!node.entry.isDirectory) {
            states[node.path] = FileTreeSelectionState.NONE
        } else {
            val children = byParent[node.path].orEmpty()
            states[node.path] = if (children.isNotEmpty()) {
                val childStates = children.map { states[it.path] ?: FileTreeSelectionState.NONE }
                when {
                    childStates.all { it == FileTreeSelectionState.FULL } -> FileTreeSelectionState.FULL
                    childStates.any { it != FileTreeSelectionState.NONE } -> FileTreeSelectionState.PARTIAL
                    else -> FileTreeSelectionState.NONE
                }
            } else if (hasSelectedDescendant(node.path, selectedPaths)) {
                // 目录折叠时拿不到子项，只能保守显示半选，避免把只选了部分子项误报成全选。
                FileTreeSelectionState.PARTIAL
            } else {
                FileTreeSelectionState.NONE
            }
        }
    }
    return states
}

/**
 * 切换一个节点的勾选态。
 *
 * - 未选 / 半选 -> 选中整棵子树；
 * - 全选且自身是选中根 -> 取消自身；
 * - 全选是被祖先根覆盖 -> 把祖先根沿目标路径拆成各层兄弟节点，再排除目标子树。
 */
internal fun fileTreeToggleSelection(
    node: FileTreeNode,
    selectedPaths: Set<String>,
    nodes: List<FileTreeNode>
): Set<String> {
    if (!isFileTreeSelectable(node)) return selectedPaths
    val state = fileTreeSelectionStates(selectedPaths, nodes)[node.path] ?: FileTreeSelectionState.NONE
    return if (state == FileTreeSelectionState.FULL) {
        fileTreeDeselectPath(node.path, selectedPaths, nodes)
    } else {
        val kept = selectedPaths.filterNot { isFileTreeSameOrDescendant(it, node.path) }
        kept.toSet() + node.path
    }
}

/**
 * 从当前选中集合中排除 [path] 及其子树。
 * 若 [path] 被某个祖先选中根覆盖，会把祖先根拆成目标路径之外的兄弟节点，保证批量操作不再包含目标。
 */
internal fun fileTreeDeselectPath(
    path: String,
    selectedPaths: Set<String>,
    nodes: List<FileTreeNode>
): Set<String> {
    val ancestor = selectedPaths
        .filter { it != path && isFileTreeSameOrDescendant(path, it) }
        .maxByOrNull { it.length }
    if (ancestor == null) {
        return selectedPaths.filterNot { isFileTreeSameOrDescendant(it, path) }.toSet()
    }
    val result = selectedPaths
        .filterNot { isFileTreeSameOrDescendant(it, path) }
        .toMutableSet()
    result.remove(ancestor)

    // 祖先根 -> ... -> path 的链（ancestor 本身已移除，只保留链上目标及其中间目录）。
    val chain = mutableListOf<String>()
    var current = path
    while (current != ancestor) {
        chain += current
        current = fileTreeParentPath(current) ?: break
    }
    if (current != ancestor) {
        // 理论上不会走到：目标节点可见时祖先链一定存在。保守回退为整棵祖先取消，避免残留错误选中。
        return selectedPaths.filterNot { isFileTreeSameOrDescendant(it, ancestor) }.toSet()
    }
    chain.reverse()

    val byParent = childrenByParent(nodes)
    var parent = ancestor
    for (childOnChain in chain) {
        byParent[parent].orEmpty().forEach { sibling ->
            if (sibling.path != childOnChain) result += sibling.path
        }
        parent = childOnChain
    }
    return result.filterNot { isFileTreeSameOrDescendant(it, path) }.toSet()
}

/** 「全选」：对当前可见且可选中的节点切换全选/清空。 */
internal fun fileTreeToggleSelectAll(
    visibleNodes: List<FileTreeNode>,
    selectedPaths: Set<String>,
    browseNodes: List<FileTreeNode>
): Set<String> {
    val selectable = visibleNodes.filter(::isFileTreeSelectable)
    if (selectable.isEmpty()) return selectedPaths
    val states = fileTreeSelectionStates(selectedPaths, browseNodes)
    val allSelected = selectable.all { states[it.path] == FileTreeSelectionState.FULL }
    return if (allSelected) {
        emptySet()
    } else {
        fileTreeCollapseNested(selectable.map { it.path }.toSet())
    }
}

/**
 * 子项全选、目录本身未选中的普通父文件夹（供批量删除确认弹窗选择是否连带删除）。
 * 根节点、被祖先选中根覆盖的目录都不算“保留的父文件夹”，避免重复计数或误把根目录列进去。
 */
internal fun fileTreeFullySelectedParents(
    selectedPaths: Set<String>,
    nodes: List<FileTreeNode>
): List<FileTreeNode> {
    if (selectedPaths.isEmpty()) return emptyList()
    val states = fileTreeSelectionStates(selectedPaths, nodes)
    val byParent = childrenByParent(nodes)
    val targets = nodes.filter { node ->
        node.entry.isDirectory &&
            node.root == null &&
            !isCoveredBySelection(node.path, selectedPaths) &&
            byParent[node.path].orEmpty().let { children ->
                children.isNotEmpty() && children.all { states[it.path] == FileTreeSelectionState.FULL }
            }
    }
    val topLevel = fileTreeCollapseNested(targets.map { it.path }.toSet())
    return targets.filter { it.path in topLevel }
}