# 公司名称与适配目录

适用范围：`0.10.x` 测试线。本页列出公司名称的代码入口、CSV 数据位置，以及当前已经提供内置中英文名称适配的公司。实际运行结果以当前仓库的 CSV 和游戏内 `settings.json` 为准。

## 1. 名称来源与优先级

| 顺序 | 来源 | 仓库位置 | 说明 |
|---|---|---|---|
| 1 | 原版公司基础目录 | [`company_catalog.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.csv) | `SourceModId=vanilla`，当前 84 家公司（每势力 5 条宽类回退 + 9 条语义行业固定名） |
| 2 | 本模组玩家公司默认目录 | [`company_catalog.d/sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv) | `SourceModId=sector_bourse`，当前 14 家玩家势力固定公司 |
| 3 | 第三方 Mod 内置固定名称分片 | [`company_catalog.d/`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d) | 当前 53 个文件、854 条公司记录；仅在对应 Mod 启用且没有外部同名分片时使用 |
| 4 | 第三方 Mod 外部覆盖分片 | Mod 根目录的 `data/config/sector_bourse/company_catalog.d/<ModId>.csv` | 外部文件优先于本模组随包内置回退 |
| 5 | 玩家五类默认公司名 | `settings.json` 的 `companyNames.player*` | 映射到 `sector_bourse.csv` 的五个稳定 `CompanyId`；空字符串表示沿用 CSV 默认值 |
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
| 玩家五类目录名称到稳定 ID 的映射 | [`player_settings_policy.rs`](../../rust/crates/sxb-application/src/player_settings_policy.rs) | `PLAYER_CATALOG_OVERRIDE_KEYS`、`resolve_company_catalog_name_overrides(...)`、`parse_display_name_entries(...)` |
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

当前仓库共有 952 条人工固定公司记录：原版 84 条、本模组玩家默认公司 14 条、第三方 Mod 内置适配 854 条。每个已适配势力固定保留 **5 条宽类回退名称 + 9 条语义行业名称**，因此人工适配势力不会在运行时从随机词库补名；若人工目录缺少某个语义行业条目，运行时会报告 `CURATED_CATALOG_INCOMPLETE`，而不会偷偷生成随机名称。随机词库只用于没有任何人工目录条目的未适配势力。

下列表格均采用“一家公司一行”。`对应行业 / 用途` 会区分两类记录：

- **语义行业公司**：`ProfileId` 为 `company.sector.<势力>.<行业>`，直接对应九个上市公司行业之一。
- **旧宽类回退公司**：仅按 `civil / resources / industry / medical_research / frontier` 五个宽类提供兼容名称；运行时优先使用同一势力的人工语义行业公司。

### 3.1 Starsector / 远行星号原版公司：`company_catalog.csv`

所属 Mod：Starsector / 远行星号原版；文件：[`company_catalog.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.csv)（`SourceModId=vanilla`）。共 84 条固定记录。

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| hegemony | 哈尔登民生集团 | Halden Provisions Group | HPG | civil | company.hegemony.halden_provisions_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| hegemony | 科尔文材料集团 | Corvin Materials Group | CMG | resources | company.hegemony.corvin_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| hegemony | 奥雷利安工业集团 | Aurelian Industrial Group | AIG | industry | company.hegemony.aurelian_industrial_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| hegemony | 霸主卡西安军医 | Hegemony Cassian Medical | AAA | medical_research | company.hegemony.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| hegemony | 霸主前沿产业集团 | Hegemony Frontier Industries | AAB | frontier | company.hegemony.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| tritachyon | 三相基因集团 | TriArc Genomics Group | TRI | civil | company.tritachyon.triarc_genomics_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| tritachyon | 速子矢量集团 | Tachyon Vector Group | TVS | resources | company.tritachyon.tachyon_vector_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| tritachyon | 远洋系统集团 | Pelagic Systems Group | PDY | industry | company.tritachyon.pelagic_systems_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| tritachyon | 速子三相生医 | TriArc Biomedical | AAC | medical_research | company.tritachyon.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| tritachyon | 速子科技前沿产业集团 | Tri-Tachyon Frontier Industries | AAD | frontier | company.tritachyon.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| persean_league | 德墨忒尔农业集团 | Demeter Agricultural Group | DMT | civil | company.persean_league.demeter_agricultural_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| persean_league | 子午线金属集团 | Meridian Metals Group | MMD | resources | company.persean_league.meridian_metals_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| persean_league | 萨耳珀东工业集团 | Sarpedon Industrial Group | SAR | industry | company.persean_league.sarpedon_industrial_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| persean_league | 英仙萨耳珀东生医 | Sarpedon Biomedical | AAE | medical_research | company.persean_league.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| persean_league | 英仙子午线新业 | Meridian Ventures | AAF | frontier | company.persean_league.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| sindrian_diktat | 德拉孔舰队系统 | Drakon Fleet Systems | DFS | civil | company.sindrian_diktat.drakon_fleet_systems | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| sindrian_diktat | 辛达安达拉达动力 | Andrada Fuel & Power | AFP | resources | company.sindrian_diktat.andrada_fuel_power_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| sindrian_diktat | 辛达德拉孔国防 | Drakon Defense Systems | AAG | industry | company.sindrian_diktat.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| sindrian_diktat | 普拉克斯民生供应集团 | Praxis Civil Supply Group | PCS | medical_research | company.sindrian_diktat.praxis_civil_supply_group | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| sindrian_diktat | 辛达普拉克斯新业 | Praxis Ventures | AAH | frontier | company.sindrian_diktat.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| luddic_church | 天佑丰收信托 | Providence Harvest Trust | PRV | civil | company.luddic_church.providence_harvest_trust | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| luddic_church | 圣化金属合作社 | Sanctified Metals Cooperative | SMT | resources | company.luddic_church.sanctified_metals_cooperative | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| luddic_church | 卢德圣化军备 | Sanctified Arms Cooperative | AAI | industry | company.luddic_church.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| luddic_church | 卢德慈誓医疗 | Luddic Merciful Medical | AAJ | medical_research | company.luddic_church.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| luddic_church | 卢德朝圣新业 | Pilgrim Ventures Trust | AAK | frontier | company.luddic_church.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| independent | 自由农户合作社 | Freeholder Agricultural Cooperative | FAC | civil | company.independent.freeholder_agricultural_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| independent | 边疆材料集团 | Solidax Materials Group | FMT | resources | company.independent.frontier_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| independent | 轨道工厂制造公司 | Orbital Factory Manufacturing | OFM | industry | company.independent.orbital_factory_manufacturing | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| independent | 自由医师合作社 | Free Clinician Cooperative | AAL | medical_research | company.independent.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| independent | 独立者前沿产业集团 | Independent Frontier Industries | AAM | frontier | company.independent.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| hegemony | 参议科技 | Senatech Technologies | SET | industry | company.sector.hegemony.advanced_materials | 语义行业：先进材料（advanced_materials） |
| hegemony | 堡居生活系统 | Citadel Living | CIT | civil | company.sector.hegemony.consumer_goods | 语义行业：消费品（consumer_goods） |
| hegemony | 炉心能源系统 | Hearthcore Energy | HEN | resources | company.sector.hegemony.energy_processing | 语义行业：能源加工（energy_processing） |
| hegemony | 军团舰队勤务 | Legion Fleet Services | LFS | civil | company.sector.hegemony.fleet_services | 语义行业：舰队勤务（fleet_services） |
| hegemony | 丰廷食品 | Harvestcourt Foods | HAF | civil | company.sector.hegemony.food_production | 语义行业：食品生产（food_production） |
| hegemony | 军械重工装备集团 | Armsmith Heavy Industries | ARM | industry | company.sector.hegemony.heavy_industry | 语义行业：重工业（heavy_industry） |
| hegemony | 凯旋医疗科技 | Triumph Medical | TME | medical_research | company.sector.hegemony.medical_sciences | 语义行业：医药生科（medical_sciences） |
| hegemony | 铁律矿业集团 | Ironrule Mining | IRM | resources | company.sector.hegemony.mining | 语义行业：采矿（mining） |
| hegemony | 铜冠材料实验室 | Coppercrest Materials | OPP | resources | company.sector.hegemony.refining | 语义行业：精炼（refining） |
| independent | 星网科技 | Starweb Technologies | TEC | industry | company.sector.independent.advanced_materials | 语义行业：先进材料（advanced_materials） |
| independent | 乡集生活服务 | Townmarket Living | TOL | civil | company.sector.independent.consumer_goods | 语义行业：消费品（consumer_goods） |
| independent | 明火能源 | Openflame Energy | OPE | resources | company.sector.independent.energy_processing | 语义行业：能源加工（energy_processing） |
| independent | 路航舰队勤务 | Routehand Services | UTE | civil | company.sector.independent.fleet_services | 语义行业：舰队勤务（fleet_services） |
| independent | 自由圃食品 | Freeplot Foods | FRF | civil | company.sector.independent.food_production | 语义行业：食品生产（food_production） |
| independent | 轨道重工装备集团 | Railforge Heavy Industries | AIL | industry | company.sector.independent.heavy_industry | 语义行业：重工业（heavy_industry） |
| independent | 巡诊医疗中心 | Circuitmed Health | CIR | medical_research | company.sector.independent.medical_sciences | 语义行业：医药生科（medical_sciences） |
| independent | 边矿资源集团 | Bordermine Resources | BOR | resources | company.sector.independent.mining | 语义行业：采矿（mining） |
| independent | 炉栈材料实验室 | Forgestack Materials | ORG | resources | company.sector.independent.refining | 语义行业：精炼（refining） |
| luddic_church | 静修工业系统 | Cloister Systems | CLO | industry | company.sector.luddic_church.advanced_materials | 语义行业：先进材料（advanced_materials） |
| luddic_church | 济民生活合作社 | Mercy Living Cooperative | MCL | civil | company.sector.luddic_church.consumer_goods | 语义行业：消费品（consumer_goods） |
| luddic_church | 烛火能源 | Candleflame Energy | CAN | resources | company.sector.luddic_church.energy_processing | 语义行业：能源加工（energy_processing） |
| luddic_church | 朝圣航务 | Pilgrimage Marine | PIM | civil | company.sector.luddic_church.fleet_services | 语义行业：舰队勤务（fleet_services） |
| luddic_church | 天佑农产 | Providence Agrifoods | PAG | civil | company.sector.luddic_church.food_production | 语义行业：食品生产（food_production） |
| luddic_church | 圣工机械制造 | Sanctworks Manufacturing | MAN | industry | company.sector.luddic_church.heavy_industry | 语义行业：重工业（heavy_industry） |
| luddic_church | 慈爱医疗院 | Merciful Medical Mission | MMM | medical_research | company.sector.luddic_church.medical_sciences | 语义行业：医药生科（medical_sciences） |
| luddic_church | 尘誓矿业集团 | Dustvow Mining | DUM | resources | company.sector.luddic_church.mining | 语义行业：采矿（mining） |
| luddic_church | 戒律材料实验室 | Precept Materials | PRE | resources | company.sector.luddic_church.refining | 语义行业：精炼（refining） |
| persean_league | 议盟科技系统 | Counciltech Systems | SYS | industry | company.sector.persean_league.advanced_materials | 语义行业：先进材料（advanced_materials） |
| persean_league | 港盟生活服务 | Leagueport Living | LEA | civil | company.sector.persean_league.consumer_goods | 语义行业：消费品（consumer_goods） |
| persean_league | 日衡能源系统 | Solbalance Energy | SOL | resources | company.sector.persean_league.energy_processing | 语义行业：能源加工（energy_processing） |
| persean_league | 群港舰队勤务 | Portleague Fleet Services | PFL | civil | company.sector.persean_league.fleet_services | 语义行业：舰队勤务（fleet_services） |
| persean_league | 德墨农产 | Demeter Agrifoods | DEA | civil | company.sector.persean_league.food_production | 语义行业：食品生产（food_production） |
| persean_league | 盟舰重工集团 | Leagueyard Heavy Industries | LEH | industry | company.sector.persean_league.heavy_industry | 语义行业：重工业（heavy_industry） |
| persean_league | 盟医生命科学 | Leaguemed Biosciences | LEB | medical_research | company.sector.persean_league.medical_sciences | 语义行业：医药生科（medical_sciences） |
| persean_league | 经纬矿业集团 | Meridian Mining | MMI | resources | company.sector.persean_league.mining | 语义行业：采矿（mining） |
| persean_league | 星衡材料 | Stellbalance Materials | TEL | resources | company.sector.persean_league.refining | 语义行业：精炼（refining） |
| sindrian_diktat | 统制科技系统 | Dirigent Technologies | DIR | industry | company.sector.sindrian_diktat.advanced_materials | 语义行业：先进材料（advanced_materials） |
| sindrian_diktat | 领民生活科技 | Citizen Living | CIL | civil | company.sector.sindrian_diktat.consumer_goods | 语义行业：消费品（consumer_goods） |
| sindrian_diktat | 烈令能源系统 | Flameorder Energy | FEN | resources | company.sector.sindrian_diktat.energy_processing | 语义行业：能源加工（energy_processing） |
| sindrian_diktat | 征调舰队勤务 | Levyfleet Services | LEV | civil | company.sector.sindrian_diktat.fleet_services | 语义行业：舰队勤务（fleet_services） |
| sindrian_diktat | 粮律食品 | Rationrule Foods | RAT | civil | company.sector.sindrian_diktat.food_production | 语义行业：食品生产（food_production） |
| sindrian_diktat | 龙辕重工集团 | Drakemarch Heavy Industries | DRA | industry | company.sector.sindrian_diktat.heavy_industry | 语义行业：重工业（heavy_industry） |
| sindrian_diktat | 军政医疗院 | Stateforce Medical | ATE | medical_research | company.sector.sindrian_diktat.medical_sciences | 语义行业：医药生科（medical_sciences） |
| sindrian_diktat | 红漠矿业集团 | Reddune Mining | EDD | resources | company.sector.sindrian_diktat.mining | 语义行业：采矿（mining） |
| sindrian_diktat | 国策材料 | Statecraft Materials | TAT | resources | company.sector.sindrian_diktat.refining | 语义行业：精炼（refining） |
| tritachyon | 量子系统科技 | Quantis Systems | QUS | industry | company.sector.tritachyon.advanced_materials | 语义行业：先进材料（advanced_materials） |
| tritachyon | 夜曲生活科技 | Nocturne Living | NOC | civil | company.sector.tritachyon.consumer_goods | 语义行业：消费品（consumer_goods） |
| tritachyon | 隧穿能源系统 | Tunnel Energy | TUE | resources | company.sector.tritachyon.energy_processing | 语义行业：能源加工（energy_processing） |
| tritachyon | 三态舰队勤务 | Tristate Fleet Services | TFS | civil | company.sector.tritachyon.fleet_services | 语义行业：舰队勤务（fleet_services） |
| tritachyon | 公理农食 | Axiom Agrifoods | AXI | civil | company.sector.tritachyon.food_production | 语义行业：食品生产（food_production） |
| tritachyon | 远洋重工装备 | Pelagic Heavy Industries | PEL | industry | company.sector.tritachyon.heavy_industry | 语义行业：重工业（heavy_industry） |
| tritachyon | 双螺旋生命科学 | Genespire Biosciences | GEN | medical_research | company.sector.tritachyon.medical_sciences | 语义行业：医药生科（medical_sciences） |
| tritachyon | 速子矿业集团 | Tachyon Mining | TAC | resources | company.sector.tritachyon.mining | 语义行业：采矿（mining） |
| tritachyon | 矢量材料 | Vector Materials | VMA | resources | company.sector.tritachyon.refining | 语义行业：精炼（refining） |

### 3.2 玩家势力默认公司：`sector_bourse.csv`

文件：[`sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv)（`SourceModId=sector_bourse`）。所属 Mod：星区交易所（Sector Bourse）；所属势力：玩家（player）。共 14 条固定记录；旧五宽类行继续映射 `settings.json` 的五个 `companyNames.player*` 覆盖键，语义行业行使用各自固定名称。

| 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 | 设置覆盖键 |
|---|---|---|---|---|---|---|
| 澄明民生供给 | Clarion Provisions | PLR | civil | company.player.civil_default | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 | `companyNames.playerCivil` |
| 织流资源开发 | Weftstream Resources | FRC | resources | company.player.resources_default | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 | `companyNames.playerResources` |
| 构境精密重工 | Worldframe Heavy Industries | FCI | industry | company.player.industry_default | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 | `companyNames.playerIndustry` |
| 知微生命科学 | Acumen Life Sciences | PLM | medical_research | company.player.medical_research_default | 旧宽类回退：医药科研（medical_research）；对应医药生科 | `companyNames.playerMedicalResearch` |
| 映界深空探索 | Parallax Deep Exploration | PLF | frontier | company.player.frontier_default | 旧宽类回退：前沿（frontier）；属于未归类备用名称 | `companyNames.playerFrontier` |
| 织星系统科技 | Weftstar Systems | WES | industry | company.sector.player.advanced_materials | 语义行业：先进材料（advanced_materials） | — |
| 栖光生活科技 | Lumenrest Living | LUL | civil | company.sector.player.consumer_goods | 语义行业：消费品（consumer_goods） | — |
| 弧界动力 | Arcbound Power | ARC | resources | company.sector.player.energy_processing | 语义行业：能源加工（energy_processing） | — |
| 映界舰队勤务 | Parallax Fleet Operations | POF | civil | company.sector.player.fleet_services | 语义行业：舰队勤务（fleet_services） | — |
| 晨穗农产 | Daybreak Agrifoods | DAY | civil | company.sector.player.food_production | 语义行业：食品生产（food_production） | — |
| 构境重工装备 | Worldframe Industrial | WOR | industry | company.sector.player.heavy_industry | 语义行业：重工业（heavy_industry） | — |
| 知微医药研究院 | Acumen Therapeutics | ATH | medical_research | company.sector.player.medical_sciences | 语义行业：医药生科（medical_sciences） | — |
| 织岩矿业集团 | Weftrock Mining | WEF | resources | company.sector.player.mining | 语义行业：采矿（mining） | — |
| 构元材料实验室 | Framecore Materials | FRA | resources | company.sector.player.refining | 语义行业：精炼（refining） | — |

### 3.3 第三方 Mod 内置名称适配：`company_catalog.d/*.csv`

以下 53 个分片是随本模组发布的人工固定名称适配，共 854 条记录。每个势力均固定拥有 5 条宽类回退名称与 9 条语义行业名称；这些名称来自仓库 CSV，而不是运行时随机词库。

#### [adversary.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/adversary.csv) · 乐园残响（Adversary）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| adversary | 孤垒民生合作社 | Lonekeep Provisions Cooperative | LKC | civil | company.adversary.lonekeep_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| adversary | 霜垣采掘公司 | Frostwall Extraction Company | FWE | resources | company.adversary.frostwall_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| adversary | 逆锋防务工坊 | Counterward Defense Works | CDW | industry | company.adversary.counterward_defense | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| adversary | 静区野战医院 | Quietzone Field Hospital | QFH | medical_research | company.adversary.quietzone_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| adversary | 遗境开拓公司 | Aftermath Frontiers | AMF | frontier | company.adversary.aftermath_frontier | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| adversary | 静默系统 | Silent Systems | SIL | industry | company.sector.adversary.advanced_materials | 语义行业：先进材料（advanced_materials） |
| adversary | 余温生活科技 | Afterglow Living | AFT | civil | company.sector.adversary.consumer_goods | 语义行业：消费品（consumer_goods） |
| adversary | 极夜能源 | Polar Night Energy | PNE | resources | company.sector.adversary.energy_processing | 语义行业：能源加工（energy_processing） |
| adversary | 远垒舰队勤务 | Farhold Fleet Services | FFS | civil | company.sector.adversary.fleet_services | 语义行业：舰队勤务（fleet_services） |
| adversary | 垒垣食品 | Bastion Foods | BAS | civil | company.sector.adversary.food_production | 语义行业：食品生产（food_production） |
| adversary | 逆刃重工装备集团 | Counterblade Heavy Industries | CHI | industry | company.sector.adversary.heavy_industry | 语义行业：重工业（heavy_industry） |
| adversary | 净区生命科学 | Cleanzone Medical | CLE | medical_research | company.sector.adversary.medical_sciences | 语义行业：医药生科（medical_sciences） |
| adversary | 寒垒矿业集团 | Coldrampart Mining | COL | resources | company.sector.adversary.mining | 语义行业：采矿（mining） |
| adversary | 灰垒材料实验室 | Grayhold Materials | GRA | resources | company.sector.adversary.refining | 语义行业：精炼（refining） |

#### [apex_design.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/apex_design.csv) · Apex设计集团

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| apex_design | 工盟生活合作社 | Workercraft Living Cooperative | WKC | civil | company.apex_design.workercraft_living | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| apex_design | 锻脊材料社 | Forgeridge Materials Cooperative | FMS | resources | company.apex_design.forgeridge_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| apex_design | 群峰船工联合社 | Summit Shipwrights Union | SSU | industry | company.apex_design.summit_shipwrights | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| apex_design | 工坊战医协作组 | Workshop Medical Collective | WMC | medical_research | company.apex_design.workshop_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| apex_design | 共峰新业联合体 | Commonpeak Ventures | CPV | frontier | company.apex_design.commonpeak_ventures | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| apex_design | 棱镜科技 | Prism Technologies | PRI | industry | company.sector.apex_design.advanced_materials | 语义行业：先进材料（advanced_materials） |
| apex_design | 匠居生活科技 | Makerhab Living | MAK | civil | company.sector.apex_design.consumer_goods | 语义行业：消费品（consumer_goods） |
| apex_design | 聚能动力 | Flux Energy | FLU | resources | company.sector.apex_design.energy_processing | 语义行业：能源加工（energy_processing） |
| apex_design | 共航舰队勤务 | Fleetline Services | FLE | civil | company.sector.apex_design.fleet_services | 语义行业：舰队勤务（fleet_services） |
| apex_design | 沃合食品 | Agroform Foods | AGR | civil | company.sector.apex_design.food_production | 语义行业：食品生产（food_production） |
| apex_design | 穹顶重工装备集团 | Dome Works Heavy Industries | DWH | industry | company.sector.apex_design.heavy_industry | 语义行业：重工业（heavy_industry） |
| apex_design | 善工医疗科技 | Careform Medical | CAR | medical_research | company.sector.apex_design.medical_sciences | 语义行业：医药生科（medical_sciences） |
| apex_design | 岩匠矿业集团 | Rockform Mining | ROC | resources | company.sector.apex_design.mining | 语义行业：采矿（mining） |
| apex_design | 铸流材料科技 | Foundryline Materials | FOU | resources | company.sector.apex_design.refining | 语义行业：精炼（refining） |

#### [ArcLightBureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ArcLightBureau.csv) · 弧光设计局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| TDB | 弧庭民生合作社 | Arcourt Provisions | ADP | civil | company.tdb.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| TDB | 弧光系统集团 | Arc Light Systems | ALS | resources | company.tdb.arc_light_systems | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| TDB | 弧束工业集团 | Arcbeam Industries | ABI | industry | company.tdb.arcbeam_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| TDB | 弧光生医系统 | Arclight Biomedical | ADQ | medical_research | company.tdb.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| TDB | 弧光新业设计 | Arc Light Ventures | ADR | frontier | company.tdb.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| TDB | 光路科技系统 | Lumepath Technologies | LUT | industry | company.sector.tdb.advanced_materials | 语义行业：先进材料（advanced_materials） |
| TDB | 弧居生活服务 | Bentarc Living | BEN | civil | company.sector.tdb.consumer_goods | 语义行业：消费品（consumer_goods） |
| TDB | 辉核动力 | Radiantcore Energy | RAD | resources | company.sector.tdb.energy_processing | 语义行业：能源加工（energy_processing） |
| TDB | 弧港舰队勤务 | Archarbor Fleet Services | AFS | civil | company.sector.tdb.fleet_services | 语义行业：舰队勤务（fleet_services） |
| TDB | 光穗食品 | Lumesheaf Foods | LUM | civil | company.sector.tdb.food_production | 语义行业：食品生产（food_production） |
| TDB | 炬环重工装备 | Torchring Heavy Industries | THI | industry | company.sector.tdb.heavy_industry | 语义行业：重工业（heavy_industry） |
| TDB | 光疗生命科学 | Lumecare Biosciences | LUB | medical_research | company.sector.tdb.medical_sciences | 语义行业：医药生科（medical_sciences） |
| TDB | 棱镜矿业集团 | Prismarc Mining | PRM | resources | company.sector.tdb.mining | 语义行业：采矿（mining） |
| TDB | 焊弧材料实验室 | Weldarc Materials | WEL | resources | company.sector.tdb.refining | 语义行业：精炼（refining） |

#### [Avali_Mod_Core.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Avali_Mod_Core.csv) · AEF-阿瓦隆远征队

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| avali_explorer | 羽巢民生合作社 | Feathernest Provisions Cooperative | FNC | civil | company.avali_explorer.feathernest_provisions_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| avali_explorer | 绒潮资源合作社 | Downstream Resources Cooperative | WCL | resources | company.avali_explorer.wandering_current_logistics | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| avali_explorer | 天翼系统集团 | Aetherwing Systems Group | AWS | industry | company.avali_explorer.aetherwing_systems | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| avali_explorer | 暖羽研究合作社 | Warmplume Research Cooperative | AAU | medical_research | company.avali_explorer.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| avali_explorer | 远巢探索工业 | Farnest Explorations | AAV | frontier | company.avali_explorer.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| avali_explorer | 羽阵科技 | Plume Array Technologies | PAT | industry | company.sector.avali_explorer.advanced_materials | 语义行业：先进材料（advanced_materials） |
| avali_explorer | 暖灯生活系统 | Lampnest Living | LAM | civil | company.sector.avali_explorer.consumer_goods | 语义行业：消费品（consumer_goods） |
| avali_explorer | 星绒能源 | Starplume Energy | STA | resources | company.sector.avali_explorer.energy_processing | 语义行业：能源加工（energy_processing） |
| avali_explorer | 迁航舰队勤务集团 | Wayflock Fleet Services | WFS | civil | company.sector.avali_explorer.fleet_services | 语义行业：舰队勤务（fleet_services） |
| avali_explorer | 绒穗食品科技 | Plumespire Foods | PLU | civil | company.sector.avali_explorer.food_production | 语义行业：食品生产（food_production） |
| avali_explorer | 翼铸重工装备 | Wingforge Heavy Industries | WHI | industry | company.sector.avali_explorer.heavy_industry | 语义行业：重工业（heavy_industry） |
| avali_explorer | 栖息生命科学 | Roost Health | ROO | medical_research | company.sector.avali_explorer.medical_sciences | 语义行业：医药生科（medical_sciences） |
| avali_explorer | 巢岩矿业集团 | Neststone Mining | NES | resources | company.sector.avali_explorer.mining | 语义行业：采矿（mining） |
| avali_explorer | 暖晶材料实验室 | Warmcrystal Materials | WAR | resources | company.sector.avali_explorer.refining | 语义行业：精炼（refining） |

#### [blackrock_driveyards.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/blackrock_driveyards.csv) · 黑石船坞

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| blackrock_driveyards | 苔庭民生集团 | Mossgard Provisions Group | MLC | civil | company.blackrock_driveyards.mossline_provisions_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| blackrock_driveyards | 玄岩材料集团 | Quarryline Materials Group | QLM | resources | company.blackrock_driveyards.quarryline_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| blackrock_driveyards | 黑曜锻造集团 | Obsidian Forge Group | OFG | industry | company.blackrock_driveyards.obsidian_forge_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| blackrock_driveyards | 玄石医疗系统 | Sable Medical Systems | SMS | medical_research | company.blackrock_driveyards.sable_medical_systems | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| blackrock_driveyards | 曜隙新业系统 | Obsidian Gap Ventures | AAW | frontier | company.blackrock_driveyards.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| blackrock_driveyards | 暗道系统 | Darkrun Systems | DAR | industry | company.sector.blackrock_driveyards.advanced_materials | 语义行业：先进材料（advanced_materials） |
| blackrock_driveyards | 炉居生活科技 | Hearthrock Living | HEA | civil | company.sector.blackrock_driveyards.consumer_goods | 语义行业：消费品（consumer_goods） |
| blackrock_driveyards | 熔核能源系统 | Forgecore Energy | FOR | resources | company.sector.blackrock_driveyards.energy_processing | 语义行业：能源加工（energy_processing） |
| blackrock_driveyards | 坞链舰队勤务 | Dockchain Fleet Services | DOC | civil | company.sector.blackrock_driveyards.fleet_services | 语义行业：舰队勤务（fleet_services） |
| blackrock_driveyards | 苔原食品 | Mossfield Foods | MOS | civil | company.sector.blackrock_driveyards.food_production | 语义行业：食品生产（food_production） |
| blackrock_driveyards | 乌钢重工装备集团 | Ebonyard Heavy Industries | EHI | industry | company.sector.blackrock_driveyards.heavy_industry | 语义行业：重工业（heavy_industry） |
| blackrock_driveyards | 白房医疗科技 | Whitebay Medical | WHM | medical_research | company.sector.blackrock_driveyards.medical_sciences | 语义行业：医药生科（medical_sciences） |
| blackrock_driveyards | 砾脉矿业集团 | Shalegrid Mining | SHA | resources | company.sector.blackrock_driveyards.mining | 语义行业：采矿（mining） |
| blackrock_driveyards | 碳岩材料实验室 | Carborock Materials | CAM | resources | company.sector.blackrock_driveyards.refining | 语义行业：精炼（refining） |

#### [BlueSeaFisher.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/BlueSeaFisher.csv) · 蓝海渔业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| BlueSeaFisher | 蓝流渔业合作社 | Blue Current Fisheries | BCF | civil | company.blueseafisher.blue_current_fisheries | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| BlueSeaFisher | 潮脉资源集团 | Tideline Resources Group | TEG | resources | company.blueseafisher.tidebound_energy_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| BlueSeaFisher | 礁铸重工集团 | Reefcast Heavy Industries | HHI | industry | company.blueseafisher.harborline_heavy_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| BlueSeaFisher | 深蓝生物系统 | Deepblue Biosystems | AAX | medical_research | company.blueseafisher.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| BlueSeaFisher | 海图新业公司 | Seachart Ventures | AAY | frontier | company.blueseafisher.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| BlueSeaFisher | 蓝鳍科技 | Bluefin Technologies | BLU | industry | company.sector.blueseafisher.advanced_materials | 语义行业：先进材料（advanced_materials） |
| BlueSeaFisher | 盐风生活服务 | Saltwind Living | SAL | civil | company.sector.blueseafisher.consumer_goods | 语义行业：消费品（consumer_goods） |
| BlueSeaFisher | 汐流能源 | Tideturn Energy | TIE | resources | company.sector.blueseafisher.energy_processing | 语义行业：能源加工（energy_processing） |
| BlueSeaFisher | 舟巡舰队勤务 | Skiffwatch Fleet Services | SFS | civil | company.sector.blueseafisher.fleet_services | 语义行业：舰队勤务（fleet_services） |
| BlueSeaFisher | 潮获食品科技 | Tidecatch Foods | TID | civil | company.sector.blueseafisher.food_production | 语义行业：食品生产（food_production） |
| BlueSeaFisher | 深坞重工装备集团 | Deepharbor Heavy Industries | DHI | industry | company.sector.blueseafisher.heavy_industry | 语义行业：重工业（heavy_industry） |
| BlueSeaFisher | 蓝藻生命科学 | Algacare Biosciences | ALG | medical_research | company.sector.blueseafisher.medical_sciences | 语义行业：医药生科（medical_sciences） |
| BlueSeaFisher | 海床矿业集团 | Seabed Mining | SEA | resources | company.sector.blueseafisher.mining | 语义行业：采矿（mining） |
| BlueSeaFisher | 礁构材料科技 | Reefworks Materials | REE | resources | company.sector.blueseafisher.refining | 语义行业：精炼（refining） |

#### [CFT.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/CFT.csv) · 卡特贸易公司

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| CFT | 自由灶港商社 | Freehaven Hearth Traders | FHH | civil | company.cft.freehaven_hearth | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| CFT | 漂锚打捞行 | Driftanchor Salvage House | DAH | resources | company.cft.driftanchor_salvage | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| CFT | 烟湾船具工坊 | Smokebay Rigging Works | SRW | industry | company.cft.smokebay_rigging | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| CFT | 远舷医务所 | Farside Infirmary | FSI | medical_research | company.cft.farside_infirmary | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| CFT | 无旗贸易行 | Flagless Trading House | FTH | frontier | company.cft.flagless_trading | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| CFT | 舵机科技 | Helmworks Technologies | HEL | industry | company.sector.cft.advanced_materials | 语义行业：先进材料（advanced_materials） |
| CFT | 灯市生活服务 | Lantern Market Living | LML | civil | company.sector.cft.consumer_goods | 语义行业：消费品（consumer_goods） |
| CFT | 蓝焰能源 | Blueflame Energy | BLE | resources | company.sector.cft.energy_processing | 语义行业：能源加工（energy_processing） |
| CFT | 远泊舰队勤务 | Freepass Fleet Services | FRE | civil | company.sector.cft.fleet_services | 语义行业：舰队勤务（fleet_services） |
| CFT | 灶港食品科技 | Hearthport Foods | HEF | civil | company.sector.cft.food_production | 语义行业：食品生产（food_production） |
| CFT | 铁坞重工集团 | Ironwharf Heavy Industries | IHI | industry | company.sector.cft.heavy_industry | 语义行业：重工业（heavy_industry） |
| CFT | 渡口医疗科技 | Ferryside Medical | FER | medical_research | company.sector.cft.medical_sciences | 语义行业：医药生科（medical_sciences） |
| CFT | 潮桅矿业集团 | Tidemast Mining | TIM | resources | company.sector.cft.mining | 语义行业：采矿（mining） |
| CFT | 烬炉材料实验室 | Cinderhold Materials | CIN | resources | company.sector.cft.refining | 语义行业：精炼（refining） |

#### [CjyToyBox.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/CjyToyBox.csv) · 星际小卖部

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| ctb_trader | 复萌民生公社 | Rebloom Provisions Commune | RPC | civil | company.ctb_trader.rebloom_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| ctb_trader | 灰烬回收社 | Cinderhaul Salvage Cooperative | CSC | resources | company.ctb_trader.cinderhaul_recovery | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| ctb_trader | 续生制造工坊 | Continuance Fabrication Works | CFW | industry | company.ctb_trader.continuance_fabrication | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| ctb_trader | 复生生物研究所 | Reviva Bioscience Institute | RBI | medical_research | company.ctb_trader.reviva_bioscience | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| ctb_trader | 余烬拓殖公司 | Emberrest Colonization Company | ECC | frontier | company.ctb_trader.emberrest_colonization | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| ctb_trader | 生械科技 | Biomaker Technologies | BIO | industry | company.sector.ctb_trader.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ctb_trader | 余烬生活服务 | Emberly Living | EMB | civil | company.sector.ctb_trader.consumer_goods | 语义行业：消费品（consumer_goods） |
| ctb_trader | 再燃能源 | Rekindle Energy | REK | resources | company.sector.ctb_trader.energy_processing | 语义行业：能源加工（energy_processing） |
| ctb_trader | 余航舰队勤务 | Emberwake Fleet Services | EFS | civil | company.sector.ctb_trader.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ctb_trader | 芽序食品 | Sproutorder Foods | SPR | civil | company.sector.ctb_trader.food_production | 语义行业：食品生产（food_production） |
| ctb_trader | 续铸重工集团 | Evercast Heavy Industries | EVE | industry | company.sector.ctb_trader.heavy_industry | 语义行业：重工业（heavy_industry） |
| ctb_trader | 微光医疗健康集团 | Glimmera Medical | GLI | medical_research | company.sector.ctb_trader.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ctb_trader | 灰迹矿业集团 | Cindertrace Mining | CIM | resources | company.sector.ctb_trader.mining | 语义行业：采矿（mining） |
| ctb_trader | 循生材料科技 | Renewloop Materials | REN | resources | company.sector.ctb_trader.refining | 语义行业：精炼（refining） |

#### [Dia_TheBlueGlacier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Dia_TheBlueGlacier.csv) · 蓝冰河势力扩展

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| TheBlueGlacier | 霜线民生集团 | Frostline Provisions | PGI | civil | company.theblueglacier.paleglacier_industries | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| TheBlueGlacier | 霜库集团 | Rimevault Group | RVG | resources | company.theblueglacier.rimevault_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| TheBlueGlacier | 蓝冰重工系统 | Blue Glacier Heavy Systems | ADS | industry | company.theblueglacier.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| TheBlueGlacier | 霜芯生医集团 | Frostcore Biomedical | ADT | medical_research | company.theblueglacier.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| TheBlueGlacier | 蓝冰新业联合体 | Blue Glacier Ventures | ADU | frontier | company.theblueglacier.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| TheBlueGlacier | 冷光科技系统 | Cryolume Technologies | CRY | industry | company.sector.theblueglacier.advanced_materials | 语义行业：先进材料（advanced_materials） |
| TheBlueGlacier | 雪居生活服务 | Snowrest Living | SNO | civil | company.sector.theblueglacier.consumer_goods | 语义行业：消费品（consumer_goods） |
| TheBlueGlacier | 寒芯动力 | Coldcore Power | COP | resources | company.sector.theblueglacier.energy_processing | 语义行业：能源加工（energy_processing） |
| TheBlueGlacier | 雪原舰队勤务 | Snowfield Fleet Services | SNF | civil | company.sector.theblueglacier.fleet_services | 语义行业：舰队勤务（fleet_services） |
| TheBlueGlacier | 霜穗食品 | Frostgrain Foods | FRO | civil | company.sector.theblueglacier.food_production | 语义行业：食品生产（food_production） |
| TheBlueGlacier | 蓝冰重工装备 | Blue Glacier Heavy Industries | BGH | industry | company.sector.theblueglacier.heavy_industry | 语义行业：重工业（heavy_industry） |
| TheBlueGlacier | 极寒医疗中心 | Permacore Medical | PER | medical_research | company.sector.theblueglacier.medical_sciences | 语义行业：医药生科（medical_sciences） |
| TheBlueGlacier | 霜库矿业集团 | Rimevault Mining | RIM | resources | company.sector.theblueglacier.mining | 语义行业：采矿（mining） |
| TheBlueGlacier | 冰晶材料实验室 | Glacrystal Materials | GLA | resources | company.sector.theblueglacier.refining | 语义行业：精炼（refining） |

#### [diableavionics.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/diableavionics.csv) · 恶魔航电

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| diableavionics | 烬穗民生集团 | Emberspire Provisions Group | EFI | civil | company.diableavionics.emberfield_industries | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| diableavionics | 绯脉资源集团 | Crimsonvein Resources | SSG | resources | company.diableavionics.scarlet_survey_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| diableavionics | 赤翼航电集团 | Crimson Wing Avionics | CWA | industry | company.diableavionics.crimson_wing_avionics | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| diableavionics | 赤羽生医系统 | Crimsonplume Biomedical | ABB | medical_research | company.diableavionics.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| diableavionics | 赤翼新业系统 | Crimsonwing Ventures | ABC | frontier | company.diableavionics.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| diableavionics | 绯星科技 | Crimsonstar Technologies | CRT | industry | company.sector.diableavionics.advanced_materials | 语义行业：先进材料（advanced_materials） |
| diableavionics | 绯庭生活系统 | Scarlet Court Living | SCL | civil | company.sector.diableavionics.consumer_goods | 语义行业：消费品（consumer_goods） |
| diableavionics | 炽流能源 | Blazeflux Energy | BLA | resources | company.sector.diableavionics.energy_processing | 语义行业：能源加工（energy_processing） |
| diableavionics | 翔翼舰队勤务 | Soarwing Fleet Services | SOA | civil | company.sector.diableavionics.fleet_services | 语义行业：舰队勤务（fleet_services） |
| diableavionics | 赤禾食品科技 | Redsheaf Foods | RED | civil | company.sector.diableavionics.food_production | 语义行业：食品生产（food_production） |
| diableavionics | 翼刃重工装备集团 | Wingblade Heavy Industries | WIN | industry | company.sector.diableavionics.heavy_industry | 语义行业：重工业（heavy_industry） |
| diableavionics | 隼卫医疗科技 | Kestrelguard Medical | KES | medical_research | company.sector.diableavionics.medical_sciences | 语义行业：医药生科（medical_sciences） |
| diableavionics | 赤脉矿业集团 | Redvein Mining | REM | resources | company.sector.diableavionics.mining | 语义行业：采矿（mining） |
| diableavionics | 绯钢材料实验室 | Crimsonsteel Materials | CRI | resources | company.sector.diableavionics.refining | 语义行业：精炼（refining） |

#### [domainReformed.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/domainReformed.csv) · 新人之领

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| DR | 旧庭民生社 | Oldcourt Provisioning Society | OPS | civil | company.dr.oldcourt_provisioning | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| DR | 复域材料所 | Reclaimant Materials Bureau | RCM | resources | company.dr.reclaimant_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| DR | 重序船工联合体 | Reorder Shipwrights Combine | RSC | industry | company.dr.reorder_shipwrights | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| DR | 旧纪野战医团 | Domainfield Medical Corps | DMC | medical_research | company.dr.domainfield_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| DR | 新序拓殖公司 | Neworder Frontier Company | NRF | frontier | company.dr.neworder_frontier | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| DR | 序网科技 | Orderweb Technologies | ORD | industry | company.sector.dr.advanced_materials | 语义行业：先进材料（advanced_materials） |
| DR | 安庭生活科技 | Courtrest Living | COU | civil | company.sector.dr.consumer_goods | 语义行业：消费品（consumer_goods） |
| DR | 新序能源 | Neworder Energy | NEW | resources | company.sector.dr.energy_processing | 语义行业：能源加工（energy_processing） |
| DR | 归航舰队勤务集团 | Returnline Fleet Services | RFS | civil | company.sector.dr.fleet_services | 语义行业：舰队勤务（fleet_services） |
| DR | 旧穗食品 | Oldsheaf Foods | OLD | civil | company.sector.dr.food_production | 语义行业：食品生产（food_production） |
| DR | 复轨重工装备 | Reline Heavy Industries | RHI | industry | company.sector.dr.heavy_industry | 语义行业：重工业（heavy_industry） |
| DR | 重愈医疗中心 | Renewdomain Medical | RME | medical_research | company.sector.dr.medical_sciences | 语义行业：医药生科（medical_sciences） |
| DR | 复岩矿业集团 | Reclaimrock Mining | RMI | resources | company.sector.dr.mining | 语义行业：采矿（mining） |
| DR | 重铸材料实验室 | Recast Materials | RMA | resources | company.sector.dr.refining | 语义行业：精炼（refining） |

#### [domhist.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/domhist.csv) · 人之领历史协会

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| domhist | 藏史民生社 | Historyward Provisions Society | HPS | civil | company.domhist.historyward_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| domhist | 旧库材料会 | Oldvault Materials Conservancy | OMC | resources | company.domhist.oldvault_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| domhist | 纪年修复工坊 | Annals Restoration Works | ARW | industry | company.domhist.annals_restoration | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| domhist | 忆庭生医所 | Mnemonic Biomedical Institute | MBI | medical_research | company.domhist.mnemonic_biomedical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| domhist | 遗篇探索基金 | Legacypage Exploration Fund | LEF | frontier | company.domhist.legacypage_exploration | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| domhist | 思库智能系统 | Mindvault Technologies | MIN | industry | company.sector.domhist.advanced_materials | 语义行业：先进材料（advanced_materials） |
| domhist | 故庭生活服务 | Eldercourt Living | ELD | civil | company.sector.domhist.consumer_goods | 语义行业：消费品（consumer_goods） |
| domhist | 纪光能源 | Annalume Energy | ANE | resources | company.sector.domhist.energy_processing | 语义行业：能源加工（energy_processing） |
| domhist | 史航舰队勤务 | Chronicle Fleet Services | CFS | civil | company.sector.domhist.fleet_services | 语义行业：舰队勤务（fleet_services） |
| domhist | 史穗食品科技 | Annalsheaf Foods | ANN | civil | company.sector.domhist.food_production | 语义行业：食品生产（food_production） |
| domhist | 铭工重工集团 | Inscribe Heavy Industries | INS | industry | company.sector.domhist.heavy_industry | 语义行业：重工业（heavy_industry） |
| domhist | 静忆生命科学 | Quietmem Medical | QUI | medical_research | company.sector.domhist.medical_sciences | 语义行业：医药生科（medical_sciences） |
| domhist | 库岩矿业集团 | Vaultrock Mining | VAU | resources | company.sector.domhist.mining | 语义行业：采矿（mining） |
| domhist | 藏晶材料实验室 | Vaultcrystal Materials | VAM | resources | company.sector.domhist.refining | 语义行业：精炼（refining） |

#### [EmergentThreats_IX_Revival.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/EmergentThreats_IX_Revival.csv) · 威胁渐显：第九战斗群复兴

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| ix_battlegroup | 孤波民生联合体 | Soliton Provisions Consortium | SPC | civil | company.ix_battlegroup.soliton_provisions_consortium | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| ix_battlegroup | 深锚资源系统 | Deepanchor Resources | NAI | resources | company.ix_battlegroup.ninth_anchor_industries | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| ix_battlegroup | 视差防务集团 | Parallax Defense Group | PXD | industry | company.ix_battlegroup.parallax_defense_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| ix_battlegroup | 低温战医系统 | Cryofield Medical Systems | ABR | medical_research | company.ix_battlegroup.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| ix_battlegroup | 战群新业系统 | Battlegroup Ventures | ABS | frontier | company.ix_battlegroup.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| ix_trinity | 盟约民生集团 | Pact Provisions Group | PPG | civil | company.ix_trinity.pact_provisions_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| ix_trinity | 三序系统集团 | Triune Systems | TRS | resources | company.ix_trinity.triune_systems | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| ix_trinity | 三序轨道工坊 | Trinity Orbital Works | TOW | industry | company.ix_trinity.trinity_orbital_works | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| ix_trinity | 三愿生医系统 | Trivow Biomedical | ABT | medical_research | company.ix_trinity.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| ix_trinity | 三序新业联合体 | Triune Ventures | ABU | frontier | company.ix_trinity.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| ix_battlegroup | 九维科技 | Novex Technologies | NOT | industry | company.sector.ix_battlegroup.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ix_battlegroup | 舰舍生活系统 | Hullrest Living | HUL | civil | company.sector.ix_battlegroup.consumer_goods | 语义行业：消费品（consumer_goods） |
| ix_battlegroup | 曲率能源 | Warpcurve Energy | WAE | resources | company.sector.ix_battlegroup.energy_processing | 语义行业：能源加工（energy_processing） |
| ix_battlegroup | 编队舰队勤务 | Flotilla Services | FLO | civil | company.sector.ix_battlegroup.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ix_battlegroup | 泊星食品 | Anchorstar Foods | ANC | civil | company.sector.ix_battlegroup.food_production | 语义行业：食品生产（food_production） |
| ix_battlegroup | 弦刃重工装备集团 | Stringblade Heavy Industries | SHI | industry | company.sector.ix_battlegroup.heavy_industry | 语义行业：重工业（heavy_industry） |
| ix_battlegroup | 冷眠生命科学 | Cryosleep Medical | CRM | medical_research | company.sector.ix_battlegroup.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ix_battlegroup | 九锚矿业集团 | Novanchor Mining | NOV | resources | company.sector.ix_battlegroup.mining | 语义行业：采矿（mining） |
| ix_battlegroup | 相位材料实验室 | Phase Materials | PHA | resources | company.sector.ix_battlegroup.refining | 语义行业：精炼（refining） |
| ix_trinity | 三位科技 | Trinex Technologies | TRT | industry | company.sector.ix_trinity.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ix_trinity | 合庭生活系统 | Pacthall Living | PAC | civil | company.sector.ix_trinity.consumer_goods | 语义行业：消费品（consumer_goods） |
| ix_trinity | 三元能源 | Triad Energy | TRE | resources | company.sector.ix_trinity.energy_processing | 语义行业：能源加工（energy_processing） |
| ix_trinity | 同契舰队勤务 | Conpact Fleet Services | CON | civil | company.sector.ix_trinity.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ix_trinity | 三麦食品 | Trigrain Foods | TRF | civil | company.sector.ix_trinity.food_production | 语义行业：食品生产（food_production） |
| ix_trinity | 环轨重工装备集团 | Orbitloop Heavy Industries | OHI | industry | company.sector.ix_trinity.heavy_industry | 语义行业：重工业（heavy_industry） |
| ix_trinity | 愿景医疗科技 | Wishfield Medical | WIS | medical_research | company.sector.ix_trinity.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ix_trinity | 棱序矿业集团 | Triorder Mining | TRM | resources | company.sector.ix_trinity.mining | 语义行业：采矿（mining） |
| ix_trinity | 三联材料实验室 | Trialloy Materials | TMA | resources | company.sector.ix_trinity.refining | 语义行业：精炼（refining） |

#### [Eridani_Combine.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Eridani_Combine.csv) · 天苑四-行星联合实业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| EridaniCombine | 新曙民生集团 | Newdawn Provisions Group | NDP | civil | company.eridanicombine.newdawn_provisions_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| EridaniCombine | 岩脉联合材料 | Vein Combine Materials | HCG | resources | company.eridanicombine.helix_combine_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| EridaniCombine | 穹轨工业联合体 | Orbitweave Industries | ABD | industry | company.eridanicombine.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| EridaniCombine | 新原生物合作社 | Newfield Bioscience | ABE | medical_research | company.eridanicombine.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| EridaniCombine | 联合新业公司 | Combine Ventures | ABF | frontier | company.eridanicombine.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| EridaniCombine | 穹芯科技系统 | Orbitcore Technologies | ORT | industry | company.sector.eridanicombine.advanced_materials | 语义行业：先进材料（advanced_materials） |
| EridaniCombine | 新居生活系统 | Newfield Living | NEL | civil | company.sector.eridanicombine.consumer_goods | 语义行业：消费品（consumer_goods） |
| EridaniCombine | 穹轨能源 | Orbitweave Energy | ORB | resources | company.sector.eridanicombine.energy_processing | 语义行业：能源加工（energy_processing） |
| EridaniCombine | 联航舰队勤务 | Combifleet Services | COS | civil | company.sector.eridanicombine.fleet_services | 语义行业：舰队勤务（fleet_services） |
| EridaniCombine | 晨壤食品科技 | Dawnsoil Foods | DAW | civil | company.sector.eridanicombine.food_production | 语义行业：食品生产（food_production） |
| EridaniCombine | 盾构重工装备集团 | Shieldworks Heavy Industries | SHH | industry | company.sector.eridanicombine.heavy_industry | 语义行业：重工业（heavy_industry） |
| EridaniCombine | 原新生命科学 | Protofield Biosciences | PRO | medical_research | company.sector.eridanicombine.medical_sciences | 语义行业：医药生科（medical_sciences） |
| EridaniCombine | 岩织矿业集团 | Veinweave Mining | VEM | resources | company.sector.eridanicombine.mining | 语义行业：采矿（mining） |
| EridaniCombine | 螺旋材料实验室 | Helix Materials | HEM | resources | company.sector.eridanicombine.refining | 语义行业：精炼（refining） |

#### [FarsightDrive.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FarsightDrive.csv) · 远视驱动

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Farsight_Drive | 视界生活系统 | Horizon Living Systems | ABG | civil | company.farsight_drive.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| Farsight_Drive | 深矢量资源集团 | Deepvector Resources | DVI | resources | company.farsight_drive.deepvector_industries | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| Farsight_Drive | 远视系统集团 | Farsight Systems Group | FSY | industry | company.farsight_drive.farsight_systems_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| Farsight_Drive | 盲区生医集团 | Blindspot Biomedical | LVG | medical_research | company.farsight_drive.longview_medical_group | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| Farsight_Drive | 远视新业系统 | Farsight Ventures | ABH | frontier | company.farsight_drive.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| Farsight_Drive | 镜域科技 | Scope Technologies | SCO | industry | company.sector.farsight_drive.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Farsight_Drive | 远望生活科技 | Farview Living | FAR | civil | company.sector.farsight_drive.consumer_goods | 语义行业：消费品（consumer_goods） |
| Farsight_Drive | 聚像能源系统 | Focusline Energy | FOC | resources | company.sector.farsight_drive.energy_processing | 语义行业：能源加工（energy_processing） |
| Farsight_Drive | 航视舰队勤务 | Pilotview Fleet Services | PFS | civil | company.sector.farsight_drive.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Farsight_Drive | 视田食品 | Vistafield Foods | VIS | civil | company.sector.farsight_drive.food_production | 语义行业：食品生产（food_production） |
| Farsight_Drive | 远目重工装备集团 | Longsight Heavy Industries | LHI | industry | company.sector.farsight_drive.heavy_industry | 语义行业：重工业（heavy_industry） |
| Farsight_Drive | 生物镜生命科学 | Biolens Medical | BIM | medical_research | company.sector.farsight_drive.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Farsight_Drive | 矢脉矿业集团 | Vectorline Mining | VEC | resources | company.sector.farsight_drive.mining | 语义行业：采矿（mining） |
| Farsight_Drive | 深析材料实验室 | Deepscan Materials | DEE | resources | company.sector.farsight_drive.refining | 语义行业：精炼（refining） |

#### [fob.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/fob.csv) · 博尔肯基金会

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| fob | 丰藏民生信托 | Hoardwell Provisions Trust | QFI | civil | company.fob.quietfield_industries | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| fob | 寂海采掘信托 | Stillsea Extraction Trust | ABJ | resources | company.fob.resources_candidate | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| fob | 深档基金会 | Deep Archive Foundation | DAF | industry | company.fob.deep_archive_foundation | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| fob | 静库研究信托 | Quietvault Research Trust | ABK | medical_research | company.fob.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| fob | 深档新业信托 | Deep Archive Ventures | ABL | frontier | company.fob.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| fob | 深维科技 | Deepdimension Technologies | DET | industry | company.sector.fob.advanced_materials | 语义行业：先进材料（advanced_materials） |
| fob | 静居生活科技 | Hushhabitat Living | HUS | civil | company.sector.fob.consumer_goods | 语义行业：消费品（consumer_goods） |
| fob | 渊流能源 | Deepflow Energy | DEN | resources | company.sector.fob.energy_processing | 语义行业：能源加工（energy_processing） |
| fob | 封航舰队勤务集团 | Sealedpath Fleet Services | SEF | civil | company.sector.fob.fleet_services | 语义行业：舰队勤务（fleet_services） |
| fob | 丰库食品 | Hoardvault Foods | HOA | civil | company.sector.fob.food_production | 语义行业：食品生产（food_production） |
| fob | 秘铸重工装备 | Vaultforge Heavy Industries | VHI | industry | company.sector.fob.heavy_industry | 语义行业：重工业（heavy_industry） |
| fob | 玄库医疗科技 | Cryptvault Medical | CME | medical_research | company.sector.fob.medical_sciences | 语义行业：医药生科（medical_sciences） |
| fob | 寂岩矿业集团 | Stillrock Mining | STI | resources | company.sector.fob.mining | 语义行业：采矿（mining） |
| fob | 封晶材料实验室 | Sealcrystal Materials | SEM | resources | company.sector.fob.refining | 语义行业：精炼（refining） |

#### [FSF_MilitaryCorporation.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FSF_MilitaryCorporation.csv) · FSF军事公司

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| aEP_FSF | 安序民生集团 | Orderline Provisions Group | PWG | civil | company.aep_fsf.pragmatic_works_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| aEP_FSF | 固材资源集团 | Frontier Materials Group | FTM | resources | company.aep_fsf.frontier_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| aEP_FSF | 战线安全集团 | Frontline Security Group | FSG | industry | company.aep_fsf.frontline_security_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| aEP_FSF | 实战医疗系统 | Fieldwise Medical Systems | AAS | medical_research | company.aep_fsf.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| aEP_FSF | 快线新业集团 | Fastline Ventures | AAT | frontier | company.aep_fsf.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| aEP_FSF | 战备科技系统 | Readiness Technologies | REA | industry | company.sector.aep_fsf.advanced_materials | 语义行业：先进材料（advanced_materials） |
| aEP_FSF | 宿营生活服务 | Bivouac Living | BIV | civil | company.sector.aep_fsf.consumer_goods | 语义行业：消费品（consumer_goods） |
| aEP_FSF | 前哨能源 | Outpost Energy | OUT | resources | company.sector.aep_fsf.energy_processing | 语义行业：能源加工（energy_processing） |
| aEP_FSF | 护航勤务 | Convoy Fleet Services | COF | civil | company.sector.aep_fsf.fleet_services | 语义行业：舰队勤务（fleet_services） |
| aEP_FSF | 安契食品科技 | Orderpact Foods | ORF | civil | company.sector.aep_fsf.food_production | 语义行业：食品生产（food_production） |
| aEP_FSF | 锋线重工集团 | Frontedge Heavy Industries | FHI | industry | company.sector.aep_fsf.heavy_industry | 语义行业：重工业（heavy_industry） |
| aEP_FSF | 战地医疗 | Fieldmed Health | FIE | medical_research | company.sector.aep_fsf.medical_sciences | 语义行业：医药生科（medical_sciences） |
| aEP_FSF | 岩盾矿业集团 | Rockguard Mining | ROM | resources | company.sector.aep_fsf.mining | 语义行业：采矿（mining） |
| aEP_FSF | 锻链材料实验室 | Forgechain Materials | FOM | resources | company.sector.aep_fsf.refining | 语义行业：精炼（refining） |

#### [Goat_Aviation_Bureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Goat_Aviation_Bureau.csv) · 羊头航务局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Goat_Aviation_Bureau | 航角生活合作社 | Hornline Living Cooperative | ABM | civil | company.goat_aviation_bureau.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| Goat_Aviation_Bureau | 锚脊资源集团 | Anchorridge Resources | ABN | resources | company.goat_aviation_bureau.resources_candidate | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| Goat_Aviation_Bureau | 冠坞工业集团 | Crownyard Industries | CYI | industry | company.goat_aviation_bureau.crownyard_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| Goat_Aviation_Bureau | 高港医疗集团 | Highport Medical Group | HPM | medical_research | company.goat_aviation_bureau.highport_medical_group | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| Goat_Aviation_Bureau | 航务新业集团 | Bureau Ventures | ABO | frontier | company.goat_aviation_bureau.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| Goat_Aviation_Bureau | 航标科技 | Beaconray Technologies | BEA | industry | company.sector.goat_aviation_bureau.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Goat_Aviation_Bureau | 航栈生活服务 | Dockrest Living | DOL | civil | company.sector.goat_aviation_bureau.consumer_goods | 语义行业：消费品（consumer_goods） |
| Goat_Aviation_Bureau | 塔台能源 | Towerwatch Energy | TOE | resources | company.sector.goat_aviation_bureau.energy_processing | 语义行业：能源加工（energy_processing） |
| Goat_Aviation_Bureau | 引航舰队勤务 | Pilotage Services | PIL | civil | company.sector.goat_aviation_bureau.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Goat_Aviation_Bureau | 角港食品科技 | Hornport Foods | HOR | civil | company.sector.goat_aviation_bureau.food_production | 语义行业：食品生产（food_production） |
| Goat_Aviation_Bureau | 坞铸重工集团 | Yardforge Heavy Industries | YHI | industry | company.sector.goat_aviation_bureau.heavy_industry | 语义行业：重工业（heavy_industry） |
| Goat_Aviation_Bureau | 泊安医疗中心 | Portsafe Medical | POR | medical_research | company.sector.goat_aviation_bureau.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Goat_Aviation_Bureau | 锚岩矿业集团 | Anchorrock Mining | ANM | resources | company.sector.goat_aviation_bureau.mining | 语义行业：采矿（mining） |
| Goat_Aviation_Bureau | 港炉材料实验室 | Harborcell Materials | HAR | resources | company.sector.goat_aviation_bureau.refining | 语义行业：精炼（refining） |

#### [HaloDynamicsShipIndustry.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HaloDynamicsShipIndustry.csv) · 光环动力舰船工业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| HSI | 暗幕消费集团 | Vanta Consumer Group | VCG | civil | company.hsi.vanta_consumer_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| HSI | 蜃景系统集团 | Mirage Systems Group | MSG | resources | company.hsi.mirage_systems_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| HSI | 光环动力工业集团 | Halo Dynamics Industrial Group | HDI | industry | company.hsi.halo_dynamics_industrial_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| HSI | 光环暗幕生医 | Vanta Biomedical Systems | AAQ | medical_research | company.hsi.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| HSI | 光环蜃景新业 | Mirage Ventures Group | AAR | frontier | company.hsi.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| HSI | 零域科技 | Nullfield Technologies | NUL | industry | company.sector.hsi.advanced_materials | 语义行业：先进材料（advanced_materials） |
| HSI | 暮居生活科技 | Duskward Living | DUS | civil | company.sector.hsi.consumer_goods | 语义行业：消费品（consumer_goods） |
| HSI | 光弧能源 | Halolume Energy | HAL | resources | company.sector.hsi.energy_processing | 语义行业：能源加工（energy_processing） |
| HSI | 瞬航舰队勤务 | Flashwake Fleet Services | FLA | civil | company.sector.hsi.fleet_services | 语义行业：舰队勤务（fleet_services） |
| HSI | 霓穗食品 | Prismgrain Foods | PRF | civil | company.sector.hsi.food_production | 语义行业：食品生产（food_production） |
| HSI | 环翼重工装备集团 | Ringwing Heavy Industries | RIN | industry | company.sector.hsi.heavy_industry | 语义行业：重工业（heavy_industry） |
| HSI | 帷光生命科学 | Veillight Medical | VME | medical_research | company.sector.hsi.medical_sciences | 语义行业：医药生科（medical_sciences） |
| HSI | 蜃岩矿业集团 | Shimmerrock Mining | SHM | resources | company.sector.hsi.mining | 语义行业：采矿（mining） |
| HSI | 镜砂材料实验室 | Mirrorglass Materials | MIR | resources | company.sector.hsi.refining | 语义行业：精炼（refining） |

#### [Hdbyunm.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Hdbyunm.csv) · 威胁侵染

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| threat_qr | 围控生资合作社 | Containment Provisions Cooperative | NCP | civil | company.threat_qr.containment_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| threat_qr | 纳米熔炉联合体 | Nanoforge Collective | NFC | resources | company.threat_qr.nanoforge_collective | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| threat_qr | 红线围控系统 | Redline Containment Systems | RDL | industry | company.threat_qr.redline_containment_systems | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| threat_qr | 隔离生医系统 | Quarantine Biomedical | ADV | medical_research | company.threat_qr.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| threat_qr | 侵染新业围控 | Threat Containment Ventures | ADW | frontier | company.threat_qr.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| threat_qr | 控维科技系统 | Hazegrid Technologies | HAZ | industry | company.sector.threat_qr.advanced_materials | 语义行业：先进材料（advanced_materials） |
| threat_qr | 隔居生活系统 | Contain Living | CLI | civil | company.sector.threat_qr.consumer_goods | 语义行业：消费品（consumer_goods） |
| threat_qr | 封炉能源 | Sealforge Energy | SEE | resources | company.sector.threat_qr.energy_processing | 语义行业：能源加工（energy_processing） |
| threat_qr | 检疫舰队勤务 | Quarantine Fleet Services | QFS | civil | company.sector.threat_qr.fleet_services | 语义行业：舰队勤务（fleet_services） |
| threat_qr | 净域食品 | Cleanzone Foods | CLF | civil | company.sector.threat_qr.food_production | 语义行业：食品生产（food_production） |
| threat_qr | 红线重工装备 | Redline Heavy Industries | REH | industry | company.sector.threat_qr.heavy_industry | 语义行业：重工业（heavy_industry） |
| threat_qr | 净界医疗院 | Clearbound Medical | CLM | medical_research | company.sector.threat_qr.medical_sciences | 语义行业：医药生科（medical_sciences） |
| threat_qr | 炉群矿业集团 | Forgeswarm Mining | FMI | resources | company.sector.threat_qr.mining | 语义行业：采矿（mining） |
| threat_qr | 纳晶材料实验室 | Nanocryst Materials | NAN | resources | company.sector.threat_qr.refining | 语义行业：精炼（refining） |

#### [HMI_brighton.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI_brighton.csv) · 布莱顿联邦

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| brighton | 归途商贸合作社 | Refuge Exchange Cooperative | REC | civil | company.brighton.refuge_exchange_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| brighton | 灯塔工业集团 | Beacon Industrial Group | BIG | resources | company.brighton.beacon_industrial_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| brighton | 安港防务系统 | Haven Gate Defense Systems | HGD | industry | company.brighton.haven_gate_defense_systems | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| brighton | 庇护医疗合作社 | Haven Medical Cooperative | AAZ | medical_research | company.brighton.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| brighton | 新岸开发公司 | Newshore Development | ABA | frontier | company.brighton.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| brighton | 岸防科技 | Shoreguard Technologies | SHT | industry | company.sector.brighton.advanced_materials | 语义行业：先进材料（advanced_materials） |
| brighton | 安舍生活科技 | Hearthrest Living | HLI | civil | company.sector.brighton.consumer_goods | 语义行业：消费品（consumer_goods） |
| brighton | 塔灯能源 | Lanternspire Energy | LAN | resources | company.sector.brighton.energy_processing | 语义行业：能源加工（energy_processing） |
| brighton | 援航舰队勤务集团 | Aidway Fleet Services | AID | civil | company.sector.brighton.fleet_services | 语义行业：舰队勤务（fleet_services） |
| brighton | 归仓食品 | Homegranary Foods | HOM | civil | company.sector.brighton.food_production | 语义行业：食品生产（food_production） |
| brighton | 门枢重工装备 | Gateforge Heavy Industries | GHI | industry | company.sector.brighton.heavy_industry | 语义行业：重工业（heavy_industry） |
| brighton | 安护医疗中心 | Safeharbor Medical | SAF | medical_research | company.sector.brighton.medical_sciences | 语义行业：医药生科（medical_sciences） |
| brighton | 岸岩矿业集团 | Shorestone Mining | SHO | resources | company.sector.brighton.mining | 语义行业：采矿（mining） |
| brighton | 港冶材料实验室 | Harborforge Materials | HAM | resources | company.sector.brighton.refining | 语义行业：精炼（refining） |

#### [HMI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI.csv) · 风险矿业公司

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| HMI | 拓荒丰收信托 | Frontier Harvest Trust | FHT | civil | company.hmi.frontier_harvest_trust | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| HMI | 鸦行材料集团 | Ravenstride Materials Group | RVN | resources | company.hmi.ravenstride_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| HMI | 拓险重工集团 | Prospector Heavy Industries | PHI | industry | company.hmi.prospector_heavy_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| HMI | 红脉医疗系统 | Redvein Medical Systems | ABP | medical_research | company.hmi.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| HMI | 风险新业集团 | Hazard Ventures | ABQ | frontier | company.hmi.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| HMI | 矿芯科技 | Orecore Technologies | ORE | industry | company.sector.hmi.advanced_materials | 语义行业：先进材料（advanced_materials） |
| HMI | 矿町生活服务 | Campstead Living | CAL | civil | company.sector.hmi.consumer_goods | 语义行业：消费品（consumer_goods） |
| HMI | 险峰能源 | Ridgefire Energy | RID | resources | company.sector.hmi.energy_processing | 语义行业：能源加工（energy_processing） |
| HMI | 野航舰队勤务 | Wildroute Services | WSE | civil | company.sector.hmi.fleet_services | 语义行业：舰队勤务（fleet_services） |
| HMI | 荒穗食品科技 | Wildgrain Foods | WIL | civil | company.sector.hmi.food_production | 语义行业：食品生产（food_production） |
| HMI | 探钻重工装备集团 | Drillward Heavy Industries | DRI | industry | company.sector.hmi.heavy_industry | 语义行业：重工业（heavy_industry） |
| HMI | 红水医疗中心 | Redwater Medical | MED | medical_research | company.sector.hmi.medical_sciences | 语义行业：医药生科（medical_sciences） |
| HMI | 鸦岩矿业集团 | Ravenrock Mining | RAV | resources | company.sector.hmi.mining | 语义行业：采矿（mining） |
| HMI | 赤矿材料科技 | Redore Materials | MAT | resources | company.sector.hmi.refining | 语义行业：精炼（refining） |

#### [Imperium.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Imperium.csv) · 星际帝国

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| interstellarimperium | 御灶民政公社 | Imperial Hearth Provisions Commune | IHC | civil | company.imperium.imperial_hearth | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| interstellarimperium | 紫岩采掘署 | Porphyry Extraction Directorate | PED | resources | company.imperium.porphyry_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| interstellarimperium | 执政官船坞 | Consular Shipyards | CSY | industry | company.imperium.consular_shipyards | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| interstellarimperium | 禁卫野战医团 | Praetorian Field Medical Corps | PMC | medical_research | company.imperium.praetorian_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| interstellarimperium | 帝权拓殖公司 | Imperial Writ Ventures | IWV | frontier | company.imperium.imperial_writ | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| interstellarimperium | 法治科技 | Codex Technologies | COD | industry | company.sector.interstellarimperium.advanced_materials | 语义行业：先进材料（advanced_materials） |
| interstellarimperium | 邸居生活科技 | Palatine Living | PAL | civil | company.sector.interstellarimperium.consumer_goods | 语义行业：消费品（consumer_goods） |
| interstellarimperium | 金杖能源 | Scepter Energy | SCE | resources | company.sector.interstellarimperium.energy_processing | 语义行业：能源加工（energy_processing） |
| interstellarimperium | 御旨舰队勤务 | Edict Fleet Services | EDI | civil | company.sector.interstellarimperium.fleet_services | 语义行业：舰队勤务（fleet_services） |
| interstellarimperium | 御麦食品 | Regalis Foods | REG | civil | company.sector.interstellarimperium.food_production | 语义行业：食品生产（food_production） |
| interstellarimperium | 鹰旗重工装备集团 | Aquiline Heavy Industries | AHI | industry | company.sector.interstellarimperium.heavy_industry | 语义行业：重工业（heavy_industry） |
| interstellarimperium | 圣契医疗科技 | Sancta Medical | SAN | medical_research | company.sector.interstellarimperium.medical_sciences | 语义行业：医药生科（medical_sciences） |
| interstellarimperium | 紫曜矿业集团 | Regalite Mining | EGA | resources | company.sector.interstellarimperium.mining | 语义行业：采矿（mining） |
| interstellarimperium | 元老材料实验室 | Senator Materials | SEN | resources | company.sector.interstellarimperium.refining | 语义行业：精炼（refining） |

#### [Jadeite_design.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Jadeite_design.csv) · 翡翠工程局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Jadeite_design | 石庭民生合作社 | Stonecourt Provisions | ABV | civil | company.jadeite_design.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| Jadeite_design | 硅庭材料集团 | Silicate Materials Group | SMG | resources | company.jadeite_design.silicate_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| Jadeite_design | 翡翠精密集团 | Jadeite Precision Group | JPG | industry | company.jadeite_design.jadeite_precision_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| Jadeite_design | 晶格生医系统 | Lattice Biomedical | ABW | medical_research | company.jadeite_design.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| Jadeite_design | 翡翠新业设计 | Jadeite Ventures | ABX | frontier | company.jadeite_design.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| Jadeite_design | 晶阵科技 | Latticearray Technologies | LAT | industry | company.sector.jadeite_design.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Jadeite_design | 晶庭生活系统 | Jadeharbor Living | JAD | civil | company.sector.jadeite_design.consumer_goods | 语义行业：消费品（consumer_goods） |
| Jadeite_design | 折射能源 | Refract Energy | REF | resources | company.sector.jadeite_design.energy_processing | 语义行业：能源加工（energy_processing） |
| Jadeite_design | 游晶舰队勤务 | Driftgem Services | DRS | civil | company.sector.jadeite_design.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Jadeite_design | 石芽食品 | Lithosprout Foods | LIT | civil | company.sector.jadeite_design.food_production | 语义行业：食品生产（food_production） |
| Jadeite_design | 切晶重工装备集团 | Cutcrystal Heavy Industries | CUT | industry | company.sector.jadeite_design.heavy_industry | 语义行业：重工业（heavy_industry） |
| Jadeite_design | 晶生生命科学 | Crystalgen Medical | RYS | medical_research | company.sector.jadeite_design.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Jadeite_design | 硅原矿业集团 | Siliconfield Mining | SIM | resources | company.sector.jadeite_design.mining | 语义行业：采矿（mining） |
| Jadeite_design | 棱面材料实验室 | Facet Materials | FAM | resources | company.sector.jadeite_design.refining | 语义行业：精炼（refining） |

#### [JKF.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/JKF.csv) · 极客联盟（J GEEK Federation）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| jkf | 极客民生合作社 | Federation Provisions Cooperative | FPC | civil | company.jkf.federation_provisions_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| jkf | 晶源矿业集团 | Crystal Origin Mining Group | COM | resources | company.jkf.crystal_origin_mining_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| jkf | 极客锻造集团 | Geek Forge Group | GFG | industry | company.jkf.geek_forge_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| jkf | 能晶生医合作社 | Crystalcare Cooperative | ABY | medical_research | company.jkf.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| jkf | 极客新业系统 | Geek Ventures | ABZ | frontier | company.jkf.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| jkf_PJ | 逆潮水产合作社 | Ripcurrent Aquaculture Cooperative | RAC | civil | company.jkf_pj.ripcurrent_aquaculture | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| jkf_PJ | 终序动力集团 | Final Order Dynamics | FOD | resources | company.jkf_pj.final_order_dynamics | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| jkf_PJ | 阶序材料集团 | Orderbound Materials | OBM | industry | company.jkf_pj.orderbound_materials | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| jkf_PJ | 逆序生医系统 | Counterorder Biomedical | ACA | medical_research | company.jkf_pj.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| jkf_PJ | 终序新业系统 | Final Order Ventures | ACB | frontier | company.jkf_pj.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| jkf | 极核科技 | Geekcore Technologies | GEE | industry | company.sector.jkf.advanced_materials | 语义行业：先进材料（advanced_materials） |
| jkf | 模块生活系统 | Blocknest Living | BLO | civil | company.sector.jkf.consumer_goods | 语义行业：消费品（consumer_goods） |
| jkf | 光栈能源 | Photostack Energy | PHO | resources | company.sector.jkf.energy_processing | 语义行业：能源加工（energy_processing） |
| jkf | 联机舰队勤务 | Linkfleet Services | LIN | civil | company.sector.jkf.fleet_services | 语义行业：舰队勤务（fleet_services） |
| jkf | 码田食品 | Bytefield Foods | BYT | civil | company.sector.jkf.food_production | 语义行业：食品生产（food_production） |
| jkf | 锻码重工装备集团 | Forgecode Heavy Industries | FOH | industry | company.sector.jkf.heavy_industry | 语义行业：重工业（heavy_industry） |
| jkf | 比特医疗科技 | Bitcare Medical | BIT | medical_research | company.sector.jkf.medical_sciences | 语义行业：医药生科（medical_sciences） |
| jkf | 晶核矿业集团 | Corecrystal Mining | COR | resources | company.sector.jkf.mining | 语义行业：采矿（mining） |
| jkf | 量子材料实验室 | Quantar Materials | QUA | resources | company.sector.jkf.refining | 语义行业：精炼（refining） |
| jkf_PJ | 终穹科技 | Endvault Technologies | END | industry | company.sector.jkf_pj.advanced_materials | 语义行业：先进材料（advanced_materials） |
| jkf_PJ | 反序生活系统 | Counterliving | OUN | civil | company.sector.jkf_pj.consumer_goods | 语义行业：消费品（consumer_goods） |
| jkf_PJ | 终律能源 | Finalrule Energy | FIN | resources | company.sector.jkf_pj.energy_processing | 语义行业：能源加工（energy_processing） |
| jkf_PJ | 阶轨舰队勤务 | Tierrail Services | TIS | civil | company.sector.jkf_pj.fleet_services | 语义行业：舰队勤务（fleet_services） |
| jkf_PJ | 逆浪食品 | Ripwave Foods | RIF | civil | company.sector.jkf_pj.food_production | 语义行业：食品生产（food_production） |
| jkf_PJ | 逆序重工装备集团 | Inverseorder Heavy Industries | INV | industry | company.sector.jkf_pj.heavy_industry | 语义行业：重工业（heavy_industry） |
| jkf_PJ | 反证医疗科技 | Counterproof Medical | UNT | medical_research | company.sector.jkf_pj.medical_sciences | 语义行业：医药生科（medical_sciences） |
| jkf_PJ | 末序矿业集团 | Lastorder Mining | LAS | resources | company.sector.jkf_pj.mining | 语义行业：采矿（mining） |
| jkf_PJ | 阶晶材料实验室 | Ordertier Materials | ORM | resources | company.sector.jkf_pj.refining | 语义行业：精炼（refining） |

#### [JYD.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/JYD.csv) · 鬣犬矿业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| JYD | 狗星矿工合作社 | Dogstar Miners' Cooperative | DSC | civil | company.jyd.dogstar_miners | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| JYD | 碎星采掘互助会 | Junkfield Mining Mutual | JMM | resources | company.jyd.junkfield_mining_mutual | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| JYD | 废铁犬船坞 | Scrapdog Shipyard | SDS | industry | company.jyd.scrapdog_shipyard | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| JYD | 矿伤医务站 | Mineward Medical Post | MMP | medical_research | company.jyd.mineward_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| JYD | 小行星拓荒队 | Asteroid Prospectors | ASP | frontier | company.jyd.asteroid_prospectors | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| JYD | 拾光科技 | Scrapglow Technologies | SCT | industry | company.sector.jyd.advanced_materials | 语义行业：先进材料（advanced_materials） |
| JYD | 边铺生活服务 | Rimshop Living | RIL | civil | company.sector.jyd.consumer_goods | 语义行业：消费品（consumer_goods） |
| JYD | 野火能源 | Wildspark Energy | WIE | resources | company.sector.jyd.energy_processing | 语义行业：能源加工（energy_processing） |
| JYD | 尘带舰队勤务 | Dustbelt Fleet Services | DUF | civil | company.sector.jyd.fleet_services | 语义行业：舰队勤务（fleet_services） |
| JYD | 碎麦食品 | Scrapwheat Foods | SCR | civil | company.sector.jyd.food_production | 语义行业：食品生产（food_production） |
| JYD | 铁犬重工装备集团 | Irondog Heavy Industries | IRO | industry | company.sector.jyd.heavy_industry | 语义行业：重工业（heavy_industry） |
| JYD | 坑道医疗中心 | Tunnelmed Health | TUN | medical_research | company.sector.jyd.medical_sciences | 语义行业：医药生科（medical_sciences） |
| JYD | 砾星矿业集团 | Junkstar Mining | JUN | resources | company.sector.jyd.mining | 语义行业：采矿（mining） |
| JYD | 炼旧材料实验室 | Reloop Materials | REL | resources | company.sector.jyd.refining | 语义行业：精炼（refining） |

#### [kadur_remnant.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kadur_remnant.csv) · 卡杜尔残党

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| kadur_remnant | 遗民灶社 | Remnant Hearth Cooperative | RHC | civil | company.kadur_remnant.remnant_hearth | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| kadur_remnant | 圣灰采掘会 | Sacredash Extraction Order | SEO | resources | company.kadur_remnant.sacredash_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| kadur_remnant | 殉道船台 | Martyrdom Slipways | MDS | industry | company.kadur_remnant.martyrdom_slipways | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| kadur_remnant | 苦痕医团 | Scarward Medical Corps | SMC | medical_research | company.kadur_remnant.scarward_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| kadur_remnant | 归乡朝圣社 | Homeward Pilgrim League | HPL | frontier | company.kadur_remnant.homeward_pilgrim | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| kadur_remnant | 遗火智能系统 | Relicflame Technologies | RET | industry | company.sector.kadur_remnant.advanced_materials | 语义行业：先进材料（advanced_materials） |
| kadur_remnant | 遗庭生活科技 | Remnant Court Living | RCL | civil | company.sector.kadur_remnant.consumer_goods | 语义行业：消费品（consumer_goods） |
| kadur_remnant | 殉光能源系统公司 | Martyrlight Energy | MAR | resources | company.sector.kadur_remnant.energy_processing | 语义行业：能源加工（energy_processing） |
| kadur_remnant | 行旅舰队勤务 | Waypilgrim Fleet Services | WAY | civil | company.sector.kadur_remnant.fleet_services | 语义行业：舰队勤务（fleet_services） |
| kadur_remnant | 归粮食品 | Homegrain Foods | HOF | civil | company.sector.kadur_remnant.food_production | 语义行业：食品生产（food_production） |
| kadur_remnant | 苦行重工装备 | Penitent Heavy Industries | PEN | industry | company.sector.kadur_remnant.heavy_industry | 语义行业：重工业（heavy_industry） |
| kadur_remnant | 痕愈生命科学 | Scarheal Medical | SCA | medical_research | company.sector.kadur_remnant.medical_sciences | 语义行业：医药生科（medical_sciences） |
| kadur_remnant | 灰誓矿业集团 | Ashvow Mining | ASH | resources | company.sector.kadur_remnant.mining | 语义行业：采矿（mining） |
| kadur_remnant | 圣炉材料实验室 | Sacrforge Materials | SAC | resources | company.sector.kadur_remnant.refining | 语义行业：精炼（refining） |

#### [kk.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kk.csv) · 天工联合船舶设计局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| CFU | 流光工坊集团 | Lumen Atelier Group | LAG | civil | company.cfu.lumen_atelier_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| CFU | 晶格材料集团 | Lattice Materials Group | LMG | resources | company.cfu.lattice_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| CFU | 天工集团 | Celestial Forge Group | CFG | industry | company.cfu.celestial_forge_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| CFU | 天工螺旋生医 | Helix Biomedical Systems | AAO | medical_research | company.cfu.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| CFU | 天工棱镜新业 | Prism Ventures Consortium | AAP | frontier | company.cfu.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| CFU | 穹工科技系统 | Aetherworks Technologies | AET | industry | company.sector.cfu.advanced_materials | 语义行业：先进材料（advanced_materials） |
| CFU | 灯织生活系统 | Glowloom Living | GLO | civil | company.sector.cfu.consumer_goods | 语义行业：消费品（consumer_goods） |
| CFU | 绕组能源 | Coilspire Energy | COI | resources | company.sector.cfu.energy_processing | 语义行业：能源加工（energy_processing） |
| CFU | 流光舰队勤务 | Lumenfleet Services | LUS | civil | company.sector.cfu.fleet_services | 语义行业：舰队勤务（fleet_services） |
| CFU | 谷匠食品科技 | Grainforge Foods | GRF | civil | company.sector.cfu.food_production | 语义行业：食品生产（food_production） |
| CFU | 天炉重工装备集团 | Skyforge Heavy Industries | SKY | industry | company.sector.cfu.heavy_industry | 语义行业：重工业（heavy_industry） |
| CFU | 织命生命科学 | Lifeweave Biosciences | LIF | medical_research | company.sector.cfu.medical_sciences | 语义行业：医药生科（medical_sciences） |
| CFU | 晶脉矿业集团 | Latticevein Mining | LMI | resources | company.sector.cfu.mining | 语义行业：采矿（mining） |
| CFU | 棱晶材料实验室 | Prismattice Materials | PMA | resources | company.sector.cfu.refining | 语义行业：精炼（refining） |

#### [knights_of_ludd.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/knights_of_ludd.csv) · 卢德骑士团

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| knights_of_selkie | 誓穗农粮信托 | Oathgrain Trust | OGT | civil | company.knights_of_selkie.oathgrain_trust | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| knights_of_selkie | 圣誓采掘信托 | Oathstone Extraction Trust | ACC | resources | company.knights_of_selkie.resources_candidate | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| knights_of_selkie | 誓盾防务集团 | Oathshield Defense Group | OSD | industry | company.knights_of_selkie.oathshield_defense_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| knights_of_selkie | 慈誓医疗使命 | Merciful Oath Medical Mission | ACD | medical_research | company.knights_of_selkie.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| knights_of_selkie | 骑士团新业信托 | Order Ventures Trust | ACE | frontier | company.knights_of_selkie.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| knights_of_selkie | 祷刃先进材料 | Prayerblade Technologies | PRA | industry | company.sector.knights_of_selkie.advanced_materials | 语义行业：先进材料（advanced_materials） |
| knights_of_selkie | 和庭生活服务 | Hearthpact Living | LIV | civil | company.sector.knights_of_selkie.consumer_goods | 语义行业：消费品（consumer_goods） |
| knights_of_selkie | 明烛能源系统 | Vigilflame Energy | VIG | resources | company.sector.knights_of_selkie.energy_processing | 语义行业：能源加工（energy_processing） |
| knights_of_selkie | 巡誓舰队勤务 | Vowwatch Fleet Services | VFS | civil | company.sector.knights_of_selkie.fleet_services | 语义行业：舰队勤务（fleet_services） |
| knights_of_selkie | 穗誓农产 | Grainvow Foods | GFO | civil | company.sector.knights_of_selkie.food_production | 语义行业：食品生产（food_production） |
| knights_of_selkie | 盾骑重工集团 | Shieldknight Heavy Industries | SHE | industry | company.sector.knights_of_selkie.heavy_industry | 语义行业：重工业（heavy_industry） |
| knights_of_selkie | 慈护医疗科技 | Mercare Medical | MER | medical_research | company.sector.knights_of_selkie.medical_sciences | 语义行业：医药生科（medical_sciences） |
| knights_of_selkie | 圣岩矿业集团 | Sanctstone Mining | SAM | resources | company.sector.knights_of_selkie.mining | 语义行业：采矿（mining） |
| knights_of_selkie | 誓钢材料研究所 | Vowsteel Materials | VOW | resources | company.sector.knights_of_selkie.refining | 语义行业：精炼（refining） |

#### [kyeltziv.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kyeltziv.csv) · 凯尔捷夫技术官僚

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| kyeltziv | 机巢生活社 | Dronehive Living Cooperative | DLC | civil | company.kyeltziv.dronehive_living | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| kyeltziv | 稀相采掘所 | Exoticphase Extraction Bureau | EEB | resources | company.kyeltziv.exoticphase_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| kyeltziv | 同调无人机工坊 | Synchrodrone Works | SDW | industry | company.kyeltziv.synchrodrone_works | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| kyeltziv | 控域生医中心 | Controlfield Bioscience Center | CBC | medical_research | company.kyeltziv.controlfield_bioscience | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| kyeltziv | 新技拓殖局 | Neotech Frontier Directorate | NFD | frontier | company.kyeltziv.neotech_frontier | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| kyeltziv | 律动智能系统 | Rhythmtech Technologies | RHY | industry | company.sector.kyeltziv.advanced_materials | 语义行业：先进材料（advanced_materials） |
| kyeltziv | 机居生活系统 | Dronehome Living | DRO | civil | company.sector.kyeltziv.consumer_goods | 语义行业：消费品（consumer_goods） |
| kyeltziv | 相变能源公司 | Phasechange Energy | PHE | resources | company.sector.kyeltziv.energy_processing | 语义行业：能源加工（energy_processing） |
| kyeltziv | 新巢舰队勤务 | Neohive Fleet Services | NFS | civil | company.sector.kyeltziv.fleet_services | 语义行业：舰队勤务（fleet_services） |
| kyeltziv | 巢穗食品科技 | Hivespire Foods | HIV | civil | company.sector.kyeltziv.food_production | 语义行业：食品生产（food_production） |
| kyeltziv | 群控重工装备 | Swarmcontrol Heavy Industries | SWA | industry | company.sector.kyeltziv.heavy_industry | 语义行业：重工业（heavy_industry） |
| kyeltziv | 域芯生命科学 | Fieldcore Medical | FIM | medical_research | company.sector.kyeltziv.medical_sciences | 语义行业：医药生科（medical_sciences） |
| kyeltziv | 稀岩矿业集团 | Phaserock Mining | PHM | resources | company.sector.kyeltziv.mining | 语义行业：采矿（mining） |
| kyeltziv | 同晶材料实验室 | Synthcrystal Materials | SYN | resources | company.sector.kyeltziv.refining | 语义行业：精炼（refining） |

#### [LLI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/LLI.csv) · 楼兰军工综合体

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| LLI | 楼兰民生供应集团 | Loulan Civil Supply Group | LCS | civil | company.lli.loulan_civil_supply_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| LLI | 楼兰材料集团 | Loulan Materials Group | LMA | resources | company.lli.loulan_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| LLI | 铁誓防务集团 | Ironvow Defense Group | IVD | industry | company.lli.ironvow_defense_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| LLI | 楼兰保全医疗 | Loulan Safeguard Medical | ACF | medical_research | company.lli.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| LLI | 楼兰新业公司 | Loulan Ventures | ACG | frontier | company.lli.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| LLI | 星铠材料科技 | Starkit Technologies | STT | industry | company.sector.lli.advanced_materials | 语义行业：先进材料（advanced_materials） |
| LLI | 戍居生活集团 | Garrison Living | GAR | civil | company.sector.lli.consumer_goods | 语义行业：消费品（consumer_goods） |
| LLI | 朔火能源系统 | Northflame Energy | NOR | resources | company.sector.lli.energy_processing | 语义行业：能源加工（energy_processing） |
| LLI | 戍途舰队勤务 | Guardroute Fleet Services | GFS | civil | company.sector.lli.fleet_services | 语义行业：舰队勤务（fleet_services） |
| LLI | 沙禾食品 | Duneoats Foods | DUN | civil | company.sector.lli.food_production | 语义行业：食品生产（food_production） |
| LLI | 关城重工集团 | Gatewall Heavy Industries | GAT | industry | company.sector.lli.heavy_industry | 语义行业：重工业（heavy_industry） |
| LLI | 护军医疗中心 | Legioncare Medical | LEG | medical_research | company.sector.lli.medical_sciences | 语义行业：医药生科（medical_sciences） |
| LLI | 岩誓矿业开发 | Rockvow Mining | OCK | resources | company.sector.lli.mining | 语义行业：采矿（mining） |
| LLI | 铸誓冶金工业 | Forgevow Materials | FMA | resources | company.sector.lli.refining | 语义行业：精炼（refining） |

#### [looted_sector_cn.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/looted_sector_cn.csv) · 绿皮星域 中文版

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| ls_ba | 赤爪生活合作社 | Redclaw Living Cooperative | RCI | civil | company.ls_ba.redclaw_industrial_union | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| ls_ba | 赤牙采掘联合体 | Redfang Extraction Union | ACH | resources | company.ls_ba.resources_candidate | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| ls_ba | 血斧承包集团 | Bloodaxe Contracting Group | BAC | industry | company.ls_ba.bloodaxe_contracting_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| ls_ba | 血契医疗公社 | Bloodpact Medical Commune | ACI | medical_research | company.ls_ba.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| ls_ba | 血斧新业商社 | Bloodaxe Ventures | ACJ | frontier | company.ls_ba.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| ls_bm | 夜掠商社 | Nightreave Trading House | NRS | civil | company.ls_bm.nightreave_systems | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| ls_bm | 月铸工坊 | Moonmint Works | MMW | resources | company.ls_bm.moonmint_works | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| ls_bm | 银牙工业集团 | Silverfang Industries | ACK | industry | company.ls_bm.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| ls_bm | 月市医疗商社 | Moonmarket Medical | ACL | medical_research | company.ls_bm.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| ls_bm | 恶月新业商社 | Bad Moon Ventures | ACM | frontier | company.ls_bm.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| ls_ds | 蓝运打捞集团 | Blueluck Salvage | BLS | civil | company.ls_ds.blueluck_salvage | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| ls_ds | 颅颚锻造集团 | Skullmaw Forge | SKF | resources | company.ls_ds.skullmaw_forge | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| ls_ds | 拾荒回收集团 | Scrapwake Recovery Group | SWE | industry | company.ls_ds.scrapwake_energy | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| ls_ds | 蓝骨医疗作坊 | Bluebone Medical Works | ACN | medical_research | company.ls_ds.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| ls_ds | 死颅新业打捞 | Deathskull Ventures | ACO | frontier | company.ls_ds.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| ls_es | 红轮生活工坊 | Redwheel Living Works | RSW | civil | company.ls_es.redwheel_speedworks | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| ls_es | 灰牙材料集团 | Ashfang Materials Group | AFM | resources | company.ls_es.ashfang_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| ls_es | 轰轮工业集团 | Blastwheel Industries | ACP | industry | company.ls_es.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| ls_es | 疾驰医疗队 | Rapidcare Medical | ACQ | medical_research | company.ls_es.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| ls_es | 邪日新业竞速 | Evil Sun Ventures | ACR | frontier | company.ls_es.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| ls_go | 战日民生集团 | Warsun Provisions Group | WSP | civil | company.ls_go.warsun_provisions_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| ls_go | 颚线材料集团 | Jawline Materials Group | JLM | resources | company.ls_go.jawline_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| ls_go | 铁颚工业联合体 | Ironjaw Industrial Union | IJU | industry | company.ls_go.ironjaw_industrial_union | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| ls_go | 战骨医疗系统 | Warbone Medical | ACS | medical_research | company.ls_go.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| ls_go | 高夫新业工业 | Goff Ventures | ACT | frontier | company.ls_go.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| ls_ba | 碎骨科技系统 | Bonecrack Technologies | BOT | industry | company.sector.ls_ba.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_ba | 骨棚生活科技 | Boneshed Living | BON | civil | company.sector.ls_ba.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_ba | 爆燃能源系统 | Blastburn Energy | ENE | resources | company.sector.ls_ba.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_ba | 掠影舰队勤务 | Raidshadow Fleet Services | RAI | civil | company.sector.ls_ba.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_ba | 牙麦食品 | Tuskwheat Foods | TUS | civil | company.sector.ls_ba.food_production | 语义行业：食品生产（food_production） |
| ls_ba | 斧工重工集团 | Axework Heavy Industries | AXE | industry | company.sector.ls_ba.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_ba | 血缝野战医疗 | Bloodstitch Medical | BME | medical_research | company.sector.ls_ba.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_ba | 血牙矿业集团 | Bloodfang Mining | BLM | resources | company.sector.ls_ba.mining | 语义行业：采矿（mining） |
| ls_ba | 赤炉冶金工业 | Redfurnace Materials | EDF | resources | company.sector.ls_ba.refining | 语义行业：精炼（refining） |
| ls_bm | 闪光科技集团 | Glittertech Technologies | GLT | industry | company.sector.ls_bm.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_bm | 阔铺消费系统 | Luxmarket Living | LUX | civil | company.sector.ls_bm.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_bm | 霓光能源公司 | Neoglow Energy | NEO | resources | company.sector.ls_bm.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_bm | 夜贸舰队勤务 | Nighttrade Fleet Services | NIF | civil | company.sector.ls_bm.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_bm | 金牙食品集团 | Goldtusk Foods | GOL | civil | company.sector.ls_bm.food_production | 语义行业：食品生产（food_production） |
| ls_bm | 阔斧重工制造 | Richcleaver Heavy Industries | RIC | industry | company.sector.ls_bm.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_bm | 月护医疗中心 | Moonmed Medical | MOO | medical_research | company.sector.ls_bm.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_bm | 银月矿业开发 | Silvermoon Mining | SMI | resources | company.sector.ls_bm.mining | 语义行业：采矿（mining） |
| ls_bm | 铸牙材料科技 | Toothforge Materials | TOO | resources | company.sector.ls_bm.refining | 语义行业：精炼（refining） |
| ls_ds | 蓝芯科技系统 | Bluecore Technologies | BLT | industry | company.sector.ls_ds.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_ds | 幸铺生活科技 | Luckmart Living | LUC | civil | company.sector.ls_ds.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_ds | 鬼火能源系统 | Ghostfire Energy | GHO | resources | company.sector.ls_ds.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_ds | 拾海打捞勤务 | Wrecktide Fleet Services | WRE | civil | company.sector.ls_ds.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_ds | 蓝菇食品 | Bluecap Foods | BLF | civil | company.sector.ls_ds.food_production | 语义行业：食品生产（food_production） |
| ls_ds | 拆舰重工集团 | Breakwake Heavy Industries | BHI | industry | company.sector.ls_ds.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_ds | 骨缝医疗器械 | Boneweld Medical | BOM | medical_research | company.sector.ls_ds.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_ds | 颅岩矿业集团 | Skullrock Mining | SKU | resources | company.sector.ls_ds.mining | 语义行业：采矿（mining） |
| ls_ds | 拾钢材料再生 | Scrapsteel Materials | SCM | resources | company.sector.ls_ds.refining | 语义行业：精炼（refining） |
| ls_es | 疾星科技系统 | Rushstar Technologies | RUS | industry | company.sector.ls_es.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_es | 喧市生活科技 | Loudmarket Living | LOU | civil | company.sector.ls_es.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_es | 竞燃能源系统 | Raceburn Energy | RAE | resources | company.sector.ls_es.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_es | 飙航舰队勤务 | Dashfleet Fleet Services | DAS | civil | company.sector.ls_es.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_es | 速穗食品 | Fastgrain Foods | FAS | civil | company.sector.ls_es.food_production | 语义行业：食品生产（food_production） |
| ls_es | 疾铸重工集团 | Rapidforge Heavy Industries | RAP | industry | company.sector.ls_es.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_es | 急护医疗中心 | Rushcare Health | RUH | medical_research | company.sector.ls_es.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_es | 灰轨矿业集团 | Ashtrail Mining | ASM | resources | company.sector.ls_es.mining | 语义行业：采矿（mining） |
| ls_es | 铬红材料工业 | Chromered Materials | CHR | resources | company.sector.ls_es.refining | 语义行业：精炼（refining） |
| ls_go | 战核科技系统 | Warcore Technologies | WAT | industry | company.sector.ls_go.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_go | 铁棚生活系统 | Ironhut Living | IRL | civil | company.sector.ls_go.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_go | 烈日能源公司 | Hellsun Energy | HEE | resources | company.sector.ls_go.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_go | 冲锋舰队勤务 | Ramfleet Fleet Services | RAM | civil | company.sector.ls_go.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_go | 战粮食品 | Wargrain Foods | WAF | civil | company.sector.ls_go.food_production | 语义行业：食品生产（food_production） |
| ls_go | 碎颚重工装备 | Jawbreak Heavy Industries | JHI | industry | company.sector.ls_go.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_go | 骨钉战地医疗 | Bonenail Medical | ONE | medical_research | company.sector.ls_go.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_go | 颚矿矿业集团 | Jawmine Mining | JAW | resources | company.sector.ls_go.mining | 语义行业：采矿（mining） |
| ls_go | 蛮钢材料工业 | Brutesteel Materials | BRU | resources | company.sector.ls_go.refining | 语义行业：精炼（refining） |

#### [Mayasuran Navy.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Mayasuran Navy.csv) · 玛雅苏兰海军

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| mayasura | 玛雅苏兰国民供应 | Mayasuran National Supply | MNC | civil | company.mayasura.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| mayasura | 玛雅苏兰资源开发 | Mayasuran Resource Development | MNR | resources | company.mayasura.resources_candidate | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| mayasura | 玛雅苏兰海军船坞 | Mayasuran Naval Yard | MNI | industry | company.mayasura.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| mayasura | 玛雅苏兰海军医院 | Mayasuran Naval Hospital | MNM | medical_research | company.mayasura.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| mayasura | 玛雅苏兰远洋开拓 | Mayasuran Oceanic Frontier | MNF | frontier | company.mayasura.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| mayasura | 蓝盾智能系统 | Blueshield Systems | BSY | industry | company.sector.mayasura.advanced_materials | 语义行业：先进材料（advanced_materials） |
| mayasura | 港居生活集团 | Harborline Living | ARB | civil | company.sector.mayasura.consumer_goods | 语义行业：消费品（consumer_goods） |
| mayasura | 潮汐动力 | Tidal Power | TIP | resources | company.sector.mayasura.energy_processing | 语义行业：能源加工（energy_processing） |
| mayasura | 澜航舰队勤务 | Wavefleet Operations | WAO | civil | company.sector.mayasura.fleet_services | 语义行业：舰队勤务（fleet_services） |
| mayasura | 海禾食品 | Tidegrain Foods | TIF | civil | company.sector.mayasura.food_production | 语义行业：食品生产（food_production） |
| mayasura | 海舰重工装备 | Seabound Heavy Industries | SEH | industry | company.sector.mayasura.heavy_industry | 语义行业：重工业（heavy_industry） |
| mayasura | 澄湾生命科学 | Clear Bay Medical | CBM | medical_research | company.sector.mayasura.medical_sciences | 语义行业：医药生科（medical_sciences） |
| mayasura | 澜脊矿业集团 | Wavecrest Mining | WAV | resources | company.sector.mayasura.mining | 语义行业：采矿（mining） |
| mayasura | 湾炉材料实验室 | Bayforge Materials | BAY | resources | company.sector.mayasura.refining | 语义行业：精炼（refining） |

#### [mayorate.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/mayorate.csv) · 市长领

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| mayorate | 自治领民生署 | Mayordom Provisions Directorate | MPD | civil | company.mayorate.mayordom_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| mayorate | 拓井采掘社 | Wellward Extraction Cooperative | WEC | resources | company.mayorate.wellward_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| mayorate | 市政机造工坊 | Civic Machine Works | CMW | industry | company.mayorate.civic_machine_works | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| mayorate | 机政医疗署 | Civic Health Directorate | CHD | medical_research | company.mayorate.civic_health | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| mayorate | 外域代行社 | Outland Mandate Agency | OMA | frontier | company.mayorate.outland_mandate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| mayorate | 自治系统科技 | Autonomic Systems | AUT | industry | company.sector.mayorate.advanced_materials | 语义行业：先进材料（advanced_materials） |
| mayorate | 城居生活服务 | Urbana Living Services | ULS | civil | company.sector.mayorate.consumer_goods | 语义行业：消费品（consumer_goods） |
| mayorate | 枢机动力 | Civicore Power | CIV | resources | company.sector.mayorate.energy_processing | 语义行业：能源加工（energy_processing） |
| mayorate | 外域航务 | Outland Marine | OUM | civil | company.sector.mayorate.fleet_services | 语义行业：舰队勤务（fleet_services） |
| mayorate | 安城食品 | Metrograin Foods | MET | civil | company.sector.mayorate.food_production | 语义行业：食品生产（food_production） |
| mayorate | 都会重工集团 | Metroforge Heavy Industries | MHI | industry | company.sector.mayorate.heavy_industry | 语义行业：重工业（heavy_industry） |
| mayorate | 公卫医疗中心 | Publicare Health | PUB | medical_research | company.sector.mayorate.medical_sciences | 语义行业：医药生科（medical_sciences） |
| mayorate | 井城矿业集团 | Wellcity Mining | WEM | resources | company.sector.mayorate.mining | 语义行业：采矿（mining） |
| mayorate | 机造材料研究所 | Machinformed Materials | MAC | resources | company.sector.mayorate.refining | 语义行业：精炼（refining） |

#### [mik.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/mik.csv) · 秘甘智库

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| mik | 橘园民生合作社 | Orangegrove Provisions Cooperative | OGP | civil | company.mik.orangegrove_provisions_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| mik | 秘甘材料集团 | Mikan Materials Group | MKM | resources | company.mik.mikan_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| mik | 智园工业集团 | Mikan Industrial Group | CGT | industry | company.mik.cognition_research_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| mik | 知源生医集团 | Cognition Biomedical | ACU | medical_research | company.mik.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| mik | 秘甘新业研究 | Mikan Ventures | ACV | frontier | company.mik.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| mik | 神经科技系统 | Neurofield Technologies | NEU | industry | company.sector.mik.advanced_materials | 语义行业：先进材料（advanced_materials） |
| mik | 甘居生活科技 | Mellow Living | MEL | civil | company.sector.mik.consumer_goods | 语义行业：消费品（consumer_goods） |
| mik | 光合能源 | Photosyn Energy | HOT | resources | company.sector.mik.energy_processing | 语义行业：能源加工（energy_processing） |
| mik | 果航舰队勤务 | Orbitgrove Fleet Services | OFS | civil | company.sector.mik.fleet_services | 语义行业：舰队勤务（fleet_services） |
| mik | 橘田食品 | Orangefield Foods | ORA | civil | company.sector.mik.food_production | 语义行业：食品生产（food_production） |
| mik | 智园重工集团 | Cognition Heavy Industries | COG | industry | company.sector.mik.heavy_industry | 语义行业：重工业（heavy_industry） |
| mik | 甘泉生命科学 | Nectarwell Biosciences | NEB | medical_research | company.sector.mik.medical_sciences | 语义行业：医药生科（medical_sciences） |
| mik | 橙岩矿业集团 | Orangerock Mining | OMI | resources | company.sector.mik.mining | 语义行业：采矿（mining） |
| mik | 蜜晶材料实验室 | Nectarcrystal Materials | NEC | resources | company.sector.mik.refining | 语义行业：精炼（refining） |

#### [misaier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/misaier.csv) · 迷赛尔科技

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| misaier | 迷赛尔民用工坊 | Civilian Works Cooperative | CWC | civil | company.misaier.civilian_works_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| misaier | 幻配材料集团 | Assembly Materials Group | AMG | resources | company.misaier.assembly_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| misaier | 幻理系统集团 | Mirage Logic Group | MLG | industry | company.misaier.mirage_logic_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| misaier | 幻合生医集团 | Mirage Biomedical | ACZ | medical_research | company.misaier.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| misaier | 迷赛尔新业系统 | Misaier Ventures | ADA | frontier | company.misaier.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| misaier | 迷赛尔系统科技 | Misaier Systems | MIS | industry | company.sector.misaier.advanced_materials | 语义行业：先进材料（advanced_materials） |
| misaier | 谜居生活科技 | Vapor Living | VAP | civil | company.sector.misaier.consumer_goods | 语义行业：消费品（consumer_goods） |
| misaier | 幻能动力 | Phantasm Energy | HAN | resources | company.sector.misaier.energy_processing | 语义行业：能源加工（energy_processing） |
| misaier | 隐航舰队勤务 | Veilroute Services | VES | civil | company.sector.misaier.fleet_services | 语义行业：舰队勤务（fleet_services） |
| misaier | 幻田食品 | Miragefield Foods | MIF | civil | company.sector.misaier.food_production | 语义行业：食品生产（food_production） |
| misaier | 幻理重工装备 | Logicforge Heavy Industries | LOG | industry | company.sector.misaier.heavy_industry | 语义行业：重工业（heavy_industry） |
| misaier | 幻合生命科学 | Mirage Health Sciences | MSH | medical_research | company.sector.misaier.medical_sciences | 语义行业：医药生科（medical_sciences） |
| misaier | 模组矿业集团 | Modulith Mining | MOD | resources | company.sector.misaier.mining | 语义行业：采矿（mining） |
| misaier | 格配材料实验室 | Assemblix Materials | AMA | resources | company.sector.misaier.refining | 语义行业：精炼（refining） |

#### [MPS.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/MPS.csv) · 天船三星海物流

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| MirfakParcelService | 航光消费合作社 | Waylight Consumer Cooperative | WLC | civil | company.mirfakparcelservice.waylight_consumer_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| MirfakParcelService | 蓝金工业服务集团 | Bluegold Industrial Services | BIS | resources | company.mirfakparcelservice.bluegold_industrial_services | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| MirfakParcelService | 航途工业系统 | Wayline Industrial Systems | ACW | industry | company.mirfakparcelservice.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| MirfakParcelService | 航线医疗合作社 | Routeline Medical | ACX | medical_research | company.mirfakparcelservice.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| MirfakParcelService | 航途新业集团 | Wayline Ventures | ACY | frontier | company.mirfakparcelservice.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| MirfakParcelService | 路由系统 | Routemesh Systems | ROS | industry | company.sector.mirfakparcelservice.advanced_materials | 语义行业：先进材料（advanced_materials） |
| MirfakParcelService | 包裹生活科技 | Parcel Living | PAR | civil | company.sector.mirfakparcelservice.consumer_goods | 语义行业：消费品（consumer_goods） |
| MirfakParcelService | 航标能源系统 | Waymark Energy | WEN | resources | company.sector.mirfakparcelservice.energy_processing | 语义行业：能源加工（energy_processing） |
| MirfakParcelService | 航途舰队勤务 | Wayline Fleet Services | WFL | civil | company.sector.mirfakparcelservice.fleet_services | 语义行业：舰队勤务（fleet_services） |
| MirfakParcelService | 驿路农食 | Routelane Agrifoods | ROU | civil | company.sector.mirfakparcelservice.food_production | 语义行业：食品生产（food_production） |
| MirfakParcelService | 舱运重工装备 | Freightworks Heavy Industries | FRH | industry | company.sector.mirfakparcelservice.heavy_industry | 语义行业：重工业（heavy_industry） |
| MirfakParcelService | 随船医疗中心 | Shipcare Medical | SME | medical_research | company.sector.mirfakparcelservice.medical_sciences | 语义行业：医药生科（medical_sciences） |
| MirfakParcelService | 星舱矿业 | Starhold Mining | STM | resources | company.sector.mirfakparcelservice.mining | 语义行业：采矿（mining） |
| MirfakParcelService | 蓝钢材料科技 | Blueforged Materials | BMA | resources | company.sector.mirfakparcelservice.refining | 语义行业：精炼（refining） |

#### [Nightcross.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Nightcross.csv) · 夜十字军械

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| nightcross | 夜垣民生合作社 | Nightwall Provisions Cooperative | NWP | civil | company.nightcross.nightwall_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| nightcross | 铸夜材料行 | Forgenight Materials House | FMH | resources | company.nightcross.forgenight_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| nightcross | 渡鸦军械工坊 | Ravenmark Ordnance Works | ROW | industry | company.nightcross.ravenmark_ordnance | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| nightcross | 夜巡野战医团 | Nightwatch Field Medical Corps | NFM | medical_research | company.nightcross.nightwatch_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| nightcross | 星痕新业公司 | Starscar Ventures | SCV | frontier | company.nightcross.starscar_ventures | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| nightcross | 夜巡智能系统 | Nightwatch Systems | NIS | industry | company.sector.nightcross.advanced_materials | 语义行业：先进材料（advanced_materials） |
| nightcross | 暮居生活集团 | Duskrest Living | DUL | civil | company.sector.nightcross.consumer_goods | 语义行业：消费品（consumer_goods） |
| nightcross | 夜核能源系统 | Nightcore Energy | NIE | resources | company.sector.nightcross.energy_processing | 语义行业：能源加工（energy_processing） |
| nightcross | 星哨舰队勤务 | Starwatch Fleet Services | STF | civil | company.sector.nightcross.fleet_services | 语义行业：舰队勤务（fleet_services） |
| nightcross | 夜麦食品 | Nightgrain Foods | NFO | civil | company.sector.nightcross.food_production | 语义行业：食品生产（food_production） |
| nightcross | 鸦锻重工集团 | Ravenforge Heavy Industries | RAH | industry | company.sector.nightcross.heavy_industry | 语义行业：重工业（heavy_industry） |
| nightcross | 暗羽医疗中心 | Darkwing Medical | DAM | medical_research | company.sector.nightcross.medical_sciences | 语义行业：医药生科（medical_sciences） |
| nightcross | 夜鸦矿业集团 | Nightraven Mining | NIM | resources | company.sector.nightcross.mining | 语义行业：采矿（mining） |
| nightcross | 星痕材料实验室 | Starscar Materials | SMA | resources | company.sector.nightcross.refining | 语义行业：精炼（refining） |

#### [nomads.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/nomads.csv) · 游牧民族

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| nomads | 迁徙灶社 | Caravan Hearth Society | CHS | civil | company.nomads.caravan_hearth | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| nomads | 浮牧采集社 | Driftherd Gathering Cooperative | DGC | resources | company.nomads.driftherd_gathering | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| nomads | 船舱工匠会 | Hullwake Artisans' Guild | HAG | industry | company.nomads.hullwake_artisans | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| nomads | 旅途医务舱 | Wayfarer Medical Bay | WMB | medical_research | company.nomads.wayfarer_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| nomads | 无岸探索公司 | Shoreless Exploration Company | SEC | frontier | company.nomads.shoreless_exploration | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| nomads | 星舟科技系统 | Starbarge Technologies | STE | industry | company.sector.nomads.advanced_materials | 语义行业：先进材料（advanced_materials） |
| nomads | 迁徙生活集团 | Drift Living | DRL | civil | company.sector.nomads.consumer_goods | 语义行业：消费品（consumer_goods） |
| nomads | 长路动力 | Longroad Power | LON | resources | company.sector.nomads.energy_processing | 语义行业：能源加工（energy_processing） |
| nomads | 无岸舰队勤务 | Shoreless Fleet Operations | SOF | civil | company.sector.nomads.fleet_services | 语义行业：舰队勤务（fleet_services） |
| nomads | 篷车食品 | Wagonwheat Foods | WAG | civil | company.sector.nomads.food_production | 语义行业：食品生产（food_production） |
| nomads | 舷焊重工装备 | Hullweld Heavy Industries | HUH | industry | company.sector.nomads.heavy_industry | 语义行业：重工业（heavy_industry） |
| nomads | 旅途医疗站 | Waycare Clinic | WAC | medical_research | company.sector.nomads.medical_sciences | 语义行业：医药生科（medical_sciences） |
| nomads | 浮牧矿业 | Driftgrazing Mining | DRM | resources | company.sector.nomads.mining | 语义行业：采矿（mining） |
| nomads | 舱壁材料实验室 | Hullwall Materials | HUM | resources | company.sector.nomads.refining | 语义行业：精炼（refining） |

#### [ORK.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ORK.csv) · 布塔赫联盟

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| orks | 岩灶民生合作社 | Rockhearth Provisions | ADB | civil | company.orks.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| orks | 岩垒工业联合体 | Rokworks Union | RKW | resources | company.orks.rokworks_union | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| orks | 岩脊工业集团 | Rokridge Industries | RKI | industry | company.orks.rokridge_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| orks | 岩脉医疗队 | Rockline Medical | ADC | medical_research | company.orks.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| orks | 布塔赫新业联合体 | Bultach Ventures | ADD | frontier | company.orks.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| orks | 布塔科技 | Bultach Technologies | BUL | industry | company.sector.orks.advanced_materials | 语义行业：先进材料（advanced_materials） |
| orks | 粗麦生活系统 | Roughgrain Living | ROL | civil | company.sector.orks.consumer_goods | 语义行业：消费品（consumer_goods） |
| orks | 地火能源 | Underfire Energy | UND | resources | company.sector.orks.energy_processing | 语义行业：能源加工（energy_processing） |
| orks | 岩群舰队勤务 | Rockflotilla Services | SER | civil | company.sector.orks.fleet_services | 语义行业：舰队勤务（fleet_services） |
| orks | 岩灶食品 | Rockhearth Foods | ROF | civil | company.sector.orks.food_production | 语义行业：食品生产（food_production） |
| orks | 岩脊重工集团 | Rokridge Heavy Industries | ROH | industry | company.sector.orks.heavy_industry | 语义行业：重工业（heavy_industry） |
| orks | 碎石医疗所 | Rubble Medical | RUB | medical_research | company.sector.orks.medical_sciences | 语义行业：医药生科（medical_sciences） |
| orks | 岩垒矿业集团 | Rokworks Mining | ROK | resources | company.sector.orks.mining | 语义行业：采矿（mining） |
| orks | 熔岩材料工业 | Lavacast Materials | LAV | resources | company.sector.orks.refining | 语义行业：精炼（refining） |

#### [Polaris_Prime.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Polaris_Prime.csv) · 北极星之首（Polaris Prime）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| plsp | 静线民生集团 | Hushline Provisions Group | HLP | civil | company.plsp.hushline_provisions_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| plsp | 极星材料集团 | Guiding Star Materials Group | GSM | resources | company.plsp.guiding_star_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| plsp | 寒矢系统集团 | Cryovector Systems | CVS | industry | company.plsp.cryovector_systems | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| plsp | 寒区生医中心 | Coldfield Biomedical | ADE | medical_research | company.plsp.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| plsp | 北极新业系统 | Polaris Ventures | ADF | frontier | company.plsp.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| plsp | 霜轨智能系统 | Frostrail Technologies | FRT | industry | company.sector.plsp.advanced_materials | 语义行业：先进材料（advanced_materials） |
| plsp | 寒居生活科技 | Frosthome Living | FRL | civil | company.sector.plsp.consumer_goods | 语义行业：消费品（consumer_goods） |
| plsp | 冰核能源系统 | Cryocore Energy | CRE | resources | company.sector.plsp.energy_processing | 语义行业：能源加工（energy_processing） |
| plsp | 北境舰队勤务 | Norward Fleet Services | NOF | civil | company.sector.plsp.fleet_services | 语义行业：舰队勤务（fleet_services） |
| plsp | 静雪食品 | Hushsnow Foods | HUF | civil | company.sector.plsp.food_production | 语义行业：食品生产（food_production） |
| plsp | 寒矢重工装备 | Cryovector Heavy Industries | CRH | industry | company.sector.plsp.heavy_industry | 语义行业：重工业（heavy_industry） |
| plsp | 冻土医疗中心 | Permafield Medical | PEM | medical_research | company.sector.plsp.medical_sciences | 语义行业：医药生科（medical_sciences） |
| plsp | 极星矿业集团 | Guiding Star Mining | GUI | resources | company.sector.plsp.mining | 语义行业：采矿（mining） |
| plsp | 冷锻材料 | Coldforge Materials | CMA | resources | company.sector.plsp.refining | 语义行业：精炼（refining） |

#### [Red_stripe.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Red_stripe.csv) · 红条骑士团

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| red_stripe | 真知消费集团 | Verity Consumer Group | VER | civil | company.red_stripe.verity_consumer_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| red_stripe | 誓约能源集团 | Vow Energy Group | VEG | resources | company.red_stripe.vow_energy_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| red_stripe | 圣约工业集团 | Testament Industrial Group | TIG | industry | company.red_stripe.testament_industrial_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| red_stripe | 红条圣约军医 | Testament Medical Systems | RSM | medical_research | company.red_stripe.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| red_stripe | 红条信条新业 | Creed Ventures Group | RSF | frontier | company.red_stripe.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| red_stripe_vower | 归曙民生合作社 | Dawnreturn Provisions Cooperative | DPC | civil | company.red_stripe_vower.vowbound_provisions_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| red_stripe_vower | 赤砾采掘工会 | Redgravel Extraction Union | REU | resources | company.red_stripe_vower.vowbound_resources_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| red_stripe_vower | 断桅船台 | Brokenmast Slipways | BMS | industry | company.red_stripe_vower.vowbound_industrial_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| red_stripe_vower | 苦修野战医团 | Ascetic Field Medical Corps | AFC | medical_research | company.red_stripe_vower.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| red_stripe_vower | 破誓控股 | Oathbreak Holdings | OBH | frontier | company.red_stripe_vower.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| red_stripe | 真理科技系统 | Veritas Technologies | VET | industry | company.sector.red_stripe.advanced_materials | 语义行业：先进材料（advanced_materials） |
| red_stripe | 诚居生活服务 | Creedhome Living | CRL | civil | company.sector.red_stripe.consumer_goods | 语义行业：消费品（consumer_goods） |
| red_stripe | 誓焰能源 | Vowflame Energy | VOE | resources | company.sector.red_stripe.energy_processing | 语义行业：能源加工（energy_processing） |
| red_stripe | 红誓舰队勤务 | Redvow Fleet Services | RFL | civil | company.sector.red_stripe.fleet_services | 语义行业：舰队勤务（fleet_services） |
| red_stripe | 穗信食品 | Grainfaith Foods | FOO | civil | company.sector.red_stripe.food_production | 语义行业：食品生产（food_production） |
| red_stripe | 约盾重工装备 | Pactshield Heavy Industries | PAH | industry | company.sector.red_stripe.heavy_industry | 语义行业：重工业（heavy_industry） |
| red_stripe | 怜悯医疗中心 | Mercyside Medical | MEM | medical_research | company.sector.red_stripe.medical_sciences | 语义行业：医药生科（medical_sciences） |
| red_stripe | 誓岩矿业集团 | Vowrock Mining | VOM | resources | company.sector.red_stripe.mining | 语义行业：采矿（mining） |
| red_stripe | 圣卷材料 | Scrollsteel Materials | CRO | resources | company.sector.red_stripe.refining | 语义行业：精炼（refining） |
| red_stripe_vower | 苦修科技系统 | Ascetic Technologies | ASC | industry | company.sector.red_stripe_vower.advanced_materials | 语义行业：先进材料（advanced_materials） |
| red_stripe_vower | 归庭生活科技 | Reclaim Living | RLI | civil | company.sector.red_stripe_vower.consumer_goods | 语义行业：消费品（consumer_goods） |
| red_stripe_vower | 余烬动力 | Ashen Power | APO | resources | company.sector.red_stripe_vower.energy_processing | 语义行业：能源加工（energy_processing） |
| red_stripe_vower | 誓砧舰队勤务 | Oathforge Fleet Services | OAT | civil | company.sector.red_stripe_vower.fleet_services | 语义行业：舰队勤务（fleet_services） |
| red_stripe_vower | 归曙农产 | Dawnreturn Agrifoods | DAA | civil | company.sector.red_stripe_vower.food_production | 语义行业：食品生产（food_production） |
| red_stripe_vower | 折桅重工装备 | Brokenkeel Heavy Industries | BRH | industry | company.sector.red_stripe_vower.heavy_industry | 语义行业：重工业（heavy_industry） |
| red_stripe_vower | 赎罪医疗院 | Penance Medical | PME | medical_research | company.sector.red_stripe_vower.medical_sciences | 语义行业：医药生科（medical_sciences） |
| red_stripe_vower | 砾誓矿业集团 | Gravelvow Mining | GRM | resources | company.sector.red_stripe_vower.mining | 语义行业：采矿（mining） |
| red_stripe_vower | 断梁材料实验室 | Brokenbeam Materials | BRO | resources | company.sector.red_stripe_vower.refining | 语义行业：精炼（refining） |

#### [roider.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/roider.csv) · 星岩工会

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| roider | 岩笛民生合作社 | Rockpiper Provisions Cooperative | RKP | civil | company.roider.rockpiper_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| roider | 碎岩采掘公社 | Orebreaker Mining Commune | OBR | resources | company.roider.orebreaker_mining | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| roider | 科罗文拆船工坊 | Korovin Breakers Works | KBW | industry | company.roider.korovin_breakers | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| roider | 矿工医护合作社 | Minerwell Medical Cooperative | MWC | medical_research | company.roider.minerwell_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| roider | 深岩拓殖社 | Deepstone Frontier Cooperative | DFC | frontier | company.roider.deepstone_frontier | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| roider | 岩芯科技系统 | Corestone Technologies | COT | industry | company.sector.roider.advanced_materials | 语义行业：先进材料（advanced_materials） |
| roider | 矿棚生活服务 | Pitrest Living | PIT | civil | company.sector.roider.consumer_goods | 语义行业：消费品（consumer_goods） |
| roider | 深井动力 | Deepwell Power | DEP | resources | company.sector.roider.energy_processing | 语义行业：能源加工（energy_processing） |
| roider | 小行星舰队勤务 | Beltrock Fleet Services | BFS | civil | company.sector.roider.fleet_services | 语义行业：舰队勤务（fleet_services） |
| roider | 岩笛食品 | Rockpiper Foods | RFO | civil | company.sector.roider.food_production | 语义行业：食品生产（food_production） |
| roider | 拆甲重工 | Platebreak Heavy Industries | PLA | industry | company.sector.roider.heavy_industry | 语义行业：重工业（heavy_industry） |
| roider | 矿灯医疗站 | Minerlight Clinic | MIC | medical_research | company.sector.roider.medical_sciences | 语义行业：医药生科（medical_sciences） |
| roider | 碎星矿业集团 | Orebreaker Mining | REB | resources | company.sector.roider.mining | 语义行业：采矿（mining） |
| roider | 熔砾材料研究所 | Meltgravel Materials | MMA | resources | company.sector.roider.refining | 语义行业：精炼（refining） |

#### [SCY.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SCY.csv) · 世界之树科研殖民地

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| SCY | 根庭民生合作社 | Rootcourt Provisions | ADG | civil | company.scy.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| SCY | 根线材料集团 | Rootline Materials Group | RLM | resources | company.scy.rootline_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| SCY | 根界轨道工坊 | Worldroot Orbital Works | WRC | industry | company.scy.worldroot_research_cooperative | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| SCY | 根界生医系统 | Worldroot Biomedical | ADH | medical_research | company.scy.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| SCY | 根界新业研究 | Worldroot Ventures | ADI | frontier | company.scy.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| SCY | 根网智能系统 | Rootgrid Systems | RSY | industry | company.sector.scy.advanced_materials | 语义行业：先进材料（advanced_materials） |
| SCY | 树居生活科技 | Treehome Living | TRL | civil | company.sector.scy.consumer_goods | 语义行业：消费品（consumer_goods） |
| SCY | 根能动力 | Rootcore Energy | ROE | resources | company.sector.scy.energy_processing | 语义行业：能源加工（energy_processing） |
| SCY | 枝航舰队勤务 | Branchfleet Services | BRS | civil | company.sector.scy.fleet_services | 语义行业：舰队勤务（fleet_services） |
| SCY | 根穗食品 | Rootgrain Foods | OOT | civil | company.sector.scy.food_production | 语义行业：食品生产（food_production） |
| SCY | 枝构重工集团 | Branchworks Heavy Industries | BRA | industry | company.sector.scy.heavy_industry | 语义行业：重工业（heavy_industry） |
| SCY | 森芯生命科学 | Forestcore Biosciences | FOB | medical_research | company.sector.scy.medical_sciences | 语义行业：医药生科（medical_sciences） |
| SCY | 根脉矿业集团 | Rootvein Mining | OTV | resources | company.sector.scy.mining | 语义行业：采矿（mining） |
| SCY | 年轮材料实验室 | Ringwood Materials | ING | resources | company.sector.scy.refining | 语义行业：精炼（refining） |

#### [SGB.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SGB.csv) · 链戍集团军

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| SGB | 戍链供应合作社 | Chainward Supply Cooperative | ADJ | civil | company.sgb.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| SGB | 链轨工业集团 | Chainrail Works | CRW | resources | company.sgb.chainrail_works | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| SGB | 链卫安保集团 | Chainward Security Group | CWG | industry | company.sgb.chainward_security_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| SGB | 链医勤务系统 | Chainmed Service Systems | ADK | medical_research | company.sgb.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| SGB | 链戍新业集团 | Shackles Ventures | ADL | frontier | company.sgb.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| SGB | 链网科技系统 | Chainmesh Technologies | CHT | industry | company.sector.sgb.advanced_materials | 语义行业：先进材料（advanced_materials） |
| SGB | 戍堡生活服务 | Bastionline Living | BAL | civil | company.sector.sgb.consumer_goods | 语义行业：消费品（consumer_goods） |
| SGB | 栅能动力 | Gridlock Power | GRI | resources | company.sector.sgb.energy_processing | 语义行业：能源加工（energy_processing） |
| SGB | 监航舰队勤务 | Watchchain Fleet Services | ATC | civil | company.sector.sgb.fleet_services | 语义行业：舰队勤务（fleet_services） |
| SGB | 锁穗食品 | Chainsheaf Foods | CHA | civil | company.sector.sgb.food_production | 语义行业：食品生产（food_production） |
| SGB | 枷铸重工装备 | Shackleforge Heavy Industries | IND | industry | company.sector.sgb.heavy_industry | 语义行业：重工业（heavy_industry） |
| SGB | 链甲医疗所 | Chainmed Clinic | CHC | medical_research | company.sector.sgb.medical_sciences | 语义行业：医药生科（medical_sciences） |
| SGB | 链轨矿业集团 | Chainrail Mining | CHM | resources | company.sector.sgb.mining | 语义行业：采矿（mining） |
| SGB | 锁钢材料实验室 | Locksteel Materials | LOC | resources | company.sector.sgb.refining | 语义行业：精炼（refining） |

#### [shadow_ships.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/shadow_ships.csv) · 暗影重建局（WISP版）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| shadow_industry | 影市消费合作社 | Mirage Market Cooperative | MMC | civil | company.shadow_industry.mirage_market_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| shadow_industry | 暗井材料集团 | Darkwell Materials Group | DMG | resources | company.shadow_industry.darkwell_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| shadow_industry | 影锻集团 | Umbra Forge Group | UMB | industry | company.shadow_industry.umbra_forge_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| shadow_industry | 帷护系统集团 | Veilcare Systems | VCS | medical_research | company.shadow_industry.veilcare_systems | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| shadow_industry | 影锻新业系统 | Umbra Ventures | ADM | frontier | company.shadow_industry.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| shadow_industry | 暗网科技系统 | Umbraweb Technologies | UMT | industry | company.sector.shadow_industry.advanced_materials | 语义行业：先进材料（advanced_materials） |
| shadow_industry | 暮市生活服务 | Gloammarket Living | GLL | civil | company.sector.shadow_industry.consumer_goods | 语义行业：消费品（consumer_goods） |
| shadow_industry | 影核能源 | Shadowcore Energy | HAD | resources | company.sector.shadow_industry.energy_processing | 语义行业：能源加工（energy_processing） |
| shadow_industry | 隐梭舰队勤务 | Shadowdart Fleet Services | SFL | civil | company.sector.shadow_industry.fleet_services | 语义行业：舰队勤务（fleet_services） |
| shadow_industry | 影禾食品 | Shadegrain Foods | SHF | civil | company.sector.shadow_industry.food_production | 语义行业：食品生产（food_production） |
| shadow_industry | 帷锻重工装备 | Veilforge Heavy Industries | VEH | industry | company.sector.shadow_industry.heavy_industry | 语义行业：重工业（heavy_industry） |
| shadow_industry | 帷护医疗中心 | Veilcare Medical | EIL | medical_research | company.sector.shadow_industry.medical_sciences | 语义行业：医药生科（medical_sciences） |
| shadow_industry | 暗井矿业集团 | Darkwell Mining | DMI | resources | company.sector.shadow_industry.mining | 语义行业：采矿（mining） |
| shadow_industry | 幽钢材料 | Umbrasteel Materials | UMM | resources | company.sector.shadow_industry.refining | 语义行业：精炼（refining） |

#### [sikr.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sikr.csv) · 圣艾瑞斯联邦

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| sikr_saniris | 双澜民生公社 | Twinwave Provisions Commune | TPC | civil | company.sikr.twinwave_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| sikr_saniris | 海渊采掘社 | Abyssal Extraction Cooperative | AEC | resources | company.sikr.abyssal_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| sikr_saniris | 潮城船坞 | Tidecity Shipyards | TCS | industry | company.sikr.tidecity_shipyards | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| sikr_saniris | 澜心生医研究所 | Tideheart Biomedical Institute | TBI | medical_research | company.sikr.tideheart_biomedical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| sikr_saniris | 深蓝拓殖署 | Deepblue Colonization Bureau | DCB | frontier | company.sikr.deepblue_colonization | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| sikr_saniris | 深澜科技系统 | Deepwave Technologies | DTE | industry | company.sector.sikr_saniris.advanced_materials | 语义行业：先进材料（advanced_materials） |
| sikr_saniris | 海居生活集团 | Seacrest Living | SEL | civil | company.sector.sikr_saniris.consumer_goods | 语义行业：消费品（consumer_goods） |
| sikr_saniris | 潮核动力 | Tidecore Power | TPO | resources | company.sector.sikr_saniris.energy_processing | 语义行业：能源加工（energy_processing） |
| sikr_saniris | 港潮舰队勤务 | Harbortide Fleet Services | HFS | civil | company.sector.sikr_saniris.fleet_services | 语义行业：舰队勤务（fleet_services） |
| sikr_saniris | 双潮食品 | Twinwave Foods | TWI | civil | company.sector.sikr_saniris.food_production | 语义行业：食品生产（food_production） |
| sikr_saniris | 澜城重工装备 | Tideforge Heavy Industries | TIH | industry | company.sector.sikr_saniris.heavy_industry | 语义行业：重工业（heavy_industry） |
| sikr_saniris | 澜愈生命科学 | Tideheal Biosciences | TIB | medical_research | company.sector.sikr_saniris.medical_sciences | 语义行业：医药生科（medical_sciences） |
| sikr_saniris | 渊脉矿业集团 | Abyssalvein Mining | AMI | resources | company.sector.sikr_saniris.mining | 语义行业：采矿（mining） |
| sikr_saniris | 渊钢材料实验室 | Deepsteel Materials | DEM | resources | company.sector.sikr_saniris.refining | 语义行业：精炼（refining） |

#### [Silence_K1eer4y.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Silence_K1eer4y.csv) · 人类联合帝国

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Imperium_of_Man | 诺维斯民生集团 | Novus Provision Group | NPG | civil | company.imperium_of_man.novus_provision_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| Imperium_of_Man | 钯金材料集团 | Palladium Materials Group | PMG | resources | company.imperium_of_man.palladium_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| Imperium_of_Man | 维拉工业集团 | Veyra Industrial Group | VEI | industry | company.imperium_of_man.veyra_industrial_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| Imperium_of_Man | 以太系统集团 | Aetheric Systems Group | ASG | medical_research | company.imperium_of_man.aetheric_systems_group | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| Imperium_of_Man | 人类帝国诺维斯 | Novus Ventures Group | AAN | frontier | company.imperium_of_man.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| Imperium_of_Man | 机魂科技 | Machinspirit Technologies | MTE | industry | company.sector.imperium_of_man.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Imperium_of_Man | 帝舍生活服务 | Regia Living | EGI | civil | company.sector.imperium_of_man.consumer_goods | 语义行业：消费品（consumer_goods） |
| Imperium_of_Man | 神烛能源 | Votive Energy | VOT | resources | company.sector.imperium_of_man.energy_processing | 语义行业：能源加工（energy_processing） |
| Imperium_of_Man | 星诏舰队勤务 | Starwrit Fleet Services | TAR | civil | company.sector.imperium_of_man.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Imperium_of_Man | 诺仓食品 | Novgranary Foods | OVG | civil | company.sector.imperium_of_man.food_production | 语义行业：食品生产（food_production） |
| Imperium_of_Man | 铁权重工装备集团 | Ironsee Heavy Industries | IRH | industry | company.sector.imperium_of_man.heavy_industry | 语义行业：重工业（heavy_industry） |
| Imperium_of_Man | 圣愈医疗科技 | Sanctcare Medical | CTC | medical_research | company.sector.imperium_of_man.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Imperium_of_Man | 赤钯矿业集团 | Redpall Mining | EDP | resources | company.sector.imperium_of_man.mining | 语义行业：采矿（mining） |
| Imperium_of_Man | 圣钢材料实验室 | Sanctsteel Materials | NCT | resources | company.sector.imperium_of_man.refining | 语义行业：精炼（refining） |

#### [stardustventures.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/stardustventures.csv) · 星尘风险投资公司（星尘冒险船包）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| stardust_ventures | 彗路民生合作社 | Cometrail Provisions Cooperative | CPC | civil | company.stardustventures.cometrail_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| stardust_ventures | 星屑回收社 | Starduster Recovery Cooperative | SRC | resources | company.stardustventures.starduster_recovery | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| stardust_ventures | 远航船坞 | Longvoyage Shipyards | LVS | industry | company.stardustventures.longvoyage_shipyards | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| stardust_ventures | 深航生医研究所 | Deepcruise Bioscience Institute | DBI | medical_research | company.stardustventures.deepcruise_bioscience | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| stardust_ventures | 风眼开拓公司 | Stormeye Ventures | SEV | frontier | company.stardustventures.stormeye_ventures | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| stardust_ventures | 星图科技系统 | Starchart Systems | STS | industry | company.sector.stardust_ventures.advanced_materials | 语义行业：先进材料（advanced_materials） |
| stardust_ventures | 航梦生活科技 | Dreamwake Living | DRE | civil | company.sector.stardust_ventures.consumer_goods | 语义行业：消费品（consumer_goods） |
| stardust_ventures | 风眼动力 | Stormeye Power | STO | resources | company.sector.stardust_ventures.energy_processing | 语义行业：能源加工（energy_processing） |
| stardust_ventures | 深空舰队勤务 | Deepspace Fleet Services | DEF | civil | company.sector.stardust_ventures.fleet_services | 语义行业：舰队勤务（fleet_services） |
| stardust_ventures | 彗穗食品 | Cometsheaf Foods | CFO | civil | company.sector.stardust_ventures.food_production | 语义行业：食品生产（food_production） |
| stardust_ventures | 远航重工集团 | Longvoyage Heavy Industries | LOH | industry | company.sector.stardust_ventures.heavy_industry | 语义行业：重工业（heavy_industry） |
| stardust_ventures | 彗医生命科学 | Cometmed Biosciences | COB | medical_research | company.sector.stardust_ventures.medical_sciences | 语义行业：医药生科（medical_sciences） |
| stardust_ventures | 星屑矿业集团 | Starduster Mining | ARD | resources | company.sector.stardust_ventures.mining | 语义行业：采矿（mining） |
| stardust_ventures | 流星材料研究所 | Meteoric Materials | ETE | resources | company.sector.stardust_ventures.refining | 语义行业：精炼（refining） |

#### [Sylphon_RnD.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Sylphon_RnD.csv) · 希尔芬研究所

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| sylphon | 风铃消费集团 | Windbell Consumer Group | WCG | civil | company.sylphon.windbell_consumer_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| sylphon | 流风材料集团 | Sylph Materials Group | SGM | resources | company.sylphon.sylph_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| sylphon | 风轨工业集团 | Sylph Rail Industries | SYR | industry | company.sylphon.sylphon_research_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| sylphon | 风栖生医系统 | Sylph Biomedical | ADN | medical_research | company.sylphon.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| sylphon | 希尔芬新业研究 | Sylphon Ventures | ADO | frontier | company.sylphon.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| sylphon | 风铃科技系统 | Windbell Technologies | WIT | industry | company.sector.sylphon.advanced_materials | 语义行业：先进材料（advanced_materials） |
| sylphon | 铃居生活科技 | Bellhome Living | BEL | civil | company.sector.sylphon.consumer_goods | 语义行业：消费品（consumer_goods） |
| sylphon | 风轨动力 | Windrail Power | WIP | resources | company.sector.sylphon.energy_processing | 语义行业：能源加工（energy_processing） |
| sylphon | 轻风舰队勤务 | Zephyrfleet Services | ZEP | civil | company.sector.sylphon.fleet_services | 语义行业：舰队勤务（fleet_services） |
| sylphon | 风麦食品 | Windgrain Foods | WIF | civil | company.sector.sylphon.food_production | 语义行业：食品生产（food_production） |
| sylphon | 气动重工装备 | Aeroforge Heavy Industries | AER | industry | company.sector.sylphon.heavy_industry | 语义行业：重工业（heavy_industry） |
| sylphon | 清息医疗中心 | Calmbreath Medical | ALM | medical_research | company.sector.sylphon.medical_sciences | 语义行业：医药生科（medical_sciences） |
| sylphon | 气流矿业集团 | Aircurrent Mining | AIR | resources | company.sector.sylphon.mining | 语义行业：采矿（mining） |
| sylphon | 风晶材料实验室 | Galecrystal Materials | GAL | resources | company.sector.sylphon.refining | 语义行业：精炼（refining） |

#### [TouchOfVanilla_vri.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/TouchOfVanilla_vri.csv) · 沃兰缇亚归复局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| vri | 复疆民生公社 | Revoldia Provisions Commune | RVP | civil | company.vri.revoldia_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| vri | 返土采掘联合体 | Reclaimsoil Extraction Combine | RSE | resources | company.vri.reclaimsoil_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| vri | 再铸船工社 | Recast Shipwrights Cooperative | VRS | industry | company.vri.recast_shipwrights | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| vri | 回春生医研究所 | Renewal Bioscience Institute | RBS | medical_research | company.vri.renewal_bioscience | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| vri | 旧疆开拓署 | Oldreach Frontier Authority | OFA | frontier | company.vri.oldreach_frontier | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| vri | 回春科技 | Renewal Technologies | RTR | industry | company.sector.vri.advanced_materials | 语义行业：先进材料（advanced_materials） |
| vri | 返居生活服务 | Reclaimhome Living | ECL | civil | company.sector.vri.consumer_goods | 语义行业：消费品（consumer_goods） |
| vri | 旧壤动力 | Oldsoil Power | OLP | resources | company.sector.vri.energy_processing | 语义行业：能源加工（energy_processing） |
| vri | 旧疆舰队勤务 | Oldreach Fleet Operations | OOF | civil | company.sector.vri.fleet_services | 语义行业：舰队勤务（fleet_services） |
| vri | 复疆食品 | Revoldia Foods | REV | civil | company.sector.vri.food_production | 语义行业：食品生产（food_production） |
| vri | 重铸重工装备 | Reforge Heavy Industries | RHE | industry | company.sector.vri.heavy_industry | 语义行业：重工业（heavy_industry） |
| vri | 新生医疗院 | Newbirth Medical | NEM | medical_research | company.sector.vri.medical_sciences | 语义行业：医药生科（medical_sciences） |
| vri | 返土矿业集团 | Reclaimsoil Mining | CLA | resources | company.sector.vri.mining | 语义行业：采矿（mining） |
| vri | 复铸材料实验室 | Refound Materials | EFO | resources | company.sector.vri.refining | 语义行业：精炼（refining） |

#### [TTSC.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/TTSC.csv) · 速子特勤局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| TTSC | 密线民生合作社 | Cipherline Provisions Cooperative | CLP | civil | company.ttsc.cipherline_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| TTSC | 暗流采办联合社 | Underflow Procurement Union | UPU | resources | company.ttsc.underflow_procurement | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| TTSC | 特勤船坞 | Specialworks Slipways | SWS | industry | company.ttsc.specialworks_slipways | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| TTSC | 缄默生医所 | Silentwatch Biomedical Institute | SBI | medical_research | company.ttsc.silentwatch_biomedical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| TTSC | 无痕新业公司 | Traceless Ventures | TRV | frontier | company.ttsc.traceless_ventures | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| TTSC | 无声科技系统 | Traceless Technologies | TRA | industry | company.sector.ttsc.advanced_materials | 语义行业：先进材料（advanced_materials） |
| TTSC | 隐市生活服务 | Cryptomarket Living | RYP | civil | company.sector.ttsc.consumer_goods | 语义行业：消费品（consumer_goods） |
| TTSC | 默能动力 | Silentflow Power | SIP | resources | company.sector.ttsc.energy_processing | 语义行业：能源加工（energy_processing） |
| TTSC | 潜航舰队勤务 | Silentrun Fleet Services | SIF | civil | company.sector.ttsc.fleet_services | 语义行业：舰队勤务（fleet_services） |
| TTSC | 密穗食品 | Ciphersheaf Foods | CIP | civil | company.sector.ttsc.food_production | 语义行业：食品生产（food_production） |
| TTSC | 特勤重工装备 | Specialworks Heavy Industries | SPE | industry | company.sector.ttsc.heavy_industry | 语义行业：重工业（heavy_industry） |
| TTSC | 缄默医疗中心 | Silentwatch Medical | ILE | medical_research | company.sector.ttsc.medical_sciences | 语义行业：医药生科（medical_sciences） |
| TTSC | 暗流矿业集团 | Underflow Mining | UNM | resources | company.sector.ttsc.mining | 语义行业：采矿（mining） |
| TTSC | 密钢材料 | Ciphersteel Materials | IPH | resources | company.sector.ttsc.refining | 语义行业：精炼（refining） |

#### [XhanEmpire.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/XhanEmpire.csv) · 锡罕帝国

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| unitedpamed | 丰收盟约信托 | Harvest Accord Trust | HAT | civil | company.unitedpamed.harvest_accord_trust | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| unitedpamed | 协和材料集团 | Concord Materials Group | CNM | resources | company.unitedpamed.concord_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| unitedpamed | 协和防务系统 | Concordia Defense Systems | CDY | industry | company.unitedpamed.concordia_defense_systems | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| unitedpamed | 帕梅德高端医疗 | Pamed Elite Medical | ADX | medical_research | company.unitedpamed.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| unitedpamed | 共同体新业信托 | Pamed Ventures Trust | ADY | frontier | company.unitedpamed.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| xhanempire | 教义民生集团 | Doctrine Provisions Group | DPV | civil | company.xhanempire.doctrine_provisions_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| xhanempire | 锡罕动力集团 | Xhan Power Group | XPG | resources | company.xhanempire.xhan_power_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| xhanempire | 主权锻造集团 | Sovereign Forge Group | SFG | industry | company.xhanempire.sovereign_forge_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| xhanempire | 国教医疗系统 | Xhan State Medical | ADZ | medical_research | company.xhanempire.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| xhanempire | 主权新业集团 | Xhan Ventures | AEA | frontier | company.xhanempire.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| unitedpamed | 联研智能系统 | United Research Systems | URS | industry | company.sector.unitedpamed.advanced_materials | 语义行业：先进材料（advanced_materials） |
| unitedpamed | 协居生活服务 | Accord Living | ALI | civil | company.sector.unitedpamed.consumer_goods | 语义行业：消费品（consumer_goods） |
| unitedpamed | 共荣能源系统 | Sharedglory Energy | ARE | resources | company.sector.unitedpamed.energy_processing | 语义行业：能源加工（energy_processing） |
| unitedpamed | 帕梅舰队勤务 | Pamed Fleet Operations | PAM | civil | company.sector.unitedpamed.fleet_services | 语义行业：舰队勤务（fleet_services） |
| unitedpamed | 收获农产 | Harvest Accord Agrifoods | HAA | civil | company.sector.unitedpamed.food_production | 语义行业：食品生产（food_production） |
| unitedpamed | 高塔重工装备 | Towerworks Heavy Industries | TOH | industry | company.sector.unitedpamed.heavy_industry | 语义行业：重工业（heavy_industry） |
| unitedpamed | 共同生命科学 | Commons Health Sciences | CSH | medical_research | company.sector.unitedpamed.medical_sciences | 语义行业：医药生科（medical_sciences） |
| unitedpamed | 协和矿业集团 | Concord Mining | CMI | resources | company.sector.unitedpamed.mining | 语义行业：采矿（mining） |
| unitedpamed | 协晶材料实验室 | Concordia Materials | ONC | resources | company.sector.unitedpamed.refining | 语义行业：精炼（refining） |
| xhanempire | 国教科技系统 | Doctrinal Systems | DOS | industry | company.sector.xhanempire.advanced_materials | 语义行业：先进材料（advanced_materials） |
| xhanempire | 教居生活服务 | Dogma Living | DOG | civil | company.sector.xhanempire.consumer_goods | 语义行业：消费品（consumer_goods） |
| xhanempire | 锡能动力 | Xhangrid Energy | XHE | resources | company.sector.xhanempire.energy_processing | 语义行业：能源加工（energy_processing） |
| xhanempire | 律令舰队勤务 | Statutefleet Services | SSE | civil | company.sector.xhanempire.fleet_services | 语义行业：舰队勤务（fleet_services） |
| xhanempire | 教义农产 | Doctrine Agrifoods | DOA | civil | company.sector.xhanempire.food_production | 语义行业：食品生产（food_production） |
| xhanempire | 钧权重工装备 | Glaive Heavy Industries | GLH | industry | company.sector.xhanempire.heavy_industry | 语义行业：重工业（heavy_industry） |
| xhanempire | 教廷医疗院 | Ecclesia Medical | ECM | medical_research | company.sector.xhanempire.medical_sciences | 语义行业：医药生科（medical_sciences） |
| xhanempire | 锡罕矿业集团 | Xhan Mining | XHA | resources | company.sector.xhanempire.mining | 语义行业：采矿（mining） |
| xhanempire | 主权材料 | Sovereign Materials | SOV | resources | company.sector.xhanempire.refining | 语义行业：精炼（refining） |


## 4. 修改或新增名称适配

1. 只修改现有显示名时，优先使用游戏内 LunaLib 的 `company.displayNameOverridesZh/En`（按 `CompanyId=显示名`）或 `companyNames.player*`（仅五个玩家默认公司）；不改 CSV 和稳定身份。
2. 新增内置回退公司时，在 `sector_bourse/mod/sector_bourse/data/config/sector_bourse/company_catalog.d/` 添加或修改对应 CSV；若该文件需要随本模组固定清单发布，还要把文件名登记到 [`CompanyCatalogSettings.java`](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/CompanyCatalogSettings.java) 的 `BUILTIN_CATALOG_FILE_NAMES`。
3. 新增第三方 Mod 分片时，放到该 Mod 自己的 `data/config/sector_bourse/company_catalog.d/<ModId>.csv`，无需改动本模组代码；加载器会按规范 `SourceModId` 和唯一规范化键匹配。
4. 字段规则、10 列顺序和 Mod ID 匹配细则见 [公司目录与第三方 Mod 扩展](modding-extension.md)。
