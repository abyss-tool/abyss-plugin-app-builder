package com.abyss.plugin.appbuilder.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.abyss.plugin.appbuilder.BuilderController
import com.abyss.plugin.appbuilder.runtime.BuilderState
import com.abyss.plugin.appbuilder.runtime.ComponentStatus
import com.abyss.plugin.appbuilder.runtime.ToolchainStatus

/**
 * 工具链页：当前构建路径需要的组件逐项显示「已安装（版本）/ 缺失」，一键安装
 * Alpine 软件包、安装 Android SDK；aapt2 这类 apk 装不到的组件给出人话指引。
 */
@Composable
internal fun ToolchainTab(state: BuilderState) {
    val status = BuilderController.toolchain
    val busy = BuilderController.toolchainBusy
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { SectionTitle("构建环境 · ${state.path.title}") }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "构建前可自动安装：JDK 17、Gradle、解压下载工具（apk）与 Android SDK 命令行工具 / 平台包。" +
                            "aapt2 官方只提供 x86_64 版本，手机上需要 ARM64 版。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { BuilderController.refreshToolchain() }, enabled = !busy) { Text("重新检查") }
                        OutlinedButton(onClick = { BuilderController.installToolchain() }, enabled = !busy && !status?.missingPackages.isNullOrEmpty()) {
                            Text("安装缺失软件包")
                        }
                        OutlinedButton(onClick = { BuilderController.installAndroidSdk() }, enabled = !busy && state.path == com.abyss.plugin.appbuilder.runtime.BuildPath.GRADLE) {
                            Text("安装 Android SDK")
                        }
                    }
                    if (busy) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(modifier = Modifier.padding(2.dp), strokeWidth = 2.dp)
                            Text("正在检查 / 安装构建环境……", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (status == null && !busy) {
            item {
                EmptyState(
                    icon = Icons.Filled.Build,
                    title = "还没有检查构建环境",
                    body = "点击「重新检查」连接运行环境并逐项检测组件；需要主壳已就绪。",
                    action = { Button(onClick = { BuilderController.refreshToolchain() }) { Text("开始检查") } },
                )
            }
        }
        if (status != null) {
            item { LinearProgressIndicator(progress = { status.components.count { it.installed }.toFloat() / status.components.size }, modifier = Modifier.fillMaxWidth()) }
            items(status.components, key = { it.component.id }) { component ->
                ComponentRow(component)
                HorizontalDivider()
            }
            item {
                Text(
                    text = if (status.isReady()) "构建环境已就绪，可以开始构建。" else "还缺 ${status.missingRequired.size} 项必需组件：${status.missingRequired.joinToString("、") { it.label }}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (status.isReady()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ComponentRow(component: ComponentStatus) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (component.installed) colors.surfaceVariant else colors.surface,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = component.component.label + if (!component.component.required) "（可选）" else "",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(
                    text = if (component.installed) "已安装" else if (component.component.required) "缺失" else "未安装",
                    container = if (component.installed) colors.primaryContainer else colors.errorContainer,
                    content = if (component.installed) colors.onPrimaryContainer else colors.onErrorContainer,
                )
            }
            if (component.installed && component.version.isNotBlank()) {
                Text(component.version, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Text(component.component.hint, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (component.component.packages.isNotEmpty()) {
                Text(
                    text = "软件包：" + component.component.packages.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}
