# 公司生命周期与财务投影

本页说明公司如何从游戏经济观察进入 Rust 生命周期、如何上市/退市，以及玩家公司为何与 NPC 公司同权。玩家向摘要见 [公司与公开信息](../mechanics/companies-and-information.md)。

## 1. 公司身份与目录

公司身份由稳定字段推导，不由显示名决定：

- `CompanyAggregationKindV1`：如 `FactionSectorConsortium`、`CatalogPortableCompany`、`IndependentMarketCompany`。
- `factionId` / `normalizedSector`：所属势力与规范行业。
- `CompanyId` / `ProfileId` / `Ticker` / 显示名：来自 `company_catalog.d/*.csv` 或运行时投影。

目录公司通过 `CompanyCatalogV1` 提供可移植身份。没有目录身份的经济投影仍可按通用身份存在，但不会凭空变成目录挂牌公司。CSV 格式和匹配规则见 [Mod 扩展指南](modding-extension.md)。

## 2. 从观察到公司状态

```
GameMarketObservation / GameIndustryObservation
        │  (Java 主线程冻结)
        ▼
Rust EconomyObservationClassification
        │  行业角色 + 归属键
        ▼
EconomyCompanyProjectionV1
        │  按公司聚合来源、收入、维护、停产证据
        ▼
CompanyMarketObservationV1[]  ->  CompanyLifecycleEngineV1
```

关键字段：

- 所有权：`CompanyMarketOwnership::{Npc, Player, Unknown}`。
- 可见性：`CompanyMarketVisibility::{Visible, Hidden, Temporary, Story}`。
- 分类/覆盖：`sector_classified`、`coverage`（单位 ppm）。
- 经营：`economic_flow_proxy`、`asset_proxy`、`readable`、`active_economy`。
- 来源：经营来源、其分类哈希、玩家所有权与功能性/停产状态。

完整扫描的删除证据来自原始可见市场集合，而不是公司投影后的观察集合。历史覆盖市场若不再属于本公司但仍全局存在（被其它势力/公司接手，或暂时不满足投影资格），会从本公司覆盖中移除；只有带删除证据的市场才进入缺失候选，并在连续完整缺失达到墓碑窗口后从覆盖中剔除，剩余市场再重新聚合。不完整采集以部分扫描批次记录，不推进任何公司生命周期状态。

### 玩家公司路径

1. `project_economy_company_observations` 对玩家市场保留 `ownerFactionId = Some(faction_id)`，只把 `ownership` 标为 `Player`；不再清空归属势力。
2. `CompanyLifecycleEngineV1::observe_inner` 对新建公司允许 `Npc | Player` 且 `Visible` 的观察进入新公司分组（`Unknown` 和隐藏市场不入新组）。
3. 聚合函数使用 `eligible_for_default_company_aggregation`：玩家与 NPC 的可见、可读、活跃市场同权计算覆盖与经营代理。
4. 生命周期阻断项不再因 `Player` 所有权插入 `PlayerOwnedMarket`；旧快照里已持久化的该枚举值仍能读写，但下一轮完整观察会按当前规则重算阻断项。
5. 玩家资源行业（`mining/refining/energy_processing`）映射到目录类别 `resources` 下的具体语义行业公司，例如采矿默认条目为 `company.sector.player.mining`（织岩资源集团 / WRG）；旧宽类默认公司行已移除。
6. 玩家拥有公司不等于玩家持有其股份；发行、交易与持仓仍是账户侧独立事实。

### 移动市场与舰载殖民地

移动市场会随存船、取船、关闭或跨星系移动进入和离开经济系统，不能被当成固定市场覆盖：

- Java 宿主观察只依据公开关系识别：市场主实体是 `CampaignFleetAPI`，或玩家拥有且玩家舰队当前直接挂载该市场；不匹配任何 Mod ID、船体 ID 或星系坐标。
- 识别出的市场 ID 会从固定公司观察、首日初始化、覆盖率、停产证据与上市/退市证据中拆出；因此移动市场不能创建公司，也不能单独满足上市覆盖率。固定批次原本覆盖的市场若本次被识别为移动市场，仍保留在完整原始观察集合中，不会被写成全网删除。
- 移动来源可单独接受 `INDUSTRY` 与 `STRUCTURE`；这不会全局扩大固定市场的 `eligibleKinds`。移动投影只匹配固定批次中已经存在的公司，并进一步只对变更前后都处于 `listed` 状态且规范行业一致的公司生效。
- `mobile-operating-v1` 将活跃来源的经营流与资产代理先按 `25%` 权重进入目标，逐日以 `12.5%` 平滑逼近，最终计入公司经营额的增量不得超过当日固定经营额的 `35%`。来源消失后先经历 `5` 天冻结宽限，再在 `60` 天窗口内平滑退役；重新出现会从冻结值继续，不重置来源身份。
- 账本随公司日快照持久化并参与规范哈希；读档、回放、同一观察重复提交或移动市场重新出现都不会重复累计。移动经营贡献只影响已上市公司的财务与基本面输入，不改变其覆盖率、生命周期阻断项、代次或固定来源列表。

## 3. 生命周期策略

`bootstrap_npc_equity_lifecycle_policy_v1` 当前写死的策略参数（发布前冻结在快照/事件哈希中）：

| 策略字段 | 当前值 | 含义 |
|---|---:|---|
| `companyListingMinCompleteScans` | `1` | 上市至少完整扫描次数 |
| `companyListingMinEconomicFlowProxy` | `0` | 经营流最低门槛 |
| `companyListingMinAssetProxy` | `0` | 资产最低门槛 |
| `companyListingMinSectorCoverage` | `1_000_000 ppm`（100%） | 覆盖度要求 |
| `independentMarketSplitEnabled` | `false` | 不按独立市场拆分公司 |
| `partialHistoryMinValidScans` | `1` | 进入部分历史 |
| `matureHistoryMinValidScans` | `2` | 进入成熟历史；在此之前 `HistoryNotMature` 阻断上市 |
| `staleAfterGameDays` | `365` | 观测过期窗口 |
| `tombstoneConsecutiveCompleteMissingScans` | `2` | 连续缺失并带删除证据后确认 tombstone |
| `ownershipResolutionStableScans` | `1` | 所有权审查稳定窗口 |
| `rebirthConsecutiveCompleteScans` | `2` |  rebirth 确认窗口 |
| `suspensionCoverageThreshold` | `500_000 ppm`（50%） | 停牌覆盖阈值 |
| `delistReviewCoverageThreshold` | `200_000 ppm`（20%） | 退市审查覆盖阈值 |
| `delistReviewConsecutiveCompleteScans` | `2` | 退市审查连续扫描数 |

策略哈希参与状态/事件证据；更改策略需要通过版本化迁移，而不是静默改写旧档含义。

## 4. 状态机与阻断项

主要生命周期：

- `Active`：正常报价与交易；满足上市条件则 `listed=true`。
- `DelistPending`：市场替换/删除证据触发终止结算准备，阻止新风险。
- `Suspended`：覆盖度低等风险条件下停止新增风险，已有持仓按规则处理。
- `Settled`：终止结算一次性闭合账户与账本。

阻断项集合来自 `lifecycle_blockers`：

- `NonPublicMarket`、`UnclassifiedIndustry`、`InsufficientCompleteWindow`；
- `InsufficientEconomicFlow`、`InsufficientAssetProxy`、`InsufficientSectorCoverage`；
- `QualityNotValid`、`HistoryNotMature`、`OwnershipReview`、`MarketMissing`；
- `InstrumentSuspended`、`DelistPending`、`Settled`；
- `PlayerOwnedMarket` 仅保留为旧快照兼容枚举，当前不再由玩家所有权生成。

所有权证据发生变化时，公司进入 `OwnershipReview` 并在完整观察窗口内暂停上市资格；当所有权证据连续稳定达到 `ownershipResolutionStableScans` 后，下一次完整观察会自动解除审查并重新计算阻断项与上市状态，不再需要外部手动解除命令。旧存档中已持久化的 `OwnershipReview` 与 `PlayerOwnedMarket` 会在后续完整观察中按当前规则重算。

上市条件（`listed_after`）：阻断项为空，完整扫描、覆盖、经营流、资产四项均达到策略阈值。

### 动态入市与再上市

- 宿主下一交易日原始观察同时携带现有市场标的和 bootstrap 计划中的上市公司候选；Rust 只接受生命周期为 `listed && Active && Present` 且尚未存在于市场 lane 的候选。未上市候选被过滤，不会生成可交易通道。
- 新上市公司在下一次开日创建唯一市场 lane，沿用同一市场现有 lane 的交易单位与冲击约束；价格历史、日内历史、熔断状态、借券池和数据集随原子提交同步建立。
- 停牌、退市审查和已结算状态的现有 lane 在开日被强制转为冻结/停牌，禁止新增风险；`DelistPending` 的市场保留最后参考价用于终止结算。
- 已结算工具在旧市场重新出现完整、健康且分类覆盖达标的观察后，以 `generation + 1` 开始新一代上市历史；第一次完整观察解除 `Settled` 终态但仍受 `HistoryNotMature` 阻断，第二次完整观察才重新上市。再次上市复用原 `instrumentId`，不会重复创建第二只股票，也不会清除旧结算事件与账务证据。

## 5. 时间线与示例

以玩家采矿公司为例：

1. 第 N 日第一次完整观察：公司状态建立，`validObservationWindows=1`、`HistoryMaturity=PartialHistory`，被 `HistoryNotMature` 阻断，`listed=false`。
2. 第 N+1 日第二次完整观察：`validObservationWindows=2`、`HistoryMaturity=Mature`，阻断项清空后自动 `CompanyListed`，`listed=true`。
3. 产业/市场消失：批次 `deletion_evidence_market_ids` 包含该市场，连续完整缺失到策略阈值后转为 `TombstoneConfirmed` + `DelistPending`；组合公司若仅丢失一个市场，则只从覆盖中剔除该市场并按剩余覆盖率重算状态；只有整家公司退市后才冻结标的并按终止流程结算为 `Settled`。
4. 市场重新出现：连续两个完整健康观察后以 `generation + 1` 重新上市，复用原标的 ID 并解除交易冻结。
5. 读档或重放：状态、事件、批次 idempotency key 与策略哈希参与校验，不会重复上市/退市事件或重复结算。

## 6. 财务与基本面

- 行业收入与维护优先使用市场汇总值按行业分摊；缺失时按关联商品供给/需求价值回退；无法可靠分摊则保持缺失。
- `asset_proxy` 与 `economic_flow_proxy` 来自已分类来源与覆盖证据，用于上市/退市阈值与基本面输入。
- 估值输入包括收入、维护、资产、行业角色、股本、估值政策与停产证据；停产证据按“当前剩余停产损失 + 永久损伤 + 重启成本”进入扣减，缺失或冲突时不猜测。
- 默认 bootstrap 参数：最低市值 `63 亿` 信用点，正常市值按经营规模 `0.9` 次幂平滑增长，
  不设 `200 亿` 经济硬顶；股本 `1000 万股`、fallback 价格 `1,000` 信用点，配置最大值仅作
  数值安全阀；具体由配置与冻结策略哈希决定。

### 6.1 市值尺度财务投影

`company_financial_projection` 以“当前价格 × 冻结总股本”得到当前市值，再生成玩家可见的财务口径：

- `asset_base_minor_units = market_cap × 60%`；
- 月度经营收入目标 `target_monthly_income = market_cap × 3.75%`；
- 已知收入按覆盖来源数调整后得到 `basis`，收入、维护和停产暴露按 `target_monthly_income / basis` 同比例缩放；
- 任一来源覆盖不完整、输入为零/负数、缩放失败或结果越界时返回未缩放投影（`market_cap_scaled=false`），不补造数值。

### 6.2 月报自动分红

`project_monthly_operating_dividend_income` 是当前月报自动分红的生产投影：

- 先算公司分红池：`monthly_operating_income × 30%`；
- 按净持仓数量 / 总股本得到玩家应得比例；
- 以 `signed_units × clean_mark × 0.25%` 作为单月市值收益率上限，取两者较小值；
- 多头为应收行，空头为独立应付行；同一玩家、标的、周期与来源组合由稳定业务键幂等；
- 月报监听器只在 Rust 返回 `writeReport=true` 且 `claimMonthlyReportPeriod` 成功领取对应周期后写入原版月报，崩溃或重放不会重复入账。

缺少公司经营输入或离线兼容测试显式传入旧收益率时，投影仍保留 `0.10%` 月市值收益率的 `monthly-dividend-value-yield-v1` 回退；它不是当前有完整公司经营输入时的优先口径。

## 7. 关键源码与回归

- [sxb-corporate/src/company_lifecycle_engine.rs](../../rust/crates/sxb-corporate/src/company_lifecycle_engine.rs)
- [sxb-corporate/src/mobile_operating.rs](../../rust/crates/sxb-corporate/src/mobile_operating.rs)
- [sxb-application/src/economy_company_observation_factory.rs](../../rust/crates/sxb-application/src/economy_company_observation_factory.rs)
- [sxb-application/src/economy_company_projection.rs](../../rust/crates/sxb-application/src/economy_company_projection.rs)
- 回归：`sxb-corporate --lib` 的移动经营平滑/封存/重载、`player_owned_company_lists_and_delists_like_npc`、`legacy_player_owner_faction_upgrade_resolves_after_two_stable_scans`、`missing_tombstone_and_rebirth_advance_generation_once`，以及 `sxb-application` 的移动市场隔离/`STRUCTURE` 独立贡献测试和 Java `StarsectorEconomyObserverMobileMarketTest`。
