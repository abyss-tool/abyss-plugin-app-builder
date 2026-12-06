package com.abyss.plugin.appbuilder

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.abyss.plugin.appbuilder.runtime.HostProbe
import com.abyss.plugin.appbuilder.runtime.RuntimeBinding
import com.abyss.plugin.appbuilder.runtime.RuntimeBrokerPort
import com.abyss.plugin.appbuilder.runtime.RuntimeGate
import com.abyss.plugin.appbuilder.runtime.HandshakeGuide
import com.abyss.plugin.appbuilder.runtime.GrantPolicy

/**
 * 主壳中介适配层（构建器 → 主壳 PluginBroker → Linux 插件受限会话；构建器永不直连 Linux 插件）。
 *
 * 当前能做的事：
 *  - 用 PackageManager 探测主壳与「Linux 运行环境」是否已安装，并提供二者的启动入口；
 *  - 预留主壳中介实现的注入点 [mediator]。主仓的 CapabilityBinder / SessionGrantIssuer /
 *    PluginBroker 目前是主壳进程内的实现，尚未发布跨进程契约，所以 [mediator] 为空时
 *    申请会话一律返回「中介不可用」的拒绝结果 —— 界面如实提示，不会把构建显示成成功。
 */
class HostEnvironment(context: Context) : RuntimeBrokerPort {

    private val appContext: Context = context.applicationContext

    /** 主壳中介实现：主壳发布跨进程契约后在这里接入；为空表示中介尚不可用。 */
    @Volatile
    var mediator: RuntimeBrokerPort? = null

    /** 主壳的启动入口（主壳未安装时为空）。 */
    val hostLaunchIntent: Intent?
        get() = launchIntent(HOST_PACKAGE)

    /** 「Linux 运行环境」面板的启动入口（插件未安装时为空）。 */
    val runtimeLaunchIntent: Intent?
        get() = launchIntent(LINUX_PLUGIN_PACKAGE)

    /** 探测主壳与依赖插件的安装情况（调用方放在后台线程）。 */
    fun probe(): HostProbe {
        val linuxVersion = installedVersion(LINUX_PLUGIN_PACKAGE)
        return HostProbe(
            hostInstalled = installedVersion(HOST_PACKAGE) != null,
            linuxPluginInstalled = linuxVersion != null,
            linuxPluginVersion = linuxVersion,
        )
    }

    private fun installedVersion(packageName: String): String? = try {
        appContext.packageManager.getPackageInfo(packageName, 0).versionName
    } catch (missing: PackageManager.NameNotFoundException) {
        null
    }

    private fun launchIntent(packageName: String): Intent? = try {
        appContext.packageManager.getLaunchIntentForPackage(packageName)
    } catch (error: Exception) {
        null
    }

    override fun snapshot(): HandshakeGuide.RuntimeSnapshot {
        val bridge = mediator ?: throw unavailable()
        return bridge.snapshot()
    }

    override fun openSession(): RuntimeBinding {
        val bridge = mediator ?: return RuntimeBinding.Denied(
            RuntimeGate.CODE_HOST_BRIDGE_UNAVAILABLE,
            "主壳尚未提供运行时会话中介接口",
        )
        return bridge.openSession()
    }

    override fun renewGrant(sessionId: String): GrantPolicy.GrantToken {
        val bridge = mediator ?: throw unavailable()
        return bridge.renewGrant(sessionId)
    }

    private fun unavailable(): IllegalStateException = IllegalStateException(
        "[${RuntimeGate.CODE_HOST_BRIDGE_UNAVAILABLE}] 主壳尚未提供运行时会话中介接口",
    )

    companion object {
        /** 深渊工具主壳包名（主仓 applicationId）。 */
        const val HOST_PACKAGE: String = "com.abyss.tools"

        /** 「Linux 运行环境」插件包名（abyss-plugin-linux 的 applicationId）。 */
        const val LINUX_PLUGIN_PACKAGE: String = "com.abyss.plugin.linux"
    }
}
