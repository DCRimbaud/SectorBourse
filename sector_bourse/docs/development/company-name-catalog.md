# 公司名称与适配目录

适用范围：`0.10.x` 测试线。本页列出公司名称的代码入口、CSV 数据位置，以及当前已经提供内置中英文名称适配的公司。实际运行结果以当前仓库的 CSV 和游戏内 `settings.json` 为准。

## 1. 名称来源与优先级

| 顺序 | 来源 | 仓库位置 | 说明 |
|---|---|---|---|
| 1 | 原版公司基础目录 | [`company_catalog.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.csv) | `SourceModId=vanilla`，当前 54 家公司（每势力 9 条语义行业固定名） |
| 2 | 本模组玩家公司默认目录 | [`company_catalog.d/sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv) | `SourceModId=sector_bourse`，当前 9 家玩家势力语义行业公司 |
| 3 | 第三方 Mod 内置固定名称分片 | [`company_catalog.d/`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d) | 当前 53 个文件、549 条语义行业公司记录；仅在对应 Mod 启用且没有外部同名分片时使用 |
| 4 | 第三方 Mod 外部覆盖分片 | Mod 根目录的 `data/config/sector_bourse/company_catalog.d/<ModId>.csv` | 外部文件优先于本模组随包内置回退 |
| 5 | 玩家公司名配置 | `settings.json` 的 `companyNames.player*` | 四个现行键按宽类映射到对应语义行业公司；`playerFrontier` 已退役并返回警告；空字符串沿用 CSV 默认值 |
| 6 | 玩家自定义显示名覆盖 | `settings.json` 的 `company.displayNameOverridesZh` / `displayNameOverridesEn` | 按稳定 `CompanyId` 覆盖显示文本，只影响显示，不改变公司身份 |

公司目录按启用 Mod 的规范 `SourceModId` 精确匹配；精确没有命中时再尝试内置回退；仍没有命中时才使用 NFKC、小写、仅保留字母数字的规范化键回退。只有候选唯一时才接受，不做编辑距离或模糊猜测。玩家显示名覆盖不改变 CSV 中的中英文基础名、`CompanyId`、`Ticker`、持仓或历史。

上述 CSV 与外部覆盖提供人工固定的名称。只要某势力在人工目录中有任意有效条目，该势力就视为“已适配”，其缺失的语义行业必须继续人工补进 CSV，运行时不会用随机词库补名；缺少条目时记录 `CURATED_CATALOG_INCOMPLETE` 诊断。Rust 随机命名只用于没有任何人工目录条目的未适配势力，生成的条目带 `RUNTIME_GENERATED` 来源、稳定规范 ID 与逐势力诊断。`NO_COMPANY`、隐藏/可见性未知、没有合格运营产业或词库容量不足的势力不会强行生成。

## 2. 代码、配置与 CSV 位置

| 职责 | 代码或文件 | 关键入口 |
|---|---|---|
| 公司目录加载、Mod 候选匹配、显示名覆盖应用 | [`CompanyCatalogSettings.java`](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/CompanyCatalogSettings.java) | `BUILTIN_CATALOG_FILE_NAMES`、`readEntries(...)`、`catalogCandidatesForMod(...)`、`applyOverrides(...)`、`loadOverrides()` |
| 语言显示名覆盖读取 | [`CompanyDisplayNameSettings.java`](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/CompanyDisplayNameSettings.java) | `load()`，读取 `company.displayNameOverridesZh/En` |
| 玩家设置到宿主策略的投影 | [`StarsectorPlayerSettingsPolicyProjectionV1.java`](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/StarsectorPlayerSettingsPolicyProjectionV1.java) | `resolveCompanyDisplayNames(...)`、`resolveCompanyCatalogOverrides(...)` |
| 显示名覆盖只读合同 | [`CompanyDisplayNameOverridesV1.java`](../../src/main/java/org/sectorbourse/contracts/company/CompanyDisplayNameOverridesV1.java) | 按语言解析最终显示名 |
| 设置 JSON 解析与默认字段 | [`settings.json`](../../mod/sector_bourse/data/config/sector_bourse/settings.json) | `company.displayNameOverridesZh/En`、`companyNames.playerCivil/playerResources/playerIndustry/playerMedicalResearch/playerFrontier` |
| Rust 设置文本归一 | [`merged_settings_json.rs`](../../rust/crates/sxb-application/src/merged_settings_json.rs) | `MergedCompanyNamesSettingsV1`、`company.displayNameOverrides*` |
| 玩家公司名配置到稳定 ID 的映射 | [`player_settings_policy.rs`](../../rust/crates/sxb-application/src/player_settings_policy.rs) | `PLAYER_CATALOG_OVERRIDE_KEYS`、`resolve_company_catalog_name_overrides(...)`、`parse_display_name_entries(...)` |
| ABI129 玩家设置策略输出 | [`live_runtime_player_settings_policy.rs`](../../rust/crates/sxb-abi/src/live_runtime_player_settings_policy.rs) | `CompanyDisplayNameOverrides`、`CompanyCatalogOverrides` |
| CSV 字段与 ABI155 目录校验 | [`CompanyCatalogSettings.java`](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/CompanyCatalogSettings.java)、[`live_runtime_company_economy_equity_closure.rs`](../../rust/crates/sxb-abi/src/live_runtime_company_economy_equity_closure.rs) | 10 列固定表头、重复 `CompanyId`/`Ticker` 与 `SourceModId` 一致性校验 |

### CSV 位置与表头

仓库内基础目录：

```text
sector_bourse/mod/sector_bourse/data/config/sector_bourse/company_catalog.csv
```

本模组及内置回退分片目录：

```text
sector_bourse/mod/sector_bourse/data/config/sector_bourse/company_catalog.d/*.csv
```

游戏安装后对应 `mods/sector_bourse/data/config/sector_bourse/...`；第三方 Mod 在自己的根目录提供 `data/config/sector_bourse/company_catalog.d/<ModId>.csv`。所有分片使用同一表头：

```csv
CompanyId,ProfileId,SourceModId,FactionId,CategoryId,ChineseName,EnglishName,Ticker,CatalogSource,RuntimeState
```

## 3. 已适配公司清单

当前仓库共有 612 条人工固定公司记录：原版 54 条、本模组玩家默认公司 9 条、第三方 Mod 内置适配 549 条。每个已适配势力固定保留 **9 条语义行业名称**，旧五宽类目录行已经全部移除；人工适配势力不会在运行时从随机词库补名，若缺少某个语义行业条目，运行时会报告 `CURATED_CATALOG_INCOMPLETE`，而不会偷偷生成随机名称。随机词库只用于没有任何人工目录条目的未适配势力。

下列表格均采用“一家公司一行”，每条记录的 `ProfileId` 都是 `company.sector.<势力>.<行业>`：

- **语义行业公司**：`ProfileId` 为 `company.sector.<势力>.<行业>`，直接对应九个上市公司行业之一。

### 3.1 Starsector / 远行星号原版公司：`company_catalog.csv`

所属 Mod：Starsector / 远行星号原版；文件：[`company_catalog.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.csv)（`SourceModId=vanilla`）。共 54 条固定记录。

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| hegemony | 参议材料工业 | Senatech Materials | SEM | industry | company.sector.hegemony.advanced_materials | 语义行业：先进材料（advanced_materials） |
| hegemony | 堡居国际 | Citadel International | CIT | civil | company.sector.hegemony.consumer_goods | 语义行业：消费品（consumer_goods） |
| hegemony | 炉心能源 | Hearthcore Energy | HEE | resources | company.sector.hegemony.energy_processing | 语义行业：能源加工（energy_processing） |
| hegemony | 军团星际航务 | Legion Interstellar Marine | LIM | civil | company.sector.hegemony.fleet_services | 语义行业：舰队勤务（fleet_services） |
| hegemony | 丰廷食品集团 | Harvestcourt Foods Group | HGR | civil | company.sector.hegemony.food_production | 语义行业：食品生产（food_production） |
| hegemony | 军械重工集团 | Armsmith Heavy Industries | ARM | industry | company.sector.hegemony.heavy_industry | 语义行业：重工业（heavy_industry） |
| hegemony | 凯旋生物医药 | Triumph Biopharma | TRB | medical_research | company.sector.hegemony.medical_sciences | 语义行业：医药生科（medical_sciences） |
| hegemony | 铁律资源 | Ironrule Resources | IRR | resources | company.sector.hegemony.mining | 语义行业：采矿（mining） |
| hegemony | 铜冠材料工业 | Coppercrest Materials | OPP | resources | company.sector.hegemony.refining | 语义行业：精炼（refining） |
| independent | 星网材料科技 | Starweb Materials Tech | STT | industry | company.sector.independent.advanced_materials | 语义行业：先进材料（advanced_materials） |
| independent | 乡集集团 | Townmarket Group | OWN | civil | company.sector.independent.consumer_goods | 语义行业：消费品（consumer_goods） |
| independent | 明火能源系统 | Openflame Energy Systems | OES | resources | company.sector.independent.energy_processing | 语义行业：能源加工（energy_processing） |
| independent | 路航船员服务 | Routehand Crew Services | RCS | civil | company.sector.independent.fleet_services | 语义行业：舰队勤务（fleet_services） |
| independent | 自由圃农产集团 | Freeplot Agrifoods Group | EEP | civil | company.sector.independent.food_production | 语义行业：食品生产（food_production） |
| independent | 轨道重工集团 | Railforge Heavy Industries | AIL | industry | company.sector.independent.heavy_industry | 语义行业：重工业（heavy_industry） |
| independent | 巡诊生物医药 | Circuitmed Biopharma | CIR | medical_research | company.sector.independent.medical_sciences | 语义行业：医药生科（medical_sciences） |
| independent | 边矿资源 | Bordermine Resources | BRE | resources | company.sector.independent.mining | 语义行业：采矿（mining） |
| independent | 炉栈材料工业 | Forgestack Materials | ORG | resources | company.sector.independent.refining | 语义行业：精炼（refining） |
| luddic_church | 静修精密工业 | Cloister Precision Industries | CPI | industry | company.sector.luddic_church.advanced_materials | 语义行业：先进材料（advanced_materials） |
| luddic_church | 济民控股 | Mercy Holdings | MEH | civil | company.sector.luddic_church.consumer_goods | 语义行业：消费品（consumer_goods） |
| luddic_church | 烛火能源 | Candleflame Energy | CAN | resources | company.sector.luddic_church.energy_processing | 语义行业：能源加工（energy_processing） |
| luddic_church | 朝圣星际航务 | Pilgrimage Interstellar Marine | PIM | civil | company.sector.luddic_church.fleet_services | 语义行业：舰队勤务（fleet_services） |
| luddic_church | 天佑农产集团 | Providence Agrifoods Group | PAG | civil | company.sector.luddic_church.food_production | 语义行业：食品生产（food_production） |
| luddic_church | 圣工机械集团 | Sanctworks Machinery Group | CTW | industry | company.sector.luddic_church.heavy_industry | 语义行业：重工业（heavy_industry） |
| luddic_church | 慈爱生物医药 | Merciful Biopharma | MEB | medical_research | company.sector.luddic_church.medical_sciences | 语义行业：医药生科（medical_sciences） |
| luddic_church | 尘誓资源 | Dustvow Resources | DUR | resources | company.sector.luddic_church.mining | 语义行业：采矿（mining） |
| luddic_church | 戒律材料工业 | Precept Materials | PRE | resources | company.sector.luddic_church.refining | 语义行业：精炼（refining） |
| persean_league | 议盟材料科技 | Counciltech Materials | UNC | industry | company.sector.persean_league.advanced_materials | 语义行业：先进材料（advanced_materials） |
| persean_league | 港盟实业 | Leagueport Enterprises | LEA | civil | company.sector.persean_league.consumer_goods | 语义行业：消费品（consumer_goods） |
| persean_league | 日衡能源 | Solbalance Energy | SOL | resources | company.sector.persean_league.energy_processing | 语义行业：能源加工（energy_processing） |
| persean_league | 群港船员服务 | Portleague Crew Services | POC | civil | company.sector.persean_league.fleet_services | 语义行业：舰队勤务（fleet_services） |
| persean_league | 德墨农产集团 | Demeter Agrifoods Group | DEA | civil | company.sector.persean_league.food_production | 语义行业：食品生产（food_production） |
| persean_league | 盟舰工业系统 | Leagueyard Industrial Systems | LEI | industry | company.sector.persean_league.heavy_industry | 语义行业：重工业（heavy_industry） |
| persean_league | 盟医生物医药 | Leaguemed Biopharma | LEB | medical_research | company.sector.persean_league.medical_sciences | 语义行业：医药生科（medical_sciences） |
| persean_league | 经纬资源 | Meridian Resources | MRE | resources | company.sector.persean_league.mining | 语义行业：采矿（mining） |
| persean_league | 星衡材料工业 | Stellbalance Materials | TEL | resources | company.sector.persean_league.refining | 语义行业：精炼（refining） |
| sindrian_diktat | 统制精密工业 | Dirigent Precision Industries | DPI | industry | company.sector.sindrian_diktat.advanced_materials | 语义行业：先进材料（advanced_materials） |
| sindrian_diktat | 领民集团 | Citizen Group | CIG | civil | company.sector.sindrian_diktat.consumer_goods | 语义行业：消费品（consumer_goods） |
| sindrian_diktat | 烈令能源 | Flameorder Energy | FLA | resources | company.sector.sindrian_diktat.energy_processing | 语义行业：能源加工（energy_processing） |
| sindrian_diktat | 征调兵员服务 | Levyfleet Troop Services | LTS | civil | company.sector.sindrian_diktat.fleet_services | 语义行业：舰队勤务（fleet_services） |
| sindrian_diktat | 粮律食品集团 | Rationrule Foods Group | RAT | civil | company.sector.sindrian_diktat.food_production | 语义行业：食品生产（food_production） |
| sindrian_diktat | 龙辕工业系统 | Drakemarch Industrial Systems | DIS | industry | company.sector.sindrian_diktat.heavy_industry | 语义行业：重工业（heavy_industry） |
| sindrian_diktat | 军政生物医药 | Stateforce Biopharma | ATE | medical_research | company.sector.sindrian_diktat.medical_sciences | 语义行业：医药生科（medical_sciences） |
| sindrian_diktat | 红漠资源 | Reddune Resources | EDD | resources | company.sector.sindrian_diktat.mining | 语义行业：采矿（mining） |
| sindrian_diktat | 国策材料工业 | Statecraft Materials | TAT | resources | company.sector.sindrian_diktat.refining | 语义行业：精炼（refining） |
| tritachyon | 量子材料系统 | Quantis Materials Systems | QMS | industry | company.sector.tritachyon.advanced_materials | 语义行业：先进材料（advanced_materials） |
| tritachyon | 夜曲国际 | Nocturne International | NOC | civil | company.sector.tritachyon.consumer_goods | 语义行业：消费品（consumer_goods） |
| tritachyon | 隧穿能源 | Tunnel Energy | TUE | resources | company.sector.tritachyon.energy_processing | 语义行业：能源加工（energy_processing） |
| tritachyon | 三态船员服务 | Tristate Crew Services | TCR | civil | company.sector.tritachyon.fleet_services | 语义行业：舰队勤务（fleet_services） |
| tritachyon | 公理农食 | Axiom Agrifoods | AXI | civil | company.sector.tritachyon.food_production | 语义行业：食品生产（food_production） |
| tritachyon | 远洋重工集团 | Pelagic Heavy Industries | PEL | industry | company.sector.tritachyon.heavy_industry | 语义行业：重工业（heavy_industry） |
| tritachyon | 双螺旋生物医药 | Genespire Biopharma | GEN | medical_research | company.sector.tritachyon.medical_sciences | 语义行业：医药生科（medical_sciences） |
| tritachyon | 速子资源集团 | Tachyon Resources Group | TGR | resources | company.sector.tritachyon.mining | 语义行业：采矿（mining） |
| tritachyon | 矢量材料工业 | Vector Materials | VMA | resources | company.sector.tritachyon.refining | 语义行业：精炼（refining） |

### 3.2 玩家势力默认公司：`sector_bourse.csv`

文件：[`sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv)（`SourceModId=sector_bourse`）。所属 Mod：星区交易所（Sector Bourse）；所属势力：玩家（player）。共 9 条固定记录；`settings.json` 的四个现行 `companyNames.player*` 配置键按行业归属映射到对应语义行业公司，`playerFrontier` 已随旧宽类目录一起退役并返回警告。

| 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 | 设置覆盖键 |
|---|---|---|---|---|---|---|
| 织星先进材料 | Weftstar Advanced Materials | WAM | industry | company.sector.player.advanced_materials | 语义行业：先进材料（advanced_materials） | `companyNames.playerIndustry` |
| 栖光控股 | Lumenrest Holdings | LUM | civil | company.sector.player.consumer_goods | 语义行业：消费品（consumer_goods） | `companyNames.playerCivil` |
| 弧界能源集团 | Arcbound Energy Group | ARC | resources | company.sector.player.energy_processing | 语义行业：能源加工（energy_processing） | `companyNames.playerResources` |
| 映界船员服务 | Parallax Crew Services | PAR | civil | company.sector.player.fleet_services | 语义行业：舰队勤务（fleet_services） | `companyNames.playerCivil` |
| 晨穗农产集团 | Daybreak Agrifoods Group | DAG | civil | company.sector.player.food_production | 语义行业：食品生产（food_production） | `companyNames.playerCivil` |
| 构境精密工业 | Worldframe Precision Industries | WPI | industry | company.sector.player.heavy_industry | 语义行业：重工业（heavy_industry） | `companyNames.playerIndustry` |
| 知微生物医药 | Acumen Biopharma | UME | medical_research | company.sector.player.medical_sciences | 语义行业：医药生科（medical_sciences） | `companyNames.playerMedicalResearch` |
| 织岩资源集团 | Weftrock Resource Group | WRG | resources | company.sector.player.mining | 语义行业：采矿（mining） | `companyNames.playerResources` |
| 构元先进材料 | Framecore Advanced Materials | FRA | resources | company.sector.player.refining | 语义行业：精炼（refining） | `companyNames.playerResources` |

### 3.3 第三方 Mod 内置名称适配：`company_catalog.d/*.csv`

以下 53 个分片是随本模组发布的人工固定名称适配，共 549 条记录。每个势力均固定拥有 9 条语义行业名称；这些名称来自仓库 CSV，而不是运行时随机词库。

#### [adversary.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/adversary.csv) · 乐园残响（Adversary）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| adversary | 静默先进材料 | Silent Advanced Materials | SIL | industry | company.sector.adversary.advanced_materials | 语义行业：先进材料（advanced_materials） |
| adversary | 余温集团 | Afterglow Group | AFT | civil | company.sector.adversary.consumer_goods | 语义行业：消费品（consumer_goods） |
| adversary | 长夜能源 | Longnight Energy | LOE | resources | company.sector.adversary.energy_processing | 语义行业：能源加工（energy_processing） |
| adversary | 远垒航务 | Farhold Marine | FMA | civil | company.sector.adversary.fleet_services | 语义行业：舰队勤务（fleet_services） |
| adversary | 垒垣食品 | Bastion Foods | BAS | civil | company.sector.adversary.food_production | 语义行业：食品生产（food_production） |
| adversary | 逆锋工业 | Counterward Industries | CIN | industry | company.sector.adversary.heavy_industry | 语义行业：重工业（heavy_industry） |
| adversary | 净区生物 | Cleanzone Biologics | CLE | medical_research | company.sector.adversary.medical_sciences | 语义行业：医药生科（medical_sciences） |
| adversary | 霜垣资源 | Frostwall Resources | FRR | resources | company.sector.adversary.mining | 语义行业：采矿（mining） |
| adversary | 灰垒材料 | Grayhold Materials | GRA | resources | company.sector.adversary.refining | 语义行业：精炼（refining） |

#### [apex_design.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/apex_design.csv) · Apex设计集团

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| apex_design | 棱镜精密材料 | Prism Precision Materials | PPM | industry | company.sector.apex_design.advanced_materials | 语义行业：先进材料（advanced_materials） |
| apex_design | 匠居集团 | Makerhab Group | MAK | civil | company.sector.apex_design.consumer_goods | 语义行业：消费品（consumer_goods） |
| apex_design | 聚能动力 | Flux Energy Systems | FLU | resources | company.sector.apex_design.energy_processing | 语义行业：能源加工（energy_processing） |
| apex_design | 共航船员服务 | Fleetline Crew Services | FCS | civil | company.sector.apex_design.fleet_services | 语义行业：舰队勤务（fleet_services） |
| apex_design | 沃合农产 | Agroform Agrifoods | AGR | civil | company.sector.apex_design.food_production | 语义行业：食品生产（food_production） |
| apex_design | 群峰重工 | Summit Heavy Industries | SUM | industry | company.sector.apex_design.heavy_industry | 语义行业：重工业（heavy_industry） |
| apex_design | 善工生物医药 | Careform Biopharma | CAR | medical_research | company.sector.apex_design.medical_sciences | 语义行业：医药生科（medical_sciences） |
| apex_design | 岩匠资源 | Rockform Resources | ROC | resources | company.sector.apex_design.mining | 语义行业：采矿（mining） |
| apex_design | 铸流材料 | Foundryline Materials | FOU | resources | company.sector.apex_design.refining | 语义行业：精炼（refining） |

#### [ArcLightBureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ArcLightBureau.csv) · 弧光设计局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| TDB | 越界精密材料 | Overbound Precision Materials | OPM | industry | company.sector.tdb.advanced_materials | 语义行业：先进材料（advanced_materials） |
| TDB | 明昼实业 | Brightday Industries | BRI | civil | company.sector.tdb.consumer_goods | 语义行业：消费品（consumer_goods） |
| TDB | 日冕动力 | Corona Dynamics | DYN | resources | company.sector.tdb.energy_processing | 语义行业：能源加工（energy_processing） |
| TDB | 弧港船员服务 | Arkport Crew Services | ARK | civil | company.sector.tdb.fleet_services | 语义行业：舰队勤务（fleet_services） |
| TDB | 丰野农产集团 | Harvestfield Agrifoods Group | HAR | civil | company.sector.tdb.food_production | 语义行业：食品生产（food_production） |
| TDB | 极昼工业集团 | Daybreak Industries Group | DGI | industry | company.sector.tdb.heavy_industry | 语义行业：重工业（heavy_industry） |
| TDB | 长明生物科技 | Everbright Biotech | EVE | medical_research | company.sector.tdb.medical_sciences | 语义行业：医药生科（medical_sciences） |
| TDB | 地平线勘探 | Horizon Exploration | HOE | resources | company.sector.tdb.mining | 语义行业：采矿（mining） |
| TDB | 熔炉材料工业 | Crucible Materials | CRU | resources | company.sector.tdb.refining | 语义行业：精炼（refining） |

#### [Avali_Mod_Core.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Avali_Mod_Core.csv) · AEF-阿瓦隆远征队

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| avali_explorer | 翎光精密系统 | Plumelight Precision Systems | PLU | industry | company.sector.avali_explorer.advanced_materials | 语义行业：先进材料（advanced_materials） |
| avali_explorer | 云巢控股 | Cloudnest Holdings | CLO | civil | company.sector.avali_explorer.consumer_goods | 语义行业：消费品（consumer_goods） |
| avali_explorer | 微光聚变能源 | Glimmer Fusion Energy | GFE | resources | company.sector.avali_explorer.energy_processing | 语义行业：能源加工（energy_processing） |
| avali_explorer | 迁鸟舰队勤务 | Wayflock Fleet Services | WFS | civil | company.sector.avali_explorer.fleet_services | 语义行业：舰队勤务（fleet_services） |
| avali_explorer | 三羽毛食品集团 | Three Feathers Foods Group | TFG | civil | company.sector.avali_explorer.food_production | 语义行业：食品生产（food_production） |
| avali_explorer | 信风船舶工业集团 | Tradewind Shipbuilding Group | TSG | industry | company.sector.avali_explorer.heavy_industry | 语义行业：重工业（heavy_industry） |
| avali_explorer | 栖巢生物医药 | Roost Biopharma | ROO | medical_research | company.sector.avali_explorer.medical_sciences | 语义行业：医药生科（medical_sciences） |
| avali_explorer | 砾星资源集团 | Gravelstar Resources | GRR | resources | company.sector.avali_explorer.mining | 语义行业：采矿（mining） |
| avali_explorer | 琥珀先进材料 | Amber Advanced Materials | AMB | resources | company.sector.avali_explorer.refining | 语义行业：精炼（refining） |

#### [blackrock_driveyards.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/blackrock_driveyards.csv) · 黑石船坞

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| blackrock_driveyards | 暗道先进材料 | Darkrun Advanced Materials | DAM | industry | company.sector.blackrock_driveyards.advanced_materials | 语义行业：先进材料（advanced_materials） |
| blackrock_driveyards | 玄炉集团 | Hearthrock Group | HEA | civil | company.sector.blackrock_driveyards.consumer_goods | 语义行业：消费品（consumer_goods） |
| blackrock_driveyards | 熔核能源 | Forgecore Energy | FOR | resources | company.sector.blackrock_driveyards.energy_processing | 语义行业：能源加工（energy_processing） |
| blackrock_driveyards | 坞链航务 | Dockchain Marine | DOC | civil | company.sector.blackrock_driveyards.fleet_services | 语义行业：舰队勤务（fleet_services） |
| blackrock_driveyards | 苔庭农产 | Mossgard Farms | MOS | civil | company.sector.blackrock_driveyards.food_production | 语义行业：食品生产（food_production） |
| blackrock_driveyards | 黑曜船舶 | Obsidian Shipbuilding | OBS | industry | company.sector.blackrock_driveyards.heavy_industry | 语义行业：重工业（heavy_industry） |
| blackrock_driveyards | 白房生物医药 | Whitebay Biopharma | WHI | medical_research | company.sector.blackrock_driveyards.medical_sciences | 语义行业：医药生科（medical_sciences） |
| blackrock_driveyards | 砾脉资源 | Shalegrid Resources | SHA | resources | company.sector.blackrock_driveyards.mining | 语义行业：采矿（mining） |
| blackrock_driveyards | 碳岩材料 | Carborock Materials | CAM | resources | company.sector.blackrock_driveyards.refining | 语义行业：精炼（refining） |

#### [BlueSeaFisher.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/BlueSeaFisher.csv) · 蓝海渔业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| BlueSeaFisher | 盐晶材料科技 | Halite Materials Tech | HTM | industry | company.sector.blueseafisher.advanced_materials | 语义行业：先进材料（advanced_materials） |
| BlueSeaFisher | 港湾国际 | Harbor International | HIN | civil | company.sector.blueseafisher.consumer_goods | 语义行业：消费品（consumer_goods） |
| BlueSeaFisher | 洋流能源 | Current Energy | CUR | resources | company.sector.blueseafisher.energy_processing | 语义行业：能源加工（energy_processing） |
| BlueSeaFisher | 群岛船员服务 | Archipelago Crew Services | ARS | civil | company.sector.blueseafisher.fleet_services | 语义行业：舰队勤务（fleet_services） |
| BlueSeaFisher | 蓝海渔业集团 | Blue Sea Fisheries Group | BSF | civil | company.sector.blueseafisher.food_production | 语义行业：食品生产（food_production） |
| BlueSeaFisher | 深蓝船舶工业 | Deepblue Shipbuilding | DES | industry | company.sector.blueseafisher.heavy_industry | 语义行业：重工业（heavy_industry） |
| BlueSeaFisher | 潮汐生物医药 | Tidewater Biopharma | TID | medical_research | company.sector.blueseafisher.medical_sciences | 语义行业：医药生科（medical_sciences） |
| BlueSeaFisher | 礁床资源 | Shoalbed Resources | SHO | resources | company.sector.blueseafisher.mining | 语义行业：采矿（mining） |
| BlueSeaFisher | 蓝礁化学工业 | Bluereef Chemical Industries | BCI | resources | company.sector.blueseafisher.refining | 语义行业：精炼（refining） |

#### [CFT.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/CFT.csv) · 卡特贸易公司

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| CFT | 舵轮精密系统 | Tiller Precision Systems | TPS | industry | company.sector.cft.advanced_materials | 语义行业：先进材料（advanced_materials） |
| CFT | 灯市控股 | Lantern Market Holdings | LMH | civil | company.sector.cft.consumer_goods | 语义行业：消费品（consumer_goods） |
| CFT | 蓝焰能源集团 | Blueflame Energy Group | BLU | resources | company.sector.cft.energy_processing | 语义行业：能源加工（energy_processing） |
| CFT | 远港船员服务 | Outport Crew Services | OCS | civil | company.sector.cft.fleet_services | 语义行业：舰队勤务（fleet_services） |
| CFT | 炊烟食品集团 | Cooksmoke Foods Group | CGF | civil | company.sector.cft.food_production | 语义行业：食品生产（food_production） |
| CFT | 铁潮船舶工业 | Iron Tide Shipbuilding | ITS | industry | company.sector.cft.heavy_industry | 语义行业：重工业（heavy_industry） |
| CFT | 渡口医药科技 | Crossing Pharma Technologies | CPT | medical_research | company.sector.cft.medical_sciences | 语义行业：医药生科（medical_sciences） |
| CFT | 碎星循环资源 | Scrapstar Recovery | APS | resources | company.sector.cft.mining | 语义行业：采矿（mining） |
| CFT | 烟湾材料工业 | Smokebay Materials | SMO | resources | company.sector.cft.refining | 语义行业：精炼（refining） |

#### [CjyToyBox.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/CjyToyBox.csv) · 星际小卖部

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| ctb_trader | 生元先进材料 | Biogenesis Advanced Materials | BAM | industry | company.sector.ctb_trader.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ctb_trader | 恒春实业集团 | Everbloom Industries Group | EGI | civil | company.sector.ctb_trader.consumer_goods | 语义行业：消费品（consumer_goods） |
| ctb_trader | 火种能源 | Seedfire Energy | SEE | resources | company.sector.ctb_trader.energy_processing | 语义行业：能源加工（energy_processing） |
| ctb_trader | 方舟船员服务 | Arkline Crew Services | ASE | civil | company.sector.ctb_trader.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ctb_trader | 新芽农业科技 | New Sprout Agritech | NSA | civil | company.sector.ctb_trader.food_production | 语义行业：食品生产（food_production） |
| ctb_trader | 常青重工集团 | Evergreen Heavy Industries | EHI | industry | company.sector.ctb_trader.heavy_industry | 语义行业：重工业（heavy_industry） |
| ctb_trader | 露芽生物医药 | Dewsprout Biopharma | DEW | medical_research | company.sector.ctb_trader.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ctb_trader | 灰壤资源 | Ashsoil Resources | ASH | resources | company.sector.ctb_trader.mining | 语义行业：采矿（mining） |
| ctb_trader | 环生材料科技 | Revive Materials Tech | RTM | resources | company.sector.ctb_trader.refining | 语义行业：精炼（refining） |

#### [Dia_TheBlueGlacier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Dia_TheBlueGlacier.csv) · 蓝冰河势力扩展

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| TheBlueGlacier | 晶原材料科技 | Crystalfield Materials | CRY | industry | company.sector.theblueglacier.advanced_materials | 语义行业：先进材料（advanced_materials） |
| TheBlueGlacier | 雪线实业 | Snowline Enterprises | SNE | civil | company.sector.theblueglacier.consumer_goods | 语义行业：消费品（consumer_goods） |
| TheBlueGlacier | 冰原能源 | Icefield Energy | ICE | resources | company.sector.theblueglacier.energy_processing | 语义行业：能源加工（energy_processing） |
| TheBlueGlacier | 雪岭航务 | Snowridge Marine | SNO | civil | company.sector.theblueglacier.fleet_services | 语义行业：舰队勤务（fleet_services） |
| TheBlueGlacier | 极昼农业 | Polar Day Agriculture | PDA | civil | company.sector.theblueglacier.food_production | 语义行业：食品生产（food_production） |
| TheBlueGlacier | 冰川船舶工业 | Glacier Shipbuilding | GLA | industry | company.sector.theblueglacier.heavy_industry | 语义行业：重工业（heavy_industry） |
| TheBlueGlacier | 寒眠生物医药 | Cryobed Biopharma | BIO | medical_research | company.sector.theblueglacier.medical_sciences | 语义行业：医药生科（medical_sciences） |
| TheBlueGlacier | 冰下资源 | Underice Resources | UNR | resources | company.sector.theblueglacier.mining | 语义行业：采矿（mining） |
| TheBlueGlacier | 冻土材料工业 | Permafrost Materials | PER | resources | company.sector.theblueglacier.refining | 语义行业：精炼（refining） |

#### [diableavionics.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/diableavionics.csv) · 恶魔航电

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| diableavionics | 绯星精密部件 | Crimsonstar Precision Components | CRP | industry | company.sector.diableavionics.advanced_materials | 语义行业：先进材料（advanced_materials） |
| diableavionics | 绯庭国际 | Scarlet Court International | SCI | civil | company.sector.diableavionics.consumer_goods | 语义行业：消费品（consumer_goods） |
| diableavionics | 炽流能源 | Blazeflux Energy | BLA | resources | company.sector.diableavionics.energy_processing | 语义行业：能源加工（energy_processing） |
| diableavionics | 翔翼舰队勤务 | Soarwing Fleet Services | SFS | civil | company.sector.diableavionics.fleet_services | 语义行业：舰队勤务（fleet_services） |
| diableavionics | 赤禾食品 | Redsheaf Foods | RED | civil | company.sector.diableavionics.food_production | 语义行业：食品生产（food_production） |
| diableavionics | 翼刃军工 | Wingblade Arms | WIN | industry | company.sector.diableavionics.heavy_industry | 语义行业：重工业（heavy_industry） |
| diableavionics | 隼卫生物医药 | Kestrelguard Biopharma | KES | medical_research | company.sector.diableavionics.medical_sciences | 语义行业：医药生科（medical_sciences） |
| diableavionics | 赤脉资源 | Redvein Resources | EDV | resources | company.sector.diableavionics.mining | 语义行业：采矿（mining） |
| diableavionics | 绯钢材料 | Crimsonsteel Materials | CRI | resources | company.sector.diableavionics.refining | 语义行业：精炼（refining） |

#### [domainReformed.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/domainReformed.csv) · 新人之领

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| DR | 序网精密工程 | Orderweb Precision Engineering | OPE | industry | company.sector.dr.advanced_materials | 语义行业：先进材料（advanced_materials） |
| DR | 安庭实业集团 | Courtrest Industries | COU | civil | company.sector.dr.consumer_goods | 语义行业：消费品（consumer_goods） |
| DR | 新序能源 | Neworder Energy | NEE | resources | company.sector.dr.energy_processing | 语义行业：能源加工（energy_processing） |
| DR | 归航舰队保障 | Returnline Fleet Support | RET | civil | company.sector.dr.fleet_services | 语义行业：舰队勤务（fleet_services） |
| DR | 旧庭粮油集团 | Oldcourt Grain Group | OGG | civil | company.sector.dr.food_production | 语义行业：食品生产（food_production） |
| DR | 复轨重工 | Reline Heavy Industries | RHI | industry | company.sector.dr.heavy_industry | 语义行业：重工业（heavy_industry） |
| DR | 重愈生物医药 | Renewdomain Biopharma | REN | medical_research | company.sector.dr.medical_sciences | 语义行业：医药生科（medical_sciences） |
| DR | 复岩资源 | Reclaimrock Resources | RER | resources | company.sector.dr.mining | 语义行业：采矿（mining） |
| DR | 重铸材料工业 | Recast Materials Industries | RMI | resources | company.sector.dr.refining | 语义行业：精炼（refining） |

#### [domhist.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/domhist.csv) · 人之领历史协会

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| domhist | 思库材料科技 | Mindvault Materials Technologies | MMT | industry | company.sector.domhist.advanced_materials | 语义行业：先进材料（advanced_materials） |
| domhist | 故庭实业集团 | Eldercourt Industries | ELD | civil | company.sector.domhist.consumer_goods | 语义行业：消费品（consumer_goods） |
| domhist | 纪光能源集团 | Annalume Energy Group | AGE | resources | company.sector.domhist.energy_processing | 语义行业：能源加工（energy_processing） |
| domhist | 史航舰队勤务 | Chronicle Fleet Services | CFS | civil | company.sector.domhist.fleet_services | 语义行业：舰队勤务（fleet_services） |
| domhist | 史穗粮油集团 | Annalsheaf Grain Group | AGG | civil | company.sector.domhist.food_production | 语义行业：食品生产（food_production） |
| domhist | 铭工重工系统 | Inscribe Heavy Systems | IHS | industry | company.sector.domhist.heavy_industry | 语义行业：重工业（heavy_industry） |
| domhist | 静忆生命科学 | Quietmem Life Sciences | QLS | medical_research | company.sector.domhist.medical_sciences | 语义行业：医药生科（medical_sciences） |
| domhist | 库岩资源开发 | Vaultrock Resources | VAU | resources | company.sector.domhist.mining | 语义行业：采矿（mining） |
| domhist | 藏晶材料工业 | Vaultcrystal Materials | VAM | resources | company.sector.domhist.refining | 语义行业：精炼（refining） |

#### [EmergentThreats_IX_Revival.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/EmergentThreats_IX_Revival.csv) · 威胁渐显：第九战斗群复兴

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| ix_battlegroup | 零点先进材料 | Project Zero Advanced Materials | PZA | industry | company.sector.ix_battlegroup.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ix_battlegroup | 军需集团 | Garrison Group | GAR | civil | company.sector.ix_battlegroup.consumer_goods | 语义行业：消费品（consumer_goods） |
| ix_battlegroup | 曲率能源系统 | Curvature Energy Systems | CES | resources | company.sector.ix_battlegroup.energy_processing | 语义行业：能源加工（energy_processing） |
| ix_battlegroup | 前哨保障服务 | Outpost Support Services | OSS | civil | company.sector.ix_battlegroup.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ix_battlegroup | 远方粮油集团 | Farfront Grain Group | FGG | civil | company.sector.ix_battlegroup.food_production | 语义行业：食品生产（food_production） |
| ix_battlegroup | 佐里亚船舶重工 | Zorya Heavy Shipbuilding | ZSH | industry | company.sector.ix_battlegroup.heavy_industry | 语义行业：重工业（heavy_industry） |
| ix_battlegroup | 复苏生物医药 | Resurgent Biopharma | RES | medical_research | company.sector.ix_battlegroup.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ix_battlegroup | 深井资源 | Deepwell Resources | DER | resources | company.sector.ix_battlegroup.mining | 语义行业：采矿（mining） |
| ix_battlegroup | 星层材料工业 | Stratal Materials | STR | resources | company.sector.ix_battlegroup.refining | 语义行业：精炼（refining） |
| ix_trinity | 星壤材料科技 | Terraform Materials | TER | industry | company.sector.ix_trinity.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ix_trinity | 三谷控股 | Trivale Holdings | TRH | civil | company.sector.ix_trinity.consumer_goods | 语义行业：消费品（consumer_goods） |
| ix_trinity | 三环能源 | Triring Energy | TRE | resources | company.sector.ix_trinity.energy_processing | 语义行业：能源加工（energy_processing） |
| ix_trinity | 同盟舰队勤务 | Alliance Fleet Services | AFS | civil | company.sector.ix_trinity.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ix_trinity | 达努农产 | Danu Agrifoods | DAN | civil | company.sector.ix_trinity.food_production | 语义行业：食品生产（food_production） |
| ix_trinity | 穹洲重工集团 | Orbitwell Industries Group | OGI | industry | company.sector.ix_trinity.heavy_industry | 语义行业：重工业（heavy_industry） |
| ix_trinity | 新土生物医药 | Newsoil Biopharma | NEW | medical_research | company.sector.ix_trinity.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ix_trinity | 环港资源 | Orbitport Resources | ORB | resources | company.sector.ix_trinity.mining | 语义行业：采矿（mining） |
| ix_trinity | 联谷化学工业 | United Valley Chemical | UVC | resources | company.sector.ix_trinity.refining | 语义行业：精炼（refining） |

#### [Eridani_Combine.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Eridani_Combine.csv) · 天苑四-行星联合实业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| EridaniCombine | 穹芯先进材料 | Orbitcore Advanced Materials | OAM | industry | company.sector.eridanicombine.advanced_materials | 语义行业：先进材料（advanced_materials） |
| EridaniCombine | 新域国际 | Newfront International | NEI | civil | company.sector.eridanicombine.consumer_goods | 语义行业：消费品（consumer_goods） |
| EridaniCombine | 星环能源 | Ringline Energy | RIN | resources | company.sector.eridanicombine.energy_processing | 语义行业：能源加工（energy_processing） |
| EridaniCombine | 联合船员服务 | Combine Crew Services | CCS | civil | company.sector.eridanicombine.fleet_services | 语义行业：舰队勤务（fleet_services） |
| EridaniCombine | 原野农业集团 | Fieldwork Agriculture Group | FIE | civil | company.sector.eridanicombine.food_production | 语义行业：食品生产（food_production） |
| EridaniCombine | 穹垒船舶重工 | Orbitguard Heavy Shipbuilding | OSH | industry | company.sector.eridanicombine.heavy_industry | 语义行业：重工业（heavy_industry） |
| EridaniCombine | 新原生物医药 | Newfield Biopharma | NBI | medical_research | company.sector.eridanicombine.medical_sciences | 语义行业：医药生科（medical_sciences） |
| EridaniCombine | 地核资源 | Coreline Resources | CRE | resources | company.sector.eridanicombine.mining | 语义行业：采矿（mining） |
| EridaniCombine | 先驱材料工业 | Pioneer Materials | PIO | resources | company.sector.eridanicombine.refining | 语义行业：精炼（refining） |

#### [FarsightDrive.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FarsightDrive.csv) · 远视驱动

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Farsight_Drive | 镜域精密光学 | Scopewell Precision Optics | SPO | industry | company.sector.farsight_drive.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Farsight_Drive | 远望控股 | Farview Holdings | FAR | civil | company.sector.farsight_drive.consumer_goods | 语义行业：消费品（consumer_goods） |
| Farsight_Drive | 聚像能源系统 | Focusline Energy Systems | FES | resources | company.sector.farsight_drive.energy_processing | 语义行业：能源加工（energy_processing） |
| Farsight_Drive | 航视船员服务 | Pilotview Crew Services | PIL | civil | company.sector.farsight_drive.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Farsight_Drive | 视田农业集团 | Vistafield Agrifoods | VIS | civil | company.sector.farsight_drive.food_production | 语义行业：食品生产（food_production） |
| Farsight_Drive | 远目重工集团 | Longsight Heavy Industries | LHI | industry | company.sector.farsight_drive.heavy_industry | 语义行业：重工业（heavy_industry） |
| Farsight_Drive | 复明生物医药 | Relumen Biopharma | REB | medical_research | company.sector.farsight_drive.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Farsight_Drive | 矢脉资源集团 | Vectorline Resources | VEC | resources | company.sector.farsight_drive.mining | 语义行业：采矿（mining） |
| Farsight_Drive | 深析材料工业 | Deepscan Materials | DEE | resources | company.sector.farsight_drive.refining | 语义行业：精炼（refining） |

#### [fob.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/fob.csv) · 博尔肯基金会

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| fob | 深维精密材料 | Deepdimension Precision Materials | DPM | industry | company.sector.fob.advanced_materials | 语义行业：先进材料（advanced_materials） |
| fob | 静居控股 | Hushhabitat Holdings | HUH | civil | company.sector.fob.consumer_goods | 语义行业：消费品（consumer_goods） |
| fob | 渊流能源集团 | Deepflow Energy Group | DGE | resources | company.sector.fob.energy_processing | 语义行业：能源加工（energy_processing） |
| fob | 封航勤务 | Sealedpath Services | SES | civil | company.sector.fob.fleet_services | 语义行业：舰队勤务（fleet_services） |
| fob | 丰库食品集团 | Hoardvault Foods Group | HGF | civil | company.sector.fob.food_production | 语义行业：食品生产（food_production） |
| fob | 秘铸重工联合体 | Vaultforge Heavy Combine | VCH | industry | company.sector.fob.heavy_industry | 语义行业：重工业（heavy_industry） |
| fob | 玄库生物医药 | Cryptvault Biopharma | CBI | medical_research | company.sector.fob.medical_sciences | 语义行业：医药生科（medical_sciences） |
| fob | 寂海资源开发 | Stillsea Resources | STI | resources | company.sector.fob.mining | 语义行业：采矿（mining） |
| fob | 封晶先进材料 | Sealcrystal Advanced Materials | SAM | resources | company.sector.fob.refining | 语义行业：精炼（refining） |

#### [FSF_MilitaryCorporation.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FSF_MilitaryCorporation.csv) · FSF军事公司

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| aEP_FSF | 先备精密部件 | Forearmed Precision Components | FOP | industry | company.sector.aep_fsf.advanced_materials | 语义行业：先进材料（advanced_materials） |
| aEP_FSF | 基石实业集团 | Cornerstone Industries Group | CGI | civil | company.sector.aep_fsf.consumer_goods | 语义行业：消费品（consumer_goods） |
| aEP_FSF | 前哨能源 | Outpost Energy | OUE | resources | company.sector.aep_fsf.energy_processing | 语义行业：能源加工（energy_processing） |
| aEP_FSF | 护航舰队保障 | Convoy Fleet Support | CSF | civil | company.sector.aep_fsf.fleet_services | 语义行业：舰队勤务（fleet_services） |
| aEP_FSF | 速安食品集团 | FastSafe Foods Group | FAS | civil | company.sector.aep_fsf.food_production | 语义行业：食品生产（food_production） |
| aEP_FSF | 快线船舶工业 | Fastline Shipbuilding | FSH | industry | company.sector.aep_fsf.heavy_industry | 语义行业：重工业（heavy_industry） |
| aEP_FSF | 野战医药科技 | Fieldwise Pharma Tech | FPT | medical_research | company.sector.aep_fsf.medical_sciences | 语义行业：医药生科（medical_sciences） |
| aEP_FSF | 盾岩资源 | Shieldrock Resources | SHI | resources | company.sector.aep_fsf.mining | 语义行业：采矿（mining） |
| aEP_FSF | 锻链材料工业 | Forgechain Materials | FOM | resources | company.sector.aep_fsf.refining | 语义行业：精炼（refining） |

#### [Goat_Aviation_Bureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Goat_Aviation_Bureau.csv) · 羊头航务局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Goat_Aviation_Bureau | 航标精密部件 | Beaconray Precision Components | BPC | industry | company.sector.goat_aviation_bureau.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Goat_Aviation_Bureau | 航栈控股 | Dockrest Holdings | DOH | civil | company.sector.goat_aviation_bureau.consumer_goods | 语义行业：消费品（consumer_goods） |
| Goat_Aviation_Bureau | 塔台能源集团 | Towerwatch Energy Group | TOG | resources | company.sector.goat_aviation_bureau.energy_processing | 语义行业：能源加工（energy_processing） |
| Goat_Aviation_Bureau | 引航船员服务 | Pilotage Crew Services | PIC | civil | company.sector.goat_aviation_bureau.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Goat_Aviation_Bureau | 角港食品集团 | Hornport Foods Group | HOR | civil | company.sector.goat_aviation_bureau.food_production | 语义行业：食品生产（food_production） |
| Goat_Aviation_Bureau | 坞铸船舶工业 | Yardforge Shipbuilding | YAR | industry | company.sector.goat_aviation_bureau.heavy_industry | 语义行业：重工业（heavy_industry） |
| Goat_Aviation_Bureau | 泊安生物医药 | Portsafe Biopharma | POR | medical_research | company.sector.goat_aviation_bureau.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Goat_Aviation_Bureau | 锚脊资源开发 | Anchorridge Resource Development | ARD | resources | company.sector.goat_aviation_bureau.mining | 语义行业：采矿（mining） |
| Goat_Aviation_Bureau | 港炉材料工业 | Harborcell Materials | HMA | resources | company.sector.goat_aviation_bureau.refining | 语义行业：精炼（refining） |

#### [HaloDynamicsShipIndustry.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HaloDynamicsShipIndustry.csv) · 光环动力舰船工业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| HSI | 零域精密系统 | Nullfield Precision Systems | NPS | industry | company.sector.hsi.advanced_materials | 语义行业：先进材料（advanced_materials） |
| HSI | 暮居控股 | Duskward Holdings | DUS | civil | company.sector.hsi.consumer_goods | 语义行业：消费品（consumer_goods） |
| HSI | 光弧能源系统 | Halolume Energy Systems | HES | resources | company.sector.hsi.energy_processing | 语义行业：能源加工（energy_processing） |
| HSI | 瞬航舰队勤务 | Flashwake Fleet Services | FFS | civil | company.sector.hsi.fleet_services | 语义行业：舰队勤务（fleet_services） |
| HSI | 霓穗食品集团 | Prismgrain Foods Group | PGF | civil | company.sector.hsi.food_production | 语义行业：食品生产（food_production） |
| HSI | 光环舰船重工 | Halo Dynamics Shipbuilding | HDS | industry | company.sector.hsi.heavy_industry | 语义行业：重工业（heavy_industry） |
| HSI | 帷光生物医药 | Veillight Biopharma | VBI | medical_research | company.sector.hsi.medical_sciences | 语义行业：医药生科（medical_sciences） |
| HSI | 蜃岩资源集团 | Shimmerrock Resources Group | SRE | resources | company.sector.hsi.mining | 语义行业：采矿（mining） |
| HSI | 镜砂材料工业 | Mirrorglass Materials | MIR | resources | company.sector.hsi.refining | 语义行业：精炼（refining） |

#### [Hdbyunm.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Hdbyunm.csv) · 威胁侵染

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| threat_qr | 控维精密系统 | Hazegrid Precision Systems | HAZ | industry | company.sector.threat_qr.advanced_materials | 语义行业：先进材料（advanced_materials） |
| threat_qr | 隔居国际 | Containment International | CON | civil | company.sector.threat_qr.consumer_goods | 语义行业：消费品（consumer_goods） |
| threat_qr | 封炉能源集团 | Sealforge Energy Group | SEA | resources | company.sector.threat_qr.energy_processing | 语义行业：能源加工（energy_processing） |
| threat_qr | 检疫人员勤务 | Quarantine Personnel Services | QPS | civil | company.sector.threat_qr.fleet_services | 语义行业：舰队勤务（fleet_services） |
| threat_qr | 净域食品工业 | Cleanzone Food Industries | CLF | civil | company.sector.threat_qr.food_production | 语义行业：食品生产（food_production） |
| threat_qr | 红线重工集团 | Redline Heavy Industries | RHE | industry | company.sector.threat_qr.heavy_industry | 语义行业：重工业（heavy_industry） |
| threat_qr | 净界生物医药 | Clearbound Biopharma | CLB | medical_research | company.sector.threat_qr.medical_sciences | 语义行业：医药生科（medical_sciences） |
| threat_qr | 熔炉群资源集团 | Forgeswarm Resources Group | FGR | resources | company.sector.threat_qr.mining | 语义行业：采矿（mining） |
| threat_qr | 纳晶材料工业 | Nanocryst Materials | NAN | resources | company.sector.threat_qr.refining | 语义行业：精炼（refining） |

#### [HMI_brighton.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI_brighton.csv) · 布莱顿联邦

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| brighton | 岸防精密工业 | Shoreguard Precision Industries | SPI | industry | company.sector.brighton.advanced_materials | 语义行业：先进材料（advanced_materials） |
| brighton | 安舍国际 | Hearthrest International | HEI | civil | company.sector.brighton.consumer_goods | 语义行业：消费品（consumer_goods） |
| brighton | 塔灯能源 | Lanternspire Energy | LAN | resources | company.sector.brighton.energy_processing | 语义行业：能源加工（energy_processing） |
| brighton | 援航舰队保障 | Aidway Fleet Support | ASF | civil | company.sector.brighton.fleet_services | 语义行业：舰队勤务（fleet_services） |
| brighton | 归仓食品集团 | Homegranary Foods Group | HOM | civil | company.sector.brighton.food_production | 语义行业：食品生产（food_production） |
| brighton | 门枢船舶重工 | Gateforge Heavy Shipbuilding | GAT | industry | company.sector.brighton.heavy_industry | 语义行业：重工业（heavy_industry） |
| brighton | 安港生物医药 | Safeharbor Biopharma | SAF | medical_research | company.sector.brighton.medical_sciences | 语义行业：医药生科（medical_sciences） |
| brighton | 岸岩资源 | Shorestone Resources | SHR | resources | company.sector.brighton.mining | 语义行业：采矿（mining） |
| brighton | 港冶材料工业 | Harborforge Materials | HAM | resources | company.sector.brighton.refining | 语义行业：精炼（refining） |

#### [HMI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI.csv) · 风险矿业公司

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| HMI | 矿芯先进材料 | Orecore Advanced Materials | ORE | industry | company.sector.hmi.advanced_materials | 语义行业：先进材料（advanced_materials） |
| HMI | 矿町控股 | Campstead Holdings | CAH | civil | company.sector.hmi.consumer_goods | 语义行业：消费品（consumer_goods） |
| HMI | 险峰能源 | Ridgefire Energy | RID | resources | company.sector.hmi.energy_processing | 语义行业：能源加工（energy_processing） |
| HMI | 野航船员服务 | Wildroute Crew Services | WCS | civil | company.sector.hmi.fleet_services | 语义行业：舰队勤务（fleet_services） |
| HMI | 荒穗食品 | Wildgrain Foods | WFO | civil | company.sector.hmi.food_production | 语义行业：食品生产（food_production） |
| HMI | 探钻重工集团 | Drillward Heavy Industries | DHI | industry | company.sector.hmi.heavy_industry | 语义行业：重工业（heavy_industry） |
| HMI | 红水生物医药 | Redwater Biopharma | EDW | medical_research | company.sector.hmi.medical_sciences | 语义行业：医药生科（medical_sciences） |
| HMI | 鸦岩资源集团 | Ravenrock Resources Group | RAV | resources | company.sector.hmi.mining | 语义行业：采矿（mining） |
| HMI | 赤矿材料工业 | Redore Materials | MAT | resources | company.sector.hmi.refining | 语义行业：精炼（refining） |

#### [Imperium.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Imperium.csv) · 星际帝国

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| interstellarimperium | 法典精密制造 | Codex Precision Manufacturing | CPM | industry | company.sector.interstellarimperium.advanced_materials | 语义行业：先进材料（advanced_materials） |
| interstellarimperium | 邸居控股 | Palatine Holdings | PAL | civil | company.sector.interstellarimperium.consumer_goods | 语义行业：消费品（consumer_goods） |
| interstellarimperium | 金杖能源集团 | Scepter Energy Group | SCE | resources | company.sector.interstellarimperium.energy_processing | 语义行业：能源加工（energy_processing） |
| interstellarimperium | 御旨星际航务 | Edict Interstellar Marine | EIM | civil | company.sector.interstellarimperium.fleet_services | 语义行业：舰队勤务（fleet_services） |
| interstellarimperium | 御麦食品 | Regalis Foods | REG | civil | company.sector.interstellarimperium.food_production | 语义行业：食品生产（food_production） |
| interstellarimperium | 鹰旗重工集团 | Aquiline Industries Group | AGI | industry | company.sector.interstellarimperium.heavy_industry | 语义行业：重工业（heavy_industry） |
| interstellarimperium | 圣契生物医药 | Sancta Biopharma | SAN | medical_research | company.sector.interstellarimperium.medical_sciences | 语义行业：医药生科（medical_sciences） |
| interstellarimperium | 紫曜资源 | Regalite Resources | RRE | resources | company.sector.interstellarimperium.mining | 语义行业：采矿（mining） |
| interstellarimperium | 元老材料工业 | Senator Materials | SEN | resources | company.sector.interstellarimperium.refining | 语义行业：精炼（refining） |

#### [Jadeite_design.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Jadeite_design.csv) · 翡翠工程局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Jadeite_design | 晶阵精密材料 | Latticearray Precision Materials | LPM | industry | company.sector.jadeite_design.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Jadeite_design | 玉庭国际 | Jadecourt International | JAD | civil | company.sector.jadeite_design.consumer_goods | 语义行业：消费品（consumer_goods） |
| Jadeite_design | 折射能源系统 | Refract Energy Systems | REF | resources | company.sector.jadeite_design.energy_processing | 语义行业：能源加工（energy_processing） |
| Jadeite_design | 游晶船员服务 | Driftgem Crew Services | DCS | civil | company.sector.jadeite_design.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Jadeite_design | 石芽食品工业 | Lithosprout Food Industries | LFI | civil | company.sector.jadeite_design.food_production | 语义行业：食品生产（food_production） |
| Jadeite_design | 切晶重工集团 | Cutcrystal Heavy Industries | CHI | industry | company.sector.jadeite_design.heavy_industry | 语义行业：重工业（heavy_industry） |
| Jadeite_design | 晶生生物医药 | Crystalgen Biopharma | CRB | medical_research | company.sector.jadeite_design.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Jadeite_design | 硅原资源集团 | Siliconfield Resources Group | SIR | resources | company.sector.jadeite_design.mining | 语义行业：采矿（mining） |
| Jadeite_design | 棱面材料工业 | Facet Materials | FAM | resources | company.sector.jadeite_design.refining | 语义行业：精炼（refining） |

#### [JKF.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/JKF.csv) · 极客联盟（J GEEK Federation）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| jkf | 极核先进材料 | Geekcore Advanced Materials | GAM | industry | company.sector.jkf.advanced_materials | 语义行业：先进材料（advanced_materials） |
| jkf | 方块国际 | Blocknest International | BLO | civil | company.sector.jkf.consumer_goods | 语义行业：消费品（consumer_goods） |
| jkf | 聚光能源 | Photostack Energy | PHO | resources | company.sector.jkf.energy_processing | 语义行业：能源加工（energy_processing） |
| jkf | 联机舰队保障 | Linkfleet Fleet Support | LSF | civil | company.sector.jkf.fleet_services | 语义行业：舰队勤务（fleet_services） |
| jkf | 九禾食品 | Ninegrain Foods | NIN | civil | company.sector.jkf.food_production | 语义行业：食品生产（food_production） |
| jkf | 极客重工集团 | Geek Heavy Industries | GHI | industry | company.sector.jkf.heavy_industry | 语义行业：重工业（heavy_industry） |
| jkf | 比特生物医药 | Bitcare Biopharma | BIT | medical_research | company.sector.jkf.medical_sciences | 语义行业：医药生科（medical_sciences） |
| jkf | 晶源资源 | Crystal Origin Resources | COR | resources | company.sector.jkf.mining | 语义行业：采矿（mining） |
| jkf | 量子材料工业 | Quantar Materials | QUA | resources | company.sector.jkf.refining | 语义行业：精炼（refining） |
| jkf_PJ | 终穹材料科技 | Endvault Materials Tech | ETM | industry | company.sector.jkf_pj.advanced_materials | 语义行业：先进材料（advanced_materials） |
| jkf_PJ | 工友集团 | Workers' Group | WOR | civil | company.sector.jkf_pj.consumer_goods | 语义行业：消费品（consumer_goods） |
| jkf_PJ | 裂变能源系统 | Fission Energy Systems | FIS | resources | company.sector.jkf_pj.energy_processing | 语义行业：能源加工（energy_processing） |
| jkf_PJ | 阶轨船员服务 | Tierrail Crew Services | TIC | civil | company.sector.jkf_pj.fleet_services | 语义行业：舰队勤务（fleet_services） |
| jkf_PJ | 口粮食品 | Ration Foods | RAF | civil | company.sector.jkf_pj.food_production | 语义行业：食品生产（food_production） |
| jkf_PJ | 破晓重工 | Daybreak Heavy Industries | DAY | industry | company.sector.jkf_pj.heavy_industry | 语义行业：重工业（heavy_industry） |
| jkf_PJ | 反证生物医药 | Counterproof Biopharma | OUN | medical_research | company.sector.jkf_pj.medical_sciences | 语义行业：医药生科（medical_sciences） |
| jkf_PJ | 能晶资源集团 | Powercrystal Resources | POW | resources | company.sector.jkf_pj.mining | 语义行业：采矿（mining） |
| jkf_PJ | 阶晶材料工业 | Ordertier Materials | ORM | resources | company.sector.jkf_pj.refining | 语义行业：精炼（refining） |

#### [JYD.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/JYD.csv) · 鬣犬矿业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| JYD | 拾光材料工业 | Scrapglow Materials | SCR | industry | company.sector.jyd.advanced_materials | 语义行业：先进材料（advanced_materials） |
| JYD | 边铺集团 | Rimshop Group | RIM | civil | company.sector.jyd.consumer_goods | 语义行业：消费品（consumer_goods） |
| JYD | 野火能源 | Wildspark Energy | WIE | resources | company.sector.jyd.energy_processing | 语义行业：能源加工（energy_processing） |
| JYD | 尘带舰队勤务 | Dustbelt Fleet Services | DUF | civil | company.sector.jyd.fleet_services | 语义行业：舰队勤务（fleet_services） |
| JYD | 碎麦食品 | Scrapwheat Foods | SCF | civil | company.sector.jyd.food_production | 语义行业：食品生产（food_production） |
| JYD | 铁犬重工 | Irondog Heavy Industries | IHI | industry | company.sector.jyd.heavy_industry | 语义行业：重工业（heavy_industry） |
| JYD | 坑道生物医药 | Tunnelmed Biopharma | TUN | medical_research | company.sector.jyd.medical_sciences | 语义行业：医药生科（medical_sciences） |
| JYD | 狗星矿业集团 | Dogstar Mining Group | DGM | resources | company.sector.jyd.mining | 语义行业：采矿（mining） |
| JYD | 炼旧循环材料 | Reloop Circular Materials | REL | resources | company.sector.jyd.refining | 语义行业：精炼（refining） |

#### [kadur_remnant.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kadur_remnant.csv) · 卡杜尔残党

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| kadur_remnant | 遗火精密工业 | Relicflame Precision Industries | RPI | industry | company.sector.kadur_remnant.advanced_materials | 语义行业：先进材料（advanced_materials） |
| kadur_remnant | 遗庭实业 | Remnant Court Enterprises | RCE | civil | company.sector.kadur_remnant.consumer_goods | 语义行业：消费品（consumer_goods） |
| kadur_remnant | 殉光能源 | Martyrlight Energy | MAR | resources | company.sector.kadur_remnant.energy_processing | 语义行业：能源加工（energy_processing） |
| kadur_remnant | 朝圣者航务 | Pilgrim Marine | PMA | civil | company.sector.kadur_remnant.fleet_services | 语义行业：舰队勤务（fleet_services） |
| kadur_remnant | 归粮粮油集团 | Homegrain Grain Group | HGG | civil | company.sector.kadur_remnant.food_production | 语义行业：食品生产（food_production） |
| kadur_remnant | 苦行重工 | Penitent Heavy Industries | PEN | industry | company.sector.kadur_remnant.heavy_industry | 语义行业：重工业（heavy_industry） |
| kadur_remnant | 痕愈生命科学 | Scarheal Life Sciences | SCA | medical_research | company.sector.kadur_remnant.medical_sciences | 语义行业：医药生科（medical_sciences） |
| kadur_remnant | 烬灰资源 | Ashfall Resources | ASR | resources | company.sector.kadur_remnant.mining | 语义行业：采矿（mining） |
| kadur_remnant | 圣炉材料工业 | Sacrforge Materials | SAC | resources | company.sector.kadur_remnant.refining | 语义行业：精炼（refining） |

#### [kk.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kk.csv) · 天工联合船舶设计局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| CFU | 穹工精密制造 | Aetherworks Precision Manufacturing | APM | industry | company.sector.cfu.advanced_materials | 语义行业：先进材料（advanced_materials） |
| CFU | 灯织股份 | Glowloom Stock Corporation | GSC | civil | company.sector.cfu.consumer_goods | 语义行业：消费品（consumer_goods） |
| CFU | 绕组能源科技 | Coilspire Energy Technologies | CET | resources | company.sector.cfu.energy_processing | 语义行业：能源加工（energy_processing） |
| CFU | 流光舰队勤务 | Lumenfleet Fleet Services | LFS | civil | company.sector.cfu.fleet_services | 语义行业：舰队勤务（fleet_services） |
| CFU | 谷匠食品工业 | Grainforge Food Industries | GFI | civil | company.sector.cfu.food_production | 语义行业：食品生产（food_production） |
| CFU | 天工造船集团 | Celestial Shipbuilding Group | CSG | industry | company.sector.cfu.heavy_industry | 语义行业：重工业（heavy_industry） |
| CFU | 织命生物医药 | Lifeweave Biopharma | LIF | medical_research | company.sector.cfu.medical_sciences | 语义行业：医药生科（medical_sciences） |
| CFU | 晶脉资源集团 | Latticevein Resource Group | LRG | resources | company.sector.cfu.mining | 语义行业：采矿（mining） |
| CFU | 棱晶材料集团 | Prismattice Materials Group | PGM | resources | company.sector.cfu.refining | 语义行业：精炼（refining） |

#### [knights_of_ludd.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/knights_of_ludd.csv) · 卢德骑士团

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| knights_of_selkie | 祷刃精密系统 | Prayerblade Precision Systems | PRA | industry | company.sector.knights_of_selkie.advanced_materials | 语义行业：先进材料（advanced_materials） |
| knights_of_selkie | 和庭控股 | Hearthpact Holdings | HEH | civil | company.sector.knights_of_selkie.consumer_goods | 语义行业：消费品（consumer_goods） |
| knights_of_selkie | 明烛能源科技 | Vigilflame Energy Technologies | VET | resources | company.sector.knights_of_selkie.energy_processing | 语义行业：能源加工（energy_processing） |
| knights_of_selkie | 巡誓星际航务 | Vowwatch Interstellar Marine | VIM | civil | company.sector.knights_of_selkie.fleet_services | 语义行业：舰队勤务（fleet_services） |
| knights_of_selkie | 穗誓食品工业 | Grainvow Food Industries | GRF | civil | company.sector.knights_of_selkie.food_production | 语义行业：食品生产（food_production） |
| knights_of_selkie | 盾骑军工集团 | Shieldknight Arms Group | SAG | industry | company.sector.knights_of_selkie.heavy_industry | 语义行业：重工业（heavy_industry） |
| knights_of_selkie | 慈护生物医药 | Mercare Biopharma | MER | medical_research | company.sector.knights_of_selkie.medical_sciences | 语义行业：医药生科（medical_sciences） |
| knights_of_selkie | 圣岩资源集团 | Sanctstone Resources Group | SGR | resources | company.sector.knights_of_selkie.mining | 语义行业：采矿（mining） |
| knights_of_selkie | 誓钢材料工业 | Vowsteel Materials | VOW | resources | company.sector.knights_of_selkie.refining | 语义行业：精炼（refining） |

#### [kyeltziv.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kyeltziv.csv) · 凯尔捷夫技术官僚

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| kyeltziv | 律动精密材料 | Rhythmtech Precision Materials | RPM | industry | company.sector.kyeltziv.advanced_materials | 语义行业：先进材料（advanced_materials） |
| kyeltziv | 机巢控股 | Dronehive Holdings | DRO | civil | company.sector.kyeltziv.consumer_goods | 语义行业：消费品（consumer_goods） |
| kyeltziv | 相变能源集团 | Phasechange Energy Group | PGE | resources | company.sector.kyeltziv.energy_processing | 语义行业：能源加工（energy_processing） |
| kyeltziv | 新巢船员服务 | Neohive Crew Services | NCS | civil | company.sector.kyeltziv.fleet_services | 语义行业：舰队勤务（fleet_services） |
| kyeltziv | 巢穗食品工业 | Hivespire Food Industries | HFI | civil | company.sector.kyeltziv.food_production | 语义行业：食品生产（food_production） |
| kyeltziv | 同调机械集团 | Synchrodrone Machinery Group | SYM | industry | company.sector.kyeltziv.heavy_industry | 语义行业：重工业（heavy_industry） |
| kyeltziv | 域芯生物科技 | Fieldcore Biotech | FIB | medical_research | company.sector.kyeltziv.medical_sciences | 语义行业：医药生科（medical_sciences） |
| kyeltziv | 稀相资源集团 | Exoticphase Resources Group | EGR | resources | company.sector.kyeltziv.mining | 语义行业：采矿（mining） |
| kyeltziv | 同晶材料工业 | Synthcrystal Materials | SYN | resources | company.sector.kyeltziv.refining | 语义行业：精炼（refining） |

#### [LLI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/LLI.csv) · 楼兰军工综合体

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| LLI | 星铠先进材料 | Starkit Advanced Materials | STA | industry | company.sector.lli.advanced_materials | 语义行业：先进材料（advanced_materials） |
| LLI | 戍城实业 | Fortressline Enterprises | FOE | civil | company.sector.lli.consumer_goods | 语义行业：消费品（consumer_goods） |
| LLI | 朔火能源 | Northflame Energy | NOR | resources | company.sector.lli.energy_processing | 语义行业：能源加工（energy_processing） |
| LLI | 戍途舰队保障 | Guardroute Fleet Support | GSF | civil | company.sector.lli.fleet_services | 语义行业：舰队勤务（fleet_services） |
| LLI | 沙禾农产 | Duneoats Agrifoods | DUN | civil | company.sector.lli.food_production | 语义行业：食品生产（food_production） |
| LLI | 关城重工集团 | Gatewall Works Group | GWG | industry | company.sector.lli.heavy_industry | 语义行业：重工业（heavy_industry） |
| LLI | 护军生物医药 | Legioncare Biopharma | LEG | medical_research | company.sector.lli.medical_sciences | 语义行业：医药生科（medical_sciences） |
| LLI | 岩誓资源集团 | Rockvow Resources Group | ROG | resources | company.sector.lli.mining | 语义行业：采矿（mining） |
| LLI | 铸誓材料工业 | Forgevow Materials | RGE | resources | company.sector.lli.refining | 语义行业：精炼（refining） |

#### [looted_sector_cn.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/looted_sector_cn.csv) · 绿皮星域 中文版

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| ls_ba | 碎骨材料工业 | Bonesplitter Materials | BON | industry | company.sector.ls_ba.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_ba | 骨棚实业 | Boneshed Enterprises | BOE | civil | company.sector.ls_ba.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_ba | 爆燃能源 | Blastburn Energy | BLE | resources | company.sector.ls_ba.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_ba | 掠影佣兵勤务 | Raidshadow Mercenary Services | RMS | civil | company.sector.ls_ba.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_ba | 牙麦食品集团 | Tuskwheat Foods Group | TGF | civil | company.sector.ls_ba.food_production | 语义行业：食品生产（food_production） |
| ls_ba | 血斧军工集团 | Bloodaxe Arms Group | BAG | industry | company.sector.ls_ba.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_ba | 血缝战地医药 | Bloodstitch Field Pharma | BFP | medical_research | company.sector.ls_ba.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_ba | 赤牙资源 | Redfang Resources | EDF | resources | company.sector.ls_ba.mining | 语义行业：采矿（mining） |
| ls_ba | 赤炉冶金 | Redfurnace Metallurgy | MET | resources | company.sector.ls_ba.refining | 语义行业：精炼（refining） |
| ls_bm | 闪光精密部件 | Glittertech Precision Components | GPC | industry | company.sector.ls_bm.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_bm | 阔铺国际 | Luxmarket International | LUX | civil | company.sector.ls_bm.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_bm | 霓光能源 | Neoglow Energy | NEO | resources | company.sector.ls_bm.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_bm | 夜贸船员服务 | Nighttrade Crew Services | NIC | civil | company.sector.ls_bm.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_bm | 金牙食品集团 | Goldtusk Foods Group | GGF | civil | company.sector.ls_bm.food_production | 语义行业：食品生产（food_production） |
| ls_bm | 阔斧重工集团 | Richcleaver Heavy Industries | RIC | industry | company.sector.ls_bm.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_bm | 月护生物医药 | Moonmed Biopharma | MOO | medical_research | company.sector.ls_bm.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_bm | 银月资源 | Silvermoon Resources | ILV | resources | company.sector.ls_bm.mining | 语义行业：采矿（mining） |
| ls_bm | 铸牙材料工业 | Toothforge Materials | TOO | resources | company.sector.ls_bm.refining | 语义行业：精炼（refining） |
| ls_ds | 蓝芯材料科技 | Bluecore Materials Tech | BTM | industry | company.sector.ls_ds.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_ds | 幸铺实业 | Luckmart Enterprises | LUC | civil | company.sector.ls_ds.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_ds | 鬼火能源 | Ghostfire Energy | GHO | resources | company.sector.ls_ds.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_ds | 拾海兵员服务 | Wrecktide Troop Services | WTS | civil | company.sector.ls_ds.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_ds | 蓝菇食品集团 | Bluecap Foods Group | BGF | civil | company.sector.ls_ds.food_production | 语义行业：食品生产（food_production） |
| ls_ds | 拆舰重工集团 | Breakwake Heavy Industries | BHI | industry | company.sector.ls_ds.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_ds | 骨缝生物医药 | Boneweld Biopharma | BOB | medical_research | company.sector.ls_ds.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_ds | 颅岩资源 | Skullrock Resources | SKU | resources | company.sector.ls_ds.mining | 语义行业：采矿（mining） |
| ls_ds | 拾钢循环材料 | Scrapsteel Circular Materials | SCM | resources | company.sector.ls_ds.refining | 语义行业：精炼（refining） |
| ls_es | 疾星精密系统 | Rushstar Precision Systems | RPS | industry | company.sector.ls_es.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_es | 喧市实业 | Loudmarket Enterprises | LOU | civil | company.sector.ls_es.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_es | 竞燃能源 | Raceburn Energy | RAE | resources | company.sector.ls_es.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_es | 飙航船员服务 | Dashfleet Crew Services | DAS | civil | company.sector.ls_es.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_es | 速穗食品 | Fastgrain Foods | FAF | civil | company.sector.ls_es.food_production | 语义行业：食品生产（food_production） |
| ls_es | 疾铸重工集团 | Rapidforge Heavy Industries | RAP | industry | company.sector.ls_es.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_es | 急护生物医药 | Rushcare Biopharma | RUS | medical_research | company.sector.ls_es.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_es | 灰轨资源 | Ashtrail Resources | ARE | resources | company.sector.ls_es.mining | 语义行业：采矿（mining） |
| ls_es | 铬红材料工业 | Chromered Materials | CHR | resources | company.sector.ls_es.refining | 语义行业：精炼（refining） |
| ls_go | 战核工业材料 | Warcore Industrial Materials | WIM | industry | company.sector.ls_go.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_go | 铁棚实业 | Ironhut Enterprises | IRE | civil | company.sector.ls_go.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_go | 烈日能源 | Hellsun Energy | HEL | resources | company.sector.ls_go.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_go | 冲锋兵员勤务 | Ramfleet Troop Services | RTS | civil | company.sector.ls_go.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_go | 战粮食品集团 | Wargrain Foods Group | WGF | civil | company.sector.ls_go.food_production | 语义行业：食品生产（food_production） |
| ls_go | 碎颚重工集团 | Jawbreak Heavy Industries | JHI | industry | company.sector.ls_go.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_go | 骨钉生物医药 | Bonenail Biopharma | BBI | medical_research | company.sector.ls_go.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_go | 颚矿资源 | Jawmine Resources | JAW | resources | company.sector.ls_go.mining | 语义行业：采矿（mining） |
| ls_go | 蛮钢材料工业 | Brutesteel Materials | BRU | resources | company.sector.ls_go.refining | 语义行业：精炼（refining） |

#### [Mayasuran Navy.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Mayasuran Navy.csv) · 玛雅苏兰海军

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| mayasura | 蓝盾材料工程 | Blueshield Materials Engineering | BEM | industry | company.sector.mayasura.advanced_materials | 语义行业：先进材料（advanced_materials） |
| mayasura | 港居集团 | Harborline Group | GRO | civil | company.sector.mayasura.consumer_goods | 语义行业：消费品（consumer_goods） |
| mayasura | 潮汐能源 | Tidal Energy | TIE | resources | company.sector.mayasura.energy_processing | 语义行业：能源加工（energy_processing） |
| mayasura | 澜航舰队勤务 | Wavefleet Fleet Services | WAF | civil | company.sector.mayasura.fleet_services | 语义行业：舰队勤务（fleet_services） |
| mayasura | 海禾食品 | Tidegrain Foods | TIF | civil | company.sector.mayasura.food_production | 语义行业：食品生产（food_production） |
| mayasura | 加鲁达船舶重工 | Garuda Heavy Shipbuilding | GSH | industry | company.sector.mayasura.heavy_industry | 语义行业：重工业（heavy_industry） |
| mayasura | 澄湾生物医药 | Clear Bay Biopharma | CBB | medical_research | company.sector.mayasura.medical_sciences | 语义行业：医药生科（medical_sciences） |
| mayasura | 澜脊资源集团 | Wavecrest Resources Group | WAV | resources | company.sector.mayasura.mining | 语义行业：采矿（mining） |
| mayasura | 湾炉材料工业 | Bayforge Materials | BAY | resources | company.sector.mayasura.refining | 语义行业：精炼（refining） |

#### [mayorate.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/mayorate.csv) · 市长领

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| mayorate | 自治精密工业 | Autonomic Precision Industries | API | industry | company.sector.mayorate.advanced_materials | 语义行业：先进材料（advanced_materials） |
| mayorate | 城居实业 | Urbana Enterprises | URB | civil | company.sector.mayorate.consumer_goods | 语义行业：消费品（consumer_goods） |
| mayorate | 枢机能源 | Civicore Energy | CIV | resources | company.sector.mayorate.energy_processing | 语义行业：能源加工（energy_processing） |
| mayorate | 外域星际航务 | Outland Interstellar Marine | OIM | civil | company.sector.mayorate.fleet_services | 语义行业：舰队勤务（fleet_services） |
| mayorate | 安城粮油集团 | Metrograin Foods Group | MGF | civil | company.sector.mayorate.food_production | 语义行业：食品生产（food_production） |
| mayorate | 都会重工系统 | Metroforge Industrial Systems | MIS | industry | company.sector.mayorate.heavy_industry | 语义行业：重工业（heavy_industry） |
| mayorate | 公卫生物医药 | Publicare Biopharma | PUB | medical_research | company.sector.mayorate.medical_sciences | 语义行业：医药生科（medical_sciences） |
| mayorate | 井城资源 | Wellcity Resources | WEL | resources | company.sector.mayorate.mining | 语义行业：采矿（mining） |
| mayorate | 机造材料工业 | Machinformed Materials | MAC | resources | company.sector.mayorate.refining | 语义行业：精炼（refining） |

#### [mik.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/mik.csv) · 秘甘智库

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| mik | 神经材料科技 | Neurofield Materials Technologies | NMT | industry | company.sector.mik.advanced_materials | 语义行业：先进材料（advanced_materials） |
| mik | 甘居实业 | Mellow Enterprises | MEL | civil | company.sector.mik.consumer_goods | 语义行业：消费品（consumer_goods） |
| mik | 光合能源科技 | Photosyn Energy Technologies | PET | resources | company.sector.mik.energy_processing | 语义行业：能源加工（energy_processing） |
| mik | 果航船员服务 | Orbitgrove Crew Services | ORC | civil | company.sector.mik.fleet_services | 语义行业：舰队勤务（fleet_services） |
| mik | 橘田食品集团 | Orangefield Foods Group | OGF | civil | company.sector.mik.food_production | 语义行业：食品生产（food_production） |
| mik | 智园重工系统 | Cognition Heavy Systems | COG | industry | company.sector.mik.heavy_industry | 语义行业：重工业（heavy_industry） |
| mik | 甘泉生物医药 | Nectarwell Biopharma | NEB | medical_research | company.sector.mik.medical_sciences | 语义行业：医药生科（medical_sciences） |
| mik | 橙岩资源集团 | Orangerock Resource Group | ORA | resources | company.sector.mik.mining | 语义行业：采矿（mining） |
| mik | 蜜晶材料工业 | Nectarcrystal Materials | NEC | resources | company.sector.mik.refining | 语义行业：精炼（refining） |

#### [misaier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/misaier.csv) · 迷赛尔科技

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| misaier | 迷赛尔材料系统 | Misaier Materials Systems | MMS | industry | company.sector.misaier.advanced_materials | 语义行业：先进材料（advanced_materials） |
| misaier | 谜居国际 | Vapor International | VAP | civil | company.sector.misaier.consumer_goods | 语义行业：消费品（consumer_goods） |
| misaier | 幻能动力系统 | Phantasm Power Systems | PPS | resources | company.sector.misaier.energy_processing | 语义行业：能源加工（energy_processing） |
| misaier | 隐航船员服务 | Veilroute Crew Services | VCR | civil | company.sector.misaier.fleet_services | 语义行业：舰队勤务（fleet_services） |
| misaier | 幻田食品工业 | Miragefield Food Industries | MFI | civil | company.sector.misaier.food_production | 语义行业：食品生产（food_production） |
| misaier | 幻理重工集团 | Logicforge Heavy Industries | LOG | industry | company.sector.misaier.heavy_industry | 语义行业：重工业（heavy_industry） |
| misaier | 幻合生物医药 | Mirage Biopharma | MIB | medical_research | company.sector.misaier.medical_sciences | 语义行业：医药生科（medical_sciences） |
| misaier | 模组资源集团 | Modulith Resources Group | MGR | resources | company.sector.misaier.mining | 语义行业：采矿（mining） |
| misaier | 格配材料集团 | Assemblix Materials Group | AGM | resources | company.sector.misaier.refining | 语义行业：精炼（refining） |

#### [MPS.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/MPS.csv) · 天船三星海物流

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| MirfakParcelService | 路由精密部件 | Routemesh Precision Components | RPR | industry | company.sector.mirfakparcelservice.advanced_materials | 语义行业：先进材料（advanced_materials） |
| MirfakParcelService | 包裹实业 | Parcel Enterprises | PAE | civil | company.sector.mirfakparcelservice.consumer_goods | 语义行业：消费品（consumer_goods） |
| MirfakParcelService | 航标能源系统 | Waymark Energy Systems | WES | resources | company.sector.mirfakparcelservice.energy_processing | 语义行业：能源加工（energy_processing） |
| MirfakParcelService | 航途舰队保障 | Wayline Fleet Support | WSF | civil | company.sector.mirfakparcelservice.fleet_services | 语义行业：舰队勤务（fleet_services） |
| MirfakParcelService | 驿路食品集团 | Routelane Foods Group | ROU | civil | company.sector.mirfakparcelservice.food_production | 语义行业：食品生产（food_production） |
| MirfakParcelService | 星运船舶工业 | Starhaul Shipbuilding | SSH | industry | company.sector.mirfakparcelservice.heavy_industry | 语义行业：重工业（heavy_industry） |
| MirfakParcelService | 随船生物医药 | Shipcare Biopharma | SHB | medical_research | company.sector.mirfakparcelservice.medical_sciences | 语义行业：医药生科（medical_sciences） |
| MirfakParcelService | 星舱资源集团 | Starhold Resources Group | TAR | resources | company.sector.mirfakparcelservice.mining | 语义行业：采矿（mining） |
| MirfakParcelService | 蓝钢材料工业 | Blueforged Materials | BMA | resources | company.sector.mirfakparcelservice.refining | 语义行业：精炼（refining） |

#### [Nightcross.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Nightcross.csv) · 夜十字军械

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| nightcross | 夜巡精密材料 | Nightwatch Precision Materials | NPM | industry | company.sector.nightcross.advanced_materials | 语义行业：先进材料（advanced_materials） |
| nightcross | 暮色控股 | Duskrest Holdings | DUH | civil | company.sector.nightcross.consumer_goods | 语义行业：消费品（consumer_goods） |
| nightcross | 夜核能源 | Nightcore Energy | NIE | resources | company.sector.nightcross.energy_processing | 语义行业：能源加工（energy_processing） |
| nightcross | 星哨舰队勤务 | Starwatch Fleet Services | STF | civil | company.sector.nightcross.fleet_services | 语义行业：舰队勤务（fleet_services） |
| nightcross | 夜麦食品 | Nightgrain Foods | NIF | civil | company.sector.nightcross.food_production | 语义行业：食品生产（food_production） |
| nightcross | 鸦锻重工集团 | Ravenforge Heavy Industries | RAH | industry | company.sector.nightcross.heavy_industry | 语义行业：重工业（heavy_industry） |
| nightcross | 暗羽生物医药 | Darkwing Biopharma | DAB | medical_research | company.sector.nightcross.medical_sciences | 语义行业：医药生科（medical_sciences） |
| nightcross | 夜鸦资源集团 | Nightraven Resources Group | NIR | resources | company.sector.nightcross.mining | 语义行业：采矿（mining） |
| nightcross | 星痕材料工业 | Starscar Materials | STM | resources | company.sector.nightcross.refining | 语义行业：精炼（refining） |

#### [nomads.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/nomads.csv) · 游牧民族

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| nomads | 星舟材料工业 | Starbarge Materials | ARB | industry | company.sector.nomads.advanced_materials | 语义行业：先进材料（advanced_materials） |
| nomads | 迁徙控股 | Drift Holdings | DRI | civil | company.sector.nomads.consumer_goods | 语义行业：消费品（consumer_goods） |
| nomads | 长路能源集团 | Longroad Energy Group | LGE | resources | company.sector.nomads.energy_processing | 语义行业：能源加工（energy_processing） |
| nomads | 无岸船员服务 | Shoreless Crew Services | SCS | civil | company.sector.nomads.fleet_services | 语义行业：舰队勤务（fleet_services） |
| nomads | 篷车食品集团 | Wagonwheat Foods Group | WAG | civil | company.sector.nomads.food_production | 语义行业：食品生产（food_production） |
| nomads | 舷焊重工联合体 | Hullweld Heavy Combine | HCH | industry | company.sector.nomads.heavy_industry | 语义行业：重工业（heavy_industry） |
| nomads | 旅途生物医药 | Wayfarer Biopharma | WAY | medical_research | company.sector.nomads.medical_sciences | 语义行业：医药生科（medical_sciences） |
| nomads | 浮牧资源 | Driftgrazing Resources | DRR | resources | company.sector.nomads.mining | 语义行业：采矿（mining） |
| nomads | 舱壁材料工业 | Hullwall Materials | HUM | resources | company.sector.nomads.refining | 语义行业：精炼（refining） |

#### [ORK.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ORK.csv) · 布塔赫联盟

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| orks | 布塔精密制造 | Bultach Precision Manufacturing | BPM | industry | company.sector.orks.advanced_materials | 语义行业：先进材料（advanced_materials） |
| orks | 粗麦集团 | Roughgrain Group | RGR | civil | company.sector.orks.consumer_goods | 语义行业：消费品（consumer_goods） |
| orks | 地火能源 | Underfire Energy | UNE | resources | company.sector.orks.energy_processing | 语义行业：能源加工（energy_processing） |
| orks | 岩群舰队保障 | Rockflotilla Fleet Support | ROS | civil | company.sector.orks.fleet_services | 语义行业：舰队勤务（fleet_services） |
| orks | 岩灶食品工业 | Rockhearth Food Industries | RFI | civil | company.sector.orks.food_production | 语义行业：食品生产（food_production） |
| orks | 岩脊重工集团 | Rokridge Heavy Industries Group | ROH | industry | company.sector.orks.heavy_industry | 语义行业：重工业（heavy_industry） |
| orks | 碎石生物医药 | Rubble Biopharma | RUB | medical_research | company.sector.orks.medical_sciences | 语义行业：医药生科（medical_sciences） |
| orks | 岩垒资源 | Rokworks Resources | ROK | resources | company.sector.orks.mining | 语义行业：采矿（mining） |
| orks | 熔岩材料工业 | Lavacast Materials | LAV | resources | company.sector.orks.refining | 语义行业：精炼（refining） |

#### [Polaris_Prime.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Polaris_Prime.csv) · 北极星之首（Polaris Prime）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| plsp | 霜轨材料系统 | Frostrail Materials Systems | FRO | industry | company.sector.plsp.advanced_materials | 语义行业：先进材料（advanced_materials） |
| plsp | 寒区实业 | Coldfield Enterprises | COL | civil | company.sector.plsp.consumer_goods | 语义行业：消费品（consumer_goods） |
| plsp | 冰核能源 | Cryocore Energy | CEN | resources | company.sector.plsp.energy_processing | 语义行业：能源加工（energy_processing） |
| plsp | 北境舰队勤务 | Norward Fleet Services | NFS | civil | company.sector.plsp.fleet_services | 语义行业：舰队勤务（fleet_services） |
| plsp | 静雪食品工业 | Hushsnow Food Industries | HUS | civil | company.sector.plsp.food_production | 语义行业：食品生产（food_production） |
| plsp | 开阳重工集团 | Alkaid Industries Group | ALK | industry | company.sector.plsp.heavy_industry | 语义行业：重工业（heavy_industry） |
| plsp | 冻土生物医药 | Permafield Biopharma | PEB | medical_research | company.sector.plsp.medical_sciences | 语义行业：医药生科（medical_sciences） |
| plsp | 天枢资源集团 | Tianshu Resources Group | TIA | resources | company.sector.plsp.mining | 语义行业：采矿（mining） |
| plsp | 冷锻材料工业 | Coldforge Materials | CMA | resources | company.sector.plsp.refining | 语义行业：精炼（refining） |

#### [Red_stripe.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Red_stripe.csv) · 红条骑士团

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| red_stripe | 真理精密材料 | Veritas Precision Materials | VPM | industry | company.sector.red_stripe.advanced_materials | 语义行业：先进材料（advanced_materials） |
| red_stripe | 诚居控股 | Creedhome Holdings | CRH | civil | company.sector.red_stripe.consumer_goods | 语义行业：消费品（consumer_goods） |
| red_stripe | 誓焰能源集团 | Vowflame Energy Group | VGE | resources | company.sector.red_stripe.energy_processing | 语义行业：能源加工（energy_processing） |
| red_stripe | 红誓星际航务 | Redvow Interstellar Marine | REI | civil | company.sector.red_stripe.fleet_services | 语义行业：舰队勤务（fleet_services） |
| red_stripe | 穗信食品工业 | Grainfaith Food Industries | GFO | civil | company.sector.red_stripe.food_production | 语义行业：食品生产（food_production） |
| red_stripe | 圣约工业集团 | Testament Industrial Group | TIG | industry | company.sector.red_stripe.heavy_industry | 语义行业：重工业（heavy_industry） |
| red_stripe | 怜悯生物医药 | Mercyside Biopharma | ERC | medical_research | company.sector.red_stripe.medical_sciences | 语义行业：医药生科（medical_sciences） |
| red_stripe | 誓岩资源集团 | Vowrock Resources Group | VGR | resources | company.sector.red_stripe.mining | 语义行业：采矿（mining） |
| red_stripe | 圣卷材料工业 | Scrollsteel Materials | CRO | resources | company.sector.red_stripe.refining | 语义行业：精炼（refining） |
| red_stripe_vower | 苦修标准部件 | Ascetic Standard Components | ASC | industry | company.sector.red_stripe_vower.advanced_materials | 语义行业：先进材料（advanced_materials） |
| red_stripe_vower | 归庭控股 | Reclaim Holdings | REH | civil | company.sector.red_stripe_vower.consumer_goods | 语义行业：消费品（consumer_goods） |
| red_stripe_vower | 余烬动力 | Ashen Power | APO | resources | company.sector.red_stripe_vower.energy_processing | 语义行业：能源加工（energy_processing） |
| red_stripe_vower | 旧誓佣兵勤务 | Oldoath Mercenary Services | OMS | civil | company.sector.red_stripe_vower.fleet_services | 语义行业：舰队勤务（fleet_services） |
| red_stripe_vower | 归曙农产 | Dawnreturn Agrifoods | DAW | civil | company.sector.red_stripe_vower.food_production | 语义行业：食品生产（food_production） |
| red_stripe_vower | 折桅船舶 | Brokenmast Shipbuilding | BRS | industry | company.sector.red_stripe_vower.heavy_industry | 语义行业：重工业（heavy_industry） |
| red_stripe_vower | 赎罪生物 | Penance Biologics | PBI | medical_research | company.sector.red_stripe_vower.medical_sciences | 语义行业：医药生科（medical_sciences） |
| red_stripe_vower | 砾誓资源 | Gravelvow Resources | GRE | resources | company.sector.red_stripe_vower.mining | 语义行业：采矿（mining） |
| red_stripe_vower | 断梁材料 | Brokenbeam Materials | BRO | resources | company.sector.red_stripe_vower.refining | 语义行业：精炼（refining） |

#### [roider.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/roider.csv) · 星岩工会

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| roider | 岩芯先进材料 | Corestone Advanced Materials | COA | industry | company.sector.roider.advanced_materials | 语义行业：先进材料（advanced_materials） |
| roider | 矿工实业 | Minerlife Enterprises | MIE | civil | company.sector.roider.consumer_goods | 语义行业：消费品（consumer_goods） |
| roider | 深井能源 | Deepwell Energy | DEN | resources | company.sector.roider.energy_processing | 语义行业：能源加工（energy_processing） |
| roider | 小行星船员服务 | Beltrock Crew Services | BCS | civil | company.sector.roider.fleet_services | 语义行业：舰队勤务（fleet_services） |
| roider | 岩笛食品集团 | Rockpiper Foods Group | RGF | civil | company.sector.roider.food_production | 语义行业：食品生产（food_production） |
| roider | 拆甲重工集团 | Platebreak Heavy Industries | PLA | industry | company.sector.roider.heavy_industry | 语义行业：重工业（heavy_industry） |
| roider | 矿灯生物医药 | Minerlight Biopharma | MIN | medical_research | company.sector.roider.medical_sciences | 语义行业：医药生科（medical_sciences） |
| roider | 碎星资源 | Orebreaker Resources | ORR | resources | company.sector.roider.mining | 语义行业：采矿（mining） |
| roider | 熔砾材料工业 | Meltgravel Materials | MMA | resources | company.sector.roider.refining | 语义行业：精炼（refining） |

#### [SCY.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SCY.csv) · 世界之树科研殖民地

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| SCY | 世界树精密部件 | Yggdrasill Precision Components | YPC | industry | company.sector.scy.advanced_materials | 语义行业：先进材料（advanced_materials） |
| SCY | 树居实业 | Treehome Enterprises | EEH | civil | company.sector.scy.consumer_goods | 语义行业：消费品（consumer_goods） |
| SCY | 根能动力 | Rootcore Power | ROP | resources | company.sector.scy.energy_processing | 语义行业：能源加工（energy_processing） |
| SCY | 枝航勤务 | Branchfleet Services | BRA | civil | company.sector.scy.fleet_services | 语义行业：舰队勤务（fleet_services） |
| SCY | 根穗农产 | Rootgrain Agrifoods | ROA | civil | company.sector.scy.food_production | 语义行业：食品生产（food_production） |
| SCY | 赫菲斯托斯船业 | Hephaestus Shipbuilding | HEP | industry | company.sector.scy.heavy_industry | 语义行业：重工业（heavy_industry） |
| SCY | 森芯生物 | Forestcore Biologics | FOB | medical_research | company.sector.scy.medical_sciences | 语义行业：医药生科（medical_sciences） |
| SCY | 根脉资源 | Rootvein Resources | ROR | resources | company.sector.scy.mining | 语义行业：采矿（mining） |
| SCY | 年轮材料 | Ringwood Materials | ING | resources | company.sector.scy.refining | 语义行业：精炼（refining） |

#### [SGB.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SGB.csv) · 链戍集团军

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| SGB | 链网工业材料 | Chainmesh Industrial Materials | CIM | industry | company.sector.sgb.advanced_materials | 语义行业：先进材料（advanced_materials） |
| SGB | 戍堡控股 | Bastionline Holdings | BAH | civil | company.sector.sgb.consumer_goods | 语义行业：消费品（consumer_goods） |
| SGB | 栅能动力 | Gridlock Power | GRI | resources | company.sector.sgb.energy_processing | 语义行业：能源加工（energy_processing） |
| SGB | 监航兵员服务 | Watchchain Troop Services | WAT | civil | company.sector.sgb.fleet_services | 语义行业：舰队勤务（fleet_services） |
| SGB | 锁穗粮油 | Chainsheaf Grain & Oil | CGO | civil | company.sector.sgb.food_production | 语义行业：食品生产（food_production） |
| SGB | 枷铸重工 | Shackleforge Heavy Industries | SHH | industry | company.sector.sgb.heavy_industry | 语义行业：重工业（heavy_industry） |
| SGB | 链甲医药科技 | Chainmed Pharma Tech | CHP | medical_research | company.sector.sgb.medical_sciences | 语义行业：医药生科（medical_sciences） |
| SGB | 链轨资源 | Chainrail Resources | CHA | resources | company.sector.sgb.mining | 语义行业：采矿（mining） |
| SGB | 锁钢材料 | Locksteel Materials | LOC | resources | company.sector.sgb.refining | 语义行业：精炼（refining） |

#### [shadow_ships.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/shadow_ships.csv) · 暗影重建局（WISP版）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| shadow_industry | 暗网材料科技 | Umbraweb Materials Tech | UTM | industry | company.sector.shadow_industry.advanced_materials | 语义行业：先进材料（advanced_materials） |
| shadow_industry | 暮市国际 | Gloammarket International | GLO | civil | company.sector.shadow_industry.consumer_goods | 语义行业：消费品（consumer_goods） |
| shadow_industry | 影核能源 | Shadowcore Energy | SHE | resources | company.sector.shadow_industry.energy_processing | 语义行业：能源加工（energy_processing） |
| shadow_industry | 隐梭舰队服务 | Shadowdart Fleet Services | SHF | civil | company.sector.shadow_industry.fleet_services | 语义行业：舰队勤务（fleet_services） |
| shadow_industry | 影禾食品工业 | Shadegrain Food Industries | SFI | civil | company.sector.shadow_industry.food_production | 语义行业：食品生产（food_production） |
| shadow_industry | 帷锻重工集团 | Veilforge Heavy Industries | VEH | industry | company.sector.shadow_industry.heavy_industry | 语义行业：重工业（heavy_industry） |
| shadow_industry | 帷护生物医药 | Veilcare Biopharma | VEB | medical_research | company.sector.shadow_industry.medical_sciences | 语义行业：医药生科（medical_sciences） |
| shadow_industry | 暗井资源 | Darkwell Resources | DRE | resources | company.sector.shadow_industry.mining | 语义行业：采矿（mining） |
| shadow_industry | 幽钢材料工业 | Umbrasteel Materials | UMM | resources | company.sector.shadow_industry.refining | 语义行业：精炼（refining） |

#### [sikr.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sikr.csv) · 圣艾瑞斯联邦

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| sikr_saniris | 深澜精密材料 | Deepwave Precision Materials | DEP | industry | company.sector.sikr_saniris.advanced_materials | 语义行业：先进材料（advanced_materials） |
| sikr_saniris | 海居实业 | Seacrest Enterprises | EAC | civil | company.sector.sikr_saniris.consumer_goods | 语义行业：消费品（consumer_goods） |
| sikr_saniris | 潮核能源 | Tidecore Energy | TEN | resources | company.sector.sikr_saniris.energy_processing | 语义行业：能源加工（energy_processing） |
| sikr_saniris | 港潮星际航务 | Harbortide Interstellar Marine | HAI | civil | company.sector.sikr_saniris.fleet_services | 语义行业：舰队勤务（fleet_services） |
| sikr_saniris | 双澜食品集团 | Twinwave Foods Group | TWI | civil | company.sector.sikr_saniris.food_production | 语义行业：食品生产（food_production） |
| sikr_saniris | 澜城重工集团 | Tideforge Heavy Industries | TIH | industry | company.sector.sikr_saniris.heavy_industry | 语义行业：重工业（heavy_industry） |
| sikr_saniris | 澜愈生物医药 | Tideheal Biopharma | TIB | medical_research | company.sector.sikr_saniris.medical_sciences | 语义行业：医药生科（medical_sciences） |
| sikr_saniris | 渊脉资源 | Abyssalvein Resources | BYS | resources | company.sector.sikr_saniris.mining | 语义行业：采矿（mining） |
| sikr_saniris | 渊钢材料工业 | Deepsteel Materials | DEM | resources | company.sector.sikr_saniris.refining | 语义行业：精炼（refining） |

#### [Silence_K1eer4y.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Silence_K1eer4y.csv) · 人类联合帝国

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Imperium_of_Man | 机魂精密工业 | Machinspirit Precision Industries | MPI | industry | company.sector.imperium_of_man.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Imperium_of_Man | 帝舍国际 | Regia International | INT | civil | company.sector.imperium_of_man.consumer_goods | 语义行业：消费品（consumer_goods） |
| Imperium_of_Man | 神烛能源 | Votive Energy | VOT | resources | company.sector.imperium_of_man.energy_processing | 语义行业：能源加工（energy_processing） |
| Imperium_of_Man | 星诏航务 | Starwrit Marine | SMA | civil | company.sector.imperium_of_man.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Imperium_of_Man | 诺仓农业 | Novgranary Agriculture | NOV | civil | company.sector.imperium_of_man.food_production | 语义行业：食品生产（food_production） |
| Imperium_of_Man | 铁权重工 | Ironsee Heavy Industries | IRO | industry | company.sector.imperium_of_man.heavy_industry | 语义行业：重工业（heavy_industry） |
| Imperium_of_Man | 圣愈生物 | Sanctcare Biologics | SAB | medical_research | company.sector.imperium_of_man.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Imperium_of_Man | 赤钯资源 | Redpall Resources | EDP | resources | company.sector.imperium_of_man.mining | 语义行业：采矿（mining） |
| Imperium_of_Man | 圣钢材料 | Sanctsteel Materials | NCT | resources | company.sector.imperium_of_man.refining | 语义行业：精炼（refining） |

#### [stardustventures.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/stardustventures.csv) · 星尘风险投资公司（星尘冒险船包）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| stardust_ventures | 星图材料系统 | Starchart Materials Systems | SYS | industry | company.sector.stardust_ventures.advanced_materials | 语义行业：先进材料（advanced_materials） |
| stardust_ventures | 航梦控股 | Dreamwake Holdings | DRH | civil | company.sector.stardust_ventures.consumer_goods | 语义行业：消费品（consumer_goods） |
| stardust_ventures | 风眼能源集团 | Stormeye Energy Group | STO | resources | company.sector.stardust_ventures.energy_processing | 语义行业：能源加工（energy_processing） |
| stardust_ventures | 深空船员服务 | Deepspace Crew Services | DEC | civil | company.sector.stardust_ventures.fleet_services | 语义行业：舰队勤务（fleet_services） |
| stardust_ventures | 彗穗食品工业 | Cometsheaf Food Industries | CFI | civil | company.sector.stardust_ventures.food_production | 语义行业：食品生产（food_production） |
| stardust_ventures | 远航重工系统 | Longvoyage Industrial Systems | LIS | industry | company.sector.stardust_ventures.heavy_industry | 语义行业：重工业（heavy_industry） |
| stardust_ventures | 彗医生物医药 | Cometmed Biopharma | COB | medical_research | company.sector.stardust_ventures.medical_sciences | 语义行业：医药生科（medical_sciences） |
| stardust_ventures | 星屑资源集团 | Starduster Resources Group | STG | resources | company.sector.stardust_ventures.mining | 语义行业：采矿（mining） |
| stardust_ventures | 流星材料工业 | Meteoric Materials | ETE | resources | company.sector.stardust_ventures.refining | 语义行业：精炼（refining） |

#### [Sylphon_RnD.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Sylphon_RnD.csv) · 希尔芬研究所

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| sylphon | 希尔芬材料科技 | Sylphon Materials Technologies | SYL | industry | company.sector.sylphon.advanced_materials | 语义行业：先进材料（advanced_materials） |
| sylphon | 铃居控股 | Bellhome Holdings | BEL | civil | company.sector.sylphon.consumer_goods | 语义行业：消费品（consumer_goods） |
| sylphon | 风轨动力 | Windrail Power | WIP | resources | company.sector.sylphon.energy_processing | 语义行业：能源加工（energy_processing） |
| sylphon | 轻风航务 | Zephyrfleet Marine | ZEP | civil | company.sector.sylphon.fleet_services | 语义行业：舰队勤务（fleet_services） |
| sylphon | 风麦食品 | Windgrain Foods | WIF | civil | company.sector.sylphon.food_production | 语义行业：食品生产（food_production） |
| sylphon | 气动重工 | Aeroforge Heavy Industries | AHI | industry | company.sector.sylphon.heavy_industry | 语义行业：重工业（heavy_industry） |
| sylphon | 清息生物医药 | Calmbreath Biopharma | CAL | medical_research | company.sector.sylphon.medical_sciences | 语义行业：医药生科（medical_sciences） |
| sylphon | 气流资源 | Aircurrent Resources | AIR | resources | company.sector.sylphon.mining | 语义行业：采矿（mining） |
| sylphon | 风晶材料 | Galecrystal Materials | GAL | resources | company.sector.sylphon.refining | 语义行业：精炼（refining） |

#### [TouchOfVanilla_vri.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/TouchOfVanilla_vri.csv) · 沃兰缇亚归复局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| vri | 回春材料科技 | Renewal Materials Technologies | RMT | industry | company.sector.vri.advanced_materials | 语义行业：先进材料（advanced_materials） |
| vri | 返居实业 | Reclaimhome Enterprises | ECL | civil | company.sector.vri.consumer_goods | 语义行业：消费品（consumer_goods） |
| vri | 旧壤能源 | Oldsoil Energy | OLD | resources | company.sector.vri.energy_processing | 语义行业：能源加工（energy_processing） |
| vri | 旧疆航务 | Oldreach Marine | LDR | civil | company.sector.vri.fleet_services | 语义行业：舰队勤务（fleet_services） |
| vri | 复疆农产 | Revoldia Agrifoods | REV | civil | company.sector.vri.food_production | 语义行业：食品生产（food_production） |
| vri | 重铸工业 | Reforge Industries | IND | industry | company.sector.vri.heavy_industry | 语义行业：重工业（heavy_industry） |
| vri | 新生生物医药 | Newbirth Biopharma | EWB | medical_research | company.sector.vri.medical_sciences | 语义行业：医药生科（medical_sciences） |
| vri | 返土资源 | Reclaimsoil Resources | CLA | resources | company.sector.vri.mining | 语义行业：采矿（mining） |
| vri | 复铸材料 | Refound Materials | REM | resources | company.sector.vri.refining | 语义行业：精炼（refining） |

#### [TTSC.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/TTSC.csv) · 速子特勤局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| TTSC | 无声精密部件 | Traceless Precision Components | TRA | industry | company.sector.ttsc.advanced_materials | 语义行业：先进材料（advanced_materials） |
| TTSC | 隐市国际 | Cryptomarket International | RYP | civil | company.sector.ttsc.consumer_goods | 语义行业：消费品（consumer_goods） |
| TTSC | 默能电力 | Silentflow Power | SIP | resources | company.sector.ttsc.energy_processing | 语义行业：能源加工（energy_processing） |
| TTSC | 潜航佣兵勤务 | Silentrun Mercenary Services | SIM | civil | company.sector.ttsc.fleet_services | 语义行业：舰队勤务（fleet_services） |
| TTSC | 密穗食品 | Ciphersheaf Foods | CIP | civil | company.sector.ttsc.food_production | 语义行业：食品生产（food_production） |
| TTSC | 特勤工业 | Specialworks Industries | SPE | industry | company.sector.ttsc.heavy_industry | 语义行业：重工业（heavy_industry） |
| TTSC | 缄默医药科技 | Silentwatch Pharma Tech | SPT | medical_research | company.sector.ttsc.medical_sciences | 语义行业：医药生科（medical_sciences） |
| TTSC | 暗流资源 | Underflow Resources | UND | resources | company.sector.ttsc.mining | 语义行业：采矿（mining） |
| TTSC | 密钢材料 | Ciphersteel Materials | IPH | resources | company.sector.ttsc.refining | 语义行业：精炼（refining） |

#### [XhanEmpire.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/XhanEmpire.csv) · 锡罕帝国

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| unitedpamed | 联合材料工程 | United Materials Engineering | UEM | industry | company.sector.unitedpamed.advanced_materials | 语义行业：先进材料（advanced_materials） |
| unitedpamed | 鎏金国际 | Gilded International | GIL | civil | company.sector.unitedpamed.consumer_goods | 语义行业：消费品（consumer_goods） |
| unitedpamed | 共同体能源 | Shared Grid Energy | SGE | resources | company.sector.unitedpamed.energy_processing | 语义行业：能源加工（energy_processing） |
| unitedpamed | 帕梅德航务 | Pamed Marine | PAM | civil | company.sector.unitedpamed.fleet_services | 语义行业：舰队勤务（fleet_services） |
| unitedpamed | 丰约农业 | Accord Agriculture | RDA | civil | company.sector.unitedpamed.food_production | 语义行业：食品生产（food_production） |
| unitedpamed | 高塔重工 | Towerworks Heavy Industries | THI | industry | company.sector.unitedpamed.heavy_industry | 语义行业：重工业（heavy_industry） |
| unitedpamed | 共济生物医药 | Commons Biopharma | OMM | medical_research | company.sector.unitedpamed.medical_sciences | 语义行业：医药生科（medical_sciences） |
| unitedpamed | 象牙资源 | Ivory Dawn Resources | IDR | resources | company.sector.unitedpamed.mining | 语义行业：采矿（mining） |
| unitedpamed | 协晶材料 | Concordia Materials | ONC | resources | company.sector.unitedpamed.refining | 语义行业：精炼（refining） |
| xhanempire | 国教材料工业 | Doctrinal Materials | DOM | industry | company.sector.xhanempire.advanced_materials | 语义行业：先进材料（advanced_materials） |
| xhanempire | 信众实业 | Dogma Enterprises | DOG | civil | company.sector.xhanempire.consumer_goods | 语义行业：消费品（consumer_goods） |
| xhanempire | 锡能电力 | Xhangrid Power | XHP | resources | company.sector.xhanempire.energy_processing | 语义行业：能源加工（energy_processing） |
| xhanempire | 律令兵员服务 | Statute Troop Services | STS | civil | company.sector.xhanempire.fleet_services | 语义行业：舰队勤务（fleet_services） |
| xhanempire | 教义农产 | Doctrine Agrifoods | DOA | civil | company.sector.xhanempire.food_production | 语义行业：食品生产（food_production） |
| xhanempire | 钧衡重工 | Glaive Heavy Industries | GLH | industry | company.sector.xhanempire.heavy_industry | 语义行业：重工业（heavy_industry） |
| xhanempire | 教廷医药科技 | Ecclesia Pharma Tech | EPT | medical_research | company.sector.xhanempire.medical_sciences | 语义行业：医药生科（medical_sciences） |
| xhanempire | 锡罕矿业 | Xhan Mining | XHA | resources | company.sector.xhanempire.mining | 语义行业：采矿（mining） |
| xhanempire | 主权材料 | Sovereign Materials | SOV | resources | company.sector.xhanempire.refining | 语义行业：精炼（refining） |


## 4. 修改或新增名称适配

1. 只修改现有显示名时，优先使用游戏内 LunaLib 的 `company.displayNameOverridesZh/En`（按 `CompanyId=显示名`）或 `companyNames.player*`（按宽类映射到玩家语义行业公司，`playerFrontier` 已退役）；不改 CSV 和稳定身份。
2. 新增内置回退公司时，在 `sector_bourse/mod/sector_bourse/data/config/sector_bourse/company_catalog.d/` 添加或修改对应 CSV；若该文件需要随本模组固定清单发布，还要把文件名登记到 [`CompanyCatalogSettings.java`](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/CompanyCatalogSettings.java) 的 `BUILTIN_CATALOG_FILE_NAMES`。
3. 新增第三方 Mod 分片时，放到该 Mod 自己的 `data/config/sector_bourse/company_catalog.d/<ModId>.csv`，无需改动本模组代码；加载器会按规范 `SourceModId` 和唯一规范化键匹配。
4. 字段规则、10 列顺序和 Mod ID 匹配细则见 [公司目录与第三方 Mod 扩展](modding-extension.md)。

## 5. 公司名称语言包

- 固定公司名语言分片位于 `src/main/resources/data/config/sector_bourse/i18n/<locale>/company-names.json`，使用稳定键 `sxb.company.name.<CompanyId>`；语言清单和加载规则见 [语言包接入指南](../modding/localization.md)。
- 新增语言的最简流程：运行 `python tools/naming/render_company_name_locale_packs.py --bootstrap-locale <locale>` 一次生成语言目录、注册 locale、元数据模板与完整公司名翻译表；按 [语言包接入指南](../modding/localization.md) 翻译界面文本、元数据与 `tools/naming/locales/<locale>/company-names.tsv` 的第二列，再运行生成脚本并执行 `--check`。脚本同时补齐该语言的 `manifest.json` 片段声明。
- `zh-Hans` 与 `en-US` 直接由公司目录列生成，不维护重复翻译表；改名只改 `curated_sector_names.tsv`，再依次刷新目录和语言包。
- 运行时为未适配势力随机生成的公司带 `RUNTIME_GENERATED` 来源，未出现在静态公司名分片时回退到条目自带中文或英文名；若未来要让随机名称支持第三语言，需要增加词元级语言包，不能靠静态 `CompanyId` 手填。
