package com.aiverse.feature.agent.domain.command

import androidx.annotation.StringRes

/** 提示型命令正文里的参数占位符。 */
internal const val ARGUMENTS_PLACEHOLDER = "\$ARGUMENTS"

/**
 * 把模板里的 `$ARGUMENTS` 替换为 [args]；模板没有占位符且 [args] 非空时，
 * 追加一行，避免用户输入丢失。
 */
internal fun substituteArguments(template: String, args: String): String = when {
    template.contains(ARGUMENTS_PLACEHOLDER) -> template.replace(ARGUMENTS_PLACEHOLDER, args)
    args.isBlank() -> template
    else -> "$template\n\n用户附加输入：$args"
}

/** 斜杠命令来源：内置命令（本地动作）或技能（把 SKILL.md 正文注入本轮）。 */
enum class SlashCommandKind { ACTION, SKILL }

/**
 * 输入框 `/` 菜单的展示模型，内置命令与技能统一表示。
 *
 * @param name 命令名，不含前导 `/`（如 `status`、`pdf-report`）。
 * @param description 已解析的菜单描述（内置命令取字符串资源，技能取其 `description`）。
 * @param kind 来源类型，供菜单区分展示。
 * @param acceptsArgs 是否接受参数；为 true 时菜单点击会补一个空格，便于继续输入参数。
 */
data class SlashCommand(
    val name: String,
    val description: String,
    val kind: SlashCommandKind,
    val acceptsArgs: Boolean = false,
    /** 子命令（树形下钻）；为空表示叶子命令。 */
    val children: List<SlashCommand> = emptyList()
)

/**
 * 内置斜杠命令处理器（本地动作型）。每条命令实现一个此类，
 * 通过 Hilt `@Binds @IntoSet` 汇集到 [SlashCommandRegistry]。
 *
 * 新增命令只需：新建实现类 + 在 [SlashCommandContext] 补对应方法 + ViewModel 实现 +
 * 在 [SlashCommandModule] 追加一行绑定。
 */
interface ActionCommandHandler {

    /** 命令名，不含前导 `/`。 */
    val name: String

    /** 菜单描述，来自双语字符串资源。 */
    @get:StringRes
    val descriptionRes: Int

    /** 是否接受参数。默认不接受：带多余参数时不命中（回落为普通消息，不吞用户输入）。 */
    val acceptsArgs: Boolean get() = false

    /** 父命令名；非空时作为该父命令的子命令在菜单树形下钻。 */
    val parent: String? get() = null

    /** 命中后执行。[args] 为命令名之后的原始文本（已 trim）。 */
    fun execute(context: SlashCommandContext, args: String)
}

/**
 * 命令执行上下文：只暴露命令需要的最小能力，避免命令直接持有 ViewModel。
 * 由 AIAgentViewModel 实现，新增命令时在此接口补方法并在 ViewModel 实现。
 */
interface SlashCommandContext {
    fun compactCurrentSession()

    /** /usage —— 以 Markdown 表格输出今日与累计的调用次数、token 用量与预估费用。 */
    fun showUsage()

    /** /init —— 触发一次 agent 回合，分析代码库并生成/改进项目规则文件；[prompt] 为指令正文。 */
    fun initProject(prompt: String)

    /** /help —— 触发一次 agent 回合，智能检索官网文档并附来源回答；[prompt] 为指令正文。 */
    fun showHelp(prompt: String)

    /**
     * /goal —— 管理当前会话的持续目标。[rawArgs] 为命令名之后的原始文本：
     * 非空则设定/覆盖目标；空则查看当前目标；`pause`/`resume`/`clear` 为对应子命令。
     */
    fun setSessionGoal(rawArgs: String)

    /**
     * /schedule —— 管理定时任务。[rawArgs] 为命令名之后的原始文本：
     * `list` 查看任务；`create <名称> | <触发> | <指令>` 新建；
     * `enable` / `disable` / `delete <id>` 启停与删除。
     */
    fun manageScheduledTask(rawArgs: String)

    /** /new —— 新建（复用空）当前会话。 */
    fun openNewSession()

    /** /web-search —— 切换联网搜索开关。 */
    fun toggleWebSearchCommand()

    /** 导航类命令：上报需要打开的面板/页面目标，由 UI 层接到现有打开回调。 */
    fun requestNavigation(target: SlashNavTarget)

    /** /export —— 把当前会话全量消息导出为 Markdown 文件落到工作区导出目录。 */
    fun exportCurrentSession()

    /**
     * /result —— 插入任务结果卡片。[rawArgs] 为空时汇总最近一轮，`all` 时汇总整个会话；
     * 其他参数提示用法。
     */
    fun showTaskResult(rawArgs: String)

    /** /git 子命令：把仓库协作操作指令转交 agent 回合执行。[instruction] 为组装好的指令正文。 */
    fun runGitAction(instruction: String)
}
