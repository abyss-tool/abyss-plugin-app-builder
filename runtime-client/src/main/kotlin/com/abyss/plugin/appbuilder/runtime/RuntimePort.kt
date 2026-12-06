package com.abyss.plugin.appbuilder.runtime

/**
 * 构建器对「主壳能力中介」的调用端口（纯 JVM；Android 侧适配层实现，见 app 模块）。
 *
 * 单向性（ARC-102 / DC-101）：构建器 → 主壳 PluginBroker → Linux 插件。构建器只持有主壳下发的
 * 受限会话句柄（[SessionPort]），每次调用携带主壳签发的会话授权（[GrantPolicy.GrantToken]，
 * 有效期 ≤ [LinuxRuntimeContract.GRANT_TTL_MAX_SEC] 秒）；永不直连 Linux 插件服务。
 */

/** 一次 exec 的请求 —— 镜像运行时会话的 ExecCommand：只有 argv 数组，没有「字符串命令」字段。 */
data class ExecRequest(
    /** 参数数组（argv[0] 为程序名或路径；元素不得为空白）。 */
    val argv: List<String>,
    /** 工作区内相对路径（空 = 工作区根）。 */
    val cwd: String = "",
    val env: Map<String, String> = emptyMap(),
    /** 该次 exec 的超时秒数（不超过运行时上限）。 */
    val timeoutSec: Int = MAX_TIMEOUT_SEC,
    /** 构建阶段标签（与进度条一一对应）。 */
    val stage: String = "",
    /** 工作区内相对路径（空 = 与 cwd 相同）。 */
    val workdirRelative: String = "",
) {
    init {
        require(argv.isNotEmpty()) { "argv 不得为空（只接受参数数组，不接受命令字符串）" }
        require(argv.none { it.isBlank() }) { "argv 元素不得为空白" }
        require(argv.size <= MAX_ARGC) { "argv 元素数量不得超过 $MAX_ARGC（当前 ${argv.size}）" }
        require(isWorkspaceRelative(cwd)) { "cwd 必须是工作区内相对路径：$cwd" }
        require(isWorkspaceRelative(workdirRelative)) { "workdirRelative 必须是工作区内相对路径：$workdirRelative" }
        require(timeoutSec in 1..MAX_TIMEOUT_SEC) { "timeoutSec 必须在 1..$MAX_TIMEOUT_SEC：$timeoutSec" }
        require(stage.length <= MAX_STAGE_LABEL) { "stage 标签不得超过 $MAX_STAGE_LABEL 个字符" }
        require(env.size <= MAX_ENV_ENTRIES) { "env 条目不得超过 $MAX_ENV_ENTRIES（当前 ${env.size}）" }
        require(env.keys.all { it.length <= MAX_ENV_KEY && !it.contains(' ') && !it.contains('=') }) {
            "env 键不得含空格或等号，且长度不超过 $MAX_ENV_KEY"
        }
    }

    companion object {
        const val MAX_TIMEOUT_SEC: Int = 1800
        const val MAX_ARGC: Int = 256
        const val MAX_STAGE_LABEL: Int = 64
        const val MAX_ENV_ENTRIES: Int = 64
        const val MAX_ENV_KEY: Int = 64

        private fun isWorkspaceRelative(path: String): Boolean =
            path.isBlank() || (!path.startsWith("/") && ".." !in path.split('/', '\\'))
    }
}

/** 一次 exec 的结果 —— 镜像运行时会话的 ExecResult：exitCode 为 0 才算成功；truncated 为真表示输出被截断。 */
data class ExecOutcome(
    val exitCode: Int,
    val truncated: Boolean = false,
    val durationMs: Long = 0,
    val stage: String = "",
    /** 人话浓缩的错误输出摘要（非全量）。 */
    val stderrSummary: String = "",
    /** 被看门狗 / 超时终止时非空，如实回传。 */
    val signal: String? = null,
) {
    val succeeded: Boolean get() = exitCode == 0
}

/** 输出回调 —— 镜像运行时会话的输出回调：分块返回字节流，isError 区分标准错误。 */
fun interface OutputSink {
    fun onChunk(chunk: ByteArray, isError: Boolean)
}

/**
 * 受限会话句柄（主壳中介下发；镜像运行时会话的 exec / readFile / writeFile / close）。
 * 任何方法失败都抛异常：契约错误以「[E_XXX] 人话提示」文本回传，由 [RuntimeFault.fromThrowable] 归一化。
 */
interface SessionPort {
    /** 带授权执行一条命令（会话内串行；输出经 [sink] 分块回传）。 */
    fun exec(command: ExecRequest, grant: GrantPolicy.GrantToken, sink: OutputSink): ExecOutcome

    /** 把所选项目写入会话工作区的 [relativePath]（适配层经工作区文件写入接口实现）。 */
    fun writeFile(relativePath: String, bytes: ByteArray, grant: GrantPolicy.GrantToken)

    /** 读取工作区内文件的全部字节（适配层把回传的文件描述符读成字节）。 */
    fun readFile(relativePath: String, grant: GrantPolicy.GrantToken): ByteArray

    /** 关闭会话：终止进程树、回收资源、撤销授权；也是「取消构建」的终止手段。 */
    fun close(reason: String, grant: GrantPolicy.GrantToken)
}

/** 申请会话的结果（镜像主壳能力绑定：授权通过 / 拒绝）。 */
sealed interface RuntimeBinding {
    data class Authorized(
        val sessionId: String,
        val grant: GrantPolicy.GrantToken,
        val session: SessionPort,
    ) : RuntimeBinding

    /** 拒绝：[code] 为契约错误码（E_DEP_MISSING / E_DEP_VERSION / E_HOST_API_TOO_LOW 等）。 */
    data class Denied(val code: String, val humanReason: String) : RuntimeBinding
}

/**
 * 主壳能力中介端口 —— 构建器期望主壳提供的全部能力都在这里。
 */
interface RuntimeBrokerPort {
    /** 运行时第一帧快照（依赖握手分流的数据源）；中介不可达时抛异常。 */
    fun snapshot(): HandshakeGuide.RuntimeSnapshot

    /** 申请会话：依赖解析 → 签发授权（有效期 ≤300 秒）→ 开启会话并下发受限句柄。 */
    fun openSession(): RuntimeBinding

    /** 为既有会话重新签发授权（旧授权不延期；长构建在每个阶段前按需调用）。 */
    fun renewGrant(sessionId: String): GrantPolicy.GrantToken
}
