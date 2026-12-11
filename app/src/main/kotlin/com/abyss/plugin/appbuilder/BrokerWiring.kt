package com.abyss.plugin.appbuilder

import android.content.Context
import com.abyss.plugin.appbuilder.runtime.LinuxBrokerAdapter
import com.abyss.plugin.appbuilder.runtime.RuntimeBrokerPort

/**
 * 主壳中介装配：优先使用 Android 绑定层 [LinuxBrokerAdapter]；不可用（主壳未安装
 * 或太旧未发布中介服务）时回退为「中介不可用」的既有行为。
 */
object BrokerWiring {

    @Volatile
    private var adapter: LinuxBrokerAdapter? = null

    /** 取中介端口；主壳未安装时返回 null（调用方按「未装主壳」处理）。 */
    fun broker(context: Context): RuntimeBrokerPort? {
        adapter?.let { return it }
        val hostInstalled = try {
            context.packageManager.getPackageInfo(LinuxBrokerAdapter.HOST_PACKAGE, 0); true
        } catch (missing: Exception) {
            false
        }
        if (!hostInstalled) return null
        val created = LinuxBrokerAdapter(context)
        adapter = created
        return created
    }
}
