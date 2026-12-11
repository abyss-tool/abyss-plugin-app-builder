package com.abyss.plugin.appbuilder.runtime.aidl

import android.os.ParcelFileDescriptor
import android.os.Parcelable
import kotlinx.parcelize.Parcelize

/**
 * 主壳 Linux 能力中介契约的 Parcelable 数据类（客户端侧副本 —— 逐字镜像主壳
 * core/linux-runtime 的 LinuxRuntimeParcels.kt；单一事实源在主壳侧）。
 *
 * 纪律：只作契约载体，不含任何引擎字符串；字段与主壳侧保持一致，修改须与主壳同步。
 */
@Parcelize
data class MountSpecData(
    val source: String,
    val targetRelative: String,
    val readOnly: Boolean,
) : Parcelable

@Parcelize
data class SessionSpecData(
    val preferredDomain: String,
    val allowDomainFallback: Boolean,
    val rootfsId: String? = null,
    val imageId: String? = null,
    val workspaceSizeMb: Int,
    val env: Map<String, String>,
    val mounts: List<MountSpecData>,
    val maxCpuPercent: Int,
    val maxMemoryMb: Int,
    val execTimeoutSec: Int,
    val maxOutputBytes: Long,
    val maxConcurrentExec: Int,
    val requestedFeatures: List<String>,
    val clientTag: String,
) : Parcelable

@Parcelize
data class SessionGrantData(
    val callerPackage: String,
    val callerSignerSha256: String,
    val capability: String,
    val sessionId: String,
    val nonce: String,
    val issuedAtEpochMs: Long,
    val expiryEpochMs: Long,
    val hostSignature: String,
) : Parcelable

@Parcelize
data class DiagnosticData(
    val code: String,
    val domain: String?,
    val hint: String,
    val romHint: String,
    val recoverable: Boolean,
    val suggestedAction: String,
) : Parcelable

@Parcelize
data class DomainInfoData(
    val id: String,
    val kernel: String,
    val coldStartMs: Int,
    val features: List<String>,
    val assets: List<String>,
) : Parcelable

@Parcelize
data class RuntimeInfoData(
    val pluginVersion: String,
    val hostApi: Int,
    val capability: String,
    val domains: List<DomainInfoData>,
    val assetsReady: Boolean,
    val shizukuState: String,
    val probeSummary: String,
    val engineVersions: Map<String, String>,
) : Parcelable

@Parcelize
data class RuntimeSessionData(
    val id: String,
    val domain: String,
    val state: String,
    val spec: SessionSpecData?,
    val createdAt: Long,
    val refCount: Int,
    val grantedFeatures: List<String>,
    val diagnostic: DiagnosticData?,
) : Parcelable

@Parcelize
data class ExecCommandData(
    val argv: List<String>,
    val cwd: String,
    val env: Map<String, String>,
    val timeoutSec: Int,
    val stage: String,
    val workdirRelative: String,
) : Parcelable

@Parcelize
data class ExecResultData(
    val exitCode: Int,
    val truncated: Boolean,
    val stdoutDigest: String,
    val stderrSummary: String,
    val durationMs: Long,
    val stage: String,
    val signal: String?,
) : Parcelable

@Parcelize
data class PtyHandleData(
    val ptyId: String,
    val cols: Int,
    val rows: Int,
    /** v2 修订后恒为 -1：实际主端描述符经 masterPfd（ParcelFileDescriptor）跨进程传递。 */
    val fd: Int,
    /** v2 修订增补：PTY 主端描述符（跨进程可用的真实通道；fd 字段保留占位）。 */
    val masterPfd: ParcelFileDescriptor? = null,
) : Parcelable

@Parcelize
data class LinuxSessionBundleData(
    val sessionId: String,
    val session: android.os.IBinder,
    val grant: SessionGrantData,
) : Parcelable
