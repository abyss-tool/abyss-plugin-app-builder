package com.abyss.plugin.appbuilder.pipeline

import com.abyss.plugin.appbuilder.runtime.BuildOptions
import com.abyss.plugin.appbuilder.runtime.BuildPath
import com.abyss.plugin.appbuilder.runtime.BuildPlans
import com.abyss.plugin.appbuilder.runtime.BuildStage
import com.abyss.plugin.appbuilder.runtime.BuildVariant

/** 模板渲染选项：与构建类型相关的命令参数（与经典三路径共用同一份 [BuildPlans] 定义）。 */
data class RenderOptions(
    val variant: BuildVariant = BuildVariant.DEBUG,
    val heapMb: Int = BuildOptions.DEFAULT_HEAP_MB,
    val verboseLogs: Boolean = false,
    /** 为假时不展开 `std/gradle-env`（与经典构建的「自动安装构建环境」开关同义）。 */
    val autoInstallToolchain: Boolean = true,
)

/**
 * 内置流水线模板（开箱即用；导出成 `builder.pipeline.json` 后可改造成自己的流水线）。
 * 模板只组合 [PipelineLibrary] 的内置步骤组，步骤正文（命令 / 环境）与经典三路径同源。
 */
enum class PipelineTemplate(
    val id: String,
    val title: String,
    val summary: String,
    val duration: String,
    val includes: List<String>,
    val artifact: String,
) {
    GRADLE_DEBUG(
        "tpl-gradle-debug", "Gradle · 调试包",
        "标准 Android 工程：导入 → 安装构建环境 → 工具链自检 → assembleDebug → 产物校验。源码与依赖声明未变时直接命中缓存，不再执行 Gradle。",
        "10 – 30 分钟（命中缓存：秒级）",
        listOf(PipelineLibrary.IMPORT, PipelineLibrary.GRADLE_ENV, PipelineLibrary.GRADLE_ASSEMBLE, PipelineLibrary.VERIFY),
        "project/*build/outputs/apk/debug/*.apk",
    ),
    GRADLE_RELEASE(
        "tpl-gradle-release", "Gradle · 发布包",
        "assembleRelease + 产物校验；产物带 SHA-256 内容指纹，便于追溯。",
        "10 – 30 分钟（命中缓存：秒级）",
        listOf(PipelineLibrary.IMPORT, PipelineLibrary.GRADLE_ENV, PipelineLibrary.GRADLE_ASSEMBLE, PipelineLibrary.VERIFY),
        "project/*build/outputs/apk/release/*.apk",
    ),
    GRADLE_CHECK(
        "tpl-gradle-check", "Gradle · 构建并检查",
        "在调试包基础上追加单元测试与 Lint（两步互不依赖，失败只记录不中断），最后校验产物。",
        "15 – 40 分钟",
        listOf(PipelineLibrary.IMPORT, PipelineLibrary.GRADLE_ENV, PipelineLibrary.GRADLE_ASSEMBLE, PipelineLibrary.GRADLE_CHECK, PipelineLibrary.VERIFY),
        "project/*build/outputs/apk/debug/*.apk",
    ),
    AAPT2_SHELL(
        "tpl-aapt2-shell", "aapt2 + 固定壳",
        "标准资源结构 / HTML 内容打包：资源编译 → 链接 → 注入固定壳 DEX，三步各自缓存，改资源只重跑受影响的步骤。",
        "1 – 3 分钟",
        listOf(PipelineLibrary.IMPORT, PipelineLibrary.AAPT2, PipelineLibrary.VERIFY),
        "${BuildPlans.PROJECT_DIR}/${BuildPlans.FIXED_ARTIFACT}",
    ),
    ANPYRA(
        "tpl-anpyra", "Anpyra 纯 Python",
        "轻量 Python 工程的脚本构建：导入 → 构建 → 产物校验。",
        "秒级 ~ 1 分钟",
        listOf(PipelineLibrary.IMPORT, PipelineLibrary.ANPYRA, PipelineLibrary.VERIFY),
        "${BuildPlans.PROJECT_DIR}/${BuildPlans.FIXED_ARTIFACT}",
    );

    companion object {
        fun fromId(id: String): PipelineTemplate? = entries.firstOrNull { it.id == id }
    }
}

/**
 * 内置步骤组（`includes` 引用）与模板渲染。
 *
 * 组合规则（[resolve]）：
 *  - `includes` 里的步骤先展开，再与本定义的 `steps` 合并；id 相同时**后出现的定义整体覆盖**前者
 *    （想换掉 `assemble` 的命令，就在 `steps` 里再写一个同 id 的步骤）；
 *  - 步骤组内部的 `needs` 是「软依赖」：引用的步骤不存在时直接忽略（例如没有引入 `std/gradle-env`
 *    时，`preflight` 只依赖 `import`）；用户自己写的 `needs` 必须指向存在的步骤；
 *  - `std/verify` 的校验对象就是流水线的 `artifact`，没有 `artifact` 时该步骤组不产生步骤。
 */
object PipelineLibrary {

    const val IMPORT: String = "std/import"
    const val GRADLE_ENV: String = "std/gradle-env"
    const val GRADLE_ASSEMBLE: String = "std/gradle-assemble"
    const val GRADLE_CHECK: String = "std/gradle-check"
    const val AAPT2: String = "std/aapt2"
    const val ANPYRA: String = "std/anpyra"
    const val VERIFY: String = "std/verify"

    data class Include(val id: String, val summary: String)

    val INCLUDES: List<Include> = listOf(
        Include(IMPORT, "导入：把项目归档解包到 project/"),
        Include(GRADLE_ENV, "构建环境：JDK / Gradle / Android SDK 命令行工具 / 平台包 / aapt2 覆盖（不缓存）"),
        Include(GRADLE_ASSEMBLE, "Gradle 构建：工具链自检 + assembleDebug / assembleRelease（按源码内容缓存）"),
        Include(GRADLE_CHECK, "质量检查：单元测试 + Lint（失败只记录不中断）"),
        Include(AAPT2, "aapt2 固定壳：资源编译 → 链接 → 注入壳 DEX（三步各自缓存）"),
        Include(ANPYRA, "Anpyra 脚本构建（按源码内容缓存）"),
        Include(VERIFY, "产物校验：存在且非空，输出 SHA-256 与大小"),
    )

    val INCLUDE_IDS: List<String> get() = INCLUDES.map { it.id }

    fun include(id: String): Include? = INCLUDES.firstOrNull { it.id == id }

    /** Gradle 步骤共用的源码输入（排除构建目录，改了 build/ 下的文件不会让缓存失效）。 */
    val SOURCE_INPUTS: List<String> = listOf("project/**")
    val SOURCE_EXCLUDE: List<String> = listOf("project/**/build/**", "project/.gradle/**", "project/.kotlin/**")

    private fun buildOptions(variant: BuildVariant, heapMb: Int, verbose: Boolean) =
        BuildOptions(variant = variant, heapMb = heapMb, verboseLogs = verbose)

    private fun stage(path: BuildPath, id: String, options: BuildOptions): BuildStage =
        BuildPlans.stagesFor(path, options).first { it.id == id }

    private fun BuildStage.toStep(
        needs: List<String>,
        inputs: List<String> = emptyList(),
        exclude: List<String> = emptyList(),
        outputs: List<String> = emptyList(),
        cache: CachePolicy = CachePolicy.AUTO,
        continueOnError: Boolean = false,
    ): StepSpec = StepSpec(
        id = id,
        title = title,
        argv = argv,
        cwd = cwd,
        env = env,
        inputs = inputs,
        exclude = exclude,
        outputs = outputs,
        needs = needs,
        cache = cache,
        timeoutSec = timeoutSec,
        continueOnError = continueOnError,
    )

    /** 某个内置步骤组的步骤（软依赖指向其它步骤组的 id）。 */
    fun includeSteps(id: String, options: RenderOptions): List<StepSpec>? = when (id) {
        IMPORT -> listOf(
            stage(BuildPath.GRADLE, "import", BuildOptions()).toStep(needs = emptyList(), cache = CachePolicy.NEVER),
        )
        GRADLE_ENV -> if (!options.autoInstallToolchain) {
            emptyList()
        } else {
            BuildPlans.provisioningStages(BuildPath.GRADLE, BuildOptions(autoInstallToolchain = true)).map {
                it.toStep(
                    needs = when (it.id) {
                        "env-packages" -> emptyList()
                        "env-aapt2", "env-sdk" -> listOf("env-packages")
                        else -> listOf("env-sdk")
                    },
                    cache = CachePolicy.NEVER,
                )
            }
        }
        GRADLE_ASSEMBLE -> {
            val build = buildOptions(options.variant, options.heapMb, options.verboseLogs)
            listOf(
                stage(BuildPath.GRADLE, "preflight", build).toStep(needs = listOf("import", "env-aapt2"), cache = CachePolicy.NEVER),
                stage(BuildPath.GRADLE, "assemble", build).toStep(
                    needs = listOf("preflight"),
                    inputs = SOURCE_INPUTS,
                    exclude = SOURCE_EXCLUDE,
                    outputs = listOf(artifactPattern(options.variant)),
                ),
            )
        }
        GRADLE_CHECK -> {
            val assemble = stage(BuildPath.GRADLE, "assemble", buildOptions(options.variant, options.heapMb, options.verboseLogs))
            // 前缀 = 任务名之前的全部参数（含堆内存 -Dorg.gradle.jvmargs 与详细日志开关）：
            // 堆上限从 GRADLE_OPTS 搬到 -D 之后，固定取前三项会让 test / lint 丢掉堆设置。
            val prefix = assemble.argv.dropLast(1)
            listOf(
                StepSpec(
                    id = "test", title = "单元测试", argv = prefix + "test", cwd = assemble.cwd, env = assemble.env,
                    inputs = SOURCE_INPUTS, exclude = SOURCE_EXCLUDE,
                    outputs = listOf("project/**/build/test-results/**"),
                    needs = listOf("preflight"), continueOnError = true,
                ),
                StepSpec(
                    id = "lint", title = "Lint 检查", argv = prefix + "lint", cwd = assemble.cwd, env = assemble.env,
                    inputs = SOURCE_INPUTS, exclude = SOURCE_EXCLUDE,
                    outputs = listOf("project/**/build/reports/**"),
                    needs = listOf("preflight"), continueOnError = true,
                ),
            )
        }
        AAPT2 -> {
            val build = BuildOptions(variant = options.variant)
            listOf(
                stage(BuildPath.AAPT2_SHELL, "resources", build).toStep(
                    needs = listOf("import"),
                    inputs = listOf("project/res/**"),
                    outputs = listOf("project/build/compiled.zip"),
                ),
                stage(BuildPath.AAPT2_SHELL, "link", build).toStep(
                    needs = listOf("resources"),
                    inputs = listOf("project/AndroidManifest.xml", "project/build/compiled.zip"),
                    outputs = listOf("project/build/app-unsigned.apk"),
                ),
                stage(BuildPath.AAPT2_SHELL, "dex", build).toStep(
                    needs = listOf("link"),
                    inputs = listOf("project/build/app-unsigned.apk", "toolchain/shell/classes.dex"),
                    outputs = listOf("project/build/app-unsigned.apk"),
                ),
            )
        }
        ANPYRA -> listOf(
            stage(BuildPath.ANPYRA, "build", BuildOptions()).toStep(
                needs = listOf("import"),
                inputs = SOURCE_INPUTS,
                exclude = SOURCE_EXCLUDE,
                outputs = listOf("project/${BuildPlans.FIXED_ARTIFACT}"),
            ),
        )
        VERIFY -> listOf(
            StepSpec(
                id = "verify", title = "产物校验",
                argv = PipelineScripts.argv(PipelineScripts.VERIFY, listOf("{{artifact}}")),
                needs = listOf("assemble", "dex", "build"),
                cache = CachePolicy.NEVER,
                timeoutSec = 120,
            ),
        )
        else -> null
    }

    fun artifactPattern(variant: BuildVariant): String = "project/*build/outputs/apk/${variant.outputDirName}/*.apk"

    /** 展开步骤组并合并（见类注释的组合规则）。未知的步骤组 id 原样保留，由校验报错。 */
    fun resolve(spec: PipelineSpec, options: RenderOptions = RenderOptions()): PipelineSpec {
        val expanded = ArrayList<StepSpec>()
        spec.includes.forEach { id ->
            includeSteps(id, options)?.forEach { step ->
                if (step.id == "verify") {
                    if (!spec.hasArtifact) return@forEach
                    expanded += step.copy(argv = PipelineScripts.argv(PipelineScripts.VERIFY, listOf(spec.artifact)))
                } else {
                    expanded += step
                }
            }
        }
        val known = expanded.map { it.id }.toSet() + spec.steps.map { it.id }
        val merged = LinkedHashMap<String, StepSpec>()
        expanded.map { it.copy(needs = it.needs.filter { need -> need in known }) }.forEach { merged[it.id] = it }
        spec.steps.forEach { merged[it.id] = it }
        return spec.copy(steps = merged.values.toList())
    }

    /** 内置模板的原始定义（只含步骤组引用与产物模式，即导出成文件时的形态）。 */
    fun templateBase(template: PipelineTemplate): PipelineSpec = PipelineSpec(
        id = template.id,
        title = template.title,
        summary = template.summary,
        includes = template.includes,
        artifact = template.artifact,
    )

    /** 内置模板 → 可直接运行的流水线（已展开、已校验）。 */
    fun template(template: PipelineTemplate, options: RenderOptions = RenderOptions()): PipelineSpec {
        val base = templateBase(template)
        val resolved = resolve(base, options)
        val errors = PipelinePlanner.validate(resolved)
        require(errors.isEmpty()) { "内置模板 ${template.id} 不合法：${errors.joinToString("；")}" }
        return resolved
    }
}
