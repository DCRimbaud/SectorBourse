# 配置与存档

适用范围：股票交易 1.0 的玩家配置、配置作用域与 Campaign 存档。

## 1. 配置入口

- 游戏内配置通过 LunaLib 提供；LunaLib（及其依赖 LazyLib）是硬前置。
- 默认值保存在模组目录的 `data/config/sector_bourse/settings.json`。
- 玩家不需要为了正常游玩修改 JSON；无法在界面修改的旧字段只用于兼容或高级选项。
- 配置值必须有合法范围；非法值会拒绝、钳制或回退为默认值，并在诊断中给出原因。

## 2. 配置作用域

### 可即时修改的显示与界面选项

| 配置 | 作用 |
|---|---|
| `display.language` | 界面语言（自动 / 英文 / 简体中文） |
| `display.directionColorConvention` | 涨跌方向配色口径（中国市场红涨绿跌 / 国际市场绿涨红跌） |
| `display.abbreviateLargeCreditAmounts` | 大额信用点缩写显示 |
| `display.initialWorkspace` | 启动后默认工作区 |
| `display.visibleOrderLimit` / `visibleFillLimit` / `visibleMarketLimit` / `visibleIndustryLimit` | 列表可见条数 |
| `display.industryNamesPerMarketLimit` | 每个市场显示的行业名数量 |
| `display.showEconomyPreview` / `showParticipantAttribution` | 是否展示经济预览与参与者归因 |
| `display.reduceMotion` | 降低动画/动态效果 |
| `display.developerMode` / `uiLoggingEnabled` / `uiLoggingDetailed` | 诊断与日志开关（普通玩家可保持关闭） |
| `wallet.extendCreditLimitTo64Bit` | 允许钱包信用点上限扩展到 64 位范围 |

### 交易与账户默认值

| 配置 | 作用 |
|---|---|
| `trading.walletDepositCredits` / `walletWithdrawalCredits` | 存入/取出的默认金额 |
| `trading.primaryOrderQuantity` / `secondaryOrderQuantity` | 下单常用数量快捷值 |
| `trading.marginLongEnabled` / `shortSellingEnabled` | 是否开放保证金多头 / 做空入口 |
| `trading.maximumLeverage` | 玩家可用最大杠杆（发布默认 `2.0x`，可放宽至 `5.0x`；权威硬上限 `5.0x`） |
| `trading.defaultTimeInForce` | 默认有效期（`GTC` 或 `DAY`） |
| `trading.stopLossPercent` / `stopProtectionPercent` | 基础止损与价格保护的默认百分比 |
| `orders.maximumActiveOrdersPerAccount` | 每账户活动订单上限（默认 `20`） |

### 开局冻结的新档参数

以下参数在 Campaign 开局时写入新档配置并冻结；修改配置不会回溯已存在存档：

- `market.ticksPerDay`（当前固定为 `1`）、`market.boardLotSize`（每手数量）；
- `company.bootstrapSharesOutstandingBillions`、`bootstrapFallbackPriceCredits`；
- `market.multiInstrumentEnabled`、`market.maximumInstrumentCount`；
- 公司投影政策与估值政策（`minimumMarketCapCredits`、`maximumMarketCapCredits` 及相关策略版本）。

新档默认值：初始市值锚点约 `63 亿..200 亿` 信用点，bootstrap 股本 `1000 万股`，
fallback 价格 `1,000` 信用点，每手 `100` 股。

### 公司命名与候选

- `company.displayNameOverridesZh` / `displayNameOverridesEn` 可覆盖公司显示名；
- `companyNames.*` 可指定玩家势力在不同经济类别的默认公司名；
- `company.includePlayerOwned`、`includeNonFunctional`、`includeBuilding`、`includeUpgrading`
  控制哪些玩家/公司类型进入候选目录。
- 更名只影响显示名，不改变稳定公司身份、持仓归属或历史。
- 本模组随包发布的 `company_catalog.d/*.csv` 由固定清单读取并在外部文件缺失时回退；第三方 Mod
  可在自身根目录提供 `data/config/sector_bourse/company_catalog.d/<ModId>.csv`，也兼容 Mod ID
  小写以及空格转 `-`/`_` 的确定性文件名。运行时不枚举目录，未启用 Mod 的文件不参与合并。
- 分片行内 `SourceModId` 是决定公司身份与可移植编号的规范值，不随启用 Mod ID 的大小写、空格或标点
  改写。加载先精确匹配，精确无命中时才按 NFKC、小写并仅保留 Unicode 字母数字的 key 唯一匹配；
  启用 Mod ID 或候选规范来源出现歧义时记录警告并跳过，不执行编辑距离猜测。

### 当前不提供的配置

- 不提供“执行难度”、市场深度、参与率、价差或订单冲击倍率等覆盖项。
- 基金、期货、指数与其他商品的正式交易入口不进入股票 1.0 配置。
- `settings.json` 中仍保留的 `testing`、`index`、`contracts` 等条目用于兼容、测试或只读投影，
  不构成股票 1.0 的正式交易入口。
- 延期或未定案功能没有占位开关。

## 3. 存档与重载

- Campaign 保存由模组快照与游戏存档流程共同完成；所有市场、账户、订单、公司、历史与分红相关状态
  在保存与读档后必须保持同一版本与同一身份。
- 保存前会校验状态完整性；写入失败时保留上一份完整快照，不发布半成品。
- 读档、重试或重复触发同一业务操作不会重复成交、重复收费、重复分红或重复释放预占。
- 存档中的公司名、Ticker、股本、持仓与价格不会被新配置追溯改写；旧档保持原有数值与身份。
- 重新读档后，未知标的、失效公司或不支持的版本进入显式只读、不可交易状态，并给出明确原因。

## 4. 旧档与兼容

- 旧档通过隔离的只读导入与迁移步骤进入当前格式；原始旧数据不被直接改写。
- 损坏、截断、未知版本、非规范编码或来源不一致的存档会被拒绝载入，不会猜测或修补半份状态。
- 兼容性以版本化快照与规范哈希保证；新版本不能在不说明原因的情况下悄悄改变旧档含义。

## 5. 失败与恢复

- 存档/读档失败、写入中断或校验失败时保留最后一份可读状态，禁用会扩大损坏的写入。
- 账户、订单与风险在恢复期间保持只读；完成显式确认或恢复后才能继续交易。
- 诊断页显示只读的数据来源、降级原因与可导出的诊断信息；普通页面只显示玩家可理解的失败原因。
