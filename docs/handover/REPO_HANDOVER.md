# REPO_HANDOVER · abyss-plugin-app-builder（应用构建器插件交接档案）

> 建档：2026-12-29（主仓工程档案批次，联动 [主仓 PR #404](https://github.com/abyss-tool/Abyss-Tools/pull/404)，已合并至主仓 main `f59d2355`）｜ 快照：main `1f8350b`（2026-12-28）

> 生效条件：本档案随本仓归档 PR 合并进入 main；合并前仅存在于 PR 分支 `docs/project-process-archive`。

## 1. 仓库定位

旗舰引擎级插件：**手机端 APK 构建**——Alpine + PRoot 底座（依赖 linux 插件运行环境）· 三条构建路径（Anpyra / 内置工具链 / 标准 Gradle）· 用户自由选择 · 独立 Shizuku 授权。

## 2. 当前状态（2026-12-29 实测）

| 项 | 值 |
|---|---|
| 默认分支 | main；开放 PR 0 |
| 最新批次 | appearance-follow（PR #14）+ local-pipeline（PR #13，2026-12-27） |
| 结构 | docs/ARCHITECTURE.md（本仓架构权威）· app / pipeline / precheck / runtime-android / runtime-client / templates / patches / tools |

## 3. 本仓材料与流程入口

- 架构：`docs/ARCHITECTURE.md`；
- 构建模板：`templates/`；预检：`precheck/`；
- 运行时依赖：abyss-plugin-linux 的 linux-runtime 能力（跨插件依赖，版本门禁见插件中心 FIND-06 方向）。

## 4. 开放事项

无本仓待决事项。

## 5. 与主仓档案体系的联动

同上：总索引在主仓；本仓只存本仓材料。

## 6. 变更记录

| 版本 | 日期 | 说明 |
|---|---|---|
| 0.1 | 2026-12-29 | 首版（主仓档案批次联动建档）。 |
| 0.2 | 2026-12-29 | 独立审查修正：主仓 PR 改为 Markdown 链接并标注合并状态；补生效条件。 |
