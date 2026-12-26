package com.abyss.plugin.appbuilder.precheck

/**
 * 项目自动识别（纯 JVM · 只看文件形态与少量清单文本，零构建动作）。
 *
 * 输入是项目目录的相对路径清单与几份关键清单文件的内容（settings / 模块构建脚本 /
 * AndroidManifest / package.json / pubspec.yaml），输出结构化的 [ProjectProfile]：
 * 项目类型、应用名、包名、语言、是否 Compose、模块列表、推荐构建路径与所需的
 * 构建环境（Alpine 软件包名）。界面据此展示「识别结果」并一键安装环境。
 */
data class ProjectInput(
    /** 相对路径（`/` 分隔，根目录下的文件直接是文件名）。 */
    val files: List<String>,
    /** 关键清单文件内容（路径 → 文本；读取方限制单文件 64KB）。 */
    val contents: Map<String, String> = emptyMap(),
)

enum class ProjectType(val id: String, val label: String) {
    ANDROID_GRADLE("android-gradle", "Android 工程（Gradle）"),
    ANDROID_GRADLE_MULTI("android-gradle-multi", "Android 多模块工程（Gradle）"),
    JAVA_GRADLE("java-gradle", "Java / Kotlin 工程（Gradle）"),
    WEB_HTML("web-html", "网页 / HTML 应用"),
    PYTHON("python", "Python 工程"),
    FLUTTER("flutter", "Flutter 工程"),
    REACT_NATIVE("react-native", "React Native 工程"),
    NODE("node", "Node.js 工程"),
    EMPTY("empty", "空目录"),
    UNKNOWN("unknown", "未识别");
}

data class ProjectProfile(
    val type: ProjectType,
    val appName: String,
    val packageName: String?,
    val applicationId: String?,
    val languages: Set<String>,
    val usesCompose: Boolean,
    val modules: List<String>,
    val recommendedPath: ProjectShape.Path,
    /** 构建所需的 Alpine 软件包（`apk add`）；为空表示无需额外安装。 */
    val requiredPackages: List<String>,
    /** 识别过程中给出的人话提示（资源约束、已知限制等）。 */
    val notes: List<String>,
)

object ProjectDetector {

    private val SETTINGS_FILES = setOf("settings.gradle", "settings.gradle.kts")
    private val GRADLE_BUILD_FILES = setOf("build.gradle", "build.gradle.kts")
    private val ANDROID_PLUGIN = Regex("""com\.android\.(application|library)""")
    private val ROOT_NAME = Regex("""rootProject\.name\s*=\s*["']([^"']+)["']""")
    private val APPLICATION_ID = Regex("""(?:applicationId|namespace)\s*=\s*["']([A-Za-z0-9_.]+)["']""")
    private val MANIFEST_PACKAGE = Regex("""package\s*=\s*["']([A-Za-z0-9_.]+)["']""")
    private val INCLUDE = Regex("""include\s*\(([^)]*)\)""")
    private val QUOTED = Regex("""["']([^"']+)["']""")

    fun detect(input: ProjectInput, fallbackName: String = "项目"): ProjectProfile {
        val files = input.files.map { it.replace('\\', '/') }.toSet()
        val contents = input.contents.entries.associate { it.key.replace('\\', '/') to it.value }
        val settingsText = SETTINGS_FILES.firstNotNullOfOrNull { contents[it] }.orEmpty()
        val buildTexts = files.filter { it.substringAfterLast('/') in GRADLE_BUILD_FILES }
            .mapNotNull { contents[it] }
            .joinToString("\n")
        val hasGradle = files.any { it.substringAfterLast('/') in SETTINGS_FILES } ||
            files.any { it.substringAfterLast('/') in GRADLE_BUILD_FILES }
        val hasManifest = files.any { it.endsWith("AndroidManifest.xml") }
        val hasPubspec = files.any { it.endsWith("pubspec.yaml") }
        val packageJson = files.firstOrNull { it.substringAfterLast('/') == "package.json" }?.let { contents[it] }
        val hasHtml = files.any { it.substringAfterLast('/') == "index.html" || it.endsWith(".html") }
        val hasPython = files.any { it.endsWith(".py") }
        val hasKotlin = files.any { it.endsWith(".kt") }
        val hasJava = files.any { it.endsWith(".java") }
        val hasJs = files.any { it.endsWith(".js") || it.endsWith(".ts") || it.endsWith(".tsx") || it.endsWith(".jsx") }

        val android = (ANDROID_PLUGIN.containsMatchIn(buildTexts) || hasManifest) && hasGradle
        val modules = parseIncludes(settingsText)
        val compose = buildTexts.contains("androidx.compose") || buildTexts.contains("org.jetbrains.kotlin.plugin.compose") ||
            buildTexts.contains("kotlin(\"plugin.compose\")")

        val type = when {
            files.isEmpty() -> ProjectType.EMPTY
            android && modules.size >= 2 -> ProjectType.ANDROID_GRADLE_MULTI
            android -> ProjectType.ANDROID_GRADLE
            hasGradle -> ProjectType.JAVA_GRADLE
            hasPubspec && (contents["pubspec.yaml"] ?: "").contains("flutter") -> ProjectType.FLUTTER
            packageJson?.contains("react-native") == true -> ProjectType.REACT_NATIVE
            packageJson != null -> ProjectType.NODE
            hasPython && !hasHtml -> ProjectType.PYTHON
            hasHtml -> ProjectType.WEB_HTML
            else -> ProjectType.UNKNOWN
        }

        val manifestText = files.firstOrNull { it.endsWith("AndroidManifest.xml") }?.let { contents[it] }.orEmpty()
        val packageName = MANIFEST_PACKAGE.find(manifestText)?.groupValues?.get(1)
        val applicationId = APPLICATION_ID.find(buildTexts)?.groupValues?.get(1) ?: packageName
        val appName = ROOT_NAME.find(settingsText)?.groupValues?.get(1)
            ?: packageJson?.let { Regex(""""name"\s*:\s*"([^"]+)"""").find(it)?.groupValues?.get(1) }
            ?: fallbackName

        val languages = buildSet {
            if (hasKotlin || buildTexts.contains("kotlin")) add("Kotlin")
            if (hasJava) add("Java")
            if (hasPython) add("Python")
            if (hasJs) add("JavaScript")
        }

        val notes = mutableListOf<String>()
        val recommended: ProjectShape.Path
        val packages: List<String>
        when (type) {
            ProjectType.ANDROID_GRADLE, ProjectType.ANDROID_GRADLE_MULTI, ProjectType.JAVA_GRADLE -> {
                recommended = ProjectShape.Path.GRADLE
                packages = if (android) ANDROID_PACKAGES else JVM_PACKAGES
                if (type == ProjectType.ANDROID_GRADLE_MULTI) notes += "多模块工程：预计 15–30 分钟，依赖下载量较大（可复用缓存）"
                else notes += "标准 Gradle 构建：预计 10–30 分钟 · JVM 堆上限 2048m"
                if (compose) notes += "Compose 工程：首次构建需下载 Compose 依赖（约 100 MB）"
                if (android) notes += "Android 工程另需 Android SDK 平台包与 ARM64 版 aapt2（见「工具链」页）"
            }
            ProjectType.PYTHON -> {
                recommended = ProjectShape.Path.ANPYRA
                packages = PYTHON_PACKAGES
                notes += "轻量工程走脚本构建（秒级 ~ 1 分钟）"
            }
            ProjectType.WEB_HTML -> {
                recommended = ProjectShape.Path.AAPT2_SHELL
                packages = emptyList()
                notes += "网页内容走固定壳打包（1 – 3 分钟），需要 ARM64 版 aapt2"
            }
            ProjectType.FLUTTER, ProjectType.REACT_NATIVE -> {
                recommended = ProjectShape.Path.GRADLE
                packages = ANDROID_PACKAGES
                notes += "${type.label}：构建器只负责安装环境并执行 Gradle，${if (type == ProjectType.FLUTTER) "Flutter SDK" else "Node 与 RN 依赖"}需先在 Linux 插件终端里准备"
            }
            ProjectType.NODE -> {
                recommended = ProjectShape.Path.ANPYRA
                packages = emptyList()
                notes += "Node.js 工程不是 Android 安装包工程：建议在 Linux 插件终端里直接运行，或改用网页模板"
            }
            ProjectType.EMPTY -> {
                recommended = ProjectShape.Path.GRADLE
                packages = emptyList()
                notes += "目录为空：可以用「新建 Material 3 项目」生成一个可构建的 M3 工程"
            }
            ProjectType.UNKNOWN -> {
                recommended = ProjectShape.Path.GRADLE
                packages = emptyList()
                notes += "未识别出工程类型：若这是 Android 工程请确认包含 settings.gradle(.kts)"
            }
        }
        return ProjectProfile(
            type = type,
            appName = appName,
            packageName = packageName,
            applicationId = applicationId,
            languages = languages,
            usesCompose = compose,
            modules = modules,
            recommendedPath = recommended,
            requiredPackages = packages,
            notes = notes,
        )
    }

    private fun parseIncludes(settings: String): List<String> {
        val result = LinkedHashSet<String>()
        INCLUDE.findAll(settings).forEach { match ->
            QUOTED.findAll(match.groupValues[1]).forEach { quoted ->
                result += quoted.groupValues[1].removePrefix(":")
            }
        }
        return result.toList()
    }

    companion object {
        /** 标准 Gradle（Android）路径所需的 Alpine 软件包。 */
        val ANDROID_PACKAGES: List<String> = listOf("openjdk17-jdk", "gradle", "unzip", "zip", "curl")

        /** 纯 JVM 工程所需的 Alpine 软件包。 */
        val JVM_PACKAGES: List<String> = listOf("openjdk17-jdk", "gradle", "unzip", "curl")

        /** 脚本构建路径所需的 Alpine 软件包。 */
        val PYTHON_PACKAGES: List<String> = listOf("python3", "py3-pip")
    }
}
