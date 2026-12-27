package com.abyss.plugin.appbuilder.pipeline

import com.abyss.plugin.appbuilder.runtime.ExecRequest

/**
 * 步骤协议（本地流水线的最小契约）：执行器只认这里声明的字段。
 *
 *  - [argv]：命令数组（没有「字符串命令」字段，与运行时会话契约一致）；
 *  - [inputs] / [exclude] / [outputs]：工作区相对的路径模式（`*` / `?` 跨目录匹配），
 *    决定缓存键（输入内容）与缓存载荷（输出文件）；
 *  - [needs]：依赖的步骤 id（构成 DAG；无依赖的步骤互不阻塞）；
 *  - [cache] / [timeoutSec] / [retries] / [condition] / [continueOnError]：执行策略。
 */
data class StepSpec(
    /** 步骤 id（小写字母数字与连字符，唯一；同时作为日志阶段标签）。 */
    val id: String,
    val title: String,
    val argv: List<String>,
    /** 工作区内相对目录（空 = 工作区根）。 */
    val cwd: String = "",
    val env: Map<String, String> = emptyMap(),
    /** 输入模式：命中的文件内容参与缓存键。 */
    val inputs: List<String> = emptyList(),
    /** 从输入里排除的模式（如构建目录）。 */
    val exclude: List<String> = emptyList(),
    /** 输出模式：步骤成功后这些文件存入缓存，命中时原样放回。 */
    val outputs: List<String> = emptyList(),
    val needs: List<String> = emptyList(),
    val cache: CachePolicy = CachePolicy.AUTO,
    /** 单次执行的超时秒数（不超过运行时上限）。 */
    val timeoutSec: Int = ExecRequest.MAX_TIMEOUT_SEC,
    /** 失败后的额外重试次数（指数退避）。 */
    val retries: Int = 0,
    val condition: StepCondition = StepCondition.ALWAYS,
    /** 为真时失败只记录、不中断流水线（下游照常执行）。 */
    val continueOnError: Boolean = false,
) {
    /** 是否可缓存：策略允许，且 AUTO 策略要求同时声明了输入与输出。 */
    val cacheable: Boolean
        get() = when (cache) {
            CachePolicy.NEVER -> false
            CachePolicy.AUTO -> inputs.isNotEmpty() && outputs.isNotEmpty()
            CachePolicy.ALWAYS -> outputs.isNotEmpty()
        }

    /** 参与「步骤定义指纹」的字段（标题 / 依赖 / 超时 / 重试不影响产物，不参与）。 */
    internal fun definition(): List<String> = listOf(
        id,
        argv.joinToString("\u0001"),
        cwd,
        env.toSortedMap().entries.joinToString("\u0001") { "${it.key}=${it.value}" },
        inputs.joinToString("\u0001"),
        exclude.joinToString("\u0001"),
        outputs.joinToString("\u0001"),
        condition.id,
    )
}

/** 缓存策略。 */
enum class CachePolicy(val id: String) {
    /** 声明了输入与输出才缓存（默认）。 */
    AUTO("auto"),
    /** 即使没有输入也缓存（缓存键只含步骤定义；适合产物只取决于命令本身的步骤）。 */
    ALWAYS("always"),
    NEVER("never");

    companion object {
        fun fromId(id: String): CachePolicy? = entries.firstOrNull { it.id == id }
    }
}

/** 执行条件：不满足时跳过（记为「跳过」，不是失败）。 */
enum class StepCondition(val id: String) {
    ALWAYS("always"),
    /** 至少一个输入模式命中文件才执行（例如「有签名文件才签名」）。 */
    INPUTS_EXIST("inputs-exist");

    companion object {
        fun fromId(id: String): StepCondition? = entries.firstOrNull { it.id == id }
    }
}

/**
 * 一份流水线定义（本地可读、可版本管理；用户工程以 `builder.pipeline.json` 提供，
 * 内置模板由 [PipelineLibrary] 生成）。
 */
data class PipelineSpec(
    /** 流水线 id（小写字母数字与连字符）。 */
    val id: String,
    val title: String,
    val summary: String = "",
    /** 引用的内置步骤组（见 [PipelineLibrary.INCLUDES]），展开后与本定义的步骤合并。 */
    val includes: List<String> = emptyList(),
    val steps: List<StepSpec> = emptyList(),
    /** 产物定位模式（工作区相对；为空表示本流水线不回取产物）。 */
    val artifact: String = "",
) {
    val hasArtifact: Boolean get() = artifact.isNotBlank()
}

/** 路径模式的形态约束（工作区相对；字符白名单保证脚本里不会被当作 shell 元字符）。 */
object PathPatterns {
    private val ALLOWED = Regex("^[A-Za-z0-9_./@+\\-\\[\\]*?]+$")
    private const val MAX_LENGTH = 200

    fun isValid(pattern: String): Boolean =
        pattern.isNotBlank() && pattern.length <= MAX_LENGTH && ALLOWED.matches(pattern) &&
            !pattern.startsWith("/") && pattern.split('/').none { it == ".." || it.isEmpty() }

    /** 工作区内相对路径（空 = 工作区根）。 */
    fun isRelative(path: String): Boolean =
        path.isBlank() || (!path.startsWith("/") && ".." !in path.split('/', '\\'))

    /** 步骤 id：小写字母数字与连字符，1–40 个字符。 */
    val STEP_ID: Regex = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")

    fun isStepId(id: String): Boolean = STEP_ID.matches(id) && id.length in 1..40

    fun isPipelineId(id: String): Boolean = STEP_ID.matches(id) && id.length in 1..64
}
