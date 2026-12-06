package com.abyss.plugin.appbuilder.runtime

/**
 * 主壳与依赖插件的安装探测结果（Android 适配层用 PackageManager 填充；纯数据，便于单测）。
 *
 * @property linuxPluginVersion 已安装的「Linux 运行环境」版本号；未安装时为空。
 */
data class HostProbe(
    val hostInstalled: Boolean = false,
    val linuxPluginInstalled: Boolean = false,
    val linuxPluginVersion: String? = null,
)

/**
 * 启动握手的本地归约：先看主壳与依赖插件是否安装，再看主壳中介是否给出了运行时快照。
 *
 * 主壳中介尚未接通时 [snapshot] 为空 —— 此时如实归入「中介不可用」，不把「插件已安装」
 * 当作「运行环境已就绪」（就绪与否只有运行时快照说了算）。
 */
object RuntimeGate {

    /** 构建器自有错误码：主壳未安装。 */
    const val CODE_HOST_MISSING: String = "E_HOST_MISSING"

    /** 构建器自有错误码：主壳已安装，但未提供运行时会话中介。 */
    const val CODE_HOST_BRIDGE_UNAVAILABLE: String = "E_HOST_BRIDGE_UNAVAILABLE"

    private const val DEP_MISSING_MESSAGE =
        "尚未安装「Linux 运行环境」插件 —— 请先在插件中心安装它，再回到这里重新检测"

    fun resolve(
        probe: HostProbe,
        snapshot: HandshakeGuide.RuntimeSnapshot?,
        nowEpochMs: Long,
    ): RuntimeStatus = when {
        !probe.hostInstalled -> RuntimeStatus.Unavailable(RuntimeFault.fromCode(CODE_HOST_MISSING))
        !probe.linuxPluginInstalled -> RuntimeStatus.DependencyMissing(DEP_MISSING_MESSAGE)
        snapshot == null ->
            RuntimeStatus.Unavailable(RuntimeFault.fromCode(CODE_HOST_BRIDGE_UNAVAILABLE))
        else -> BuilderReducer.statusFor(snapshot, nowEpochMs)
    }
}
