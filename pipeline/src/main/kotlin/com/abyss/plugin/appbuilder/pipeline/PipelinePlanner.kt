package com.abyss.plugin.appbuilder.pipeline

import com.abyss.plugin.appbuilder.runtime.ExecRequest

/**
 * DAG 规划（纯函数）：校验流水线结构，给出稳定的拓扑序与每个步骤的层级。
 *
 *  - 层级（[PipelinePlan.level]）：无依赖为 0，否则 = 1 + 依赖中的最大层级；同层步骤互不依赖，
 *    在支持并行执行器的环境里可以并行（运行时会话内 exec 串行，编排器按层级逐个执行）；
 *  - 拓扑序（[PipelinePlan.order]）：稳定排序 —— 声明顺序本身合法时原样保留，否则按依赖前移，结果确定、可复现；
 *  - 依赖闭包：[PipelinePlan.prerequisitesOf] / [PipelinePlan.dependentsOf] 供「单步重跑」
 *    与「改动影响分析」使用。
 */
class PipelinePlan internal constructor(
    val pipeline: PipelineSpec,
    val order: List<StepSpec>,
    private val levels: Map<String, Int>,
) {
    fun level(stepId: String): Int = levels[stepId] ?: 0

    val maxLevel: Int get() = levels.values.maxOrNull() ?: 0

    private val byId: Map<String, StepSpec> = pipeline.steps.associateBy { it.id }

    fun step(stepId: String): StepSpec? = byId[stepId]

    /** 某步骤的全部传递依赖（不含自身）。 */
    fun prerequisitesOf(stepId: String): Set<String> {
        val result = LinkedHashSet<String>()
        fun visit(id: String) {
            step(id)?.needs?.forEach { need ->
                if (result.add(need)) visit(need)
            }
        }
        visit(stepId)
        return result
    }

    /** 多个步骤及其全部传递依赖（含自身）。 */
    fun prerequisitesOfAll(stepIds: Collection<String>): Set<String> {
        val result = LinkedHashSet<String>(stepIds)
        stepIds.forEach { result += prerequisitesOf(it) }
        return result
    }

    /** 给定步骤的全部传递下游（不含自身）。 */
    fun dependentsOf(stepIds: Collection<String>): Set<String> {
        val result = LinkedHashSet<String>()
        var changed = true
        while (changed) {
            changed = false
            for (spec in pipeline.steps) {
                if (spec.id !in result && spec.id !in stepIds && spec.needs.any { it in stepIds || it in result }) {
                    result += spec.id
                    changed = true
                }
            }
        }
        return result
    }
}

object PipelinePlanner {

    const val MAX_STEPS: Int = 64
    const val MAX_PATTERNS: Int = 32

    /** 结构校验（返回人话错误列表；空列表 = 合法）。包含的步骤组已展开后再校验。 */
    fun validate(pipeline: PipelineSpec): List<String> {
        val errors = ArrayList<String>()
        if (!PathPatterns.isPipelineId(pipeline.id)) errors += "流水线 id 非法：${pipeline.id}"
        if (pipeline.title.isBlank()) errors += "流水线标题不能为空"
        if (pipeline.steps.isEmpty()) errors += "流水线没有任何步骤"
        if (pipeline.steps.size > MAX_STEPS) errors += "步骤数超过 $MAX_STEPS"
        if (pipeline.hasArtifact && !PathPatterns.isValid(pipeline.artifact)) errors += "artifact 模式非法：${pipeline.artifact}"
        pipeline.includes.filterNot { PipelineLibrary.include(it) != null }.forEach { errors += "未知的步骤组 \"$it\"" }

        val ids = HashSet<String>()
        pipeline.steps.forEach { step ->
            val where = "步骤「${step.id}」"
            if (!PathPatterns.isStepId(step.id)) errors += "$where：id 应为 1–40 位小写字母数字与连字符"
            if (!ids.add(step.id)) errors += "$where：id 重复"
            if (step.title.isBlank()) errors += "$where：标题不能为空"
            if (step.argv.isEmpty()) {
                errors += "$where：argv 不能为空"
            } else {
                try {
                    ExecRequest(step.argv, step.cwd, step.env, step.timeoutSec, step.id)
                } catch (error: IllegalArgumentException) {
                    errors += "$where：${error.message}"
                }
            }
            if (step.id.length > ExecRequest.MAX_STAGE_LABEL) errors += "$where：id 超过 ${ExecRequest.MAX_STAGE_LABEL} 个字符"
            if (step.retries !in 0..PipelineJson.MAX_RETRIES) errors += "$where：retries 应在 0..${PipelineJson.MAX_RETRIES}"
            val patterns = step.inputs.size + step.exclude.size + step.outputs.size
            if (patterns > MAX_PATTERNS) errors += "$where：输入 / 排除 / 输出模式合计超过 $MAX_PATTERNS 个"
            (step.inputs + step.exclude + step.outputs).filterNot { PathPatterns.isValid(it) }.forEach {
                errors += "$where：非法路径模式 $it"
            }
            step.needs.forEach { need ->
                if (need == step.id) errors += "$where：不能依赖自己"
            }
        }
        var referencesOk = ids.size == pipeline.steps.size
        pipeline.steps.forEach { step ->
            step.needs.filterNot { ids.contains(it) }.forEach {
                errors += "步骤「${step.id}」依赖的步骤不存在：$it"
                referencesOk = false
            }
        }
        if (referencesOk) {
            cycle(pipeline)?.let { cycle -> errors += "步骤依赖成环：${cycle.joinToString(" → ")}" }
        }
        return errors
    }

    private fun cycle(pipeline: PipelineSpec): List<String>? {
        val state = HashMap<String, Int>() // 0 = 未访问，1 = 栈中，2 = 完成
        val stack = ArrayList<String>()
        fun visit(id: String): List<String>? {
            state[id] = 1
            stack += id
            for (need in pipeline.steps.first { it.id == id }.needs) {
                when (state[need] ?: 0) {
                    0 -> visit(need)?.let { return it }
                    1 -> {
                        val start = stack.indexOf(need)
                        return (stack.subList(start, stack.size) + need)
                    }
                }
            }
            stack.removeAt(stack.lastIndex)
            state[id] = 2
            return null
        }
        for (step in pipeline.steps) {
            if ((state[step.id] ?: 0) == 0) visit(step.id)?.let { return it }
        }
        return null
    }

    /** 规划：结构非法时抛 [IllegalArgumentException]（消息为逐条错误）。 */
    fun plan(pipeline: PipelineSpec): PipelinePlan {
        val errors = validate(pipeline)
        require(errors.isEmpty()) { errors.joinToString("；") }
        val levels = HashMap<String, Int>()
        pipeline.steps.forEach { levels[it.id] = 0 }
        val done = HashSet<String>()
        val order = ArrayList<StepSpec>(pipeline.steps.size)
        // 稳定拓扑序：每轮取「声明顺序最前、且依赖都已完成」的步骤 —— 声明顺序本身合法时原样保留。
        while (order.size < pipeline.steps.size) {
            val next = pipeline.steps.firstOrNull { it.id !in done && it.needs.all { need -> need in done } }
                ?: break
            order += next
            done += next.id
            levels[next.id] = (next.needs.maxOfOrNull { levels.getValue(it) } ?: -1) + 1
        }
        check(order.size == pipeline.steps.size) { "依赖图不成环却无法排完（不应出现）" }
        return PipelinePlan(pipeline, order, levels)
    }
}
