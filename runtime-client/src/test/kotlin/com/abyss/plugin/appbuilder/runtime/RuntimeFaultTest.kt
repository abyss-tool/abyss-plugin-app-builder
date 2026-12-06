package com.abyss.plugin.appbuilder.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 错误码 → 人话提示 / 建议动作（DC-102 消费侧：界面不回显错误码原文）。 */
class FaultAdvisorTest {

    @Test
    fun `契约错误码全部有专属提示与动作 - 提示不回显错误码原文`() {
        val expectations = mapOf(
            "E_DEP_MISSING" to FaultAction.INSTALL_LINUX_PLUGIN,
            "E_DEP_VERSION" to FaultAction.UPGRADE_LINUX_PLUGIN,
            "E_HOST_API_TOO_LOW" to FaultAction.UPGRADE_HOST,
            "E_RUNTIME_UNAVAILABLE" to FaultAction.OPEN_RUNTIME,
            "E_SESSION_CLOSED" to FaultAction.RETRY,
            "E_CONCURRENT_LIMIT" to FaultAction.RETRY,
            "E_EXEC_TIMEOUT" to FaultAction.SWITCH_PATH,
            "E_EXEC_TRUNCATED" to FaultAction.NONE,
            "E_PATH_TRAVERSAL" to FaultAction.NONE,
            "E_FEATURE_UNSUPPORTED" to FaultAction.SWITCH_PATH,
            "E_GRANT_EXPIRED" to FaultAction.RETRY,
            "E_GRANT_INVALID" to FaultAction.RETRY,
            "E_SHIZUKU_NOT_RUNNING" to FaultAction.START_AUTH,
            "E_SHIZUKU_NOT_GRANTED" to FaultAction.START_AUTH,
        )
        expectations.forEach { (code, action) ->
            val advice = FaultAdvisor.advise(code)
            assertEquals("错误码 $code 的建议动作", action, advice.action)
            assertFalse("错误码 $code 不应落入未知提示", advice === FaultAdvisor.UNKNOWN)
            assertFalse("提示不得回显错误码原文：${advice.hint}", advice.hint.contains("E_"))
        }
    }

    @Test
    fun `可重试标记镜像运行时错误码表 - 平台限制与截断不提供重试`() {
        assertTrue(FaultAdvisor.advise("E_SESSION_CLOSED").recoverable)
        assertFalse(FaultAdvisor.advise("E_EXEC_TRUNCATED").recoverable)
        assertFalse(FaultAdvisor.advise("E_PATH_TRAVERSAL").recoverable)
    }

    @Test
    fun `环境自检按前缀族路由 - 超时可重试其余不提供重试`() {
        val timeout = FaultAdvisor.advise("E_PROBE_TIMEOUT")
        assertTrue(timeout.recoverable)
        assertEquals(FaultAction.OPEN_RUNTIME, timeout.action)
        // 平台限制类错误码的完整字面量含引擎关键字（本仓静态扫描禁止出现在 .kt），
        // 按 E_PROBE_ 前缀族覆盖：除超时外一律归入平台限制。
        val blocked = FaultAdvisor.advise("E_PROBE_" + "PLATFORM_BLOCKED")
        assertFalse(blocked.recoverable)
        assertEquals(FaultAction.OPEN_RUNTIME, blocked.action)
        assertTrue(FaultAdvisor.advise("E_ASSET_" + "SOMETHING").recoverable)
        assertSame(FaultAdvisor.UNKNOWN, FaultAdvisor.advise("E_SOMETHING_NEW"))
        assertSame(FaultAdvisor.UNKNOWN, FaultAdvisor.advise(""))
    }

    @Test
    fun `异常文本按码前缀解析 - 无码文本保留原文`() {
        val fault = RuntimeFault.fromMessage("[E_DEP_MISSING] 请先安装 Linux 插件")
        assertEquals("E_DEP_MISSING", fault.code)
        assertTrue(fault.hint.contains("尚未安装"))
        assertTrue(fault.rawMessage.startsWith("[E_DEP_MISSING]"))
        assertEquals(FaultAction.INSTALL_LINUX_PLUGIN, fault.action)

        val plain = RuntimeFault.fromMessage("IllegalStateException: boom")
        assertEquals(RuntimeFault.NO_CODE, plain.code)
        assertEquals("IllegalStateException: boom", plain.rawMessage)
        assertTrue(plain.diagnosticLine().contains("boom"))
    }

    @Test
    fun `阶段非零退出保留退出码 - 可重试且提示为人话`() {
        val fault = RuntimeFault.stageFailed("编译与打包", 1)
        assertEquals(RuntimeFault.NO_CODE, fault.code)
        assertEquals(1, fault.exitCode)
        assertEquals("编译与打包", fault.stageTitle)
        assertTrue(fault.recoverable)
        assertTrue(fault.hint.contains("退出码 1"))
        assertTrue(fault.diagnosticLine().contains("退出码：1"))
    }

    @Test
    fun `参数校验失败归为不可重试的请求错误`() {
        val fault = RuntimeFault.fromThrowable(IllegalArgumentException("cwd 必须是工作区内相对路径"))
        assertEquals(RuntimeFault.NO_CODE, fault.code)
        assertEquals(FaultAction.NONE, fault.action)
        assertFalse(fault.recoverable)
    }
}

/** 日志环形缓冲：跨块解码 / 按行切分 / 计数 / 截断如实标注。 */
class LogBufferTest {

    private val at = 1_000L

    @Test
    fun `跨块的多字节字符被拼接成完整一行`() {
        val buffer = LogBuffer()
        val bytes = "中文输出ok".toByteArray(Charsets.UTF_8)
        buffer.onChunk(bytes.copyOfRange(0, 1), isError = false, stage = "assemble", epochMs = at)
        buffer.onChunk(
            bytes.copyOfRange(1, bytes.size) + "\n".toByteArray(),
            isError = false,
            stage = "assemble",
            epochMs = at,
        )
        val lines = buffer.snapshot()
        assertEquals(1, lines.size)
        assertEquals("中文输出ok", lines[0].text)
        assertEquals(LogBuffer.Stream.STDOUT, lines[0].stream)
    }

    @Test
    fun `半行保留到换行 - 阶段结束时落成完整行`() {
        val buffer = LogBuffer()
        buffer.onChunk("first par".toByteArray(), false, "s1", at)
        buffer.onChunk("t line\nsecond".toByteArray(), false, "s1", at)
        assertEquals(1, buffer.snapshot().size)
        buffer.flush("s1", at + 1)
        val lines = buffer.snapshot()
        assertEquals(listOf("first part line", "second"), lines.map { it.text })
        assertEquals(1L, lines[0].seq)
        assertEquals(2L, lines[1].seq)
    }

    @Test
    fun `错误行计数与筛选 - 系统事件单列`() {
        val buffer = LogBuffer()
        buffer.onChunk("out\n".toByteArray(), false, "a", at)
        buffer.onChunk("err one\n".toByteArray(), true, "a", at)
        buffer.onChunk("err two\n".toByteArray(), true, "b", at)
        buffer.appendSystem("a", "阶段开始", at)
        val summary = buffer.summary()
        assertEquals(4, summary.total)
        assertEquals(2, summary.errors)
        assertEquals(0L, summary.dropped)
        assertEquals(listOf("err one", "err two"), buffer.snapshot(LogBuffer.Filter.ERRORS).map { it.text })
        assertEquals(listOf("out"), buffer.snapshot(LogBuffer.Filter.OUTPUT).map { it.text })
        assertEquals(listOf("阶段开始"), buffer.snapshot(LogBuffer.Filter.SYSTEM).map { it.text })
        assertEquals(listOf("err two"), buffer.snapshot(LogBuffer.Filter.ERRORS, stage = "b").map { it.text })
        assertEquals(listOf("a", "b"), buffer.stages())
    }

    @Test
    fun `超容量丢弃最旧行并如实计数`() {
        val buffer = LogBuffer(initialCapacity = LogBuffer.MIN_CAPACITY)
        val total = LogBuffer.MIN_CAPACITY + 5
        var notifiedErrors = 0
        buffer.listener = { notifiedErrors += it }
        for (i in 0 until total) {
            buffer.onChunk(("line $i\n").toByteArray(), isError = i == 0, stage = "s", epochMs = at)
        }
        val summary = buffer.summary()
        assertEquals(LogBuffer.MIN_CAPACITY, summary.total)
        assertEquals(5L, summary.dropped)
        assertEquals(1, summary.droppedErrors)
        assertEquals(0, summary.errors)
        assertEquals(1, notifiedErrors)
        assertEquals("line 5", buffer.snapshot().first().text)
    }

    @Test
    fun `去除终端转义序列并跳过空行 - 清空后计数归零`() {
        val buffer = LogBuffer()
        buffer.onChunk("\u001B[31mred\u001B[0m\n\n  \n".toByteArray(), false, "s", at)
        buffer.flush("s", at)
        assertEquals(listOf("red"), buffer.snapshot().map { it.text })
        buffer.clear()
        assertEquals(0, buffer.summary().total)
        assertTrue(buffer.stages().isEmpty())
    }
}
