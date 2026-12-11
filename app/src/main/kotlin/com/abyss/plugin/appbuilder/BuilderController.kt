package com.abyss.plugin.appbuilder

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import com.abyss.plugin.appbuilder.precheck.ProjectShape
import com.abyss.plugin.appbuilder.runtime.BuildPath
import com.abyss.plugin.appbuilder.runtime.BuildRunner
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
import com.abyss.plugin.appbuilder.runtime.RuntimeFault
import com.abyss.plugin.appbuilder.runtime.RuntimeGate
import com.abyss.plugin.appbuilder.runtime.RuntimeStatus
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

    private var appContext: Context? = null
    private var environment: HostEnvironment? = null

    @Volatile
    private var runner: BuildRunner? = null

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
            val verdict = try {
                toPathVerdict(ProjectShape.analyze(ProjectArchive.scan(app, treeUri)))
            } catch (error: Exception) {
                postMessage("项目预检未完成：${RuntimeFault.fromThrowable(error).hint}")
                null
            }
            dispatch(BuilderEvent.ProjectSelected(project, verdict))
        }
    }

    fun clearProject() {
        dispatch(BuilderEvent.ProjectSelected(null, null))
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
            archiveSource = ProjectArchiveSource { ProjectArchive.readArchive(app, Uri.parse(project.treeUri)) },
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

    /** 安装入口：产物写入应用私有目录，经 FileProvider 交给系统安装器。 */
    fun installIntent(): Intent? {
        val app = appContext ?: return null
        val current = artifact ?: return null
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
