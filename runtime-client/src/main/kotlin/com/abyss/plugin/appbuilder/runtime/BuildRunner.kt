package com.abyss.plugin.appbuilder.runtime

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** 项目归档来源：把已选项目读成 zip 字节（Android 侧由适配层遍历目录树实现）。 */
fun interface ProjectArchiveSource {
    fun readArchive(project: ProjectRef): ByteArray
}

/** 构建编排中途终止（携带已归一化的故障）。 */
class BuildAbortException(val fault: RuntimeFault) : Exception(fault.rawMessage)

/**
 * 一次构建的编排器：申请会话 → 导入项目 → 逐阶段 exec（argv 数组）→ 收集输出 → 汇总结果。
 *
 * 纪律：
 *  - 一个构建 = 一次会话；每个阶段前按需让主壳重新签发授权（授权不缓存、不延期）；
 *  - exec 的退出码为 0 才算该阶段成功；输出被截断只作为提示保留，不改判结果；
 *  - 任何失败都以 [BuilderEvent.BuildFailed] 如实上报（不吞异常、不把失败显示成成功）；
 *  - 「取消」= 关闭会话（终止进程树），当前阶段结束后生效，结果记为已取消而非失败。
 */
class BuildRunner(
    private val broker: RuntimeBrokerPort,
    private val logs: LogBuffer,
    private val archiveSource: ProjectArchiveSource,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    interface Listener {
        fun onEvent(event: BuilderEvent) {}

        /** 构建产物（成功时调用一次；调用方负责落盘）。 */
        fun onArtifact(fileName: String, bytes: ByteArray) {}
    }

    /** 用户取消后用于区分「已取消」与「失败」的内部信号。 */
    private class CancelledSignal : Exception()

    @Volatile
    var cancelRequested: Boolean = false
        private set

    @Volatile
    private var active: BoundSession? = null

    /** 请求取消：关闭会话以终止正在执行的命令；尚未开始的阶段不再执行。 */
    fun cancel() {
        cancelRequested = true
        val session = active ?: return
        try {
            session.port.close(CLOSE_CANCEL, session.token)
        } catch (error: Exception) {
            logs.appendSystem(SYSTEM_STAGE, "取消时关闭会话未成功（已记录）：${error.message}", clock())
        }
    }

    /** 同步执行一次构建（调用方放在后台线程）；结果经 [Listener] 的 events 回传。 */
    fun run(project: ProjectRef, path: BuildPath, options: BuildOptions, listener: Listener) {
        cancelRequested = false
        val stages = BuildPlans.provisioningStages(path, options) + BuildPlans.stagesFor(path, options)
        val startedAt = clock()
        listener.onEvent(
            BuilderEvent.BuildStarted(stages.map { StageProgress(it.id, it.title) }, startedAt, path),
        )
        val warnings = mutableListOf<String>()
        var stageIndex: Int? = null
        var session: BoundSession? = null
        try {
            val bound = openSession()
            session = bound
            active = bound
            val archive = archiveSource.readArchive(project)
            bound.port.writeFile(BuildPlans.PROJECT_ARCHIVE, archive, bound.tokenFor(clock()))
            logs.appendSystem(
                SYSTEM_STAGE,
                "项目「${project.displayName}」已写入工作区（${archive.size} 字节）",
                clock(),
            )

            var locateOutput: StageCapture? = null
            for (index in stages.indices) {
                val stage = stages[index]
                stageIndex = index
                if (cancelRequested) throw CancelledSignal()
                var grantRetried = false
                while (true) {
                    try {
                        val capture = execStage(bound, stage, index, listener)
                        if (capture.truncated) {
                            warnings += "阶段「${stage.title}」的输出超过上限被截断，日志不完整"
                        }
                        if (stage.id == BuildPlans.STAGE_LOCATE) locateOutput = capture
                        break
                    } catch (abort: BuildAbortException) {
                        // 授权过期：重新走主壳签发后重试本阶段一次（旧授权不延期）。
                        if (abort.fault.code == CODE_GRANT_EXPIRED && !grantRetried) {
                            grantRetried = true
                            logs.appendSystem(stage.id, "会话授权已过期，重新申请后重试本阶段", clock())
                            bound.refreshGrant()
                            continue
                        }
                        throw abort
                    }
                }
            }
            stageIndex = null
            val artifactRelative = resolveArtifact(path, options.variant, locateOutput)
            val bytes = bound.port.readFile(artifactRelative, bound.tokenFor(clock()))
            if (bytes.isEmpty()) throw BuildAbortException(RuntimeFault.fromCode(CODE_ARTIFACT_EMPTY))
            val fileName = artifactRelative.substringAfterLast('/')
            listener.onArtifact(fileName, bytes)
            listener.onEvent(
                BuilderEvent.BuildSucceeded(
                    artifact = ArtifactInfo(fileName, bytes.size.toLong(), sha256Hex(bytes)),
                    durationMs = clock() - startedAt,
                    warnings = warnings.toList(),
                ),
            )
        } catch (signal: CancelledSignal) {
            listener.onEvent(BuilderEvent.BuildCancelled(stageIndex, null, clock() - startedAt))
        } catch (error: Exception) {
            val fault = when (error) {
                is BuildAbortException -> error.fault
                else -> RuntimeFault.fromThrowable(error)
            }
            logs.appendSystem(SYSTEM_STAGE, "构建失败：${fault.diagnosticLine()}", clock())
            listener.onEvent(BuilderEvent.BuildFailed(fault, stageIndex, null, clock() - startedAt))
        } finally {
            closeQuietly(session)
            active = null
        }
    }

    private fun execStage(
        session: BoundSession,
        stage: BuildStage,
        index: Int,
        listener: Listener,
    ): StageCapture {
        listener.onEvent(BuilderEvent.StageStarted(index))
        logs.appendSystem(stage.id, "开始：${stage.title}", clock())
        val capture = StageCapture(logs, stage.id, clock)
        session.state = SessionClient.transition(session.state, SessionClient.Event.EXEC_STARTED)
        try {
            val request = ExecRequest(
                argv = stage.argv,
                cwd = stage.cwd,
                env = stage.env,
                timeoutSec = stage.timeoutSec,
                stage = stage.id,
            )
            val outcome = session.port.exec(request, session.tokenFor(clock()), capture)
            capture.truncated = outcome.truncated
            capture.finish()
            session.state = SessionClient.transition(session.state, SessionClient.Event.EXEC_DONE)
            if (!outcome.succeeded) {
                throw BuildAbortException(RuntimeFault.stageFailed(stage.title, outcome.exitCode))
            }
            listener.onEvent(
                BuilderEvent.StageFinished(index, outcome.exitCode, outcome.durationMs, outcome.truncated),
            )
            logs.appendSystem(stage.id, "完成：${stage.title}（${outcome.durationMs} 毫秒）", clock())
            return capture
        } catch (error: Exception) {
            if (session.state == SessionClient.State.BUSY) {
                session.state = SessionClient.transition(session.state, SessionClient.Event.EXEC_DONE)
            }
            capture.finish()
            val fault = when (error) {
                is BuildAbortException -> error.fault
                else -> RuntimeFault.fromThrowable(error, stage.title)
            }
            logs.appendSystem(stage.id, "失败：${stage.title} —— ${fault.diagnosticLine()}", clock())
            listener.onEvent(BuilderEvent.StageFailed(index))
            if (cancelRequested) throw CancelledSignal()
            throw BuildAbortException(fault)
        }
    }

    /**
     * 产物在工作区内的相对路径。readFile 以**工作区根**为基准，而构建阶段都在 `project/` 里执行，
     * 所以一律补上工程目录前缀 —— 此前直接用阶段内的相对路径去读，永远读到工作区根下不存在的文件。
     * 路径一 / 二为固定路径；路径三取「定位产物」阶段的输出（优先当前构建类型的目录）。
     */
    private fun resolveArtifact(path: BuildPath, variant: BuildVariant, locateOutput: StageCapture?): String {
        if (path == BuildPath.AAPT2_SHELL) return "${BuildPlans.PROJECT_DIR}/${BuildPlans.FIXED_ARTIFACT}"
        val candidates = locateOutput?.stdoutLines().orEmpty()
            .map { it.trim().removePrefix("./") }
            .filter { it.endsWith(".apk") }
        val relative = candidates.firstOrNull { it.contains("/${variant.outputDirName}/") }
            ?: candidates.firstOrNull()
            ?: throw BuildAbortException(RuntimeFault.fromCode(CODE_FILE_NOT_FOUND))
        if (relative.startsWith("/") || ".." in relative.split('/', '\\')) {
            throw BuildAbortException(RuntimeFault.fromCode(CODE_PATH_TRAVERSAL, relative))
        }
        return "${BuildPlans.PROJECT_DIR}/$relative"
    }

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

    /** 已开启的会话：持有受限句柄与当前授权，并按既有会话状态机 / 授权策略推进。 */
    private class BoundSession(
        private val binding: RuntimeBinding.Authorized,
        private val broker: RuntimeBrokerPort,
    ) {
        var state: SessionClient.State = SessionClient.State.READY

        @Volatile
        var token: GrantPolicy.GrantToken = binding.grant

        val port: SessionPort get() = binding.session

        /** 临近过期（到期前 30 秒）先让主壳重新签发，再用于本次调用。 */
        fun tokenFor(nowEpochMs: Long): GrantPolicy.GrantToken {
            if (GrantPolicy.shouldRefresh(token, nowEpochMs)) refreshGrant()
            return token
        }

        fun refreshGrant() {
            token = broker.renewGrant(binding.sessionId)
        }
    }

    /** 单个阶段的输出收集：全部写入日志缓冲，另保留标准输出尾部供「定位产物」解析。 */
    private class StageCapture(
        private val logs: LogBuffer,
        private val stageId: String,
        private val clock: () -> Long,
    ) : OutputSink {
        private val stdoutTail = ByteArrayOutputStream()

        /** 结果里的 truncated 标记由编排器在拿到结果后写入。 */
        var truncated: Boolean = false

        override fun onChunk(chunk: ByteArray, isError: Boolean) {
            logs.onChunk(chunk, isError, stageId, clock())
            if (isError) return
            synchronized(stdoutTail) {
                val size = stdoutTail.size()
                if (size + chunk.size > TAIL_LIMIT_BYTES) {
                    val all = stdoutTail.toByteArray()
                    val keep = all.copyOfRange(all.size / 2, all.size)
                    stdoutTail.reset()
                    stdoutTail.write(keep)
                }
                stdoutTail.write(chunk)
            }
        }

        fun finish() {
            logs.flush(stageId, clock())
        }

        fun stdoutLines(): List<String> =
            synchronized(stdoutTail) { String(stdoutTail.toByteArray(), Charsets.UTF_8).lines() }
    }

    companion object {
        const val SYSTEM_STAGE: String = "system"
        const val CLOSE_CANCEL: String = "user_cancel"
        const val CLOSE_FINISHED: String = "build_finished"

        private const val CODE_GRANT_EXPIRED = "E_GRANT_EXPIRED"
        private const val CODE_ARTIFACT_EMPTY = "E_ARTIFACT_EMPTY"
        private const val CODE_FILE_NOT_FOUND = "E_FILE_NOT_FOUND"
        private const val CODE_PATH_TRAVERSAL = "E_PATH_TRAVERSAL"
        private const val TAIL_LIMIT_BYTES = 64 * 1024

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
