@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abyss.plugin.appbuilder.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.abyss.plugin.appbuilder.BuilderController
import com.abyss.plugin.appbuilder.PluginContract
import com.abyss.plugin.appbuilder.runtime.BuilderEvent
import com.abyss.plugin.appbuilder.runtime.BuilderState
import com.abyss.plugin.appbuilder.runtime.LogBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val logTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

/** 日志页：筛选 + 阶段下拉 + 计数 + 可选择复制的日志列表 + 导出 / 清空。 */
@Composable
internal fun LogsTab(state: BuilderState) {
    var filter by remember { mutableStateOf(LogBuffer.Filter.ALL) }
    var stage by remember { mutableStateOf<String?>(null) }
    var stageMenu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val lines = remember(state.logVersion, filter, stage) {
        BuilderController.logs.snapshot(filter, stage)
    }
    val summary = remember(state.logVersion) { BuilderController.logs.summary() }
    val stages = remember(state.logVersion) { BuilderController.logs.stages() }

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LogBuffer.Filter.entries.forEach { item ->
                    FilterChip(
                        selected = filter == item,
                        onClick = { filter = item },
                        label = { Text(item.label) },
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box {
                    OutlinedButton(onClick = { stageMenu = true }) {
                        Text(if (stage == null) "全部阶段" else "阶段：$stage")
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = stageMenu, onDismissRequest = { stageMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("全部阶段") },
                            onClick = {
                                stage = null
                                stageMenu = false
                            },
                        )
                        stages.forEach { name ->
                            DropdownMenuItem(
                                text = { Text(name) },
                                onClick = {
                                    stage = name
                                    stageMenu = false
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = {
                    BuilderController.exportLogs()?.let { uri -> context.startActivity(BuilderController.shareIntent(uri)) }
                }) {
                    Icon(Icons.Filled.Share, contentDescription = "导出日志")
                }
                IconButton(onClick = { confirmClear = true }) {
                    Icon(Icons.Filled.Delete, contentDescription = "清空日志")
                }
            }
            val dropped = if (summary.dropped > 0) " · 超出容量丢弃 ${summary.dropped} 行" else ""
            Text(
                text = "共 ${summary.total} 行 · 错误 ${summary.errors} 行$dropped",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
        }
        if (lines.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.List,
                title = "暂无日志",
                body = "构建开始后，各阶段的标准输出、错误输出与系统事件会实时显示在这里。",
            )
        } else {
            SelectionContainer {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                ) {
                    items(lines, key = { it.seq }) { line -> LogLine(line) }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空日志") },
            text = { Text("确定清空当前日志吗？清空后无法恢复。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        BuilderController.clearLogs()
                    },
                ) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun LogLine(line: LogBuffer.Line) {
    val colors = MaterialTheme.colorScheme
    val isStderr = line.stream == LogBuffer.Stream.STDERR
    val (tag, text, container, content) = when (line.stream) {
        LogBuffer.Stream.STDOUT ->
            LogStyle("输出", colors.onSurface, colors.secondaryContainer, colors.onSecondaryContainer)
        LogBuffer.Stream.STDERR ->
            LogStyle("错误", colors.error, colors.errorContainer, colors.onErrorContainer)
        LogBuffer.Stream.SYSTEM ->
            LogStyle("系统", colors.primary, colors.primaryContainer, colors.onPrimaryContainer)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = logTimeFormat.format(Date(line.epochMs)),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
            Text(text = line.stage, style = MaterialTheme.typography.labelSmall, color = colors.secondary)
            StatusPill(text = tag, container = container, content = content)
        }
        Text(
            text = line.text,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = text,
        )
    }
}

private data class LogStyle(
    val tag: String,
    val text: androidx.compose.ui.graphics.Color,
    val container: androidx.compose.ui.graphics.Color,
    val content: androidx.compose.ui.graphics.Color,
)

/** 设置页：外观、失败后跳转、日志容量、关于。 */
@Composable
internal fun SettingsTab(state: BuilderState) {
    val settings = state.settings
    val context = LocalContext.current
    var capacity by remember(settings.logCapacity) { mutableFloatStateOf(settings.logCapacity.toFloat()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionTitle("外观")
        Card(Modifier.fillMaxWidth()) {
            Column {
                // N-APR-001：动态取色已由主壳「设置 → 界面」接管（外观快照下发），
                // 本开关改为只读展示宿主结论 —— 零第二事实源、零偏好写入。
                val appearanceState = com.abyss.plugin.appbuilder.appearance.AppearanceClientHub.shared.state
                val hostDynamic = (appearanceState as? com.abyss.plugin.appbuilder.appearance.AppearanceUiState.Data)
                    ?.snapshot?.dynamicColorEffective
                SettingSwitch(
                    title = "动态取色（跟随主壳）",
                    detail = when (hostDynamic) {
                        true -> "主壳已开启动态取色（Android 12+ 壁纸配色）"
                        false -> "主壳已关闭动态取色"
                        null -> "主壳外观未同步（原始主题）"
                    },
                    checked = hostDynamic == true,
                    onChange = null,
                )
                HorizontalDivider()
                SettingSwitch(
                    title = "构建失败后跳到日志",
                    detail = "失败时自动切换到「日志」页，方便查看错误输出",
                    checked = settings.jumpToLogsOnFailure,
                ) { value ->
                    BuilderController.dispatch(
                        BuilderEvent.SettingsChanged(settings.copy(jumpToLogsOnFailure = value)),
                    )
                }
            }
        }

        SectionTitle("日志")
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "日志保留行数：${settings.logCapacity}",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Slider(
                    value = capacity,
                    onValueChange = { capacity = it },
                    onValueChangeFinished = {
                        val snapped = ((capacity / 100).toInt() * 100)
                            .coerceIn(LogBuffer.MIN_CAPACITY, LogBuffer.MAX_CAPACITY)
                        BuilderController.dispatch(BuilderEvent.SettingsChanged(settings.copy(logCapacity = snapped)))
                    },
                    valueRange = LogBuffer.MIN_CAPACITY.toFloat()..LogBuffer.MAX_CAPACITY.toFloat(),
                )
                Text(
                    text = "超出保留行数后丢弃最早的日志；丢弃的数量会显示在日志页。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SectionTitle("关于")
        val version = remember {
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                .getOrNull()
                .orEmpty()
        }
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                InfoRow(label = "版本", value = version)
                InfoRow(label = "主壳 API", value = "HOST_API ${PluginContract.HOST_API_VERSION}")
                InfoRow(
                    label = "运行环境依赖",
                    value = "Linux 运行环境 · ${PluginContract.CAPABILITY_LINUX_RUNTIME_V1}",
                )
                Text(
                    text = "运行环境、授权与资产管线由「Linux 运行环境」插件提供，构建器经主壳中介取得受限会话。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { BuilderController.openRuntime() }) { Text("打开 Linux 运行环境") }
            TextButton(onClick = { BuilderController.openHost() }) { Text("打开主壳") }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SettingSwitch(title: String, detail: String, checked: Boolean, onChange: ((Boolean) -> Unit)?) {
    // N-APR-001：onChange = null → 只读展示（宿主接管的设置项，不写本地偏好）。
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange, enabled = onChange != null) },
    )
}
