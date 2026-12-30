# 测试与诊断

本页说明如何验证 Sector Bourse 的 Rust 权威、Java 适配、UI 布局与数据链，如何读取开发日志，以及提交问题时需要哪些证据。测试以“风险相称、一次批量验证”为原则：修改期只运行受影响定向检查，完整批次或跨边界改动收口时再跑相应门禁。

## 1. 测试分层

| 层 | 主要入口 | 验证内容 | 不能证明什么 |
|---|---|---|---|
| Rust 领域与属性测试 | `cargo test --locked ...` | 订单/风险/账本/公司/市场/快照/协议确定性、溢出、幂等、损坏输入 | Starsector 真实对象、JNI 线程与游戏回调 |
| Rust 协议与 ABI | `sxb-protocol`、`sxb-abi` 测试 | FlatBuffers wire、分片重组、handle 栅栏、typed 分派、恢复与长稳 | 真实 JVM 集成与游戏 UI |
| Java 8 合同测试 | `gradlew test` | 核心 DTO、合同闭包、架构边界、元数据与本地化输入 | 实际 OpenGL 绘制与游戏运行路径 |
| Java 17 UI 框架测试 | `gradlew uiFrameworkTest` | retained 树、布局、命中、输入分发、滑杆、图表计算与表格 | 真实分辨率、DPI、字体文件和 GL 像素 |
| UI 视口结构证据 | `gradlew uiViewportEvidence` | 同一生产场景在 `1366×768`、`1920×1080`、`2560×1440` 的结构、文本与命中一致性 | 像素级 GL 截图与输入法 |
| 存档/适配隔离探针 | `gradlew saveProbeTest` | 真实适配类对 Starsector API 形状、单键 map、保存/读档边界的离线断言 | 完整 Campaign 保存流程与掉电语义 |
| JNI/性能探针 | `gradlew runNativeProbe`、`liveProtocolPerformanceProbe` | 发布 DLL 的 handle 生命周期、跨操作链、分片与延迟统计 | 游戏帧时与真实宿主回调 |
| 真实 Campaign 验收 | 可丢弃存档手动执行 | 时间加速、暂停、GL/字体/IME、订单点击、跨日、保存/重读、长期运行 | 无 |

### 1.1 离线检查的共同限制

- 自动化流程不会启动游戏、操控游戏或修改正式存档。
- `uiViewportEvidence` 使用真实文本度量与生产共享 retained 场景，但不是 OpenGL 像素截图；真实 GL、DPI、字体文件和输入法仍需实机确认。
- `saveProbeTest` 只在提供 Starsector API JAR 时运行；没有 API 的离线构建会保留该任务的条件语义，不能把跳过当成通过。
- 预览、单元测试、静态检查或编译成功都不能替代真实 Campaign 证据；测试阶段尤应区分“离线通过”和“游戏内已验证”。

## 2. 定向验证命令

以下命令以 `sector_bourse` 目录为当前目录，把 `<Starsector 目录>` 替换成本机安装路径。

### 2.1 文档与仓库卫生

```powershell
git diff --check
.\gradlew.bat auditDocs auditRepositoryHygiene --no-daemon
```

只改 Markdown 时不需要触发 Rust/Java 构建；同时应检查相对链接与图片目标存在。

### 2.2 Rust 定向测试

```powershell
Push-Location rust

# 市场价格波形的周期收益与权益流动性策略
cargo test --locked -p sxb-application market_period_return
cargo test --locked -p sxb-application equity_market_liquidity_policy

# 公司财务与月度分红
cargo test --locked -p sxb-application company_financial_projection
cargo test --locked -p sxb-application monthly_dividend_income_projection

# 公司生命周期与玩家公司上市/退市
cargo test --locked -p sxb-corporate --lib player_owned_company_lists_and_delists_like_npc
cargo test --locked -p sxb-application --lib economy_

# 快照、协议与恢复
cargo test --locked -p sxb-snapshot-vnext
cargo test --locked -p sxb-protocol

Pop-Location
```

跨多个 crate 的契约或持久化改动，改完整个批次后再运行：

```powershell
.\gradlew.bat rustCheck -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar --no-daemon
```

### 2.3 Java、UI 与存档探针

```powershell
.\gradlew.bat test --tests "org.sectorbourse.integration.GameEntryContractTest" `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar --no-daemon

.\gradlew.bat uiFrameworkTest uiViewportEvidence --no-daemon

.\gradlew.bat saveProbeTest `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar --no-daemon

.\gradlew.bat validateLocalization spotlessCheck --no-daemon
```

本地化改动至少运行 `validateLocalization`；改变入口 CSV 或生成 DTO 时再运行 `GameEntryContractTest`。改变协议 schema 时，先运行 `protocol/generate.ps1 -Check`，再执行 Rust/Java 两侧定向测试。

## 3. 运行时诊断

### 3.1 配置开关

LunaLib 中以下开关职责分离：

| 配置 | 作用 |
|---|---|
| `display.developerMode` | 打开开发者日志、更完整异常堆栈与诊断工作区信息；不改变交易规则 |
| `display.uiLoggingEnabled` | 控制普通诊断日志；默认开启 |
| `display.uiLoggingDetailed` | 增加高开销的详细 UI 诊断；排查完成后应关闭 |
| `display.marketDatasetRecordingEnabled` | 独立控制训练数据集录制，不等同于开发者模式；成功保存后写入当前战役的 `sector_bourse_training/<scopeId>/` 共享归档 |

### 3.2 关键日志码

日志统一以 `SXB-` 稳定码标识来源，常见排查入口：

- `SXB-DEV-DAY-SLOW`：市场时钟/日开/公司日耗时；上下文中包含 `economyUs`、`projectionUs`、`planUs`、`signalsUs`、`markets` 等阶段拆分；
- `SXB-DEV-STAGE-SLOW`：运行时阶段耗时；
- `SXB-DEV-PERSISTENCE`、`SXB-SAVE-*`：保存绑定、导出、恢复和失败确认；
- `SXB-DEV-DATASET`：开发者模式数据集录制状态，日志路径应位于当前存档槽而非 `saves/common`；
- `SXB-UI-WARN`、`SXB-UI-RUNTIME-READ`、`SXB-UI-CHAIN-MISMATCH`：UI 读取、数据链或刷新失败；
- `SXB-HANDLE-*`、`SXB-LIVE-*`：旧句柄、线程、generation/sequence 或运行时命令错误；
- `SXB-DIAG-*`：诊断事件捕获、落盘和导出失败。

错误响应同时包含面向玩家的 `playerMessageKey` 与面向开发者的稳定原因码；排错时记录完整故障链，不要只截取“失败”两个字。

### 3.3 只读运行时探针与离线回放

`tools/probe-runtime.ps1` 只读取日志、`saves/common/sector_bourse/diagnostics` 和只读遥测，不启动或操控游戏，也不写正式存档。它默认只分析最近一次启动对应的日志片段，汇总 `[SXB][DIAG]`、SXB 警告、通用致命异常、保存诊断、慢日/慢阶段样本、`latest-runtime-metrics.json` 指标、incident 索引与 `flight.sxb` 校验状态；通过 `-Json` 可输出机器可读结果。

```powershell
# 游戏运行中或关闭后都可执行；仅读当前日志与诊断目录
.\tools\probe-runtime.ps1 -GameRoot <Starsector 目录> -Offline

# 把超过阈值的性能指标也视为失败，适合发布前长时间运行检查
.\tools\probe-runtime.ps1 -GameRoot <Starsector 目录> -Offline -Strict

# 不依赖游戏和本机存档：用临时合成日志、指标和损坏索引运行离线自检
.\tools\probe-runtime.ps1 -SelfTest
```

探针把已知启动过渡态（`GAME_LOAD` 尚未绑定、基金延迟初始化、目录策略拒绝）从错误中分离出来；`-IncludeHostErrors` 可额外列出其他 Mod 的宿主 `ERROR` 行用于对照，但默认不把第三方加载器噪声当作本模组失败。默认仅在存在错误级问题时返回非零；`-Strict` 同时把性能或损坏警告提升为失败。`gradlew probeRuntimeSelfTest` 运行同一离线自检，`gradlew check` 已包含该门禁。

### 3.4 玩家问题报告的最小材料

1. Starsector 版本、Sector Bourse 版本、语言与安装的 Mod 列表；
2. 是否新开 Campaign、是否从旧档读入、是否开启时间加速/加速 Mod；
3. 可复现步骤与截图，尤其注明是点击无响应、数据错误还是页面未切换；
4. `starsector.log` 中相关时间段的 `[SXB]`、`SXB-` 行及首次异常堆栈；
5. 若问题与存档相关，提供可丢弃存档或脱敏后的关键状态，不要提交唯一正式存档；
6. 过日卡顿时分别记录“跨日耗时”和“静止页面 FPS”，两者不是同一个指标。

## 4. 真实 Campaign 验收重点

离线测试通过后，最终仍需在可丢弃的真实 Campaign 中确认：

- 快捷栏入口、各工作区切换、按钮/滑杆/筛选/输入框命中与实际动作一致；
- 行情、订单、成交、账户、公司、图表、诊断读取同一已提交观察，页面切换不残留上一标的；
- 日 K 密度、影线/实体、周期切换、周期涨跌与缩放平移符合已提交历史；
- 下单预览、最大可买、“全部”、杠杆步进、自动分批、撤单、强平与账户变化闭合；
- 玩家与 NPC 公司自然上市/退市、玩家不自动持股、月报自动分红与重复读档幂等；
- 原版暂停、Shift 时间加速和第三方时间加速 Mod 不破坏市场结算、交易 UI 或保存；
- 连续过日、跨月报、保存/读档、进出战斗和后台最小化的帧率与耗时稳定。

发现无法在离线测试重现的问题时，应同时补充最小离线夹具或明确的实机验收记录，避免下次只能靠玩家再次偶遇。
