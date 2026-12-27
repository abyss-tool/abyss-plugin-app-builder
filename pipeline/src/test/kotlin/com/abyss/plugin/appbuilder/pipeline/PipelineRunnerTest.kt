package com.abyss.plugin.appbuilder.pipeline

import com.abyss.plugin.appbuilder.runtime.BuildPlans
import com.abyss.plugin.appbuilder.runtime.ExecOutcome
import com.abyss.plugin.appbuilder.runtime.ExecRequest
import com.abyss.plugin.appbuilder.runtime.GrantPolicy
import com.abyss.plugin.appbuilder.runtime.HandshakeGuide
import com.abyss.plugin.appbuilder.runtime.LogBuffer
import com.abyss.plugin.appbuilder.runtime.OutputSink
import com.abyss.plugin.appbuilder.runtime.ProjectRef
import com.abyss.plugin.appbuilder.runtime.ProjectArchiveSource
import com.abyss.plugin.appbuilder.runtime.RuntimeBinding
import com.abyss.plugin.appbuilder.runtime.RuntimeBrokerPort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 流水线编排：用内存工作区模拟会话里固定脚本的语义（指纹 / 存取缓存 / 定位 / 校验 / 缓存导入导出），
 * 验证编排逻辑：命中跳过、增量与全量、单步重跑、失败即停、重试、容忍失败、条件跳过、取消、回灌与导出。
 * 脚本本身在真实的 busybox 下的行为见 [PipelineScriptsTest]。
 */
class PipelineRunnerTest {

    private class FakeWorkspace {
        /** 工作区文件（路径 → 内容）；会话关闭即清空（契约：close 清理工作区）。 */
        val files = LinkedHashMap<String, String>()

        /** 缓存条目：键 →（路径 → 内容）。 */
        val cache = LinkedHashMap<String, LinkedHashMap<String, String>>()

        /** CacheSource 持久化的缓存包。 */
        var savedCache: ByteArray? = null

        fun matches(pattern: String): List<String> = files.keys.filter { path -> globStatic(pattern, path) }.sorted()

        companion object {
            fun globStatic(pattern: String, path: String): Boolean {
                val regex = buildString {
                    for (ch in pattern) {
                        when (ch) {
                            '*' -> append(".*")
                            '?' -> append('.')
                            else -> append(Regex.escape(ch.toString()))
                        }
                    }
                }.toRegex()
                return regex.matches(path)
            }
        }

        fun pack(): ByteArray {
            val root = LinkedHashMap<String, JsonValue>()
            cache.forEach { (key, entry) ->
                root[key] = JsonValue.Obj(LinkedHashMap(entry.mapValues { JsonValue.Str(it.value) }))
            }
            return MiniJson.write(JsonValue.Obj(root)).toByteArray()
        }

        fun unpack(bytes: ByteArray) {
            val root = MiniJson.parse(String(bytes)) as JsonValue.Obj
            root.members.forEach { (key, entry) ->
                cache[key] = LinkedHashMap((entry as JsonValue.Obj).members.mapValues { (it.value as JsonValue.Str).value })
            }
        }
    }

    private class FakeSession(private val workspace: FakeWorkspace) : com.abyss.plugin.appbuilder.runtime.SessionPort {
        val requests = mutableListOf<ExecRequest>()
        val written = mutableListOf<String>()
        val readPaths = mutableListOf<String>()
        val closeReasons = mutableListOf<String>()
        val calls = mutableListOf<String>()
        var steps: MutableMap<String, (ExecRequest, OutputSink) -> ExecOutcome> = LinkedHashMap()

        override fun exec(command: ExecRequest, grant: GrantPolicy.GrantToken, sink: OutputSink): ExecOutcome {
            requests += command
            val argv = command.argv
            if (argv.size >= 4 && argv[0] == "sh" && argv[1] == "-c" && argv[3] == PipelineScripts.SCRIPT_NAME) {
                calls += "script:${PipelineScripts.ALL.first { it.second == argv[2] }?.first}"
                return script(argv[2], argv.drop(4), sink)
            }
            calls += "step:${command.stage}"
            return steps[command.stage]?.invoke(command, sink) ?: ExecOutcome(exitCode = 0, durationMs = 5, stage = command.stage)
        }

        private fun out(sink: OutputSink, text: String) {
            sink.onChunk(text.toByteArray(), false)
        }

        private fun script(script: String, args: List<String>, sink: OutputSink): ExecOutcome {
            val ws = workspace
            return when (script) {
                PipelineScripts.FINGERPRINT -> {
                    val split = args.indexOf("--")
                    val includes = if (split < 0) args else args.take(split)
                    val excludes = if (split < 0) emptyList() else args.drop(split + 1)
                    val excluded = excludes.flatMap { ws.matches(it) }.toSet()
                    val paths = includes.flatMap { ws.matches(it) }.filterNot { it in excluded }.distinct().sorted()
                    out(sink, paths.joinToString("") { "${CacheKeys.sha256Hex(ws.files.getValue(it))}  ./$it\n" })
                    ExecOutcome(exitCode = 0)
                }
                PipelineScripts.STORE -> {
                    val key = args[0]
                    if (ws.cache.containsKey(key)) return ExecOutcome(exitCode = 0)
                    val entry = LinkedHashMap<String, String>()
                    args.drop(1).flatMap { ws.matches(it) }.distinct().forEach { entry[it] = ws.files.getValue(it) }
                    if (entry.isEmpty()) {
                        out(sink, "no-output")
                        return ExecOutcome(exitCode = PipelineScripts.EXIT_NO_CACHE_ENTRY)
                    }
                    ws.cache[key] = entry
                    out(sink, "stored $key ${entry.size}")
                    ExecOutcome(exitCode = 0)
                }
                PipelineScripts.RESTORE -> {
                    val entry = ws.cache[args[0]] ?: return ExecOutcome(exitCode = PipelineScripts.EXIT_NO_CACHE_ENTRY)
                    entry.forEach { (path, content) -> ws.files[path] = content }
                    out(sink, "restored ${args[0]} ${entry.size}")
                    ExecOutcome(exitCode = 0)
                }
                PipelineScripts.PRUNE -> ExecOutcome(exitCode = 0)
                PipelineScripts.LOCATE -> {
                    out(sink, ws.matches(args[0]).joinToString("") { "./$it\n" })
                    ExecOutcome(exitCode = 0)
                }
                PipelineScripts.VERIFY -> {
                    val paths = ws.matches(args[0])
                    if (paths.isEmpty()) return ExecOutcome(exitCode = PipelineScripts.EXIT_MISSING)
                    if (paths.any { ws.files.getValue(it).isEmpty() }) return ExecOutcome(exitCode = PipelineScripts.EXIT_EMPTY)
                    out(sink, paths.joinToString("") { "${CacheKeys.sha256Hex(ws.files.getValue(it))} ${ws.files.getValue(it).length} $it\n" })
                    ExecOutcome(exitCode = 0)
                }
                PipelineScripts.CACHE_IMPORT -> {
                    if (!ws.files.containsKey(PipelineScripts.CACHE_ARCHIVE)) {
                        out(sink, "none")
                        return ExecOutcome(exitCode = 0)
                    }
                    ws.files.remove(PipelineScripts.CACHE_ARCHIVE)
                    ws.unpack(ws.savedCache ?: ByteArray(0))
                    out(sink, "ok")
                    ExecOutcome(exitCode = 0)
                }
                PipelineScripts.CACHE_EXPORT -> {
                    if (ws.cache.isEmpty()) {
                        out(sink, "none")
                        return ExecOutcome(exitCode = 0)
                    }
                    ws.files[PipelineScripts.CACHE_ARCHIVE] = "tgz"
                    out(sink, "ok")
                    ExecOutcome(exitCode = 0)
                }
                else -> ExecOutcome(exitCode = 1)
            }
        }

        override fun writeFile(relativePath: String, bytes: ByteArray, grant: GrantPolicy.GrantToken) {
            written += relativePath
            workspace.files[relativePath] = String(bytes)
        }

        override fun readFile(relativePath: String, grant: GrantPolicy.GrantToken): ByteArray {
            readPaths += relativePath
            if (relativePath == PipelineScripts.CACHE_ARCHIVE) return workspace.pack()
            return workspace.files[relativePath]?.toByteArray() ?: throw IllegalStateException("[E_FILE_NOT_FOUND] $relativePath")
        }

        override fun close(reason: String, grant: GrantPolicy.GrantToken) {
            closeReasons += reason
            workspace.files.clear()
        }

    }

    private class FakeBroker(private val denied: RuntimeBinding.Denied?, val session: FakeSession) : RuntimeBrokerPort {
        var renewCalls = 0

        companion object {
            private val TOKEN = GrantPolicy.GrantToken(
                sessionId = "s-1",
                nonce = "nonce-0123456789",
                issuedAtEpochMs = 1_000L,
                expiryEpochMs = 300_000L,
            )
        }

        override fun snapshot(): HandshakeGuide.RuntimeSnapshot = throw UnsupportedOperationException()

        override fun openSession(): RuntimeBinding = denied ?: RuntimeBinding.Authorized("s-1", TOKEN, session)

        override fun renewGrant(sessionId: String): GrantPolicy.GrantToken {
            renewCalls++
            return TOKEN.copy(nonce = "renewed-$renewCalls".padEnd(16, '0'))
        }
    }

    private class RecordingListener : PipelineRunner.Listener {
        val events = mutableListOf<PipelineEvent>()
        var artifact: Pair<String, ByteArray>? = null

        override fun onEvent(event: PipelineEvent) {
            events += event
        }

        override fun onArtifact(fileName: String, bytes: ByteArray) {
            artifact = fileName to bytes
        }
    }

    private class Harness(denied: RuntimeBinding.Denied? = null) {
        val workspace = FakeWorkspace()
        val session = FakeSession(workspace)
        val broker = FakeBroker(denied, session)
        val logs = LogBuffer()
        val listener = RecordingListener()
        var now = 2_000L
        val sleeps = mutableListOf<Long>()
        var assembleRuns = 0
        var sources = linkedMapOf("project/Main.kt" to "fun main(){}")

        init {
            broker.session.steps["import"] = { request, sink ->
                workspace.files.putAll(sources)
                sink.onChunk("unzipped\n".toByteArray(), false)
                ExecOutcome(exitCode = 0, stage = request.stage)
            }
            broker.session.steps["assemble"] = { request, _ ->
                assembleRuns++
                workspace.files["project/app/build/outputs/apk/debug/app-debug.apk"] = "apk-of-${sources["project/Main.kt"]}"
                ExecOutcome(exitCode = 0, durationMs = 500, stage = request.stage)
            }
        }

        val runner = PipelineRunner(
            broker = broker,
            logs = logs,
            archiveSource = ProjectArchiveSource { "zip-bytes".toByteArray() },
            cacheSource = object : PipelineRunner.CacheSource {
                override fun readCache(project: ProjectRef): ByteArray? = workspace.savedCache
                override fun writeCache(project: ProjectRef, bytes: ByteArray) {
                    workspace.savedCache = bytes
                }
            },
            clock = { now },
            sleeper = { sleeps += it },
        )

        fun run(
            template: PipelineTemplate = PipelineTemplate.GRADLE_DEBUG,
            options: RunOptions = RunOptions(),
        ): PipelineReport {
            session.calls.clear()
            runner.run(ProjectRef("Demo", "content://tree/1"), PipelineLibrary.template(template), options, listener)
            return (listener.events.last() as PipelineEvent.Finished).report
        }

    }

    private val apkPath = "project/app/build/outputs/apk/debug/app-debug.apk"

    @Test
    fun `增量 - 首次全部执行并写缓存 - 再次运行 assemble 命中缓存不再执行 - 产物一致`() {
        val h = Harness()
        val first = h.run()
        assertEquals(PipelineOutcome.SUCCEEDED, first.outcome)
        assertEquals(1, h.assembleRuns)
        assertEquals(0, first.cacheHits)
        assertEquals(1, first.cacheMisses)
        assertEquals(1, first.cacheStores)
        assertEquals(first.steps.map { it.state }, first.steps.map { StepState.DONE })
        assertNotNull(h.workspace.savedCache)
        assertEquals(apkPath.substringAfterLast('/'), h.listener.artifact!!.first)
        assertEquals(CacheKeys.sha256Hex("apk-of-fun main(){}"), first.artifact!!.sha256)
        assertEquals(1, h.session.readPaths.count { it == apkPath })
        assertEquals(listOf(PipelineRunner.CLOSE_FINISHED), h.session.closeReasons)

        val second = h.run()
        assertEquals(PipelineOutcome.SUCCEEDED, second.outcome)
        assertEquals("assemble 不应再次执行", 1, h.assembleRuns)
        assertEquals(1, second.cacheHits)
        assertEquals(0, second.cacheMisses)
        val assemble = second.steps.first { it.id == "assemble" }
        assertEquals(StepState.CACHED, assemble.state)
        assertNotNull(assemble.cacheKey)
        assertEquals(second.steps.filter { it.id == "verify" }.single().state, StepState.DONE)
        assertEquals(first.artifact, second.artifact)
        assertTrue(h.session.calls.indexOf("script:cache-import") < h.session.calls.indexOf("script:fingerprint"))
        assertTrue(h.listener.events.filterIsInstance<PipelineEvent.StepCached>().any { it.stepId == "assemble" })
        assertTrue(h.logs.snapshot().any { it.text.contains("命中缓存") })
    }

    @Test
    fun `源码变化后缓存未命中并重新执行 - 指纹排除构建目录`() {
        val h = Harness()
        h.run()
        h.sources = linkedMapOf("project/Main.kt" to "fun main(){ println(1) }")
        val second = h.run()
        assertEquals(2, h.assembleRuns)
        assertEquals(0, second.cacheHits)
        assertEquals(CacheKeys.sha256Hex("apk-of-fun main(){ println(1) }"), second.artifact!!.sha256)
    }

    @Test
    fun `全量模式忽略缓存但仍写入缓存`() {
        val h = Harness()
        h.run()
        val full = h.run(options = RunOptions(mode = RunMode.FULL))
        assertEquals(2, h.assembleRuns)
        assertEquals(0, full.cacheHits)
        assertEquals(1, full.cacheStores)
        assertFalse(h.session.calls.contains("script:cache-import"))
        assertTrue(h.session.calls.contains("script:store"))
    }

    @Test
    fun `单步重跑 - 目标强制执行 - 依赖照常执行或放回 - 其余跳过`() {
        val h = Harness()
        h.run()
        val only = h.run(options = RunOptions(target = RunTarget.ONLY(setOf("verify"))))
        assertEquals(1, h.assembleRuns)
        val states = only.steps.associate { it.id to it.state }
        assertEquals(StepState.CACHED, states["assemble"])
        assertEquals(StepState.DONE, states["verify"])
        assertEquals(StepState.DONE, states["import"])
        assertEquals("仅：verify", only.target)

        val preflight = h.run(options = RunOptions(target = RunTarget.ONLY(setOf("preflight"))))
        val states2 = preflight.steps.associate { it.id to it.state }
        assertEquals(StepState.DONE, states2["preflight"])
        assertEquals(StepState.DONE, states2["import"])
        assertEquals(StepState.DONE, states2["env-packages"])
        assertEquals(StepState.DONE, states2["env-aapt2"])
        assertEquals(StepState.SKIPPED, states2["env-sdk"])
        assertEquals(StepState.SKIPPED, states2["assemble"])
        assertEquals(StepState.SKIPPED, states2["verify"])
        assertEquals(SkipReason.OUT_OF_SCOPE, preflight.steps.first { it.id == "assemble" }.skipReason)
        assertNull(preflight.artifact)
        assertEquals(1, h.assembleRuns)
    }

    @Test
    fun `失败即停 - 下游标记跳过 - 报告保留退出码与人话提示`() {
        val h = Harness()
        h.session.steps["assemble"] = { request, sink ->
            sink.onChunk("error: unresolved".toByteArray(), true)
            ExecOutcome(exitCode = 1, stage = request.stage)
        }
        val report = h.run()
        assertEquals(PipelineOutcome.FAILED, report.outcome)
        assertEquals("assemble", report.failedStepId)
        assertEquals(1, report.fault!!.exitCode)
        assertTrue(report.fault!!.hint.contains("编译与打包"))
        val verify = report.steps.first { it.id == "verify" }
        assertEquals(StepState.SKIPPED, verify.state)
        assertEquals(SkipReason.NOT_RUN, verify.skipReason)
        assertNull(report.artifact)
        assertNull(h.listener.artifact)
        assertEquals(0, report.cacheStores)
        assertNull("失败运行不应保存缓存", h.workspace.savedCache)
        assertTrue(h.logs.snapshot().any { it.text == "error: unresolved" })
    }

    @Test
    fun `重试 - 失败后按 retries 重试直到成功 - 退避可观测`() {
        val h = Harness()
        var runs = 0
        h.session.steps["assemble"] = { request, _ ->
            runs++
            if (runs == 1) ExecOutcome(exitCode = 1, stage = request.stage) else {
                h.workspace.files[apkPath] = "apk-late"
                ExecOutcome(exitCode = 0, stage = request.stage)
            }
        }
        val pipeline = PipelineLibrary.template(PipelineTemplate.GRADLE_DEBUG)
            .let { spec -> spec.copy(steps = spec.steps.map { if (it.id == "assemble") it.copy(retries = 2) else it }) }
        h.runner.run(ProjectRef("Demo", "u"), pipeline, RunOptions(), h.listener)
        val report = (h.listener.events.last() as PipelineEvent.Finished).report
        assertEquals(PipelineOutcome.SUCCEEDED, report.outcome)
        assertEquals(2, report.steps.first { it.id == "assemble" }.attempts)
        assertEquals(listOf(2000L), h.sleeps)
        val retrying = h.listener.events.filterIsInstance<PipelineEvent.StepRetrying>().single()
        assertEquals("assemble", retrying.stepId)
        assertEquals(2000L, retrying.delayMs)
        assertEquals(8000L, PipelineRunner.retryDelayMs(3))
        assertEquals(30_000L, PipelineRunner.retryDelayMs(40))
    }

    @Test
    fun `容忍失败 - 检查步骤失败不中断流水线 - 报告计数`() {
        val h = Harness()
        h.session.steps["test"] = { request, _ -> ExecOutcome(exitCode = 1, stage = request.stage) }
        val report = h.run(template = PipelineTemplate.GRADLE_CHECK)
        assertEquals(PipelineOutcome.SUCCEEDED, report.outcome)
        assertEquals(1, report.toleratedFailures)
        val test = report.steps.first { it.id == "test" }
        assertEquals(StepState.FAILED, test.state)
        assertTrue(test.tolerated)
        assertEquals(StepState.DONE, report.steps.first { it.id == "lint" }.state)
        assertNotNull(report.artifact)
        assertTrue(report.summary().contains("1 步失败但已容忍"))
    }

    @Test
    fun `条件不满足时跳过 - 没有输入文件的步骤不执行`() {
        val h = Harness()
        val sign = StepSpec(
            id = "sign", title = "签名", argv = listOf("true"), needs = listOf("assemble"),
            inputs = listOf("keys/*.jks"), condition = StepCondition.INPUTS_EXIST,
        )
        val pipeline = PipelineLibrary.template(PipelineTemplate.GRADLE_DEBUG).let { it.copy(steps = it.steps + sign) }
        h.runner.run(ProjectRef("Demo", "u"), pipeline, RunOptions(), h.listener)
        val report = (h.listener.events.last() as PipelineEvent.Finished).report
        val step = report.steps.first { it.id == "sign" }
        assertEquals(StepState.SKIPPED, step.state)
        assertEquals(SkipReason.CONDITION, step.skipReason)
        assertEquals(0, step.attempts)
        assertFalse(h.session.calls.contains("step:sign"))
        assertTrue(h.listener.events.filterIsInstance<PipelineEvent.StepSkipped>().any { it.reason == SkipReason.CONDITION })
    }

    @Test
    fun `取消 - 关闭会话终止执行并记为已取消`() {
        val h = Harness()
        h.session.steps["assemble"] = { request, _ ->
            h.runner.cancel()
            throw IllegalStateException("[E_SESSION_CLOSED] 会话已关闭")
        }
        val report = h.run()
        assertEquals(PipelineOutcome.CANCELLED, report.outcome)
        assertNull(report.fault)
        assertEquals(StepState.SKIPPED, report.steps.first { it.id == "assemble" }.state)
        assertEquals(SkipReason.NOT_RUN, report.steps.first { it.id == "assemble" }.skipReason)
        assertEquals(PipelineRunner.CLOSE_CANCEL, h.session.closeReasons.first())
        assertEquals(2, h.session.closeReasons.size)
        assertFalse(h.session.readPaths.contains(apkPath))
    }

    @Test
    fun `会话被拒 - 按错误码归一化 - 不发出任何命令`() {
        val h = Harness(RuntimeBinding.Denied("E_DEP_MISSING", "请先安装 Linux 插件"))
        val report = h.run()
        assertEquals(PipelineOutcome.FAILED, report.outcome)
        assertEquals("E_DEP_MISSING", report.fault!!.code)
        assertTrue(report.fault!!.hint.contains("尚未安装"))
        assertTrue(h.session.requests.isEmpty())
    }

    @Test
    fun `授权过期 - 重新申请后重试本步骤一次`() {
        val h = Harness()
        var expiredOnce = false
        val original = h.session.steps["assemble"]!!
        h.session.steps["assemble"] = { request, sink ->
            if (!expiredOnce) {
                expiredOnce = true
                throw IllegalStateException("[E_GRANT_EXPIRED] 会话授权已过期")
            }
            original(request, sink)
        }
        val report = h.run()
        assertEquals(PipelineOutcome.SUCCEEDED, report.outcome)
        assertEquals(1, h.broker.renewCalls)
        assertEquals(1, report.steps.first { it.id == "assemble" }.attempts)
        assertEquals(1, h.assembleRuns)
    }

    @Test
    fun `非法流水线 - 不开会话直接报告失败`() {
        val h = Harness()
        val bad = PipelineSpec("bad", "坏", steps = listOf(StepSpec("a", "A", listOf("true"), needs = listOf("ghost"))))
        h.runner.run(ProjectRef("Demo", "u"), bad, RunOptions(), h.listener)
        val report = (h.listener.events.last() as PipelineEvent.Finished).report
        assertEquals(PipelineOutcome.FAILED, report.outcome)
        assertTrue(report.fault!!.rawMessage.contains("不存在：ghost"))
        assertTrue(h.session.requests.isEmpty())
    }

    @Test
    fun `声明了输出但没有产生文件 - 只提示不写缓存 - 产物定位不到按失败上报`() {
        val h = Harness()
        val flaky = StepSpec(
            id = "flaky", title = "没有产物", argv = listOf("true"), needs = listOf("import"),
            inputs = listOf("project/**"), outputs = listOf("nowhere/*.bin"),
        )
        val pipeline = PipelineLibrary.template(PipelineTemplate.GRADLE_DEBUG).let { it.copy(steps = it.steps + flaky) }
        h.runner.run(ProjectRef("Demo", "u"), pipeline, RunOptions(), h.listener)
        val report = (h.listener.events.last() as PipelineEvent.Finished).report
        assertEquals(PipelineOutcome.SUCCEEDED, report.outcome)
        assertEquals(1, report.cacheStores)
        assertTrue(report.warnings.any { it.contains("没有产生文件") })

        val noArtifact = PipelineLibrary.template(PipelineTemplate.GRADLE_DEBUG).copy(artifact = "dist/*.apk")
        h.runner.run(ProjectRef("Demo", "u"), noArtifact, RunOptions(), h.listener)
        val failed = (h.listener.events.last() as PipelineEvent.Finished).report
        assertEquals(PipelineOutcome.FAILED, failed.outcome)
        assertEquals("E_FILE_NOT_FOUND", failed.fault!!.code)
    }

    @Test
    fun `aapt2 模板 - 三步各自缓存 - 只改清单时资源编译与壳注入仍命中`() {
        val h = Harness()
        h.sources = linkedMapOf("project/res/a.xml" to "<r/>", "project/AndroidManifest.xml" to "<manifest/>")
        h.session.steps.clear()
        h.session.steps["import"] = { request, sink ->
            h.workspace.files.putAll(h.sources)
            ExecOutcome(exitCode = 0, stage = request.stage)
        }
        var links = 0
        h.session.steps["resources"] = { request, _ ->
            h.workspace.files["project/build/compiled.zip"] = "zip-of-${h.sources["project/res/a.xml"]}"
            ExecOutcome(exitCode = 0, stage = request.stage)
        }
        h.session.steps["link"] = { request, _ ->
            links++
            h.workspace.files["project/build/app-unsigned.apk"] = "unsigned-${h.workspace.files["project/build/compiled.zip"]}"
            ExecOutcome(exitCode = 0, stage = request.stage)
        }
        h.session.steps["dex"] = { request, _ ->
            h.workspace.files["project/build/app-unsigned.apk"] = "signed-" + h.workspace.files["project/build/app-unsigned.apk"]
            ExecOutcome(exitCode = 0, stage = request.stage)
        }
        val first = h.run(template = PipelineTemplate.AAPT2_SHELL)
        assertEquals(PipelineOutcome.SUCCEEDED, first.outcome)
        assertEquals("app-unsigned.apk", h.listener.artifact!!.first)
        assertEquals(CacheKeys.sha256Hex("signed-unsigned-zip-of-<r/>"), first.artifact!!.sha256)
        assertEquals(3, first.cacheStores)

        val second = h.run(template = PipelineTemplate.AAPT2_SHELL)
        assertEquals(3, second.cacheHits)
        assertEquals(1, links)
        assertEquals(first.artifact, second.artifact)

        // 只改清单：资源编译命中；链接的输入变了要重跑；链接产物未变（清单内容不进包名之外的字节），壳注入仍命中。
        h.sources = linkedMapOf("project/res/a.xml" to "<r/>", "project/AndroidManifest.xml" to "<manifest package=\"x\"/>")
        val third = h.run(template = PipelineTemplate.AAPT2_SHELL)
        assertEquals(2, third.cacheHits)
        assertEquals(StepState.CACHED, third.steps.first { it.id == "resources" }.state)
        assertEquals(StepState.DONE, third.steps.first { it.id == "link" }.state)
        assertEquals(2, links)
        assertEquals(CacheKeys.sha256Hex("signed-unsigned-zip-of-<r/>"), third.artifact!!.sha256)
    }

    @Test
    fun `缓存键含盐 - 工具链版本变化后不再命中旧缓存`() {
        val h = Harness()
        h.run()
        val salted = h.run(options = RunOptions(cacheSalt = "gradle-9"))
        assertEquals(2, h.assembleRuns)
        assertEquals(0, salted.cacheHits)
    }

    @Test
    fun `项目归档先于一切命令写入工作区 - 日志记录流水线结论`() {
        val h = Harness()
        h.run()
        assertEquals(BuildPlans.PROJECT_ARCHIVE, h.session.written.first())
        assertTrue(h.session.requests.any { it.stage == "import" && it.argv == listOf("unzip", "-q", "-o", BuildPlans.PROJECT_ARCHIVE, "-d", BuildPlans.PROJECT_DIR) })
        assertTrue(h.logs.snapshot().any { it.stage == PipelineRunner.SYSTEM_STAGE && it.text.startsWith("流水线结束：成功") })
        assertTrue(PipelineReport.formatDuration(61_500) == "1 分 1 秒")
    }
}
