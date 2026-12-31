# 交易终端 UI 审计矩阵（v0.9.54-preview 至当前工作树）

本文档对账 v0.9.54-preview 之后到当前工作树的玩家界面，权威入口是生产 `Presenter → Content → retained View → UiRoot` 链路与 `docs/assets/previews/v0.10.1-preview`。状态术语：

- **已接入**：生产页面使用 retained 组件树，数据与动作来自真实 Presenter/Session 契约。
- **共用**：生产与离线预览构造同一份 Content，并交给同一个 retained View 渲染。
- **环境适配**：只替换离线预览无法访问的宿主背景（Campaign 星图、透明窗口外部环境），不复制面板、文字、控件或命中树。
- **仅预览样例**：目标预览中存在、但当前运行库没有对应领域投影的数据展示；不得在预览中冒充实机数据。

## 页面矩阵

| 范围 | 生产入口 | 预览入口 / 场景 | 状态 | 备注 |
|---|---|---|---|---|
| 顶部导航、资金栏、状态栏、行业涨跌条 | `TradingWorkstationHeaderViewV1`、`TradingTerminalWorkstationPresenterV1`、`TradingTerminalWorkstationLayoutV1` | `TradingWorkstationPreview.renderShell`、`PreviewContextHeaderV1` | 已接入 / 共用 | 交易总监与指数为显式禁用占位；舷窗是独立工作区入口 |
| 交易页、行情左轨、价格图表 | `PriceChartViewV1`、`PriceChartCanvasV1`、`MarketRailViewV1`、`TradingWorkstationHeaderViewV1` | `trading`、`PreviewPriceChartV1`、`PreviewMarketRailV1` | 已接入 / 共用 | 图表周期、指标切换、视口拖放和指针命中由 retained 视图持有 |
| 交易票据、仓位卡、退出计划、数值输入 | `TradingTicketViewV1`、`TradingPanelViewV1`、`TradingPositionCardViewV1`、`NumericInputModalV1`、`TradingFormViewV1` | `trading`、`input`、`exit-plan`、`PreviewTradingControlsV1` | 已接入 / 共用 | 输入使用 `TradingTextFieldV1`；模态层由 `UiRoot` 统一路由 |
| 行情列表、分组、行业/公司热力图、板块/公司排行浮层 | `MarketScreenerViewV1`、`SectorHeatmapV1`、`SectorBreadthTableViewV1`、`MarketRankingOverlayPanelV1` | `markets-list`、`markets-grouped`、`markets-heatmap`、`markets-heatmap-companies`、`markets-ranking-sectors`、`markets-ranking-companies` | 已接入 / 共用 | 排行按确认后的设计改为按钮浮层；热力图使用平方化矩形与月度权重取样 |
| 订单活动、订单历史、订单检查器 | `OrdersDashboardViewV1`、`OrdersInspectorViewV1`、`TradingFormViewV1` | `orders-active`、`orders-history`、`PreviewOrdersContentV1` | 已接入 / 共用 | 活动/历史共用同一卡片与详情检查器；不伪造提交动作 |
| 账户总览、成交、风险事件、交易流水 | `AccountDashboardViewV1`、`AccountActivityPanelViewV1`、`AccountInspectorViewV1` | `account-ledger`、`account-fills`、`account-risk-events`、`PreviewAccountContentV1` | 已接入 / 共用 | 指标条、仓位表、风险面板、活动滚动区使用同一 retained 组件 |
| 交易日历（月/年 × 金额/百分比） | `AccountCalendarViewV1`、`AccountCalendarInspectorViewV1` | `account-calendar-month-amount`、`account-calendar-month-percent`、`account-calendar-year-amount`、`account-calendar-year-percent` | 已接入 / 共用 | 每年 12 月、每月 30 日；未来与缺失日期禁用/占位 |
| 公司左轨、搜索、势力/行业/状态筛选 | `CompanyRailViewV1`、`CompanyFilterPopoverV1` | `company-*` 场景中的左侧轨道与 `company-filter-faction`、`company-filter-industry` | 已接入 / 共用 | 实时搜索占用整行；三类筛选都有持久摘要条；行容量按摘要数量计算 |
| 公司概览、经营资产、财务、股东股本 | `CompanyResearchViewV1`、`CompanyOverviewViewV1`、`CompanyBreakdownViewV1`、`CompanyInspectorViewV1` | `company-overview`、`company-operations`、`company-financials`、`company-ownership` | 已接入 / 共用 | 指标条与公司右侧检查器共用同一内容模型；价格/市值走势为真实价格历史，其余无历史指标保持纯文字 |
| 公司资讯、新闻详情、候选公司 | `CompanyResearchViewV1`、`CompanyNewsBoardViewV1`、`CompanyNewsDetailOverlayV1`、`CompanyInspectorViewV1` | `company-news`、`company-news-detail`、`company-candidate` | 已接入 / 共用 | 新闻列表摘要来自正文首段；详情为唯一 Modal；关闭/ESC 恢复原卡片焦点；候选公司走同一空/禁用契约 |
| 公司迁移（状态、阻断、失败） | `TradingFormViewV1` / 公司迁移 Presenter 状态链 | `company-migration`、`company-migration-blocked`、`company-migration-failed` | 已接入 / 共用 | 状态与失败文案来自同一状态机，不提供假确认动作 |
| 观景台大舷窗与视觉控制 | `PortholeDeckViewV1`、`PortholeVisualSettingsV1`、`TradingTerminalWorkstationPaintV1` | `porthole`、`PreviewPortholeDeckV1` | 已接入 / 共用 | 玻璃反光、流光速度、动态光影、窗框高光与三档色调为真实设置；离线星空只在开口内做环境适配 |
| 共享滚动、焦点与输入路由 | `ScrollView`、`UiScrollbarV1`、`UiRoot`、`UiInputEventV1`、`UiProductionDataChainV1` | 各场景实际 retained 树 | 已接入 | 单一滚动 owner；拖动取消、命中边界、Modal 焦点恢复由共享节点处理 |
| 主题与语义色 | `UiTheme`、`UiSemanticToneV1`、`TradingWorkstationPaletteV1` | 全部中英文浅色预览 + 深色抽查 | 已接入 | 涨跌方向色与成功/危急状态色分离；深浅主题使用同一布局几何 |

## 问题分类结论

### 生产已接入且预览共用

- 交易、行情、订单、账户、公司、迁移、输入、退出计划与观景台页面均由生产 retained View 绘制；离线脚本只构造样例 Content 和宿主背景。
- 控件动作通过 `UiProductionDataChainV1` 登记；`ProductionUiDataChainInventoryV1Test` 核验真实生产场景的自动清单与 checked-in Rust fixture 一致。
- 公司新闻详情的打开、关闭、ESC、空/禁用状态以及观景台滑杆/开关/色调/返回动作均有定向 retained 测试。

### 仅预览样例 / 待领域投影

- **季度经营趋势柱状图**：`company-overview` 与 `company-financials` 的目标预览用 Q1–Q4 样本展示柱状图；当前 `CompanyFinancialProjectionV1` 只提供当前 committed 快照的单期收入、维护、经营结果，没有季度历史序列。生产 Presenter 显式传空 `bars`，不造数；待 Rust 持久化季度财务历史投影落地后再接入共享视图。

### 明确允许的环境适配

- `PreviewReadOnlyDataV1.paintPorthole` 与 `PreviewPortholeDeckV1` 在透明开口中绘制模拟星空/玻璃效果，替代离线无法访问的 Campaign 实景；它们不创建第二套面板、控件或输入命中。
- 观景台右侧控制卡、环境卡、色调卡、状态条和返回按钮全部来自生产 `PortholeDeckViewV1`。运行时由 `TradingTerminalWorkstationPaintV1` 消费同一 `PortholeVisualSettingsV1`。

### 未闭环的验证项

- 本轮没有启动游戏客户端；真实 Campaign 星图透出、GL scissor 裁剪、实际 BMFont/CJK、IME、DPI 与宿主输入仍需实机截图/试玩确认。
- 完整 `gradlew test` 当前有 63 个 Rust/native ABI 相关用例失败。已定位到测试基础设施而不是本次 UI 回归：`src/test/resources/META-INF/services/org.junit.jupiter.api.extension.Extension` 自动绑定的 `CompanyEconomyEquityContractTestTransportV1` 只实现了 `GENERATION_ID` 与 `COMPANY_CATALOG` 两个 ABI155 分支，而公司身份/经济投影测试已经改为请求 `COMPANY_IDENTITY` 等原生契约分支，未命中时测试替身主动抛 `UnsupportedOperationException`；另有 Participant 启动服务测试没有对应的离线传输绑定。UI 与契约定向测试、`uiFrameworkTest`、全量预览和深色渲染检查均已通过。

## 当前验证证据

- `compileStarsectorAdapterJava -PstarsectorApiJar=...`：通过。
- `uiFrameworkTest`：通过；`uiViewportEvidence` 在 1366×768、1920×1080、2560×1440 输出 `structure=PASS text=PASS hit=PASS`。
- `GameEntryContractTest`、`PreviewRuntimeParityContractTest`、`UiPlayerCopyContractTest`、`PortholeVisualSettingsV1Test`、`TradingWorkstationPortholeV1Test`：通过。
- `tools/render-redesign-preview.ps1 -Locale all`：31 个场景 × 2 语言，共 62 张，`PREVIEW_ARTIFACTS=PASS` 且诊断数 0。
- 深色主题：全部 31 个场景渲染退出码 0，无预览诊断；主要页面深色对比度证据 `passed=true`。
