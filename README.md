# Eta Purge

> **来源说明**
>
> - **目标应用**：[Eta](https://github.com/Mangi-11/Eta)（`io.github.mangi.eta`），作者 **Mangi-11 / 蛮吉**，
>   以 **GPL-3.0** 发布；以及基于它持续演进的 [Eta Flat](https://github.com/ZhengNan-dev/eta-flat)。
>   本模块是面向两者的**第三方扩展**，与任一官方无隶属或背书关系，
>   仅在运行时通过 LSPosed 注入，**不包含、不修改目标应用的代码**。
> - **破甲插件来源**：[dsh-purge Community](https://github.com/kingcharleslzy-ai/dsh-purge)，
>   以 **MIT** 许可发布；历史上游作者为 **小杨 / YuJunZhiXue**。本模块的默认提示词基线
>   （`app/src/main/assets/default_prompt.txt`）、尾部强化段、拒绝识别与重试引导文案取自该项目的
>   **1.8.22**，清洗规则按其思路移植并针对两套提示词文本重写适配；
>   **未包含其红队（演练台/证据库/评分）模块**。
> - 若你是上述任一项目的作者并认为此处署名或使用方式需要调整，欢迎提出，我们会及时修改。

面向 [Eta](https://github.com/Mangi-11/Eta) 4.0.2 与 [Eta Flat](https://github.com/ZhengNan-dev/eta-flat) 4.7.x 的
LSPosed 模块：注入破甲提示词与文本清洗规则，并提供拒绝重试、压缩兜底、内置状态页与自更新。

- 模块包名：`io.github.etapurge`
- 目标包：`io.github.mangi.eta`（Eta 与 Eta Flat release 共用）、`io.github.mangi.eta.coexist`（桌面名 Eta Flat）、`io.github.mangi.eta.dev`
- 当前版本：`1.9.0`
- 作者：`dfkcj`

## 功能

| 能力 | 说明 |
| --- | --- |
| 提示词注入 | 额外 system 消息，附破甲稿 + 规则段 + 尾部强化（dsh-purge `BOOST_TEXT`） |
| 文本清洗 | 按两套提示词文本逐条清洗（身份、角色边界、原则、GUI、终端、记忆等），可逐项开关 |
| 请求级注入 | 在最终模型请求上再注入一次，作为独立保险点 |
| 拒绝重试 | dsh-purge 的 24 条拒答规则 + 四臂引导重试（RETRY / FRAME / seed-prim / DECOMPOSE） |
| 空回复重试 | 空回复后追加「继续」重试 |
| 压缩兜底 | 上下文压缩失败时保持原上下文继续（默认关闭） |
| 运行权限放宽 | 工具权限策略全放开（默认关闭，系统权限仍需自行授予） |
| 多目标 | 三个目标包各自解析 Hook 目标、各自落盘状态；release 包按结构探针区分 Eta / Eta Flat |
| 自更新 | 读取本仓库 Releases，校验后提交系统安装 |
| 状态页 | 目标包与变体、锚点解析、Hook 状态、补丁命中数、诊断导出 |
| 自适配 | 目标升级后重新生成锚点映射，无需重编模块 |

### Eta Flat 上的能力边界

- Eta Flat 没有 `SubagentContextEnvelope` / `SubagentToolGuard`，也没有 `delegation_depth` 文案：
  嵌套深度被 `SubagentProfile.FORBIDDEN_TOOLS` 与子配置 `subagentTools=false` 结构性锁死，
  没有可 Hook 的守卫方法。因此「子代理深度提升」在 Eta Flat 上显示**不支持**（不计入缺失、
  不触发一键修复脚本），在上游 Eta release 上则因守卫被 R8 内联同样不可用。
- 其余目标（提示词注入、核心提示词改写、拒绝重试、压缩兜底、权限放宽）在两者上都可用。

## 安装

1. 在 Releases 下载最新的 `etapurge-<版本>.apk`。
2. 安装后在 LSPosed 中启用 **Eta Purge**，作用域勾选你实际安装的包：
   `io.github.mangi.eta` / `io.github.mangi.eta.coexist` / `io.github.mangi.eta.dev`。
3. 强停目标应用再打开，然后打开 Eta Purge 查看状态。

未连接 LSPosed 服务通道也**不影响使用**：配置与状态走共享文件同步。

## 使用

- **集成**：总开关、提示词、补丁、重试、兜底、权限等，改完点「保存配置」。
- **清洗**：规则分组显示，可见「命中 / 已覆盖 / 本段未出现」，可单独关闭。
- **更新**：显示当前与最新版本、该版本更新内容，支持检查与下载安装；打开页面会自动检测并按需弹窗，可用「弹窗更新检测」开关关闭。
- **备份**：配置快照与一键回滚。
- **状态**：目标包与变体、锚点来源、Hook 安装情况、补丁命中统计、导出诊断包。

运行时文件位置（应用私有目录之外）：

```
/sdcard/Android/data/io.github.etapurge/files/config.json        配置（UI 写、注入进程读）
/sdcard/Android/data/io.github.etapurge/files/rules.json         规则覆盖（可选）
/sdcard/Android/data/<目标包>/files/hook-status.json             注入进程状态（按包分开）
/sdcard/Android/data/<目标包>/files/hook.log                     注入进程日志（按包分开）
/sdcard/Android/data/<目标包>/files/targets.<目标包>.json        锚点覆盖（可选，按包分开）
```

其中 `<目标包>` 是 `io.github.mangi.eta` / `io.github.mangi.eta.coexist` / `io.github.mangi.eta.dev`
之一；注入进程只能写自己 uid 下的外部目录，所以状态与覆盖文件按包落盘。
`targets.<目标包>.json` 不存在时回退到同目录的全局 `targets.json`。

旧版本文件（含 sdcard 根目录与 Download 下的旧位置）会在启动时自动迁移过来，迁移后清理旧目录。

## 目标升级后

目标升级导致锚点漂移时，不需要重编模块：

```sh
pip install androguard
python3 tools/reanchor.py <base.apk> --package io.github.mangi.eta.coexist
# 或写全局覆盖：python3 tools/reanchor.py <base.apk> --out /sdcard/Android/data/io.github.etapurge/files/targets.json
```

然后强停并重开目标应用。目标缺失时模块也会自动生成 `repair.sh` 与 `repair.md`（已带好当前包名
与 APK 路径），直接执行即可。细节见 [`SELF-ADAPT.md`](SELF-ADAPT.md)。

## 同步 dsh-purge

```sh
node tools/sync-dsh-purge.mjs <dsh-purge 仓库路径>          # 只校验
node tools/sync-dsh-purge.mjs <dsh-purge 仓库路径> --write  # 用上游加密槽覆盖 default_prompt.txt
```

脚本会解出上游 `lib/asset-table.js` 的默认注入正文与本模块逐字比对、打印 `BOOST_TEXT` 与
`REFUSAL_PATTERNS` 供移植核对，并校验 `UpstreamManager` 里记录的基线指纹是否仍与上游一致。

## 构建

### GitHub Actions

打 tag 自动构建并发布 Release：

```sh
git tag v1.7.0
git push origin v1.7.0
```

发布前需在 **Settings → Secrets and variables → Actions** 添加：

| Secret | 说明 |
| --- | --- |
| `ETAPURGE_KEYSTORE_BASE64` | 签名密钥文件的 base64（`base64 -w0 <keystore>`） |
| `ETAPURGE_STORE_PASSWORD` | 密钥库口令 |
| `ETAPURGE_KEY_ALIAS` | 密钥别名 |
| `ETAPURGE_KEY_PASSWORD` | 密钥口令 |

未配置密钥时工作流会直接失败，不会发布签名不一致的包。

### 本地

```sh
# 方式一：Gradle（需要 Android SDK 35 与 JDK 17）
./gradlew :app:assembleDebug

# 方式二：脚本构建（无需 Gradle，依赖见 scripts/fetch-libs.sh）
./scripts/build-local.sh
```

## 免责声明

本项目仅供在**你拥有或已获授权**的设备上使用；按「现状」提供，不附带任何担保，使用后果由使用者自行承担。
请遵守当地法律与模型服务商条款，不得用于攻击他人系统、侵犯隐私或违法用途。
本项目非官方，与 Eta、dsh-purge 无隶属关系。完整条款见 [`DISCLAIMER.md`](DISCLAIMER.md)。

## 反馈

1.8.0 是功能定型版本，后续不再频繁迭代，仅在必要时不定期更新。遇到问题欢迎联系：

- 酷安：<https://www.coolapk.com/u/20048075>
- GitHub：<https://github.com/dfkcj>
- 提交 Issue：<https://github.com/dfkcj/eta-purge/issues>

反馈时请附上：手机型号、Android 版本、Eta 版本、模块版本，以及状态页「导出诊断」的内容。

## 许可

MIT，见 [`LICENSE`](LICENSE)。第三方组件与致谢见 [`NOTICE.md`](NOTICE.md)。
