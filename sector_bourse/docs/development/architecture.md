# 系统架构与边界

## 1. 总体分层

Sector Bourse 采用“Rust 单权威 + Java 薄宿主适配 + 共享 UI 框架”的结构：

```mermaid
flowchart TB
    subgraph Game[Starsector 运行时]
        API[Campaign / Economy / UI API]
        Dialog[交易终端对话框]
    end
    subgraph Adapter[Java 17 适配层]
        Obs[经济观察器<br/>冻结不可变宿主观察]
        Bridge[Typed JNI / FlatBuffers 传输]
        UI[Retained UI 树与 Java2D/GL 绘制]
        Save[Campaign 保存/读取钩子]
    end
    subgraph Core[Rust 权威核心]
        App[sxb-application<br/>用例与事务协调]
        Domain[sxb-market / corporate / orders / risk / short / ledger ...]
        Protocol[sxb-protocol / sxb-abi<br/>生成协议与宿主操作]
        Snapshot[sxb-snapshot-vnext / legacy-import]
    end
    API --> Obs --> Bridge --> App
    Dialog --> UI
    UI --> Bridge
    App --> Domain
    App --> Snapshot
    Save --> Bridge
    Bridge --> Protocol
```

### Rust crate 职责

| Crate | 职责 |
|---|---|
| `sxb-types` / `sxb-math` | 价格、数量、比率、资金、定点与整数数学基础类型 |
| `sxb-canonical` | 规范编码、稳定排序、哈希与版本化二进制快照封装 |
| `sxb-ledger` | 复式账本、账户投影、交易不可变与幂等业务键 |
| `sxb-orders` / `sxb-positions` | 订单状态机、成交、持仓批次、预占与恢复 |
| `sxb-risk` / `sxb-short` | 保证金风险、强平计划、做空借券池、借券费与 BUY_IN |
| `sxb-market` | 市场时钟、价格路径、报价、流动性、冲击与交易日推进 |
| `sxb-corporate` | 公司目录、生命周期状态机、公司行动、估值与财务证据 |
| `sxb-application` | 用例编排、经济观察、公司日装配、日终、参与者与风险协调 |
| `sxb-abi` | 宿主可调用的有状态 handle 与生成 typed 操作分派 |
| `sxb-protocol` | FlatBuffers schema 与生成绑定；协议生成/校验入口 |
| `sxb-snapshot-vnext` | 生产单键快照 envelope、规范哈希、分块存储工具与崩溃恢复契约 |
| `sxb-legacy-snapshot-import` / `sxb-legacy-import` | 隔离的旧数据预检、解析、映射与迁移回归；不进入隐式读档降级链 |
| `sxb-sim` / fuzz | 千日/多代仿真、编解码器与不变量回归工具 |

### Java 侧职责

- `src/main/java/.../contracts`：公共合同与生成 DTO 适配，不持有业务权威。
- `src/starsectorAdapter/java/.../observation`：从游戏 API 读取不可变观察，按顺序提交给 Rust。
- `src/starsectorAdapter/java/.../nativebridge`：typed 调用、句柄生命周期、结果映射与失败闭环。
- `src/starsectorAdapter/java/.../ui`：会话状态机、presenter/layout、retained 控件树与输入分发。
- `src/starsectorAdapter/java/.../ability`：快捷栏技能，打开交易终端。
- `src/starsectorAdapter/java/.../persistence`：Campaign 保存/读档钩子与单键快照存储。

## 2. 一次日切的端到端流程

1. **主线程分帧捕获**：`StarsectorEconomyObserver` 以每帧小预算扫描可见市场的行业、商品、条件、收入、维护与稳定度，只冻结不可变原始事实，不持有 `MarketAPI`/`Industry`/`CommodityOnMarketAPI` 活对象；若跨帧期间游戏日或市场 tick 改变，本次采集丢弃重来。
2. **主线程冻结输入**：跨日计划所需的 canonical 公司目录、Rust committed 公司日上下文、移动经营增量、市场 carry 与公开事件值快照在主线程一次冻结；公开事件 ABI132 写入先完成，再读取最终 sequence fence。
3. **受控 worker 计算**：无状态 Rust ABI138/A126/A139 的条件投影、市场分类、公司日装配、公开信号与参与者计划在单 worker 上执行。worker 不读取游戏 API；只有拿到 owner 签发的一次性租约时才临时使用同一 live handle。
4. **原子提交**：ABI117 `ADVANCE_MARKET_SESSION` 在一个 Rust handle 事务中推进市场、公司、账户、基金/分红侧域与回执；任何失败不发布候选状态。租约外跨线程调用仍被 Rust owner 校验拒绝。
5. **主线程归并**：worker 完成后，任一撞上 pending 的主线程入口先阻塞到 observation 原子发布，并同步执行基金 NAV、商品日终、失败锁与训练通知等归并回调；随后原入口才继续，外部看不到半闭合状态。
6. **只读投影**：UI、图表、订单票据、账户页与诊断页从同一已提交快照读取，Java 不重算业务结果。

### 宿主 API 查证原则

涉及游戏接口的改动必须先核对本机 `starfarer.api.jar`、实际字节码、调用链、线程与生命周期；静态无法证明的运行时现象必须落到可丢弃存档实机验证，不凭记忆猜签名或伪造降级行为。

## 3. 事务与失败语义

- **Preview**：只验证并返回原因，不写入预占或账本。
- **Submit**：在同一 generation/day/tick 栅栏上检查预览依据后提交；订单、预占、成交、持仓、现金与风险同事务变化。
- **幂等**：命令带客户端幂等键；Rust 以业务键拒绝重复应用，恢复/重放返回已有结果。
- **领域拒绝**：如现金不足、保证金不足、停牌/退市、价格条件不满足，只拒绝该请求，不关闭 authority。
- **致命故障**：协议/传输/句柄/恢复/事务原子性失败使 authority 进入不可用或恢复只读状态，UI 保留最后可读视图并禁止写入。
- **无半提交**：事务先构造候选，校验通过后替换 committed owner；失败丢弃候选。

## 4. 线程与生命周期

- 游戏观察、UI 输入/绘制、保存/读档全部限定在 Campaign 主线程，跨线程不持有 `MarketAPI`/`SectorAPI` 等活对象。
- JNI handle 由 Java 会话持有，明确 open/close；关闭或恢复失败后不可继续使用旧句柄。
- 宿主观察到 Rust 的对象必须是不可变快照；Rust 返回的 DTO 不反向引用游戏对象。
- 所有游戏对象读取、UI 输入/绘制、保存/读档和 post-commit 发布都在主线程；唯一市场推进 worker 只处理不可变值快照，并在 Java pending 栅栏与 Rust 一次性租约双重约束下提交 ABI117，绝不跨线程持有游戏对象。
- 没有捕获感知来源、恢复引导或显式 UI 同步对齐仍走 owner 线程同步推进；异步路径是同一业务链路的批次调度优化，不额外维护第二份市场状态。

## 5. 共享 Retained UI 与渲染一致性

交易终端由共享的 retained UI 树驱动，而不是在每次输入后重建一套临时绘制逻辑：

- `UiRoot` 保存当前场景的根节点、焦点、捕获指针与子树；`UiNode`/内容对象负责布局、绘制、命中和状态绑定；
- 布局阶段根据视口和文本度量生成稳定矩形与命中区域，绘制阶段只消费同一份布局结果；预览与 Starsector 实机绘图共享布局和内容模型；
- 界面状态变化先更新 view model 和已提交观察，再按无效化边界重绘受影响区域；不会在绘制回调里重新计算价格、保证金、分红或公司财务；
- 输入分发使用同一套按钮/列表/滑杆/表格命中树，避免实机命中区与视觉区域分离；
- `uiViewportEvidence` 在 `1366×768`、`1920×1080`、`2560×1440` 上布局同一生产场景并导出结构、文本与命中证据；真实 OpenGL、DPI、字体文件和输入法仍属于真实游戏验收项。
- 新页面、组件、主题色调、静态本地化键、生产根节点和预览场景都由目录扫描或共享注册表自动纳入门禁；具体契约见 [UI 扩展与数据链接入](ui-extension-contract.md)。

## 6. 性能与长期运行约束

- 视图层可以有分页/渲染上限（避免一帧绘制无限行），但业务状态、订单账本、公司历史、时间序列和保存域不设会随游玩时间必然溢出的硬上限。
- 大块历史使用共享存储/按需编码：例如公司历史分块共享、市场回执结果快照使用 `Arc` 共享；市场日内历史把已完成交易日冻结到 `Arc` 反向链，只让最新一天保留可变尾部。账户账本、持仓和订单 owner 同样通过 `Arc` 写时复制，跨日只读候选共享全部历史，完整账本/持仓哈希只在对应 owner 真正变化时刷新并缓存。克隆候选或只读推进不会随游戏天数复制整段历史或重复计算历史哈希；读档与快照仍按原顺序构造完整二进制。
- 真正写入订单或账本交易时，仍按冻结规范格式重建该 owner 的完整快照/哈希，以保证旧档、重放和跨语言摘要合同不变；不能用局部摘要替代完整规范哈希。
- 热路径避免重复投影、重复扫描与重复哈希；运行中候选校验复用已提交回执合法性，完整校验保留给读档/恢复边界。
- 按需 ABI 读取路径使用 `LiveMarketStateV1::validate_for_read`，只重算组合市场哈希并核对最新结构闭合（价格路径、历史尾、回执水位和官方收盘边界）；完整 `validate` 继续用于解码、读档、恢复和外部发布边界，不能用读路径校验替代持久化验证。
- 日切观察作用域同时复用同一次宿主经济读取、统一分类结果及其 typed wire 编码；作用域结束立即释放引用，不能跨日或跨线程复用。
- 跨日宿主扫描按市场边界分帧（当前单帧预算 5ms），避免把数十毫秒经济读取、Rust 投影与 ABI117 提交压在同一帧；分帧只拆分调度，不删减任何市场、工业、商品、条件或违例品合法性事实。
- 商品、行业、条件定义对象的名称、来源与标签按对象身份在单个战役观察器内缓存；库存、价格、收入、停产、条件实例与市场关系每天重新读取，缓存随会话释放，不跨存档或线程共享。
- 市场推进 worker 由会话独占单线程 executor 串行化；关闭、保存、交易命令或 UI 读取撞上 pending 时都先完成同一归并回调，禁止出现“Rust 已换日但基金/商品后置未完成”的窗口。
- 运行时组合哈希直接从各 owner 的状态哈希与当前索引派生，不复制完整账户快照；该热路径结果必须与 `capture_snapshot().state_hash()` 逐字节一致，并由快照往返回归锁定。
- 公司日域缓存已确认的生命周期/组合哈希；任何可变生命周期入口必须先使缓存失效。市场回执更新后只刷新一次完整市场哈希，结构校验不重复重算同一哈希。
- 运行时舷窗面板使用单条闭合三角带与固定顶点缓冲挖出圆角开口，不依赖多块条带或三角扇补片；几何单元测试覆盖闭合与边界，真实 OpenGL 仍由实机验收。
- 任何性能优化都不能破坏确定性、幂等或失败恢复语义；修改性能路径必须运行对应快照/重放回归。

## 7. 相关源码

- [Starsector 适配器目录](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector)
- [共享 UI 框架](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework)
- [Rust application](../../rust/crates/sxb-application/src)
- [Rust ABI](../../rust/crates/sxb-abi/src)
- [快照 vNext](../../rust/crates/sxb-snapshot-vnext/src)
- [协议 schema](../../protocol/sxb_protocol.fbs)
- [协议生成脚本](../../protocol/generate.ps1)
