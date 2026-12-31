package com.abyss.plugin.appbuilder.runtime

/**
 * 构建环境（工具链）目录（纯 JVM）：每条构建路径需要哪些组件、对应哪些 Alpine 软件包、
 * 用什么命令检查是否已安装。界面据此显示「环境状态」并一键安装；安装动作本身是
 * 会话里的 `apk add`（argv 数组），不经过任何 shell 字符串拼接。
 */
data class ToolchainComponent(
    val id: String,
    val label: String,
    /** 对应的 Alpine 软件包（为空表示不能靠 apk 安装，需另行提供）。 */
    val packages: List<String>,
    /** 检查命令（退出码 0 = 已安装；输出首行作为版本号）。 */
    val checkArgv: List<String>,
    val required: Boolean,
    val hint: String,
)

data class ComponentStatus(val component: ToolchainComponent, val installed: Boolean, val version: String)

data class ToolchainStatus(val path: BuildPath, val components: List<ComponentStatus>) {
    /** 必需但缺失的组件（按目录顺序）。 */
    val missingRequired: List<ToolchainComponent>
        get() = components.filter { !it.installed && it.component.required }.map { it.component }

    /** 可经 apk 安装的缺失软件包（去重、保持目录顺序）。 */
    val missingPackages: List<String>
        get() = components.filter { !it.installed }.flatMap { it.component.packages }.distinct()

    fun isReady(): Boolean = missingRequired.isEmpty()
}

object ToolchainCatalog {

    val JDK = ToolchainComponent(
        id = "jdk",
        label = "JDK 17",
        packages = listOf("openjdk17-jdk"),
        checkArgv = listOf("java", "-version"),
        required = true,
        hint = "Gradle 与 Android 构建插件的运行时（Alpine 社区源 openjdk17-jdk，约 150 MB）。",
    )

    val GRADLE = ToolchainComponent(
        id = "gradle",
        label = "Gradle",
        packages = listOf("gradle"),
        checkArgv = listOf("gradle", "--version"),
        required = true,
        hint = "Alpine 社区源自带 Gradle 8.14；标准 Android 工程直接使用系统 Gradle。",
    )

    val UTILS = ToolchainComponent(
        id = "utils",
        label = "解压与下载工具",
        packages = listOf("unzip", "zip", "curl"),
        checkArgv = listOf("unzip", "-v"),
        required = false,
        hint = "项目导入与 Android SDK 命令行工具下载所需。",
    )

    val ANDROID_SDK = ToolchainComponent(
        id = "android-sdk",
        label = "Android SDK 平台包",
        packages = emptyList(),
        // sdkmanager 安装在工作区的 android-sdk/ 下、不在 PATH 上：按路径检查（此前用裸命令名，检查永远失败）。
        checkArgv = listOf("android-sdk/cmdline-tools/latest/bin/sdkmanager", "--version"),
        required = true,
        hint = "Android SDK 命令行工具不在 Alpine 源里：构建器会从 Google 官方地址下载并安装平台包（约 100 MB）。",
    )

    val AAPT2 = ToolchainComponent(
        id = "aapt2",
        label = "aapt2（ARM64）",
        packages = emptyList(),
        checkArgv = listOf("toolchain/bin/aapt2", "version"),
        required = true,
        hint = "Android 资源编译器。官方 Maven 只提供 x86_64 版本，手机上需要 ARM64 版：请把 aapt2 可执行文件放到" +
            "工作区 toolchain/bin/ 目录（可用 Linux 运行环境插件的文件面板导入），构建器会自动让 Gradle 使用它。",
    )

    val PYTHON = ToolchainComponent(
        id = "python",
        label = "Python 3 与 pip",
        packages = listOf("python3", "py3-pip"),
        checkArgv = listOf("python3", "--version"),
        required = true,
        hint = "脚本构建路径的运行时。",
    )

    /** 某条构建路径需要的组件（按安装顺序）。 */
    fun forPath(path: BuildPath): List<ToolchainComponent> = when (path) {
        BuildPath.GRADLE -> listOf(JDK, GRADLE, UTILS, ANDROID_SDK, AAPT2)
        BuildPath.ANPYRA -> listOf(PYTHON)
        BuildPath.AAPT2_SHELL -> listOf(AAPT2)
    }

    /** 由检查结果生成状态：argv 退出码 0 即已安装，输出首行为版本号。 */
    fun status(path: BuildPath, checks: Map<String, Pair<Int, String>>): ToolchainStatus =
        ToolchainStatus(
            path = path,
            components = forPath(path).map { component ->
                val result = checks[component.id]
                ComponentStatus(
                    component = component,
                    installed = result?.first == 0,
                    version = result?.second?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
                )
            },
        )
}
