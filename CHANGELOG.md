# 更新日志

本文件遵循「一版一条」纪律：每个发布版本一个 `## v*` 条目；发布时由
插件 CI 校验当前版本必须有对应条目。

## v0.5.0（2026-12-26）

**Material 3 界面重做 + 项目自动识别 + 构建环境自动安装 + Material 3 工程模板输出；修复消费方会话令牌被拒的缺陷。**

- **修复（会话调用全部被拒）**：`LinuxBrokerAdapter` 此前把主壳签发的 grant 压成「sessionId + nonce + 时间」，
  每次会话调用再用空串重建 `callerPackage / callerSignerSha256 / capability / hostSignature` —— Linux 插件按契约
  校验（包名非空、签名摘要 64 位 hex）必然失败，`exec / writeFile / readFile / close` 一律 `E_GRANT_INVALID`，
  构建从未真正跑通。现在原样透传主壳签发的完整 grant，刷新时同步替换。
- **项目自动识别**（`:precheck` 新增 `ProjectDetector`）：读取目录清单与关键清单文件
  （settings / 模块构建脚本 / AndroidManifest / package.json / pubspec.yaml），识别 Android 单模块 / 多模块、
  Java / Kotlin、网页、Python、Flutter、React Native、Node 工程，给出应用名、包名、语言、是否 Compose、
  推荐构建路径与所需的 Alpine 软件包。「项目」页与构建配置页展示识别结果。
- **构建环境自动安装**（`:runtime-client` 新增 `ToolchainCatalog` / `ToolchainStatus`，`BuildPlans.provisioningStages`）：
  Gradle 路径在构建前依次 `apk add openjdk17-jdk gradle unzip zip curl` → 下载 Android SDK 命令行工具 →
  接受许可并安装 `platforms;android-34` → 检查 ARM64 版 aapt2（工作区 `toolchain/bin/aapt2` 存在时写入
  `android.aapt2FromMavenOverride`）。「工具链」页逐项显示组件状态并支持一键安装 / 安装 Android SDK。
  软件包名与 Alpine 3.22 aarch64 官方索引逐项核对。
- **Material 3 工程模板**（新模块 `:templates`）：`M3 空应用 / M3 列表应用 / M3 WebView 应用` 三份
  Jetpack Compose + Material 3 工程（动态取色、深色模式、导航栏、卡片），工具链版本与组织各仓库同源。
  「项目」页可按应用名 + 包名生成工程：直接进入构建，或仅导出工程 zip 供 Android Studio 继续。
  CI 新增 `m3-template-smoke` 作业：模板落盘后各真实执行一次 `assembleDebug`。
- **界面（官方 Material 3 组件）**：底部 / 侧边导航改为「概览 / 项目 / 构建 / 工具链 / 日志」五个目的地，
  设置移入顶栏按钮打开的底部弹层（`ModalBottomSheet`）；识别结果卡、工具链组件卡（`Card` + 状态标签）、
  构建选项新增「自动安装构建环境」开关。

> 说明：标准 Gradle（Android）构建在手机上仍需要 ARM64 版 aapt2（官方 Maven 只提供 x86_64），
> 构建器会检测并给出放置路径的指引；真机端到端构建未在本仓 CI 覆盖，CI 覆盖编译、JVM 单测与模板的真实构建。

## v0.4.1

**PTY 契约 v2 副本同步（无行为变更）；声明 `TASK_STEP` 扩展点（Abyss Substratum M0）。**

- `runtime-android` 的 `ILinuxSession` AIDL 与 `PtyHandleData` Parcelable 副本同步主壳 / Linux 插件的契约 v2：`openPtyFd` 返回 `PtyHandleData`（ptyId + 主端 PFD），`PtyHandleData` 增 `masterPfd` 字段（`fd` 占位恒 -1）。
- 构建器不消费 PTY（会话代理只用 exec / 文件读写），本次为纯契约镜像同步 —— 上游契约变更后三仓副本保持一致（单一事实源在主壳侧）。
- 版本一致性：`plugin.json` / `patches/index.json` 同步 0.4.1；`versionCode` 递增。
- 扩展点声明（`plugin.json` v3，契约 `abyss-extension-v1`）：三条构建路径与产物校验登记为 4 个
  `TASK_STEP`（`service` 槽位，所需能力 `linux-runtime-v1`，所需特性 `EXEC` / `FILE_IO`）。
  `minHost` 保持 2 —— 新增的两个顶层键是只增不减的增量，旧宿主忽略。
- 门禁：`tools/extension_point_lint.py`（与 Linux 插件仓同名脚本逐条镜像）接入 Plugin CI。

> 扩展点声明只是契约登记：三条路径能否真正跑通，仍取决于 Linux 插件是否装好对应的工具链资产
> （Anpyra / aapt2 / Gradle）；本仓 CI 不覆盖端到端构建。
>
> 契约签名变更（openPtyFd 返回类型）需要主壳与 Linux 插件同批合入；三处副本一致即过门禁。

## v0.4.0

**经主壳 Linux 能力中介接通运行时会话（runtime-android 绑定层落地）。**

- 新增 `:runtime-android` 模块（Android library · AIDL + Parcelize）：持有主壳 `ILinuxRuntimeBroker` / `ILinuxSession` 契约的客户端侧副本（逐字镜像主仓 `core/linux-runtime`，字段名与顺序与主壳保持一致 —— Parcelize 按构造顺序读写，漂移即跨进程错位），以及 `LinuxBrokerAdapter` 绑定层：绑定主壳中介服务（动作串 `com.abyss.tools.plugin.action.LINUX_RUNTIME_BROKER`，永不直连 Linux 插件），会话 Binder 由主壳下发后直接调用。
- `BrokerWiring`：主壳已安装时把 `LinuxBrokerAdapter` 接进 `HostEnvironment.mediator`；主壳未安装或中介未发布时保持既有「中介不可用」如实降级，不把构建谎报为可用。
- 会话代理 `SessionProxy`：exec 输出经 `IOutputSink` 分块回调；`writeFile` 经临时文件 + `ParcelFileDescriptor`；`readFile` 读尽回传字节；grant 过期前 30 秒经主壳 `refreshGrant` 续签（既有 `BuildRunner` 心跳逻辑不变）。
- 门禁更新：`tools/validate_plugin.py` 底座关键字扫描改为词边界匹配 `ILinuxRuntime`（`ILinuxRuntimeBroker` 主壳中介不再误伤），并为 `runtime-android` 契约镜像目录（AIDL 与 Parcelable 副本）增加显式豁免 —— 理由见脚本内注释；底座实现（引擎 / 载荷 / 授权）仍零引用。
- 版本一致性：`plugin.json` / `app` `versionName` / `patches/index.json` 三处同步 0.4.0；`versionCode` 递增。

> 真机上的端到端联调（主壳中介 → Linux 插件会话 → 构建产物）未在本仓 CI 覆盖范围内验证；CI 覆盖编译与 JVM 单元测试。

## v0.1.0

- 插件框架期骨架：plugin.json manifest（含 Shizuku 独立授权声明）/
  patches/index.json 补丁通道 / CI 清单门禁（validate_plugin.py，含
  shizuku 声明强制校验）全部就绪
- 技术方案定稿：Alpine + PRoot 底座 + 三条构建路径（Anpyra / 内置
  工具链 / 标准 Gradle）+ 用户自由选择交互层 + Shizuku shell 上下文
  执行，完整架构见 docs/ARCHITECTURE.md
- 插件本体按 ROADMAP.md 排期实现（APK 资产自 v0.2 发布流水线起发布）

## v0.2.0（2026-11-22）

**瘦客户端化（HOST_API v2 · 依赖 Linux 插件）—— ADR-100 D-3 / ARC-103。**

- **manifest v2 化**：`minHost` 1→2（依赖解析与能力绑定需 v2 宿主）；`minApp` 0.2.0→0.10.0；新增 `depends` 声明（`abyss-plugin-linux` · `linux-runtime-v1` · `>=0.2.0 <1.0.0` · 非可选）。
- **删除 `shizuku` 声明**：底座与 Shizuku 授权均已迁至 Linux 插件（唯一持有方）；本插件退化为「项目预检 / 三路径编排 / 产物闭环」的瘦客户端 —— CI 门禁同步反转为「出现即失败」（APP-100 FR-001 / LIN-005 FR-002）。
- **权限集**：新增 `INTERNET`（仅依赖解析请求；rootfs/工具链大下载走 Linux 插件资产通道）。
- **底座文档迁移**：`docs/ARCHITECTURE.md` 第 1 章「底座层」整体迁入 `abyss-plugin-linux/docs/ARCHITECTURE.md`（ARC-103 M-7），本仓改写为「会话消费架构」。
- **工程脚手架瘦化**：m1-scaffold 落地的底座探测三件套（`BaseProbe` / `DegradeChain` / `BaseStateStore` 及其单测）随 ADR-100 迁出 —— 逻辑承接至 `abyss-plugin-linux` 的 `:probe` 模块（ARC-103 M-2，设计署名保留）；`BuilderActivity` 改为依赖握手清单页；`PluginContract` 镜像同步 HOST_API v2。
- **CI 门禁扩展**：`validate_plugin.py` 反转 shizuku 断言 + depends 形态校验 + `minHost>=2` + 静态扫描（仓库 0 文件含 `proot`/`rootfs`/`qemu`/`ptrace`/`Shizuku`/`ILinuxRuntime` 底座实现）。

对齐规格：`ADR-100` / `ARC-103` / `APP-100` / `DC-100` / `SRS-102` / `PLAN-101 §1④`。

## v0.3.0（2026-12-06）

- 界面：插件首页改为 Material 3（Jetpack Compose），四个页签（概览 / 构建 / 日志 / 设置），覆盖未安装运行环境插件、组件安装中、就绪、构建中、成功、失败、取消等状态；支持深色模式与动态取色。
- 运行时接入：构建流程接到 Linux 运行时客户端（申请会话 → 逐阶段 exec → 收集输出 → 汇总结果），契约错误码全部映射为人话提示与建议动作；授权到期前由主壳重新签发；失败与取消如实上报。
- 构建：项目目录经存储访问框架读取并做静态预检，支持三条路径、构建类型、内存上限与详细日志；产物显示文件名、大小与 sha256，可安装或另存。
- 构建：主壳尚未发布跨进程中介契约，Android 适配层提供安装探测、启动入口与中介注入点；未接通时界面如实提示，不会把构建显示成成功。
- 工程：接入 Compose 版本目录与插件（Kotlin / AGP / Gradle 版本不变）；补 JVM 单测（错误码映射、日志缓冲、阶段编排、状态归约、构建编排、启动握手归约）。
