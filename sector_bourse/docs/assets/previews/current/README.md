# 当前界面预览 / Current UI Previews

本目录是仓库唯一保留的界面预览集，路径固定为 `docs/assets/previews/current`，内容随主线生产 UI 滚动更新，用于核对生产 retained 组件、固定布局、中英文长度和状态覆盖。

## 视觉与证据边界

- 视觉方向：交易终端先保证扫描和操作；一级工作区面板用蓝色实心外沿、亮色倒角、深色内槽和内嵌面形成真实厚度，二级卡片、按钮、页签、输入框和表格使用单层切角实体表面，不再用圆角胶囊或重复细描边冒充装甲。外壳与顶部命令栏保留冷白轨道复合装甲、深海军蓝结构缝和冰蓝结构边；不绘制旧化污渍、编织纹、斜纹、点阵或全息覆盖层。
- 导航层级：顶部保留交易、行情、订单、账户、公司五个主工作区；交易总监与指数只作禁用占位，舷窗是独立观景台工作区入口，不再占用账户/订单页面的剩余空间。
- 观景台：左侧为占据主体的连续透明大舷窗，右侧的真实设置卡只保留边框高光滑杆、十字准线、方位刻度和强化装甲框开关，并显示当前星系、停泊点、市场状态与观测辅助说明；底部保留当前星系/本地市场/游戏时间与返回交易终端。离线预览在开口内绘制模拟星空，实机则透出 Campaign 星图；不再提供已被否决的玻璃色调或假流光滤镜。
- 语义色：方向色由 `UiTheme` 统一提供并跟随 LunaLib 的涨跌配色约定；显式选择中国/国际模式时优先于界面语言，`AUTO` 才按区域默认。大面积方向块使用 `#2fa275` / `#e85550` 的中等饱和实色三档平涂，不做浅粉浅绿或连续渐变，深色中性字保持足够对比度；热力块不叠加公司势力色。预览默认 `AUTO`，可用 `sxb.preview.directionColorConvention` 模拟 LunaLib 显式覆盖。
- 迷你趋势：账户权益和公司价格/市值走势最多读取最近 720 个游戏日样本，先按时间桶均值压到 24 个控制点，再以双层 Chaikin 固定输出 96 点/95 段；颜色由完整序列首尾净变化决定并跟随 LunaLib，末端用双翼箭头表达方向。账户历史不足两年时标题显示实际已观察天数，不补造前导零平线；字体渲染把逻辑字号缩放与工作台缩放相乘后决定位图过滤，避免小字号在整数倍工作台上发糊。
- 热力图层级：热力图支持“行业 / 公司”切换，使用 squarified treemap 按真实市值权重分配矩形面积，大公司/大行业面积更大，不设会歪曲比例的最小面积。公司和行业权重在每个游戏月首次需要时取样，月内保持色块面积不变；涨跌幅、方向色、选中态和排行仍随已提交快照刷新。公司模式一次放入全部筛选结果，内容高度随公司数量增长并由外层 `ScrollView` 上下滚动；下方排行属于同一滚动内容，不是粘性底栏。放不下完整名称的色块只保留颜色，中文按汉字均衡换行，英文按单词换行，绝不以省略号冒充完整名称；家数、领涨公司和完整字段继续放在排行表与右侧检查器。
- 历法与边界：交易日历按游戏每年 12 个月、每月 30 日渲染为 6×5 网格，不借用公历星期或 31 日；它与其他账户活动共用生产 retained 页签。月历/年历与金额/百分比均可切换，未来日期禁用；无已提交数据的日期显示占位，不伪造金额。
- 页面矩阵：每个语言 31 张，覆盖交易、行情（行业与公司热力图、板块与公司排行）、订单、账户（总览、成交、风险与月历/年历金额与百分比）、公司（概览、经营资产、财务、股东、资讯、详情弹窗与筛选浮窗）、公司迁移、输入与退出计划、观景台；内部诊断页只留给开发者模式，不生成玩家预览；中英文使用同一份渲染清单。
- 自动检查：`PreviewScenarioCatalogV1` 是唯一场景注册表，`tools/render-redesign-preview.ps1` 从它读取任务并自动渲染中英文与浅色/深色四套图；出现 `MISSING_PREVIEW_COPY` 或 `TRUNCATED_PREVIEW_TEXT` 会失败并写入 `preview-diagnostics.log`。`previewScenarioCatalogSelfTest` 与 `verifyUiPreviewArtifacts` 会核验全部玩家页面/页签覆盖、浅深主题与双语 PNG、本 README 链接和 `DIAGNOSTIC_COUNT=0`。
- 证据边界：图片由 Java2D 离线夹具渲染，不是游戏内实机截图，不替代真实 Campaign、GL 裁剪、BMFont、DPI、输入命中与性能验收。
- 实机截图：README 首页、行情热力图、公司页和大舷窗必须与当前主线 UI 同步重拍；历史版本预览目录已删除，旧实机图不得冒充当前界面。

## 参考依据

本次框体和控件只采用满足“高 star、近一年活跃”的开源项目行为与布局：

- `arwes/arwes`（MIT，`bdbaa032`）：八边形/非对称切角框体、短结构边线。
- `joeynyc/hermes-hudui`（MIT，`ad8d05be`）：实心平直面板、硬边分隔与紧凑标题区。
- `adobe/react-spectrum`（Apache-2.0，`5b5b089c`）：SegmentedControl 单一轨道、透明选项和共享滑块。
- `radix-ui/primitives`（MIT，`c86dc05e`）：ToggleGroup 单选语义与 roving focus。
- `carbon-design-system/carbon`（Apache-2.0，`af9ad5b4`）：ContentSwitcher 分组边界和选中态层级。
- `apache/echarts`（Apache-2.0，`61b75dc7`，68k+ star，近一年活跃）：squarified treemap 的权重面积、排序与小型节点文字裁剪边界。
- `tradingview/lightweight-charts`（Apache-2.0，`f095ffc3`，18k+ star，近一年活跃）：金融方向色、离散色阶与色块文字对比原则。

## 浅色主题 / Light Theme

### 简体中文 / zh-Hans

<details open>
<summary>交易与行情</summary>

### 交易终端
![交易终端](light/zh-Hans/trading.png)

### 行情列表
![行情列表](light/zh-Hans/markets-list.png)

### 行情分组
![行情分组](light/zh-Hans/markets-grouped.png)

### 行业热力图
![行业热力图](light/zh-Hans/markets-heatmap.png)

### 公司热力图
![公司热力图](light/zh-Hans/markets-heatmap-companies.png)

### 板块排行浮层
![板块排行浮层](light/zh-Hans/markets-ranking-sectors.png)

### 公司排行浮层
![公司排行浮层](light/zh-Hans/markets-ranking-companies.png)

</details>

<details>
<summary>订单与账户</summary>

### 活动订单
![活动订单](light/zh-Hans/orders-active.png)

### 订单历史
![订单历史](light/zh-Hans/orders-history.png)

### 账户总览
![账户总览](light/zh-Hans/account-ledger.png)

### 成交记录
![成交记录](light/zh-Hans/account-fills.png)

### 风险事件
![风险事件](light/zh-Hans/account-risk-events.png)

### 交易日历
![月历金额](light/zh-Hans/account-calendar-month-amount.png)

![月历百分比](light/zh-Hans/account-calendar-month-percent.png)

![年历金额](light/zh-Hans/account-calendar-year-amount.png)

![年历百分比](light/zh-Hans/account-calendar-year-percent.png)

</details>

<details>
<summary>公司研究</summary>

### 公司概览
![公司概览](light/zh-Hans/company-overview.png)

### 经营资产
![经营资产](light/zh-Hans/company-operations.png)

### 财务
![财务](light/zh-Hans/company-financials.png)

### 股东股本
![股东股本](light/zh-Hans/company-ownership.png)

### 公司资讯
![公司资讯](light/zh-Hans/company-news.png)

### 公司新闻详情
![公司新闻详情](light/zh-Hans/company-news-detail.png)

英文：![Company news detail](light/en-US/company-news-detail.png)

### 候选公司
![候选公司](light/zh-Hans/company-candidate.png)

### 势力筛选浮窗
![势力筛选浮窗](light/zh-Hans/company-filter-faction.png)

### 行业筛选浮窗
![行业筛选浮窗](light/zh-Hans/company-filter-industry.png)

</details>

<details>
<summary>迁移、输入与观景台</summary>

### 公司身份迁移
![公司身份迁移](light/zh-Hans/company-migration.png)

### 迁移阻断
![迁移阻断](light/zh-Hans/company-migration-blocked.png)

### 迁移失败
![迁移失败](light/zh-Hans/company-migration-failed.png)

### 数值输入
![数值输入](light/zh-Hans/input.png)

### 退出计划
![退出计划](light/zh-Hans/exit-plan.png)

### 观景台大舷窗
![大舷窗](light/zh-Hans/porthole.png)

</details>

### English / en-US

<details open>
<summary>Trading and markets</summary>

### Trading terminal
![Trading terminal](light/en-US/trading.png)

### Market list
![Market list](light/en-US/markets-list.png)

### Grouped markets
![Grouped markets](light/en-US/markets-grouped.png)

### Sector heatmap
![Sector heatmap](light/en-US/markets-heatmap.png)

### Company heatmap
![Company heatmap](light/en-US/markets-heatmap-companies.png)

### Sector ranking overlay
![Sector ranking overlay](light/en-US/markets-ranking-sectors.png)

### Company ranking overlay
![Company ranking overlay](light/en-US/markets-ranking-companies.png)

</details>

<details>
<summary>Orders and account</summary>

### Active orders
![Active orders](light/en-US/orders-active.png)

### Order history
![Order history](light/en-US/orders-history.png)

### Account overview
![Account overview](light/en-US/account-ledger.png)

### Fills
![Fills](light/en-US/account-fills.png)

### Risk events
![Risk events](light/en-US/account-risk-events.png)

### Trading calendar
![Calendar month amount](light/en-US/account-calendar-month-amount.png)

![Calendar month percent](light/en-US/account-calendar-month-percent.png)

![Calendar year amount](light/en-US/account-calendar-year-amount.png)

![Calendar year percent](light/en-US/account-calendar-year-percent.png)

</details>

<details>
<summary>Company research</summary>

### Company overview
![Company overview](light/en-US/company-overview.png)

### Operations and assets
![Operations and assets](light/en-US/company-operations.png)

### Financials
![Financials](light/en-US/company-financials.png)

### Share structure
![Share structure](light/en-US/company-ownership.png)

### Company news
![Company news](light/en-US/company-news.png)

### Company news detail
![Company news detail](light/en-US/company-news-detail.png)

中文：![公司新闻详情](light/zh-Hans/company-news-detail.png)

### Candidate company
![Candidate company](light/en-US/company-candidate.png)

### Faction filter popover
![Faction filter popover](light/en-US/company-filter-faction.png)

### Industry filter popover
![Industry filter popover](light/en-US/company-filter-industry.png)

</details>

<details>
<summary>Migration, input, and observation deck</summary>

### Company identity migration
![Company identity migration](light/en-US/company-migration.png)

### Migration blocked
![Migration blocked](light/en-US/company-migration-blocked.png)

### Migration failed
![Migration failed](light/en-US/company-migration-failed.png)

### Numeric input
![Numeric input](light/en-US/input.png)

### Exit plan
![Exit plan](light/en-US/exit-plan.png)

### Observation deck porthole
![Porthole](light/en-US/porthole.png)

</details>

## 深色主题 / Dark Theme

### 简体中文 / zh-Hans

<details open>
<summary>交易与行情</summary>

### 交易终端
![交易终端](dark/zh-Hans/trading.png)

### 行情列表
![行情列表](dark/zh-Hans/markets-list.png)

### 行情分组
![行情分组](dark/zh-Hans/markets-grouped.png)

### 行业热力图
![行业热力图](dark/zh-Hans/markets-heatmap.png)

### 公司热力图
![公司热力图](dark/zh-Hans/markets-heatmap-companies.png)

### 板块排行浮层
![板块排行浮层](dark/zh-Hans/markets-ranking-sectors.png)

### 公司排行浮层
![公司排行浮层](dark/zh-Hans/markets-ranking-companies.png)

</details>

<details>
<summary>订单与账户</summary>

### 活动订单
![活动订单](dark/zh-Hans/orders-active.png)

### 订单历史
![订单历史](dark/zh-Hans/orders-history.png)

### 账户总览
![账户总览](dark/zh-Hans/account-ledger.png)

### 成交记录
![成交记录](dark/zh-Hans/account-fills.png)

### 风险事件
![风险事件](dark/zh-Hans/account-risk-events.png)

### 交易日历
![月历金额](dark/zh-Hans/account-calendar-month-amount.png)

![月历百分比](dark/zh-Hans/account-calendar-month-percent.png)

![年历金额](dark/zh-Hans/account-calendar-year-amount.png)

![年历百分比](dark/zh-Hans/account-calendar-year-percent.png)

</details>

<details>
<summary>公司研究</summary>

### 公司概览
![公司概览](dark/zh-Hans/company-overview.png)

### 经营资产
![经营资产](dark/zh-Hans/company-operations.png)

### 财务
![财务](dark/zh-Hans/company-financials.png)

### 股东股本
![股东股本](dark/zh-Hans/company-ownership.png)

### 公司资讯
![公司资讯](dark/zh-Hans/company-news.png)

### 公司新闻详情
![公司新闻详情](dark/zh-Hans/company-news-detail.png)

英文：![Company news detail](dark/en-US/company-news-detail.png)

### 候选公司
![候选公司](dark/zh-Hans/company-candidate.png)

### 势力筛选浮窗
![势力筛选浮窗](dark/zh-Hans/company-filter-faction.png)

### 行业筛选浮窗
![行业筛选浮窗](dark/zh-Hans/company-filter-industry.png)

</details>

<details>
<summary>迁移、输入与观景台</summary>

### 公司身份迁移
![公司身份迁移](dark/zh-Hans/company-migration.png)

### 迁移阻断
![迁移阻断](dark/zh-Hans/company-migration-blocked.png)

### 迁移失败
![迁移失败](dark/zh-Hans/company-migration-failed.png)

### 数值输入
![数值输入](dark/zh-Hans/input.png)

### 退出计划
![退出计划](dark/zh-Hans/exit-plan.png)

### 观景台大舷窗
![大舷窗](dark/zh-Hans/porthole.png)

</details>

### English / en-US

<details open>
<summary>Trading and markets</summary>

### Trading terminal
![Trading terminal](dark/en-US/trading.png)

### Market list
![Market list](dark/en-US/markets-list.png)

### Grouped markets
![Grouped markets](dark/en-US/markets-grouped.png)

### Sector heatmap
![Sector heatmap](dark/en-US/markets-heatmap.png)

### Company heatmap
![Company heatmap](dark/en-US/markets-heatmap-companies.png)

### Sector ranking overlay
![Sector ranking overlay](dark/en-US/markets-ranking-sectors.png)

### Company ranking overlay
![Company ranking overlay](dark/en-US/markets-ranking-companies.png)

</details>

<details>
<summary>Orders and account</summary>

### Active orders
![Active orders](dark/en-US/orders-active.png)

### Order history
![Order history](dark/en-US/orders-history.png)

### Account overview
![Account overview](dark/en-US/account-ledger.png)

### Fills
![Fills](dark/en-US/account-fills.png)

### Risk events
![Risk events](dark/en-US/account-risk-events.png)

### Trading calendar
![Calendar month amount](dark/en-US/account-calendar-month-amount.png)

![Calendar month percent](dark/en-US/account-calendar-month-percent.png)

![Calendar year amount](dark/en-US/account-calendar-year-amount.png)

![Calendar year percent](dark/en-US/account-calendar-year-percent.png)

</details>

<details>
<summary>Company research</summary>

### Company overview
![Company overview](dark/en-US/company-overview.png)

### Operations and assets
![Operations and assets](dark/en-US/company-operations.png)

### Financials
![Financials](dark/en-US/company-financials.png)

### Share structure
![Share structure](dark/en-US/company-ownership.png)

### Company news
![Company news](dark/en-US/company-news.png)

### Company news detail
![Company news detail](dark/en-US/company-news-detail.png)

中文：![公司新闻详情](dark/zh-Hans/company-news-detail.png)

### Candidate company
![Candidate company](dark/en-US/company-candidate.png)

### Faction filter popover
![Faction filter popover](dark/en-US/company-filter-faction.png)

### Industry filter popover
![Industry filter popover](dark/en-US/company-filter-industry.png)

</details>

<details>
<summary>Migration, input, and observation deck</summary>

### Company identity migration
![Company identity migration](dark/en-US/company-migration.png)

### Migration blocked
![Migration blocked](dark/en-US/company-migration-blocked.png)

### Migration failed
![Migration failed](dark/en-US/company-migration-failed.png)

### Numeric input
![Numeric input](dark/en-US/input.png)

### Exit plan
![Exit plan](dark/en-US/exit-plan.png)

### Observation deck porthole
![Porthole](dark/en-US/porthole.png)

</details>
