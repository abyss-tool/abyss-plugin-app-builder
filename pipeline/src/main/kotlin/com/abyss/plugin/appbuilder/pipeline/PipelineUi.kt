package com.abyss.plugin.appbuilder.pipeline

import com.abyss.plugin.appbuilder.runtime.RuntimeFault

/**
 * 「流水线」页的界面状态（纯数据；归约见 [PipelineUiReducer]，与经典构建的 BuilderState 并列、互不耦合）。
 */
data class PipelineUiState(
    /** 选中的模板 id（[PipelineTemplate.id] 或 [CUSTOM_ID]）。 */
    val templateId: String = PipelineTemplate.GRADLE_DEBUG.id,
    /** 项目根目录里的自定义流水线（`builder.pipeline.json`）。 */
    val custom: PipelineSpec? = null,
    /** 自定义流水线的解码错误（有文件但不合法时）。 */
    val customError: String? = null,
    /** 增量构建：命中缓存即跳过；关闭则全量执行（仍写入缓存）。 */
    val incremental: Boolean = true,
    /** 进行中的运行。 */
    val run: PipelineRunState? = null,
    /** 最近一次运行的报告。 */
    val report: PipelineReport? = null,
) {
    val running: Boolean get() = run != null

    val customAvailable: Boolean get() = custom != null

    fun template(): PipelineTemplate? = PipelineTemplate.fromId(templateId)

    companion object {
        const val CUSTOM_ID: String = "custom"
    }
}

data class StepProgress(
    val id: String,
    val title: String,
    /** DAG 层级：同层步骤互不依赖。 */
    val level: Int,
    val state: StepState = StepState.PENDING,
    val skipReason: SkipReason? = null,
    val attempts: Int = 0,
    val exitCode: Int? = null,
    val durationMs: Long = 0,
    val cacheKey: String? = null,
    val truncated: Boolean = false,
    val tolerated: Boolean = false,
    val fault: RuntimeFault? = null,
)

data class PipelineRunState(
    val title: String,
    val steps: List<StepProgress>,
    val startedAtEpochMs: Long,
    val mode: RunMode,
    val target: RunTarget,
    val cancelRequested: Boolean = false,
) {
    val completedCount: Int get() = steps.count { it.state == StepState.DONE || it.state == StepState.CACHED }
    val fraction: Float get() = if (steps.isEmpty()) 0f else completedCount.toFloat() / steps.size

    fun runningStepTitle(): String? = steps.firstOrNull { it.state == StepState.RUNNING }?.title
}

sealed interface PipelineUiEvent {
    data class TemplateSelected(val templateId: String) : PipelineUiEvent
    data class IncrementalChanged(val enabled: Boolean) : PipelineUiEvent
    data class CustomLoaded(val pipeline: PipelineSpec?, val error: String?) : PipelineUiEvent
    data class Started(
        val title: String,
        val steps: List<StepReport>,
        val startedAtEpochMs: Long,
        val mode: RunMode,
        val target: RunTarget,
    ) : PipelineUiEvent

    data class StepStarted(val stepId: String, val attempt: Int, val cacheKey: String?) : PipelineUiEvent
    data class StepCached(val stepId: String, val cacheKey: String) : PipelineUiEvent
    data class StepSkipped(val stepId: String, val reason: SkipReason) : PipelineUiEvent
    data class StepFinished(
        val stepId: String,
        val exitCode: Int,
        val durationMs: Long,
        val truncated: Boolean,
        val attempt: Int,
        val cacheKey: String?,
    ) : PipelineUiEvent

    data class StepFailed(
        val stepId: String,
        val fault: RuntimeFault,
        val attempt: Int,
        val durationMs: Long,
        val tolerated: Boolean,
    ) : PipelineUiEvent

    data class StepRetrying(val stepId: String, val attempt: Int) : PipelineUiEvent
    data object CancelRequested : PipelineUiEvent
    data class Finished(val report: PipelineReport) : PipelineUiEvent
    data object ReportCleared : PipelineUiEvent
}

/** 状态归约（纯函数）：运行中不接受改模板 / 改模式；成功结论只来自编排器的 [PipelineReport]。 */
object PipelineUiReducer {

    fun reduce(state: PipelineUiState, event: PipelineUiEvent): PipelineUiState = when (event) {
        is PipelineUiEvent.TemplateSelected ->
            if (state.running || event.templateId == state.templateId) state else state.copy(templateId = event.templateId, report = null)
        is PipelineUiEvent.IncrementalChanged ->
            if (state.running) state else state.copy(incremental = event.enabled)
        is PipelineUiEvent.CustomLoaded -> {
            val next = state.copy(custom = event.pipeline, customError = event.error)
            if (event.pipeline == null && state.templateId == PipelineUiState.CUSTOM_ID) {
                next.copy(templateId = PipelineTemplate.GRADLE_DEBUG.id)
            } else {
                next
            }
        }
        is PipelineUiEvent.Started -> PipelineUiState(
            templateId = state.templateId,
            custom = state.custom,
            customError = state.customError,
            incremental = state.incremental,
            run = PipelineRunState(
                title = event.title,
                steps = event.steps.map { report ->
                    StepProgress(id = report.id, title = report.title, level = report.level)
                },
                startedAtEpochMs = event.startedAtEpochMs,
                mode = event.mode,
                target = event.target,
            ),
            report = null,
        )
        is PipelineUiEvent.StepStarted -> state.updateStep(event.stepId) {
            it.copy(state = StepState.RUNNING, attempts = event.attempt, cacheKey = event.cacheKey ?: it.cacheKey)
        }
        is PipelineUiEvent.StepCached -> state.updateStep(event.stepId) {
            it.copy(state = StepState.CACHED, cacheKey = event.cacheKey, attempts = 0)
        }
        is PipelineUiEvent.StepSkipped -> state.updateStep(event.stepId) {
            it.copy(state = StepState.SKIPPED, skipReason = event.reason)
        }
        is PipelineUiEvent.StepFinished -> state.updateStep(event.stepId) {
            it.copy(state = StepState.DONE, exitCode = event.exitCode, durationMs = it.durationMs + event.durationMs, truncated = event.truncated, attempts = event.attempt)
        }
        is PipelineUiEvent.StepFailed -> state.updateStep(event.stepId) {
            it.copy(state = StepState.FAILED, fault = event.fault, attempts = event.attempt, durationMs = it.durationMs + event.durationMs, tolerated = event.tolerated)
        }
        is PipelineUiEvent.StepRetrying -> state.updateStep(event.stepId) {
            it.copy(state = StepState.RUNNING, attempts = event.attempt)
        }
        PipelineUiEvent.CancelRequested -> state.run?.let { state.copy(run = it.copy(cancelRequested = true)) } ?: state
        is PipelineUiEvent.Finished -> state.copy(run = null, report = event.report)
        PipelineUiEvent.ReportCleared -> state.copy(report = null)
    }

    private fun PipelineUiState.updateStep(stepId: String, transform: (StepProgress) -> StepProgress): PipelineUiState {
        val current = run ?: return this
        val index = current.steps.indexOfFirst { it.id == stepId }
        if (index < 0) return this
        return copy(run = current.copy(steps = current.steps.mapIndexed { i, step -> if (i == index) transform(step) else step }))
    }
}
