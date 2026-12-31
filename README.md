<div align="center">

# 🏗 应用构建器

### 手机端 APK 构建 —— 三条构建路径 · 用户自由选择 · 依赖 Linux 插件运行环境

[![Plugin CI](https://github.com/abyss-tool/abyss-plugin-app-builder/actions/workflows/plugin-ci.yml/badge.svg?branch=main)](https://github.com/abyss-tool/abyss-plugin-app-builder/actions/workflows/plugin-ci.yml)
![Version](https://img.shields.io/badge/version-0.6.0-7EC8FF)
![Category](https://img.shields.io/badge/分类-开发与构建-4FD8EB)
![Status](https://img.shields.io/badge/状态-框架预览-1A222D)

</div>

---

> 深渊工具（[abyss-tool/Abyss-Tools](https://github.com/abyss-tool/Abyss-Tools)）的**旗舰大插件** —— 在手机上把项目源码构建成 APK。**v0.2.0 起为瘦客户端**：Linux 运行环境由 [abyss-plugin-linux](https://github.com/abyss-tool/abyss-plugin-linux) 统一提供（PRoot 用户态 / QEMU 完整系统双执行域 + Shizuku 唯一授权），本插件只负责「项目预检 / 三路径编排 / 产物闭环」，经宿主中介依赖（永不直连）。完整技术方案见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 为什么是插件？

构建器是深渊工具里**最重**的编排能力：三条构建路径、产物签名与安装闭环，运行独立的构建编排进程 —— 主壳保持轻量，构建器独立演进、独立补丁。运行环境（rootfs / 工具链 / 引擎）不在本插件，而在 Linux 插件（ADR-100：底座唯一持有方），主壳以 HOST_API v2 的 PluginBroker 做依赖中介。

## 插件信息

| 字段 | 值 |
| --- | --- |
| 插件 ID | `abyss-plugin-app-builder` |
| 分类 | 开发与构建（dev） |
| 版本 | v0.6.0（本地流水线 · 经主壳中介接通运行时会话 · 声明 `TASK_STEP` 扩展点） |
| 最低宿主 | App v0.10.0 / HOST_API v2 |
| 依赖 | [abyss-plugin-linux](https://github.com/abyss-tool/abyss-plugin-linux) `linux-runtime-v1 >=0.2.0 <1.0.0`（非可选） |
| 仓库 | [abyss-tool/abyss-plugin-app-builder](https://github.com/abyss-tool/abyss-plugin-app-builder) |
| 补丁通道 | [`patches/index.json`](patches/index.json) |

## 界面与运行时接入（v0.3.0）

插件首页基于 Jetpack Compose 与 Material 3，分为五个页签（概览 / 项目 / 构建 / 工具链 / 日志）：

- **概览**：运行环境状态主卡、握手清单（依赖解析 / 授权引导 / 资产就绪 / 会话开启）、快捷入口、最近一次构建。
- **构建**：「配置」页选择项目目录（系统目录选择器 + 静态预检）、三条路径、构建类型、内存上限与详细日志；「进度与结果」页按阶段显示进度与实时日志，可取消，结束后给出成功 / 失败 / 取消结果。
- **日志**：按输出 / 错误 / 系统事件与阶段筛选，可导出。
- **设置**：动态取色、失败后跳转日志、日志容量。

界面随运行环境状态流转：未安装「Linux 运行环境」时引导去插件中心；组件安装中显示不定进度与说明（运行环境只提供「是否就绪」，没有百分比）；就绪后可选择项目并发起构建；构建中显示分阶段进度；成功时给出产物文件名、大小与 sha256 并提供安装入口；失败时按错误码给出人话提示和对应的重试 / 修复按钮，错误码原文只进日志与诊断信息。深色模式跟随系统，Android 12 及以上默认使用动态取色。

构建流程接入 Linux 运行时：**申请会话 → 写入项目归档 → 逐阶段 exec（argv 数组）→ 收集输出 → 读取产物并校验 → 汇总结果**。一个构建对应一次会话；授权到期前由主壳重新签发；阶段以退出码 0 为成功，任何失败都会如实上报。构建器不直接连接 Linux 插件，而是通过主壳中介（`RuntimeBrokerPort` 的 `snapshot` / `openSession` / `renewGrant`，以及会话端口的 `exec` / `writeFile` / `readFile` / `close`）。主壳尚未发布跨进程中介契约时，界面会如实显示「主壳尚未提供运行时会话中介」，不会把构建显示成成功。

## 权限需求

- `REQUEST_INSTALL_PACKAGES`（构建产物直接安装；未授权时引导到系统设置开启「安装未知来源应用」）
- `INTERNET`（仅依赖解析请求；rootfs/工具链大下载走 Linux 插件资产通道）
- `FOREGROUND_SERVICE` / `WAKE_LOCK`：已声明，**前台保活尚未实现** —— 长时间构建期间切后台仍可能被系统回收（路线图项）。

## 已知边界（如实声明）

- 构建器**不做签名**：Gradle 未配置 `signingConfig` 时 release 变体产出 `*-unsigned.apk`，界面会标注「未签名」并禁用安装；Debug 变体由 AGP 用调试密钥签名，可直接安装。
- 路径二（aapt2 + 固定壳 DEX）所需的 ARM64 aapt2、`android.jar` 与壳 DEX 尚未随插件提供，当前请使用 Gradle 路径。

## Shizuku 授权（v0.2.0 起已收敛）

**本插件不再持有 Shizuku 授权** —— 运行环境引擎迁至 Linux 插件后，授权收敛为 Linux 插件**单独一次**（per-app，全生态唯一持有方）。用户装完三个 APK 只需一次授权动作：在 Shizuku 内为「Linux 运行环境」授权。本插件启动握手时读取 Linux 插件的 `RuntimeInfo.shizukuState`，未授权则给出一键引导（APP-100 四类失败引导之一）。

## 三条构建路径（用户自由选择）

```
Linux 运行环境（abyss-plugin-linux · PRoot 用户态 / QEMU 完整系统）
├── 路径一：Anpyra 纯 Python 构建（轻量项目）
├── 路径二：aapt2 + 固定壳 DEX（资源 / HTML 打包）
└── 路径三：标准 Gradle 构建（复杂标准项目，ARM64 工具链）
```

导入项目后**静态预检只提示、不拦截**：每条路径给出推荐理由与风险提示，最终由用户三选一；构建失败可低成本切换路径再试（不清产物、不重导项目）。详见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 本地流水线（v0.6.0 · 纯本地 CI，不依赖 GitHub Actions）

经典三路径是一条固定的阶段序列；「流水线」把它升级为**可组合、可缓存、可单步重跑**的本地构建器
（构建页 →「流水线」子页）。设计目标是在手机上把构建回路缩到最短：**输入没变就跳过、失败就只重跑失败的那一步、
产物带内容指纹**。

```
模板 / builder.pipeline.json ──▶ 步骤协议 StepSpec ──▶ DAG 规划（层级 · 稳定拓扑序）
                                                              │
      ┌───────────────────────────────────────────────────────┘
      ▼
 回灌缓存 → 逐步：输入指纹 → 命中？放回输出 : 执行（重试 / 超时）→ 存入缓存 → 回取产物 → 导出缓存
```

- **步骤协议**：每个步骤声明 `argv`（命令数组）/ `cwd` / `env` / `inputs`·`exclude`·`outputs`（工作区相对的路径模式，`*` 跨目录匹配）/
  `needs`（依赖）/ `cache` / `timeout` / `retries` / `if` / `continueOnError`；执行器只认这份契约。
- **DAG 规划**：校验重复 id、缺失依赖、成环、非法路径模式；按「声明顺序最前且依赖已完成」给出稳定的执行顺序，并标出层级
  （同层步骤互不依赖）。运行时会话内 `exec` 是串行的，所以同层步骤仍按顺序执行；层级信息供支持并行的执行器使用。
- **内容寻址缓存**：缓存键 = sha256(盐 ‖ 步骤定义指纹 ‖ 输入文件内容摘要)，盐里带插件版本与工具链版本。
  会话关闭会清理工作区，所以缓存在运行结束时打包存进应用私有目录，下次运行先回灌；条目按内容寻址，旧缓存最多未命中，
  不会给出错误产物。缓存相关的任何失败都只降级为「未命中 + 提示」。
- **内置模板（开箱即用）**：`Gradle · 调试包`、`Gradle · 发布包`、`Gradle · 构建并检查`（追加单元测试与 Lint）、
  `aapt2 + 固定壳`、`Anpyra 纯 Python`。模板只组合内置步骤组（`std/import`、`std/gradle-env`、`std/gradle-assemble`、
  `std/gradle-check`、`std/aapt2`、`std/anpyra`、`std/verify`），命令与经典三路径同源。
- **模块化工作流**：在项目根目录放一份 `builder.pipeline.json`（schema `abyss-builder-pipeline-v1`）即可被识别：
  `includes` 引用内置步骤组，`steps` 里同 id 的步骤整体覆盖内置步骤。内置模板可一键导出成同格式文件再修改。示例：

  ```json
  {
    "schema": "abyss-builder-pipeline-v1",
    "id": "my-app",
    "title": "我的应用",
    "includes": ["std/import", "std/gradle-env", "std/verify"],
    "artifact": "project/*build/outputs/apk/debug/*.apk",
    "steps": [
      {
        "id": "assemble", "title": "编译", "argv": ["gradle", "--no-daemon", "--console=plain", "assembleDebug"],
        "cwd": "project", "needs": ["import"],
        "inputs": ["project/**"], "exclude": ["project/**/build/**", "project/.gradle/**"],
        "outputs": ["project/*build/outputs/apk/debug/*.apk"]
      }
    ]
  }
  ```

- **失败可调试**：报告保留每步的退出码、尝试次数、耗时与人话提示；失败后可「重试（增量）」（成功的步骤命中缓存）或
  「仅重跑失败步骤」（它依赖的步骤能从缓存放回就放回、否则照常执行），并可复制失败步骤的完整命令到终端排查。

> 流水线文件就是代码：`argv` 会在运行环境里执行，只放你信任的项目；密钥不要写进 `env`。
> 未实现：监听文件变更自动重建（SAF 目录没有变更通知，且会话只有一条串行命令通道）。

## 扩展点（Abyss Substratum M0 · v0.4.1 起）

本插件在 `plugin.json` 里把构建流程登记为 4 个 `TASK_STEP` 扩展点（契约 `abyss-extension-v1`，
落在无界面的 `service` 槽位；所需能力 `linux-runtime-v1`，所需特性 `EXEC` / `FILE_IO`）：

| 扩展点 id | 提供的步骤 |
| --- | --- |
| `abyss-plugin-app-builder.step.anpyra` | 路径一：Anpyra 纯 Python 构建 |
| `abyss-plugin-app-builder.step.aapt2-shell` | 路径二：aapt2 + 固定壳 DEX |
| `abyss-plugin-app-builder.step.gradle` | 路径三：标准 Gradle 构建 |
| `abyss-plugin-app-builder.step.verify` | 产物读取与校验 |

声明经插件中心索引签名下发，宿主据此把这些步骤纳入跨插件的蓝图编排（`N-SUB-001` FR-007，
编排界面属后续里程碑）。**声明即契约登记，不代表三条路径已端到端跑通**：能否构建取决于
Linux 运行环境是否装好对应工具链资产。清单形态由 `tools/extension_point_lint.py` 在 CI 守护。

## 安装

经深渊工具主壳「导航 → 开发与构建 → 应用构建器」进入。**需先安装 Linux 运行环境插件**：依赖解析未满足时宿主展示「一键一并安装」（拓扑序 `[abyss-plugin-linux → abyss-plugin-app-builder]`），随后引导为 Linux 插件授权一次并下载运行环境资产。**APK 资产自发布流水线起上架**。

## 补丁更新

- 通道：本仓库 `patches/index.json`（abyss-plugin-patches-v1）
- 引擎：主壳 `abyss-patch-v1` 数据补丁（下载 → SHA-256 → 备份 → 应用 → 失败回滚）
- 插件详情页实时展示补丁时间线

## 路线图

- [ ] v0.2 底座拉起：Alpine rootfs + PRoot 可用性探测（Shizuku 优先，纯 PRoot 降级）
- [ ] v0.3 路径一：Anpyra 纯 Python 构建（轻量项目）
- [ ] v0.4 路径二：内置工具链 aapt2 + 固定壳 DEX（资源 / HTML 打包）
- [ ] v0.5 路径三：标准 Gradle 构建（ARM64 工具链 + 资源约束）
- [ ] v0.6 三选一交互层：预检提示 / 推荐标记 / 失败切换 / 底座隔离
- [x] v0.6 本地流水线：步骤协议 / DAG 规划 / 内容寻址缓存 / 内置模板 / `builder.pipeline.json`

## 许可

Ultra-Guru 受限使用许可协议（UGRL v1.0），见 [LICENSE](LICENSE)。
