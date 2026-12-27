package com.abyss.plugin.appbuilder.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.abyss.plugin.appbuilder.BuilderController
import com.abyss.plugin.appbuilder.pipeline.CacheKeys
import com.abyss.plugin.appbuilder.pipeline.PipelineOutcome
import com.abyss.plugin.appbuilder.pipeline.PipelinePlanner
import com.abyss.plugin.appbuilder.pipeline.PipelineReport
import com.abyss.plugin.appbuilder.pipeline.StepReport
import com.abyss.plugin.appbuilder.pipeline.PipelineTemplate
import com.abyss.plugin.appbuilder.pipeline.PipelineUiEvent
import com.abyss.plugin.appbuilder.pipeline.PipelineUiState
import com.abyss.plugin.appbuilder.pipeline.StepState
import com.abyss.plugin.appbuilder.runtime.BuildVariant
import com.abyss.plugin.appbuilder.runtime.BuilderEvent
import com.abyss.plugin.appbuilder.runtime.BuilderState
import com.abyss.plugin.appbuilder.runtime.BuilderTab

/**
 * 流水线页（本地 CI）：选模板 → 看步骤 → 运行 → 报告。
 * 内置模板开箱即用；项目根目录放了 `builder.pipeline.json` 时多一个「项目内流水线」选项。
 */
@Composable
internal fun PipelinePage(
    state: BuilderState,
    onPickProject: () -> Unit,
    onSaveArtifact: (String) -> Unit,
    onExportJson: () -> Unit,
) {
    val pipeline = remember { mutableStateOf(BuilderController.pipeline) }
    DisposableEffect(Unit) {
        val listener: (PipelineUiState) -> Unit = { pipeline.value = it }
        BuilderController.subscribePipeline(listener)
        onDispose { BuilderController.unsubscribePipeline(listener) }
    }
    val current = pipeline.value
    val colors = MaterialTheme.colorScheme
    val plan = remember(current.templateId, current.custom, state.options) {
        val spec = runCatching { BuilderController.currentPipelineSpec() }.getOrNull()
        spec?.let { runCatching { PipelinePlanner.plan(it) }.getOrNull() }
    }
    val steps = plan?.pipeline?.steps.orEmpty()
    val isGradle = current.templateId in setOf(
        PipelineTemplate.GRADLE_DEBUG.id, PipelineTemplate.GRADLE_RELEASE.id, PipelineTemplate.GRADLE_CHECK.id,
    )

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
        if (state.project == null) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    EmptyState(
                        icon = Icons.Filled.PlayArrow,
                        title = "还没有选择项目",
                        body = "选择项目目录后，就可以用内置模板或项目里的 builder.pipeline.json 运行本地流水线：步骤按依赖编排，产物按内容缓存，源码没变的步骤直接跳过。",
                        action = {
                            Button(onClick = onPickProject, enabled = !current.running) { Text("选择项目目录") }
                        },
                    )
                }
            }
        }

        item { SectionTitle("流水线模板") }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    PipelineTemplate.entries.forEach { template ->
                        TemplateRow(
                            title = template.title,
                            summary = template.summary,
                            trailing = template.duration,
                            selected = current.templateId == template.id,
                            enabled = !current.running,
                            onClick = { BuilderController.dispatchPipeline(PipelineUiEvent.TemplateSelected(template.id)) },
                        )
                    }
                    TemplateRow(
                        title = "项目内流水线",
                        summary = current.custom?.title?.let { "来自 builder.pipeline.json：$it" }
                            ?: if (current.customError != null) "builder.pipeline.json 不合法，请在下方查看原因" else "在项目根目录放入 builder.pipeline.json（可先导出内置模板再修改）",
                        trailing = if (current.custom != null) "自定义" else "未提供",
                        selected = current.templateId == PipelineUiState.CUSTOM_ID,
                        enabled = !current.running && current.customAvailable,
                        onClick = { BuilderController.dispatchPipeline(PipelineUiEvent.TemplateSelected(PipelineUiState.CUSTOM_ID)) },
                    )
                    current.customError?.let { error ->
                        Text(
                            text = "解析失败：$error",
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                        )
                    }
                }
            }
        }

        item { SectionTitle("运行选项") }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                    if (isGradle) {
                        Text("构建类型", style = MaterialTheme.typography.labelLarge)
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            BuildVariant.entries.forEachIndexed { index, variant ->
                                SegmentedButton(
                                    selected = state.options.variant == variant,
                                    onClick = {
                                        BuilderController.dispatch(BuilderEvent.OptionsChanged(state.options.copy(variant = variant)))
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = BuildVariant.entries.size),
                                    enabled = !current.running && state.build == null,
                                    label = { Text(variant.label) },
                                )
                            }
                        }
                        SwitchRow(
                            title = "自动安装构建环境",
                            detail = "运行前安装 JDK / Gradle / Android SDK 等缺失组件（首次约 5–15 分钟）",
                            checked = state.options.autoInstallToolchain,
                            enabled = !current.running && state.build == null,
                            onChange = { BuilderController.dispatch(BuilderEvent.OptionsChanged(state.options.copy(autoInstallToolchain = it))) },
                        )
                    }
                    SwitchRow(
                        title = "增量构建",
                        detail = "按输入内容判断步骤是否需要执行：源码未变的步骤直接命中缓存跳过；关闭则全部重新执行",
                        checked = current.incremental,
                        enabled = !current.running,
                        onChange = { BuilderController.dispatchPipeline(PipelineUiEvent.IncrementalChanged(it)) },
                    )
                }
            }
        }

        item { SectionTitle("步骤（按执行顺序）") }
        item {
            val list = steps
            Card(Modifier.fillMaxWidth()) {
                if (list.isEmpty()) {
                    Text(
                        text = "没有可显示的步骤",
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                } else {
                    Column {
                        list.forEachIndexed { index, step ->
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                StatusPill(text = "第 ${plan?.level(step.id) ?: 0} 层", container = colors.surfaceContainerHighest, content = colors.onSurfaceVariant)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(step.title, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        text = buildString {
                                            append(step.id)
                                            if (step.needs.isNotEmpty()) append(" · 依赖 ").append(step.needs.joinToString("、"))
                                            append(" · ").append(if (step.cacheable) "按内容缓存" else "不缓存")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                            if (index != list.lastIndex) HorizontalDivider()
                        }
                    }
                }
            }
        }

        item {
            val blocked = BuilderController.pipelineBlockedReason(state)
            Button(
                onClick = { BuilderController.startPipeline() },
                enabled = blocked == null,
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(if (current.incremental) "运行流水线（增量）" else "运行流水线（全量）")
            }
            if (blocked != null) {
                Text(
                    text = blocked,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            }
        }

        current.run?.let { run -> item { RunCard(run) } }
        current.report?.let { report -> item { ReportCard(report, current, onSaveArtifact) } }

        item {
            OutlinedButton(onClick = onExportJson, enabled = !current.running, modifier = Modifier.fillMaxWidth()) {
                Text("导出流水线定义（builder.pipeline.json）")
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun TemplateRow(title: String, summary: String, trailing: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Column(Modifier.weight(1f).padding(top = 10.dp, bottom = 10.dp, end = 8.dp)) {
            Row {
                Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(trailing, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** 运行中：总进度 + 步骤状态 + 取消。 */
@Composable
private fun RunCard(run: com.abyss.plugin.appbuilder.pipeline.PipelineRunState) {
    val colors = MaterialTheme.colorScheme
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
            Text(run.title, style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator(
                progress = { run.fraction },
                modifier = Modifier.fillMaxWidth().height(6.dp),
            )
            Text(
                text = "已完成 ${run.completedCount} / ${run.steps.size} 步" +
                    (run.runningStepTitle()?.let { " · 正在：$it" } ?: "") +
                    " · ${run.mode.label}",
                style = MaterialTheme.typography.bodyMedium,
            )
            run.steps.forEach { step ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PipelineStepIcon(step.state)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(step.title, style = MaterialTheme.typography.bodyMedium)
                        if (step.state == StepState.RUNNING && step.attempts > 1) {
                            Text("第 ${step.attempts} 次尝试", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
                    }
                    StepStatePill(step.state)
                }
            }
            if (run.cancelRequested) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("正在取消，等待当前命令结束…", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                OutlinedButton(onClick = { BuilderController.cancelPipeline() }, modifier = Modifier.fillMaxWidth()) {
                    Text("取消流水线")
                }
            }
        }
    }
}

/** 报告：结论、缓存统计、产物、每个步骤的耗时与失败原因，以及后续动作。 */
@Composable
private fun ReportCard(report: PipelineReport, current: PipelineUiState, onSaveArtifact: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager }
    val artifact = BuilderController.artifact
    var detailsOpen by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
            Text(
                text = when (report.outcome) {
                    PipelineOutcome.SUCCEEDED -> "流水线完成"
                    PipelineOutcome.FAILED -> "流水线失败"
                    PipelineOutcome.CANCELLED -> "流水线已取消"
                },
                style = MaterialTheme.typography.titleMedium,
                color = when (report.outcome) {
                    PipelineOutcome.SUCCEEDED -> colors.primary
                    PipelineOutcome.FAILED -> colors.error
                    PipelineOutcome.CANCELLED -> colors.onSurface
                },
            )
            Text(report.summary(), style = MaterialTheme.typography.bodyMedium)
            Text(
                text = "${report.mode.label} · ${report.target} · 写入缓存 ${report.cacheStores} 步 · 未命中 ${report.cacheMisses} 步",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            report.artifact?.let { info ->
                HorizontalDivider()
                InfoRow(label = "产物", value = info.fileName, monospaceValue = true)
                InfoRow(label = "大小", value = formatBytes(info.sizeBytes))
                InfoRow(label = "SHA-256", value = info.sha256, monospaceValue = true)
                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { BuilderController.installIntent()?.let { context.startActivity(it) } },
                        enabled = artifact != null,
                    ) { Text("安装") }
                    OutlinedButton(onClick = { onSaveArtifact(info.fileName) }, enabled = artifact != null) { Text("另存为") }
                }
            }
            report.warnings.forEach { warning ->
                Text("提示：$warning", style = MaterialTheme.typography.bodySmall, color = colors.tertiary)
            }
            report.fault?.let { fault ->
                Text("失败原因：${fault.hint}", style = MaterialTheme.typography.bodyMedium, color = colors.error)
            }
            HorizontalDivider()
            report.steps.forEach { step ->
                Column(Modifier.padding(vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PipelineStepIcon(step.state)
                        Spacer(Modifier.width(12.dp))
                        Text(step.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        StepStatePill(step.state)
                    }
                    Text(
                        text = stepDetail(step),
                        modifier = Modifier.padding(start = 28.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    step.fault?.let { fault ->
                        Text(
                            text = fault.hint,
                            modifier = Modifier.padding(start = 28.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                        )
                    }
                }
            }
            HorizontalDivider()
            Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                if (report.outcome == PipelineOutcome.FAILED) {
                    Button(onClick = { BuilderController.retryPipeline() }) { Text("重试（增量）") }
                    if (report.failedStepId != null) {
                        OutlinedButton(onClick = { BuilderController.rerunFailedStep() }) { Text("仅重跑失败步骤") }
                    }
                } else {
                    Button(onClick = { BuilderController.retryPipeline() }) { Text("再运行一次") }
                }
            }
            Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                if (report.failedStepId != null) {
                    TextButton(onClick = {
                        command = BuilderController.failedStepCommand()
                    }) { Text("复制失败步骤的命令") }
                }
                TextButton(onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(BuilderTab.LOGS)) }) { Text("查看日志") }
                TextButton(onClick = { detailsOpen = true }) { Text("详情") }
                TextButton(onClick = { BuilderController.dismissPipelineReport() }) { Text("收起") }
            }
        }
    }

    if (detailsOpen) {
        AlertDialog(
            onDismissRequest = { detailsOpen = false },
            title = { Text("运行详情") },
            text = {
                Column {
                    InfoRow(label = "流水线", value = report.pipelineId, monospaceValue = true)
                    InfoRow(label = "运行范围", value = report.target)
                    InfoRow(label = "开始时间", value = formatClock(report.startedAtEpochMs))
                    InfoRow(label = "总耗时", value = PipelineReport.formatDuration(report.durationMs))
                    InfoRow(label = "缓存", value = "命中 ${report.cacheHits} · 未命中 ${report.cacheMisses} · 写入 ${report.cacheStores}")
                    report.steps.filter { it.cacheKey != null }.forEach { step ->
                        InfoRow(label = "${step.title} 缓存键", value = CacheKeys.short(step.cacheKey!!), monospaceValue = true)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { detailsOpen = false }) { Text("关闭") } },
        )
    }
    command?.let { text ->
        AlertDialog(
            onDismissRequest = { command = null },
            title = { Text("失败步骤的命令") },
            text = {
                Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("builder-pipeline", text))
                    command = null
                }) { Text("复制") }
            },
            dismissButton = { TextButton(onClick = { command = null }) { Text("关闭") } },
        )
    }
}

private fun stepDetail(step: StepReport): String = when (step.state) {
    StepState.PENDING -> "等待前序步骤"
    StepState.RUNNING -> "进行中"
    StepState.DONE -> "已执行 · 耗时 ${formatDuration(step.durationMs)}" +
        (if (step.attempts > 1) " · 第 ${step.attempts} 次尝试成功" else "") +
        (if (step.truncated) "（输出被截断）" else "")
    StepState.CACHED -> "输入未变，命中缓存跳过执行" + (step.cacheKey?.let { "（${CacheKeys.short(it)}）" } ?: "")
    StepState.SKIPPED -> step.skipReason?.label ?: "已跳过"
    StepState.FAILED -> "失败（${step.attempts} 次尝试）" +
        (step.exitCode?.let { " · 退出码 $it" } ?: "") +
        " · 耗时 ${formatDuration(step.durationMs)}" + (if (step.tolerated) " · 已容忍，流水线继续" else "")
}

/** 流水线步骤的状态图标：未开始（空心圆）/ 进行中（转圈）/ 已执行 / 命中缓存 / 跳过 / 失败。 */
@Composable
internal fun PipelineStepIcon(state: StepState, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    when (state) {
        StepState.PENDING, StepState.SKIPPED -> Box(
            Modifier
                .size(16.dp)
                .border(1.dp, colors.outlineVariant, androidx.compose.foundation.shape.CircleShape),
        )
        StepState.RUNNING -> CircularProgressIndicator(modifier.size(16.dp), strokeWidth = 2.dp)
        StepState.DONE -> Icon(Icons.Filled.Check, contentDescription = "已执行", tint = colors.primary, modifier = modifier.size(18.dp))
        StepState.CACHED -> Icon(Icons.Filled.Check, contentDescription = "命中缓存", tint = colors.tertiary, modifier = modifier.size(18.dp))
        StepState.FAILED -> Icon(Icons.Filled.Close, contentDescription = "失败", tint = colors.error, modifier = modifier.size(18.dp))
    }
}

@Composable
private fun StepStatePill(state: StepState) {
    val colors = MaterialTheme.colorScheme
    val (label, container, content) = when (state) {
        StepState.PENDING -> Triple("等待", colors.surfaceContainerHighest, colors.onSurfaceVariant)
        StepState.RUNNING -> Triple("进行中", colors.primaryContainer, colors.onPrimaryContainer)
        StepState.DONE -> Triple("完成", colors.secondaryContainer, colors.onSecondaryContainer)
        StepState.CACHED -> Triple("命中缓存", colors.tertiaryContainer, colors.onTertiaryContainer)
        StepState.SKIPPED -> Triple("跳过", colors.surfaceContainerHighest, colors.onSurfaceVariant)
        StepState.FAILED -> Triple("失败", colors.errorContainer, colors.onErrorContainer)
    }
    StatusPill(text = label, container = container, content = content)
}
