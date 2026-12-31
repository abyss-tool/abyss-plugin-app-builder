package com.abyss.tools.plugin.broker

import android.os.IBinder
import android.os.Parcelable
import com.abyss.plugin.linux.runtime.SessionGrantData
import kotlinx.parcelize.Parcelize

/** openSession 回给消费方的会话包（逐字镜像主壳 core/linux-runtime 的 LinuxSessionBundleData.kt）。 */
@Parcelize
data class LinuxSessionBundleData(
    val sessionId: String,
    val session: IBinder,
    val grant: SessionGrantData,
) : Parcelable
