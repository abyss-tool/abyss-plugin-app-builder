package com.abyss.plugin.appbuilder.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 启动握手归约：安装探测 + 主壳中介快照 → 界面状态。 */
class RuntimeGateTest {

    private val installed = HostProbe(hostInstalled = true, linuxPluginInstalled = true, linuxPluginVersion = "0.4.0")

    @Test
    fun `未安装主壳 - 归为主壳缺失而不是依赖缺失`() {
        val status = RuntimeGate.resolve(HostProbe(), snapshot = null, nowEpochMs = 1L)
        val fault = (status as RuntimeStatus.Unavailable).fault
        assertEquals(RuntimeGate.CODE_HOST_MISSING, fault.code)
        assertEquals(FaultAction.UPGRADE_HOST, fault.action)
        assertFalse(fault.recoverable)
    }

    @Test
    fun `已装主壳但未装 Linux 插件 - 引导去插件中心`() {
        val status = RuntimeGate.resolve(installed.copy(linuxPluginInstalled = false, linuxPluginVersion = null), null, 1L)
        assertTrue(status is RuntimeStatus.DependencyMissing)
    }

    @Test
    fun `插件已安装但主壳未提供中介 - 如实报告中介不可用而不是就绪`() {
        val status = RuntimeGate.resolve(installed, snapshot = null, nowEpochMs = 1L)
        val fault = (status as RuntimeStatus.Unavailable).fault
        assertEquals(RuntimeGate.CODE_HOST_BRIDGE_UNAVAILABLE, fault.code)
        assertEquals(FaultAction.UPGRADE_HOST, fault.action)
        assertFalse(status is RuntimeStatus.Ready)
    }

    @Test
    fun `主壳给出运行时快照 - 按握手引导归入状态`() {
        val ready = RuntimeGate.resolve(
            installed,
            HandshakeGuide.RuntimeSnapshot(pluginVersion = "0.4.0", assetsReady = true, shizukuState = "GRANTED"),
            7L,
        )
        assertEquals(RuntimeStatus.Ready("0.4.0", 7L), ready)

        val preparing = RuntimeGate.resolve(installed, HandshakeGuide.RuntimeSnapshot(pluginVersion = "0.4.0"), 7L)
        assertTrue(preparing is RuntimeStatus.AuthorizationNeeded)
    }

    @Test
    fun `构建器自有错误码有专属提示与动作`() {
        val tooLarge = FaultAdvisor.advise("E_PROJECT_TOO_LARGE")
        assertEquals(FaultAction.NONE, tooLarge.action)
        assertTrue(tooLarge.hint.contains("项目目录过大"))

        val unreadable = FaultAdvisor.advise("E_PROJECT_UNREADABLE")
        assertEquals(FaultAction.NONE, unreadable.action)
        assertTrue(unreadable.hint.contains("无法读取项目目录"))

        val bridge = RuntimeFault.fromCode(RuntimeGate.CODE_HOST_BRIDGE_UNAVAILABLE, "中介未注入")
        assertEquals(FaultAction.UPGRADE_HOST, bridge.action)
        assertTrue(bridge.rawMessage.startsWith("[${RuntimeGate.CODE_HOST_BRIDGE_UNAVAILABLE}]"))
        assertFalse(bridge.hint.contains("E_"))
    }
}
