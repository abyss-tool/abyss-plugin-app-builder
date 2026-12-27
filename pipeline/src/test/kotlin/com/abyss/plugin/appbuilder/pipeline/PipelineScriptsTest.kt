package com.abyss.plugin.appbuilder.pipeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * 固定脚本在真实的 shell 里执行一遍（PipelineScripts 里的脚本正文就是被测对象）。
 *
 *  - `PIPELINE_SCRIPT_BUSYBOX=<busybox 可执行文件>` 时用 `<busybox> sh` 执行（CI 的 pipeline-scripts 作业
 *    下载 Alpine 3.22 的 busybox-static，与手机上运行环境里的实现一致）；
 *  - 未设置时退回 PATH 里的 `sh`；两者都没有则跳过。
 */
class PipelineScriptsTest {

    private val shell: List<String> = System.getenv("PIPELINE_SCRIPT_BUSYBOX")?.takeIf { it.isNotBlank() }?.let {
        listOf(File(it).absolutePath, "sh")
    } ?: listOf("sh")

    private val available: Boolean = try {
        ProcessBuilder(shell + listOf("-c", "exit 0")).redirectErrorStream(true).start().waitFor() == 0
    } catch (error: Exception) {
        false
    }

    private class Result(val exitCode: Int, val stdout: String, val stderr: String)

    /** 在工作区根目录执行某个固定脚本：`<shell> <脚本文件> <参数...>`（与会话里 `sh -c 脚本 builder-pipeline 参数...` 等价）。 */
    private fun run(workspace: File, script: String, vararg args: String): Result {
        val file = File(workspace, "$script.sh")
        file.writeText(PipelineScripts.ALL.first { it.first == script }.second)
        val process = ProcessBuilder(shell + listOf(file.absolutePath) + args.toList())
            .directory(workspace)
            .redirectErrorStream(false)
            .start()
        val stdout = process.inputStream.bufferedReader().readText()
        val stderr = process.errorStream.bufferedReader().readText()
        return Result(process.waitFor(), stdout, stderr)
    }

    private fun workspace(): File = java.nio.file.Files.createTempDirectory("pipeline-scripts").toFile().canonicalFile

    private fun write(root: File, path: String, text: String) {
        File(root, path).apply {
            parentFile?.mkdirs()
            writeText(text)
        }
    }

    private fun sha256(text: String): String = CacheKeys.sha256Hex(text.toByteArray(Charsets.UTF_8))

    private fun paths(listing: String): List<String> =
        listing.lines().filter { it.isNotBlank() }.map { it.substringAfter("  ") }

    @Test
    fun `指纹 - 按路径排序 - 支持跨目录模式与排除 - 文件名含空格`() {
        assumeTrue("没有可用的 sh", available)
        val root = workspace()
        write(root, "project/app/src/Main.kt", "fun main(){}")
        write(root, "project/app/src/My File.kt", "with space")
        write(root, "project/res/a.xml", "<r/>")
        write(root, "project/app/build/outputs/apk/debug/app-debug.apk", "nested")
        write(root, "project/.gradle/x.bin", "gradle-state")

        val all = run(root, "fingerprint", "project/**")
        assertEquals(all.stderr, 0, all.exitCode)
        assertEquals(
            listOf(
                "project/.gradle/x.bin",
                "project/app/build/outputs/apk/debug/app-debug.apk",
                "project/app/src/Main.kt",
                "project/app/src/My File.kt",
                "project/res/a.xml",
            ),
            paths(CacheKeys.normalizeListing(all.stdout)),
        )
        assertTrue(all.stdout.contains("${sha256("with space")}  ./project/app/src/My File.kt"))

        val filtered = run(root, "fingerprint", "project/**", "--", "project/**/build/**", "project/.gradle/**")
        assertEquals(
            listOf("project/app/src/Main.kt", "project/app/src/My File.kt", "project/res/a.xml"),
            paths(CacheKeys.normalizeListing(filtered.stdout)),
        )

        val none = run(root, "fingerprint", "nothing/**")
        assertEquals(0, none.exitCode)
        assertEquals("", CacheKeys.normalizeListing(none.stdout))
    }

    @Test
    fun `存入与放回 - 幂等 - 无输出退出码 3 - 条目缺失退出码 3`() {
        assumeTrue("没有可用的 sh", available)
        val root = workspace()
        write(root, "project/app/build/outputs/apk/debug/app-debug.apk", "apk-bytes")
        write(root, "project/app/build/intermediates/x.o", "intermediate")

        val stored = run(root, "store", "key1", "project/*build/outputs/apk/debug/*.apk")
        assertEquals(stored.stderr, 0, stored.exitCode)
        assertTrue(stored.stdout.contains("stored key1 1"))
        assertTrue(File(root, ".builder/cache/key1/o/project/app/build/outputs/apk/debug/app-debug.apk").isFile)
        assertFalse(File(root, ".builder/cache/key1/o/project/app/build/intermediates").exists())

        val again = run(root, "store", "key1", "project/*build/outputs/apk/debug/*.apk")
        assertEquals(0, again.exitCode)

        val noOutput = run(root, "store", "key2", "nothing/**")
        assertEquals(PipelineScripts.EXIT_NO_CACHE_ENTRY, noOutput.exitCode)
        assertFalse(File(root, ".builder/cache/key2").exists())

        File(root, "project/app/build/outputs/apk/debug/app-debug.apk").delete()
        val restored = run(root, "restore", "key1")
        assertEquals(restored.stderr, 0, restored.exitCode)
        assertEquals("apk-bytes", File(root, "project/app/build/outputs/apk/debug/app-debug.apk").readText())

        val missing = run(root, "restore", "absent")
        assertEquals(PipelineScripts.EXIT_NO_CACHE_ENTRY, missing.exitCode)
    }

    @Test
    fun `定位与校验 - 找不到退出码 4 - 空文件退出码 5`() {
        assumeTrue("没有可用的 sh", available)
        val root = workspace()
        write(root, "project/app/build/outputs/apk/debug/app-debug.apk", "apk-bytes")

        val located = run(root, "locate", "project/*build/outputs/apk/debug/*.apk")
        assertEquals("./project/app/build/outputs/apk/debug/app-debug.apk", located.stdout.trim())

        val verified = run(root, "verify", "project/*build/outputs/apk/debug/*.apk")
        assertEquals(verified.stderr, 0, verified.exitCode)
        assertEquals("${sha256("apk-bytes")} 9 project/app/build/outputs/apk/debug/app-debug.apk", verified.stdout.trim())

        val absent = run(root, "verify", "dist/*.apk")
        assertEquals(PipelineScripts.EXIT_MISSING, absent.exitCode)

        write(root, "project/app/build/outputs/apk/debug/app-debug.apk", "")
        val empty = run(root, "verify", "project/*build/outputs/apk/debug/*.apk")
        assertEquals(PipelineScripts.EXIT_EMPTY, empty.exitCode)
    }

    @Test
    fun `缓存导出回灌 - 往返后仍能放回 - 淘汰超出上限的旧条目`() {
        assumeTrue("没有可用的 sh", available)
        val root = workspace()
        write(root, "out/a.apk", "aaaa")
        assertEquals(0, run(root, "store", "key1", "out/*.apk").exitCode)
        val exported = run(root, "cache-export")
        assertEquals(exported.stderr, 0, exported.exitCode)
        assertEquals("ok", exported.stdout.trim())
        assertTrue(File(root, PipelineScripts.CACHE_ARCHIVE).length() > 0)

        val other = workspace()
        File(other, ".builder").mkdirs()
        File(root, PipelineScripts.CACHE_ARCHIVE).copyTo(File(other, PipelineScripts.CACHE_ARCHIVE))
        assertEquals("ok", run(other, "cache-import").stdout.trim())
        assertFalse(File(other, PipelineScripts.CACHE_ARCHIVE).exists())
        assertEquals(0, run(other, "restore", "key1").exitCode)
        assertEquals("aaaa", File(other, "out/a.apk").readText())

        assertEquals("none", run(other, "cache-import").stdout.trim())

        val pruned = run(root, "prune", "0")
        assertEquals(pruned.stderr, 0, pruned.exitCode)
        assertTrue(pruned.stdout.contains("evicted key1"))
        assertFalse(File(root, ".builder/cache/key1").exists())
    }

    @Test
    fun `所有脚本都是固定正文 - 不含 eval 与占位字符残留`() {
        PipelineScripts.ALL.forEach { (name, script) ->
            assertTrue("$name 以 set -e 开头", script.startsWith("set -e\n"))
            assertFalse("$name 不应出现 eval", script.contains("eval "))
            assertFalse("$name 占位字符应已全部还原", script.contains('§'))
            assertTrue("$name 不应拼接 python / bash 解释器", !script.contains("python") && !script.contains("bash"))
        }
        val argv = PipelineScripts.argv(PipelineScripts.LOCATE, listOf("a", "b"))
        assertEquals(listOf("sh", "-c", PipelineScripts.LOCATE, PipelineScripts.SCRIPT_NAME, "a", "b"), argv)
        assertEquals(listOf("sh", "-c", PipelineScripts.LOCATE, PipelineScripts.SCRIPT_NAME), PipelineScripts.argv(PipelineScripts.LOCATE, emptyList()))
    }
}
