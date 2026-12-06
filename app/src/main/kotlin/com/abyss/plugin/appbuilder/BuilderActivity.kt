package com.abyss.plugin.appbuilder

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.abyss.plugin.appbuilder.ui.BuilderApp

/**
 * 插件首页（Material 3 · Jetpack Compose）：概览 / 构建 / 日志 / 设置。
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BuilderController.init(this)
        setContent {
            BuilderApp(
                onPickProject = { pickProject.launch(null) },
                onSaveArtifact = { fileName -> saveArtifact.launch(fileName) },
            )
        }
    }

    private companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
    }
}
