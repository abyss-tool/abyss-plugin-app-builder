package com.abyss.plugin.appbuilder.pipeline

import com.abyss.plugin.appbuilder.runtime.BuildVariant
import com.abyss.plugin.appbuilder.runtime.ExecRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 极简 JSON：严格语法 + 读写往返。 */
class MiniJsonTest {

    @Test
    fun `解析 - 对象数组字符串数字布尔空值 - 转义与嵌套`() {
        // 手写 JSON：数字原文保留、嵌套对象、布尔 / 空值、空数组。
        val text = """
            {"a":[1,-2,3.5,1e3],"b":{"c":"ok"},"d":true,"e":false,"f":null,
             "g":[]}
        """.trimIndent()
        val root = MiniJson.parse(text) as JsonValue.Obj
        assertEquals(listOf("1", "-2", "3.5", "1e3"), (root.members["a"] as JsonValue.Arr).items.map { (it as JsonValue.Num).raw })
        assertEquals(JsonValue.Str("ok"), (root.members["b"] as JsonValue.Obj).members["c"])
        assertEquals(JsonValue.Bool(true), root.members["d"])
        assertEquals(JsonValue.Bool(false), root.members["e"])
        assertEquals(JsonValue.Null, root.members["f"])
        assertEquals(JsonValue.Arr(emptyList()), root.members["g"])

        // 转义序列逐个核对：引号 / 反斜杠 / 换行 / 制表 / \u 基本平面与代理对。
        val escapes = MiniJson.parse(""""a\"b\\c\nd\te\u0041\u4e2d\uD83D\uDE00"""") as JsonValue.Str
        assertEquals("a\"b\\c\nd\teA中\uD83D\uDE00", escapes.value)
    }

    @Test
    fun `拒绝 - 注释 尾随逗号 单引号 控制字符 重复键 截断 超深`() {
        val bad = listOf(
            """{"a":1,}""",
            """{"a":1,"a":2}""",
            """{'a':1}""",
            """{"a":"x}""",
            """{"a":1} extra""",
            """{"a":"line
break"}""",
            """// c
{"a":1}""",
            """{"a":trUe}""",
            """[-]""",
        )
        bad.forEach { text ->
            val error = runCatching { MiniJson.parse(text) }.exceptionOrNull()
            assertNotNull("应拒绝：$text", error)
            assertTrue("应给出位置：$text", error is MiniJson.JsonException && error.message!!.contains("第"))
        }
        val deep = "[".repeat(MiniJson.MAX_DEPTH + 2) + "]".repeat(MiniJson.MAX_DEPTH + 2)
        assertTrue(runCatching { MiniJson.parse(deep) }.exceptionOrNull() is MiniJson.JsonException)
    }

    @Test
    fun `写入 - 往返一致 - 控制字符转义 - 键顺序保持`() {
        val members = LinkedHashMap<String, JsonValue>()
        members["z"] = JsonValue.Str("a\"b\\c\n\t\u0001")
        members["a"] = JsonValue.Arr(listOf(JsonValue.Num("1"), JsonValue.Null, JsonValue.Bool(false)))
        members["m"] = JsonValue.Obj(LinkedHashMap<String, JsonValue>().apply { this["k"] = JsonValue.Str("v") })
        val value = JsonValue.Obj(members)
        val compact = MiniJson.write(value)
        assertEquals("""{"z":"a\"b\\c\n\t\u0001","a":[1,null,false],"m":{"k":"v"}}""", compact)
        assertEquals(value, MiniJson.parse(compact))
        assertEquals(value, MiniJson.parse(MiniJson.writePretty(value)))
        assertTrue(MiniJson.writePretty(value).contains("\n  \"a\": ["))
    }
}

/** 流水线文件编解码：严格字段 + 步骤组合并 + 与内置模板往返。 */
class PipelineJsonTest {

    private val sample = """
        {
          "schema": "abyss-builder-pipeline-v1",
          "id": "my-app",
          "title": "我的应用",
          "summary": "示例",
          "includes": ["std/import", "std/gradle-env", "std/gradle-assemble", "std/verify"],
          "artifact": "project/*build/outputs/apk/debug/*.apk",
          "steps": [
            {"id": "notice", "title": "提示", "argv": ["echo", "hello"], "needs": ["import"], "cache": "never"},
            {"id": "assemble", "title": "自定义编译", "argv": ["gradle", "--no-daemon", "assembleDebug"],
             "cwd": "project", "env": {"GRADLE_OPTS": "-Xmx1024m"}, "inputs": ["project/**"],
             "exclude": ["project/**/build/**"], "outputs": ["project/app/build/outputs/apk/debug/*.apk"],
             "needs": ["preflight"], "timeout": 1200, "retries": 1, "if": "inputs-exist", "continueOnError": true}
          ]
        }
    """.trimIndent()

    @Test
    fun `解码 - 步骤组按原样保留 - 运行前展开 - 同 id 覆盖 - 软依赖按实际存在的步骤收敛`() {
        val decoded = PipelineJson.decode(sample)
        assertTrue(decoded.errors.joinToString(), decoded.ok)
        val pipeline = decoded.pipeline!!
        assertEquals("my-app", pipeline.id)
        assertEquals(listOf("notice", "assemble"), pipeline.steps.map { it.id })
        assertEquals(listOf("std/import", "std/gradle-env", "std/gradle-assemble", "std/verify"), pipeline.includes)
        assertEquals("project/*build/outputs/apk/debug/*.apk", pipeline.artifact)

        val resolved = PipelineLibrary.resolve(pipeline)
        assertEquals(listOf("import", "env-packages", "env-sdk", "env-sdk-platform", "env-aapt2", "preflight", "assemble", "verify", "notice"), resolved.steps.map { it.id })
        val assemble = resolved.steps.first { it.id == "assemble" }
        assertEquals("自定义编译", assemble.title)
        assertEquals(mapOf("GRADLE_OPTS" to "-Xmx1024m"), assemble.env)
        assertEquals(1200, assemble.timeoutSec)
        assertEquals(1, assemble.retries)
        assertEquals(StepCondition.INPUTS_EXIST, assemble.condition)
        assertTrue(assemble.continueOnError)
        assertTrue(assemble.cacheable)
        val verify = resolved.steps.first { it.id == "verify" }
        assertEquals(PipelineScripts.argv(PipelineScripts.VERIFY, listOf(pipeline.artifact)), verify.argv)
        assertFalse(verify.cacheable)
        val preflight = resolved.steps.first { it.id == "preflight" }
        assertEquals(listOf("import", "env-aapt2"), preflight.needs)
        assertTrue(PipelinePlanner.validate(resolved).isEmpty())
    }

    @Test
    fun `解码 - 没有引入构建环境时软依赖被忽略`() {
        val minimal = """
            {"schema":"abyss-builder-pipeline-v1","id":"p","title":"t",
             "includes":["std/import","std/gradle-assemble","std/verify"],
             "artifact":"project/*build/outputs/apk/debug/*.apk","steps":[]}
        """.trimIndent()
        val decoded = PipelineJson.decode(minimal)
        assertTrue(decoded.errors.joinToString(), decoded.ok)
        val resolved = PipelineLibrary.resolve(decoded.pipeline!!)
        val preflight = resolved.steps.first { it.id == "preflight" }
        assertEquals(listOf("import"), preflight.needs)
        val env = resolved.steps.firstOrNull { it.id.startsWith("env-") }
        assertNull(env)
    }

    @Test
    fun `解码错误 - 逐条可读`() {
        fun errors(text: String) = PipelineJson.decode(text).errors
        val unknownKey = errors("""{"schema":"abyss-builder-pipeline-v1","id":"p","title":"t","steps":[],"colour":"x"}""")
        assertTrue(unknownKey.any { it.contains("未知字段 \"colour\"") })

        val badStep = errors("""{"schema":"abyss-builder-pipeline-v1","id":"p","title":"t","steps":[{"id":"a b","argv":[]}]}""")
        assertTrue(badStep.any { it.contains("steps[0].id") })
        assertTrue(badStep.any { it.contains("steps[0].argv") })

        val badPattern = errors("""{"schema":"abyss-builder-pipeline-v1","id":"p","title":"t","steps":[{"id":"run","argv":["ls"],"inputs":["a;rm -rf /"]}]}""")
        assertTrue(badPattern.any { it.contains("steps[0].inputs") && it.contains("非法路径模式") })

        val unknownInclude = errors("""{"schema":"abyss-builder-pipeline-v1","id":"p","title":"t","includes":["std/nope"],"steps":[]}""")
        assertTrue(unknownInclude.any { it.contains("未知的步骤组 \"std/nope\"") })

        val missingNeed = errors("""{"schema":"abyss-builder-pipeline-v1","id":"p","title":"t","steps":[{"id":"run","argv":["ls"],"needs":["ghost"]}]}""")
        assertTrue(missingNeed.any { it.contains("不存在：ghost") })

        assertTrue(errors("""{"schema":"other","id":"p","title":"t","steps":[]}""").any { it.contains("schema") })
        assertTrue(errors("not json").any { it.contains("JSON 语法错误") })
        assertTrue(errors("[]").any { it.contains("顶层应是 JSON 对象") })
    }

    @Test
    fun `编码 - 内置模板导出后可原样解码且步骤一致`() {
        PipelineTemplate.entries.forEach { template ->
            val spec = PipelineLibrary.template(template, RenderOptions(variant = BuildVariant.RELEASE, heapMb = 2048))
            val text = PipelineJson.encode(spec)
            val decoded = PipelineJson.decode(text)
            assertTrue("${template.id}: ${decoded.errors}", decoded.ok)
            val again = PipelineLibrary.resolve(decoded.pipeline!!, RenderOptions(variant = BuildVariant.RELEASE, heapMb = 2048))
            assertEquals(template.id, spec.steps, again.steps)
            assertEquals(spec.artifact, again.artifact)
            assertEquals(spec.includes, again.includes)
            assertTrue(text.startsWith("{\n  \"schema\": \"abyss-builder-pipeline-v1\""))
            assertFalse(text.contains("§"))
        }
    }

    @Test
    fun `编码 - 省略默认值 - 解码后字段一致`() {
        val step = StepSpec(
            id = "sign", title = "签名", argv = listOf("apksigner", "sign", "app.apk"),
            cwd = "dist", env = mapOf("B" to "2", "A" to "1"),
            inputs = listOf("dist/*.apk", "keys/*.jks"), exclude = listOf("dist/old/**"), outputs = listOf("dist/*-signed.apk"),
            needs = listOf("assemble"), cache = CachePolicy.ALWAYS, timeoutSec = 300, retries = 2,
            condition = StepCondition.INPUTS_EXIST, continueOnError = true,
        )
        val assemble = StepSpec(id = "assemble", title = "编译", argv = listOf("gradle", "assembleDebug"))
        val spec = PipelineSpec(id = "x", title = "T", summary = "s", steps = listOf(assemble, step), artifact = "dist/*-signed.apk")
        val text = PipelineJson.encode(spec, pretty = false)
        assertEquals(
            """{"schema":"abyss-builder-pipeline-v1","id":"x","title":"T","summary":"s","steps":[{"id":"assemble","title":"编译","argv":["gradle","assembleDebug"]},{"id":"sign","title":"签名","argv":["apksigner","sign","app.apk"],""" +
                """"cwd":"dist","env":{"A":"1","B":"2"},"inputs":["dist/*.apk","keys/*.jks"],"exclude":["dist/old/**"],""" +
                """"outputs":["dist/*-signed.apk"],"needs":["assemble"],"cache":"always","timeout":300,"retries":2,"if":"inputs-exist","continueOnError":true}],"artifact":"dist/*-signed.apk"}""" + "\n",
            text,
        )
        assertEquals(step, PipelineJson.decode(text).pipeline!!.steps.last())
        val defaults = PipelineJson.encode(PipelineSpec(id = "x", title = "T", steps = listOf(StepSpec("run", "R", listOf("ls")))))
        assertEquals("""{"schema":"abyss-builder-pipeline-v1","id":"x","title":"T","steps":[{"id":"run","title":"R","argv":["ls"]}]}""" + "\n", PipelineJson.encode(PipelineSpec(id = "x", title = "T", steps = listOf(StepSpec("run", "R", listOf("ls")))), pretty = false))
    }
}

/** DAG 规划：校验、稳定拓扑序、层级、依赖闭包。 */
class PipelinePlannerTest {

    private fun step(id: String, vararg needs: String) = StepSpec(id = id, title = id, argv = listOf("true"), needs = needs.toList())

    @Test
    fun `拓扑序 - 声明顺序合法时原样保留 - 否则按依赖前移 - 层级正确`() {
        val forward = PipelinePlanner.plan(PipelineSpec("p", "t", steps = listOf(step("a"), step("b", "a"), step("c"), step("d", "b", "c"))))
        assertEquals(listOf("a", "b", "c", "d"), forward.order.map { it.id })
        assertEquals(listOf(0, 1, 0, 2), forward.order.map { forward.level(it.id) })
        assertEquals(2, forward.maxLevel)

        val shuffled = PipelinePlanner.plan(PipelineSpec("p", "t", steps = listOf(step("d", "b", "c"), step("b", "a"), step("c"), step("a"))))
        // 先声明的 d / b 都还不就绪，于是按声明顺序先取到无依赖的 c，再 a、b，最后 d。
        assertEquals(listOf("c", "a", "b", "d"), shuffled.order.map { it.id })
        assertEquals(listOf(0, 0, 1, 2), shuffled.order.map { shuffled.level(it.id) })

        val diamond = PipelinePlanner.plan(PipelineSpec("p", "t", steps = listOf(step("root"), step("left", "root"), step("right", "root"), step("join", "left", "right"))))
        assertEquals(listOf(0, 1, 1, 2), diamond.order.map { diamond.level(it.id) })
        assertEquals(setOf("left", "right", "root"), diamond.prerequisitesOf("join"))
        assertEquals(setOf("left", "right", "join"), diamond.dependentsOf(setOf("root")))
        assertEquals(setOf("join"), diamond.dependentsOf(setOf("left")))
        assertEquals(setOf("root", "left"), diamond.prerequisitesOfAll(setOf("left")))
    }

    @Test
    fun `校验 - 重复 id 缺失依赖 成环 自依赖 非法模式 非法命令`() {
        fun errors(vararg steps: StepSpec) = PipelinePlanner.validate(PipelineSpec("p", "t", steps = steps.toList()))
        assertTrue(errors(step("a"), step("a")).any { it.contains("id 重复") })
        assertTrue(errors(step("a", "ghost")).any { it.contains("不存在：ghost") })
        assertTrue(errors(step("a", "b"), step("b", "a")).any { it.contains("成环") })
        assertTrue(errors(step("a", "a")).any { it.contains("不能依赖自己") })
        assertTrue(errors(step("a").copy(inputs = listOf("../x"))).any { it.contains("非法路径模式 ../x") })
        assertTrue(errors(step("a").copy(inputs = listOf("/abs/x"))).any { it.contains("非法路径模式 /abs/x") })
        assertTrue(errors(step("a").copy(inputs = listOf("a b"))).any { it.contains("非法路径模式 a b") })
        assertTrue(errors(step("a").copy(argv = emptyList())).any { it.contains("argv 不能为空") })
        assertTrue(errors(step("a").copy(argv = listOf(" "))).any { it.contains("空白") })
        assertTrue(errors(step("a").copy(cwd = "../x")).any { it.contains("cwd") })
        assertTrue(errors(step("a").copy(timeoutSec = 0)).any { it.contains("timeoutSec") })
        assertTrue(errors(step("a").copy(retries = 9)).any { it.contains("retries") })
        assertTrue(errors(step("Bad")).any { it.contains("id 应为") })
        assertTrue(PipelinePlanner.validate(PipelineSpec("p", "t", steps = emptyList())).any { it.contains("没有任何步骤") })
        assertTrue(PipelinePlanner.validate(PipelineSpec("p", "t", steps = listOf(step("a")), artifact = "../x")).any { it.contains("artifact") })
        assertTrue(PipelinePlanner.validate(PipelineSpec("p", "t", includes = listOf("std/nope"), steps = listOf(step("a")))).any { it.contains("std/nope") })
        assertTrue(errors(step("a"), step("b")).isEmpty())
    }

    @Test
    fun `plan 对非法流水线抛出带全部错误的参数异常`() {
        val error = runCatching { PipelinePlanner.plan(PipelineSpec("p", "t", steps = listOf(step("a", "x"), step("a")))) }
            .exceptionOrNull() as IllegalArgumentException
        assertTrue(error.message!!.contains("不存在：x"))
        assertTrue(error.message!!.contains("id 重复"))
    }
}

/** 内置模板与步骤组：每个模板都能直接运行，命令与经典三路径同源。 */
class PipelineLibraryTest {

    @Test
    fun `每个内置模板都是合法流水线 - 步骤命令都能通过会话校验`() {
        PipelineTemplate.entries.forEach { template ->
            val spec = PipelineLibrary.template(template)
            val plan = PipelinePlanner.plan(spec)
            assertTrue(template.id, plan.order.isNotEmpty())
            plan.order.forEach { step ->
                ExecRequest(step.argv, step.cwd, step.env, step.timeoutSec, step.id)
                (step.inputs + step.exclude + step.outputs).forEach { assertTrue("$template.id ${step.id} $it", PathPatterns.isValid(it)) }
                assertTrue("$template.id ${step.id}", step.title.isNotBlank())
            }
            assertEquals("import", plan.order.first().id)
            assertEquals("verify", plan.order.last().id)
            val verify = plan.step("verify")!!
            assertEquals(PipelineScripts.argv(PipelineScripts.VERIFY, listOf(spec.artifact)), verify.argv)
        }
    }

    @Test
    fun `Gradle 模板 - 环境安装不缓存 - assemble 按源码内容缓存 - 产物模式随构建类型`() {
        val debug = PipelineLibrary.template(PipelineTemplate.GRADLE_DEBUG)
        assertEquals(listOf("import", "env-packages", "env-sdk", "env-sdk-platform", "env-aapt2", "preflight", "assemble", "verify"), debug.steps.map { it.id })
        assertTrue(debug.steps.filter { it.id.startsWith("env-") }.none { it.cacheable })
        assertFalse(debug.stepById("import").cacheable)
        assertFalse(debug.stepById("preflight").cacheable)
        val assemble = debug.stepById("assemble")
        assertTrue(assemble.cacheable)
        assertEquals(PipelineLibrary.SOURCE_INPUTS, assemble.inputs)
        assertEquals(PipelineLibrary.SOURCE_EXCLUDE, assemble.exclude)
        assertEquals(listOf("project/*build/outputs/apk/debug/*.apk"), assemble.outputs)
        assertTrue(assemble.argv.contains("assembleDebug"))
        assertEquals("project", assemble.cwd)
        // 堆上限经 -Dorg.gradle.jvmargs 传给构建 JVM（GRADLE_OPTS 只作用于 Gradle 客户端）
        assertTrue(assemble.argv.contains("-Dorg.gradle.jvmargs=-Xmx1024m"))
        assertNull(assemble.env["GRADLE_OPTS"])
        assertEquals(listOf("preflight"), assemble.needs)

        val release = PipelineLibrary.template(PipelineTemplate.GRADLE_RELEASE, RenderOptions(variant = BuildVariant.RELEASE, heapMb = 2048, verboseLogs = true))
        assertTrue(release.stepById("assemble").argv.contains("assembleRelease"))
        assertTrue(release.stepById("assemble").argv.contains("--info"))
        assertTrue(release.stepById("assemble").argv.contains("-Dorg.gradle.jvmargs=-Xmx2048m"))
        assertEquals(listOf("project/*build/outputs/apk/release/*.apk"), release.stepById("assemble").outputs)
        assertEquals("project/*build/outputs/apk/release/*.apk", release.artifact)
    }

    @Test
    fun `检查模板 - 单元测试与 Lint 互不依赖且失败不中断 - aapt2 三步链式缓存 - anpyra 按源码缓存`() {
        val check = PipelineLibrary.template(PipelineTemplate.GRADLE_CHECK)
        val test = check.stepById("test")
        val lint = check.stepById("lint")
        assertEquals(listOf("preflight"), test.needs)
        assertEquals(listOf("preflight"), lint.needs)
        assertTrue(test.continueOnError && lint.continueOnError)
        assertEquals("test", test.argv.last())
        assertEquals("lint", lint.argv.last())
        // test / lint 沿用 assemble 的 JVM 参数前缀，堆上限不丢
        assertTrue(test.argv.contains("-Dorg.gradle.jvmargs=-Xmx1024m"))
        assertTrue(lint.argv.contains("-Dorg.gradle.jvmargs=-Xmx1024m"))
        assertTrue(test.cacheable && lint.cacheable)
        val plan = PipelinePlanner.plan(check)
        assertEquals(plan.level("assemble"), plan.level("test"))

        val aapt2 = PipelinePlanner.plan(PipelineLibrary.template(PipelineTemplate.AAPT2_SHELL))
        assertEquals(listOf("import", "resources", "link", "dex", "verify"), aapt2.order.map { it.id })
        val resources = aapt2.step("resources")!!
        assertEquals(listOf("project/res/**"), resources.inputs)
        assertEquals(listOf("project/build/compiled.zip"), resources.outputs)
        assertEquals(listOf("project/AndroidManifest.xml", "project/build/compiled.zip"), aapt2.step("link")!!.inputs)
        assertEquals(listOf("project/build/app-unsigned.apk", "toolchain/shell/classes.dex"), aapt2.step("dex")!!.inputs)
        assertEquals("project/build/app-unsigned.apk", aapt2.pipeline.artifact)

        val anpyra = PipelinePlanner.plan(PipelineLibrary.template(PipelineTemplate.ANPYRA))
        assertEquals(listOf("import", "build", "verify"), anpyra.order.map { it.id })
        assertTrue(anpyra.step("build")!!.cacheable)
    }

    @Test
    fun `组合 - 用户步骤覆盖同 id 的内置步骤 - 没有 artifact 时校验步骤组不产生步骤`() {
        val base = PipelineLibrary.template(PipelineTemplate.GRADLE_DEBUG)
        val custom = StepSpec(id = "assemble", title = "我的编译", argv = listOf("./gradlew", "assembleDebug"), cwd = "project", needs = listOf("preflight"))
        val merged = PipelineLibrary.resolve(base.copy(steps = listOf(custom)))
        val assemble = merged.steps.first { it.id == "assemble" }
        assertEquals("我的编译", assemble.title)
        assertEquals(listOf("./gradlew", "assembleDebug"), assemble.argv)
        assertEquals(merged.steps.map { it.id }.indexOf("assemble"), base.steps.map { it.id }.indexOf("assemble"))

        val noArtifact = PipelineLibrary.resolve(PipelineSpec("p", "t", includes = listOf(PipelineLibrary.IMPORT, PipelineLibrary.VERIFY)))
        assertEquals(listOf("import"), noArtifact.steps.map { it.id })
        assertTrue(PipelineLibrary.resolve(PipelineSpec("p", "t", includes = listOf(PipelineLibrary.IMPORT, PipelineLibrary.VERIFY), artifact = "x.apk")).steps.any { it.id == "verify" })
    }

    private fun PipelineSpec.stepById(id: String): StepSpec = steps.first { it.id == id }
}

/** 缓存键：内容寻址。 */
class CacheKeysTest {

    private val step = StepSpec(
        id = "assemble", title = "编译", argv = listOf("gradle", "assembleDebug"), cwd = "project",
        env = mapOf("B" to "2", "A" to "1"), inputs = listOf("project/**"), outputs = listOf("out.apk"),
    )

    @Test
    fun `键只随命令 环境 输入内容 与盐变化 - 标题与依赖不影响`() {
        val listing = "${"1".repeat(64)}  ./project/a.kt\n" + "${"2".repeat(64)}  ./project/b.kt\n"
        val key = CacheKeys.cacheKey(step, CacheKeys.inputDigest(listing), "salt")
        assertEquals(key, CacheKeys.cacheKey(step.copy(title = "改名", needs = listOf("x"), retries = 3, timeoutSec = 5), CacheKeys.inputDigest(listing), "salt"))
        assertEquals(key, CacheKeys.cacheKey(step, CacheKeys.inputDigest(listing.lines().reversed().joinToString("\n")), "salt"))
        assertNotEquals(key, CacheKeys.cacheKey(step.copy(argv = listOf("gradle", "assembleRelease")), CacheKeys.inputDigest(listing), "salt"))
        assertNotEquals(key, CacheKeys.cacheKey(step.copy(env = mapOf("A" to "2", "B" to "2")), CacheKeys.inputDigest(listing), "salt"))
        assertNotEquals(key, CacheKeys.cacheKey(step.copy(cwd = ""), CacheKeys.inputDigest(listing), "salt"))
        assertNotEquals(key, CacheKeys.cacheKey(step, CacheKeys.inputDigest(listing.replace('1', '3')), "salt"))
        assertNotEquals(key, CacheKeys.cacheKey(step, CacheKeys.inputDigest(listing), "other"))
        assertEquals(64, key.length)
        assertEquals(key.take(12), CacheKeys.short(key))
    }

    @Test
    fun `清单规范化 - 去掉点斜杠前缀 - 丢弃噪声行 - 按路径排序`() {
        val one = "a".repeat(64)
        val two = "b".repeat(64)
        val listing = "$two  ./project/z.kt\n$one  ./project/a.kt\nno match\nxargs: something\n\n"
        assertEquals(
            listOf("$one  project/a.kt", "$two  project/z.kt"),
            CacheKeys.normalizeListing(listing).lines(),
        )
        assertEquals(CacheKeys.sha256Hex(""), CacheKeys.inputDigest(""))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", CacheKeys.sha256Hex("abc"))
    }
}
