package com.abyss.plugin.appbuilder.pipeline

import com.abyss.plugin.appbuilder.runtime.ArtifactInfo
import com.abyss.plugin.appbuilder.runtime.BuildAbortException
import com.abyss.plugin.appbuilder.runtime.BuildPlans
import com.abyss.plugin.appbuilder.runtime.ExecOutcome
import com.abyss.plugin.appbuilder.runtime.ExecRequest
import com.abyss.plugin.appbuilder.runtime.GrantPolicy
import com.abyss.plugin.appbuilder.runtime.LogBuffer
import com.abyss.plugin.appbuilder.runtime.OutputSink
import com.abyss.plugin.appbuilder.runtime.ProjectArchiveSource
import com.abyss.plugin.appbuilder.runtime.ProjectRef
import com.abyss.plugin.appbuilder.runtime.RuntimeBinding
import com.abyss.plugin.appbuilder.runtime.RuntimeBrokerPort
import com.abyss.plugin.appbuilder.runtime.RuntimeFault
import com.abyss.plugin.appbuilder.runtime.SessionClient
import java.io.ByteArrayOutputStream

/** 运行模式：增量（命中缓存即跳过）/ 全量（忽略缓存，但仍然写入缓存）。 */
enum class RunMode(val label: String) {
    INCREMENTAL("增量构建"),
    FULL("全量构建"),
}

/** 本次要执行的步骤范围。 */
sealed interface RunTarget {
    /** 全部步骤。 */
    data object ALL : RunTarget

    /** 仅这些步骤强制执行；它们依赖的步骤按「能从缓存放回就放回、否则照常执行」处理；其余跳过。 */
    data class ONLY(val stepIds: Set<String>) : RunTarget
}

data class RunOptions(
    val mode: RunMode = RunMode.INCREMENTAL,
    val target: RunTarget = RunTarget.ALL,
    /** 缓存键的盐：工具链 / 编排器版本等不在输入文件里的环境因素。 */
    val cacheSalt: String = "",
    /** 缓存占用上限（字节）；不超过 [MAX_CACHE_BYTES]。 */
    val cacheMaxBytes: Long = DEFAULT_CACHE_MAX_BYTES,
) {
    companion object {
        const val DEFAULT_CACHE_MAX_BYTES: Long = 64L * 1024 * 1024
        const val MAX_CACHE_MAX_BYTES: Long = 256L * 1024 * 1024
    }
}

/** 步骤在本次运行里的状态。 */
enum class StepState(val label: String) {
    PENDING("等待"),
    RUNNING("进行中"),
    DONE("已执行"),
    CACHED("命中缓存"),
    SKIPPED("已跳过"),
    FAILED("失败"),
}

/** 跳过原因。 */
enum class SkipReason(val label: String) {
    /** 前序步骤失败或本次运行已取消，未执行到。 */
    NOT_RUN("前序步骤未完成"),
    /** 执行条件不满足（没有任何输入文件）。 */
    CONDITION("条件不满足：没有输入文件"),
    /** 不在本次运行范围内（单步重跑）。 */
    OUT_OF_SCOPE("不在本次运行范围内"),
}

data class StepReport(
    val id: String,
    val title: String,
    /** DAG 层级：同层步骤互不依赖。 */
    val level: Int,
    val state: StepState,
    val skipReason: SkipReason? = null,
    val attempts: Int = 0,
    val exitCode: Int? = null,
    val durationMs: Long = 0,
    /** 计算出的缓存键（短形式只用于展示，这里是完整键）。 */
    val cacheKey: String? = null,
    val truncated: Boolean = false,
    /** 失败但被 continueOnError 容忍。 */
    val tolerated: Boolean = false,
    val fault: RuntimeFault? = null,
)

enum class PipelineOutcome(val label: String) {
    SUCCEEDED("成功"),
    FAILED("失败"),
    CANCELLED("已取消"),
}

/** 一次流水线运行的报告（可导出为 JSON；产物带 SHA-256 内容指纹）。 */
data class PipelineReport(
    val pipelineId: String,
    val pipelineTitle: String,
    val mode: RunMode,
    val target: String,
    val startedAtEpochMs: Long,
    val durationMs: Long,
    val outcome: PipelineOutcome,
    val steps: List<StepReport>,
    val cacheHits: Int,
    val cacheMisses: Int,
    val cacheStores: Int,
    val warnings: List<String>,
    val artifact: ArtifactInfo?,
    val failedStepId: String?,
    val fault: RuntimeFault?,
) {
    val executed: Int get() = steps.count { it.state == StepState.DONE }
    val toleratedFailures: Int get() = steps.count { it.tolerated }

    /** 一句话结论（界面与日志共用）。 */
    fun summary(): String {
        return buildList {
            add("${outcome.label} · ${formatDuration(durationMs)}")
            add("执行 $executed 步")
            add("命中缓存 $cacheHits 步")
            add("跳过 ${steps.count { it.state == StepState.SKIPPED }} 步")
            if (toleratedFailures > 0) add("$toleratedFailures 步失败但已容忍")
        }.joinToString(" · ")
    }

    companion object {
        fun formatDuration(ms: Long): String {
            val totalSeconds = ms / 1000
            return when {
                ms < 1000 -> "$ms 毫秒"
                totalSeconds < 60 -> "$totalSeconds 秒"
                else -> "${totalSeconds / 60} 分 ${totalSeconds % 60} 秒"
            }
        }
    }
}

/** 编排器对外的事件（界面按步骤 id 归约）。 */
sealed interface PipelineEvent {
    data class Started(
        val steps: List<StepReport>,
        val startedAtEpochMs: Long,
        val mode: RunMode,
        val target: RunTarget,
    ) : PipelineEvent

    data class StepStarted(val stepId: String, val attempt: Int, val cacheKey: String?) : PipelineEvent
    data class StepCached(val stepId: String, val cacheKey: String, val durationMs: Long) : PipelineEvent
    data class StepSkipped(val stepId: String, val reason: SkipReason) : PipelineEvent
    data class StepFinished(
        val stepId: String,
        val exitCode: Int,
        val durationMs: Long,
        val truncated: Boolean,
        val attempt: Int,
        val cacheKey: String?,
    ) : PipelineEvent

    data class StepFailed(
        val stepId: String,
        val fault: RuntimeFault,
        val attempt: Int,
        val durationMs: Long,
        val tolerated: Boolean,
    ) : PipelineEvent

    data class StepRetrying(val stepId: String, val attempt: Int, val delayMs: Long) : PipelineEvent
    data class Finished(val report: PipelineReport) : PipelineEvent
}

/**
 * 流水线编排器：申请会话 → 回灌缓存 → 按拓扑序逐步「指纹 → 查缓存 → 执行 → 存缓存」→ 回取产物 → 导出缓存。
 *
 * 纪律：
 *  - 一个运行 = 一次会话；会话关闭时工作区会被清理，所以缓存在结束时打包交给 [CacheSource] 保存、
 *    下次运行时回灌（内容寻址键保证回灌的旧条目最多未命中）；
 *  - 步骤命令是 argv 数组；缓存脚本正文恒定，参数只经位置参数传入；
 *  - 缓存相关的任何失败（指纹 / 放回 / 存入 / 导入导出）都只降级为「未命中 + 提示」，不会让构建失败，
 *    也不会把失败显示成成功；
 *  - 取消 = 关闭会话终止当前命令，结果记为已取消。
 */
class PipelineRunner(
    private val broker: RuntimeBrokerPort,
    private val logs: LogBuffer,
    private val archiveSource: ProjectArchiveSource,
    private val cacheSource: CacheSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    /** 缓存的保存与读取（实现在 App 进程的私有目录；测试用内存实现）。 */
    interface CacheSource {
        fun readCache(project: ProjectRef): ByteArray?
        fun writeCache(project: ProjectRef, bytes: ByteArray)
    }

    interface Listener {
        fun onEvent(event: PipelineEvent) {}

        /** 构建产物（成功时调用一次；调用方负责落盘）。 */
        fun onArtifact(fileName: String, bytes: ByteArray) {}
    }

    private class CancelledSignal : Exception()

    @Volatile
    var cancelRequested: Boolean = false
        private set

    @Volatile
    private var active: BoundSession? = null

    /** 请求取消：关闭会话以终止正在执行的命令；尚未开始的步骤不再执行。 */
    fun cancel() {
        cancelRequested = true
        val session = active ?: return
        try {
            session.port.close(CLOSE_CANCEL, session.token)
        } catch (error: Exception) {
            logs.appendSystem(SYSTEM_STAGE, "取消时关闭会话未成功（已记录）：${error.message}", clock())
        }
    }

    /** 同步执行一次流水线（调用方放在后台线程）。 */
    fun run(project: ProjectRef, pipeline: PipelineSpec, options: RunOptions, listener: Listener) {
        cancelRequested = false
        val startedAt = clock()
        val warnings = ArrayList<String>()
        var cacheHits = 0
        var cacheMisses = 0
        var cacheStores = 0

        val plan = try {
            PipelinePlanner.plan(pipeline)
        } catch (error: IllegalArgumentException) {
            val fault = RuntimeFault.internal("流水线定义不合法：${error.message}")
            logs.appendSystem(SYSTEM_STAGE, "流水线定义不合法：${error.message}", startedAt)
            listener.onEvent(
                PipelineEvent.Finished(
                    PipelineReport(
                        pipelineId = pipeline.id, pipelineTitle = pipeline.title, mode = options.mode,
                        target = describeTarget(options.target), startedAtEpochMs = startedAt, durationMs = 0,
                        outcome = PipelineOutcome.FAILED, steps = emptyList(), cacheHits = 0, cacheMisses = 0,
                        cacheStores = 0, warnings = emptyList(), artifact = null, failedStepId = null, fault = fault,
                    ),
                ),
            )
            return
        }
        val reports = plan.order.map { StepReport(it.id, it.title, plan.level(it.id), StepState.PENDING) }.toMutableList()
        val indexOf = plan.order.withIndex().associate { it.value.id to it.index }
        listener.onEvent(PipelineEvent.Started(reports.toList(), startedAt, options.mode, options.target))

        var outcome = PipelineOutcome.SUCCEEDED
        var failedStepId: String? = null
        var fault: RuntimeFault? = null
        var artifact: ArtifactInfo? = null
        var runningStepId: String? = null
        var session: BoundSession? = null
        try {
            val bound = openSession()
            session = bound
            active = bound
            val archive = archiveSource.readArchive(project)
            bound.port.writeFile(BuildPlans.PROJECT_ARCHIVE, archive, bound.tokenFor(clock()))
            logs.appendSystem(SYSTEM_STAGE, "项目「${project.displayName}」已写入工作区（${archive.size} 字节）", clock())

            // 缓存回灌（增量 / 单步重跑都需要；全量构建只写不读，不回灌）。
            if (options.mode == RunMode.INCREMENTAL) {
                val blob = cacheSource.readCache(project)
                if (blob != null && blob.isNotEmpty()) {
                    bound.port.writeFile(PipelineScripts.CACHE_ARCHIVE, blob, bound.tokenFor(clock()))
                    val imported = helper(bound, STAGE_CACHE, PipelineScripts.CACHE_IMPORT, emptyList(), 300)
                    if (imported.exitCode != 0) {
                        warnings += "缓存回灌失败，本次按无缓存执行（详见日志）"
                    } else {
                        logs.appendSystem(STAGE_CACHE, "已回灌上次保存的缓存（${blob.size} 字节）", clock())
                    }
                }
                if (options.cacheMaxBytes > 0) {
                    helper(bound, STAGE_CACHE, PipelineScripts.PRUNE, listOf((options.cacheMaxBytes / 1024).toString()), 120)
                }
            }

            val targets = when (val target = options.target) {
                RunTarget.ALL -> plan.order.map { it.id }.toSet()
                is RunTarget.ONLY -> target.stepIds
            }
            val scope = targets + plan.prerequisitesOfAll(targets)

            for (step in plan.order) {
                val index = indexOf.getValue(step.id)
                if (cancelRequested) throw CancelledSignal()
                if (step.id !in scope) {
                    reports[index] = reports[index].copy(state = StepState.SKIPPED, skipReason = SkipReason.OUT_OF_SCOPE)
                    listener.onEvent(PipelineEvent.StepSkipped(step.id, SkipReason.OUT_OF_SCOPE))
                    continue
                }
                val listing = if (step.inputs.isEmpty()) "" else fingerprint(bound, step, warnings)
                if (step.condition == StepCondition.INPUTS_EXIST && listing.isNullOrEmpty()) {
                    reports[index] = reports[index].copy(state = StepState.SKIPPED, skipReason = SkipReason.CONDITION)
                    listener.onEvent(PipelineEvent.StepSkipped(step.id, SkipReason.CONDITION))
                    continue
                }
                val cacheKey = if (step.cacheable && listing != null) {
                    CacheKeys.cacheKey(step, CacheKeys.inputDigest(listing), options.cacheSalt)
                } else {
                    null
                }
                val forced = options.target is RunTarget.ONLY && step.id in targets
                if (cacheKey != null && !forced && options.mode == RunMode.INCREMENTAL) {
                    val restored = helper(bound, STAGE_CACHE, PipelineScripts.RESTORE, listOf(cacheKey), 300)
                    if (restored.exitCode == 0) {
                        cacheHits++
                        val duration = clock() - startedAt
                        reports[index] = reports[index].copy(state = StepState.CACHED, cacheKey = cacheKey, attempts = 0)
                        listener.onEvent(PipelineEvent.StepCached(step.id, cacheKey, duration))
                        logs.appendSystem(step.id, "命中缓存，跳过执行：${step.title}（${CacheKeys.short(cacheKey)}）", clock())
                        continue
                    }
                    cacheMisses++
                } else if (cacheKey != null) {
                    cacheMisses++
                }

                runningStepId = step.id
                var attempt = 0
                var grantRetried = false
                while (true) {
                    if (cancelRequested) throw CancelledSignal()
                    attempt++
                    listener.onEvent(PipelineEvent.StepStarted(step.id, attempt, cacheKey))
                    val stepStarted = clock()
                    try {
                        val capture = execStep(bound, step)
                        val duration = clock() - stepStarted
                        reports[index] = reports[index].copy(
                            state = StepState.DONE, attempts = attempt, exitCode = 0, durationMs = duration,
                            cacheKey = cacheKey, truncated = capture.truncated,
                        )
                        listener.onEvent(
                            PipelineEvent.StepFinished(step.id, 0, duration, capture.truncated, attempt, cacheKey),
                        )
                        if (capture.truncated) warnings += "步骤「${step.title}」的输出超过上限被截断，日志不完整"
                        if (cacheKey != null) {
                            val stored = helper(bound, STAGE_CACHE, PipelineScripts.STORE, listOf(cacheKey) + step.outputs, 300)
                            when (stored.exitCode) {
                                0 -> cacheStores++
                                PipelineScripts.EXIT_NO_CACHE_ENTRY -> warnings += "步骤「${step.title}」声明了输出但没有产生文件，未写入缓存"
                                else -> warnings += "步骤「${step.title}」的输出写入缓存失败（退出码 ${stored.exitCode}）"
                            }
                        }
                        break
                    } catch (abort: BuildAbortException) {
                        if (abort.fault.code == CODE_GRANT_EXPIRED && !grantRetried) {
                            grantRetried = true
                            logs.appendSystem(step.id, "会话授权已过期，重新申请后重试本步骤", clock())
                            bound.refreshGrant()
                            attempt--
                            continue
                        }
                        if (cancelRequested) throw CancelledSignal()
                        val duration = clock() - stepStarted
                        val current = abort.fault
                        if (attempt <= step.retries) {
                            val delay = retryDelayMs(attempt)
                            logs.appendSystem(step.id, "步骤「${step.title}」第 $attempt 次执行失败，${delay / 1000} 秒后重试", clock())
                            listener.onEvent(PipelineEvent.StepRetrying(step.id, attempt, delay))
                            if (!cancelRequested) sleeper(delay)
                            continue
                        }
                        val tolerated = step.continueOnError
                        reports[index] = reports[index].copy(
                            state = StepState.FAILED, attempts = attempt, exitCode = current.exitCode, durationMs = duration,
                            cacheKey = cacheKey, tolerated = tolerated, fault = current,
                        )
                        listener.onEvent(PipelineEvent.StepFailed(step.id, current, attempt, duration, tolerated))
                        if (!tolerated) {
                            outcome = PipelineOutcome.FAILED
                            failedStepId = step.id
                            fault = current
                        }
                        break
                    }
                }
                runningStepId = null
                if (outcome == PipelineOutcome.FAILED) break
            }

            if (outcome == PipelineOutcome.SUCCEEDED && pipeline.hasArtifact) {
                val located = helper(bound, STAGE_LOCATE, PipelineScripts.LOCATE, listOf(pipeline.artifact), 120)
                val relative = located.stdout.lines().map { it.trim().removePrefix("./") }.firstOrNull { it.isNotBlank() }
                if (relative == null) {
                    // 全量运行找不到产物是失败；单步重跑的范围里可能本来就不含产出产物的步骤，只提示。
                    if (options.target == RunTarget.ALL) throw BuildAbortException(RuntimeFault.fromCode(CODE_FILE_NOT_FOUND))
                    warnings += "本次运行的步骤范围内没有产生产物（产物模式：${pipeline.artifact}）"
                } else {
                    if (relative.startsWith("/") || ".." in relative.split('/', '\\')) {
                        throw BuildAbortException(RuntimeFault.fromCode(CODE_PATH_TRAVERSAL, relative))
                    }
                    val bytes = bound.port.readFile(relative, bound.tokenFor(clock()))
                    if (bytes.isEmpty()) throw BuildAbortException(RuntimeFault.fromCode(CODE_ARTIFACT_EMPTY))
                    val fileName = relative.substringAfterLast('/')
                    listener.onArtifact(fileName, bytes)
                    artifact = ArtifactInfo(fileName, bytes.size.toLong(), CacheKeys.sha256Hex(bytes))
                }
            }
        } catch (signal: CancelledSignal) {
            outcome = PipelineOutcome.CANCELLED
        } catch (error: Exception) {
            outcome = PipelineOutcome.FAILED
            fault = (error as? BuildAbortException)?.fault ?: RuntimeFault.fromThrowable(error)
            if (failedStepId == null) failedStepId = runningStepId
            logs.appendSystem(SYSTEM_STAGE, "流水线失败：${fault.diagnosticLine()}", clock())
        } finally {
            // 导出缓存：只在本次有新写入时保存；失败只记提示。
            val bound = session
            if (bound != null && cacheStores > 0) {
                try {
                    val exported = helper(bound, STAGE_CACHE, PipelineScripts.CACHE_EXPORT, emptyList(), 300)
                    if (exported.exitCode == 0 && exported.stdout.trim() == "ok") {
                        val bytes = bound.port.readFile(PipelineScripts.CACHE_ARCHIVE, bound.tokenFor(clock()))
                        cacheSource.writeCache(project, bytes)
                        logs.appendSystem(STAGE_CACHE, "缓存已保存（${bytes.size} 字节）", clock())
                    } else {
                        warnings += "缓存导出失败，下次运行无法命中缓存（详见日志）"
                    }
                } catch (error: Exception) {
                    warnings += "缓存导出失败，下次运行无法命中缓存：${error.message}"
                }
            }
            closeQuietly(session)
            active = null
        }

        // 未执行的步骤按原因收尾。
        for (index in reports.indices) {
            if (reports[index].state == StepState.PENDING || reports[index].state == StepState.RUNNING) {
                reports[index] = reports[index].copy(state = StepState.SKIPPED, skipReason = SkipReason.NOT_RUN)
            }
        }
        val report = PipelineReport(
            pipelineId = pipeline.id,
            pipelineTitle = pipeline.title,
            mode = options.mode,
            target = describeTarget(options.target),
            startedAtEpochMs = startedAt,
            durationMs = clock() - startedAt,
            outcome = outcome,
            steps = reports.toList(),
            cacheHits = cacheHits,
            cacheMisses = cacheMisses,
            cacheStores = cacheStores,
            warnings = warnings.toList(),
            artifact = artifact,
            failedStepId = failedStepId,
            fault = fault,
        )
        logs.appendSystem(SYSTEM_STAGE, "流水线结束：${report.summary()}", clock())
        listener.onEvent(PipelineEvent.Finished(report))
    }

    /** 输入指纹；失败时返回 null（调用方按「无缓存」处理）。 */
    private fun fingerprint(bound: BoundSession, step: StepSpec, warnings: MutableList<String>): String? {
        val args = ArrayList<String>(step.inputs.size + step.exclude.size + 1)
        args += step.inputs
        if (step.exclude.isNotEmpty()) {
            args += "--"
            args += step.exclude
        }
        val result = helper(bound, STAGE_FINGERPRINT, PipelineScripts.FINGERPRINT, args, 600)
        if (result.exitCode != 0) {
            warnings += "步骤「${step.title}」的输入指纹计算失败（退出码 ${result.exitCode}），本次不使用缓存"
            return null
        }
        if (result.truncated) {
            warnings += "步骤「${step.title}」的输入清单超过上限，本次不使用缓存"
            return null
        }
        return result.stdout
    }

    private fun helper(bound: BoundSession, stage: String, script: String, args: List<String>, timeoutSec: Int): HelperResult {
        val capture = StageCapture(logs, stage, clock, HELPER_CAPTURE_LIMIT_BYTES)
        val outcome = bound.port.exec(
            ExecRequest(
                argv = PipelineScripts.argv(script, args),
                cwd = "",
                timeoutSec = timeoutSec,
                stage = stage,
            ),
            bound.tokenFor(clock()),
            capture,
        )
        val truncated = capture.truncated || outcome.truncated
        capture.finish()
        return HelperResult(outcome.exitCode, capture.text(), truncated)
    }

    private fun execStep(session: BoundSession, step: StepSpec): StageCapture {
        logs.appendSystem(step.id, "开始：${step.title}", clock())
        val capture = StageCapture(logs, step.id, clock, STEP_CAPTURE_LIMIT_BYTES)
        session.state = SessionClient.transition(session.state, SessionClient.Event.EXEC_STARTED)
        try {
            val request = ExecRequest(
                argv = step.argv,
                cwd = step.cwd,
                env = step.env,
                timeoutSec = step.timeoutSec,
                stage = step.id,
            )
            val outcome = session.port.exec(request, session.tokenFor(clock()), capture)
            capture.truncated = outcome.truncated
            capture.finish()
            session.state = SessionClient.transition(session.state, SessionClient.Event.EXEC_DONE)
            if (!outcome.succeeded) {
                throw BuildAbortException(RuntimeFault.stageFailed(step.title, outcome.exitCode))
            }
            logs.appendSystem(step.id, "完成：${step.title}（${outcome.durationMs} 毫秒）", clock())
            return capture
        } catch (error: Exception) {
            if (session.state == SessionClient.State.BUSY) {
                session.state = SessionClient.transition(session.state, SessionClient.Event.EXEC_DONE)
            }
            capture.finish()
            val fault = when (error) {
                is BuildAbortException -> error.fault
                else -> RuntimeFault.fromThrowable(error, step.title)
            }
            logs.appendSystem(step.id, "失败：${step.title} —— ${fault.diagnosticLine()}", clock())
            throw BuildAbortException(fault)
        }
    }

    private class HelperResult(val exitCode: Int, val stdout: String, val truncated: Boolean)

    private fun openSession(): BoundSession {
        val opening = SessionClient.transition(SessionClient.State.IDLE, SessionClient.Event.OPEN)
        val binding = broker.openSession()
        return when (binding) {
            is RuntimeBinding.Denied -> {
                SessionClient.transition(opening, SessionClient.Event.FAILED)
                throw BuildAbortException(RuntimeFault.fromCode(binding.code, binding.humanReason))
            }
            is RuntimeBinding.Authorized -> {
                SessionClient.transition(opening, SessionClient.Event.OPENED)
                logs.appendSystem(SYSTEM_STAGE, "会话已开启（${binding.sessionId}）", clock())
                BoundSession(binding, broker)
            }
        }
    }

    private fun closeQuietly(session: BoundSession?) {
        if (session == null) return
        try {
            session.port.close(CLOSE_FINISHED, session.token)
        } catch (error: Exception) {
            logs.appendSystem(SYSTEM_STAGE, "关闭会话未成功（已记录）：${error.message}", clock())
        }
    }

    private class BoundSession(
        private val binding: RuntimeBinding.Authorized,
        private val broker: RuntimeBrokerPort,
    ) {
        var state: SessionClient.State = SessionClient.State.READY

        @Volatile
        var token: GrantPolicy.GrantToken = binding.grant

        val port get() = binding.session

        fun tokenFor(nowEpochMs: Long): GrantPolicy.GrantToken {
            if (GrantPolicy.shouldRefresh(token, nowEpochMs)) refreshGrant()
            return token
        }

        fun refreshGrant() {
            token = broker.renewGrant(binding.sessionId)
        }
    }

    /** 输出收集：全部写入日志缓冲，并保留标准输出正文供脚本结果解析（超过上限时 truncated 由调用方置位）。 */
    private class StageCapture(
        private val logs: LogBuffer,
        private val stage: String,
        private val clock: () -> Long,
        private val limitBytes: Int,
    ) : OutputSink {
        private val buffer = ByteArrayOutputStream()

        var truncated: Boolean = false

        override fun onChunk(chunk: ByteArray, isError: Boolean) {
            logs.onChunk(chunk, isError, stage, clock())
            if (isError) return
            synchronized(buffer) {
                if (buffer.size() + chunk.size > limitBytes) {
                    truncated = true
                    return
                }
                buffer.write(chunk)
            }
        }

        fun finish() {
            logs.flush(stage, clock())
        }

        fun text(): String = synchronized(buffer) { String(buffer.toByteArray(), Charsets.UTF_8) }
    }

    companion object {
        const val SYSTEM_STAGE: String = "system"
        const val STAGE_CACHE: String = "cache"
        const val STAGE_FINGERPRINT: String = "fingerprint"
        const val STAGE_LOCATE: String = "locate"
        const val CLOSE_CANCEL: String = "user_cancel"
        const val CLOSE_FINISHED: String = "pipeline_finished"

        /** 缓存脚本输出上限（指纹清单按 4000 个文件 × 约 100 字节估算）。 */
        const val HELPER_CAPTURE_LIMIT_BYTES: Int = 1024 * 1024
        const val STEP_CAPTURE_LIMIT_BYTES: Int = 256 * 1024

        private const val CODE_GRANT_EXPIRED = "E_GRANT_EXPIRED"
        private const val CODE_ARTIFACT_EMPTY = "E_ARTIFACT_EMPTY"
        private const val CODE_FILE_NOT_FOUND = "E_FILE_NOT_FOUND"
        private const val CODE_PATH_TRAVERSAL = "E_PATH_TRAVERSAL"

        /** 第 n 次失败后的退避（毫秒）：2, 4, 8 … 秒，上限 30 秒。 */
        fun retryDelayMs(failedAttempt: Int): Long = (1000L shl failedAttempt.coerceIn(0, 10)).coerceAtMost(30_000L)

        fun describeTarget(target: RunTarget): String = when (target) {
            RunTarget.ALL -> "全部步骤"
            is RunTarget.ONLY -> "仅：" + target.stepIds.joinToString("、")
        }
    }
}
