<p align="center">
  <img src="sector_bourse/mod/sector_bourse/graphics/icons/abilities/sector_bourse_trading_512.png" width="156" alt="Sector Bourse / 星区交易所">
</p>

<h1 align="center">Sector Bourse · 星区交易所</h1>

<p align="center"><strong>把远行星号的真实经济，变成一套能研究、能交易、会波动的股票市场。</strong></p>

<p align="center">
  <img alt="Starsector 0.98a-RC8" src="https://img.shields.io/badge/Starsector-0.98a--RC8-5b7cfa?style=flat-square">
  <img alt="Test build" src="https://img.shields.io/badge/status-test%20build-d97706?style=flat-square">
  <img alt="Language 中文 / English" src="https://img.shields.io/badge/language-简体中文%20%2F%20English-0f766e?style=flat-square">
</p>

> [!WARNING]
> ## 测试阶段 / TESTING PHASE
>
> 本项目当前处于测试阶段，功能与兼容性仍可能发生变化。
>
> This project is currently in the testing phase; features and compatibility may still change.

---

Sector Bourse 读取原版与已启用 Mod 的市场、行业和商品数据，生成可交易的公司股票，并提供行情、公司研究、订单、持仓、保证金、做空和风险系统。

## 0.10.3 测试版界面预览

> [!NOTE]
> 以下为 `0.10.3` 测试版的离线渲染预览，直接复用生产 retained 组件，用于核对布局与视觉；不是游戏内实机截图。预览目录沿用 `v0.10.1-preview` 以便历史链接稳定。
> 完整 124 张预览（31 个场景 × 简体中文/英文 × 浅色/深色主题）见[预览图集](sector_bourse/docs/assets/previews/v0.10.1-preview/README.md)。

<p align="center">
  <img src="sector_bourse/docs/assets/previews/v0.10.1-preview/light/zh-Hans/account-ledger.png" width="100%" alt="0.10.3 浅色账户总览预览">
</p>
<p align="center"><sub>账户总览 · 浅色主题 · 0.10.3 离线预览</sub></p>

<p align="center">
  <img src="sector_bourse/docs/assets/previews/v0.10.1-preview/light/zh-Hans/account-calendar-month-amount.png" width="100%" alt="0.10.3 交易日历预览">
</p>
<p align="center"><sub>交易日历 · 月度净额 · 浅色主题 · 0.10.3 离线预览</sub></p>

<p align="center">
  <img src="sector_bourse/docs/assets/previews/v0.10.1-preview/light/zh-Hans/company-overview.png" width="100%" alt="0.10.3 公司概览预览">
</p>
<p align="center"><sub>公司概览 · 浅色主题 · 0.10.3 离线预览</sub></p>

<p align="center">
  <img src="sector_bourse/docs/assets/previews/v0.10.1-preview/light/en-US/account-fills.png" width="100%" alt="0.10.3 English account fills preview">
</p>
<p align="center"><sub>English account fills · light theme · 0.10.3 offline preview</sub></p>

<p align="center">
  <img src="sector_bourse/docs/assets/previews/v0.10.1-preview/dark/zh-Hans/trading.png" width="100%" alt="0.10.3 深色交易终端预览">
</p>
<p align="center"><sub>交易终端 · 深色主题 · 0.10.3 离线预览</sub></p>

## 0.9.51 实机界面

<p align="center">
  <img src="sector_bourse/docs/assets/previews/v0.9.51-preview/home.png" width="100%" alt="交易终端首页实机截图">
</p>
<p align="center"><sub>交易终端首页实机截图 · v0.9.51-preview</sub></p>

<p align="center">
  <img src="sector_bourse/docs/assets/previews/v0.9.51-preview/market-heatmap.png" width="100%" alt="行情热力图实机截图">
</p>
<p align="center"><sub>行情热力图实机截图 · v0.9.51-preview</sub></p>

<p align="center">
  <img src="sector_bourse/docs/assets/previews/v0.9.51-preview/company-financials.png" width="100%" alt="公司财务页实机截图">
</p>
<p align="center"><sub>公司财务页实机截图 · v0.9.51-preview</sub></p>

<p align="center">
  <img src="sector_bourse/docs/assets/previews/v0.9.51-preview/in-game-porthole.png" width="100%" alt="订单与大舷窗实机截图">
</p>
<p align="center"><sub>订单与大舷窗实机截图 · v0.9.51-preview</sub></p>

## 主要功能

- 公司股票、行业筛选、周期涨跌与公司研究
- 市价、限价、止损、止盈、自动分批、撤单和部分成交
- 现金、保证金、杠杆、做空、借券和强制平仓
- 公司财务、资产、压力、公开资讯与多空信号
- 日 K、成交量／活跃度、MA、MACD、KDJ 与交易标记
- 月度自动分红，通过原版月报入账

## 基本内容

- **公司与股票**：上市公司来自原版和已启用 Mod 的经济数据；公司可改名，但股票身份、持仓和历史不会改变。
- **股价来源**：公司经营与资产形成基本面，日线波动、市场情绪、参与者资金、公开资讯和玩家成交冲击共同影响股价。
- **交易执行**：支持市价、限价、止损、止盈和撤单；默认大单会跨游戏日自动分批成交，不会在一天内无限吃单。
- **杠杆与做空**：保证金多头按逐单杠杆占用保证金；做空需要借券并支付借券费，风险不足时可能预警或强制平仓。
- **公司与资讯**：公司页展示财务、资产、股本、压力、公开资讯和红绿多空信号，可用于判断后续走势。
- **月度分红**：每月按公司经营利润和玩家持股比例自动分红，并受持仓市值收益率上限约束，直接进入原版月报。
- **图表数据**：最低周期为日 K；周期、涨跌和指标只使用已经记录的市场历史，不虚构缺失日期。

## 下载与安装

从 [GitHub Releases](https://github.com/DCRimbaud/SectorBourse/releases) 下载与游戏语言对应的安装包：

- 简体中文：`SectorBourse-<版本>-zh-Hans.zip`
- English：`SectorBourse-<版本>-en-US.zip`

两个包使用同一个 Mod ID，**只能安装其中一个**。

需要安装 [LunaLib](https://github.com/Lukas22041/LunaLib) 和 [LazyLib](https://github.com/LazyWizard/lazylib)。不需要 MagicLib、GraphicsLib 或 Nexerelin。

1. 将压缩包解压到 Starsector 的 `mods` 目录，确保路径为 `mods/sector_bourse/`。
2. 在启动器中启用 LunaLib 与 `星区交易所 / Sector Bourse`。
3. 启动或读取 Campaign 存档。
4. 点击快捷栏中的星区交易所技能打开交易终端。

<p align="center">
  <img src="sector_bourse/mod/sector_bourse/graphics/icons/abilities/sector_bourse_trading.png" width="72" alt="星区交易所快捷栏技能">
</p>

## 基本操作

1. 在 **行情** 页浏览股票、行业与周期涨跌。
2. 点击标的查看日 K、公司财务、资讯和信号。
3. 在交易区填写数量、订单类型和杠杆，预览通过后提交。
4. 在 **订单** 页查看活动订单与成交，在 **账户** 页查看现金、持仓、保证金、盈亏和风险。

## 测试版提示

当前版本属于 `0.10.x` 测试线，不是正式 1.0。部分功能、数值和存档格式仍可能调整，请优先使用可丢弃存档测试。

保证金多头的融资借款按 `0.01%/日` 单利计提；未付利息保留在应付科目，不滚入本金，也不会形成复利。

## 文档

- [机制与技术文档](sector_bourse/docs/README.md)
- [公司名称与适配目录](sector_bourse/docs/development/company-name-catalog.md)
- [常见问题 FAQ](sector_bourse/docs/mechanics/faq.md)
- [开发者文档](sector_bourse/docs/development/README.md)
- [工程构建与目录说明](sector_bourse/README.md)

## 许可

本项目采用 [PolyForm Noncommercial License 1.0.0](LICENSE)，仅允许非商业用途，商业使用需另行获得授权。完整条款见 `LICENSE`。

## 训练与回测图

> [!NOTE]
> 以下图绑定当前 `v0.9.55-preview` 开发线，用于展示离线模型、参与者行为与交易总监容量研究。它们不是游戏实机截图，也不是实机收益或稳定盈利承诺。

全公司预测与单公司诊断来自一份 594 天、40 家公司的调整前真实归档，按滚动前推方式只用测试折样本外预测；
它们保留为基线，不代表 v3 行为内核已经取得预测提升。新版内核需要实机重新采集与多 seed 评估。
收益率中的 `ppm` 为百万分比，`10000 ppm = 1%`。图内已写明每个面板的读法；精确数值和复现
入口见[训练工具说明](sector_bourse/tools/training/README.md)。

数据采集长度建议（按连续游戏日计）：

- 至少 `366` 天：只能形成第一批完整的 365 日长期标签，不足以判断长期模型是否稳定。
- 约 `1900` 天（约 5 年）：可形成约 3 个年度级前推折，才开始具备比较长期预测可信度的条件。
- 更稳妥目标约 `5–8 年`（约 `1900–2920` 天）：覆盖更多行情与经营状态，适合评估 60–365 日模型；
  超过 8–10 年后是否继续提升要看市场状态变化，不能假定天数越多收益线性增加。
- 当前 `594` 天（约 1.6 年）可用于 5/20 日短中期研究，但不足以确认长期预测能力。滚动训练时
  单折可限制在最近约 366 天以降低状态漂移，但总归档仍必须持续积累多个独立时段。

### 参与者行为模型验证

![参与者行为 v3 情景叠线](sector_bourse/docs/assets/training/v0.9.55-preview/participant-behavior-v3.png)

上图由 Rust `sxb-sim` 调用生产日初状态、参与者流、市场波形与基本面锚收敛函数生成，MATLAB
只读取 CSV 绘图。灰虚线是无消息基线；第二面板把共同市场波形剥离掉，直接展示“情绪—资金
压力”带来的额外累计价格偏离。当前单日脉冲、连续亢奋、连续恐慌和交替冲击是确定性隔离
实验，用于检查超调与回归形状，不是实机行情，也不是预测准确率提升证明。

### 全公司预测总览

![全公司样本外预测总览](sector_bourse/docs/assets/training/v0.9.55-preview/overlay-cohort-overview-h5.png)

### 交易总监策略与容量

5 日周期用于观察短周期成本、容量和小资金复利代理；20/60 日周期用于观察长周期预测弱化后，
试探加仓如何以更低仓位和回撤换取较稳结果。所有策略都使用同一批样本外信号、价差、冲击、
整手与融资成本口径，并满足逐场景成本闭合。风险列已加入逐日盯市回撤与保证金触线检测；
当前仍只覆盖做多与融资杠杆，未接做空借券费、空头分红和完整强平回放，不能把这些图当作
小资金中短线风险的最终结论。模拟仅接受生产支持的 `1.0–5.0` 倍半档杠杆，并按“初始保证金
的 `60%` 维持线、`46%` 硬强平线”计算，避免用错误阈值夸大或漏报风险。

![5日交易总监策略与容量](sector_bourse/docs/assets/training/v0.9.55-preview/director-profit-h5.png)

<details>
<summary>展开查看20日与60日交易总监策略图</summary>

![20日交易总监策略与容量](sector_bourse/docs/assets/training/v0.9.55-preview/director-profit-h20.png)

![60日交易总监策略与容量](sector_bourse/docs/assets/training/v0.9.55-preview/director-profit-h60.png)

</details>

### 单公司预测诊断

以下四张图是同一份全公司联合训练中抽出的样本外诊断，分别展示价格与预测、残差、
校准散点和滚动误差；它们用于发现模型偏差和退化，不等同于扣成本后的盈利能力。

<details>
<summary>展开查看四家抽样公司诊断图</summary>

![抽样公司1样本外预测诊断](sector_bourse/docs/assets/training/v0.9.55-preview/company-sample-01-h5.png)

![抽样公司2样本外预测诊断](sector_bourse/docs/assets/training/v0.9.55-preview/company-sample-02-h5.png)

![抽样公司3样本外预测诊断](sector_bourse/docs/assets/training/v0.9.55-preview/company-sample-03-h5.png)

![抽样公司4样本外预测诊断](sector_bourse/docs/assets/training/v0.9.55-preview/company-sample-04-h5.png)

</details>
