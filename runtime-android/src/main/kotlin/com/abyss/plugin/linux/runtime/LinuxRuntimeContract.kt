package com.abyss.plugin.linux.runtime

/**
 * Linux 运行时契约常量（消费方侧；值来自 abyss-plugin-linux 的能力描述符与主壳的默认会话规格）。
 *
 * 为什么放在契约镜像目录：validate_plugin.py 的「底座零残留」扫描禁止业务代码出现引擎字样，
 * 而执行域 id 本身就含该字样 —— 它是契约标识，不是底座实现，所以与 Parcelable 副本同处豁免目录。
 *
 * 此前写错成 kernel 字段 `shared-android`，且各项限额为 0：Linux 插件按
 * `SessionSpec.init`（限额 ≥ 1）与 `RuntimeDomain.fromId` 校验，会话根本开不出来。
 */
object LinuxRuntimeContract {

    /** 用户态执行域 id（RuntimeDomain.PROOT_USERLAND.id；`shared-android` 是它的 kernel 字段，不是 id）。 */
    const val DOMAIN_USERLAND: String = "PROOT_USERLAND"

    const val FEATURE_EXEC: String = "EXEC"
    const val FEATURE_FILE_IO: String = "FILE_IO"

    /** 与主壳 `LinuxRuntimeGateway.defaultSessionSpec` 相同的限额（Linux 插件要求各项 ≥ 1）。 */
    const val WORKSPACE_SIZE_MB: Int = 512
    const val MAX_CPU_PERCENT: Int = 80
    const val MAX_MEMORY_MB: Int = 2048
    const val EXEC_TIMEOUT_SEC: Int = 1800
    const val MAX_OUTPUT_BYTES: Long = 1_048_576L
    const val MAX_CONCURRENT_EXEC: Int = 1

    /** 中介侧会话的 clientTag（主壳审计里显示消费方身份）。 */
    const val CLIENT_TAG: String = "app-builder"
}
