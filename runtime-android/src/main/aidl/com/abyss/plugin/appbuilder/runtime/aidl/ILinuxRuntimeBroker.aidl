// ILinuxRuntimeBroker.aidl —— 主壳面向「消费方插件」的 Linux 能力中介入口（宿主侧新增）。
//
// 消费方（如应用构建器）绑定动作串 com.abyss.tools.plugin.action.LINUX_RUNTIME_BROKER 后拿到本接口；
// 宿主在每个事务里以 Binder.getCallingUid() 反查调用方身份并走 CapabilityBinder 四重校验，
// 不合规一律以「[E_XXX] 人话提示」形式的 SecurityException 拒绝。
//
// 纪律：
//  - 消费方不得直接绑定 Linux 插件的 LinuxRuntimeService（插件侧同样只认主壳）；
//  - openSession 返回的会话 Binder 由消费方直接调用（此时调用方 = grant 钉定的 driver，
//    插件逐次核对包名与签名）；grant 过期后用 refreshGrant 为同一会话重新申领；
//  - 接口只增不改：删除或改语义必须新开动作串并提升宿主 API 版本。
package com.abyss.plugin.appbuilder.runtime.aidl;

import com.abyss.plugin.appbuilder.runtime.aidl.RuntimeInfoData;
import com.abyss.plugin.appbuilder.runtime.aidl.SessionSpecData;
import com.abyss.plugin.appbuilder.runtime.aidl.SessionGrantData;
import com.abyss.plugin.appbuilder.runtime.aidl.LinuxSessionBundleData;

interface ILinuxRuntimeBroker {
    /** Linux 运行环境首帧快照（任何通过身份识别的消费方都可读，用于握手引导）。 */
    RuntimeInfoData getRuntimeInfo();

    /** 建立会话：四重校验通过 → 返回会话 Binder + 首个 grant。 */
    LinuxSessionBundleData openSession(in SessionSpecData spec);

    /** grant 过期前为同一会话重新申领（新 nonce，会话与调用方身份不变）。 */
    SessionGrantData refreshGrant(String sessionId);

    /** 关闭会话（消费方构建结束时调用；只允许该会话的 driver）。 */
    void close(String sessionId);

    /** 登记消费方回调 Binder：宿主据此感知消费方进程死亡并回收会话。 */
    void registerCallback(String sessionId, IBinder callback);
}
