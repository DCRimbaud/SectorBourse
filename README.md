<p align="center">
  <img src="sector_bourse/mod/sector_bourse/graphics/icons/abilities/sector_bourse_trading_512.png" width="156" alt="Sector Bourse / 星区交易所图标">
</p>

<h1 align="center">Sector Bourse · 星区交易所</h1>

<p align="center"><strong>把远行星号的真实经济，变成一套能研究、能交易、会波动的股票市场。</strong></p>

<p align="center">
  <img alt="Starsector 0.98a-RC8" src="https://img.shields.io/badge/Starsector-0.98a--RC8-5b7cfa?style=flat-square">
  <img alt="Pre-release" src="https://img.shields.io/badge/status-pre--release-d97706?style=flat-square">
  <img alt="Language 中文 / English" src="https://img.shields.io/badge/language-简体中文%20%2F%20English-0f766e?style=flat-square">
  <img alt="Core Rust" src="https://img.shields.io/badge/core-Rust%20%2B%20Java%20Adapter-b7410e?style=flat-square">
</p>

---

## 这是什么

**Sector Bourse / 星区交易所** 是面向 Starsector `0.98a-RC8` 的股票交易 Mod。它不添加新的舰船、武器或势力，而是读取原版与已启用 Mod 的市场、行业、商品和经营数据，生成一套由经济基本面驱动的公司、股票、订单、持仓、保证金与风险系统。

股票价格不是随机数，也不是玩家成交直接画出来的线：公司经营决定基本面参考价，日线模型、参与者资金、市场情绪与公开资讯共同形成每日报价；玩家订单在统一的每日流动性池中成交，并对价格产生可计算的冲击。

> 当前为 **Pre-release 测试版本**。股票-only 1.0 的完整实机验收仍在进行中；请优先使用可丢弃存档测试，不要将测试版用于唯一正式存档。

## 测试阶段说明

本仓库当前发布的是 `0.9.x-preview` 测试线，不是正式 1.0。README 中列出的功能只代表当前测试版已经实现并接入的部分，不代表正式版范围已经收口：

- 正式 1.0 所需的真实 Campaign 长期数据闭环、五域校准、模型冻结与完整实机验收尚未完成；
- 保证金融资利息尚未接入生产计提与扣款，账本中只有相关科目和文案预留；
- 市场模型参数、公司估值、资讯权重、界面布局和预发布存档格式仍可能在测试线内调整；
- 独立手动 IPO、股东经营控制、期货、正式指数交易和基金不在当前股票-only 1.0 交付范围内；指数预计在 `2.0` 加入，基金不在制作计划。

### 版本路线

| 版本 | 定位 | 状态 |
|---|---|---|
| `0.9.x-preview` | 股票交易测试线，收敛完整性与稳定性 | 当前版本 |
| `1.0` | 股票-only 功能与验收闭环 | 计划目标，尚未达到 |
| `1.1` 起 | 引入交易总监 | 计划目标，尚未实现 |
| `1.1–1.5` | 逐步完成交易总监，争取在 `1.5` 左右收口 | 计划目标，具体节奏随验证调整 |
| `2.0` | 计划加入指数 | 未来目标，当前仅保留只读指数投影，不等于正式指数交易 |

## 核心特色

| 模块 | 你能做什么 |
|---|---|
| **公司与股票** | 交易由真实市场和行业聚合出的公司股票，查看公司身份、行业、势力、财务、资产、股本与估值 |
| **真实经济驱动** | 市场兴衰、行业停产、商品供需与 Mod 公司目录会进入基本面参考价，而不是套用固定剧本 |
| **有波形的日 K 市场** | 日线模型包含动量、情绪周期、波动聚集、跳空、全市场因子与向基本面收敛，生成更接近真实股市的涨跌与回弹 |
| **订单与执行** | 市价、限价、基础止损、止盈、移动止损、DAY/GTC、撤单、部分成交，以及默认的 `REMAINING_ACTIVE` 跨日自动分批 |
| **保证金与做空** | 逐单 `1.0x–5.0x` 保证金杠杆范围（发布默认上限 `2.0x`，可放宽到 `5.0x`）、初始/维持/预警/强平阈值、借券、借券费、召回与强制买回 |
| **公司资讯与信号** | 公司页同时呈现经营情况、压力事件与公开资讯，并用红绿多空 PK 条展示信号方向与强度 |
| **研究与图表** | 公司研究列表、行业/势力/状态筛选、搜索、多周期日 K、成交量/活跃度、MA、MACD、KDJ 与交易标记 |
| **安全持久化** | 订单、成交、持仓、现金、公司、历史与分红统一进入版本化快照；保存、读档与重放保持幂等 |

## 游戏内入口

安装并启用本 Mod 后，玩家快捷栏会出现下面的 **星区交易所** 技能图标。点击技能即可打开交易终端：

<p align="center">
  <img src="sector_bourse/mod/sector_bourse/graphics/icons/abilities/sector_bourse_trading.png" width="72" alt="星区交易所快捷栏技能">
</p>

打开后可以进入行情、交易、订单、账户、公司研究与诊断等工作区。交易终端打开时，Campaign 时间会按原版交互规则暂停；在地图上进行时间加速不会把交易 UI 自身加速，也不会跳过市场结算。

## 安装

### 前置要求

- Starsector `0.98a-RC8`
- [LunaLib](https://github.com/Lukas22041/LunaLib)（其自身依赖的 [LazyLib](https://github.com/LazyWizard/lazylib) 也需要安装）
- 不需要 MagicLib、GraphicsLib 或 Nexerelin

### 安装步骤

1. 从 [GitHub Releases](https://github.com/DCRimbaud/SectorBourse/releases) 下载对应语言的测试包：
   - 简体中文：`SectorBourse-<版本>-zh-Hans.zip`
   - English：`SectorBourse-<版本>-en-US.zip`
2. 解压到 Starsector 的 `mods` 目录，使目录结构成为 `mods/sector_bourse/`。
3. 两个语言包使用相同的 Mod ID `sector_bourse`，**只能选择其中一个安装**，不要同时放入两个目录。
4. 在启动器中启用 `星区交易所 / Sector Bourse` 与 LunaLib，然后启动或读取存档。
5. 进入 Campaign 后点击快捷栏的技能图标打开交易终端。

切换语言时只需用另一语言包替换 `mods/sector_bourse/`；Mod ID 不变，存档和启用列表身份也不需要改变。

## 第一次进入

1. 打开交易终端，在 **行情** 页查看股票列表、行业筛选与周期涨跌。
2. 点击股票查看日 K 图、公司财务、基本面、压力、公开资讯与多空信号。
3. 在右侧订单票据选择买入/卖出、数量、订单类型与杠杆，预览通过后一次点击提交。
4. 在 **订单** 页查看活动订单、成交与历史；自动分批订单会随游戏日逐步执行。
5. 在 **账户** 页查看现金、持仓、保证金、盈亏、强平距离和账本记录。
6. 在公司研究页筛选行业或势力，查看公司候选、上市状态与经营信息。

## 核心规则速览

| 主题 | 口径 |
|---|---|
| 市场节奏 | 每个游戏日推进 `1` 个市场 tick；图表最低周期为日 K |
| 价格形成 | 基本面参考价 + 日线模型 + 参与者压力 + 公开信号，成交通过每日流动性池与冲击公式执行 |
| 玩家公司 | 玩家势力拥有的公开市场公司与 NPC 公司**同权**参与生命周期：可自然上市、停牌与退市；但玩家对殖民地/产业的所有权**不自动变成上市公司持股**，上市后仍需在二级市场买入 |
| 分红 | 自动月度分红通过原版月报入账，不提供单独的分红按钮或付款 UI；同一权益与周期不会重复支付 |
| 基金/期货/指数 | 股票-only 1.0 不提供正式交易入口；指数预计在 `2.0` 加入，期货留待后续大版本，基金不在制作计划 |
| 图表 | 只消费已提交数据，不补随机点；历史不足时保留空档，不拉伸成巨型蜡烛 |
| 数据安全 | 所有业务数值由 Rust 单一权威计算；数据缺失或过期时停止写入并保留最后可读视图 |

> 说明：当前公开实现中，保证金多头已经接入杠杆、保证金率和强平，但**保证金融资利息尚未接入生产计提与扣款**；账本中仅保留了 `FinancingFee` 科目与 UI 文案。做空借券费与债务利息是独立的已实现路径。

## 文档

仓库内文档按“机制与规则、开发参考、Mod 扩展”三类维护，均以当前代码、配置和通过的测试为最终依据。

**机制与规则**

- [机制与技术文档首页](sector_bourse/docs/README.md)
- [三分钟上手](sector_bourse/docs/mechanics/getting-started.md)
- [经济如何变成市场](sector_bourse/docs/mechanics/economy-to-market.md)
- [市场与价格](sector_bourse/docs/mechanics/market-and-pricing.md)
- [交易、订单与执行](sector_bourse/docs/mechanics/trading-and-execution.md)
- [公司与公开信息](sector_bourse/docs/mechanics/companies-and-information.md)
- [账户、保证金与风险](sector_bourse/docs/mechanics/accounts-and-risk.md)
- [图表与数据边界](sector_bourse/docs/mechanics/charts-and-data.md)
- [配置与存档](sector_bourse/docs/mechanics/configuration-and-saves.md)
- [常见问题 FAQ](sector_bourse/docs/mechanics/faq.md)

**开发与实现参考**

- [开发者文档入口](sector_bourse/docs/development/README.md)
- [系统架构与边界](sector_bourse/docs/development/architecture.md)
- [公司生命周期与财务投影](sector_bourse/docs/development/company-lifecycle.md)
- [定价与参与者模型](sector_bourse/docs/development/pricing-and-participants.md)
- [订单执行与风险引擎](sector_bourse/docs/development/execution-and-risk.md)
- [持久化、ABI 与恢复](sector_bourse/docs/development/persistence-and-abi.md)
- [测试与诊断](sector_bourse/docs/development/testing-and-diagnostics.md)

**Mod 扩展**

- [模组机制文档规范](sector_bourse/docs/modding/README.md)
- [Mod 元数据与双语安装包](sector_bourse/docs/modding/mod-metadata.md)
- [公司目录与第三方 Mod 扩展](sector_bourse/docs/development/modding-extension.md)

## 从源码构建

需要 Java 17、Rust stable 工具链，以及本机 Starsector `starfarer.api.jar`。将下面的 `<Starsector 目录>` 替换成你的实际安装路径：

```powershell
cd sector_bourse

# 编译、静态检查与 Rust 门禁
.\gradlew.bat check rustCheck `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar `
  --no-daemon

# 只装配可加载开发目录 mod/sector_bourse
.\gradlew.bat assembleMod `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar `
  --no-daemon

# 生成英文与简体中文两个互斥安装包
.\gradlew.bat packageModReleases `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar `
  --no-daemon
```

构建通过不等于实机验收；发布前仍需在真实 Campaign 中验证 UI、交互、数据、保存/读档和长期运行性能。

## 项目结构

```text
.
├── sector_bourse/
│   ├── mod/sector_bourse/       # 资源、技能图标、公司目录、配置与可加载入口
│   ├── rust/                    # Rust 领域权威、ABI、账本、市场、公司、风险与测试
│   ├── src/main/                # Java 8 公共合同与生成 DTO 适配
│   ├── src/starsectorAdapter/   # Starsector 生命周期、UI、JNI 薄适配与宿主桥
│   ├── src/saveProbeTest/       # 存档与原生桥隔离探针
│   ├── protocol/                # FlatBuffers 协议与生成器
│   ├── tools/                   # 数据导出、训练与诊断脚本
│   └── docs/                    # 公开机制、开发者参考与 Mod 扩展文档
└── .github/                     # 发布工作流与自动构建说明
```

## 当前版本与限制

- 当前公开版本线为 `0.9.x-preview`；版本号三段依次表示大版本、小版本与修复/安装候选。
- 股票-only 1.0 的完整实机验收仍在进行，欢迎在可丢弃存档中测试并反馈问题。
- 仓库内文档只收录玩家与 Mod 开发者可见的源码说明、机制口径、协议和验证方法；内部设计推演、长期进度与独立验证记录单独维护。
- 项目不会直接改写游戏核心文件、重打包第三方 Mod 或绕过存档接口；游戏状态与持久化通过 Campaign 提供的公开接口和单键快照完成。

## 参与开发

- 业务规则、状态、计算、投影与协议逻辑优先使用 Rust；Java 只保留 Starsector/OpenGL/JNI 宿主薄适配与纯布局绘制。
- 提交前请先运行受影响模块的定向测试；涉及协议、持久化或 ABI 时再跑对应跨边界验证。
- 文件头注释与常量定义注释使用简体中文；注释解释当前职责、数据流、边界与失败语义，不写迁移流水。
- 欢迎通过 GitHub Issues 反馈可复现问题；提交时请附上游戏版本、启用 Mod 列表、复现步骤与 `starsector.log` 中的相关片段。

## 许可

本项目采用 [PolyForm Noncommercial License 1.0.0](LICENSE)。该许可允许个人、研究、教育及其他非商业用途使用、修改和分发本项目；任何商业用途必须另行取得版权持有人的明确许可。完整条款以根目录 `LICENSE` 为准。

> 说明：PolyForm Noncommercial 属于源码可用（source-available）的非商业许可，不是 OSI 认可的开源许可证。
