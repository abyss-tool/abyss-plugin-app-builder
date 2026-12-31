package com.abyss.plugin.appbuilder.runtime

/** 三条构建路径（与 precheck 模块 ProjectShape.Path 的 id 一一对应；本模块不依赖 precheck，故自带枚举）。 */
enum class BuildPath(
    val id: String,
    val shortLabel: String,
    val title: String,
    val summary: String,
    val durationExpectation: String,
) {
    ANPYRA("path.anpyra", "路径一", "Anpyra 纯 Python 构建", "轻量项目：单 Activity + TextView 声明式子集", "秒级 ~ 1 分钟"),
    AAPT2_SHELL("path.aapt2-shell", "路径二", "aapt2 + 固定壳 DEX", "标准资源结构 / HTML · Web 内容打包", "1 – 3 分钟"),
    GRADLE("path.gradle", "路径三", "标准 Gradle 构建", "多模块 / Kotlin / 依赖较多的标准工程", "10 – 30 分钟");

    companion object {
        fun fromId(id: String): BuildPath? = entries.firstOrNull { it.id == id }
    }
}

/** 构建类型（路径二 / 路径三生效）。 */
enum class BuildVariant(val label: String, val gradleTask: String, val outputDirName: String) {
    DEBUG("调试包", "assembleDebug", "debug"),
    RELEASE("发布包", "assembleRelease", "release"),
}

/** 构建选项（界面上的分段按钮 / 滑杆 / 开关）。 */
data class BuildOptions(
    val variant: BuildVariant = BuildVariant.DEBUG,
    /** JVM 堆上限（MB）—— 仅路径三生效，与预检文案的 2048m 上限一致。 */
    val heapMb: Int = DEFAULT_HEAP_MB,
    val verboseLogs: Boolean = false,
    /**
     * 构建前自动安装构建环境（Alpine 软件包 / Android SDK 命令行工具 / aapt2 覆盖）。
     * 缺省 false 以保持既有编排与单测不变；界面默认开启。
     */
    val autoInstallToolchain: Boolean = false,
) {
    companion object {
        const val MIN_HEAP_MB = 512
        const val MAX_HEAP_MB = 2048
        const val DEFAULT_HEAP_MB = 1024
        const val HEAP_STEP_MB = 256
    }
}

/** 一个构建阶段：argv 数组 + 工作区内 cwd + 环境变量 + 阶段标签（与进度条一一对应）。 */
data class BuildStage(
    val id: String,
    val title: String,
    val detail: String,
    val argv: List<String>,
    val cwd: String = "",
    val env: Map<String, String> = emptyMap(),
    val timeoutSec: Int = ExecRequest.MAX_TIMEOUT_SEC,
)

/**
 * 三路径的阶段编排（统一模板：导入项目 → 阶段执行 → 产物归集）。
 *
 * 约定（待与 Linux 插件工具链资产契约逐路径校准，ROADMAP v0.4~v0.6）：
 *  - 工具链可执行文件（gradle / aapt2 / python3）由运行环境在安装对应资产后放入会话 PATH；
 *  - 非可执行文件（android.jar / 固定壳 DEX）以只读方式映射到工作区 [TOOLCHAIN_DIR] 下；
 *  - 项目归档由主壳写入工作区 [PROJECT_ARCHIVE]，构建器自行解包到 [PROJECT_DIR]。
 */
object BuildPlans {

    const val PROJECT_ARCHIVE = "project.zip"
    const val PROJECT_DIR = "project"
    const val TOOLCHAIN_DIR = "toolchain"
    /** 路径一 / 路径二的固定产物路径。 */
    const val FIXED_ARTIFACT = "build/app-unsigned.apk"
    /** 路径三的产物定位阶段（输出目录随模块 / 构建类型变化，靠查找定位）。 */
    const val STAGE_LOCATE = "locate"

    /** Android SDK 安装目录（工作区内；`ANDROID_HOME` 指向容器内的同名路径）。 */
    const val ANDROID_SDK_DIR = "android-sdk"
    const val ANDROID_SDK_GUEST = "/workspace/$ANDROID_SDK_DIR"

    /** Android SDK 命令行工具（Google 官方地址；纯 Java，可在 ARM64 上运行）。 */
    const val CMDLINE_TOOLS_URL = "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"

    /** ARM64 版 aapt2 的约定位置（用户经文件面板导入到工具链目录）。 */
    const val AAPT2_OVERRIDE = "/workspace/toolchain/bin/aapt2"

    /** 平台包与构建工具（AGP 需要更高版本时会凭已接受的许可自动补装）。 */
    const val SDK_PACKAGES = "platforms;android-34"

    /**
     * 构建环境安装阶段（[BuildOptions.autoInstallToolchain] 为真时置于构建阶段之前）。
     *
     * 三段固定脚本（常量、无任何用户输入拼入）：
     *  - `env-packages`：apk 安装 JDK / Gradle / 解压下载工具（或 Python）；
     *  - `env-sdk`：下载 Android SDK 命令行工具并解压到约定目录；
     *  - `env-sdk-platform`：接受 SDK 许可并安装平台包；
     *  - `env-aapt2`：工作区里存在 ARM64 版 aapt2 时写入 Gradle 覆盖属性（不存在则跳过，
     *    由随后的工具链检查给出人话指引）。
     */
    fun provisioningStages(path: BuildPath, options: BuildOptions): List<BuildStage> {
        if (!options.autoInstallToolchain) return emptyList()
        return when (path) {
            BuildPath.GRADLE -> listOf(
                BuildStage(
                    id = "env-packages",
                    title = "安装构建环境",
                    detail = "JDK 17 · Gradle · 解压与下载工具（apk）",
                    argv = listOf("apk", "add", "--no-progress") + ToolchainCatalog.forPath(path).flatMap { it.packages },
                ),
                BuildStage(
                    id = "env-sdk",
                    title = "安装 Android SDK 命令行工具",
                    detail = "从 Google 官方地址下载并解压",
                    argv = listOf(
                        "sh", "-c",
                        "set -e; mkdir -p $ANDROID_SDK_DIR/cmdline-tools; " +
                            "curl -fsSL -o $ANDROID_SDK_DIR/cmdline-tools.zip $CMDLINE_TOOLS_URL; " +
                            "unzip -q -o $ANDROID_SDK_DIR/cmdline-tools.zip -d $ANDROID_SDK_DIR/cmdline-tools-tmp; " +
                            "mv $ANDROID_SDK_DIR/cmdline-tools-tmp/cmdline-tools $ANDROID_SDK_DIR/cmdline-tools/latest; " +
                            "rm -rf $ANDROID_SDK_DIR/cmdline-tools-tmp $ANDROID_SDK_DIR/cmdline-tools.zip",
                    ),
                    timeoutSec = 900,
                ),
                BuildStage(
                    id = "env-sdk-platform",
                    title = "安装 Android 平台包",
                    detail = "接受 SDK 许可并安装 platforms;android-34",
                    argv = listOf(
                        "sh", "-c",
                        "set -e; export JAVA_HOME=/usr/lib/jvm/java-17-openjdk; " +
                            "yes 2>/dev/null | $ANDROID_SDK_DIR/cmdline-tools/latest/bin/sdkmanager --sdk_root=$ANDROID_SDK_DIR --licenses >/dev/null 2>&1 || true; " +
                            "$ANDROID_SDK_DIR/cmdline-tools/latest/bin/sdkmanager --sdk_root=$ANDROID_SDK_DIR \"$SDK_PACKAGES\"",
                    ),
                    timeoutSec = 1800,
                ),
                BuildStage(
                    id = "env-aapt2",
                    title = "检查 ARM64 版 aapt2",
                    detail = "存在则配置 Gradle 使用它",
                    argv = listOf(
                        "sh", "-c",
                        "if [ -x $AAPT2_OVERRIDE ]; then mkdir -p /root/.gradle && " +
                            "printf 'android.aapt2FromMavenOverride=$AAPT2_OVERRIDE\\n' > /root/.gradle/gradle.properties; " +
                            "echo configured; else echo missing; fi",
                    ),
                    timeoutSec = 60,
                ),
            )
            BuildPath.ANPYRA -> listOf(
                BuildStage(
                    id = "env-packages",
                    title = "安装构建环境",
                    detail = "Python 3 与 pip（apk）",
                    argv = listOf("apk", "add", "--no-progress") + ToolchainCatalog.forPath(path).flatMap { it.packages },
                ),
            )
            BuildPath.AAPT2_SHELL -> emptyList()
        }
    }

    fun stagesFor(path: BuildPath, options: BuildOptions): List<BuildStage> {
        val importStage = BuildStage(
            id = "import",
            title = "导入项目",
            detail = "把项目归档解包到工作区",
            argv = listOf("unzip", "-q", "-o", PROJECT_ARCHIVE, "-d", PROJECT_DIR),
        )
        val buildStages = when (path) {
            BuildPath.ANPYRA -> listOf(
                BuildStage(
                    id = "install-tool",
                    title = "安装 Anpyra",
                    detail = "从 PyPI 安装构建工具（apk 源只提供 Python 与 pip）",
                    argv = listOf("pip3", "install", "--break-system-packages", "--quiet", "anpyra"),
                ),
                BuildStage(
                    id = "build",
                    title = "脚本构建",
                    detail = "由 Anpyra 把 Python 工程编译为安装包",
                    argv = listOf("python3", "-m", "anpyra", "build", "."),
                    cwd = PROJECT_DIR,
                ),
                // Anpyra 把安装包写进工程内的 build/ 目录，文件名随工程而定 —— 不假设固定文件名，定位后读取。
                BuildStage(
                    id = STAGE_LOCATE,
                    title = "定位产物",
                    detail = "在构建输出目录中查找安装包",
                    argv = listOf("find", ".", "-type", "f", "-name", "*.apk"),
                    cwd = PROJECT_DIR,
                ),
            )
            BuildPath.AAPT2_SHELL -> {
                val debugFlag = if (options.variant == BuildVariant.DEBUG) listOf("--debug-mode") else emptyList()
                listOf(
                    BuildStage(
                        id = "resources",
                        title = "资源编译",
                        detail = "编译 res/ 目录下的资源",
                        argv = listOf("aapt2", "compile", "--dir", "res", "-o", "build/compiled.zip"),
                        cwd = PROJECT_DIR,
                    ),
                    BuildStage(
                        id = "link",
                        title = "链接与打包",
                        detail = "合并清单、资源并生成安装包",
                        argv = listOf(
                            "aapt2", "link", "-o", FIXED_ARTIFACT,
                            "--manifest", "AndroidManifest.xml",
                            "-I", "$TOOLCHAIN_DIR/android.jar",
                        ) + debugFlag + listOf("build/compiled.zip"),
                        cwd = PROJECT_DIR,
                    ),
                    BuildStage(
                        id = "dex",
                        title = "注入固定壳 DEX",
                        detail = "把固定壳 DEX 并入安装包",
                        argv = listOf("zip", "-j", FIXED_ARTIFACT, "$TOOLCHAIN_DIR/shell/classes.dex"),
                        cwd = PROJECT_DIR,
                    ),
                )
            }
            BuildPath.GRADLE -> {
                val verbose = if (options.verboseLogs) listOf("--stacktrace", "--info") else emptyList()
                listOf(
                    BuildStage(
                        id = "preflight",
                        title = "工具链自检",
                        detail = "确认 Gradle 与 JDK 可用",
                        argv = listOf("gradle", "--version"),
                        cwd = PROJECT_DIR,
                    ),
                    BuildStage(
                        id = "assemble",
                        title = "编译与打包",
                        detail = "执行 ${options.variant.gradleTask}（依赖按需下载）",
                        // 堆内存经 -Dorg.gradle.jvmargs 传入：它才是构建 JVM 的参数；此前写进 GRADLE_OPTS，
                        // 只作用于 Gradle 客户端，构建 JVM 仍按工程 gradle.properties 里的值启动，滑块形同虚设。
                        argv = listOf("gradle", "--no-daemon", "--console=plain", "-Dorg.gradle.jvmargs=-Xmx${options.heapMb}m") +
                            verbose + listOf(options.variant.gradleTask),
                    cwd = PROJECT_DIR,
                    env = mapOf(
                        "ANDROID_HOME" to ANDROID_SDK_GUEST,
                        "ANDROID_SDK_ROOT" to ANDROID_SDK_GUEST,
                    ),
                    ),
                    BuildStage(
                        id = STAGE_LOCATE,
                        title = "定位产物",
                        detail = "在工程输出目录中查找安装包",
                        argv = listOf("find", ".", "-type", "f", "-name", "*.apk"),
                        cwd = PROJECT_DIR,
                    ),
                )
            }
        }
        return listOf(importStage) + buildStages
    }
}

// ── 界面状态模型（纯数据，归约函数见 BuilderReducer）──────────────────────

enum class StageStatus { PENDING, RUNNING, DONE, FAILED, SKIPPED }

data class StageProgress(
    val id: String,
    val title: String,
    val status: StageStatus = StageStatus.PENDING,
    val exitCode: Int? = null,
    val durationMs: Long = 0,
    val truncated: Boolean = false,
)

/** 进行中的一次构建。总进度 = 已完成阶段数 / 总阶段数（真实计数，不估算阶段内百分比）。 */
data class BuildProgress(
    val stages: List<StageProgress>,
    val startedAtEpochMs: Long,
    val path: BuildPath,
    val cancelRequested: Boolean = false,
) {
    val completedCount: Int get() = stages.count { it.status == StageStatus.DONE }
    val fraction: Float get() = if (stages.isEmpty()) 0f else completedCount.toFloat() / stages.size

    fun runningStageTitle(): String? = stages.firstOrNull { it.status == StageStatus.RUNNING }?.title
}

data class ArtifactInfo(
    val fileName: String,
    val sizeBytes: Long,
    /** 十六进制小写 SHA-256（由构建器进程对读回的产物字节计算）。 */
    val sha256: String,
) {
    /**
     * 未签名的安装包（Gradle 未配置 signingConfig 时 release 变体产出 `*-unsigned.apk`）：系统安装器
     * 会直接拒绝。构建器不做签名，所以只能如实标注并禁用「安装」。
     */
    val unsigned: Boolean get() = fileName.contains("unsigned", ignoreCase = true)
}

sealed interface BuildResult {
    val durationMs: Long

    data class Success(
        val artifact: ArtifactInfo,
        override val durationMs: Long,
        val warnings: List<String>,
    ) : BuildResult

    data class Failure(val fault: RuntimeFault, override val durationMs: Long) : BuildResult

    data class Cancelled(val stageTitle: String?, override val durationMs: Long) : BuildResult
}

/** 已选项目（目录树 Uri 由系统文件选择器授予）。 */
data class ProjectRef(val displayName: String, val treeUri: String)

/** 预检结论（由 precheck 模块的 Verdict 按 id 映射而来）。 */
data class PathVerdict(
    val recommended: BuildPath,
    val hardBlocked: Set<BuildPath> = emptySet(),
    val warnings: Map<BuildPath, String> = emptyMap(),
    val confirmNeeded: Set<BuildPath> = emptySet(),
)

/** 运行环境状态（依赖握手七步的归一化结果；界面按类型分别呈现）。 */
sealed interface RuntimeStatus {
    data object Checking : RuntimeStatus
    data class DependencyMissing(val message: String) : RuntimeStatus
    data class UpgradeNeeded(val message: String) : RuntimeStatus
    data class HostTooOld(val message: String) : RuntimeStatus
    data class AuthorizationNeeded(val message: String) : RuntimeStatus
    /** 组件安装中 / 等待就绪（契约只提供是否就绪的布尔值，不提供百分比）。 */
    data class Preparing(val message: String) : RuntimeStatus
    data class PlatformLimited(val message: String) : RuntimeStatus
    data class Ready(val pluginVersion: String, val checkedAtEpochMs: Long) : RuntimeStatus
    data class Unavailable(val fault: RuntimeFault) : RuntimeStatus
}

enum class BuilderTab(val label: String) {
    OVERVIEW("概览"),
    PROJECT("项目"),
    BUILD("构建"),
    TOOLCHAIN("工具链"),
    LOGS("日志"),
    SETTINGS("设置"),
}

data class BuilderSettings(
    val dynamicColor: Boolean = true,
    val logCapacity: Int = LogBuffer.DEFAULT_CAPACITY,
    val jumpToLogsOnFailure: Boolean = true,
)

data class UiMessage(val id: Long, val text: String)

data class BuilderState(
    val runtime: RuntimeStatus = RuntimeStatus.Checking,
    val snapshot: HandshakeGuide.RuntimeSnapshot? = null,
    val tab: BuilderTab = BuilderTab.OVERVIEW,
    val project: ProjectRef? = null,
    val verdict: PathVerdict? = null,
    val path: BuildPath = BuildPath.GRADLE,
    val options: BuildOptions = BuildOptions(),
    val build: BuildProgress? = null,
    val result: BuildResult? = null,
    val logVersion: Int = 0,
    val logErrors: Int = 0,
    val unreadErrors: Int = 0,
    val settings: BuilderSettings = BuilderSettings(),
    val message: UiMessage? = null,
) {
    val canStartBuild: Boolean
        get() = runtime is RuntimeStatus.Ready && project != null && build == null
}

sealed interface BuilderEvent {
    data class RuntimeChecked(val status: RuntimeStatus, val snapshot: HandshakeGuide.RuntimeSnapshot?) : BuilderEvent
    data class TabSelected(val tab: BuilderTab) : BuilderEvent
    data class ProjectSelected(val project: ProjectRef?, val verdict: PathVerdict?) : BuilderEvent
    data class PathSelected(val path: BuildPath) : BuilderEvent
    data class OptionsChanged(val options: BuildOptions) : BuilderEvent
    data class BuildStarted(val stages: List<StageProgress>, val startedAtEpochMs: Long, val path: BuildPath) : BuilderEvent
    data class StageStarted(val index: Int) : BuilderEvent
    data class StageFinished(val index: Int, val exitCode: Int, val durationMs: Long, val truncated: Boolean) : BuilderEvent
    data class StageFailed(val index: Int) : BuilderEvent
    data object CancelRequested : BuilderEvent
    data class BuildSucceeded(val artifact: ArtifactInfo, val durationMs: Long, val warnings: List<String>) : BuilderEvent
    data class BuildFailed(val fault: RuntimeFault, val stageIndex: Int?, val stageTitle: String?, val durationMs: Long) : BuilderEvent
    data class BuildCancelled(val stageIndex: Int?, val stageTitle: String?, val durationMs: Long) : BuilderEvent
    data class LogUpdated(val errorLines: Int, val newErrorLines: Int) : BuilderEvent
    data class SettingsChanged(val settings: BuilderSettings) : BuilderEvent
    data class MessagePosted(val id: Long, val text: String) : BuilderEvent
    data object MessageConsumed : BuilderEvent
    data object ErrorsViewed : BuilderEvent
    data object ResultCleared : BuilderEvent
}

/**
 * 状态归约（纯函数）：所有界面状态只经这里变化。
 *
 * 守卫：
 *  - 「成功」事件只在全部阶段完成后才被接受，否则按失败处理（不把失败显示成成功）；
 *  - 构建进行中不接受切换路径 / 修改选项；
 *  - 选择的项目把当前路径判为必然失败时，自动改用预检推荐路径（仍可手动改回）。
 */
object BuilderReducer {

    /** 把运行时快照经既有握手引导（HandshakeGuide）归入界面状态。 */
    fun statusFor(snapshot: HandshakeGuide.RuntimeSnapshot, nowEpochMs: Long): RuntimeStatus {
        val guidance = HandshakeGuide.route(snapshot)
            ?: return RuntimeStatus.Ready(snapshot.pluginVersion, nowEpochMs)
        return when (guidance.kind) {
            HandshakeGuide.FailureKind.DEP_MISSING -> RuntimeStatus.DependencyMissing(guidance.humanMessage)
            HandshakeGuide.FailureKind.DEP_VERSION -> RuntimeStatus.UpgradeNeeded(guidance.humanMessage)
            HandshakeGuide.FailureKind.HOST_TOO_OLD -> RuntimeStatus.HostTooOld(guidance.humanMessage)
            HandshakeGuide.FailureKind.AUTH_NEEDED -> RuntimeStatus.AuthorizationNeeded(guidance.humanMessage)
            HandshakeGuide.FailureKind.ASSETS_NOT_READY -> RuntimeStatus.Preparing(guidance.humanMessage)
            HandshakeGuide.FailureKind.PROBE_BLOCKED -> RuntimeStatus.PlatformLimited(guidance.humanMessage)
        }
    }

    fun reduce(state: BuilderState, event: BuilderEvent): BuilderState = when (event) {
        is BuilderEvent.RuntimeChecked -> state.copy(
            runtime = event.status,
            snapshot = event.snapshot ?: state.snapshot,
        )
        is BuilderEvent.TabSelected -> state.copy(tab = event.tab)
        is BuilderEvent.ProjectSelected -> {
            val verdict = event.verdict
            val nextPath = state.path
                .takeIf { verdict == null || it !in verdict.hardBlocked }
                ?: verdict?.recommended
                ?: state.path
            state.copy(project = event.project, verdict = verdict, path = nextPath, result = null)
        }
        is BuilderEvent.PathSelected ->
            if (state.build != null) state else state.copy(path = event.path, result = null)
        is BuilderEvent.OptionsChanged ->
            if (state.build != null) state else state.copy(options = event.options)
        is BuilderEvent.BuildStarted -> state.copy(
            build = BuildProgress(event.stages, event.startedAtEpochMs, event.path),
            result = null,
        )
        is BuilderEvent.StageStarted -> state.updateStage(event.index) { it.copy(status = StageStatus.RUNNING) }
        is BuilderEvent.StageFinished -> state.updateStage(event.index) {
            it.copy(
                status = if (event.exitCode == 0) StageStatus.DONE else StageStatus.FAILED,
                exitCode = event.exitCode,
                durationMs = event.durationMs,
                truncated = event.truncated,
            )
        }
        is BuilderEvent.StageFailed -> state.updateStage(event.index) { it.copy(status = StageStatus.FAILED) }
        BuilderEvent.CancelRequested ->
            state.build?.let { state.copy(build = it.copy(cancelRequested = true)) } ?: state
        is BuilderEvent.BuildSucceeded -> {
            val build = state.build
            if (build == null || build.stages.any { it.status != StageStatus.DONE }) {
                state.finish(
                    RuntimeFault.internal("构建阶段尚未全部完成，未接受成功结果"),
                    build?.runningStageTitle(),
                    event.durationMs,
                )
            } else {
                state.copy(
                    build = null,
                    result = BuildResult.Success(event.artifact, event.durationMs, event.warnings),
                    unreadErrors = 0,
                )
            }
        }
        is BuilderEvent.BuildFailed -> state.finish(
            event.fault,
            event.fault.stageTitle ?: state.build?.runningStageTitle(),
            event.durationMs,
        )
        is BuilderEvent.BuildCancelled -> {
            val build = state.build
            if (build == null) {
                state
            } else {
                var next = state
                if (event.stageIndex != null) {
                    for (index in event.stageIndex until build.stages.size) {
                        next = next.updateStage(index) { stage ->
                            if (stage.status == StageStatus.RUNNING || stage.status == StageStatus.PENDING) {
                                stage.copy(status = StageStatus.SKIPPED)
                            } else {
                                stage
                            }
                        }
                    }
                }
                next.copy(
                    build = null,
                    result = BuildResult.Cancelled(event.stageTitle ?: build.runningStageTitle(), event.durationMs),
                )
            }
        }
        is BuilderEvent.LogUpdated -> state.copy(
            logVersion = state.logVersion + 1,
            logErrors = event.errorLines,
            unreadErrors = state.unreadErrors + event.newErrorLines,
        )
        is BuilderEvent.SettingsChanged -> state.copy(settings = event.settings)
        is BuilderEvent.MessagePosted -> state.copy(message = UiMessage(event.id, event.text))
        BuilderEvent.MessageConsumed -> state.copy(message = null)
        BuilderEvent.ErrorsViewed -> state.copy(unreadErrors = 0)
        BuilderEvent.ResultCleared -> state.copy(result = null)
    }

    private fun BuilderState.updateStage(index: Int, transform: (StageProgress) -> StageProgress): BuilderState {
        val current = build ?: return this
        if (index !in current.stages.indices) return this
        return copy(
            build = current.copy(
                stages = current.stages.mapIndexed { i, stage -> if (i == index) transform(stage) else stage },
            ),
        )
    }

    /** 收尾：进行中的阶段记为失败、未开始的阶段记为跳过，并落下结果。 */
    private fun BuilderState.finish(fault: RuntimeFault, stageTitle: String?, durationMs: Long): BuilderState {
        val current = build
        var next = this
        if (current != null) {
            for (index in current.stages.indices) {
                next = next.updateStage(index) { stage ->
                    when (stage.status) {
                        StageStatus.RUNNING -> stage.copy(status = StageStatus.FAILED)
                        StageStatus.PENDING -> stage.copy(status = StageStatus.SKIPPED)
                        else -> stage
                    }
                }
            }
        }
        val resolved = fault.copy(stageTitle = fault.stageTitle ?: stageTitle)
        return next.copy(build = null, result = BuildResult.Failure(resolved, durationMs))
    }
}
