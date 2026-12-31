package com.abyss.plugin.appbuilder.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

/** 三路径阶段编排：只有 argv 数组，阶段标签与进度一一对应。 */
class BuildPlansTest {

    @Test
    fun `三条路径都是 argv 数组 - 阶段 id 唯一且都能通过客户端校验`() {
        BuildPath.entries.forEach { path ->
            val stages = BuildPlans.stagesFor(path, BuildOptions())
            assertTrue(path.name, stages.size >= 2)
            assertEquals(stages.map { it.id }.distinct(), stages.map { it.id })
            stages.forEach { stage ->
                assertTrue(stage.argv.isNotEmpty())
                assertTrue(stage.argv.none { it.isBlank() })
                ExecRequest(
                    argv = stage.argv,
                    cwd = stage.cwd,
                    env = stage.env,
                    timeoutSec = stage.timeoutSec,
                    stage = stage.id,
                )
            }
        }
        assertEquals(BuildPath.AAPT2_SHELL, BuildPath.fromId("path.aapt2-shell"))
        assertNull(BuildPath.fromId("path.unknown"))
    }

    @Test
    fun `Gradle 路径 - 构建类型与堆上限进入命令与环境`() {
        val debug = BuildPlans.stagesFor(BuildPath.GRADLE, BuildOptions()).first { it.id == "assemble" }
        assertTrue(debug.argv.contains("assembleDebug"))
        // 堆上限经 -Dorg.gradle.jvmargs 传给构建 JVM（GRADLE_OPTS 只作用于客户端，此前滑块形同虚设）
        assertTrue(debug.argv.contains("-Dorg.gradle.jvmargs=-Xmx1024m"))
        assertNull(debug.env["GRADLE_OPTS"])
        assertFalse(debug.argv.contains("--info"))

        val release = BuildPlans.stagesFor(
            BuildPath.GRADLE,
            BuildOptions(variant = BuildVariant.RELEASE, heapMb = BuildOptions.MAX_HEAP_MB, verboseLogs = true),
        ).first { it.id == "assemble" }
        assertTrue(release.argv.contains("assembleRelease"))
        assertTrue(release.argv.contains("--info"))
        assertTrue(release.argv.contains("-Dorg.gradle.jvmargs=-Xmx2048m"))
    }

    @Test
    fun `路径一与二产出固定产物 - 路径三靠定位阶段`() {
        val gradle = BuildPlans.stagesFor(BuildPath.GRADLE, BuildOptions())
        assertEquals(BuildPlans.STAGE_LOCATE, gradle.last().id)
        // 路径一：先从 PyPI 安装 Anpyra（apk 源只给 Python 与 pip），产物文件名随工程而定 —— 同样靠定位阶段
        val anpyra = BuildPlans.stagesFor(BuildPath.ANPYRA, BuildOptions())
        assertEquals(listOf("install-tool", "build", BuildPlans.STAGE_LOCATE), anpyra.drop(1).map { it.id })
        assertTrue(anpyra.first { it.id == "install-tool" }.argv.contains("anpyra"))
        assertNull(BuildPlans.stagesFor(BuildPath.AAPT2_SHELL, BuildOptions()).firstOrNull { it.id == BuildPlans.STAGE_LOCATE })
        assertTrue(BuildPlans.stagesFor(BuildPath.AAPT2_SHELL, BuildOptions()).first { it.id == "link" }.argv.contains("--debug-mode"))
    }
}

/** 状态归约（纯函数）。 */
class BuilderReducerTest {

    private val ready = RuntimeStatus.Ready(pluginVersion = "0.4.0", checkedAtEpochMs = 1L)

    private fun building(): BuilderState {
        val stages = listOf(
            StageProgress("import", "导入项目"),
            StageProgress("assemble", "编译与打包"),
            StageProgress("locate", "定位产物"),
        )
        var s = BuilderState(runtime = ready, project = ProjectRef("Demo", "content://tree/1"))
        s = BuilderReducer.reduce(s, BuilderEvent.BuildStarted(stages, 100L, BuildPath.GRADLE))
        return s
    }

    @Test
    fun `正常流 - 阶段逐个完成后才得到成功结果`() {
        var s = building()
        s = BuilderReducer.reduce(s, BuilderEvent.StageStarted(0))
        assertEquals(StageStatus.RUNNING, s.build!!.stages[0].status)
        s = BuilderReducer.reduce(s, BuilderEvent.StageFinished(0, 0, 10, false))
        s = BuilderReducer.reduce(s, BuilderEvent.StageStarted(1))
        assertEquals(1f / 3f, s.build!!.fraction, 0.0001f)
        s = BuilderReducer.reduce(s, BuilderEvent.StageFinished(1, 0, 20, true))
        assertTrue(s.build!!.stages[1].truncated)
        s = BuilderReducer.reduce(s, BuilderEvent.StageStarted(2))
        s = BuilderReducer.reduce(s, BuilderEvent.StageFinished(2, 0, 5, false))
        assertNull(s.result)
        s = BuilderReducer.reduce(
            s,
            BuilderEvent.BuildSucceeded(ArtifactInfo("a.apk", 10, "ff"), 35, listOf("输出被截断")),
        )
        assertNull(s.build)
        val result = s.result as BuildResult.Success
        assertEquals("a.apk", result.artifact.fileName)
        assertEquals(35L, result.durationMs)
        assertEquals(listOf("输出被截断"), result.warnings)
        assertTrue(s.canStartBuild)
    }

    @Test
    fun `阶段未全部完成时收到成功事件 - 按失败处理而不是显示成功`() {
        var s = building()
        s = BuilderReducer.reduce(s, BuilderEvent.StageStarted(0))
        s = BuilderReducer.reduce(s, BuilderEvent.BuildSucceeded(ArtifactInfo("a.apk", 10, "ff"), 1, emptyList()))
        assertNull(s.build)
        val result = s.result as BuildResult.Failure
        assertEquals(RuntimeFault.NO_CODE, result.fault.code)
        assertEquals(1L, result.durationMs)
    }

    @Test
    fun `阶段失败后收尾 - 结果保留退出码与阶段名`() {
        var s = building()
        s = BuilderReducer.reduce(s, BuilderEvent.StageStarted(0))
        s = BuilderReducer.reduce(s, BuilderEvent.StageStarted(1))
        s = BuilderReducer.reduce(s, BuilderEvent.StageFailed(1))
        assertEquals(StageStatus.FAILED, s.build!!.stages[1].status)
        s = BuilderReducer.reduce(
            s,
            BuilderEvent.BuildFailed(RuntimeFault.stageFailed("编译与打包", 1), 1, "编译与打包", 50),
        )
        assertNull(s.build)
        val result = s.result as BuildResult.Failure
        assertEquals(1, result.fault.exitCode)
        assertEquals("编译与打包", result.fault.stageTitle)
        assertEquals(50L, result.durationMs)
    }

    @Test
    fun `构建进行中忽略切换路径与修改选项`() {
        val s = building()
        assertSame(s, BuilderReducer.reduce(s, BuilderEvent.PathSelected(BuildPath.ANPYRA)))
        val afterOptions = BuilderReducer.reduce(
            s,
            BuilderEvent.OptionsChanged(BuildOptions(variant = BuildVariant.RELEASE)),
        )
        assertEquals(BuildOptions(), afterOptions.options)
        assertEquals(BuildPath.GRADLE, afterOptions.path)
    }

    @Test
    fun `选择项目时当前路径被预检判为必然失败则改用推荐路径`() {
        val s = BuilderState(runtime = ready, path = BuildPath.ANPYRA)
        val verdict = PathVerdict(recommended = BuildPath.GRADLE, hardBlocked = setOf(BuildPath.ANPYRA))
        val next = BuilderReducer.reduce(s, BuilderEvent.ProjectSelected(ProjectRef("P", "content://x"), verdict))
        assertEquals(BuildPath.GRADLE, next.path)
        assertEquals(verdict, next.verdict)
    }

    @Test
    fun `未就绪时不能发起构建 - 取消后记为已取消而不是失败`() {
        assertFalse(BuilderState(runtime = RuntimeStatus.Preparing("安装中"), project = ProjectRef("P", "u")).canStartBuild)
        var s = building()
        s = BuilderReducer.reduce(s, BuilderEvent.CancelRequested)
        assertTrue(s.build!!.cancelRequested)
        s = BuilderReducer.reduce(s, BuilderEvent.BuildCancelled(1, "编译与打包", 12))
        assertNull(s.build)
        assertEquals(BuildResult.Cancelled("编译与打包", 12), s.result)
        assertTrue(s.canStartBuild)
    }

    @Test
    fun `运行时快照经握手引导归入界面状态`() {
        val green = HandshakeGuide.RuntimeSnapshot(pluginVersion = "0.4.0", assetsReady = true, shizukuState = "GRANTED")
        assertEquals(RuntimeStatus.Ready("0.4.0", 7L), BuilderReducer.statusFor(green, 7L))
        assertTrue(BuilderReducer.statusFor(green.copy(assetsReady = false), 7L) is RuntimeStatus.Preparing)
        assertTrue(BuilderReducer.statusFor(green.copy(shizukuState = "NOT_GRANTED"), 7L) is RuntimeStatus.AuthorizationNeeded)
        assertTrue(BuilderReducer.statusFor(green.copy(pluginVersion = ""), 7L) is RuntimeStatus.DependencyMissing)
        assertTrue(BuilderReducer.statusFor(green.copy(probeBlocked = true), 7L) is RuntimeStatus.PlatformLimited)
    }
}

/** 构建编排：申请会话 → 逐阶段 exec → 收集输出 → 汇总结果（假的中介与会话）。 */
class BuildRunnerTest {

    private class FakeSession : SessionPort {
        val requests = mutableListOf<ExecRequest>()
        val written = LinkedHashMap<String, ByteArray>()
        val readPaths = mutableListOf<String>()
        val closeReasons = mutableListOf<String>()
        var artifact: ByteArray = "PK-fake-apk".toByteArray()
        var script: (ExecRequest, OutputSink) -> ExecOutcome = { request, sink ->
            if (request.stage == BuildPlans.STAGE_LOCATE) {
                sink.onChunk("./build/app-unsigned.apk\n".toByteArray(), false)
            }
            ExecOutcome(exitCode = 0, stage = request.stage)
        }

        override fun exec(command: ExecRequest, grant: GrantPolicy.GrantToken, sink: OutputSink): ExecOutcome {
            requests += command
            return script(command, sink)
        }

        override fun writeFile(relativePath: String, bytes: ByteArray, grant: GrantPolicy.GrantToken) {
            written[relativePath] = bytes
        }

        override fun readFile(relativePath: String, grant: GrantPolicy.GrantToken): ByteArray {
            readPaths += relativePath
            return artifact
        }

        override fun close(reason: String, grant: GrantPolicy.GrantToken) {
            closeReasons += reason
        }
    }

    private class FakeBroker(private val denied: RuntimeBinding.Denied?) : RuntimeBrokerPort {
        val session = FakeSession()
        var renewCalls = 0

        override fun snapshot(): HandshakeGuide.RuntimeSnapshot =
            throw UnsupportedOperationException("测试不经过快照")

        override fun openSession(): RuntimeBinding =
            denied ?: RuntimeBinding.Authorized("s-1", TOKEN, session)

        override fun renewGrant(sessionId: String): GrantPolicy.GrantToken {
            renewCalls++
            return TOKEN.copy(nonce = "renewed-$renewCalls".padEnd(16, '0'))
        }

        companion object {
            private val TOKEN = GrantPolicy.GrantToken(
                sessionId = "s-1",
                nonce = "nonce-0123456789",
                issuedAtEpochMs = 1_000L,
                expiryEpochMs = 300_000L,
            )
        }
    }

    private class RecordingListener : BuildRunner.Listener {
        val events = mutableListOf<BuilderEvent>()
        var artifactName: String? = null

        override fun onEvent(event: BuilderEvent) {
            events += event
        }

        override fun onArtifact(fileName: String, bytes: ByteArray) {
            artifactName = fileName
        }
    }

    private class Harness(denied: RuntimeBinding.Denied? = null) {
        val broker = FakeBroker(denied)
        val session = broker.session
        val logs = LogBuffer()
        val listener = RecordingListener()
        var now = 2_000L
        val runner = BuildRunner(broker, logs, ProjectArchiveSource { "zip-bytes".toByteArray() }) { now }

        fun run(path: BuildPath = BuildPath.GRADLE, options: BuildOptions = BuildOptions()) =
            runner.run(ProjectRef("Demo", "content://tree/1"), path, options, listener)
    }

    private val apkBytes = "PK-fake-apk".toByteArray()

    @Test
    fun `成功流 - 申请会话后逐阶段 exec 并汇总产物`() {
        val h = Harness()
        h.session.script = { request, sink ->
            h.now += 1000
            if (request.stage == BuildPlans.STAGE_LOCATE) {
                sink.onChunk("./app/build/outputs/apk/debug/app-debug.apk\n".toByteArray(), false)
            }
            sink.onChunk("step done\n".toByteArray(), false)
            ExecOutcome(exitCode = 0, durationMs = 500, stage = request.stage)
        }
        h.run()

        val events = h.listener.events
        assertTrue(events.first() is BuilderEvent.BuildStarted)
        assertTrue(events.last() is BuilderEvent.BuildSucceeded)
        assertEquals(4, events.filterIsInstance<BuilderEvent.StageFinished>().size)
        assertTrue(events.filterIsInstance<BuilderEvent.StageFinished>().all { it.exitCode == 0 })
        assertEquals(listOf("import", "preflight", "assemble", "locate"), h.session.requests.map { it.stage })
        assertTrue(h.session.requests.all { it.argv.isNotEmpty() })
        assertTrue(h.session.requests.drop(1).all { it.cwd == BuildPlans.PROJECT_DIR })
        // readFile 以工作区根为基准：产物在 project/ 下，路径必须带工程目录前缀
        // （此前不带前缀，真机上永远读到不存在的文件）
        assertEquals(listOf("project/app/build/outputs/apk/debug/app-debug.apk"), h.session.readPaths)
        assertEquals("zip-bytes".toByteArray().toList(), h.session.written[BuildPlans.PROJECT_ARCHIVE]?.toList())
        assertEquals(listOf(BuildRunner.CLOSE_FINISHED), h.session.closeReasons)

        val success = events.last() as BuilderEvent.BuildSucceeded
        assertEquals("app-debug.apk", success.artifact.fileName)
        assertEquals(apkBytes.size.toLong(), success.artifact.sizeBytes)
        val expected = MessageDigest.getInstance("SHA-256").digest(apkBytes).joinToString("") { "%02x".format(it) }
        assertEquals(expected, success.artifact.sha256)
        assertEquals("app-debug.apk", h.listener.artifactName)
        assertTrue(h.logs.snapshot().any { it.text == "step done" })
    }

    @Test
    fun `阶段非零退出 - 记为失败并停止后续阶段`() {
        val h = Harness()
        h.session.script = { request, _ ->
            ExecOutcome(exitCode = if (request.stage == "assemble") 1 else 0, stage = request.stage)
        }
        h.run()

        val failure = h.listener.events.last() as BuilderEvent.BuildFailed
        assertEquals(1, failure.fault.exitCode)
        assertEquals("编译与打包", failure.fault.stageTitle)
        assertTrue(failure.fault.recoverable)
        assertFalse(h.session.requests.any { it.stage == BuildPlans.STAGE_LOCATE })
        assertTrue(h.session.readPaths.isEmpty())
        assertNull(h.listener.artifactName)
        assertTrue(h.logs.snapshot().any { it.text.contains("构建失败") })
        assertEquals(listOf(BuildRunner.CLOSE_FINISHED), h.session.closeReasons)
    }

    @Test
    fun `主壳拒绝申请会话 - 按错误码给出安装引导`() {
        val h = Harness(RuntimeBinding.Denied("E_DEP_MISSING", "请先安装 Linux 插件"))
        h.run()

        val failure = h.listener.events.last() as BuilderEvent.BuildFailed
        assertEquals("E_DEP_MISSING", failure.fault.code)
        assertEquals(FaultAction.INSTALL_LINUX_PLUGIN, failure.fault.action)
        assertTrue(failure.fault.hint.contains("尚未安装"))
        assertTrue(h.session.requests.isEmpty())
    }

    @Test
    fun `会话返回错误码 - 归一化为对应故障而不是成功`() {
        val h = Harness()
        h.session.script = { request, _ ->
            if (request.stage == "import") throw IllegalStateException("[E_RUNTIME_UNAVAILABLE] 运行环境未就绪")
            ExecOutcome(exitCode = 0, stage = request.stage)
        }
        h.run(path = BuildPath.ANPYRA)

        val failure = h.listener.events.last() as BuilderEvent.BuildFailed
        assertEquals("E_RUNTIME_UNAVAILABLE", failure.fault.code)
        assertEquals(FaultAction.OPEN_RUNTIME, failure.fault.action)
        assertEquals("导入项目", failure.fault.stageTitle)
    }

    @Test
    fun `授权过期 - 重新申请后重试本阶段一次`() {
        val h = Harness()
        var expiredOnce = false
        h.session.script = { request, sink ->
            if (request.stage == "import" && !expiredOnce) {
                expiredOnce = true
                throw IllegalStateException("[E_GRANT_EXPIRED] 会话授权已过期")
            }
            // Anpyra 路径靠「定位产物」阶段的输出找安装包
            if (request.stage == BuildPlans.STAGE_LOCATE) {
                sink.onChunk("./build/app-unsigned.apk\n".toByteArray(), false)
            }
            ExecOutcome(exitCode = 0, stage = request.stage)
        }
        h.run(path = BuildPath.ANPYRA)

        assertTrue(h.listener.events.last() is BuilderEvent.BuildSucceeded)
        assertEquals(1, h.broker.renewCalls)
        assertEquals(listOf("import", "import", "install-tool", "build", "locate"), h.session.requests.map { it.stage })
        assertEquals(listOf("project/build/app-unsigned.apk"), h.session.readPaths)
        assertEquals("app-unsigned.apk", h.listener.artifactName)
    }

    @Test
    fun `授权临近过期 - 每次调用前先让主壳重新签发`() {
        val h = Harness()
        h.now = 280_000L
        h.run(path = BuildPath.ANPYRA)
        assertTrue(h.broker.renewCalls >= 1)
        assertTrue(h.listener.events.last() is BuilderEvent.BuildSucceeded)
    }

    @Test
    fun `定位不到产物 - 如实报告而不是成功`() {
        val h = Harness()
        // 「定位产物」阶段没有任何输出：此前直接报成功，现在必须如实报找不到
        h.session.script = { request, _ -> ExecOutcome(exitCode = 0, stage = request.stage) }
        h.run()

        val failure = h.listener.events.last() as BuilderEvent.BuildFailed
        assertEquals("E_FILE_NOT_FOUND", failure.fault.code)
        assertNull(h.listener.artifactName)
        assertEquals(listOf(BuildRunner.CLOSE_FINISHED), h.session.closeReasons)
    }

    @Test
    fun `取消 - 关闭会话终止执行并记为已取消`() {
        val h = Harness()
        h.session.script = { request, _ ->
            if (request.stage == "assemble") {
                h.runner.cancel()
                throw IllegalStateException("[E_SESSION_CLOSED] 会话已关闭")
            }
            ExecOutcome(exitCode = 0, stage = request.stage)
        }
        h.run()

        assertTrue(h.listener.events.last() is BuilderEvent.BuildCancelled)
        assertEquals(BuildRunner.CLOSE_CANCEL, h.session.closeReasons.first())
        assertEquals(2, h.session.closeReasons.size)
        assertFalse(h.session.requests.any { it.stage == BuildPlans.STAGE_LOCATE })
    }

    @Test
    fun `输出被截断 - 构建成功但带明确提示`() {
        val h = Harness()
        h.session.script = { request, _ ->
            ExecOutcome(exitCode = 0, truncated = request.stage == "link", stage = request.stage)
        }
        h.run(path = BuildPath.AAPT2_SHELL)

        val success = h.listener.events.last() as BuilderEvent.BuildSucceeded
        assertEquals(1, success.warnings.size)
        assertTrue(success.warnings[0].contains("截断"))
        assertEquals("app-unsigned.apk", h.listener.artifactName)
    }
}
