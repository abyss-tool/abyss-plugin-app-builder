package com.abyss.plugin.appbuilder

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import com.abyss.plugin.appbuilder.precheck.ProjectDetector
import com.abyss.plugin.appbuilder.precheck.ProjectInput
import com.abyss.plugin.appbuilder.precheck.ProjectProfile
import com.abyss.plugin.appbuilder.precheck.ProjectShape
import com.abyss.plugin.appbuilder.runtime.BuildPath
import com.abyss.plugin.appbuilder.runtime.BuildPlans
import com.abyss.plugin.appbuilder.runtime.BuildRunner
import com.abyss.plugin.appbuilder.runtime.BuildStage
import com.abyss.plugin.appbuilder.runtime.GrantPolicy
import com.abyss.plugin.appbuilder.runtime.OutputSink
import com.abyss.plugin.appbuilder.runtime.ExecRequest
import com.abyss.plugin.appbuilder.runtime.BuilderEvent
import com.abyss.plugin.appbuilder.runtime.BuilderReducer
import com.abyss.plugin.appbuilder.runtime.BuilderSettings
import com.abyss.plugin.appbuilder.runtime.BuilderState
import com.abyss.plugin.appbuilder.runtime.BuilderTab
import com.abyss.plugin.appbuilder.runtime.HostProbe
import com.abyss.plugin.appbuilder.runtime.LogBuffer
import com.abyss.plugin.appbuilder.runtime.PathVerdict
import com.abyss.plugin.appbuilder.runtime.ProjectArchiveSource
import com.abyss.plugin.appbuilder.runtime.ProjectRef
import com.abyss.plugin.appbuilder.runtime.RuntimeBinding
import com.abyss.plugin.appbuilder.runtime.RuntimeFault
import com.abyss.plugin.appbuilder.runtime.RuntimeGate
import com.abyss.plugin.appbuilder.runtime.RuntimeStatus
import com.abyss.plugin.appbuilder.runtime.SessionPort
import com.abyss.plugin.appbuilder.runtime.ToolchainCatalog
import com.abyss.plugin.appbuilder.runtime.ToolchainStatus
import com.abyss.plugin.appbuilder.pipeline.CacheKeys
import com.abyss.plugin.appbuilder.pipeline.PipelineEvent
import com.abyss.plugin.appbuilder.pipeline.PipelineJson
import com.abyss.plugin.appbuilder.pipeline.PipelineLibrary
import com.abyss.plugin.appbuilder.pipeline.PipelineOutcome
import com.abyss.plugin.appbuilder.pipeline.PipelineReport
import com.abyss.plugin.appbuilder.pipeline.PipelineRunner
import com.abyss.plugin.appbuilder.pipeline.PipelineSpec
import com.abyss.plugin.appbuilder.pipeline.PipelineTemplate
import com.abyss.plugin.appbuilder.pipeline.PipelineUiEvent
import com.abyss.plugin.appbuilder.pipeline.PipelineUiReducer
import com.abyss.plugin.appbuilder.pipeline.PipelineUiState
import com.abyss.plugin.appbuilder.pipeline.RenderOptions
import com.abyss.plugin.appbuilder.pipeline.RunMode
import com.abyss.plugin.appbuilder.pipeline.RunOptions
import com.abyss.plugin.appbuilder.pipeline.RunTarget
import com.abyss.plugin.appbuilder.templates.M3ProjectTemplates
import com.abyss.plugin.appbuilder.templates.M3Template
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * 进程级控制器：持有界面状态与日志缓冲，把事件归约后发布到主线程。
 *
 *  - 归约（[BuilderReducer]）是纯函数，这里只负责调度；
 *  - 运行环境检测、项目预检、构建编排都在单线程后台执行器上运行；
 *  - Activity 重建后状态不丢（对象随进程存活）。
 */
object BuilderController {

    /** 最近一次成功构建的产物（安装 / 另存时使用）。 */
    class ArtifactBytes(
        val fileName: String,
        val bytes: ByteArray,
        val sha256: String,
        val sizeBytes: Long,
        val builtAtEpochMs: Long,
    )

    private const val PREFS = "builder_settings"
    private const val KEY_DYNAMIC_COLOR = "dynamic_color"
    private const val KEY_JUMP_TO_LOGS = "jump_to_logs"
    private const val KEY_LOG_CAPACITY = "log_capacity"
    private const val LOG_PUBLISH_INTERVAL_MS = 150L
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val TOOLCHAIN_CHECK_TIMEOUT_SEC = 60
    private const val TOOLCHAIN_INSTALL_TIMEOUT_SEC = 1800

    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArrayList<(BuilderState) -> Unit>()
    private val messageIds = AtomicLong(0)
    private val pendingNewErrors = AtomicLong(0)
    private val lock = Any()

    @Volatile
    var state: BuilderState = BuilderState()
        private set

    /** 日志环形缓冲（线程安全；界面随 logVersion 变化重新取快照）。 */
    val logs = LogBuffer()

    @Volatile
    var artifact: ArtifactBytes? = null
        private set

    /** 最近一次安装探测结果（概览页的握手清单使用）。 */
    @Volatile
    var hostProbe: HostProbe = HostProbe()
        private set

    /** 最近一次项目自动识别结果（「项目」页与构建配置页展示）。 */
    @Volatile
    var profile: ProjectProfile? = null
        private set

    /** 最近一次构建环境检查结果（「工具链」页展示）。 */
    @Volatile
    var toolchain: ToolchainStatus? = null
        private set

    @Volatile
    var toolchainBusy: Boolean = false
        private set

    /** 由模板生成的虚拟项目（treeUri 形如 m3://<模板 id>/<包名>）。 */
    val templateProjects = CopyOnWriteArrayList<ProjectRef>()

    /** 「仅导出工程 zip」待写出的模板参数（模板, 应用名, 包名）。 */
    @Volatile
    var pendingTemplateExport: Triple<M3Template, String, String>? = null

    private var appContext: Context? = null
    private var environment: HostEnvironment? = null

    @Volatile
    private var runner: BuildRunner? = null

    /** 「流水线」页状态（本地流水线；与经典构建状态并列，共享同一后台执行器与会话约束）。 */
    @Volatile
    var pipeline: PipelineUiState = PipelineUiState()
        private set

    private val pipelineListeners = CopyOnWriteArrayList<(PipelineUiState) -> Unit>()

    @Volatile
    private var pipelineRunner: PipelineRunner? = null

    @Volatile
    private var pendingPipelineArtifact: Pair<String, ByteArray>? = null

    @Volatile
    private var logPublishScheduled = false

    @Volatile
    private var pendingArtifact: Pair<String, ByteArray>? = null

    private val runnerListener = object : BuildRunner.Listener {
        override fun onEvent(event: BuilderEvent) {
            dispatch(event)
        }

        override fun onArtifact(fileName: String, bytes: ByteArray) {
            pendingArtifact = fileName to bytes
        }
    }

    private val pipelineListener = object : PipelineRunner.Listener {
        override fun onEvent(event: PipelineEvent) {
            val uiEvent: PipelineUiEvent = when (event) {
                is PipelineEvent.Started -> PipelineUiEvent.Started(pipelineTitle(), event.steps, event.startedAtEpochMs, event.mode, event.target)
                is PipelineEvent.StepStarted -> PipelineUiEvent.StepStarted(event.stepId, event.attempt, event.cacheKey)
                is PipelineEvent.StepCached -> PipelineUiEvent.StepCached(event.stepId, event.cacheKey)
                is PipelineEvent.StepSkipped -> PipelineUiEvent.StepSkipped(event.stepId, event.reason)
                is PipelineEvent.StepFinished -> PipelineUiEvent.StepFinished(event.stepId, event.exitCode, event.durationMs, event.truncated, event.attempt, event.cacheKey)
                is PipelineEvent.StepFailed -> PipelineUiEvent.StepFailed(event.stepId, event.fault, event.attempt, event.durationMs, event.tolerated)
                is PipelineEvent.StepRetrying -> PipelineUiEvent.StepRetrying(event.stepId, event.attempt)
                is PipelineEvent.Finished -> PipelineUiEvent.Finished(event.report)
            }
            dispatchPipeline(uiEvent)
        }

        override fun onArtifact(fileName: String, bytes: ByteArray) {
            pendingPipelineArtifact = fileName to bytes
        }
    }

    private fun pipelineTitle(): String = pipeline.template()?.title ?: pipeline.custom?.title ?: "流水线"

    /** 首次调用时恢复设置并检测运行环境；重复调用只重新检测。 */
    fun init(context: Context) {
        synchronized(lock) {
            if (appContext != null) return
            val app = context.applicationContext
            appContext = app
            environment = HostEnvironment(app).also { env ->
                // 主壳已安装时接上 Linux 能力中介的 Android 绑定层；否则保持 mediator 为空
                // （界面如实显示「中介不可用」，不把构建谎报为可用）。
                env.mediator = BrokerWiring.broker(app)
            }
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            // 界面默认开启「构建前自动安装构建环境」；契约层缺省关闭以保持既有编排与单测不变。
            state = state.copy(options = state.options.copy(autoInstallToolchain = true))
            state = state.copy(
                settings = BuilderSettings(
                    dynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, true),
                    logCapacity = prefs.getInt(KEY_LOG_CAPACITY, LogBuffer.DEFAULT_CAPACITY)
                        .coerceIn(LogBuffer.MIN_CAPACITY, LogBuffer.MAX_CAPACITY),
                    jumpToLogsOnFailure = prefs.getBoolean(KEY_JUMP_TO_LOGS, true),
                ),
            )
            logs.setCapacity(state.settings.logCapacity)
            logs.listener = { newErrorLines -> onLogErrors(newErrorLines) }
        }
        refreshRuntime()
    }

    // ── 订阅与事件分发 ───────────────────────────────────────────────

    fun subscribe(listener: (BuilderState) -> Unit) {
        listeners += listener
    }

    fun unsubscribe(listener: (BuilderState) -> Unit) {
        listeners -= listener
    }

    /** 任意线程可调；状态归约与监听回调固定在主线程执行。 */
    fun dispatch(event: BuilderEvent) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply(event)
        } else {
            main.post { apply(event) }
        }
    }

    private fun apply(event: BuilderEvent) {
        val next = BuilderReducer.reduce(state, event)
        if (next !== state) {
            state = next
            listeners.forEach { it(next) }
        }
        when (event) {
            is BuilderEvent.SettingsChanged -> persistSettings(event.settings)
            is BuilderEvent.TabSelected -> {
                if (event.tab == BuilderTab.LOGS) apply(BuilderEvent.ErrorsViewed)
            }
            is BuilderEvent.BuildSucceeded -> {
                val pending = pendingArtifact
                if (pending != null) {
                    artifact = ArtifactBytes(
                        fileName = pending.first,
                        bytes = pending.second,
                        sha256 = event.artifact.sha256,
                        sizeBytes = event.artifact.sizeBytes,
                        builtAtEpochMs = System.currentTimeMillis(),
                    )
                    pendingArtifact = null
                }
                publishLogs()
                postMessage("构建成功，安装包已就绪")
            }
            is BuilderEvent.BuildFailed -> {
                publishLogs()
                if (state.settings.jumpToLogsOnFailure) {
                    apply(BuilderEvent.TabSelected(BuilderTab.LOGS))
                }
            }
            is BuilderEvent.BuildCancelled -> {
                publishLogs()
                postMessage("构建已取消")
            }
            else -> Unit
        }
    }

    private fun postMessage(text: String) {
        apply(BuilderEvent.MessagePosted(messageIds.incrementAndGet(), text))
    }

    private fun onLogErrors(newErrorLines: Int) {
        pendingNewErrors.addAndGet(newErrorLines.toLong())
        if (logPublishScheduled) return
        logPublishScheduled = true
        main.postDelayed(
            {
                logPublishScheduled = false
                publishLogs()
            },
            LOG_PUBLISH_INTERVAL_MS,
        )
    }

    /** 把日志缓冲的当前计数发布到界面（主线程调用）。 */
    private fun publishLogs() {
        val added = pendingNewErrors.getAndSet(0L).toInt()
        apply(BuilderEvent.LogUpdated(logs.summary().errors, added))
    }

    private fun persistSettings(settings: BuilderSettings) {
        val app = appContext ?: return
        logs.setCapacity(settings.logCapacity)
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DYNAMIC_COLOR, settings.dynamicColor)
            .putBoolean(KEY_JUMP_TO_LOGS, settings.jumpToLogsOnFailure)
            .putInt(KEY_LOG_CAPACITY, settings.logCapacity)
            .apply()
    }

    // ── 运行环境 ─────────────────────────────────────────────────────

    /** 检测运行环境：先看主壳与依赖插件是否安装，再向主壳中介取运行时快照。 */
    fun refreshRuntime() {
        val env = environment ?: return
        dispatch(BuilderEvent.RuntimeChecked(RuntimeStatus.Checking, null))
        executor.execute {
            val probe = env.probe()
            val snapshot = if (env.mediator == null) null else runCatching { env.snapshot() }.getOrNull()
            hostProbe = probe
            val status = RuntimeGate.resolve(probe, snapshot, System.currentTimeMillis())
            dispatch(BuilderEvent.RuntimeChecked(status, snapshot))
        }
    }

    fun openHost(): Boolean =
        launch(environment?.hostLaunchIntent, "未检测到「深渊工具」主壳，请先安装主壳")

    fun openRuntime(): Boolean =
        launch(environment?.runtimeLaunchIntent, "未检测到「Linux 运行环境」，请先在插件中心安装")

    private fun launch(intent: Intent?, missingMessage: String): Boolean {
        val app = appContext ?: return false
        if (intent == null) {
            postMessage(missingMessage)
            return false
        }
        return try {
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (error: Exception) {
            postMessage("无法打开：${error.message}")
            false
        }
    }

    // ── 项目 ─────────────────────────────────────────────────────────

    /** 用户经系统目录选择器选定项目目录：登记项目，并在后台做静态预检。 */
    fun selectProject(treeUri: Uri) {
        val app = appContext ?: return
        try {
            app.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (error: Exception) {
            // 未取得持久授权时，本次进程内仍可读取该目录。
        }
        val project = ProjectRef(displayNameOf(treeUri), treeUri.toString())
        dispatch(BuilderEvent.ProjectSelected(project, null))
        dispatch(BuilderEvent.TabSelected(BuilderTab.BUILD))
        executor.execute {
            var verdict: PathVerdict? = null
            try {
                val input = ProjectArchive.scanProfile(app, treeUri)
                val detected = ProjectDetector.detect(input, project.displayName)
                profile = detected
                verdict = toPathVerdict(ProjectShape.analyze(ProjectArchive.featuresOf(input)))
                dispatchPipeline(loadCustomPipeline(input.contents[PipelineJson.FILE_NAME]))
            } catch (error: Exception) {
                postMessage("项目预检未完成：${RuntimeFault.fromThrowable(error).hint}")
            }
            dispatch(BuilderEvent.ProjectSelected(project, verdict))
            refreshToolchain()
        }
    }

    /** 用 Material 3 模板生成一个虚拟项目：工程文件在构建时按模板即时打包进工作区。 */
    fun createFromTemplate(template: M3Template, appName: String, packageName: String) {
        val name = M3ProjectTemplates.sanitizeAppName(appName)
        val pkg = M3ProjectTemplates.sanitizePackageName(packageName)
        if (!M3ProjectTemplates.isPackageNameValid(packageName.trim().lowercase())) {
            postMessage("包名需形如 com.example.app（至少两段、只含小写字母数字与下划线），已改用 $pkg")
        }
        val project = ProjectRef(name, ProjectArchive.templateUri(template, pkg, name))
        templateProjects += project
        profile = ProjectProfile(
            type = com.abyss.plugin.appbuilder.precheck.ProjectType.ANDROID_GRADLE,
            appName = name,
            packageName = pkg,
            applicationId = pkg,
            languages = setOf("Kotlin"),
            usesCompose = true,
            modules = listOf("app"),
            recommendedPath = ProjectShape.Path.GRADLE,
            requiredPackages = ProjectDetector.ANDROID_PACKAGES,
            notes = listOf("Material 3 模板「${template.title}」：标准 Gradle 构建，首次需安装构建环境"),
        )
        dispatch(BuilderEvent.ProjectSelected(project, toPathVerdict(ProjectShape.analyze(templateShape()))))
        dispatch(BuilderEvent.TabSelected(BuilderTab.BUILD))
        postMessage("已生成「${template.title}」工程，可开始构建或先导出工程压缩包")
        refreshToolchain()
    }

    /** 把模板工程打包成 zip 保存到用户选定的位置（纯本地，不需要运行环境）。 */
    fun exportTemplateZip(template: M3Template, appName: String, packageName: String, uri: Uri): Boolean {
        val app = appContext ?: return false
        return try {
            val bytes = ProjectArchive.templateZip(template, M3ProjectTemplates.sanitizeAppName(appName), M3ProjectTemplates.sanitizePackageName(packageName))
            app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: return false
            postMessage("工程压缩包已保存")
            true
        } catch (error: Exception) {
            postMessage("保存失败：${error.message}")
            false
        }
    }

    /** 导出当前项目（模板工程或已选目录）为 zip。 */
    fun exportProjectZip(uri: Uri): Boolean {
        val app = appContext ?: return false
        val project = state.project ?: return false
        return try {
            val bytes = ProjectArchive.archiveFor(app, project)
            app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: return false
            postMessage("工程压缩包已保存")
            true
        } catch (error: Exception) {
            postMessage("保存失败：${RuntimeFault.fromThrowable(error).hint}")
            false
        }
    }

    private fun templateShape(): ProjectShape.Features = ProjectShape.Features(
        hasResDir = true,
        hasBuildGradle = true,
        hasJavaSources = false,
        hasKotlinSources = true,
        hasMultiModule = false,
        hasAssetsHtml = false,
        isAnpyraSubset = false,
    )

    // ── 构建环境（工具链）─────────────────────────────────────────────

    /** 检查当前构建路径所需的工具链组件（短会话，检查完即关闭）。 */
    fun refreshToolchain() {
        if (toolchainBusy) return
        val env = environment ?: return
        if (env.mediator == null) {
            postMessage("主壳尚未提供运行时会话中介，无法检查构建环境")
            return
        }
        toolchainBusy = true
        val path = state.path
        executor.execute {
            try {
                withSession("toolchain-check") { session, grant ->
                    val checks = ToolchainCatalog.forPath(path).associate { component ->
                        val output = StringBuilder()
                        val sink = OutputSink { chunk, _ -> output.append(String(chunk, Charsets.UTF_8)) }
                        val outcome = session.exec(
                            ExecRequest(argv = component.checkArgv, timeoutSec = TOOLCHAIN_CHECK_TIMEOUT_SEC, stage = "toolchain"),
                            grant,
                            sink,
                        )
                        component.id to (outcome.exitCode to output.toString())
                    }
                    toolchain = ToolchainCatalog.status(path, checks)
                }
            } catch (error: Exception) {
                postMessage("构建环境检查未完成：${RuntimeFault.fromThrowable(error).hint}")
            } finally {
                toolchainBusy = false
            }
        }
    }

    /** 一键安装缺失的 Alpine 软件包（apk add），完成后重新检查。 */
    fun installToolchain() {
        if (toolchainBusy) return
        val status = toolchain
        val packages = status?.missingPackages.orEmpty()
        if (packages.isEmpty()) {
            refreshToolchain()
            return
        }
        toolchainBusy = true
        val path = state.path
        executor.execute {
            try {
                withSession("toolchain-install") { session, grant ->
                    val outcome = session.exec(
                        ExecRequest(argv = listOf("apk", "add", "--no-progress") + packages, timeoutSec = TOOLCHAIN_INSTALL_TIMEOUT_SEC, stage = "toolchain"),
                        grant,
                        OutputSink { chunk, isError -> logs.onChunk(chunk, isError, "toolchain", System.currentTimeMillis()) },
                    )
                    if (!outcome.succeeded) throw IllegalStateException("apk add 退出码 ${outcome.exitCode}，详见日志")
                }
                postMessage("构建环境软件包已安装")
                refreshToolchain()
            } catch (error: Exception) {
                logs.appendSystem("system", "构建环境安装失败：${RuntimeFault.fromThrowable(error).diagnosticLine()}", System.currentTimeMillis())
                postMessage("构建环境安装失败：${RuntimeFault.fromThrowable(error).hint}")
            } finally {
                toolchainBusy = false
            }
        }
    }

    /** 安装 Android SDK（命令行工具 + 平台包）：复用构建编排里的环境安装阶段。 */
    fun installAndroidSdk() {
        if (toolchainBusy) return
        toolchainBusy = true
        val stages = BuildPlans.provisioningStages(BuildPath.GRADLE, com.abyss.plugin.appbuilder.runtime.BuildOptions(autoInstallToolchain = true))
            .filter { it.id.startsWith("env-sdk") }
        executor.execute {
            try {
                withSession("toolchain-sdk") { session, grant ->
                    for (stage in stages) {
                        runStage(session, grant, stage)
                    }
                }
                postMessage("Android SDK 安装完成")
                refreshToolchain()
            } catch (error: Exception) {
                logs.appendSystem("system", "Android SDK 安装失败：${RuntimeFault.fromThrowable(error).diagnosticLine()}", System.currentTimeMillis())
                postMessage("Android SDK 安装失败：${RuntimeFault.fromThrowable(error).hint}")
            } finally {
                toolchainBusy = false
            }
        }
    }

    private fun runStage(session: SessionPort, grant: GrantPolicy.GrantToken, stage: BuildStage) {
        logs.appendSystem(stage.id, "开始：${stage.title}", System.currentTimeMillis())
        val capture = StageCapture()
        val outcome = session.exec(
            ExecRequest(argv = stage.argv, cwd = stage.cwd, env = stage.env, timeoutSec = stage.timeoutSec, stage = stage.id),
            grant,
            capture,
        )
        capture.flush(stage.id)
        logs.appendSystem(stage.id, "完成：${stage.title}（退出码 ${outcome.exitCode}）", System.currentTimeMillis())
        if (!outcome.succeeded) throw IllegalStateException("阶段「${stage.title}」退出码 ${outcome.exitCode}，详见日志")
    }

    /** 阶段输出收集：全部进日志缓冲。 */
    private class StageCapture : OutputSink {
        private val text = StringBuilder()
        override fun onChunk(chunk: ByteArray, isError: Boolean) {
            text.append(String(chunk, Charsets.UTF_8))
            if (text.length > 4096) flush("toolchain")
        }
        fun flush(stage: String) {
            if (text.isEmpty()) return
            BuilderController.logs.onChunk(text.toString().toByteArray(Charsets.UTF_8), false, stage, System.currentTimeMillis())
            text.setLength(0)
        }
    }

    /** 建立短会话执行一段操作，结束后关闭；会话被拒时给出人话提示并返回 false。 */
    private fun withSession(reason: String, block: (SessionPort, GrantPolicy.GrantToken) -> Unit): Boolean {
        val env = environment ?: return false
        return when (val binding = env.openSession()) {
            is RuntimeBinding.Denied -> {
                postMessage("无法建立会话：${binding.humanReason}")
                false
            }
            is RuntimeBinding.Authorized -> {
                try {
                    block(binding.session, binding.grant)
                    true
                } finally {
                    runCatching { binding.session.close(reason, binding.grant) }
                }
            }
        }
    }

    fun clearProject() {
        dispatch(BuilderEvent.ProjectSelected(null, null))
        dispatchPipeline(PipelineUiEvent.CustomLoaded(null, null))
    }

    private fun toPathVerdict(shape: ProjectShape.Verdict): PathVerdict = PathVerdict(
        recommended = BuildPath.fromId(shape.recommended.id) ?: BuildPath.GRADLE,
        hardBlocked = shape.hardFails.mapNotNull { BuildPath.fromId(it.id) }.toSet(),
        warnings = shape.warnings.entries
            .mapNotNull { (key, value) -> BuildPath.fromId(key.id)?.let { it to value } }
            .toMap(),
        confirmNeeded = shape.confirmations.mapNotNull { BuildPath.fromId(it.id) }.toSet(),
    )

    private fun displayNameOf(treeUri: Uri): String =
        treeUri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "已选择的项目"

    // ── 构建 ─────────────────────────────────────────────────────────

    /** 不能开始构建的原因；可以开始时返回空。 */
    fun startBlockedReason(current: BuilderState = state): String? = when {
        current.build != null -> "构建进行中，请等待结束或先取消"
        pipeline.running -> "流水线运行中，请等待结束或先取消"
        current.project == null -> "请先选择项目目录"
        current.runtime !is RuntimeStatus.Ready -> "运行环境就绪后才能开始构建"
        else -> null
    }

    /** 发起构建：申请会话 → 逐阶段执行 → 收集输出 → 汇总结果（后台线程）。 */
    fun startBuild() {
        val current = state
        val project = current.project
        val app = appContext
        val env = environment
        if (project == null || app == null || env == null) return
        val blocked = startBlockedReason(current)
        if (blocked != null) {
            postMessage(blocked)
            return
        }
        logs.clear()
        pendingNewErrors.set(0L)
        pendingArtifact = null
        val path = current.path
        val options = current.options
        val next = BuildRunner(
            broker = env,
            logs = logs,
            archiveSource = ProjectArchiveSource { ProjectArchive.archiveFor(app, project) },
        )
        runner = next
        executor.execute {
            try {
                next.run(project, path, options, runnerListener)
            } catch (error: Exception) {
                // 编排器内部已逐段上报；这里是监听回调等外围异常的兜底，同样如实上报。
                dispatch(BuilderEvent.BuildFailed(RuntimeFault.fromThrowable(error), null, null, 0L))
            } finally {
                runner = null
            }
        }
    }

    /** 取消：关闭会话以终止正在执行的命令，结果记为已取消。 */
    fun cancelBuild() {
        runner?.cancel()
        dispatch(BuilderEvent.CancelRequested)
    }

    /** 失败或取消后按相同项目 / 路径 / 选项重新构建。 */
    fun retryBuild() {
        dispatch(BuilderEvent.ResultCleared)
        startBuild()
    }

    fun dismissResult() {
        dispatch(BuilderEvent.ResultCleared)
    }

    // ── 本地流水线 ───────────────────────────────────────────────────

    fun subscribePipeline(listener: (PipelineUiState) -> Unit) {
        pipelineListeners += listener
    }

    fun unsubscribePipeline(listener: (PipelineUiState) -> Unit) {
        pipelineListeners -= listener
    }

    /** 任意线程可调；归约与监听回调固定在主线程执行。 */
    fun dispatchPipeline(event: PipelineUiEvent) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyPipeline(event)
        } else {
            main.post { applyPipeline(event) }
        }
    }

    private fun applyPipeline(event: PipelineUiEvent) {
        pipeline = PipelineUiReducer.reduce(pipeline, event)
        pipelineListeners.forEach { it(pipeline) }
        when (event) {
            is PipelineUiEvent.Finished -> {
                val report = event.report
                pendingPipelineArtifact?.let { pending ->
                    val artifactInfo = report.artifact
                    if (artifactInfo != null) {
                        artifact = ArtifactBytes(
                            fileName = pending.first,
                            bytes = pending.second,
                            sha256 = artifactInfo.sha256,
                            sizeBytes = artifactInfo.sizeBytes,
                            builtAtEpochMs = System.currentTimeMillis(),
                        )
                    }
                    pendingPipelineArtifact = null
                }
                publishLogs()
                postMessage(
                    when (report.outcome) {
                        PipelineOutcome.SUCCEEDED -> "流水线完成：${report.summary()}"
                        PipelineOutcome.FAILED -> "流水线失败：${report.summary()}"
                        PipelineOutcome.CANCELLED -> "流水线已取消"
                    },
                )
                if (report.outcome == PipelineOutcome.FAILED && state.settings.jumpToLogsOnFailure) {
                    apply(BuilderEvent.TabSelected(BuilderTab.LOGS))
                }
            }
            else -> Unit
        }
    }

    /** 解析项目根目录的 `builder.pipeline.json`：没有文件时返回「无自定义流水线」，有文件但不合法时带回错误。 */
    fun loadCustomPipeline(text: String?): PipelineUiEvent.CustomLoaded {
        if (text.isNullOrBlank()) return PipelineUiEvent.CustomLoaded(null, null)
        val decoded = PipelineJson.decode(text)
        return if (decoded.ok) {
            PipelineUiEvent.CustomLoaded(decoded.pipeline, null)
        } else {
            PipelineUiEvent.CustomLoaded(null, decoded.errors.joinToString("；"))
        }
    }

    /** 不能发起流水线运行的原因；可以运行时返回空。 */
    fun pipelineBlockedReason(current: BuilderState = state): String? = when {
        pipeline.running -> "流水线运行中，请等待结束或先取消"
        current.build != null -> "经典构建进行中，请等待结束或先取消"
        current.project == null -> "请先选择项目目录"
        current.runtime !is RuntimeStatus.Ready -> "运行环境就绪后才能运行流水线"
        pipeline.templateId == PipelineUiState.CUSTOM_ID && pipeline.custom == null -> "项目里没有可用的 builder.pipeline.json"
        else -> null
    }

    /** 当前选择的流水线（模板或项目内定义）按当前构建选项展开后的定义。 */
    fun currentPipelineSpec(options: RenderOptions = renderOptions()): PipelineSpec? {
        val template = pipeline.template()
        val base = template?.let { PipelineLibrary.template(it, options) } ?: pipeline.custom ?: return null
        return PipelineLibrary.resolve(base, options)
    }

    private fun renderOptions(): RenderOptions = RenderOptions(
        variant = state.options.variant,
        heapMb = state.options.heapMb,
        verboseLogs = state.options.verboseLogs,
        autoInstallToolchain = state.options.autoInstallToolchain,
    )

    /** 缓存键的盐：插件版本 + 最近一次检查到的工具链版本（任一变化都让旧缓存自然失效）。 */
    private fun cacheSalt(): String = buildString {
        append("app-builder/").append(PluginContract.HOST_API_VERSION).append('/').append(runCatching {
            appContext?.packageManager?.getPackageInfo(appContext?.packageName ?: "", 0)?.versionName
        }.getOrNull().orEmpty())
        toolchain?.components?.forEach { append('|').append(it.component.id).append('=').append(it.version) }
    }

    /** 发起流水线运行（后台线程执行；结果只经编排器的报告回传）。 */
    fun startPipeline(mode: RunMode? = null, target: RunTarget = RunTarget.ALL) {
        val current = state
        val project = current.project
        val app = appContext
        val env = environment
        if (project == null || app == null || env == null) return
        val blocked = pipelineBlockedReason(current)
        if (blocked != null) {
            postMessage(blocked)
            return
        }
        if (target is RunTarget.ONLY && target.stepIds.isEmpty()) {
            postMessage("没有可重跑的步骤")
            return
        }
        val spec = try {
            currentPipelineSpec()
        } catch (error: IllegalArgumentException) {
            postMessage("流水线定义不合法：${error.message}")
            return
        } ?: run {
            postMessage("流水线定义不合法：没有可用的步骤")
            return
        }
        logs.clear()
        pendingNewErrors.set(0L)
        pendingPipelineArtifact = null
        val options = RunOptions(
            mode = mode ?: if (pipeline.incremental) RunMode.INCREMENTAL else RunMode.FULL,
            target = target,
            cacheSalt = cacheSalt(),
        )
        val next = PipelineRunner(
            broker = env,
            logs = logs,
            archiveSource = ProjectArchiveSource { ProjectArchive.archiveFor(app, project) },
            cacheSource = fileCacheSource(app),
        )
        pipelineRunner = next
        executor.execute {
            try {
                next.run(project, spec, options, pipelineListener)
            } catch (error: Exception) {
                // 编排器内部已逐步上报；这里是监听回调等外围异常的兜底，同样如实上报。
                dispatchPipeline(
                    PipelineUiEvent.Finished(
                        PipelineReport(
                            pipelineId = spec.id, pipelineTitle = spec.title, mode = options.mode,
                            target = PipelineRunner.describeTarget(options.target), startedAtEpochMs = System.currentTimeMillis(),
                            durationMs = 0, outcome = PipelineOutcome.FAILED,
                            steps = emptyList(), cacheHits = 0, cacheMisses = 0, cacheStores = 0, warnings = emptyList(),
                            artifact = null, failedStepId = null,
                            fault = RuntimeFault.fromThrowable(error),
                        ),
                    ),
                )
            } finally {
                pipelineRunner = null
            }
        }
    }

    /** 失败后的两种重跑：增量重试（成功的步骤命中缓存）/ 只重跑失败的步骤。 */
    fun retryPipeline() {
        dispatchPipeline(PipelineUiEvent.ReportCleared)
        startPipeline()
    }

    fun rerunFailedStep() {
        val failed = pipeline.report?.failedStepId ?: return
        dispatchPipeline(PipelineUiEvent.ReportCleared)
        startPipeline(target = RunTarget.ONLY(setOf(failed)))
    }

    fun dismissPipelineReport() {
        dispatchPipeline(PipelineUiEvent.ReportCleared)
    }

    fun cancelPipeline() {
        pipelineRunner?.cancel()
        dispatchPipeline(PipelineUiEvent.CancelRequested)
    }

    /** 把当前流水线导出为 `builder.pipeline.json`（放进工程后可继续修改）。 */
    fun exportPipelineJson(uri: Uri): Boolean {
        val app = appContext ?: return false
        return try {
            val base = pipeline.template()?.let { PipelineLibrary.templateBase(it) } ?: pipeline.custom
                ?: PipelineLibrary.templateBase(PipelineTemplate.GRADLE_DEBUG)
            val text = PipelineJson.encode(base)
            app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) } ?: return false
            postMessage("流水线定义已保存为 ${PipelineJson.FILE_NAME}")
            true
        } catch (error: Exception) {
            postMessage("保存失败：${error.message}")
            false
        }
    }

    /** 缓存落在应用私有目录（每个项目一份；文件名取项目 Uri 的摘要）。 */
    private fun fileCacheSource(app: Context): PipelineRunner.CacheSource = object : PipelineRunner.CacheSource {
        private fun file(project: ProjectRef): File =
            File(File(app.filesDir, "pipeline-cache"), CacheKeys.sha256Hex(project.treeUri).take(32) + ".tgz")

        override fun readCache(project: ProjectRef): ByteArray? = file(project).takeIf { it.isFile }?.readBytes()

        override fun writeCache(project: ProjectRef, bytes: ByteArray) {
            file(project).apply {
                parentFile?.mkdirs()
                writeBytes(bytes)
            }
        }
    }

    /** 最近一次报告里失败步骤的命令（argv + cwd + env），用于复制到终端排查。 */
    fun failedStepCommand(): String? {
        val report = pipeline.report ?: return null
        val failed = report.failedStepId ?: return null
        val step = currentPipelineSpec()?.steps?.firstOrNull { it.id == failed } ?: return null
        return buildString {
            append("(cd ").append(step.cwd.ifBlank { "." }).append(" && ")
            step.env.toSortedMap().forEach { (key, value) -> append(key).append("='").append(value.replace("'", "'\\''")).append("' ") }
            step.argv.forEach { append(shellQuote(it)).append(' ') }
            append(")")
        }.trimEnd()
    }

    private fun shellQuote(text: String): String = "'" + text.replace("'", "'\\''") + "'"

    // ── 日志与产物 ───────────────────────────────────────────────────

    fun clearLogs() {
        logs.clear()
        pendingNewErrors.set(0L)
        publishLogs()
        postMessage("日志已清空")
    }

    /** 导出日志为文本文件，返回可分享的 FileProvider 地址；失败时返回空。 */
    fun exportLogs(): Uri? {
        val app = appContext ?: return null
        return try {
            val dir = File(app.cacheDir, "exports")
            dir.mkdirs()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "builder-logs-$stamp.txt")
            file.bufferedWriter(Charsets.UTF_8).use { writer ->
                val summary = logs.summary()
                writer.appendLine("应用构建器日志 · ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())}")
                writer.appendLine("共 ${summary.total} 行 · 错误 ${summary.errors} 行 · 超出容量丢弃 ${summary.dropped} 行")
                logs.snapshot().forEach { line ->
                    writer.appendLine(
                        "[${formatLogTime(line.epochMs)}] [${line.stage}] [${line.stream}] ${line.text}",
                    )
                }
            }
            FileProvider.getUriForFile(app, app.packageName + ".files", file)
        } catch (error: Exception) {
            postMessage("导出日志失败：${error.message}")
            null
        }
    }

    fun shareIntent(uri: Uri): Intent =
        Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun formatLogTime(epochMs: Long): String =
        SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(epochMs))

    /** 系统是否允许本应用发起安装（未允许时需引导用户到设置开启）。 */
    fun canRequestInstall(): Boolean =
        appContext?.packageManager?.canRequestPackageInstalls() ?: false

    /** 系统未允许「安装未知来源应用」时的引导：跳到本应用的授权页（此前只在代码里定义了判断，从未调用）。 */
    fun unknownSourcesIntent(): Intent? {
        val app = appContext ?: return null
        return Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
    }

    /** 安装入口：产物写入应用私有目录，经 FileProvider 交给系统安装器。 */
    fun installIntent(): Intent? {
        val app = appContext ?: return null
        val current = artifact ?: return null
        if (current.fileName.contains("unsigned", ignoreCase = true)) {
            postMessage("未签名的安装包无法安装：请在项目中配置 signingConfig，或把构建类型选为 Debug")
            return null
        }
        if (!canRequestInstall()) {
            postMessage("系统尚未允许本应用安装未知来源应用，请先在设置中开启")
            return unknownSourcesIntent()
        }
        return try {
            val dir = File(app.filesDir, "artifacts")
            dir.mkdirs()
            val file = File(dir, current.fileName)
            file.writeBytes(current.bytes)
            val uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (error: Exception) {
            postMessage("无法准备安装：${error.message}")
            null
        }
    }

    /** 把产物另存到用户选定的位置。 */
    fun writeArtifactTo(uri: Uri): Boolean {
        val app = appContext ?: return false
        val current = artifact ?: return false
        return try {
            app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(current.bytes) } ?: return false
            postMessage("已保存到所选位置")
            true
        } catch (error: Exception) {
            postMessage("保存失败：${error.message}")
            false
        }
    }
}
