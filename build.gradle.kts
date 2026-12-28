// 根构建脚本：工具链版本统一收敛在 gradle/libs.versions.toml（与主壳 Abyss-Tools /
// abyss-plugin-linux 同源矩阵，纪律：勿单独升降）。插件版本号的事实源 =
// plugin.json "version"（CI 门禁校验三处一致）。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    // 瘦客户端纯 JVM 模块（:runtime-client / :precheck）
    alias(libs.plugins.kotlin.jvm) apply false
    // Compose 编译器插件（Kotlin 2.x 起随 Kotlin 同版本发布）
    alias(libs.plugins.kotlin.compose) apply false
    // N-APR-001：外观契约镜像（abyss-appearance-v1）序列化。
    alias(libs.plugins.kotlin.serialization) apply false
    // Android library 模块（:runtime-android —— AIDL 契约副本 + 中介绑定层）
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.parcelize) apply false
}
