# 交易终端 UI 审计矩阵（v0.9.54-preview 至 0.10.17）

本文档对账 v0.9.54-preview 之后到当前工作树的玩家界面，权威入口是生产 `Presenter → Content → retained View → UiRoot` 链路与唯一的滚动预览集 `docs/assets/previews/current`。状态术语：

- **已接入**：生产页面使用 retained 组件树，数据与动作来自真实 Presenter/Session 契约。
- **共用**：生产与离线预览构造同一份 Content，并交给同一个 retained View 渲染。
- **环境适配**：只替换离线预览无法访问的宿主背景（Campaign 星图、透明窗口外部环境），不复制面板、文字、控件或命中树。
- **仅预览样例**：目标预览中存在、但当前运行库没有对应领域投影的数据展示；不得在预览中冒充实机数据。

## 页面矩阵

| 范围 | 生产入口 | 预览入口 / 场景 | 状态 | 备注 |
|---|---|---|---|---|
| 顶部导航、资金栏、状态栏、行业涨跌条 | `TradingWorkstationHeaderViewV1`、`TradingTerminalWorkstationPresenterV1`、`TradingTerminalWorkstationLayoutV1`、`SectorBreadthTableViewV1` | `WorkstationHeaderFixtureContentV1`、`TradingWorkstationPreview.renderShell`、`PreviewContextHeaderV1` | 已接入 / 共用 | 预览与生产证据场景共用五项导航、舷窗、禁用占位、四项资金、时钟与八项行业广度；导航动作使用真实 `WorkspaceId.id()`，公司工作区路由为 `sxb.workspace:company_research`；英文紧凑标签使用正式短词并保持全量显示 |
| 交易页、行情左轨、价格图表 | `PriceChartViewV1`、`PriceChartCanvasV1`、`MarketRailViewV1`、`TradingWorkstationHeaderViewV1` | `trading`、`PreviewPriceChartV1`、`PriceChartFixtureContentV1`、`PreviewMarketRailV1` | 已接入 / 共用 | 图表周期、指标、覆盖层、回合泳道和按钮动作由生产证据场景与预览共享同一夹具；视口拖放和指针命中由 retained 视图持有 |
| 交易票据、仓位卡、退出计划、数值输入 | `TradingTicketViewV1`、`TradingPanelViewV1`、`TradingPositionCardViewV1`、`NumericInputModalV1`、`TradingFormViewV1` | `trading`、`input`、`exit-plan`、`PreviewTradingControlsV1`、`TradingFormFixtureContentV1` | 已接入 / 共用 | 生产证据场景与预览共用同一票据/仓位卡/退出计划/输入 Content；按钮使用 `ticket-*`、`position-*`、`exit-plan-*` 视图 ID 并路由真实 `sxb.*` 动作；输入使用 `TradingTextFieldV1`，模态层由 `UiRoot` 统一路由 |
| 行情列表、分组、行业/公司热力图、板块/公司排行浮层 | `MarketScreenerViewV1`、`SectorHeatmapV1`、`SectorBreadthTableViewV1`、`MarketRankingOverlayPanelV1`、`FloatingCompanyCardV1` | `markets-list`、`markets-grouped`、`markets-heatmap`、`markets-heatmap-companies`、`markets-ranking-sectors`、`markets-ranking-companies`、`MarketScreenerFixtureContentV1` | 已接入 / 共用 | 行情工作区不再保留顶部概览条与右侧市场信息栏，主区直接吃满释放出的宽度和高度；列表、行业/公司热力图与两种排行浮层共享同一 Content；排行按确认后的设计改为按钮浮层；热力图使用平方化矩形与月度权重取样；数百公司滚动只累计树图偏移、不重建矩形列表，文本排版按主题/文字/块尺寸缓存，实机 OpenGL 与 Java2D 预览共用裁剪交集剔除屏外块；方向键将焦点移到屏外色块时会按最小距离滚动最近祖先 ScrollView，避免选中看不见的公司；行业热力图固定在主区左侧正方形，右侧剩余矩形经 `TradingWorkstationPortholeV1.remainingBeside` 安全边距计算为唯一舷窗，公司热力图吃满整块主区并返回空矩形；原右侧“公司与持仓”五行迁入选中的 `FloatingCompanyCardV1` 浮卡，进入交易、加自选与溢出检查保持同一数据口径；生产壳层与离线预览共用同一开口与窗框几何 |
| 订单活动、订单历史、订单检查器 | `OrdersDashboardViewV1`、`OrdersInspectorViewV1`、`TradingFormViewV1` | `orders-active`、`orders-history`、`OrdersFixtureContentV1` | 已接入 / 共用 | 活动/历史共用同一卡片与详情检查器；页签、筛选、排序、搜索、委托选择、撤单与查看公司全部通过调用方动作出口：生产证据记录真实动作，预览传空出口，不再内置空操作；双列卡片正文以 `@orders-card-select` 登记独立 paint/hit 处理器 |
| 账户总览、成交、风险事件、交易流水 | `AccountDashboardViewV1`、`AccountActivityPanelViewV1`、`AccountInspectorViewV1`、`UiRingArcGeometryV1` | `account-ledger`、`account-fills`、`account-risk-events`、`AccountFixtureContentV1` | 已接入 / 共用 | 指标条、仓位表、风险面板、活动滚动区、钱包、日历检查器共享同一夹具；底部动态流改为独立条数上限：账本最近 200 条、成交最近 100 条、风险事件最近 100 条，最新在前并只构造保留行，右上角是静态上限说明而非“本月/全部”按钮；账户权益趋势最多使用最近 720 个 committed 自然日，从最早真实观察日开始累计，不补造前导零平线；折线颜色按真实首尾净变化跟随 LunaLib，末端双翼箭头显示方向，范围标题使用中性信息色而不是盈亏色；持仓行选择、筛选、活动页签、钱包、日期格与还款全部经调用方动作出口，持仓行同时登记为可见交互控件；资产环图按缩放半径自适应分段并补同色抗锯齿轮廓，风险卡按真实语言宽度分列 |
| 交易日历（月/年 × 金额/百分比） | `AccountCalendarViewV1`、`AccountCalendarBodyViewsV1`、`AccountCalendarInspectorViewV1` | `account-calendar-month-amount`、`account-calendar-month-percent`、`account-calendar-year-amount`、`account-calendar-year-percent` | 已接入 / 共用 | 每年 12 月、每月 30 日；未来与缺失日期禁用/占位；月/年网格分别以 `@account-calendar-month-grid`、`@account-calendar-year-grid` 登记真实 paint/hit 处理器，夹具日期点击经动作出口发出完整 game day |
| 陈旧数据检查器 | `TradingTerminalWorkstationLayoutV1`、`TradingTerminalWorkstationPresenterV1`、`ReadOnlyDataViewV1` | `PreviewReadOnlyDataV1.drawStaleInspector`、`StaleInspectorFixtureContentV1` | 已接入 / 共用 | 预览与生产证据场景共用 Warning 标题、最后快照说明、标的报价、账户、持仓、活动订单与最近成交区块；无动作出口，生产证据视口已纳入 `uiViewportEvidence` |
| 公司左轨、搜索、势力/行业/状态筛选 | `CompanyRailViewV1`、`CompanyFilterPopoverV1` | `company-*` 场景中的左侧轨道与 `company-filter-faction`、`company-filter-industry`、`CompanyRailFixtureContentV1` | 已接入 / 共用 | 生产证据场景与预览共用搜索、三类筛选、持久摘要、清除、真实选择动作和滚动内容；浮窗选项来自同一夹具；行容量按真实视口计算，多行副标题使用 16px 字形槽避免纵向裁切；公司行底部之后的舷窗在共享安全边距内吃满剩余高度，不再于窗框下方保留固定上限造成的空白 |
| 公司概览、经营资产、财务、股东股本 | `CompanyResearchViewV1`、`CompanyOverviewViewV1`、`CompanyBreakdownViewV1`、`CompanyInspectorViewV1` | `company-overview`、`company-operations`、`company-financials`、`company-ownership`、`CompanyResearchFixtureContentV1` | 已接入 / 共用 | 指标条与公司右侧检查器共用同一内容模型；价格/市值走势按交易日去重并最多读取最近 720 个交易日，输出保持“旧 → 新 → 当前清洁价”时间顺序，方向色由真实首尾净变化决定；其余无历史指标保持纯文字 |
| 公司资讯、新闻详情、候选公司 | `CompanyResearchViewV1`、`CompanyNewsBoardViewV1`、`CompanyNewsDetailOverlayV1`、`CompanyInspectorViewV1` | `company-news`、`company-news-detail`、`company-candidate`、`CompanyResearchFixtureContentV1` | 已接入 / 共用 | 预览与生产证据场景共用同一公司研究夹具；查看全部、分类筛选、新闻卡详情和关闭动作生产侧经 `buttonPressed → SessionInput`，夹具经调用方出口，统一使用 `company.research.tab`、`sxb.company.news.filter:*`、`sxb.company.news.open:*` 与 `sxb.company.news.close`；新闻列表摘要来自正文首段，详情为唯一 Modal，关闭/ESC 恢复原卡片焦点，候选公司走同一空/禁用契约 |
| 公司迁移（状态、阻断、失败） | `TradingFormViewV1` / 公司迁移 Presenter 状态链 | `company-migration`、`company-migration-blocked`、`company-migration-failed` | 已接入 / 共用 | 状态与失败文案来自同一状态机，不提供假确认动作 |
| 观景台大舷窗与观测控制 | `PortholeDeckViewV1`、`PortholeVisualSettingsV1`、`TradingTerminalWorkstationPaintV1`、`TradingTerminalWorkstationInputV1` | `porthole`、`PreviewPortholeDeckV1`、`PreviewPortholeEnvironmentV1`、`PortholeDeckFixtureContentV1` | 已接入 / 共用 | 只保留边框高光滑杆、十字准线、方位刻度与强化装甲框；假流光与玻璃色调已删除，离线星空只在开口内做环境适配；原版 `InteractionDialog` 的独立提示标签在原生工作台初始化及每次选项重建时显式 `setPromptText("")`，并继续隐藏正文面板、清空底层选项，避免“你决定”从透明舷窗透出 |
| 共享滚动、焦点、输入与矢量抗锯齿 | `ScrollView`、`UiScrollbarV1`、`UiRoot`、`UiInputEventV1`、`UiProductionDataChainV1`、`UiRingArcGeometryV1`、`UiRoundedGlassPaintV1` | 各场景实际 retained 树 | 已接入 | 单一滚动 owner；拖动取消、命中边界、Modal 焦点恢复由共享节点处理；Tab/程序化聚焦和浮层关闭恢复焦点会逐层滚入所有祖先 ScrollView，鼠标点击只聚焦不强行滚动，避免部分可见行跳动；只有 ScrollView 或虚拟化轨道真实移动内容时才递归清除其内容子树悬停，下一次指针移动按新位置重新命中；图表滚轮缩放等非滚动消费者不清除 hover 读数；滚动条释放时按最终指针位置更新悬停，在轨道外松手或捕获取消不会留下粘住的滑块高亮；滚动条稳定悬停时继续拦截事件但不再每次指针移动都使整块视口失效，只在悬停变化、拖动开始/结束或实际滚动时重绘；共享 Table 先按行裁剪再复用每行预解析的文字对比色，同时保留列优先文字提交顺序与透明叠色配方，长账本减少屏外矩形与重复对比搜索且预览逐像素不变；通用表格、账户持仓行与委托卡统一为按下挂起、原目标内松开才提交选择，行外释放、滚动平移或捕获取消都会清除挂起状态；数据链观察器按同样时机记录动作，委托卡、开关与月/年日历网格均进入共享交互节点识别，禁用日期格与未完成手势不计入动作证据；一级容器/模态使用 5.6px 四段实心冷青/银蓝装甲带，触发舷窗开口时也由 `fillArmorLayeredWithPortholeOpening` 按宿主同切角、同厚度一次覆盖，禁止在根区域改用卡片级 `fillPanelWithPortholeOpening` 叠出细框或框中框；二级卡片、表头、列表卡、页签、标签、徽章、输入框与按钮统一使用外圈、银蓝倒角、真实面层三层实心凸八边形，14–32px 小控件按高度从 0.5 到 1 倍压缩环带而 32px 以上保持完整厚度；所有组件均先按最终不透明面层计算文字对比度，不再平涂后外挂 1px 轮廓；命令栏悬停强调改为 2–3px 透明内孔实心环，不遮住正文；热力图、日历格、进度条和图表继续只画数据面；只有数据图形或允许清单中的数据面保留细轮廓/圆角，并由 `UiArmorGeometryContractTest` 同时阻止组件源码回退到圆角胶囊或“平底 + 细框” |
| 主题与语义色 | `UiTheme`、`UiSemanticToneV1`、`TradingWorkstationPaletteV1`、`CompanyNameColorV1` | 全部中英文浅色 + 深色预览 | 已接入 | 涨跌方向色与成功/危急状态色分离；文字按所在表面计算对比度，公司名按当前主题全部主要面板达到 7:1；不可变主题在构造期冻结 2 方向 × 3 强度档 × 按压位共 12 个方向实块及其中性墨色和 2 个软底色，热力图/日历绘制只查表，不再每帧做 HSV 转换与 WCAG 幂运算；深浅主题使用同一装甲几何，卡片外圈/倒角由主题结构色与面层色派生，选中和悬停只调整外圈混色，不新增裸 ARGB 或装饰强调色 |

## 问题分类结论

### 生产已接入且预览共用

- 交易、行情、订单、账户、公司、迁移、输入、退出计划与观景台页面均由生产 retained View 绘制；离线脚本只构造样例 Content 和宿主背景。
- 订单页的切角卡片、整页双开孔背板和内嵌单圆角舷窗共用 `UiRoundedGlassPaintV1` 与双后端扣孔原语；预览用偶奇路径，实机用复用顶点缓冲和有限水平带三角化，透明开口不退回圆角卡片或矩形黑角。
- 顶部命令栏、顶部上下文条、自选轨道、公司左轨与筛选浮窗、公司检查器、诊断主区/右栏、陈旧数据检查器与交易输入页已收敛至 `WorkstationHeaderFixtureContentV1`、`ContextHeaderFixtureContentV1`、`MarketRailFixtureContentV1`、`CompanyRailFixtureContentV1`、`CompanyInspectorFixtureContentV1`、`DiagnosticsFixtureContentV1`、`StaleInspectorFixtureContentV1`、`TradingFormFixtureContentV1`；预览与生产证据场景共享同一 Content 分支，仅注入不同翻译函数和动作出口。
- Java2D 预览后端直接消费当前活动 `UiTheme`，不再私下抬高正文、表格或微字号；文本按 `GlyphVector` 真实可视盒居中，布局与文本边界证据基于生产排版 token。
- 实机 OpenGL 外壳与 Java2D 预览统一调用 `TradingWorkstationChromeV1.writeArmorPolygon` 与 `writeArmorBevel` 生成八个切角顶点及七段迎光/阴影线段；切角夹紧、线宽、相对透明度、命令栏阴影/描边强度和一级面板内槽透明度共享同一组常量，不再各维护一套顶点、倒角或合成配方。
- 卡片、按钮、页签、开关、输入框和订单/公司/行情筛选条统一通过 `UiRoundedGlassPaintV1` 的 `fillPanel`、`fillArmorControl`、`fillRecessedControl` 与 `groove` 绘制；厚度来自连续实心凸八边形环带而不是叠细线，带舷窗开口的主面板也会在每一层按环带宽度扩大开口，保持透明区与金属包边一致。
- 嵌套交互节点的数据链处理器名使用可加载的 `Outer$Inner.method` 二进制引用；月/年日历网格与订单卡正文均能由健康检查直接加载真实类并核对 paint/hit 声明。
- 控件动作通过 `UiProductionDataChainV1` 登记；`ProductionUiDataChainInventoryV1Test` 核验真实生产场景的自动清单与 checked-in Rust fixture 一致。
- 公司新闻详情的打开、关闭、ESC、空/禁用状态以及观景台边框高光滑杆、三个观测辅助开关和返回动作均有定向 retained 测试。

### 仅预览样例 / 待领域投影

- **季度经营趋势柱状图**：0.10.2 已由 Rust 持久化季度财务历史投影提供最近四季事实，生产 `CompanyFinancialProjectionReadViewV1.quarterlyBars()` 已接入共享的 `CompanyOverviewViewV1` / `CompanyBreakdownViewV1`；预览不再使用伪造柱状图。跨年季度标签和季度边界已由回归测试覆盖。
- **其余预览样本输入**：公司研究、公司检查器、自选轨道、各工作区上下文条、诊断主区/右栏、票据、仓位卡、固定/移动退出计划与数值输入已统一调用生产框架夹具；预览只提供翻译函数和空动作出口，`PreviewTradingControlsV1` 只保留 retained 视图实例化与离屏绘制适配。`PreviewRuntimeParityContractTest` 直接禁止 `tools/ui_preview` 出现 `new *ContentV1(`，当前预览目录无第二套 Content 构造。
- **生产场景组装**：`TradingWorkstationProductionSceneV1` 仍独立组装 inventory/三视口证据用的 retained 场景；Content/View 类型与共享布局已复用，后续继续把完整 surface factory 收敛到生产布局与证据场景的共同入口。

### 明确允许的环境适配

- `PreviewPortholeEnvironmentV1` 只替换透明开口内的离线模拟星空，替代离线无法访问的 Campaign 实景；它不创建第二套面板、控件或输入命中。
- 观景台右侧控制卡、环境卡、观测辅助卡、状态条和返回按钮全部来自生产 `PortholeDeckViewV1`。运行时由 `TradingTerminalWorkstationPaintV1` 消费同一 `PortholeVisualSettingsV1`；不再有色调滤镜或将两条亮线冒充动态光影。

### 未闭环的验证项

- 本轮没有启动游戏客户端；真实 Campaign 星图透出、GL scissor 裁剪、实际 BMFont/CJK、IME、DPI 与宿主输入仍需实机截图/试玩确认。
- 完整 `gradlew test` 与 `uiFrameworkTest` 已通过；Rust/native ABI 的长时间、重载、强制强平与协议逐位翻转测试已单独补齐证据。预览与实机仍由离线结构、文本测量和主题对比度测试验证，不冒充实机截图。

## 当前验证证据

- `compileStarsectorAdapterJava -PstarsectorApiJar=...`：通过。
- 完整 `gradlew check -PstarsectorApiJar=...`：通过，覆盖 563 项 Java 测试、249 项 UI 框架测试、1629 条源码注释审计、Java 边界清单、Checkstyle、PMD、SpotBugs、本地化与发布产物校验。
- `uiFrameworkTest`：通过；`uiViewportEvidence` 在 1366×768、1920×1080、2560×1440 输出 `structure=PASS text=PASS hit=PASS`。
- `GameEntryContractTest`、`PreviewRuntimeParityContractTest`、`UiPlayerCopyContractTest`、`PortholeVisualSettingsV1Test`、`TradingWorkstationPortholeV1Test`：通过。
- `tools/render-redesign-preview.ps1 -Locale all -Theme all`：31 个场景 × 2 语言 × 浅色/深色，共 124 张，`PREVIEW_ARTIFACTS=PASS scenarios=31 locales=2 themes=2` 且诊断数 0。
- 深色主题：全部 31 个场景渲染退出码 0，无预览诊断；主要页面深色对比度证据 `passed=true`。
