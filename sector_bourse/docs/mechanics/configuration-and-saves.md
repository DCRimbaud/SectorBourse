# 配置与存档

适用范围：股票交易 1.0 的玩家配置、配置作用域与 Campaign 存档。

**先记住**：游戏内优先使用 LunaLib 修改配置；可即时生效的显示/交易默认值不需要改文件。开局冻结参数只对新 Campaign 生效，修改旧档不会回溯改写历史。测试阶段请先备份存档。

## 1. 配置入口

- 游戏内配置通过 LunaLib 提供；LunaLib（及其依赖 LazyLib）是硬前置。
- 默认值保存在模组目录的 `data/config/sector_bourse/settings.json`。
- 玩家的个性化设置在 LunaLib 的保存配置中持久化，不写回 Mod 安装目录；更新 Mod 时不需要手工合并玩家设置。
- 玩家不需要为了正常游玩修改 JSON；无法在界面修改的旧字段只用于兼容或高级选项。
- 配置值必须有合法范围；非法值会拒绝、钳制或回退为默认值，并在诊断中给出原因。

## 2. 配置作用域

### 可即时修改的显示与界面选项

| 配置 | 作用 |
|---|---|
| `display.language` | 兼容保留的内部回退项；默认 `auto` 跟随游戏区域与本地化包声明，LunaLib 不提供单独语言选择 |
| `display.directionColorConvention` | 涨跌方向配色口径（中国市场红涨绿跌 / 国际市场绿涨红跌） |
| `display.abbreviateLargeCreditAmounts` | 大额信用点缩写显示 |
| `display.initialWorkspace` | 启动后默认工作区 |
| `display.visibleOrderLimit` / `visibleFillLimit` / `visibleMarketLimit` / `visibleIndustryLimit` | 列表可见条数 |
| `display.industryNamesPerMarketLimit` | 每个市场显示的行业名数量 |
| `display.showEconomyPreview` / `showParticipantAttribution` | 是否展示经济预览与参与者归因 |
| `display.reduceMotion` | 降低动画/动态效果 |
| `display.developerMode` / `uiLoggingEnabled` / `uiLoggingDetailed` | 诊断与日志开关（普通玩家可保持关闭） |
| `display.marketDatasetRecordingEnabled` | 独立控制训练数据集录制；只在游戏保存成功后写入当前战役的共享训练归档 |
| `wallet.extendCreditLimitTo64Bit` | 允许钱包信用点上限扩展到 64 位范围 |

### 交易与账户默认值

| 配置 | 作用 |
|---|---|
| `trading.walletDepositCredits` / `walletWithdrawalCredits` | 存入/取出的默认金额 |
| `trading.primaryOrderQuantity` / `secondaryOrderQuantity` | 下单常用数量快捷值 |
| `trading.marginLongEnabled` / `shortSellingEnabled` | 是否开放保证金多头 / 做空入口 |
| `trading.maximumLeverage` | 玩家可用最大杠杆（发布默认 `5.0x`，可在 `1.0x`–`10.0x` 内调整；权威硬上限 `10.0x`） |
| `trading.defaultTimeInForce` | 默认有效期（`GTC` 或 `DAY`） |
| `trading.stopLossPercent` / `stopProtectionPercent` | 基础止损与价格保护的默认百分比 |
| `orders.maximumActiveOrdersPerAccount` | 每账户活动订单上限（默认 `20`） |

### 开局冻结的新档参数

以下参数在 Campaign 开局时写入新档配置并冻结；修改配置不会回溯已存在存档：

- `market.ticksPerDay`（当前固定为 `1`）、`market.boardLotSize`（每手数量）；
- `company.bootstrapSharesOutstandingBillions`、`bootstrapFallbackPriceCredits`；
- `market.multiInstrumentEnabled`、`market.maximumInstrumentCount`；
- 公司投影政策与估值政策（`minimumMarketCapCredits`、`maximumMarketCapCredits` 及相关策略版本）。

新档默认值：最低市值底价 `63 亿` 信用点，bootstrap 股本 `1000 万股`，fallback 价格
`1,000` 信用点，每手 `100` 股。基本面按经营规模 `0.9` 次幂平滑增长，不再设置
`200 亿` 经济上限；`bootstrapMaximumMarketCapBillions` 默认 `1000000` 只作为技术安全阀。

### 公司命名与候选

- `company.displayNameOverridesZh` / `displayNameOverridesEn` 可覆盖公司显示名；
- `companyNames.*` 可指定玩家势力的语义行业公司名；其中四个现行宽类键会映射到对应语义行业公司，`playerFrontier` 已退役并返回警告；
- `company.includePlayerOwned`、`includeNonFunctional`、`includeBuilding`、`includeUpgrading`
  控制哪些玩家/公司类型进入候选目录。
- 玩家公开市场公司与 NPC 公司同权参与生命周期；`includePlayerOwned` 默认开启，关闭后玩家公司不会进入公司候选/生命周期投影。
- 更名只影响显示名，不改变稳定公司身份、持仓归属或历史。
- 运行时自动命名把势力名称与背景描述作为高权重核心证据、当前产业标签作为低权重运营证据；候选组合必须语义相关且不互相重复，类别缺少对应证据时回退到通用公司形式。国际化品牌词根在同等语义分下优先，避免使用过时地貌或作坊式构词。
- 本模组随包发布的 `company_catalog.d/*.csv` 由固定清单读取并在外部文件缺失时回退；第三方 Mod
  可在自身根目录提供 `data/config/sector_bourse/company_catalog.d/<ModId>.csv`，也兼容 Mod ID
  小写以及空格转 `-`/`_` 的确定性文件名。运行时不枚举目录，未启用 Mod 的文件不参与合并。
- 分片行内 `SourceModId` 是决定公司身份与可移植编号的规范值，不随启用 Mod ID 的大小写、空格或标点
  改写。加载先精确匹配，精确无命中时才按 NFKC、小写并仅保留 Unicode 字母数字的 key 唯一匹配；
  启用 Mod ID 或候选规范来源出现歧义时记录警告并跳过，不执行编辑距离猜测。

### 当前不提供的配置

- 不提供“执行难度”、市场深度、参与率、价差或订单冲击倍率等覆盖项。
- 基金、期货、指数与其他商品的正式交易入口不进入股票 1.0 配置；势力指数与行业指数计划在 `1.2` 实现。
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

- 当前游戏内生产读档只接受通过 ABI121 恢复的当前单键快照；读取后先完成完整的 envelope、版本、哈希、域状态和规范重编码校验，再创建可写运行时。
- 仓库包含隔离的旧数据导入与预检模块，用于兼容研究、迁移计划和定向回归；当前加载流程不会把未知旧格式当成当前快照，也不会在加载时静默重写原值。
- 损坏、截断、未知版本、非规范编码、来源不一致或规范重编码不一致的存档会被拒绝载入，不会猜测或修补半份状态。
- 兼容性以版本化快照与规范哈希保证；需要迁移格式或公司目录身份时，应走显式迁移方案与验证，而不是在读取失败后自动降级。

## 5. 失败与恢复

- 存档/读档失败、写入中断或校验失败时保留最后一份可读状态，禁用会扩大损坏的写入。
- 账户、订单与风险在恢复期间保持只读；完成显式确认或恢复后才能继续交易。
- 诊断页显示只读的数据来源、降级原因与可导出的诊断信息；普通页面只显示玩家可理解的失败原因。

### 训练数据与存档绑定

- 训练采集不使用业务快照的 `generationId` 充当跨存档身份；每个存档在 `persistent-data` 中维护独立的
  非业务元数据键 `sector_bourse.dataset_scope.v1`，只用于把同一战役的多次保存归入同一训练
  作用域。新开局会生成新的 `ds-...`；复制存档或“另存为”保留原作用域，因而仍视为同一战役。
- 数据集写入独立于存档槽的共享目录：
  `<saves>/sector_bourse_training/<scopeId>/market-dataset-v1/`；公司停产观察位于同级
  `company-disruption-observation-v1/`。作用域根中的 `training-archive.json` 保存稳定
  `datasetScopeId`，即使整个文件夹被改名或复制，导出器仍能识别原战役。
- 自动保存、手动保存、“另存为”、覆盖旧档和换用多个存档槽都只向同一作用域归档追加；删除某个
  存档槽、重开新档或只复制分享 `sector_bourse_training/<scopeId>` 都不会丢掉归档本身。多个战役
  可以并存于同一个 `sector_bourse_training` 根目录，导出时按作用域隔离。
- 启用 `display.marketDatasetRecordingEnabled` 的旧存档首次读入且尚无作用域键时，会自动补建作用域；
  已经带有作用域键的同一存档再次读档不会重复排队当日观察，避免同日交易后再保存触发伪分支冲突。
- 日常推进只在内存排队，成功保存后的 `afterGameSave` 才整批写入；保存失败、退出未保存或进程崩溃会丢弃
  未落盘队列。关闭采集开关只丢弃待写队列，不删除既有的已保存文件。
- 观察文件按“移除 `recordedAt` 后的完整文档内容”生成 SHA-256 指纹并写入不可变文件名。
  重复读档、复制同一归档或重复保存同一状态会自动去重；同一 `generation/day/tick` 出现不同内容时
  会保存为不同文件，因此回档重玩形成的多条时间线不会互相覆盖，也不会因同名冲突停止录制。
- 导出器使用 `previousDaySummaryHash -> snapshotHash` 重建分支。默认导出最新末端路径；显式
  `--branch-policy all` 才把每个末端路径作为独立序列，具体命令和边界见
  [训练数据导出与归档](../../tools/training/README.md)。
- 旧版本位于 `<save>/sector_bourse/datasets/<scopeId>/` 的数据不会在运行时自动搬移，也不会
  被删除；可用 `tools/training/collect_training_archive.py` 按内容去重合并到共享归档。
  新版本运行时不会把旧存档槽目录当作写入目标，避免再次把同一战役拆回多个存档槽。

## 6. 建议的配置流程

1. 正常游玩前，在 LunaLib 里确认涨跌配色、终端外观、大额缩写、初始工作区、交易默认数量与诊断开关；界面语言自动跟随游戏，不在本模组面板单独选择，列表密度由终端布局固定。
2. 使用保证金或做空前，确认 `trading.marginLongEnabled`、`shortSellingEnabled` 与 `maximumLeverage`；
   测试版默认上限与权威硬上限以游戏内界面显示为准。
3. 想自定义玩家公司名时，修改 `companyNames.*` 或显示名覆盖；只影响显示，不影响稳定 ID。
4. 修改 `market.*`、`company.bootstrap*` 等开局参数后，需要新开 Campaign 才会完整生效。
5. 遇到配置无效时，查看启动日志和诊断页；不要通过反复覆盖安装目录来“修配置”。

## 7. 存档行为清单

| 场景 | 行为 |
|---|---|
| 正常保存/自动保存 | 将市场、账户、订单、公司、历史、分红等状态写入版本化快照，并校验完整性 |
| 保存中断/失败 | 保留上一份完整快照，不发布半成品；失败原因进入诊断 |
| 读档/重放 | 同一业务键只应用一次；不会重复成交、重复收费、重复分红或重复释放预占 |
| 读档后版本不匹配 | fail closed，不猜测修补，也不把失败快照自动替换成新档 |
| 旧档与迁移模块 | 隔离模块可执行预检、导入与迁移回归；当前生产读档不自动猜测旧格式 |
| 模组集合变化 | 未知公司/标的进入显式只读不可交易状态，不把不同身份悄悄合并 |

## 8. 相关文档

- 安装与技能入口：[三分钟上手](getting-started.md)
- 公司目录 CSV 格式：[公司目录与第三方 Mod 扩展](../development/modding-extension.md)
- Mod 元数据与语言包：[Mod 元数据与双语安装包](../modding/mod-metadata.md)
- 经济数据如何进入公司：[经济如何变成市场](economy-to-market.md)
