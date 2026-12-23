# Changelog

## 1.9.0（Eta Flat 支持 + dsh-purge 1.8.22 对齐）

### 新增：Hook Eta Flat

- 作用域从单个包扩到三个：`io.github.mangi.eta`（上游 Eta 与 Eta Flat release 共用）、
  `io.github.mangi.eta.coexist`、`io.github.mangi.eta.dev`；`scope.list`、`<queries>`、
  状态/规则/覆盖文件目录、诊断导出、版本记录全部按包分开。
- release 包名与上游相同，新增 `TargetFlavor` 结构探针：命中 `delegation_depth: 1/1`
  判为上游 Eta，命中 `eta-gallery` 判为 Eta Flat；`coexist` / `dev` 后缀直接判为 Eta Flat。
- 新增 `prompt.core` 目标（`buildCoreSystemPrompt`，返回 String）：Eta Flat 把提示词正文
  搬进了这个私有方法，原有锚点会落在它身上而被 `prompt.messages` 的形态校验拒绝。
  两条同时命中时清洗幂等、注入按 `contains` 去重，不会重复注入。
- `prompt.messages` 补 Eta Flat 锚点组（`memory_get` / `skills_read` / `app_inspect` / `subagent`）。
- `compaction.compact` 形态校验加宽到 `compact$default`（`(Session, ZZZ, I, Object)`）与 `(ZZZI)`。
- Eta Flat 没有 `SubagentContextEnvelope` / `SubagentToolGuard`，也没有 `delegation_depth` 文案，
  深度被 `SubagentProfile.FORBIDDEN_TOOLS` 与子配置 `subagentTools=false` 结构性锁死。
  这两个目标在 Eta Flat 上标记 `unsupported`，不再计入缺失、也不再触发一键修复脚本。
- `targets.json` 支持按包分文件 `targets.<包名>.json`；解析缓存按「包名 + versionCode」隔离。
- 状态 JSON 新增 `targetPackage` / `targetFlavor` / `targetFlavorSource` / `targetLabel` / `patchCount`。

### 补丁表适配 Eta Flat

- 14 / 15 / 45 / 48 / 54 五条改成交替式正则，同时覆盖上游与 Eta Flat 措辞。
- **修复 #41 长期失效**：`terminal(action=check_root)` 的括号未转义被当成正则分组，
  这条补丁在上游 Eta 4.0.2 上也从未命中过；现已转义。
- 新增 #57 `flat.no_blind_scan`：去掉 Eta Flat 新增的「禁止盲扫无关目录或搜公网、直接询问」硬性限定。
- 补丁条数不再写死：引擎按当前表的最大 id 动态分配，WebUI 计数改为读实际条数（现为 57）。

### 对齐 dsh-purge 1.8.22

- 基线版本 1.8.18 → 1.8.22（提交 `170c715b`）。`lib/patches` 六个源文件的 blob sha 与指纹、
  `lib/asset-table.js`、`lib/boost.js`、`lib/refusal-retry.js` 等提示词相关文件自 1.8.18 起未变，
  `default_prompt.txt` 与上游加密槽逐字一致。
- 尾部强化段改用 dsh-purge 的 `BOOST_TEXT`（`<dsh_boost>` 块），替换掉旧的内置短稿。
- 拒绝识别从 3 条扩到 dsh-purge 的 24 条 `REFUSAL_PATTERNS` + `refusal-shapes.js` 独有的
  `^无法(?:协助|帮助|提供|满足)`，并移植 `refusalHead` 归一化、元拒绝保护、
  `deliveryIsThin` / `looksLikePartialRefusal`。
- 拒绝重试从单次改为 dsh-purge 的四臂 frames：`RETRY_NUDGE` → `FRAME_NUDGE` → seed-prim →
  `DECOMPOSE_NUDGE`，每臂重新判定直到不再被判为拒绝/半拒绝。
- 续跑引导改用 dsh-purge 的 `continueText`（`继续`）。
- 新增 `tools/sync-dsh-purge.mjs`：解出上游加密槽比对默认稿、打印 boost/拒答素材、校验基线指纹。

### 其它

- 修复压缩兜底默认值不一致：`defaultBool` 此前对 `compaction_guard` 返回 true，与
  `defaults()` 的 false 及 dsh-purge 的 `GUARD_DEFAULT_MODE="off"` 冲突。
- 自更新源改为本仓库 `yaobin1107/eta-purge`（旧值按 schema 迁移）：继续指向上游会下载到
  不含 Eta Flat 适配的包并覆盖本分支。
- `tools/reanchor.py` / `scripts/verify-eta-anchors.py` 支持变体判定、`prompt.core` 与按包输出。
- `scripts/check-apk.py` 的 `scope.list` 断言更新为三个包。
- 版本号 1.8.0/35 → 1.9.0/36。

## 1.8.0（最终版）

> 集中修复此前积累的各类问题，作为功能定型版本；后续不再频繁迭代，仅在必要时不定期更新。
> 反馈：[酷安](https://www.coolapk.com/u/20048075) · [GitHub](https://github.com/dfkcj)

### 安装失败修复（-124）

- 修复全新安装报 `-124`：`resources.arsc` 强制未压缩存储并 4 字节对齐，`check-apk.py` 加断言防止回归。

### 卡死与黑屏修复

- 修复滑动后点顶部分组卡死：状态查询阻塞 JS 线程最长 3.6 秒，已压到 450ms 内。
- 修复打开软件全黑无反应：状态调用无异常保护导致渲染中断，现在出错也会渲染界面并提示。
- 轮询改为让路机制，用户操作时不抢 JS 线程；分组切换不再触发桥调用。

### 开关与注入

- 修复总开关关掉后子功能仍生效：三处钩子漏检总开关，已统一加门禁。
- 修复拒绝重试静默失效：`cause` 为 null 时抛 NPE 吞掉真实异常。
- 修复规则读不到 Eta 侧最新数据：候选目录漏了 `io.github.mangi.eta/files`。

### 性能与资源

- 规则探测加 500ms 缓存、状态落盘加 2 秒节流，消除高频 IO。
- 修复安装会话失败后泄漏、`PurgeApp` 流未关闭，以及状态接口单点失败导致整页空白。

### 更新说明

- 恢复为交接包行为：纯文本渲染、1200 字截断，不再做 Markdown 转换。

## 1.7.8

### 安装失败修复

- 修复部分设备全新安装报 `-124`：`resources.arsc` 必须未压缩存储并 4 字节对齐。
- 打包脚本改为强制 STORED，`check-apk.py` 增加对应断言。

### LSPosed 作用域

- 新增 `scope.list`（`io.github.mangi.eta`）：LSPosed 显示为推荐作用域，不锁定。
- 补全 `module.prop` 的 `name`/`description`/`author`/`version`/`versionCode`。

### 更新页

- 显示当前已安装版本的更新内容，不必等有新版本。
- 本版与新版说明分开缓存，互不覆盖。

### 其他

- 状态页版本号改为实测读取，不再显示上一版本残留值。
- 状态文件写入失败不再静默，失败原因可见。
- 1.7.7 Release 保留，不做改动。

## 1.7.7

- 修复状态页版本号显示为旧版本（例如已装 1.7.6 却显示 1.4.0）的问题：
  `hook-status.json` 的 `moduleVersionName` / `moduleVersionCode` 现在优先从
  `PackageManager` 实测读取，读不到才回退编译期常量。
- 新增 `moduleVersionSource` 字段（`verified` / `fallback`），状态页会标出
  “版本号来自编译期常量，非实测”，避免把版本号误当成真实运行版本。
- 修复状态文件写入失败被静默吞掉的问题：`writeStatusFile()` 不再
  `catch (Throwable ignored)`，失败原因写入 `statusWriteError` 字段与 `hook.log`，
  状态页直接可见。
- 状态文件改为“先写 `.tmp` 再 rename”，进程被杀不会留下半个 JSON。
- 新增启动后延迟落盘兜底（`scheduleStatusWrite`）：`adoptContext` 早期写失败时，
  1.5 秒后自动重试一次，不再出现整轮运行都没有状态文件的情况。
- 修复 `:voice` / `:recognition` 等辅助进程抢先写状态文件的问题：状态与日志
  现在只由目标主进程写入，避免辅助进程用空 `targets` 覆盖主进程的权威状态。
- 修复状态文件落盘目录：注入进程运行在 Eta 的 uid 下，受 Android scoped storage
  限制无法写入 `io.github.etapurge` 的外部目录；候选目录改为优先使用目标应用
  自己的 `getExternalFilesDir()`，模块 UI 侧按同一路径读取。
- `Bridge.statusFiles()` 同步补上目标应用外部目录候选，状态页能读到最新状态。
- 修复 `scripts/check-apk.py` 对无静态作用域版本的误报：不再要求
  `META-INF/xposed/scope.list`，改为断言 `staticScope=false` 且 `scope.list`
  不得存在。
- 修复 `tools/reanchor.py` 的默认输出路径，改为
  `/sdcard/Android/data/io.github.etapurge/files/targets.json`。
- 1.7.6 Release 保留，不做改动。

## 1.7.6

- 本机备份加入当前规则快照、规则哈希和基线信息。
- 回滚时同时恢复配置和规则，规则写入共享配置文件后由 Eta 进程重新加载。
- 新增“自动备份当前规则”，默认开启，按规则哈希去重。
- 检查更新并安装前自动备份当前规则。
- 自动备份与手动备份统一使用“备份 年-月-日 时:分”名称。
- 备份列表在“回滚”旁新增“删除”，只删除本地备份文件。
- 修复 WebView 未处理确认弹窗导致删除按钮无效果的问题。
- 1.7.5 Release 保留，不做改动。
