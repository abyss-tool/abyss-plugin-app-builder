@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.abyss.plugin.appbuilder.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.abyss.plugin.appbuilder.BuilderController
import com.abyss.plugin.appbuilder.runtime.BuildOptions
import com.abyss.plugin.appbuilder.runtime.BuildPath
import com.abyss.plugin.appbuilder.runtime.BuildProgress
import com.abyss.plugin.appbuilder.runtime.BuildResult
import com.abyss.plugin.appbuilder.runtime.BuildVariant
import com.abyss.plugin.appbuilder.runtime.BuilderEvent
import com.abyss.plugin.appbuilder.runtime.BuilderState
import com.abyss.plugin.appbuilder.runtime.BuilderTab
import com.abyss.plugin.appbuilder.runtime.FaultAction
import com.abyss.plugin.appbuilder.runtime.LogBuffer
import com.abyss.plugin.appbuilder.runtime.RuntimeFault
import com.abyss.plugin.appbuilder.runtime.StageProgress
import com.abyss.plugin.appbuilder.runtime.StageStatus

/**
 * 构建页：「配置」（经典三路径）/「流水线」（本地 CI）/「进度与结果」三个子页；开始经典构建后自动切到进度。
 * 流水线页自带运行与报告视图，不与经典构建的进度页混用。
 */
@Composable
internal fun BuildTab(
    state: BuilderState,
    onPickProject: () -> Unit,
    onSaveArtifact: (String) -> Unit,
    onExportPipeline: () -> Unit,
) {
    var page by remember { mutableIntStateOf(0) }
    val building = state.build != null
    LaunchedEffect(building) {
        if (building) page = 2
    }
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = page) {
            Tab(selected = page == 0, onClick = { page = 0 }, text = { Text("配置") })
            Tab(selected = page == 1, onClick = { page = 1 }, text = { Text("流水线") })
            Tab(selected = page == 2, onClick = { page = 2 }, text = { Text("进度与结果") })
        }
        when (page) {
            0 -> ConfigPage(state, onPickProject)
            1 -> PipelinePage(state = state, onPickProject = onPickProject, onSaveArtifact = onSaveArtifact, onExportJson = onExportPipeline)
            else -> ProgressPage(state, onPickProject, onSaveArtifact)
        }
    }
}

// ── 配置 ─────────────────────────────────────────────────────────────

@Composable
private fun ConfigPage(state: BuilderState, onPickProject: () -> Unit) {
    val project = state.project
    val building = state.build != null
    var confirmation by remember { mutableStateOf<String?>(null) }
    val blocked = BuilderController.startBlockedReason(state)
    val colors = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionTitle("项目")
        if (project == null) {
            Card(Modifier.fillMaxWidth()) {
                EmptyState(
                    icon = Icons.Filled.Create,
                    title = "还没有选择项目",
                    body = "选择项目目录后，构建器会做一次静态预检，并推荐合适的构建路径。",
                    action = {
                        Button(onClick = onPickProject, enabled = !building) { Text("选择项目目录") }
                    },
                )
            }
        } else {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    ListItem(
                        headlineContent = { Text(project.displayName, maxLines = 2) },
                        supportingContent = { Text(precheckSummary(state)) },
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = colors.primary,
                            )
                        },
                    )
                    Row {
                        TextButton(onClick = onPickProject, enabled = !building) { Text("更换目录") }
                        TextButton(onClick = { BuilderController.clearProject() }, enabled = !building) {
                            Text("清除")
                        }
                    }
                }
            }
        }

        BuilderController.profile?.let { profile ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("自动识别：${profile.type.label}", style = MaterialTheme.typography.titleSmall)
                    val facts = buildList {
                        add("推荐 ${profile.recommendedPath.id.removePrefix("path.")}")
                        if (profile.languages.isNotEmpty()) add(profile.languages.joinToString(" / "))
                        if (profile.usesCompose) add("Compose")
                        if (profile.modules.size > 1) add("${profile.modules.size} 个模块")
                        add(if (profile.requiredPackages.isEmpty()) "无需额外环境" else "需安装 ${profile.requiredPackages.size} 个软件包")
                    }
                    Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    state.verdict?.warnings?.get(state.path)?.let { warning ->
                        Text(warning, style = MaterialTheme.typography.bodySmall, color = colors.error)
                    }
                }
            }
        }

        SectionTitle("构建路径")
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BuildPath.entries.forEach { path ->
                val recommended = state.verdict?.recommended == path
                FilterChip(
                    selected = state.path == path,
                    onClick = { BuilderController.dispatch(BuilderEvent.PathSelected(path)) },
                    label = { Text(if (recommended) "${path.shortLabel} · 推荐" else path.shortLabel) },
                    enabled = !building,
                )
            }
        }
        val selected = state.path
        val hardBlocked = selected in (state.verdict?.hardBlocked ?: emptySet())
        val warning = state.verdict?.warnings?.get(selected)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(selected.title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = selected.summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                Text(
                    text = "预计耗时：${selected.durationExpectation}",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (hardBlocked) {
                    Text(
                        text = "预检标注：该项目含此路径必然不支持的构造，构建大概率无法完成。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                    )
                }
                if (warning != null) {
                    Text(
                        text = "提示：$warning",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.tertiary,
                    )
                }
            }
        }

        if (selected != BuildPath.ANPYRA) {
            SectionTitle("构建选项")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("构建类型", style = MaterialTheme.typography.labelLarge)
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        BuildVariant.entries.forEachIndexed { index, variant ->
                            SegmentedButton(
                                selected = state.options.variant == variant,
                                onClick = {
                                    BuilderController.dispatch(
                                        BuilderEvent.OptionsChanged(state.options.copy(variant = variant)),
                                    )
                                },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = BuildVariant.entries.size,
                                ),
                                enabled = !building,
                                label = { Text(variant.label) },
                            )
                        }
                    }
                    if (selected == BuildPath.GRADLE) {
                        var heap by remember(state.options.heapMb) {
                            mutableFloatStateOf(state.options.heapMb.toFloat())
                        }
                        Text(
                            text = "内存上限：${state.options.heapMb} MB",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Slider(
                            value = heap,
                            onValueChange = { heap = it },
                            onValueChangeFinished = {
                                val snapped = (heap / BuildOptions.HEAP_STEP_MB).toInt() *
                                    BuildOptions.HEAP_STEP_MB
                                BuilderController.dispatch(
                                    BuilderEvent.OptionsChanged(
                                        state.options.copy(
                                            heapMb = snapped.coerceIn(
                                                BuildOptions.MIN_HEAP_MB,
                                                BuildOptions.MAX_HEAP_MB,
                                            ),
                                        ),
                                    ),
                                )
                            },
                            valueRange = BuildOptions.MIN_HEAP_MB.toFloat()..
                                BuildOptions.MAX_HEAP_MB.toFloat(),
                            steps = (BuildOptions.MAX_HEAP_MB - BuildOptions.MIN_HEAP_MB) /
                                BuildOptions.HEAP_STEP_MB - 1,
                            enabled = !building,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("详细日志", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = "输出依赖解析与堆栈信息（--stacktrace --info）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = state.options.verboseLogs,
                                onCheckedChange = { value ->
                                    BuilderController.dispatch(
                                        BuilderEvent.OptionsChanged(state.options.copy(verboseLogs = value)),
                                    )
                                },
                                enabled = !building,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("自动安装构建环境", style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = "构建前先安装 JDK / Gradle / Android SDK 等缺失组件（首次约 5–15 分钟）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = state.options.autoInstallToolchain,
                                onCheckedChange = { value ->
                                    BuilderController.dispatch(
                                        BuilderEvent.OptionsChanged(state.options.copy(autoInstallToolchain = value)),
                                    )
                                },
                                enabled = !building,
                            )
                        }
                    }
                }
            }
        }

        Button(
            onClick = {
                val message = startConfirmation(state)
                if (message == null) {
                    BuilderController.startBuild()
                } else {
                    confirmation = message
                }
            },
            enabled = blocked == null,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("开始构建")
        }
        if (blocked != null) {
            Text(
                text = blocked,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(8.dp))
    }

    confirmation?.let { text ->
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text("确认开始构建") },
            text = { Text(text) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmation = null
                        BuilderController.startBuild()
                    },
                ) { Text("仍要开始") }
            },
            dismissButton = {
                TextButton(onClick = { confirmation = null }) { Text("返回调整") }
            },
        )
    }
}

private fun precheckSummary(state: BuilderState): String {
    val verdict = state.verdict ?: return "正在做静态预检…"
    return "预检推荐：${verdict.recommended.title}"
}

/** 预检有保留意见时的二次确认文案；没有保留意见时返回空。 */
private fun startConfirmation(state: BuilderState): String? {
    val verdict = state.verdict ?: return null
    val path = state.path
    return when {
        path in verdict.hardBlocked ->
            "预检标注：该项目含「${path.title}」必然不支持的构造，构建将无法完成。仍要尝试吗？"
        path in verdict.confirmNeeded ->
            "所选路径与预检推荐（${verdict.recommended.title}）不一致。继续尝试吗？失败后可以切换路径。"
        else -> null
    }
}

// ── 进度与结果 ───────────────────────────────────────────────────────

@Composable
private fun ProgressPage(state: BuilderState, onPickProject: () -> Unit, onSaveArtifact: (String) -> Unit) {
    val build = state.build
    val result = state.result
    when {
        build != null -> BuildingView(state, build)
        result != null -> ResultView(result, onPickProject, onSaveArtifact)
        else -> EmptyState(
            icon = Icons.Filled.Build,
            title = "尚未开始构建",
            body = "在「配置」页选择项目与构建路径后点「开始构建」，这里会按阶段显示进度和实时日志。",
        )
    }
}

/** 构建中：总进度、分阶段列表、实时日志、取消。 */
@Composable
private fun BuildingView(state: BuilderState, build: BuildProgress) {
    val lines = remember(state.logVersion) { BuilderController.logs.snapshot().takeLast(60) }
    val listState = rememberLazyListState()
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }
    val colors = MaterialTheme.colorScheme

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(build.path.title, style = MaterialTheme.typography.titleSmall)
        LinearProgressIndicator(
            progress = { build.fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
        )
        Text(
            text = "已完成 ${build.completedCount} / ${build.stages.size} 个阶段" +
                (build.runningStageTitle()?.let { " · 正在：$it" } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
        )
        Card(Modifier.fillMaxWidth()) {
            Column {
                build.stages.forEachIndexed { index, stage ->
                    ListItem(
                        headlineContent = { Text(stage.title) },
                        supportingContent = { Text(stageSupport(stage)) },
                        leadingContent = { StageIcon(stage.status) },
                        trailingContent = { StageStatusPill(stage.status) },
                    )
                    if (index != build.stages.lastIndex) HorizontalDivider()
                }
            }
        }
        Text("实时日志", style = MaterialTheme.typography.titleSmall)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(12.dp),
            color = colors.surfaceVariant,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(8.dp),
            ) {
                items(lines, key = { it.seq }) { line ->
                    Text(
                        text = "[${line.stage}] ${line.text}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (line.stream == LogBuffer.Stream.STDERR) colors.error else colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (build.cancelRequested) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("正在取消，等待当前命令结束…", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            OutlinedButton(
                onClick = { BuilderController.cancelBuild() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Close, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("取消构建")
            }
        }
    }
}

private fun stageSupport(stage: StageProgress): String = when (stage.status) {
    StageStatus.PENDING -> "等待前序阶段完成"
    StageStatus.RUNNING -> "进行中"
    StageStatus.DONE -> "完成 · 耗时 ${formatDuration(stage.durationMs)}" +
        (if (stage.truncated) "（输出被截断）" else "")
    StageStatus.FAILED -> "失败" + (stage.exitCode?.let { "（退出码 $it）" } ?: "")
    StageStatus.SKIPPED -> "已跳过"
}

@Composable
private fun StageStatusPill(status: StageStatus) {
    val colors = MaterialTheme.colorScheme
    val (label, container, content) = when (status) {
        StageStatus.PENDING -> Triple("等待", colors.surfaceContainerHighest, colors.onSurfaceVariant)
        StageStatus.RUNNING -> Triple("进行中", colors.primaryContainer, colors.onPrimaryContainer)
        StageStatus.DONE -> Triple("完成", colors.secondaryContainer, colors.onSecondaryContainer)
        StageStatus.FAILED -> Triple("失败", colors.errorContainer, colors.onErrorContainer)
        StageStatus.SKIPPED -> Triple("跳过", colors.surfaceContainerHighest, colors.onSurfaceVariant)
    }
    StatusPill(text = label, container = container, content = content)
}

@Composable
private fun ResultView(result: BuildResult, onPickProject: () -> Unit, onSaveArtifact: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (result) {
            is BuildResult.Success -> SuccessCard(result, onSaveArtifact)
            is BuildResult.Failure -> FailureCard(result, onPickProject)
            is BuildResult.Cancelled -> CancelledCard(result)
        }
    }
}

/** 成功：产物文件名、大小、sha256 与安装 / 另存入口。 */
@Composable
private fun SuccessCard(result: BuildResult.Success, onSaveArtifact: (String) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val artifact = BuilderController.artifact
    var detailsOpen by remember { mutableStateOf(false) }

    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(32.dp),
                )
                Column {
                    Text("构建成功", style = MaterialTheme.typography.titleLarge)
                    Text(
                        text = "耗时 ${formatDuration(result.durationMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider()
            InfoRow(label = "文件名", value = result.artifact.fileName)
            InfoRow(label = "大小", value = formatBytes(result.artifact.sizeBytes))
            InfoRow(label = "SHA-256", value = result.artifact.sha256, monospaceValue = true)
            result.warnings.forEach { warning ->
                Text(
                    text = "提示：$warning",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.tertiary,
                )
            }
            if (result.artifact.unsigned) {
                // 未签名包系统安装器会直接拒绝：如实说明并禁用安装，不再报「构建成功」却能点安装
                Text(
                    text = "未签名的安装包无法安装：请在项目中配置 signingConfig，或把构建类型选为 Debug",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { BuilderController.installIntent()?.let { context.startActivity(it) } },
                    enabled = artifact != null && !result.artifact.unsigned,
                ) { Text("安装") }
                OutlinedButton(
                    onClick = { onSaveArtifact(result.artifact.fileName) },
                    enabled = artifact != null,
                ) { Text("另存为") }
                TextButton(onClick = { detailsOpen = true }) { Text("详情") }
            }
        }
    }

    if (detailsOpen) {
        ModalBottomSheet(onDismissRequest = { detailsOpen = false }) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = 24.dp)) {
                Text("产物详情", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                InfoRow(label = "文件名", value = result.artifact.fileName)
                InfoRow(label = "大小", value = "${result.artifact.sizeBytes} 字节（${formatBytes(result.artifact.sizeBytes)}）")
                InfoRow(label = "SHA-256", value = result.artifact.sha256, monospaceValue = true)
                InfoRow(label = "构建耗时", value = formatDuration(result.durationMs))
                TextButton(onClick = { detailsOpen = false }, modifier = Modifier.padding(top = 8.dp)) {
                    Text("关闭")
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

/** 失败：人话提示 + 建议动作按钮；原始诊断信息默认折叠。 */
@Composable
private fun FailureCard(result: BuildResult.Failure, onPickProject: () -> Unit) {
    val fault = result.fault
    val colors = MaterialTheme.colorScheme
    var showDiagnostic by remember { mutableStateOf(false) }
    val foreground = colors.onErrorContainer

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = colors.errorContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = foreground,
                    modifier = Modifier.size(32.dp),
                )
                Column {
                    Text("构建失败", style = MaterialTheme.typography.titleLarge, color = foreground)
                    Text(
                        text = failureSummary(fault, result.durationMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = foreground,
                    )
                }
            }
            Text(
                text = fault.hint,
                style = MaterialTheme.typography.bodyLarge,
                color = foreground,
            )
            HorizontalDivider(color = foreground.copy(alpha = 0.2f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "显示诊断信息",
                    style = MaterialTheme.typography.bodyMedium,
                    color = foreground,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = showDiagnostic, onCheckedChange = { showDiagnostic = it })
            }
            if (showDiagnostic) {
                Text(
                    text = fault.diagnosticLine(),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = foreground,
                )
            }
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FaultActionButtons(fault, onPickProject)
        OutlinedButton(onClick = { BuilderController.dispatch(BuilderEvent.TabSelected(BuilderTab.LOGS)) }) {
            Text("查看日志")
        }
    }
}

private fun failureSummary(fault: RuntimeFault, durationMs: Long): String {
    val stage = fault.stageTitle?.let { "停在阶段「$it」" } ?: "尚未进入构建阶段"
    val exit = fault.exitCode?.let { " · 退出码 $it" } ?: ""
    return "$stage$exit · 已用时 ${formatDuration(durationMs)}"
}

/** 取消：不是失败，提供重新构建。 */
@Composable
private fun CancelledCard(result: BuildResult.Cancelled) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("构建已取消", style = MaterialTheme.typography.titleLarge)
            Text(
                text = "停在阶段：${result.stageTitle ?: "开始之前"} · 已用时 ${formatDuration(result.durationMs)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { BuilderController.retryBuild() }) { Text("重新构建") }
                TextButton(onClick = { BuilderController.dismissResult() }) { Text("返回配置") }
            }
        }
    }
}

/** 按建议动作给出可用按钮（错误码只决定动作，不直接显示在界面上）。 */
@Composable
internal fun FaultActionButtons(fault: RuntimeFault, onPickProject: () -> Unit) {
    when (fault.action) {
        FaultAction.RETRY -> Button(onClick = { BuilderController.retryBuild() }) { Text("重试") }
        FaultAction.SWITCH_PATH -> OutlinedButton(onClick = { BuilderController.dismissResult() }) {
            Text("切换构建路径")
        }
        FaultAction.INSTALL_LINUX_PLUGIN -> Button(onClick = { BuilderController.openHost() }) {
            Text("去插件中心")
        }
        FaultAction.UPGRADE_LINUX_PLUGIN -> OutlinedButton(onClick = { BuilderController.openRuntime() }) {
            Text("打开运行环境")
        }
        FaultAction.UPGRADE_HOST -> OutlinedButton(onClick = { BuilderController.openHost() }) {
            Text("打开主壳")
        }
        FaultAction.START_AUTH -> Button(onClick = { BuilderController.openRuntime() }) { Text("去授权") }
        FaultAction.OPEN_RUNTIME -> OutlinedButton(onClick = { BuilderController.openRuntime() }) {
            Text("打开运行环境")
        }
        FaultAction.NONE -> OutlinedButton(onClick = { BuilderController.clearProject() }) {
            Text("重新选择项目")
        }
    }
}
