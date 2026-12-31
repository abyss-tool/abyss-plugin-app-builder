package com.abyss.plugin.appbuilder.runtime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.abyss.plugin.appbuilder.runtime.ExecRequest
import com.abyss.plugin.appbuilder.runtime.GrantPolicy
import com.abyss.plugin.appbuilder.runtime.HandshakeGuide
import com.abyss.plugin.appbuilder.runtime.OutputSink
import com.abyss.plugin.appbuilder.runtime.RuntimeBinding
import com.abyss.plugin.appbuilder.runtime.RuntimeBrokerPort
import com.abyss.plugin.appbuilder.runtime.RuntimeFault
import com.abyss.plugin.appbuilder.runtime.RuntimeGate
import com.abyss.plugin.appbuilder.runtime.SessionPort
import android.os.Binder
import com.abyss.plugin.linux.runtime.ExecCommandData
import com.abyss.plugin.linux.runtime.ExecResultData
import com.abyss.plugin.linux.runtime.ILinuxSession
import com.abyss.plugin.linux.runtime.IOutputSink
import com.abyss.plugin.linux.runtime.LinuxRuntimeContract
import com.abyss.plugin.linux.runtime.RuntimeInfoData
import com.abyss.plugin.linux.runtime.SessionGrantData
import com.abyss.plugin.linux.runtime.SessionSpecData
import com.abyss.tools.plugin.broker.ILinuxRuntimeBroker
import com.abyss.tools.plugin.broker.LinuxSessionBundleData
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 主壳 Linux 能力中介的 Android 绑定层（构建器 → 主壳 ILinuxRuntimeBroker → Linux 插件）。
 *
 * 纪律：
 *  - 绑定动作串 [ACTION_BROKER]，只绑主壳的导出服务，永不直连 Linux 插件；
 *  - 中介返回的会话 Binder 由构建器直接调用（此时调用方 = grant 钉定的 driver，
 *    Linux 插件逐次核对包名与签名）；
 *  - 所有异常按「[E_XXX] 人话」由 [RuntimeFault.fromThrowable] 归一化，不吞异常。
 *
 * 绑定是同步等待（最长 [CONNECT_TIMEOUT_MS]），只能放在后台线程调用 —— 与
 * BuilderController 的单线程执行器约定一致。
 */
class LinuxBrokerAdapter(private val context: Context) : RuntimeBrokerPort {

    /** 交给宿主登记的死亡回调对象：本进程死亡时宿主据此回收会话。 */
    private var callbackBinder: Binder? = null

    private val appContext: Context = context.applicationContext
    private var broker: ILinuxRuntimeBroker? = null
    private var connection: ServiceConnection? = null

    /**
     * 会话 → 主壳签发的完整 grant。此前把 grant 压成「sessionId + nonce + 时间」再在每次
     * 调用时用空串重建 callerPackage / callerSignerSha256 等字段，Linux 插件按契约
     * 校验（包名非空、签名摘要 64 位 hex）必然失败 —— 消费方的每一次会话调用都会被
     * `E_GRANT_INVALID` 拒绝。现在原样透传主壳签发的 grant，刷新时同步替换。
     */
    private val grants = ConcurrentHashMap<String, SessionGrantData>()

    /** 连接主壳中介服务；未安装主壳时抛出。调用方必须在后台线程。 */
    @Synchronized
    fun connect(): Boolean {
        if (broker != null) return true
        val intent = Intent(ACTION_BROKER).setPackage(HOST_PACKAGE)
        val latch = CountDownLatch(1)
        var linked: ILinuxRuntimeBroker? = null
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                linked = service?.let { ILinuxRuntimeBroker.Stub.asInterface(it) }
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                linked = null
                broker = null
            }
        }
        if (!appContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)) {
            return false
        }
        connection = conn
        if (!latch.await(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            disconnect()
            return false
        }
        broker = linked ?: return false
        return true
    }

    @Synchronized
    fun disconnect() {
        val conn = connection
        connection = null
        broker = null
        if (conn != null) {
            runCatching { appContext.unbindService(conn) }
        }
    }

    /** 已连接则复用；否则绑定（宿主进程重启、服务被杀后 broker 置空，下次调用自动重连）。 */
    private fun requireBroker(): ILinuxRuntimeBroker {
        broker?.let { return it }
        val connected = runCatching { connect() }.getOrDefault(false)
        if (!connected) {
            throw IllegalStateException("[E_HOST_BRIDGE_UNAVAILABLE] 无法连接主壳的运行时中介：请确认已安装深渊工具主壳且版本支持 Linux 运行环境")
        }
        return broker ?: throw IllegalStateException("[E_HOST_BRIDGE_UNAVAILABLE] 无法连接主壳的运行时中介")
    }

    override fun snapshot(): HandshakeGuide.RuntimeSnapshot {
        val info: RuntimeInfoData = try {
            requireBroker().runtimeInfo
        } catch (error: Exception) {
            throw mapTransport(error)
        }
        return info.toSnapshot()
    }

    override fun openSession(): RuntimeBinding {
        val bundle: LinuxSessionBundleData = try {
            requireBroker().openSession(defaultSpec())
        } catch (error: Exception) {
            return RuntimeBinding.Denied(faultOf(error), hintOf(error))
        }
        val session = ILinuxSession.Stub.asInterface(bundle.session)
        grants[bundle.sessionId] = bundle.grant
        // 向宿主登记死亡回调：本进程被杀时宿主能回收会话，不给 Linux 容器留下孤儿进程。
        runCatching { requireBroker().registerCallback(bundle.sessionId, callbackBinder ?: Binder().also { callbackBinder = it }) }
        return RuntimeBinding.Authorized(
            sessionId = bundle.sessionId,
            grant = bundle.grant.toToken(),
            session = SessionProxy(session) { token -> token.toData() },
        )
    }

    override fun renewGrant(sessionId: String): GrantPolicy.GrantToken {
        val grant: SessionGrantData = try {
            requireBroker().refreshGrant(sessionId)
        } catch (error: Exception) {
            throw mapTransport(error)
        }
        grants[sessionId] = grant
        return grant.toToken()
    }

    /** 关闭会话后不再保留其 grant。 */
    fun forgetGrant(sessionId: String) {
        grants.remove(sessionId)
    }

    /** 把令牌还原成主壳签发的完整 grant（按 sessionId + nonce 匹配；对不上时按最小字段重建）。 */
    private fun GrantPolicy.GrantToken.toData(): SessionGrantData {
        val full = grants[sessionId]
        if (full != null && full.nonce == nonce) return full
        return SessionGrantData(
            callerPackage = full?.callerPackage.orEmpty(),
            callerSignerSha256 = full?.callerSignerSha256.orEmpty(),
            capability = full?.capability.orEmpty(),
            sessionId = sessionId,
            nonce = nonce,
            issuedAtEpochMs = issuedAtEpochMs,
            expiryEpochMs = expiryEpochMs,
            hostSignature = full?.hostSignature.orEmpty(),
        )
    }

    // ── 内部 ─────────────────────────────────────────────────────

    private fun faultOf(error: Exception): String =
        RuntimeFault.fromThrowable(error).code.ifEmpty { RuntimeGate.CODE_HOST_BRIDGE_UNAVAILABLE }

    private fun hintOf(error: Exception): String =
        RuntimeFault.fromThrowable(error).hint.ifEmpty { "主壳中介调用失败，请稍后重试" }

    private fun mapTransport(error: Exception): IllegalStateException =
        IllegalStateException(
            "[${faultOf(error)}] ${hintOf(error)}",
            error,
        )

    private fun defaultSpec(): SessionSpecData = SessionSpecData(
        preferredDomain = LinuxRuntimeContract.DOMAIN_USERLAND,
        allowDomainFallback = true,
        workspaceSizeMb = LinuxRuntimeContract.WORKSPACE_SIZE_MB,
        env = emptyMap(),
        mounts = emptyList(),
        maxCpuPercent = LinuxRuntimeContract.MAX_CPU_PERCENT,
        maxMemoryMb = LinuxRuntimeContract.MAX_MEMORY_MB,
        execTimeoutSec = LinuxRuntimeContract.EXEC_TIMEOUT_SEC,
        maxOutputBytes = LinuxRuntimeContract.MAX_OUTPUT_BYTES,
        maxConcurrentExec = LinuxRuntimeContract.MAX_CONCURRENT_EXEC,
        requestedFeatures = listOf(LinuxRuntimeContract.FEATURE_EXEC, LinuxRuntimeContract.FEATURE_FILE_IO),
        clientTag = LinuxRuntimeContract.CLIENT_TAG,
    )

    /** 会话句柄：每次调用都携带 grant；文件 IO 经临时文件 + ParcelFileDescriptor。 */
    private class SessionProxy(
        private val session: ILinuxSession,
        private val grantData: (GrantPolicy.GrantToken) -> SessionGrantData,
    ) : SessionPort {

        override fun exec(command: ExecRequest, grant: GrantPolicy.GrantToken, sink: OutputSink): com.abyss.plugin.appbuilder.runtime.ExecOutcome {
            val remoteSink = object : IOutputSink.Stub() {
                override fun onChunk(chunk: ByteArray?, isError: Boolean) {
                    if (chunk != null) sink.onChunk(chunk, isError)
                }

                override fun onResult(result: ExecResultData?) {
                    // 终局结果以 exec 的返回值为准（同步调用）；流式回调无须在此重复消费。
                }
            }
            val result: ExecResultData = try {
                session.exec(command.toData(), grantData(grant), remoteSink)
            } catch (error: RemoteException) {
                throw IllegalStateException("[E_RUNTIME_DEAD] 与 Linux 运行环境的连接已断开：${error.message}", error)
            }
            return com.abyss.plugin.appbuilder.runtime.ExecOutcome(
                exitCode = result.exitCode,
                truncated = result.truncated,
                durationMs = result.durationMs,
                stage = result.stage,
                stderrSummary = result.stderrSummary,
                signal = result.signal,
            )
        }

        override fun writeFile(relativePath: String, bytes: ByteArray, grant: GrantPolicy.GrantToken) {
            val scratch = File.createTempFile("abyss-write", ".tmp")
            try {
                FileOutputStream(scratch).use { it.write(bytes) }
                ParcelFileDescriptor.open(scratch, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    session.writeFile(relativePath, pfd, grantData(grant))
                }
            } finally {
                scratch.delete()
            }
        }

        override fun readFile(relativePath: String, grant: GrantPolicy.GrantToken): ByteArray {
            val pfd: ParcelFileDescriptor = session.readFile(relativePath, grantData(grant))
            return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
        }

        override fun close(reason: String, grant: GrantPolicy.GrantToken) {
            try {
                session.close(reason, grantData(grant))
            } catch (error: RemoteException) {
                // 会话已不可达：不吞成「成功关闭」，向上抛出由编排器记录。
                throw IllegalStateException("[E_RUNTIME_DEAD] 关闭会话时连接已断开：${error.message}", error)
            }
        }
    }

    companion object {
        /** 主壳 Linux 能力中介服务的绑定动作串（镜像宿主 LinuxRuntimeGateway.ACTION_LINUX_RUNTIME_BROKER）。 */
        const val ACTION_BROKER: String = "com.abyss.tools.plugin.action.LINUX_RUNTIME_BROKER"

        /** 深渊工具主壳包名。 */
        const val HOST_PACKAGE: String = "com.abyss.tools"




        private const val CONNECT_TIMEOUT_MS = 8_000L

    }
}

private fun RuntimeInfoData.toSnapshot(): HandshakeGuide.RuntimeSnapshot = HandshakeGuide.RuntimeSnapshot(
    pluginVersion = pluginVersion,
    assetsReady = assetsReady,
    shizukuState = shizukuState,
    probeBlocked = probeSummary.startsWith("BLOCKED"),
)

private fun SessionGrantData.toToken(): GrantPolicy.GrantToken = GrantPolicy.GrantToken(
    sessionId = sessionId,
    nonce = nonce,
    issuedAtEpochMs = issuedAtEpochMs,
    expiryEpochMs = expiryEpochMs,
)

private fun ExecRequest.toData(): ExecCommandData = ExecCommandData(
    argv = argv,
    cwd = cwd,
    env = env,
    timeoutSec = timeoutSec,
    stage = stage,
    workdirRelative = workdirRelative,
)
