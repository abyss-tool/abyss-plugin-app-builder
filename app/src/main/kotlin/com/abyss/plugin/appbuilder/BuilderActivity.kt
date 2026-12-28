package com.abyss.plugin.appbuilder

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.abyss.plugin.appbuilder.ui.BuilderApp

/**
 * 插件首页（Material 3 · Jetpack Compose）：概览 / 项目 / 构建（配置 · 流水线 · 进度）/ 工具链 / 日志 / 设置。
 *
 * 界面状态由进程级的 [BuilderController] 持有，本 Activity 只负责接入系统目录选择器、
 * 产物另存入口，并把状态渲染出来（Activity 重建后状态不丢）。
 */
class BuilderActivity : ComponentActivity() {

    private val pickProject = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) BuilderController.selectProject(uri)
    }

    private val saveArtifact = registerForActivityResult(
        ActivityResultContracts.CreateDocument(APK_MIME),
    ) { uri ->
        if (uri != null) BuilderController.writeArtifactTo(uri)
    }

    /** 导出当前流水线定义（builder.pipeline.json）。 */
    private val exportPipeline = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) BuilderController.exportPipelineJson(uri)
    }

    override fun onStart() {
        super.onStart()
        // N-APR-001：每次回前台重查宿主外观快照（冷启动吃缓存首帧）。
        com.abyss.plugin.appbuilder.appearance.AppearanceClientHub.shared.refresh(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BuilderController.init(this)
        // N-APR-001：外观快照先于首帧（缓存命中即无闪烁）。
        com.abyss.plugin.appbuilder.appearance.AppearanceClientHub.shared.refresh(this)
        setContent {
            BuilderApp(
                onPickProject = { pickProject.launch(null) },
                onSaveArtifact = { fileName -> saveArtifact.launch(fileName) },
                onExportPipeline = { exportPipeline.launch(com.abyss.plugin.appbuilder.pipeline.PipelineJson.FILE_NAME) },
            )
        }
    }

    private companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
    }
}
