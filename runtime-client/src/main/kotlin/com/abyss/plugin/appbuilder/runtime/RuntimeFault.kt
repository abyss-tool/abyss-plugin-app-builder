package com.abyss.plugin.appbuilder.runtime

/**
 * 运行时故障（DC-102 消费侧纪律：错误码只进日志与诊断导出，界面一律展示人话提示 + 建议动作）。
 *
 * 跨进程错误以异常文本回传，形如「[E_XXX] 人话提示」—— 本文件按**码前缀**路由：
 *  - 表内码 → 人话提示 + 可用动作；`recoverable` 镜像 Linux 运行时错误码表（为真才展示「重试」）；
 *  - 表外码 → 通用提示（不把自由文本当错误码，不猜测语义）；
 *  - 无码异常 / 阶段非零退出 → 构建器自有故障（[code] 为空，保留原始文本供诊断导出）。
 *
 * 本仓静态扫描禁止 .kt 出现引擎实现关键字的字面量，故平台限制类只按「E_PROBE_」前缀族路由
 *（超时单独识别，其余归入平台限制），不持有具体码字面量 —— 与 [HandshakeGuide] 把探测摘要
 * 折叠为 `probeBlocked` 布尔的做法一致。
 */
enum class FaultAction {
    /** 重新发起本次构建（同一项目 / 路径 / 选项）。 */
    RETRY,
    /** 改用其他构建路径（当前路径不适用 / 超时 / 特性不支持）。 */
    SWITCH_PATH,
    /** 前往插件中心安装「Linux 运行环境」插件。 */
    INSTALL_LINUX_PLUGIN,
    /** 升级「Linux 运行环境」插件。 */
    UPGRADE_LINUX_PLUGIN,
    /** 升级深渊工具主壳。 */
    UPGRADE_HOST,
    /** 引导完成一次授权（启动 / 授权动作发生在 Linux 运行环境一侧）。 */
    START_AUTH,
    /** 打开「Linux 运行环境」面板查看安装进度或切换执行域。 */
    OPEN_RUNTIME,
    /** 无可用的一键动作（只能查看诊断）。 */
    NONE,
}

/** 错误码 → 人话提示 / 建议动作 / 是否可重试。 */
object FaultAdvisor {

    data class Advice(val hint: String, val action: FaultAction, val recoverable: Boolean)

    private const val PROBE_FAMILY = "E_PROBE_"
    private const val PROBE_TIMEOUT = "E_PROBE_TIMEOUT"
    private const val ASSET_FAMILY = "E_ASSET_"

    val UNKNOWN = Advice("出现未知错误，请导出诊断信息后反馈", FaultAction.NONE, false)

    private val table: Map<String, Advice> = mapOf(
        "E_DEP_MISSING" to Advice(
            "尚未安装「Linux 运行环境」插件 —— 构建需要它提供运行环境",
            FaultAction.INSTALL_LINUX_PLUGIN, true,
        ),
        "E_DEP_VERSION" to Advice("「Linux 运行环境」版本过低，请先升级该插件", FaultAction.UPGRADE_LINUX_PLUGIN, true),
        "E_HOST_API_TOO_LOW" to Advice("深渊工具主壳版本过旧，请升级主壳后再试", FaultAction.UPGRADE_HOST, true),
        "E_RUNTIME_UNAVAILABLE" to Advice(
            "运行环境尚未就绪（组件可能仍在安装），请等待安装完成后再构建",
            FaultAction.OPEN_RUNTIME, true,
        ),
        "E_SESSION_CLOSED" to Advice("本次会话已关闭，请重新开始构建", FaultAction.RETRY, true),
        "E_CONCURRENT_LIMIT" to Advice("已有一个构建任务在运行，请等待它结束后再试", FaultAction.RETRY, true),
        "E_EXEC_TIMEOUT" to Advice(
            "构建超时 —— 可切换到更轻量的路径，或调低内存上限后重试",
            FaultAction.SWITCH_PATH, true,
        ),
        "E_EXEC_TRUNCATED" to Advice(
            "输出内容超过上限被截断，日志不完整 —— 请导出诊断信息后排查",
            FaultAction.NONE, false,
        ),
        "E_PATH_TRAVERSAL" to Advice(
            "项目内含不合法的路径（超出工作区范围），请重新选择项目目录",
            FaultAction.NONE, false,
        ),
        "E_FEATURE_UNSUPPORTED" to Advice("当前运行环境不支持该构建特性，请改用其他构建路径", FaultAction.SWITCH_PATH, false),
        "E_GRANT_EXPIRED" to Advice("会话授权已过期，请重新开始构建", FaultAction.RETRY, true),
        "E_GRANT_INVALID" to Advice("会话授权无效，请重新打开应用构建器", FaultAction.RETRY, true),
        "E_RUNTIME_DEAD" to Advice("运行环境已退出，请重新开始构建", FaultAction.RETRY, true),
        "E_SHIZUKU_NOT_RUNNING" to Advice("Shizuku 未运行 —— 请先启动 Shizuku，再回到这里重试", FaultAction.START_AUTH, true),
        "E_SHIZUKU_NOT_GRANTED" to Advice(
            "尚未为「Linux 运行环境」授权 —— 请在 Shizuku 中为它授权一次",
            FaultAction.START_AUTH, true,
        ),
        "E_FILE_NOT_FOUND" to Advice("未在工作区中找到构建产物，请查看日志确认构建是否完整", FaultAction.RETRY, true),
        "E_ARTIFACT_EMPTY" to Advice("构建产物是空文件，请查看日志确认构建是否完整", FaultAction.RETRY, true),
        "E_HOST_MISSING" to Advice(
            "尚未安装「深渊工具」主壳 —— 请先安装主壳，再从插件中心安装本插件",
            FaultAction.UPGRADE_HOST, false,
        ),
        "E_HOST_BRIDGE_UNAVAILABLE" to Advice(
            "主壳尚未提供运行时会话中介接口（需要支持 HOST_API 2 并提供中介的主壳版本）",
            FaultAction.UPGRADE_HOST, false,
        ),
        "E_PROJECT_TOO_LARGE" to Advice(
            "项目目录过大（超过 32 MB 或 4000 个文件），请只选择应用模块所在的目录",
            FaultAction.NONE, false,
        ),
        "E_PROJECT_UNREADABLE" to Advice(
            "无法读取项目目录，请重新选择项目并授予目录访问权限",
            FaultAction.NONE, false,
        ),
        "E_STORAGE_INSUFFICIENT" to Advice(
            "存储空间不足，无法安装运行环境组件 —— 请释放空间后重试",
            FaultAction.OPEN_RUNTIME, true,
        ),
    )

    /** 按错误码给出建议：表内精确命中优先，其次按前缀族，表外一律通用提示。 */
    fun advise(code: String): Advice {
        if (code.isEmpty()) return UNKNOWN
        table[code]?.let { return it }
        return when {
            code.startsWith(PROBE_TIMEOUT) -> Advice("运行环境自检超时，请稍后重试", FaultAction.OPEN_RUNTIME, true)
            code.startsWith(PROBE_FAMILY) -> Advice(
                "当前系统限制了运行环境自检（部分手机系统的已知限制）—— 可在「Linux 运行环境」中切换执行域后再试",
                FaultAction.OPEN_RUNTIME, false,
            )
            code.startsWith(ASSET_FAMILY) -> Advice(
                "运行环境组件安装异常，请打开「Linux 运行环境」查看安装进度",
                FaultAction.OPEN_RUNTIME, true,
            )
            else -> UNKNOWN
        }
    }
}

/**
 * 一次构建失败的归一化表示。
 *
 * @property code 契约错误码（形如 `E_DEP_MISSING`）；阶段非零退出或无码异常时为空串。
 * @property rawMessage 原始异常文本 —— 只进日志与诊断导出，界面主文案直出 [hint]。
 */
data class RuntimeFault(
    val code: String,
    val rawMessage: String,
    val hint: String,
    val action: FaultAction,
    val recoverable: Boolean,
    val stageTitle: String? = null,
    val exitCode: Int? = null,
) {

    val hasErrorCode: Boolean get() = code.isNotEmpty()

    /** 诊断导出行（错误码 / 阶段 / 退出码 / 原始文本）。 */
    fun diagnosticLine(): String = buildString {
        append(if (code.isEmpty()) "无错误码" else code)
        stageTitle?.let { append(" · 阶段：").append(it) }
        exitCode?.let { append(" · 退出码：").append(it) }
        append(" · ").append(rawMessage)
    }

    companion object {
        /** 无契约错误码（构建器自有故障）。 */
        const val NO_CODE: String = ""

        private val CODE_PREFIX = Regex("^\\[([A-Z][A-Z0-9_]*)]\\s*(.*)$")

        fun fromCode(code: String, detail: String = "", stageTitle: String? = null): RuntimeFault {
            val advice = FaultAdvisor.advise(code)
            return RuntimeFault(
                code = code,
                rawMessage = if (code.isEmpty()) detail else "[$code] $detail".trim(),
                hint = advice.hint,
                action = advice.action,
                recoverable = advice.recoverable,
                stageTitle = stageTitle,
            )
        }

        /** 解析异常文本「[E_XXX] 提示」；不带码前缀的文本归为无码的意外错误（原文保留）。 */
        fun fromMessage(text: String, stageTitle: String? = null): RuntimeFault {
            val normalized = text.trim()
            val match = CODE_PREFIX.find(normalized)
            if (match == null) {
                return RuntimeFault(
                    code = NO_CODE,
                    rawMessage = normalized,
                    hint = "构建过程中出现意外错误，请导出诊断信息后反馈",
                    action = FaultAction.RETRY,
                    recoverable = true,
                    stageTitle = stageTitle,
                )
            }
            return fromCode(match.groupValues[1], normalized, stageTitle)
        }

        fun fromThrowable(error: Throwable, stageTitle: String? = null): RuntimeFault = when (error) {
            is RuntimeFault -> error
            // 构建请求未通过客户端校验（argv / 工作区相对路径 / 超时 / 环境变量形态）。
            is IllegalArgumentException -> RuntimeFault(
                code = NO_CODE,
                rawMessage = error.message ?: "IllegalArgumentException",
                hint = "构建请求参数不合法（命令参数或项目路径异常），请重新选择项目后再试",
                action = FaultAction.NONE,
                recoverable = false,
                stageTitle = stageTitle,
            )
            else -> fromMessage(error.message ?: error.javaClass.name, stageTitle)
        }

        /** 阶段以非零退出码结束（不属于契约错误码，保留退出码与阶段名）。 */
        fun stageFailed(stageTitle: String, exitCode: Int): RuntimeFault = RuntimeFault(
            code = NO_CODE,
            rawMessage = "exit code $exitCode",
            hint = "构建阶段「$stageTitle」未通过（退出码 $exitCode），请查看日志中的错误输出",
            action = FaultAction.RETRY,
            recoverable = true,
            stageTitle = stageTitle,
            exitCode = exitCode,
        )

        /** 构建器内部一致性守卫触发（不应出现；如实上报而不是显示成功）。 */
        fun internal(reason: String): RuntimeFault = RuntimeFault(
            code = NO_CODE,
            rawMessage = reason,
            hint = "构建流程异常结束（$reason），请导出诊断信息后反馈",
            action = FaultAction.RETRY,
            recoverable = true,
        )
    }
}
