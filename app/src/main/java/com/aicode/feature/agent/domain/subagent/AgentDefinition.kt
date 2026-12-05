package com.aicode.feature.agent.domain.subagent

import com.aicode.feature.agent.domain.model.AgentMode

/** 子代理定义的来源作用域：全局（跨项目共享）或项目级（仅当前工作区生效，可 git 追踪）。 */
enum class AgentDefinitionScope { GLOBAL, PROJECT, PLUGIN }

/**
 * 子代理系统提示词的可注入片段。省略 `inject` 时使用 [AgentDefinition.DEFAULT_INJECT]。
 *
 * BASE 与 MAIN_RULES 互斥语义上并不强制，同时写则两者都注入（MAIN_RULES 在前）。
 */
enum class InjectPart(val token: String) {
    /** 子代理专用精简基线（`agent/subagent-base.md`）：工具用法、路径约定、安全边界。 */
    BASE("base"),

    /** 主代理的完整静态规则基线（`00`~`70` 全部片段），需要子代理与主代理行为完全一致时使用。 */
    MAIN_RULES("mainRules"),

    /** 可用技能清单（子代理可 loadSkill）。 */
    SKILLS("skills"),

    /** 全局 + 项目记忆的摘要清单。 */
    MEMORY("memory"),

    /** 项目规则（AGENTS.md / CLAUDE.md）。 */
    PROJECT_RULES("projectRules");

    companion object {
        /** frontmatter 里的宽松写法映射：忽略大小写、连字符与下划线差异。 */
        fun fromToken(token: String): InjectPart? {
            val normalized = token.trim().lowercase().replace("-", "").replace("_", "")
            return when (normalized) {
                "base" -> BASE
                "mainrules" -> MAIN_RULES
                "skills", "skill" -> SKILLS
                "memory", "memories" -> MEMORY
                "projectrules", "projectrule" -> PROJECT_RULES
                else -> null
            }
        }
    }
}

/**
 * 一个自定义子代理定义，来自 `agents/<name>.md` 的 frontmatter + 正文。
 *
 * @param name 唯一标识，`task(agent="<name>")` 用它派发
 * @param description 何时该派这个子代理，注入主代理提示词供其选择
 * @param providerId 绑定的 provider id；null 表示继承父会话
 * @param model 绑定的模型名；null 表示继承父会话
 * @param reasoningEffort 思考强度（low/medium/high）；null 表示继承父会话
 * @param mode 运行模式（build/plan/auto）；null 表示继承父会话
 * @param allowedTools 工具白名单；空表示继承全量工具
 * @param disallowedTools 工具黑名单，先于白名单生效
 * @param inject 要注入的提示词片段
 * @param prompt agent 自身的系统提示词（正文）
 * @param filePath 定义文件的容器路径，供设置页展示与删除
 */
data class AgentDefinition(
    val name: String,
    val description: String,
    val providerId: String? = null,
    val model: String? = null,
    val reasoningEffort: String? = null,
    val mode: AgentMode? = null,
    val allowedTools: List<String> = emptyList(),
    val disallowedTools: List<String> = emptyList(),
    val inject: Set<InjectPart> = DEFAULT_INJECT,
    val prompt: String,
    val filePath: String? = null
) {
    /**
     * 按白名单/黑名单裁剪工具名集合。`task` 永远被剔除——子代理不能嵌套派子代理。
     *
     * 黑名单先生效，再与白名单取交集；支持 `mcp__server__*` 形式的通配，
     * 以便一次禁掉某个 MCP server 的全部工具。
     *
     * `messageParent` 不受白名单约束、默认保留（除非被黑名单显式禁用）：子代理基线
     * 提示词指导它受阻时用该工具协调，白名单忘了列它会让提示词教模型调用一个
     * 不存在的工具。它只向父会话发消息，无写权限风险。
     */
    fun filterToolNames(all: List<String>): List<String> =
        all.filter { allowsTool(it) || (it == PARENT_MESSAGE_TOOL && !isDenied(it)) }
            .filterNot { it == NESTED_TOOL }

    /** 该定义是否允许 [toolName]：[filterToolNames] 与 [capabilitySummary] 共用同一判定，不维护第二套配置。 */
    fun allowsTool(toolName: String): Boolean =
        !isDenied(toolName) && (allowedTools.isEmpty() || allowedTools.any { matches(it, toolName) })

    /** [toolName] 是否被黑名单（含通配）命中。 */
    private fun isDenied(toolName: String): Boolean =
        disallowedTools.any { matches(it, toolName) }

    /**
     * 该定义派出的子代理实际生效的运行模式（与 SessionUseCase.resolveChildMode 同规则）：
     * 默认继承父会话；定义自带 [mode] 时只能往更严的方向收、不能放大。
     * 返回 null 表示两边都没给出（极罕见的无模式上下文）。
     */
    fun effectiveMode(parentMode: AgentMode?): AgentMode? = when {
        mode != null && parentMode != null -> mode.limitedBy(parentMode)
        else -> mode ?: parentMode
    }

    /**
     * 派发前给主代理看的能力摘要（读 / 写 / 命令三个维度）。
     *
     * 主代理看不到子代理的工具集，容易把修改任务派给只读子代理、让没有 Shell 的子代理跑验证命令，
     * 白跑一整轮才发现。摘要随「可用子代理」清单注入，判定与 [filterToolNames] 同源。
     *
     * @param parentMode 父会话模式。判定用 [effectiveMode]：不仅父会话是 PLAN 时写与命令显示
     *   「否（PLAN 只读）」，定义钉死 `mode: plan`（即便父会话是 BUILD）同样如此——子代理
     *   实际跑在只读边界，定义里配了写工具也会被策略引擎拦截，不提前说清就会派错活。
     */
    fun capabilitySummary(parentMode: AgentMode? = null): String {
        val planReadOnly = effectiveMode(parentMode) == AgentMode.PLAN
        fun flag(group: Set<String>, blockedByMode: Boolean = false): String = when {
            blockedByMode && planReadOnly -> "否（PLAN 只读）"
            group.any { allowsTool(it) } -> "是"
            else -> "否"
        }
        return "文件读取 ${flag(READ_TOOLS)} · 文件修改 ${flag(WRITE_TOOLS, blockedByMode = true)}" +
            " · 执行命令 ${flag(EXEC_TOOLS, blockedByMode = true)}"
    }

    /** 该定义（不叠加模式约束）是否具备写文件或执行命令的能力。 */
    fun canModifyOrExecute(): Boolean = (WRITE_TOOLS + EXEC_TOOLS).any { allowsTool(it) }

    private fun matches(pattern: String, toolName: String): Boolean {
        val p = pattern.trim()
        if (p.isEmpty()) return false
        if (p.endsWith("*")) return toolName.startsWith(p.dropLast(1), ignoreCase = true)
        return toolName.equals(p, ignoreCase = true)
    }

    companion object {
        /** 省略 `inject` 时的默认注入项：精简基线 + 技能 + 记忆 + 项目规则。 */
        val DEFAULT_INJECT: Set<InjectPart> = setOf(
            InjectPart.BASE,
            InjectPart.SKILLS,
            InjectPart.MEMORY,
            InjectPart.PROJECT_RULES
        )

        /** 子代理不可嵌套派发，其工具集永远剔除该工具。 */
        const val NESTED_TOOL = "task"

        /** 仅子代理可用的工具（子→主发消息）；主会话工具集剔除它。 */
        const val PARENT_MESSAGE_TOOL = "messageParent"

        /**
         * [capabilitySummary] 的能力分组：新增同类工具时补进对应组，摘要才不会漏判。
         * browser 归入写组：浏览器自动化（点击/填表）在 PLAN 下同样被拦截。
         * MCP 动态工具（`mcp__*`）性质未知，不归组——定义绑定 MCP 时以描述文本为准。
         */
        private val READ_TOOLS = setOf("readFile", "list", "search", "viewImage")
        private val WRITE_TOOLS = setOf("writeFile", "editFile", "generateImage", "browser", "Accessibility")
        private val EXEC_TOOLS = setOf("Bash", "terminal", "Shizuku", "Root")
    }
}

/** 一个生效的子代理定义条目：定义本体 + 其来源作用域，供 UI 标注「全局/项目」。 */
data class AgentDefinitionEntry(
    val definition: AgentDefinition,
    val scope: AgentDefinitionScope
)

/** 设置页新建/编辑子代理时提交的表单快照。 */
data class AgentDefinitionForm(
    val name: String,
    val description: String,
    val providerId: String? = null,
    val model: String? = null,
    val reasoningEffort: String? = null,
    val mode: AgentMode? = null,
    val allowedTools: List<String> = emptyList(),
    val disallowedTools: List<String> = emptyList(),
    val inject: Set<InjectPart> = AgentDefinition.DEFAULT_INJECT,
    val prompt: String = ""
)

/** 保存子代理定义失败的原因。 */
enum class AgentSaveError {
    /** 名称为空、过长或含不能做文件名的字符。 */
    INVALID_NAME,

    /** 提示词正文为空：解析器会直接丢掉这种定义，存下来也用不了。 */
    EMPTY_PROMPT,

    /** 同作用域已有同名子代理。 */
    NAME_CONFLICT,

    /** 写盘失败。 */
    IO_FAILED
}
