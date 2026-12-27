import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

// :pipeline —— 本地流水线（纯 JVM，零 Android 依赖）：
//   步骤协议（StepSpec）/ DAG 规划（PipelinePlanner）/ 内容寻址缓存（CacheKeys）/ 会话固定脚本
//   （PipelineScripts）/ 编排器（PipelineRunner）/ 内置模板与可组合步骤组（PipelineLibrary）。
// 会话命令只经 :runtime-client 的 SessionPort（argv 数组），不含任何底座实现。
// 固定脚本由 PipelineScriptsTest 在真实的 Alpine busybox 下执行一遍（CI 的 pipeline-scripts 作业）。
kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":runtime-client"))
    testImplementation("junit:junit:4.13.2")
}
