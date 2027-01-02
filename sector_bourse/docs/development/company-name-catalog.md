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
| hegemony | 参议科技系统 | Senatech Systems | SES | industry | company.sector.hegemony.advanced_materials | 语义行业：先进材料（advanced_materials） |
| hegemony | 堡居消费科技 | Citadel Consumer Tech | CTC | civil | company.sector.hegemony.consumer_goods | 语义行业：消费品（consumer_goods） |
| hegemony | 炉心能源集团 | Hearthcore Energy Group | HEG | resources | company.sector.hegemony.energy_processing | 语义行业：能源加工（energy_processing） |
| hegemony | 军团星际航务 | Legion Interstellar Marine | LIM | civil | company.sector.hegemony.fleet_services | 语义行业：舰队勤务（fleet_services） |
| hegemony | 丰廷食品集团 | Harvestcourt Foods Group | HGR | civil | company.sector.hegemony.food_production | 语义行业：食品生产（food_production） |
| hegemony | 军械重工集团 | Armsmith Heavy Industries | ARM | industry | company.sector.hegemony.heavy_industry | 语义行业：重工业（heavy_industry） |
| hegemony | 凯旋生物医药 | Triumph Biopharma | TRB | medical_research | company.sector.hegemony.medical_sciences | 语义行业：医药生科（medical_sciences） |
| hegemony | 铁律资源集团 | Ironrule Resources Group | IGR | resources | company.sector.hegemony.mining | 语义行业：采矿（mining） |
| hegemony | 铜冠材料工业 | Coppercrest Materials | OPP | resources | company.sector.hegemony.refining | 语义行业：精炼（refining） |
| independent | 星网科技系统 | Starweb Systems | SSY | industry | company.sector.independent.advanced_materials | 语义行业：先进材料（advanced_materials） |
| independent | 乡集消费集团 | Townmarket Consumer Group | TGC | civil | company.sector.independent.consumer_goods | 语义行业：消费品（consumer_goods） |
| independent | 明火能源系统 | Openflame Energy Systems | OES | resources | company.sector.independent.energy_processing | 语义行业：能源加工（energy_processing） |
| independent | 路航星际物流 | Routehand Interstellar Logistics | ROI | civil | company.sector.independent.fleet_services | 语义行业：舰队勤务（fleet_services） |
| independent | 自由圃农产集团 | Freeplot Agrifoods Group | EEP | civil | company.sector.independent.food_production | 语义行业：食品生产（food_production） |
| independent | 轨道重工集团 | Railforge Heavy Industries | AIL | industry | company.sector.independent.heavy_industry | 语义行业：重工业（heavy_industry） |
| independent | 巡诊生物医疗 | Circuitmed Biomedical | CIR | medical_research | company.sector.independent.medical_sciences | 语义行业：医药生科（medical_sciences） |
| independent | 边矿资源集团 | Bordermine Resources Group | BGR | resources | company.sector.independent.mining | 语义行业：采矿（mining） |
| independent | 炉栈材料工业 | Forgestack Materials | ORG | resources | company.sector.independent.refining | 语义行业：精炼（refining） |
| luddic_church | 静修工业系统 | Cloister Industrial Systems | CIS | industry | company.sector.luddic_church.advanced_materials | 语义行业：先进材料（advanced_materials） |
| luddic_church | 济民生活集团 | Mercy Living Group | MGL | civil | company.sector.luddic_church.consumer_goods | 语义行业：消费品（consumer_goods） |
| luddic_church | 烛火能源集团 | Candleflame Energy Group | CAN | resources | company.sector.luddic_church.energy_processing | 语义行业：能源加工（energy_processing） |
| luddic_church | 朝圣星际航务 | Pilgrimage Interstellar Marine | PIM | civil | company.sector.luddic_church.fleet_services | 语义行业：舰队勤务（fleet_services） |
| luddic_church | 天佑农产集团 | Providence Agrifoods Group | PAG | civil | company.sector.luddic_church.food_production | 语义行业：食品生产（food_production） |
| luddic_church | 圣工机械集团 | Sanctworks Machinery Group | CTW | industry | company.sector.luddic_church.heavy_industry | 语义行业：重工业（heavy_industry） |
| luddic_church | 慈爱生物医疗 | Merciful Biomed | MEB | medical_research | company.sector.luddic_church.medical_sciences | 语义行业：医药生科（medical_sciences） |
| luddic_church | 尘誓资源集团 | Dustvow Resources Group | DUG | resources | company.sector.luddic_church.mining | 语义行业：采矿（mining） |
| luddic_church | 戒律材料工业 | Precept Materials | PRE | resources | company.sector.luddic_church.refining | 语义行业：精炼（refining） |
| persean_league | 议盟科技系统 | Counciltech Systems | SYS | industry | company.sector.persean_league.advanced_materials | 语义行业：先进材料（advanced_materials） |
| persean_league | 港盟消费集团 | Leagueport Consumer Group | LEA | civil | company.sector.persean_league.consumer_goods | 语义行业：消费品（consumer_goods） |
| persean_league | 日衡能源集团 | Solbalance Energy Group | SOL | resources | company.sector.persean_league.energy_processing | 语义行业：能源加工（energy_processing） |
| persean_league | 群港星际物流 | Portleague Interstellar Logistics | POI | civil | company.sector.persean_league.fleet_services | 语义行业：舰队勤务（fleet_services） |
| persean_league | 德墨农产集团 | Demeter Agrifoods Group | DEA | civil | company.sector.persean_league.food_production | 语义行业：食品生产（food_production） |
| persean_league | 盟舰工业系统 | Leagueyard Industrial Systems | LEI | industry | company.sector.persean_league.heavy_industry | 语义行业：重工业（heavy_industry） |
| persean_league | 盟医生物医药 | Leaguemed Biopharma | LEB | medical_research | company.sector.persean_league.medical_sciences | 语义行业：医药生科（medical_sciences） |
| persean_league | 经纬资源集团 | Meridian Resources Group | MEG | resources | company.sector.persean_league.mining | 语义行业：采矿（mining） |
| persean_league | 星衡材料工业 | Stellbalance Materials | TEL | resources | company.sector.persean_league.refining | 语义行业：精炼（refining） |
| sindrian_diktat | 统制科技系统 | Dirigent Systems | DIR | industry | company.sector.sindrian_diktat.advanced_materials | 语义行业：先进材料（advanced_materials） |
| sindrian_diktat | 领民生活集团 | Citizen Living Group | CGL | civil | company.sector.sindrian_diktat.consumer_goods | 语义行业：消费品（consumer_goods） |
| sindrian_diktat | 烈令能源集团 | Flameorder Energy Group | FGE | resources | company.sector.sindrian_diktat.energy_processing | 语义行业：能源加工（energy_processing） |
| sindrian_diktat | 征调星际航务 | Levyfleet Interstellar Marine | LEV | civil | company.sector.sindrian_diktat.fleet_services | 语义行业：舰队勤务（fleet_services） |
| sindrian_diktat | 粮律食品集团 | Rationrule Foods Group | RAT | civil | company.sector.sindrian_diktat.food_production | 语义行业：食品生产（food_production） |
| sindrian_diktat | 龙辕工业系统 | Drakemarch Industrial Systems | DIS | industry | company.sector.sindrian_diktat.heavy_industry | 语义行业：重工业（heavy_industry） |
| sindrian_diktat | 军政生物医药 | Stateforce Biopharma | ATE | medical_research | company.sector.sindrian_diktat.medical_sciences | 语义行业：医药生科（medical_sciences） |
| sindrian_diktat | 红漠资源集团 | Reddune Resources Group | RRE | resources | company.sector.sindrian_diktat.mining | 语义行业：采矿（mining） |
| sindrian_diktat | 国策材料工业 | Statecraft Materials | TAT | resources | company.sector.sindrian_diktat.refining | 语义行业：精炼（refining） |
| tritachyon | 量子系统科技 | Quantis Systems | QUS | industry | company.sector.tritachyon.advanced_materials | 语义行业：先进材料（advanced_materials） |
| tritachyon | 夜曲消费科技 | Nocturne Consumer Tech | NTC | civil | company.sector.tritachyon.consumer_goods | 语义行业：消费品（consumer_goods） |
| tritachyon | 隧穿能源集团 | Tunnel Energy Group | TUG | resources | company.sector.tritachyon.energy_processing | 语义行业：能源加工（energy_processing） |
| tritachyon | 三态星际物流 | Tristate Interstellar Logistics | TIN | civil | company.sector.tritachyon.fleet_services | 语义行业：舰队勤务（fleet_services） |
| tritachyon | 公理农食集团 | Axiom Agrifoods Group | AXI | civil | company.sector.tritachyon.food_production | 语义行业：食品生产（food_production） |
| tritachyon | 远洋重工集团 | Pelagic Heavy Industries | PEL | industry | company.sector.tritachyon.heavy_industry | 语义行业：重工业（heavy_industry） |
| tritachyon | 双螺旋生物医药 | Genespire Biopharma | GEN | medical_research | company.sector.tritachyon.medical_sciences | 语义行业：医药生科（medical_sciences） |
| tritachyon | 速子资源集团 | Tachyon Resources Group | TGR | resources | company.sector.tritachyon.mining | 语义行业：采矿（mining） |
| tritachyon | 矢量材料工业 | Vector Materials | VMA | resources | company.sector.tritachyon.refining | 语义行业：精炼（refining） |

### 3.2 玩家势力默认公司：`sector_bourse.csv`

文件：[`sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv)（`SourceModId=sector_bourse`）。所属 Mod：星区交易所（Sector Bourse）；所属势力：玩家（player）。共 14 条固定记录；旧五宽类行继续映射 `settings.json` 的五个 `companyNames.player*` 覆盖键，语义行业行使用各自固定名称。

| 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 | 设置覆盖键 |
|---|---|---|---|---|---|---|
| 澄明民生供给 | Clarion Provisions | PLR | civil | company.player.civil_default | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 | `companyNames.playerCivil` |
| 织流资源开发 | Weftstream Resources | FRC | resources | company.player.resources_default | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 | `companyNames.playerResources` |
| 构境精密重工 | Worldframe Heavy Industries | FCI | industry | company.player.industry_default | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 | `companyNames.playerIndustry` |
| 知微生命科学 | Acumen Life Sciences | PLM | medical_research | company.player.medical_research_default | 旧宽类回退：医药科研（medical_research）；对应医药生科 | `companyNames.playerMedicalResearch` |
| 映界深空探索 | Parallax Deep Exploration | PLF | frontier | company.player.frontier_default | 旧宽类回退：前沿（frontier）；属于未归类备用名称 | `companyNames.playerFrontier` |
| 织星智能系统 | Weftstar Intelligent Systems | WEF | industry | company.sector.player.advanced_materials | 语义行业：先进材料（advanced_materials） | — |
| 栖光消费科技 | Lumenrest Consumer Tech | LUM | civil | company.sector.player.consumer_goods | 语义行业：消费品（consumer_goods） | — |
| 弧界能源集团 | Arcbound Energy Group | ARC | resources | company.sector.player.energy_processing | 语义行业：能源加工（energy_processing） | — |
| 映界星际物流 | Parallax Interstellar Logistics | PAI | civil | company.sector.player.fleet_services | 语义行业：舰队勤务（fleet_services） | — |
| 晨穗农产集团 | Daybreak Agrifoods Group | DAG | civil | company.sector.player.food_production | 语义行业：食品生产（food_production） | — |
| 构境精密工业 | Worldframe Precision Industries | WPI | industry | company.sector.player.heavy_industry | 语义行业：重工业（heavy_industry） | — |
| 知微生物医药 | Acumen Biopharma | UME | medical_research | company.sector.player.medical_sciences | 语义行业：医药生科（medical_sciences） | — |
| 织岩资源集团 | Weftrock Resource Group | WRG | resources | company.sector.player.mining | 语义行业：采矿（mining） | — |
| 构元先进材料 | Framecore Advanced Materials | FRA | resources | company.sector.player.refining | 语义行业：精炼（refining） | — |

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
| adversary | 静默实验室 | Silent Systems Lab | SLS | industry | company.sector.adversary.advanced_materials | 语义行业：先进材料（advanced_materials） |
| adversary | 余温生活 | Afterglow Living | AFT | civil | company.sector.adversary.consumer_goods | 语义行业：消费品（consumer_goods） |
| adversary | 长夜能源 | Longnight Energy | LOE | resources | company.sector.adversary.energy_processing | 语义行业：能源加工（energy_processing） |
| adversary | 远垒航务 | Farhold Marine | FMA | civil | company.sector.adversary.fleet_services | 语义行业：舰队勤务（fleet_services） |
| adversary | 垒垣食品社 | Bastion Foods Cooperative | BAS | civil | company.sector.adversary.food_production | 语义行业：食品生产（food_production） |
| adversary | 逆锋工业 | Counterward Industries | CIN | industry | company.sector.adversary.heavy_industry | 语义行业：重工业（heavy_industry） |
| adversary | 净区诊所 | Cleanzone Clinic | CLE | medical_research | company.sector.adversary.medical_sciences | 语义行业：医药生科（medical_sciences） |
| adversary | 霜垣采掘 | Frostwall Extraction | FRE | resources | company.sector.adversary.mining | 语义行业：采矿（mining） |
| adversary | 灰垒材料 | Grayhold Materials | GRA | resources | company.sector.adversary.refining | 语义行业：精炼（refining） |

#### [apex_design.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/apex_design.csv) · Apex设计集团

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| apex_design | 工盟生活合作社 | Workercraft Living Cooperative | WKC | civil | company.apex_design.workercraft_living | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| apex_design | 锻脊材料社 | Forgeridge Materials Cooperative | FMS | resources | company.apex_design.forgeridge_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| apex_design | 群峰船工联合社 | Summit Shipwrights Union | SSU | industry | company.apex_design.summit_shipwrights | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| apex_design | 工坊战医协作组 | Workshop Medical Collective | WMC | medical_research | company.apex_design.workshop_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| apex_design | 共峰新业联合体 | Commonpeak Ventures | CPV | frontier | company.apex_design.commonpeak_ventures | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| apex_design | 棱镜实验室 | Prism Labs | PRI | industry | company.sector.apex_design.advanced_materials | 语义行业：先进材料（advanced_materials） |
| apex_design | 匠居生活 | Makerhab Living | MAK | civil | company.sector.apex_design.consumer_goods | 语义行业：消费品（consumer_goods） |
| apex_design | 聚能合作社 | Flux Cooperative | FLU | resources | company.sector.apex_design.energy_processing | 语义行业：能源加工（energy_processing） |
| apex_design | 共航勤务 | Fleetline Services | FLE | civil | company.sector.apex_design.fleet_services | 语义行业：舰队勤务（fleet_services） |
| apex_design | 沃合农社 | Agroform Growers | AGR | civil | company.sector.apex_design.food_production | 语义行业：食品生产（food_production） |
| apex_design | 群峰船工社 | Summit Shipwrights | SUM | industry | company.sector.apex_design.heavy_industry | 语义行业：重工业（heavy_industry） |
| apex_design | 善工医疗社 | Careform Medical | CAR | medical_research | company.sector.apex_design.medical_sciences | 语义行业：医药生科（medical_sciences） |
| apex_design | 岩匠矿业 | Rockform Mining | ROC | resources | company.sector.apex_design.mining | 语义行业：采矿（mining） |
| apex_design | 铸流材料社 | Foundryline Materials | FOU | resources | company.sector.apex_design.refining | 语义行业：精炼（refining） |

#### [ArcLightBureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ArcLightBureau.csv) · 弧光设计局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| TDB | 弧庭民生合作社 | Arcourt Provisions | ADP | civil | company.tdb.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| TDB | 弧光系统集团 | Arc Light Systems | ALS | resources | company.tdb.arc_light_systems | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| TDB | 弧束工业集团 | Arcbeam Industries | ABI | industry | company.tdb.arcbeam_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| TDB | 弧光生医系统 | Arclight Biomedical | ADQ | medical_research | company.tdb.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| TDB | 弧光新业设计 | Arc Light Ventures | ADR | frontier | company.tdb.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| TDB | 越界实验室 | Overbound Labs | OVE | industry | company.sector.tdb.advanced_materials | 语义行业：先进材料（advanced_materials） |
| TDB | 明昼实业 | Brightday Industries | BRI | civil | company.sector.tdb.consumer_goods | 语义行业：消费品（consumer_goods） |
| TDB | 日冕动力 | Corona Dynamics | DYN | resources | company.sector.tdb.energy_processing | 语义行业：能源加工（energy_processing） |
| TDB | 弧港航运 | Arkport Shipping | ARK | civil | company.sector.tdb.fleet_services | 语义行业：舰队勤务（fleet_services） |
| TDB | 丰野农产集团 | Harvestfield Agrifoods Group | HAR | civil | company.sector.tdb.food_production | 语义行业：食品生产（food_production） |
| TDB | 极昼工业集团 | Daybreak Industries Group | DGI | industry | company.sector.tdb.heavy_industry | 语义行业：重工业（heavy_industry） |
| TDB | 长明生物科技 | Everbright Biotech | EVE | medical_research | company.sector.tdb.medical_sciences | 语义行业：医药生科（medical_sciences） |
| TDB | 地平线勘探 | Horizon Exploration | HOE | resources | company.sector.tdb.mining | 语义行业：采矿（mining） |
| TDB | 熔炉材料工业 | Crucible Materials | CRU | resources | company.sector.tdb.refining | 语义行业：精炼（refining） |

#### [Avali_Mod_Core.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Avali_Mod_Core.csv) · AEF-阿瓦隆远征队

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| avali_explorer | 羽巢民生合作社 | Feathernest Provisions Cooperative | FNC | civil | company.avali_explorer.feathernest_provisions_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| avali_explorer | 绒潮资源合作社 | Downstream Resources Cooperative | WCL | resources | company.avali_explorer.wandering_current_logistics | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| avali_explorer | 天翼系统集团 | Aetherwing Systems Group | AWS | industry | company.avali_explorer.aetherwing_systems | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| avali_explorer | 暖羽研究合作社 | Warmplume Research Cooperative | AAU | medical_research | company.avali_explorer.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| avali_explorer | 远巢探索工业 | Farnest Explorations | AAV | frontier | company.avali_explorer.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| avali_explorer | 翎光系统科技 | Plumelight Systems | PLU | industry | company.sector.avali_explorer.advanced_materials | 语义行业：先进材料（advanced_materials） |
| avali_explorer | 云巢消费科技 | Cloudnest Consumer Tech | CLO | civil | company.sector.avali_explorer.consumer_goods | 语义行业：消费品（consumer_goods） |
| avali_explorer | 微光聚变能源 | Glimmer Fusion Energy | GFE | resources | company.sector.avali_explorer.energy_processing | 语义行业：能源加工（energy_processing） |
| avali_explorer | 迁鸟星际物流 | Wayflock Interstellar Logistics | WIL | civil | company.sector.avali_explorer.fleet_services | 语义行业：舰队勤务（fleet_services） |
| avali_explorer | 三羽毛食品集团 | Three Feathers Foods Group | TFG | civil | company.sector.avali_explorer.food_production | 语义行业：食品生产（food_production） |
| avali_explorer | 信风船舶工业集团 | Tradewind Shipbuilding Group | TSG | industry | company.sector.avali_explorer.heavy_industry | 语义行业：重工业（heavy_industry） |
| avali_explorer | 栖巢生物医疗 | Roost Biomed | ROO | medical_research | company.sector.avali_explorer.medical_sciences | 语义行业：医药生科（medical_sciences） |
| avali_explorer | 砾星资源集团 | Gravelstar Resources | GRR | resources | company.sector.avali_explorer.mining | 语义行业：采矿（mining） |
| avali_explorer | 琥珀先进材料 | Amber Advanced Materials | AMB | resources | company.sector.avali_explorer.refining | 语义行业：精炼（refining） |

#### [blackrock_driveyards.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/blackrock_driveyards.csv) · 黑石船坞

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| blackrock_driveyards | 苔庭民生集团 | Mossgard Provisions Group | MLC | civil | company.blackrock_driveyards.mossline_provisions_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| blackrock_driveyards | 玄岩材料集团 | Quarryline Materials Group | QLM | resources | company.blackrock_driveyards.quarryline_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| blackrock_driveyards | 黑曜锻造集团 | Obsidian Forge Group | OFG | industry | company.blackrock_driveyards.obsidian_forge_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| blackrock_driveyards | 玄石医疗系统 | Sable Medical Systems | SMS | medical_research | company.blackrock_driveyards.sable_medical_systems | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| blackrock_driveyards | 曜隙新业系统 | Obsidian Gap Ventures | AAW | frontier | company.blackrock_driveyards.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| blackrock_driveyards | 暗道实验室 | Darkrun Labs | DAR | industry | company.sector.blackrock_driveyards.advanced_materials | 语义行业：先进材料（advanced_materials） |
| blackrock_driveyards | 玄炉家居 | Hearthrock Home | HEA | civil | company.sector.blackrock_driveyards.consumer_goods | 语义行业：消费品（consumer_goods） |
| blackrock_driveyards | 熔核能源 | Forgecore Energy | FOR | resources | company.sector.blackrock_driveyards.energy_processing | 语义行业：能源加工（energy_processing） |
| blackrock_driveyards | 坞链航务 | Dockchain Marine | DOC | civil | company.sector.blackrock_driveyards.fleet_services | 语义行业：舰队勤务（fleet_services） |
| blackrock_driveyards | 苔庭农产 | Mossgard Farms | MOS | civil | company.sector.blackrock_driveyards.food_production | 语义行业：食品生产（food_production） |
| blackrock_driveyards | 黑曜船业 | Obsidian Shipworks | OBS | industry | company.sector.blackrock_driveyards.heavy_industry | 语义行业：重工业（heavy_industry） |
| blackrock_driveyards | 白房医院 | Whitebay Hospital | WHI | medical_research | company.sector.blackrock_driveyards.medical_sciences | 语义行业：医药生科（medical_sciences） |
| blackrock_driveyards | 砾脉矿业 | Shalegrid Mining | SHA | resources | company.sector.blackrock_driveyards.mining | 语义行业：采矿（mining） |
| blackrock_driveyards | 碳岩材料 | Carborock Materials | CAM | resources | company.sector.blackrock_driveyards.refining | 语义行业：精炼（refining） |

#### [BlueSeaFisher.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/BlueSeaFisher.csv) · 蓝海渔业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| BlueSeaFisher | 蓝流渔业合作社 | Blue Current Fisheries | BCF | civil | company.blueseafisher.blue_current_fisheries | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| BlueSeaFisher | 潮脉资源集团 | Tideline Resources Group | TEG | resources | company.blueseafisher.tidebound_energy_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| BlueSeaFisher | 礁铸重工集团 | Reefcast Heavy Industries | HHI | industry | company.blueseafisher.harborline_heavy_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| BlueSeaFisher | 深蓝生物系统 | Deepblue Biosystems | AAX | medical_research | company.blueseafisher.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| BlueSeaFisher | 海图新业公司 | Seachart Ventures | AAY | frontier | company.blueseafisher.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| BlueSeaFisher | 盐晶科技集团 | Halite Technologies | HTE | industry | company.sector.blueseafisher.advanced_materials | 语义行业：先进材料（advanced_materials） |
| BlueSeaFisher | 港湾消费集团 | Harbor Consumer Group | HAC | civil | company.sector.blueseafisher.consumer_goods | 语义行业：消费品（consumer_goods） |
| BlueSeaFisher | 洋流能源集团 | Current Energy Group | CUR | resources | company.sector.blueseafisher.energy_processing | 语义行业：能源加工（energy_processing） |
| BlueSeaFisher | 群岛星际航务 | Archipelago Interstellar Marine | AIM | civil | company.sector.blueseafisher.fleet_services | 语义行业：舰队勤务（fleet_services） |
| BlueSeaFisher | 蓝海渔业集团 | Blue Sea Fisheries Group | BSF | civil | company.sector.blueseafisher.food_production | 语义行业：食品生产（food_production） |
| BlueSeaFisher | 深蓝船舶工业集团 | Deepblue Shipbuilding Group | DSG | industry | company.sector.blueseafisher.heavy_industry | 语义行业：重工业（heavy_industry） |
| BlueSeaFisher | 潮汐生物医药 | Tidewater Biopharma | TID | medical_research | company.sector.blueseafisher.medical_sciences | 语义行业：医药生科（medical_sciences） |
| BlueSeaFisher | 礁床资源集团 | Shoalbed Resources Group | SHO | resources | company.sector.blueseafisher.mining | 语义行业：采矿（mining） |
| BlueSeaFisher | 蓝礁化学工业 | Bluereef Chemical Industries | BCI | resources | company.sector.blueseafisher.refining | 语义行业：精炼（refining） |

#### [CFT.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/CFT.csv) · 卡特贸易公司

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| CFT | 自由灶港商社 | Freehaven Hearth Traders | FHH | civil | company.cft.freehaven_hearth | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| CFT | 漂锚打捞行 | Driftanchor Salvage House | DAH | resources | company.cft.driftanchor_salvage | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| CFT | 烟湾船具工坊 | Smokebay Rigging Works | SRW | industry | company.cft.smokebay_rigging | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| CFT | 远舷医务所 | Farside Infirmary | FSI | medical_research | company.cft.farside_infirmary | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| CFT | 无旗贸易行 | Flagless Trading House | FTH | frontier | company.cft.flagless_trading | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| CFT | 舵轮精密系统 | Tiller Precision Systems | TPS | industry | company.sector.cft.advanced_materials | 语义行业：先进材料（advanced_materials） |
| CFT | 灯市消费品集团 | Lantern Market Consumer Group | LAN | civil | company.sector.cft.consumer_goods | 语义行业：消费品（consumer_goods） |
| CFT | 蓝焰能源集团 | Blueflame Energy Group | BLU | resources | company.sector.cft.energy_processing | 语义行业：能源加工（energy_processing） |
| CFT | 远港星际物流 | Outport Interstellar Logistics | OUT | civil | company.sector.cft.fleet_services | 语义行业：舰队勤务（fleet_services） |
| CFT | 炊烟食品集团 | Cooksmoke Foods Group | CGF | civil | company.sector.cft.food_production | 语义行业：食品生产（food_production） |
| CFT | 铁潮船舶工业 | Iron Tide Shipbuilding | ITS | industry | company.sector.cft.heavy_industry | 语义行业：重工业（heavy_industry） |
| CFT | 渡口医疗科技 | Crossing Medical Technologies | CMT | medical_research | company.sector.cft.medical_sciences | 语义行业：医药生科（medical_sciences） |
| CFT | 碎星循环资源集团 | Scrapstar Recovery Group | SRG | resources | company.sector.cft.mining | 语义行业：采矿（mining） |
| CFT | 烟湾材料工业 | Smokebay Materials | SMO | resources | company.sector.cft.refining | 语义行业：精炼（refining） |

#### [CjyToyBox.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/CjyToyBox.csv) · 星际小卖部

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| ctb_trader | 复萌民生公社 | Rebloom Provisions Commune | RPC | civil | company.ctb_trader.rebloom_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| ctb_trader | 灰烬回收社 | Cinderhaul Salvage Cooperative | CSC | resources | company.ctb_trader.cinderhaul_recovery | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| ctb_trader | 续生制造工坊 | Continuance Fabrication Works | CFW | industry | company.ctb_trader.continuance_fabrication | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| ctb_trader | 复生生物研究所 | Reviva Bioscience Institute | RBI | medical_research | company.ctb_trader.reviva_bioscience | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| ctb_trader | 余烬拓殖公司 | Emberrest Colonization Company | ECC | frontier | company.ctb_trader.emberrest_colonization | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| ctb_trader | 生元生物科技集团 | Biogenesis Biotech Group | BBG | industry | company.sector.ctb_trader.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ctb_trader | 恒春消费集团 | Everbloom Consumer Group | EGC | civil | company.sector.ctb_trader.consumer_goods | 语义行业：消费品（consumer_goods） |
| ctb_trader | 火种能源集团 | Seedfire Energy Group | SEE | resources | company.sector.ctb_trader.energy_processing | 语义行业：能源加工（energy_processing） |
| ctb_trader | 方舟星际物流 | Arkline Interstellar Logistics | ARI | civil | company.sector.ctb_trader.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ctb_trader | 新芽农业科技 | New Sprout Agritech | NSA | civil | company.sector.ctb_trader.food_production | 语义行业：食品生产（food_production） |
| ctb_trader | 常青重工集团 | Evergreen Heavy Industries | EHI | industry | company.sector.ctb_trader.heavy_industry | 语义行业：重工业（heavy_industry） |
| ctb_trader | 露芽生物医药 | Dewsprout Biopharma | DEW | medical_research | company.sector.ctb_trader.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ctb_trader | 灰壤资源集团 | Ashsoil Resources Group | ASR | resources | company.sector.ctb_trader.mining | 语义行业：采矿（mining） |
| ctb_trader | 环生材料科技 | Revive Materials Tech | RTM | resources | company.sector.ctb_trader.refining | 语义行业：精炼（refining） |

#### [Dia_TheBlueGlacier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Dia_TheBlueGlacier.csv) · 蓝冰河势力扩展

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| TheBlueGlacier | 霜线民生集团 | Frostline Provisions | PGI | civil | company.theblueglacier.paleglacier_industries | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| TheBlueGlacier | 霜库集团 | Rimevault Group | RVG | resources | company.theblueglacier.rimevault_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| TheBlueGlacier | 蓝冰重工系统 | Blue Glacier Heavy Systems | ADS | industry | company.theblueglacier.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| TheBlueGlacier | 霜芯生医集团 | Frostcore Biomedical | ADT | medical_research | company.theblueglacier.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| TheBlueGlacier | 蓝冰新业联合体 | Blue Glacier Ventures | ADU | frontier | company.theblueglacier.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| TheBlueGlacier | 晶原材料科技 | Crystalfield Materials | CRY | industry | company.sector.theblueglacier.advanced_materials | 语义行业：先进材料（advanced_materials） |
| TheBlueGlacier | 雪线消费科技 | Snowline Consumer Tech | STC | civil | company.sector.theblueglacier.consumer_goods | 语义行业：消费品（consumer_goods） |
| TheBlueGlacier | 冰原能源集团 | Icefield Energy Group | IGE | resources | company.sector.theblueglacier.energy_processing | 语义行业：能源加工（energy_processing） |
| TheBlueGlacier | 雪岭航务集团 | Snowridge Marine Group | SNO | civil | company.sector.theblueglacier.fleet_services | 语义行业：舰队勤务（fleet_services） |
| TheBlueGlacier | 极昼农业集团 | Polar Day Agricultural Group | PDA | civil | company.sector.theblueglacier.food_production | 语义行业：食品生产（food_production） |
| TheBlueGlacier | 冰川船舶工业 | Glacier Shipbuilding | GLA | industry | company.sector.theblueglacier.heavy_industry | 语义行业：重工业（heavy_industry） |
| TheBlueGlacier | 寒眠生物医疗 | Cryobed Biomed | BIO | medical_research | company.sector.theblueglacier.medical_sciences | 语义行业：医药生科（medical_sciences） |
| TheBlueGlacier | 冰下资源集团 | Underice Resources Group | UGR | resources | company.sector.theblueglacier.mining | 语义行业：采矿（mining） |
| TheBlueGlacier | 冻土材料工业 | Permafrost Materials | PER | resources | company.sector.theblueglacier.refining | 语义行业：精炼（refining） |

#### [diableavionics.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/diableavionics.csv) · 恶魔航电

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| diableavionics | 烬穗民生集团 | Emberspire Provisions Group | EFI | civil | company.diableavionics.emberfield_industries | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| diableavionics | 绯脉资源集团 | Crimsonvein Resources | SSG | resources | company.diableavionics.scarlet_survey_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| diableavionics | 赤翼航电集团 | Crimson Wing Avionics | CWA | industry | company.diableavionics.crimson_wing_avionics | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| diableavionics | 赤羽生医系统 | Crimsonplume Biomedical | ABB | medical_research | company.diableavionics.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| diableavionics | 赤翼新业系统 | Crimsonwing Ventures | ABC | frontier | company.diableavionics.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| diableavionics | 绯星航电 | Crimsonstar Avionics | CRA | industry | company.sector.diableavionics.advanced_materials | 语义行业：先进材料（advanced_materials） |
| diableavionics | 绯庭家居 | Scarlet Court Home | SCH | civil | company.sector.diableavionics.consumer_goods | 语义行业：消费品（consumer_goods） |
| diableavionics | 炽流能源 | Blazeflux Energy | BLA | resources | company.sector.diableavionics.energy_processing | 语义行业：能源加工（energy_processing） |
| diableavionics | 翔翼航务 | Soarwing Marine | SOA | civil | company.sector.diableavionics.fleet_services | 语义行业：舰队勤务（fleet_services） |
| diableavionics | 赤禾食品厂 | Redsheaf Foods | RED | civil | company.sector.diableavionics.food_production | 语义行业：食品生产（food_production） |
| diableavionics | 翼刃军工集团 | Wingblade Arms Group | WIN | industry | company.sector.diableavionics.heavy_industry | 语义行业：重工业（heavy_industry） |
| diableavionics | 隼卫医院 | Kestrelguard Hospital | KES | medical_research | company.sector.diableavionics.medical_sciences | 语义行业：医药生科（medical_sciences） |
| diableavionics | 赤脉矿业 | Redvein Mining | REM | resources | company.sector.diableavionics.mining | 语义行业：采矿（mining） |
| diableavionics | 绯钢材料厂 | Crimsonsteel Works | CRI | resources | company.sector.diableavionics.refining | 语义行业：精炼（refining） |

#### [domainReformed.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/domainReformed.csv) · 新人之领

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| DR | 旧庭民生社 | Oldcourt Provisioning Society | OPS | civil | company.dr.oldcourt_provisioning | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| DR | 复域材料所 | Reclaimant Materials Bureau | RCM | resources | company.dr.reclaimant_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| DR | 重序船工联合体 | Reorder Shipwrights Combine | RSC | industry | company.dr.reorder_shipwrights | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| DR | 旧纪野战医团 | Domainfield Medical Corps | DMC | medical_research | company.dr.domainfield_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| DR | 新序拓殖公司 | Neworder Frontier Company | NRF | frontier | company.dr.neworder_frontier | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| DR | 序网科技系统 | Orderweb Systems | ORD | industry | company.sector.dr.advanced_materials | 语义行业：先进材料（advanced_materials） |
| DR | 安庭实业集团 | Courtrest Industries | COU | civil | company.sector.dr.consumer_goods | 语义行业：消费品（consumer_goods） |
| DR | 新序能源集团 | Neworder Energy Group | NGE | resources | company.sector.dr.energy_processing | 语义行业：能源加工（energy_processing） |
| DR | 归航星际物流 | Returnline Interstellar Logistics | RET | civil | company.sector.dr.fleet_services | 语义行业：舰队勤务（fleet_services） |
| DR | 旧庭粮油集团 | Oldcourt Grain Group | OGG | civil | company.sector.dr.food_production | 语义行业：食品生产（food_production） |
| DR | 复轨重工集团 | Reline Heavy Industries | RHI | industry | company.sector.dr.heavy_industry | 语义行业：重工业（heavy_industry） |
| DR | 重愈生物医药 | Renewdomain Biopharma | REN | medical_research | company.sector.dr.medical_sciences | 语义行业：医药生科（medical_sciences） |
| DR | 复岩资源集团 | Reclaimrock Resources Group | RGR | resources | company.sector.dr.mining | 语义行业：采矿（mining） |
| DR | 重铸材料工业 | Recast Materials Industries | RMI | resources | company.sector.dr.refining | 语义行业：精炼（refining） |

#### [domhist.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/domhist.csv) · 人之领历史协会

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| domhist | 藏史民生社 | Historyward Provisions Society | HPS | civil | company.domhist.historyward_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| domhist | 旧库材料会 | Oldvault Materials Conservancy | OMC | resources | company.domhist.oldvault_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| domhist | 纪年修复工坊 | Annals Restoration Works | ARW | industry | company.domhist.annals_restoration | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| domhist | 忆庭生医所 | Mnemonic Biomedical Institute | MBI | medical_research | company.domhist.mnemonic_biomedical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| domhist | 遗篇探索基金 | Legacypage Exploration Fund | LEF | frontier | company.domhist.legacypage_exploration | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| domhist | 思库数据科技 | Mindvault Data Technologies | MDT | industry | company.sector.domhist.advanced_materials | 语义行业：先进材料（advanced_materials） |
| domhist | 故庭实业集团 | Eldercourt Industries | ELD | civil | company.sector.domhist.consumer_goods | 语义行业：消费品（consumer_goods） |
| domhist | 纪光能源集团 | Annalume Energy Group | AGE | resources | company.sector.domhist.energy_processing | 语义行业：能源加工（energy_processing） |
| domhist | 史航星际航务 | Chronicle Interstellar Marine | CIM | civil | company.sector.domhist.fleet_services | 语义行业：舰队勤务（fleet_services） |
| domhist | 史穗粮油集团 | Annalsheaf Grain Group | AGG | civil | company.sector.domhist.food_production | 语义行业：食品生产（food_production） |
| domhist | 铭工重工系统 | Inscribe Heavy Systems | IHS | industry | company.sector.domhist.heavy_industry | 语义行业：重工业（heavy_industry） |
| domhist | 静忆生命科学 | Quietmem Life Sciences | QLS | medical_research | company.sector.domhist.medical_sciences | 语义行业：医药生科（medical_sciences） |
| domhist | 库岩资源开发 | Vaultrock Resources | VAU | resources | company.sector.domhist.mining | 语义行业：采矿（mining） |
| domhist | 藏晶材料工业 | Vaultcrystal Materials | VAM | resources | company.sector.domhist.refining | 语义行业：精炼（refining） |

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
| ix_battlegroup | 零点先进材料 | Project Zero Advanced Materials | PZA | industry | company.sector.ix_battlegroup.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ix_battlegroup | 军需消费集团 | Garrison Consumer Group | GAG | civil | company.sector.ix_battlegroup.consumer_goods | 语义行业：消费品（consumer_goods） |
| ix_battlegroup | 曲率能源系统 | Curvature Energy Systems | CES | resources | company.sector.ix_battlegroup.energy_processing | 语义行业：能源加工（energy_processing） |
| ix_battlegroup | 前哨保障集团 | Outpost Support Group | OSG | civil | company.sector.ix_battlegroup.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ix_battlegroup | 远方粮油集团 | Farfront Grain Group | FGG | civil | company.sector.ix_battlegroup.food_production | 语义行业：食品生产（food_production） |
| ix_battlegroup | 佐里亚船舶重工 | Zorya Heavy Shipbuilding | ZSH | industry | company.sector.ix_battlegroup.heavy_industry | 语义行业：重工业（heavy_industry） |
| ix_battlegroup | 复苏生物医药 | Resurgent Biopharma | RES | medical_research | company.sector.ix_battlegroup.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ix_battlegroup | 深井资源集团 | Deepwell Resources Group | DER | resources | company.sector.ix_battlegroup.mining | 语义行业：采矿（mining） |
| ix_battlegroup | 星层材料工业 | Stratal Materials | STR | resources | company.sector.ix_battlegroup.refining | 语义行业：精炼（refining） |
| ix_trinity | 星壤材料科技 | Terraform Materials | TER | industry | company.sector.ix_trinity.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ix_trinity | 三谷消费集团 | Trivale Consumer Group | TRG | civil | company.sector.ix_trinity.consumer_goods | 语义行业：消费品（consumer_goods） |
| ix_trinity | 三环能源集团 | Triring Energy Group | TRE | resources | company.sector.ix_trinity.energy_processing | 语义行业：能源加工（energy_processing） |
| ix_trinity | 同盟星际物流 | Alliance Interstellar Logistics | ALL | civil | company.sector.ix_trinity.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ix_trinity | 达努农产集团 | Danu Agrifoods Group | DAN | civil | company.sector.ix_trinity.food_production | 语义行业：食品生产（food_production） |
| ix_trinity | 穹洲重工集团 | Orbitwell Industries Group | OGI | industry | company.sector.ix_trinity.heavy_industry | 语义行业：重工业（heavy_industry） |
| ix_trinity | 新土生物医药 | Newsoil Biopharma | NEW | medical_research | company.sector.ix_trinity.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ix_trinity | 环港资源集团 | Orbitport Resources Group | ORB | resources | company.sector.ix_trinity.mining | 语义行业：采矿（mining） |
| ix_trinity | 联谷化学工业 | United Valley Chemical | UVC | resources | company.sector.ix_trinity.refining | 语义行业：精炼（refining） |

#### [Eridani_Combine.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Eridani_Combine.csv) · 天苑四-行星联合实业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| EridaniCombine | 新曙民生集团 | Newdawn Provisions Group | NDP | civil | company.eridanicombine.newdawn_provisions_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| EridaniCombine | 岩脉联合材料 | Vein Combine Materials | HCG | resources | company.eridanicombine.helix_combine_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| EridaniCombine | 穹轨工业联合体 | Orbitweave Industries | ABD | industry | company.eridanicombine.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| EridaniCombine | 新原生物合作社 | Newfield Bioscience | ABE | medical_research | company.eridanicombine.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| EridaniCombine | 联合新业公司 | Combine Ventures | ABF | frontier | company.eridanicombine.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| EridaniCombine | 穹芯系统科技 | Orbitcore Systems | ORS | industry | company.sector.eridanicombine.advanced_materials | 语义行业：先进材料（advanced_materials） |
| EridaniCombine | 新域消费集团 | Newfront Consumer Group | NGC | civil | company.sector.eridanicombine.consumer_goods | 语义行业：消费品（consumer_goods） |
| EridaniCombine | 星环能源集团 | Ringline Energy Group | RIN | resources | company.sector.eridanicombine.energy_processing | 语义行业：能源加工（energy_processing） |
| EridaniCombine | 联合星际物流 | Combine Interstellar Logistics | CIL | civil | company.sector.eridanicombine.fleet_services | 语义行业：舰队勤务（fleet_services） |
| EridaniCombine | 原野农业集团 | Fieldwork Agriculture Group | FIE | civil | company.sector.eridanicombine.food_production | 语义行业：食品生产（food_production） |
| EridaniCombine | 穹垒船舶重工 | Orbitguard Heavy Shipbuilding | OSH | industry | company.sector.eridanicombine.heavy_industry | 语义行业：重工业（heavy_industry） |
| EridaniCombine | 新原医疗集团 | Newfield Medical Group | NGM | medical_research | company.sector.eridanicombine.medical_sciences | 语义行业：医药生科（medical_sciences） |
| EridaniCombine | 地核资源集团 | Coreline Resources Group | CGR | resources | company.sector.eridanicombine.mining | 语义行业：采矿（mining） |
| EridaniCombine | 先驱材料工业 | Pioneer Materials | PIO | resources | company.sector.eridanicombine.refining | 语义行业：精炼（refining） |

#### [FarsightDrive.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FarsightDrive.csv) · 远视驱动

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Farsight_Drive | 视界生活系统 | Horizon Living Systems | ABG | civil | company.farsight_drive.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| Farsight_Drive | 深矢量资源集团 | Deepvector Resources | DVI | resources | company.farsight_drive.deepvector_industries | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| Farsight_Drive | 远视系统集团 | Farsight Systems Group | FSY | industry | company.farsight_drive.farsight_systems_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| Farsight_Drive | 盲区生医集团 | Blindspot Biomedical | LVG | medical_research | company.farsight_drive.longview_medical_group | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| Farsight_Drive | 远视新业系统 | Farsight Ventures | ABH | frontier | company.farsight_drive.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| Farsight_Drive | 镜域系统科技 | Scopewell Systems | SCO | industry | company.sector.farsight_drive.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Farsight_Drive | 远望消费科技 | Farview Consumer Tech | FTC | civil | company.sector.farsight_drive.consumer_goods | 语义行业：消费品（consumer_goods） |
| Farsight_Drive | 聚像能源系统 | Focusline Energy Systems | FES | resources | company.sector.farsight_drive.energy_processing | 语义行业：能源加工（energy_processing） |
| Farsight_Drive | 航视星际航务 | Pilotview Interstellar Marine | PIL | civil | company.sector.farsight_drive.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Farsight_Drive | 视田农业集团 | Vistafield Agrifoods | VIS | civil | company.sector.farsight_drive.food_production | 语义行业：食品生产（food_production） |
| Farsight_Drive | 远目重工集团 | Longsight Heavy Industries | LHI | industry | company.sector.farsight_drive.heavy_industry | 语义行业：重工业（heavy_industry） |
| Farsight_Drive | 复明生物医药 | Relumen Biopharma | REB | medical_research | company.sector.farsight_drive.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Farsight_Drive | 矢脉资源集团 | Vectorline Resources | VEC | resources | company.sector.farsight_drive.mining | 语义行业：采矿（mining） |
| Farsight_Drive | 深析材料工业 | Deepscan Materials | DEE | resources | company.sector.farsight_drive.refining | 语义行业：精炼（refining） |

#### [fob.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/fob.csv) · 博尔肯基金会

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| fob | 丰藏民生信托 | Hoardwell Provisions Trust | QFI | civil | company.fob.quietfield_industries | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| fob | 寂海采掘信托 | Stillsea Extraction Trust | ABJ | resources | company.fob.resources_candidate | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| fob | 深档基金会 | Deep Archive Foundation | DAF | industry | company.fob.deep_archive_foundation | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| fob | 静库研究信托 | Quietvault Research Trust | ABK | medical_research | company.fob.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| fob | 深档新业信托 | Deep Archive Ventures | ABL | frontier | company.fob.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| fob | 深维科技集团 | Deepdimension Technologies Group | DGT | industry | company.sector.fob.advanced_materials | 语义行业：先进材料（advanced_materials） |
| fob | 静居消费科技 | Hushhabitat Consumer Tech | HTC | civil | company.sector.fob.consumer_goods | 语义行业：消费品（consumer_goods） |
| fob | 渊流能源集团 | Deepflow Energy Group | DGE | resources | company.sector.fob.energy_processing | 语义行业：能源加工（energy_processing） |
| fob | 封航星际物流 | Sealedpath Interstellar Logistics | SEI | civil | company.sector.fob.fleet_services | 语义行业：舰队勤务（fleet_services） |
| fob | 丰库食品集团 | Hoardvault Foods Group | HGF | civil | company.sector.fob.food_production | 语义行业：食品生产（food_production） |
| fob | 秘铸重工联合体 | Vaultforge Heavy Combine | VCH | industry | company.sector.fob.heavy_industry | 语义行业：重工业（heavy_industry） |
| fob | 玄库生物医药 | Cryptvault Biopharma | CBI | medical_research | company.sector.fob.medical_sciences | 语义行业：医药生科（medical_sciences） |
| fob | 寂海资源开发 | Stillsea Resources | STI | resources | company.sector.fob.mining | 语义行业：采矿（mining） |
| fob | 封晶先进材料 | Sealcrystal Advanced Materials | SAM | resources | company.sector.fob.refining | 语义行业：精炼（refining） |

#### [FSF_MilitaryCorporation.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FSF_MilitaryCorporation.csv) · FSF军事公司

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| aEP_FSF | 安序民生集团 | Orderline Provisions Group | PWG | civil | company.aep_fsf.pragmatic_works_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| aEP_FSF | 固材资源集团 | Frontier Materials Group | FTM | resources | company.aep_fsf.frontier_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| aEP_FSF | 战线安全集团 | Frontline Security Group | FSG | industry | company.aep_fsf.frontline_security_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| aEP_FSF | 实战医疗系统 | Fieldwise Medical Systems | AAS | medical_research | company.aep_fsf.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| aEP_FSF | 快线新业集团 | Fastline Ventures | AAT | frontier | company.aep_fsf.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| aEP_FSF | 先备科技系统 | Forearmed Systems | FOS | industry | company.sector.aep_fsf.advanced_materials | 语义行业：先进材料（advanced_materials） |
| aEP_FSF | 基石消费集团 | Cornerstone Consumer Group | CGC | civil | company.sector.aep_fsf.consumer_goods | 语义行业：消费品（consumer_goods） |
| aEP_FSF | 前哨能源集团 | Outpost Energy Group | OGE | resources | company.sector.aep_fsf.energy_processing | 语义行业：能源加工（energy_processing） |
| aEP_FSF | 护航星际航务 | Convoy Interstellar Marine | CON | civil | company.sector.aep_fsf.fleet_services | 语义行业：舰队勤务（fleet_services） |
| aEP_FSF | 速安食品集团 | FastSafe Foods Group | FAS | civil | company.sector.aep_fsf.food_production | 语义行业：食品生产（food_production） |
| aEP_FSF | 快线船舶工业 | Fastline Shipbuilding | FSH | industry | company.sector.aep_fsf.heavy_industry | 语义行业：重工业（heavy_industry） |
| aEP_FSF | 野战医疗科技 | Fieldwise Medical | FIM | medical_research | company.sector.aep_fsf.medical_sciences | 语义行业：医药生科（medical_sciences） |
| aEP_FSF | 盾岩资源集团 | Shieldrock Resources Group | SHI | resources | company.sector.aep_fsf.mining | 语义行业：采矿（mining） |
| aEP_FSF | 锻链材料工业 | Forgechain Materials | FOM | resources | company.sector.aep_fsf.refining | 语义行业：精炼（refining） |

#### [Goat_Aviation_Bureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Goat_Aviation_Bureau.csv) · 羊头航务局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Goat_Aviation_Bureau | 航角生活合作社 | Hornline Living Cooperative | ABM | civil | company.goat_aviation_bureau.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| Goat_Aviation_Bureau | 锚脊资源集团 | Anchorridge Resources | ABN | resources | company.goat_aviation_bureau.resources_candidate | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| Goat_Aviation_Bureau | 冠坞工业集团 | Crownyard Industries | CYI | industry | company.goat_aviation_bureau.crownyard_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| Goat_Aviation_Bureau | 高港医疗集团 | Highport Medical Group | HPM | medical_research | company.goat_aviation_bureau.highport_medical_group | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| Goat_Aviation_Bureau | 航务新业集团 | Bureau Ventures | ABO | frontier | company.goat_aviation_bureau.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| Goat_Aviation_Bureau | 航标科技系统 | Beaconray Systems | BEA | industry | company.sector.goat_aviation_bureau.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Goat_Aviation_Bureau | 航栈消费集团 | Dockrest Consumer Group | DCO | civil | company.sector.goat_aviation_bureau.consumer_goods | 语义行业：消费品（consumer_goods） |
| Goat_Aviation_Bureau | 塔台能源集团 | Towerwatch Energy Group | TOG | resources | company.sector.goat_aviation_bureau.energy_processing | 语义行业：能源加工（energy_processing） |
| Goat_Aviation_Bureau | 引航星际物流 | Pilotage Interstellar Logistics | PII | civil | company.sector.goat_aviation_bureau.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Goat_Aviation_Bureau | 角港食品集团 | Hornport Foods Group | HOR | civil | company.sector.goat_aviation_bureau.food_production | 语义行业：食品生产（food_production） |
| Goat_Aviation_Bureau | 坞铸船舶工业 | Yardforge Shipbuilding | YAR | industry | company.sector.goat_aviation_bureau.heavy_industry | 语义行业：重工业（heavy_industry） |
| Goat_Aviation_Bureau | 泊安生物医疗 | Portsafe Biomed | POR | medical_research | company.sector.goat_aviation_bureau.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Goat_Aviation_Bureau | 锚脊资源开发 | Anchorridge Resource Development | ARD | resources | company.sector.goat_aviation_bureau.mining | 语义行业：采矿（mining） |
| Goat_Aviation_Bureau | 港炉材料工业 | Harborcell Materials | HMA | resources | company.sector.goat_aviation_bureau.refining | 语义行业：精炼（refining） |

#### [HaloDynamicsShipIndustry.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HaloDynamicsShipIndustry.csv) · 光环动力舰船工业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| HSI | 暗幕消费集团 | Vanta Consumer Group | VCG | civil | company.hsi.vanta_consumer_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| HSI | 蜃景系统集团 | Mirage Systems Group | MSG | resources | company.hsi.mirage_systems_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| HSI | 光环动力工业集团 | Halo Dynamics Industrial Group | HDI | industry | company.hsi.halo_dynamics_industrial_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| HSI | 光环暗幕生医 | Vanta Biomedical Systems | AAQ | medical_research | company.hsi.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| HSI | 光环蜃景新业 | Mirage Ventures Group | AAR | frontier | company.hsi.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| HSI | 零域系统科技 | Nullfield Systems | NUL | industry | company.sector.hsi.advanced_materials | 语义行业：先进材料（advanced_materials） |
| HSI | 暮居消费科技 | Duskward Consumer Tech | DUS | civil | company.sector.hsi.consumer_goods | 语义行业：消费品（consumer_goods） |
| HSI | 光弧能源系统 | Halolume Energy Systems | HES | resources | company.sector.hsi.energy_processing | 语义行业：能源加工（energy_processing） |
| HSI | 瞬航星际物流 | Flashwake Interstellar Logistics | FIL | civil | company.sector.hsi.fleet_services | 语义行业：舰队勤务（fleet_services） |
| HSI | 霓穗食品集团 | Prismgrain Foods Group | PGF | civil | company.sector.hsi.food_production | 语义行业：食品生产（food_production） |
| HSI | 光环舰船重工 | Halo Dynamics Shipbuilding | HDS | industry | company.sector.hsi.heavy_industry | 语义行业：重工业（heavy_industry） |
| HSI | 帷光生物医药 | Veillight Biopharma | VBI | medical_research | company.sector.hsi.medical_sciences | 语义行业：医药生科（medical_sciences） |
| HSI | 蜃岩资源集团 | Shimmerrock Resources Group | SRE | resources | company.sector.hsi.mining | 语义行业：采矿（mining） |
| HSI | 镜砂材料工业 | Mirrorglass Materials | MIR | resources | company.sector.hsi.refining | 语义行业：精炼（refining） |

#### [Hdbyunm.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Hdbyunm.csv) · 威胁侵染

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| threat_qr | 围控生资合作社 | Containment Provisions Cooperative | NCP | civil | company.threat_qr.containment_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| threat_qr | 纳米熔炉联合体 | Nanoforge Collective | NFC | resources | company.threat_qr.nanoforge_collective | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| threat_qr | 红线围控系统 | Redline Containment Systems | RDL | industry | company.threat_qr.redline_containment_systems | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| threat_qr | 隔离生医系统 | Quarantine Biomedical | ADV | medical_research | company.threat_qr.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| threat_qr | 侵染新业围控 | Threat Containment Ventures | ADW | frontier | company.threat_qr.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| threat_qr | 控维科技系统 | Hazegrid Systems | HAZ | industry | company.sector.threat_qr.advanced_materials | 语义行业：先进材料（advanced_materials） |
| threat_qr | 隔居消费科技 | Containment Consumer Tech | CTE | civil | company.sector.threat_qr.consumer_goods | 语义行业：消费品（consumer_goods） |
| threat_qr | 封炉能源集团 | Sealforge Energy Group | SEA | resources | company.sector.threat_qr.energy_processing | 语义行业：能源加工（energy_processing） |
| threat_qr | 检疫星际航务 | Quarantine Interstellar Marine | QIM | civil | company.sector.threat_qr.fleet_services | 语义行业：舰队勤务（fleet_services） |
| threat_qr | 净域食品工业 | Cleanzone Food Industries | CLF | civil | company.sector.threat_qr.food_production | 语义行业：食品生产（food_production） |
| threat_qr | 红线重工集团 | Redline Heavy Industries | RHE | industry | company.sector.threat_qr.heavy_industry | 语义行业：重工业（heavy_industry） |
| threat_qr | 净界生物医药 | Clearbound Biopharma | CLB | medical_research | company.sector.threat_qr.medical_sciences | 语义行业：医药生科（medical_sciences） |
| threat_qr | 熔炉群资源集团 | Forgeswarm Resources Group | FGR | resources | company.sector.threat_qr.mining | 语义行业：采矿（mining） |
| threat_qr | 纳晶材料工业 | Nanocryst Materials | NAN | resources | company.sector.threat_qr.refining | 语义行业：精炼（refining） |

#### [HMI_brighton.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI_brighton.csv) · 布莱顿联邦

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| brighton | 归途商贸合作社 | Refuge Exchange Cooperative | REC | civil | company.brighton.refuge_exchange_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| brighton | 灯塔工业集团 | Beacon Industrial Group | BIG | resources | company.brighton.beacon_industrial_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| brighton | 安港防务系统 | Haven Gate Defense Systems | HGD | industry | company.brighton.haven_gate_defense_systems | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| brighton | 庇护医疗合作社 | Haven Medical Cooperative | AAZ | medical_research | company.brighton.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| brighton | 新岸开发公司 | Newshore Development | ABA | frontier | company.brighton.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| brighton | 岸防科技系统 | Shoreguard Systems | SHS | industry | company.sector.brighton.advanced_materials | 语义行业：先进材料（advanced_materials） |
| brighton | 安舍消费集团 | Hearthrest Consumer Group | HEC | civil | company.sector.brighton.consumer_goods | 语义行业：消费品（consumer_goods） |
| brighton | 塔灯能源集团 | Lanternspire Energy Group | LGR | resources | company.sector.brighton.energy_processing | 语义行业：能源加工（energy_processing） |
| brighton | 援航星际物流 | Aidway Interstellar Logistics | AID | civil | company.sector.brighton.fleet_services | 语义行业：舰队勤务（fleet_services） |
| brighton | 归仓食品集团 | Homegranary Foods Group | HOM | civil | company.sector.brighton.food_production | 语义行业：食品生产（food_production） |
| brighton | 门枢船舶重工 | Gateforge Heavy Shipbuilding | GAT | industry | company.sector.brighton.heavy_industry | 语义行业：重工业（heavy_industry） |
| brighton | 安港生物医疗 | Safeharbor Biomed | SAF | medical_research | company.sector.brighton.medical_sciences | 语义行业：医药生科（medical_sciences） |
| brighton | 岸岩资源集团 | Shorestone Resources Group | SHR | resources | company.sector.brighton.mining | 语义行业：采矿（mining） |
| brighton | 港冶材料工业 | Harborforge Materials | HAM | resources | company.sector.brighton.refining | 语义行业：精炼（refining） |

#### [HMI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI.csv) · 风险矿业公司

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| HMI | 拓荒丰收信托 | Frontier Harvest Trust | FHT | civil | company.hmi.frontier_harvest_trust | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| HMI | 鸦行材料集团 | Ravenstride Materials Group | RVN | resources | company.hmi.ravenstride_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| HMI | 拓险重工集团 | Prospector Heavy Industries | PHI | industry | company.hmi.prospector_heavy_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| HMI | 红脉医疗系统 | Redvein Medical Systems | ABP | medical_research | company.hmi.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| HMI | 风险新业集团 | Hazard Ventures | ABQ | frontier | company.hmi.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| HMI | 矿芯科技系统 | Orecore Systems | ORE | industry | company.sector.hmi.advanced_materials | 语义行业：先进材料（advanced_materials） |
| HMI | 矿町消费集团 | Campstead Consumer Group | CAG | civil | company.sector.hmi.consumer_goods | 语义行业：消费品（consumer_goods） |
| HMI | 险峰能源集团 | Ridgefire Energy Group | RID | resources | company.sector.hmi.energy_processing | 语义行业：能源加工（energy_processing） |
| HMI | 野航星际物流 | Wildroute Interstellar Logistics | WII | civil | company.sector.hmi.fleet_services | 语义行业：舰队勤务（fleet_services） |
| HMI | 荒穗食品集团 | Wildgrain Foods Group | WIG | civil | company.sector.hmi.food_production | 语义行业：食品生产（food_production） |
| HMI | 探钻重工集团 | Drillward Heavy Industries | DHI | industry | company.sector.hmi.heavy_industry | 语义行业：重工业（heavy_industry） |
| HMI | 红水医疗集团 | Redwater Medical Group | RME | medical_research | company.sector.hmi.medical_sciences | 语义行业：医药生科（medical_sciences） |
| HMI | 鸦岩资源集团 | Ravenrock Resources Group | RAV | resources | company.sector.hmi.mining | 语义行业：采矿（mining） |
| HMI | 赤矿材料工业 | Redore Materials | MAT | resources | company.sector.hmi.refining | 语义行业：精炼（refining） |

#### [Imperium.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Imperium.csv) · 星际帝国

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| interstellarimperium | 御灶民政公社 | Imperial Hearth Provisions Commune | IHC | civil | company.imperium.imperial_hearth | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| interstellarimperium | 紫岩采掘署 | Porphyry Extraction Directorate | PED | resources | company.imperium.porphyry_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| interstellarimperium | 执政官船坞 | Consular Shipyards | CSY | industry | company.imperium.consular_shipyards | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| interstellarimperium | 禁卫野战医团 | Praetorian Field Medical Corps | PMC | medical_research | company.imperium.praetorian_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| interstellarimperium | 帝权拓殖公司 | Imperial Writ Ventures | IWV | frontier | company.imperium.imperial_writ | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| interstellarimperium | 法典科技系统 | Codex Systems | COD | industry | company.sector.interstellarimperium.advanced_materials | 语义行业：先进材料（advanced_materials） |
| interstellarimperium | 邸居消费集团 | Palatine Consumer Group | PGC | civil | company.sector.interstellarimperium.consumer_goods | 语义行业：消费品（consumer_goods） |
| interstellarimperium | 金杖能源集团 | Scepter Energy Group | SCE | resources | company.sector.interstellarimperium.energy_processing | 语义行业：能源加工（energy_processing） |
| interstellarimperium | 御旨星际航务 | Edict Interstellar Marine | EIM | civil | company.sector.interstellarimperium.fleet_services | 语义行业：舰队勤务（fleet_services） |
| interstellarimperium | 御麦食品集团 | Regalis Foods Group | REG | civil | company.sector.interstellarimperium.food_production | 语义行业：食品生产（food_production） |
| interstellarimperium | 鹰旗重工集团 | Aquiline Industries Group | AGI | industry | company.sector.interstellarimperium.heavy_industry | 语义行业：重工业（heavy_industry） |
| interstellarimperium | 圣契生物医药 | Sancta Biopharma | SAN | medical_research | company.sector.interstellarimperium.medical_sciences | 语义行业：医药生科（medical_sciences） |
| interstellarimperium | 紫曜资源集团 | Regalite Resources Group | EGA | resources | company.sector.interstellarimperium.mining | 语义行业：采矿（mining） |
| interstellarimperium | 元老材料工业 | Senator Materials | SEN | resources | company.sector.interstellarimperium.refining | 语义行业：精炼（refining） |

#### [Jadeite_design.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Jadeite_design.csv) · 翡翠工程局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Jadeite_design | 石庭民生合作社 | Stonecourt Provisions | ABV | civil | company.jadeite_design.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| Jadeite_design | 硅庭材料集团 | Silicate Materials Group | SMG | resources | company.jadeite_design.silicate_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| Jadeite_design | 翡翠精密集团 | Jadeite Precision Group | JPG | industry | company.jadeite_design.jadeite_precision_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| Jadeite_design | 晶格生医系统 | Lattice Biomedical | ABW | medical_research | company.jadeite_design.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| Jadeite_design | 翡翠新业设计 | Jadeite Ventures | ABX | frontier | company.jadeite_design.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| Jadeite_design | 晶阵智能系统 | Latticearray Systems | LAT | industry | company.sector.jadeite_design.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Jadeite_design | 玉庭消费科技 | Jadecourt Consumer Tech | JTC | civil | company.sector.jadeite_design.consumer_goods | 语义行业：消费品（consumer_goods） |
| Jadeite_design | 折射能源系统 | Refract Energy Systems | REF | resources | company.sector.jadeite_design.energy_processing | 语义行业：能源加工（energy_processing） |
| Jadeite_design | 游晶星际物流 | Driftgem Interstellar Logistics | DRI | civil | company.sector.jadeite_design.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Jadeite_design | 石芽食品工业 | Lithosprout Food Industries | LFI | civil | company.sector.jadeite_design.food_production | 语义行业：食品生产（food_production） |
| Jadeite_design | 切晶重工集团 | Cutcrystal Heavy Industries | CHI | industry | company.sector.jadeite_design.heavy_industry | 语义行业：重工业（heavy_industry） |
| Jadeite_design | 晶生生物医药 | Crystalgen Biopharma | CRB | medical_research | company.sector.jadeite_design.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Jadeite_design | 硅原资源集团 | Siliconfield Resources Group | SIR | resources | company.sector.jadeite_design.mining | 语义行业：采矿（mining） |
| Jadeite_design | 棱面材料工业 | Facet Materials | FAM | resources | company.sector.jadeite_design.refining | 语义行业：精炼（refining） |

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
| jkf | 极核科技系统 | Geekcore Systems | GEE | industry | company.sector.jkf.advanced_materials | 语义行业：先进材料（advanced_materials） |
| jkf | 方块消费科技 | Blocknest Consumer Tech | BTC | civil | company.sector.jkf.consumer_goods | 语义行业：消费品（consumer_goods） |
| jkf | 聚光能源集团 | Photostack Energy Group | PHO | resources | company.sector.jkf.energy_processing | 语义行业：能源加工（energy_processing） |
| jkf | 联机星际物流 | Linkfleet Interstellar Logistics | LIN | civil | company.sector.jkf.fleet_services | 语义行业：舰队勤务（fleet_services） |
| jkf | 九禾食品集团 | Ninegrain Foods Group | NGF | civil | company.sector.jkf.food_production | 语义行业：食品生产（food_production） |
| jkf | 极客重工集团 | Geek Heavy Industries | GHI | industry | company.sector.jkf.heavy_industry | 语义行业：重工业（heavy_industry） |
| jkf | 比特生物医疗 | Bitcare Biomed | BIT | medical_research | company.sector.jkf.medical_sciences | 语义行业：医药生科（medical_sciences） |
| jkf | 晶源资源集团 | Crystal Origin Resources | COR | resources | company.sector.jkf.mining | 语义行业：采矿（mining） |
| jkf | 量子材料工业 | Quantar Materials | QUA | resources | company.sector.jkf.refining | 语义行业：精炼（refining） |
| jkf_PJ | 终穹科技系统 | Endvault Systems | END | industry | company.sector.jkf_pj.advanced_materials | 语义行业：先进材料（advanced_materials） |
| jkf_PJ | 工友消费集团 | Workers' Consumer Group | WGC | civil | company.sector.jkf_pj.consumer_goods | 语义行业：消费品（consumer_goods） |
| jkf_PJ | 裂变能源系统 | Fission Energy Systems | FIS | resources | company.sector.jkf_pj.energy_processing | 语义行业：能源加工（energy_processing） |
| jkf_PJ | 阶轨星际物流 | Tierrail Interstellar Logistics | TIL | civil | company.sector.jkf_pj.fleet_services | 语义行业：舰队勤务（fleet_services） |
| jkf_PJ | 口粮食品集团 | Ration Foods Group | RAF | civil | company.sector.jkf_pj.food_production | 语义行业：食品生产（food_production） |
| jkf_PJ | 破晓重工集团 | Daybreak Heavy Industries | DAY | industry | company.sector.jkf_pj.heavy_industry | 语义行业：重工业（heavy_industry） |
| jkf_PJ | 反证生物医药 | Counterproof Biopharma | OUN | medical_research | company.sector.jkf_pj.medical_sciences | 语义行业：医药生科（medical_sciences） |
| jkf_PJ | 能晶资源集团 | Powercrystal Resources | POW | resources | company.sector.jkf_pj.mining | 语义行业：采矿（mining） |
| jkf_PJ | 阶晶材料工业 | Ordertier Materials | ORM | resources | company.sector.jkf_pj.refining | 语义行业：精炼（refining） |

#### [JYD.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/JYD.csv) · 鬣犬矿业

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| JYD | 狗星矿工合作社 | Dogstar Miners' Cooperative | DSC | civil | company.jyd.dogstar_miners | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| JYD | 碎星采掘互助会 | Junkfield Mining Mutual | JMM | resources | company.jyd.junkfield_mining_mutual | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| JYD | 废铁犬船坞 | Scrapdog Shipyard | SDS | industry | company.jyd.scrapdog_shipyard | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| JYD | 矿伤医务站 | Mineward Medical Post | MMP | medical_research | company.jyd.mineward_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| JYD | 小行星拓荒队 | Asteroid Prospectors | ASP | frontier | company.jyd.asteroid_prospectors | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| JYD | 拾光科技系统 | Scrapglow Systems | SCR | industry | company.sector.jyd.advanced_materials | 语义行业：先进材料（advanced_materials） |
| JYD | 边铺消费集团 | Rimshop Consumer Group | RGC | civil | company.sector.jyd.consumer_goods | 语义行业：消费品（consumer_goods） |
| JYD | 野火能源集团 | Wildspark Energy Group | WGE | resources | company.sector.jyd.energy_processing | 语义行业：能源加工（energy_processing） |
| JYD | 尘带星际物流 | Dustbelt Interstellar Logistics | DUI | civil | company.sector.jyd.fleet_services | 语义行业：舰队勤务（fleet_services） |
| JYD | 碎麦食品集团 | Scrapwheat Foods Group | SGF | civil | company.sector.jyd.food_production | 语义行业：食品生产（food_production） |
| JYD | 铁犬重工集团 | Irondog Heavy Industries | IHI | industry | company.sector.jyd.heavy_industry | 语义行业：重工业（heavy_industry） |
| JYD | 坑道生物医疗 | Tunnelmed Biomed | TUN | medical_research | company.sector.jyd.medical_sciences | 语义行业：医药生科（medical_sciences） |
| JYD | 狗星矿业集团 | Dogstar Mining Group | DGM | resources | company.sector.jyd.mining | 语义行业：采矿（mining） |
| JYD | 炼旧循环材料 | Reloop Circular Materials | REL | resources | company.sector.jyd.refining | 语义行业：精炼（refining） |

#### [kadur_remnant.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kadur_remnant.csv) · 卡杜尔残党

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| kadur_remnant | 遗民灶社 | Remnant Hearth Cooperative | RHC | civil | company.kadur_remnant.remnant_hearth | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| kadur_remnant | 圣灰采掘会 | Sacredash Extraction Order | SEO | resources | company.kadur_remnant.sacredash_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| kadur_remnant | 殉道船台 | Martyrdom Slipways | MDS | industry | company.kadur_remnant.martyrdom_slipways | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| kadur_remnant | 苦痕医团 | Scarward Medical Corps | SMC | medical_research | company.kadur_remnant.scarward_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| kadur_remnant | 归乡朝圣社 | Homeward Pilgrim League | HPL | frontier | company.kadur_remnant.homeward_pilgrim | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| kadur_remnant | 遗火科技系统 | Relicflame Systems | RSY | industry | company.sector.kadur_remnant.advanced_materials | 语义行业：先进材料（advanced_materials） |
| kadur_remnant | 遗庭百货集团 | Remnant Court Retail Group | RCR | civil | company.sector.kadur_remnant.consumer_goods | 语义行业：消费品（consumer_goods） |
| kadur_remnant | 殉光能源集团 | Martyrlight Energy Group | MGE | resources | company.sector.kadur_remnant.energy_processing | 语义行业：能源加工（energy_processing） |
| kadur_remnant | 朝圣者航务集团 | Pilgrim Marine Group | PMA | civil | company.sector.kadur_remnant.fleet_services | 语义行业：舰队勤务（fleet_services） |
| kadur_remnant | 归粮粮油集团 | Homegrain Grain Group | HGG | civil | company.sector.kadur_remnant.food_production | 语义行业：食品生产（food_production） |
| kadur_remnant | 苦行重工集团 | Penitent Heavy Industries | PEN | industry | company.sector.kadur_remnant.heavy_industry | 语义行业：重工业（heavy_industry） |
| kadur_remnant | 痕愈生命科学 | Scarheal Life Sciences | SCA | medical_research | company.sector.kadur_remnant.medical_sciences | 语义行业：医药生科（medical_sciences） |
| kadur_remnant | 烬灰资源集团 | Ashfall Resources Group | ASH | resources | company.sector.kadur_remnant.mining | 语义行业：采矿（mining） |
| kadur_remnant | 圣炉材料工业 | Sacrforge Materials | SAC | resources | company.sector.kadur_remnant.refining | 语义行业：精炼（refining） |

#### [kk.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kk.csv) · 天工联合船舶设计局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| CFU | 流光工坊集团 | Lumen Atelier Group | LAG | civil | company.cfu.lumen_atelier_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| CFU | 晶格材料集团 | Lattice Materials Group | LMG | resources | company.cfu.lattice_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| CFU | 天工集团 | Celestial Forge Group | CFG | industry | company.cfu.celestial_forge_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| CFU | 天工螺旋生医 | Helix Biomedical Systems | AAO | medical_research | company.cfu.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| CFU | 天工棱镜新业 | Prism Ventures Consortium | AAP | frontier | company.cfu.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| CFU | 穹工科技系统 | Aetherworks Systems | AET | industry | company.sector.cfu.advanced_materials | 语义行业：先进材料（advanced_materials） |
| CFU | 灯织消费科技 | Glowloom Consumer Tech | GTC | civil | company.sector.cfu.consumer_goods | 语义行业：消费品（consumer_goods） |
| CFU | 绕组能源科技 | Coilspire Energy Technologies | CET | resources | company.sector.cfu.energy_processing | 语义行业：能源加工（energy_processing） |
| CFU | 流光星际物流 | Lumenfleet Interstellar Logistics | LIL | civil | company.sector.cfu.fleet_services | 语义行业：舰队勤务（fleet_services） |
| CFU | 谷匠食品工业 | Grainforge Food Industries | GFI | civil | company.sector.cfu.food_production | 语义行业：食品生产（food_production） |
| CFU | 天工造船集团 | Celestial Shipbuilding Group | CSG | industry | company.sector.cfu.heavy_industry | 语义行业：重工业（heavy_industry） |
| CFU | 织命生物医药 | Lifeweave Biopharma | LIF | medical_research | company.sector.cfu.medical_sciences | 语义行业：医药生科（medical_sciences） |
| CFU | 晶脉资源集团 | Latticevein Resource Group | LRG | resources | company.sector.cfu.mining | 语义行业：采矿（mining） |
| CFU | 棱晶材料集团 | Prismattice Materials Group | PGM | resources | company.sector.cfu.refining | 语义行业：精炼（refining） |

#### [knights_of_ludd.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/knights_of_ludd.csv) · 卢德骑士团

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| knights_of_selkie | 誓穗农粮信托 | Oathgrain Trust | OGT | civil | company.knights_of_selkie.oathgrain_trust | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| knights_of_selkie | 圣誓采掘信托 | Oathstone Extraction Trust | ACC | resources | company.knights_of_selkie.resources_candidate | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| knights_of_selkie | 誓盾防务集团 | Oathshield Defense Group | OSD | industry | company.knights_of_selkie.oathshield_defense_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| knights_of_selkie | 慈誓医疗使命 | Merciful Oath Medical Mission | ACD | medical_research | company.knights_of_selkie.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| knights_of_selkie | 骑士团新业信托 | Order Ventures Trust | ACE | frontier | company.knights_of_selkie.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| knights_of_selkie | 祷刃科技系统 | Prayerblade Technologies | PRA | industry | company.sector.knights_of_selkie.advanced_materials | 语义行业：先进材料（advanced_materials） |
| knights_of_selkie | 和庭消费集团 | Hearthpact Consumer Group | HGC | civil | company.sector.knights_of_selkie.consumer_goods | 语义行业：消费品（consumer_goods） |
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
| kyeltziv | 机巢生活社 | Dronehive Living Cooperative | DLC | civil | company.kyeltziv.dronehive_living | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| kyeltziv | 稀相采掘所 | Exoticphase Extraction Bureau | EEB | resources | company.kyeltziv.exoticphase_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| kyeltziv | 同调无人机工坊 | Synchrodrone Works | SDW | industry | company.kyeltziv.synchrodrone_works | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| kyeltziv | 控域生医中心 | Controlfield Bioscience Center | CBC | medical_research | company.kyeltziv.controlfield_bioscience | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| kyeltziv | 新技拓殖局 | Neotech Frontier Directorate | NFD | frontier | company.kyeltziv.neotech_frontier | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| kyeltziv | 律动智能系统 | Rhythmtech Systems | RHY | industry | company.sector.kyeltziv.advanced_materials | 语义行业：先进材料（advanced_materials） |
| kyeltziv | 机巢消费科技 | Dronehive Consumer Tech | DTC | civil | company.sector.kyeltziv.consumer_goods | 语义行业：消费品（consumer_goods） |
| kyeltziv | 相变能源集团 | Phasechange Energy Group | PGE | resources | company.sector.kyeltziv.energy_processing | 语义行业：能源加工（energy_processing） |
| kyeltziv | 新巢星际物流 | Neohive Interstellar Logistics | NEI | civil | company.sector.kyeltziv.fleet_services | 语义行业：舰队勤务（fleet_services） |
| kyeltziv | 巢穗食品工业 | Hivespire Food Industries | HFI | civil | company.sector.kyeltziv.food_production | 语义行业：食品生产（food_production） |
| kyeltziv | 同调机械集团 | Synchrodrone Machinery Group | SYM | industry | company.sector.kyeltziv.heavy_industry | 语义行业：重工业（heavy_industry） |
| kyeltziv | 域芯生物科技 | Fieldcore Biotech | FIB | medical_research | company.sector.kyeltziv.medical_sciences | 语义行业：医药生科（medical_sciences） |
| kyeltziv | 稀相资源集团 | Exoticphase Resources Group | EGR | resources | company.sector.kyeltziv.mining | 语义行业：采矿（mining） |
| kyeltziv | 同晶材料工业 | Synthcrystal Materials | SYN | resources | company.sector.kyeltziv.refining | 语义行业：精炼（refining） |

#### [LLI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/LLI.csv) · 楼兰军工综合体

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| LLI | 楼兰民生供应集团 | Loulan Civil Supply Group | LCS | civil | company.lli.loulan_civil_supply_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| LLI | 楼兰材料集团 | Loulan Materials Group | LMA | resources | company.lli.loulan_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| LLI | 铁誓防务集团 | Ironvow Defense Group | IVD | industry | company.lli.ironvow_defense_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| LLI | 楼兰保全医疗 | Loulan Safeguard Medical | ACF | medical_research | company.lli.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| LLI | 楼兰新业公司 | Loulan Ventures | ACG | frontier | company.lli.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| LLI | 星铠科技系统 | Starkit Systems | STA | industry | company.sector.lli.advanced_materials | 语义行业：先进材料（advanced_materials） |
| LLI | 戍城消费集团 | Fortressline Consumer Group | FGC | civil | company.sector.lli.consumer_goods | 语义行业：消费品（consumer_goods） |
| LLI | 朔火能源集团 | Northflame Energy Group | NOR | resources | company.sector.lli.energy_processing | 语义行业：能源加工（energy_processing） |
| LLI | 戍途星际物流 | Guardroute Interstellar Logistics | GUA | civil | company.sector.lli.fleet_services | 语义行业：舰队勤务（fleet_services） |
| LLI | 沙禾农产集团 | Duneoats Agrifoods Group | DUN | civil | company.sector.lli.food_production | 语义行业：食品生产（food_production） |
| LLI | 关城重工集团 | Gatewall Works Group | GWG | industry | company.sector.lli.heavy_industry | 语义行业：重工业（heavy_industry） |
| LLI | 护军生物医药 | Legioncare Biopharma | LEG | medical_research | company.sector.lli.medical_sciences | 语义行业：医药生科（medical_sciences） |
| LLI | 岩誓资源集团 | Rockvow Resources Group | ROG | resources | company.sector.lli.mining | 语义行业：采矿（mining） |
| LLI | 铸誓材料工业 | Forgevow Materials | RGE | resources | company.sector.lli.refining | 语义行业：精炼（refining） |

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
| ls_ba | 碎骨科技工业 | Bonesplitter Technologies | BON | industry | company.sector.ls_ba.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_ba | 骨棚百货集团 | Boneshed Retail Group | BRG | civil | company.sector.ls_ba.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_ba | 爆燃能源集团 | Blastburn Energy Group | BGE | resources | company.sector.ls_ba.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_ba | 掠影佣兵航运 | Raidshadow Mercenary Marine | RMM | civil | company.sector.ls_ba.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_ba | 牙麦食品集团 | Tuskwheat Foods Group | TGF | civil | company.sector.ls_ba.food_production | 语义行业：食品生产（food_production） |
| ls_ba | 血斧军工集团 | Bloodaxe Arms Group | BAG | industry | company.sector.ls_ba.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_ba | 血缝战地医疗 | Bloodstitch Field Medicine | BFM | medical_research | company.sector.ls_ba.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_ba | 赤牙资源集团 | Redfang Resources Group | RER | resources | company.sector.ls_ba.mining | 语义行业：采矿（mining） |
| ls_ba | 赤炉冶金集团 | Redfurnace Metallurgy Group | RGM | resources | company.sector.ls_ba.refining | 语义行业：精炼（refining） |
| ls_bm | 闪光科技系统 | Glittertech Technologies | GLT | industry | company.sector.ls_bm.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_bm | 阔铺消费集团 | Luxmarket Consumer Group | LGC | civil | company.sector.ls_bm.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_bm | 霓光能源集团 | Neoglow Energy Group | NEO | resources | company.sector.ls_bm.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_bm | 夜贸星际物流 | Nighttrade Interstellar Logistics | NII | civil | company.sector.ls_bm.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_bm | 金牙食品集团 | Goldtusk Foods Group | GGF | civil | company.sector.ls_bm.food_production | 语义行业：食品生产（food_production） |
| ls_bm | 阔斧重工集团 | Richcleaver Heavy Industries | RIC | industry | company.sector.ls_bm.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_bm | 月护生物医药 | Moonmed Biopharma | MOO | medical_research | company.sector.ls_bm.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_bm | 银月资源集团 | Silvermoon Resources Group | SIG | resources | company.sector.ls_bm.mining | 语义行业：采矿（mining） |
| ls_bm | 铸牙材料工业 | Toothforge Materials | TOO | resources | company.sector.ls_bm.refining | 语义行业：精炼（refining） |
| ls_ds | 蓝芯科技系统 | Bluecore Technologies | BLT | industry | company.sector.ls_ds.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_ds | 幸铺消费集团 | Luckmart Consumer Group | LUC | civil | company.sector.ls_ds.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_ds | 鬼火能源集团 | Ghostfire Energy Group | GGE | resources | company.sector.ls_ds.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_ds | 拾海星际打捞 | Wrecktide Interstellar Salvage | WIS | civil | company.sector.ls_ds.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_ds | 蓝菇食品集团 | Bluecap Foods Group | BGF | civil | company.sector.ls_ds.food_production | 语义行业：食品生产（food_production） |
| ls_ds | 拆舰重工集团 | Breakwake Heavy Industries | BHI | industry | company.sector.ls_ds.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_ds | 骨缝生物医疗 | Boneweld Biomed | BOB | medical_research | company.sector.ls_ds.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_ds | 颅岩资源集团 | Skullrock Resources Group | SKU | resources | company.sector.ls_ds.mining | 语义行业：采矿（mining） |
| ls_ds | 拾钢循环材料 | Scrapsteel Circular Materials | SCM | resources | company.sector.ls_ds.refining | 语义行业：精炼（refining） |
| ls_es | 疾星科技系统 | Rushstar Technologies | RUS | industry | company.sector.ls_es.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_es | 喧市消费科技 | Loudmarket Consumer Tech | LTC | civil | company.sector.ls_es.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_es | 竞燃能源集团 | Raceburn Energy Group | RAG | resources | company.sector.ls_es.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_es | 飙航星际物流 | Dashfleet Interstellar Logistics | DIL | civil | company.sector.ls_es.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_es | 速穗食品集团 | Fastgrain Foods Group | FGF | civil | company.sector.ls_es.food_production | 语义行业：食品生产（food_production） |
| ls_es | 疾铸重工集团 | Rapidforge Heavy Industries | RAP | industry | company.sector.ls_es.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_es | 急护生物医疗 | Rushcare Health Group | RGH | medical_research | company.sector.ls_es.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_es | 灰轨资源集团 | Ashtrail Resources Group | ARE | resources | company.sector.ls_es.mining | 语义行业：采矿（mining） |
| ls_es | 铬红材料工业 | Chromered Materials | CHR | resources | company.sector.ls_es.refining | 语义行业：精炼（refining） |
| ls_go | 战核科技系统 | Warcore Technologies | WAT | industry | company.sector.ls_go.advanced_materials | 语义行业：先进材料（advanced_materials） |
| ls_go | 铁棚消费集团 | Ironhut Consumer Group | IGC | civil | company.sector.ls_go.consumer_goods | 语义行业：消费品（consumer_goods） |
| ls_go | 烈日能源集团 | Hellsun Energy Group | HGE | resources | company.sector.ls_go.energy_processing | 语义行业：能源加工（energy_processing） |
| ls_go | 冲锋星际航务 | Ramfleet Interstellar Marine | RIM | civil | company.sector.ls_go.fleet_services | 语义行业：舰队勤务（fleet_services） |
| ls_go | 战粮食品集团 | Wargrain Foods Group | WGF | civil | company.sector.ls_go.food_production | 语义行业：食品生产（food_production） |
| ls_go | 碎颚重工集团 | Jawbreak Heavy Industries | JHI | industry | company.sector.ls_go.heavy_industry | 语义行业：重工业（heavy_industry） |
| ls_go | 骨钉生物医疗 | Bonenail Biomed | BBI | medical_research | company.sector.ls_go.medical_sciences | 语义行业：医药生科（medical_sciences） |
| ls_go | 颚矿资源集团 | Jawmine Resources Group | JGR | resources | company.sector.ls_go.mining | 语义行业：采矿（mining） |
| ls_go | 蛮钢材料工业 | Brutesteel Materials | BRU | resources | company.sector.ls_go.refining | 语义行业：精炼（refining） |

#### [Mayasuran Navy.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Mayasuran Navy.csv) · 玛雅苏兰海军

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| mayasura | 玛雅苏兰国民供应 | Mayasuran National Supply | MNC | civil | company.mayasura.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| mayasura | 玛雅苏兰资源开发 | Mayasuran Resource Development | MNR | resources | company.mayasura.resources_candidate | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| mayasura | 玛雅苏兰海军船坞 | Mayasuran Naval Yard | MNI | industry | company.mayasura.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| mayasura | 玛雅苏兰海军医院 | Mayasuran Naval Hospital | MNM | medical_research | company.mayasura.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| mayasura | 玛雅苏兰远洋开拓 | Mayasuran Oceanic Frontier | MNF | frontier | company.mayasura.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| mayasura | 蓝盾科技系统 | Blueshield Systems | BSY | industry | company.sector.mayasura.advanced_materials | 语义行业：先进材料（advanced_materials） |
| mayasura | 港居消费集团 | Harborline Consumer Group | HCO | civil | company.sector.mayasura.consumer_goods | 语义行业：消费品（consumer_goods） |
| mayasura | 潮汐能源集团 | Tidal Energy Group | TIE | resources | company.sector.mayasura.energy_processing | 语义行业：能源加工（energy_processing） |
| mayasura | 澜航星际物流 | Wavefleet Interstellar Logistics | WAI | civil | company.sector.mayasura.fleet_services | 语义行业：舰队勤务（fleet_services） |
| mayasura | 海禾食品集团 | Tidegrain Foods Group | TIF | civil | company.sector.mayasura.food_production | 语义行业：食品生产（food_production） |
| mayasura | 加鲁达船舶重工 | Garuda Heavy Shipbuilding | GSH | industry | company.sector.mayasura.heavy_industry | 语义行业：重工业（heavy_industry） |
| mayasura | 澄湾生物医药 | Clear Bay Biopharma | CBB | medical_research | company.sector.mayasura.medical_sciences | 语义行业：医药生科（medical_sciences） |
| mayasura | 澜脊资源集团 | Wavecrest Resources Group | WAV | resources | company.sector.mayasura.mining | 语义行业：采矿（mining） |
| mayasura | 湾炉材料工业 | Bayforge Materials | BAY | resources | company.sector.mayasura.refining | 语义行业：精炼（refining） |

#### [mayorate.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/mayorate.csv) · 市长领

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| mayorate | 自治领民生署 | Mayordom Provisions Directorate | MPD | civil | company.mayorate.mayordom_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| mayorate | 拓井采掘社 | Wellward Extraction Cooperative | WEC | resources | company.mayorate.wellward_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| mayorate | 市政机造工坊 | Civic Machine Works | CMW | industry | company.mayorate.civic_machine_works | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| mayorate | 机政医疗署 | Civic Health Directorate | CHD | medical_research | company.mayorate.civic_health | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| mayorate | 外域代行社 | Outland Mandate Agency | OMA | frontier | company.mayorate.outland_mandate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| mayorate | 自治智能系统 | Autonomic Intelligent Systems | AIS | industry | company.sector.mayorate.advanced_materials | 语义行业：先进材料（advanced_materials） |
| mayorate | 城居消费集团 | Urbana Consumer Group | UGC | civil | company.sector.mayorate.consumer_goods | 语义行业：消费品（consumer_goods） |
| mayorate | 枢机能源集团 | Civicore Energy Group | CGE | resources | company.sector.mayorate.energy_processing | 语义行业：能源加工（energy_processing） |
| mayorate | 外域星际航务 | Outland Interstellar Marine | OIM | civil | company.sector.mayorate.fleet_services | 语义行业：舰队勤务（fleet_services） |
| mayorate | 安城粮油集团 | Metrograin Foods Group | MGF | civil | company.sector.mayorate.food_production | 语义行业：食品生产（food_production） |
| mayorate | 都会重工系统 | Metroforge Industrial Systems | MIS | industry | company.sector.mayorate.heavy_industry | 语义行业：重工业（heavy_industry） |
| mayorate | 公卫生物医药 | Publicare Biopharma | PUB | medical_research | company.sector.mayorate.medical_sciences | 语义行业：医药生科（medical_sciences） |
| mayorate | 井城资源集团 | Wellcity Resources Group | WGR | resources | company.sector.mayorate.mining | 语义行业：采矿（mining） |
| mayorate | 机造材料工业 | Machinformed Materials | MAC | resources | company.sector.mayorate.refining | 语义行业：精炼（refining） |

#### [mik.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/mik.csv) · 秘甘智库

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| mik | 橘园民生合作社 | Orangegrove Provisions Cooperative | OGP | civil | company.mik.orangegrove_provisions_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| mik | 秘甘材料集团 | Mikan Materials Group | MKM | resources | company.mik.mikan_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| mik | 智园工业集团 | Mikan Industrial Group | CGT | industry | company.mik.cognition_research_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| mik | 知源生医集团 | Cognition Biomedical | ACU | medical_research | company.mik.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| mik | 秘甘新业研究 | Mikan Ventures | ACV | frontier | company.mik.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| mik | 神经智能系统 | Neurofield Intelligent Systems | NIS | industry | company.sector.mik.advanced_materials | 语义行业：先进材料（advanced_materials） |
| mik | 甘居消费科技 | Mellow Consumer Tech | MTC | civil | company.sector.mik.consumer_goods | 语义行业：消费品（consumer_goods） |
| mik | 光合能源科技 | Photosyn Energy Technologies | PET | resources | company.sector.mik.energy_processing | 语义行业：能源加工（energy_processing） |
| mik | 果航星际物流 | Orbitgrove Interstellar Logistics | OIL | civil | company.sector.mik.fleet_services | 语义行业：舰队勤务（fleet_services） |
| mik | 橘田食品集团 | Orangefield Foods Group | OGF | civil | company.sector.mik.food_production | 语义行业：食品生产（food_production） |
| mik | 智园重工系统 | Cognition Heavy Systems | COG | industry | company.sector.mik.heavy_industry | 语义行业：重工业（heavy_industry） |
| mik | 甘泉生物医药 | Nectarwell Biopharma | NEB | medical_research | company.sector.mik.medical_sciences | 语义行业：医药生科（medical_sciences） |
| mik | 橙岩资源集团 | Orangerock Resource Group | ORA | resources | company.sector.mik.mining | 语义行业：采矿（mining） |
| mik | 蜜晶材料工业 | Nectarcrystal Materials | NEC | resources | company.sector.mik.refining | 语义行业：精炼（refining） |

#### [misaier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/misaier.csv) · 迷赛尔科技

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| misaier | 迷赛尔民用工坊 | Civilian Works Cooperative | CWC | civil | company.misaier.civilian_works_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| misaier | 幻配材料集团 | Assembly Materials Group | AMG | resources | company.misaier.assembly_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| misaier | 幻理系统集团 | Mirage Logic Group | MLG | industry | company.misaier.mirage_logic_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| misaier | 幻合生医集团 | Mirage Biomedical | ACZ | medical_research | company.misaier.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| misaier | 迷赛尔新业系统 | Misaier Ventures | ADA | frontier | company.misaier.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| misaier | 迷赛尔智能系统 | Misaier Intelligent Systems | MII | industry | company.sector.misaier.advanced_materials | 语义行业：先进材料（advanced_materials） |
| misaier | 谜居消费科技 | Vapor Consumer Tech | VTC | civil | company.sector.misaier.consumer_goods | 语义行业：消费品（consumer_goods） |
| misaier | 幻能动力系统 | Phantasm Power Systems | PPS | resources | company.sector.misaier.energy_processing | 语义行业：能源加工（energy_processing） |
| misaier | 隐航星际物流 | Veilroute Interstellar Logistics | VIL | civil | company.sector.misaier.fleet_services | 语义行业：舰队勤务（fleet_services） |
| misaier | 幻田食品工业 | Miragefield Food Industries | MFI | civil | company.sector.misaier.food_production | 语义行业：食品生产（food_production） |
| misaier | 幻理重工集团 | Logicforge Heavy Industries | LOG | industry | company.sector.misaier.heavy_industry | 语义行业：重工业（heavy_industry） |
| misaier | 幻合生物医药 | Mirage Biopharma | MIB | medical_research | company.sector.misaier.medical_sciences | 语义行业：医药生科（medical_sciences） |
| misaier | 模组资源集团 | Modulith Resources Group | MGR | resources | company.sector.misaier.mining | 语义行业：采矿（mining） |
| misaier | 格配材料集团 | Assemblix Materials Group | AGM | resources | company.sector.misaier.refining | 语义行业：精炼（refining） |

#### [MPS.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/MPS.csv) · 天船三星海物流

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| MirfakParcelService | 航光消费合作社 | Waylight Consumer Cooperative | WLC | civil | company.mirfakparcelservice.waylight_consumer_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| MirfakParcelService | 蓝金工业服务集团 | Bluegold Industrial Services | BIS | resources | company.mirfakparcelservice.bluegold_industrial_services | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| MirfakParcelService | 航途工业系统 | Wayline Industrial Systems | ACW | industry | company.mirfakparcelservice.industry_candidate | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| MirfakParcelService | 航线医疗合作社 | Routeline Medical | ACX | medical_research | company.mirfakparcelservice.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| MirfakParcelService | 航途新业集团 | Wayline Ventures | ACY | frontier | company.mirfakparcelservice.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| MirfakParcelService | 路由科技系统 | Routemesh Systems | ROS | industry | company.sector.mirfakparcelservice.advanced_materials | 语义行业：先进材料（advanced_materials） |
| MirfakParcelService | 包裹消费科技 | Parcel Consumer Tech | PTC | civil | company.sector.mirfakparcelservice.consumer_goods | 语义行业：消费品（consumer_goods） |
| MirfakParcelService | 航标能源系统 | Waymark Energy Systems | WES | resources | company.sector.mirfakparcelservice.energy_processing | 语义行业：能源加工（energy_processing） |
| MirfakParcelService | 航途星际物流集团 | Wayline Interstellar Logistics Group | AYL | civil | company.sector.mirfakparcelservice.fleet_services | 语义行业：舰队勤务（fleet_services） |
| MirfakParcelService | 驿路食品集团 | Routelane Foods Group | ROU | civil | company.sector.mirfakparcelservice.food_production | 语义行业：食品生产（food_production） |
| MirfakParcelService | 星运船舶工业 | Starhaul Shipbuilding | SSH | industry | company.sector.mirfakparcelservice.heavy_industry | 语义行业：重工业（heavy_industry） |
| MirfakParcelService | 随船生物医疗 | Shipcare Biomed | SHB | medical_research | company.sector.mirfakparcelservice.medical_sciences | 语义行业：医药生科（medical_sciences） |
| MirfakParcelService | 星舱资源集团 | Starhold Resources Group | TAR | resources | company.sector.mirfakparcelservice.mining | 语义行业：采矿（mining） |
| MirfakParcelService | 蓝钢材料工业 | Blueforged Materials | BMA | resources | company.sector.mirfakparcelservice.refining | 语义行业：精炼（refining） |

#### [Nightcross.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Nightcross.csv) · 夜十字军械

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| nightcross | 夜垣民生合作社 | Nightwall Provisions Cooperative | NWP | civil | company.nightcross.nightwall_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| nightcross | 铸夜材料行 | Forgenight Materials House | FMH | resources | company.nightcross.forgenight_materials | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| nightcross | 渡鸦军械工坊 | Ravenmark Ordnance Works | ROW | industry | company.nightcross.ravenmark_ordnance | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| nightcross | 夜巡野战医团 | Nightwatch Field Medical Corps | NFM | medical_research | company.nightcross.nightwatch_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| nightcross | 星痕新业公司 | Starscar Ventures | SCV | frontier | company.nightcross.starscar_ventures | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| nightcross | 夜巡科技系统 | Nightwatch Systems | NSY | industry | company.sector.nightcross.advanced_materials | 语义行业：先进材料（advanced_materials） |
| nightcross | 暮色消费集团 | Duskrest Consumer Group | DUC | civil | company.sector.nightcross.consumer_goods | 语义行业：消费品（consumer_goods） |
| nightcross | 夜核能源集团 | Nightcore Energy Group | NIE | resources | company.sector.nightcross.energy_processing | 语义行业：能源加工（energy_processing） |
| nightcross | 星哨星际物流 | Starwatch Interstellar Logistics | RWA | civil | company.sector.nightcross.fleet_services | 语义行业：舰队勤务（fleet_services） |
| nightcross | 夜麦食品集团 | Nightgrain Foods Group | NGR | civil | company.sector.nightcross.food_production | 语义行业：食品生产（food_production） |
| nightcross | 鸦锻重工集团 | Ravenforge Heavy Industries | RAH | industry | company.sector.nightcross.heavy_industry | 语义行业：重工业（heavy_industry） |
| nightcross | 暗羽生物医药 | Darkwing Biopharma | DAB | medical_research | company.sector.nightcross.medical_sciences | 语义行业：医药生科（medical_sciences） |
| nightcross | 夜鸦资源集团 | Nightraven Resources Group | NIR | resources | company.sector.nightcross.mining | 语义行业：采矿（mining） |
| nightcross | 星痕材料工业 | Starscar Materials | STM | resources | company.sector.nightcross.refining | 语义行业：精炼（refining） |

#### [nomads.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/nomads.csv) · 游牧民族

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| nomads | 迁徙灶社 | Caravan Hearth Society | CHS | civil | company.nomads.caravan_hearth | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| nomads | 浮牧采集社 | Driftherd Gathering Cooperative | DGC | resources | company.nomads.driftherd_gathering | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| nomads | 船舱工匠会 | Hullwake Artisans' Guild | HAG | industry | company.nomads.hullwake_artisans | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| nomads | 旅途医务舱 | Wayfarer Medical Bay | WMB | medical_research | company.nomads.wayfarer_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| nomads | 无岸探索公司 | Shoreless Exploration Company | SEC | frontier | company.nomads.shoreless_exploration | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| nomads | 星舟科技系统 | Starbarge Technologies | STE | industry | company.sector.nomads.advanced_materials | 语义行业：先进材料（advanced_materials） |
| nomads | 迁徙生活集团 | Drift Living Group | DGL | civil | company.sector.nomads.consumer_goods | 语义行业：消费品（consumer_goods） |
| nomads | 长路能源集团 | Longroad Energy Group | LGE | resources | company.sector.nomads.energy_processing | 语义行业：能源加工（energy_processing） |
| nomads | 无岸星际物流 | Shoreless Interstellar Logistics | SIN | civil | company.sector.nomads.fleet_services | 语义行业：舰队勤务（fleet_services） |
| nomads | 篷车食品集团 | Wagonwheat Foods Group | WAG | civil | company.sector.nomads.food_production | 语义行业：食品生产（food_production） |
| nomads | 舷焊重工联合体 | Hullweld Heavy Combine | HCH | industry | company.sector.nomads.heavy_industry | 语义行业：重工业（heavy_industry） |
| nomads | 旅途生物医药 | Wayfarer Biopharma | WAY | medical_research | company.sector.nomads.medical_sciences | 语义行业：医药生科（medical_sciences） |
| nomads | 浮牧资源集团 | Driftgrazing Resources Group | DGR | resources | company.sector.nomads.mining | 语义行业：采矿（mining） |
| nomads | 舱壁材料工业 | Hullwall Materials | HUM | resources | company.sector.nomads.refining | 语义行业：精炼（refining） |

#### [ORK.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ORK.csv) · 布塔赫联盟

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| orks | 岩灶民生合作社 | Rockhearth Provisions | ADB | civil | company.orks.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| orks | 岩垒工业联合体 | Rokworks Union | RKW | resources | company.orks.rokworks_union | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| orks | 岩脊工业集团 | Rokridge Industries | RKI | industry | company.orks.rokridge_industries | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| orks | 岩脉医疗队 | Rockline Medical | ADC | medical_research | company.orks.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| orks | 布塔赫新业联合体 | Bultach Ventures | ADD | frontier | company.orks.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| orks | 布塔科技系统 | Bultach Systems | BUL | industry | company.sector.orks.advanced_materials | 语义行业：先进材料（advanced_materials） |
| orks | 粗麦消费集团 | Roughgrain Consumer Group | RCO | civil | company.sector.orks.consumer_goods | 语义行业：消费品（consumer_goods） |
| orks | 地火能源集团 | Underfire Energy Group | UGE | resources | company.sector.orks.energy_processing | 语义行业：能源加工（energy_processing） |
| orks | 岩群星际物流 | Rockflotilla Interstellar Logistics | RIL | civil | company.sector.orks.fleet_services | 语义行业：舰队勤务（fleet_services） |
| orks | 岩灶食品工业 | Rockhearth Food Industries | RFI | civil | company.sector.orks.food_production | 语义行业：食品生产（food_production） |
| orks | 岩脊重工集团 | Rokridge Heavy Industries Group | ROH | industry | company.sector.orks.heavy_industry | 语义行业：重工业（heavy_industry） |
| orks | 碎石生物医疗 | Rubble Biomed | RUB | medical_research | company.sector.orks.medical_sciences | 语义行业：医药生科（medical_sciences） |
| orks | 岩垒资源集团 | Rokworks Resources Group | ROK | resources | company.sector.orks.mining | 语义行业：采矿（mining） |
| orks | 熔岩材料工业 | Lavacast Materials | LAV | resources | company.sector.orks.refining | 语义行业：精炼（refining） |

#### [Polaris_Prime.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Polaris_Prime.csv) · 北极星之首（Polaris Prime）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| plsp | 静线民生集团 | Hushline Provisions Group | HLP | civil | company.plsp.hushline_provisions_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| plsp | 极星材料集团 | Guiding Star Materials Group | GSM | resources | company.plsp.guiding_star_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| plsp | 寒矢系统集团 | Cryovector Systems | CVS | industry | company.plsp.cryovector_systems | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| plsp | 寒区生医中心 | Coldfield Biomedical | ADE | medical_research | company.plsp.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| plsp | 北极新业系统 | Polaris Ventures | ADF | frontier | company.plsp.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| plsp | 霜轨科技系统 | Frostrail Systems | FRO | industry | company.sector.plsp.advanced_materials | 语义行业：先进材料（advanced_materials） |
| plsp | 寒区消费集团 | Coldfield Consumer Group | COL | civil | company.sector.plsp.consumer_goods | 语义行业：消费品（consumer_goods） |
| plsp | 冰核能源集团 | Cryocore Energy Group | CRE | resources | company.sector.plsp.energy_processing | 语义行业：能源加工（energy_processing） |
| plsp | 北境星际物流 | Norward Interstellar Logistics | NIL | civil | company.sector.plsp.fleet_services | 语义行业：舰队勤务（fleet_services） |
| plsp | 静雪食品工业 | Hushsnow Food Industries | HUS | civil | company.sector.plsp.food_production | 语义行业：食品生产（food_production） |
| plsp | 开阳重工集团 | Alkaid Industries Group | ALK | industry | company.sector.plsp.heavy_industry | 语义行业：重工业（heavy_industry） |
| plsp | 冻土生物医疗 | Permafield Biomed | PEB | medical_research | company.sector.plsp.medical_sciences | 语义行业：医药生科（medical_sciences） |
| plsp | 天枢资源集团 | Tianshu Resources Group | TIA | resources | company.sector.plsp.mining | 语义行业：采矿（mining） |
| plsp | 冷锻材料工业 | Coldforge Materials | CMA | resources | company.sector.plsp.refining | 语义行业：精炼（refining） |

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
| red_stripe | 真理科技系统 | Veritas Systems | VES | industry | company.sector.red_stripe.advanced_materials | 语义行业：先进材料（advanced_materials） |
| red_stripe | 诚居消费集团 | Creedhome Consumer Group | CRC | civil | company.sector.red_stripe.consumer_goods | 语义行业：消费品（consumer_goods） |
| red_stripe | 誓焰能源集团 | Vowflame Energy Group | VGE | resources | company.sector.red_stripe.energy_processing | 语义行业：能源加工（energy_processing） |
| red_stripe | 红誓星际航务 | Redvow Interstellar Marine | REI | civil | company.sector.red_stripe.fleet_services | 语义行业：舰队勤务（fleet_services） |
| red_stripe | 穗信食品工业 | Grainfaith Food Industries | GFO | civil | company.sector.red_stripe.food_production | 语义行业：食品生产（food_production） |
| red_stripe | 圣约工业 | Testament Industries | TES | industry | company.sector.red_stripe.heavy_industry | 语义行业：重工业（heavy_industry） |
| red_stripe | 怜悯生物医药 | Mercyside Biopharma | ERC | medical_research | company.sector.red_stripe.medical_sciences | 语义行业：医药生科（medical_sciences） |
| red_stripe | 誓岩资源集团 | Vowrock Resources Group | VGR | resources | company.sector.red_stripe.mining | 语义行业：采矿（mining） |
| red_stripe | 圣卷材料工业 | Scrollsteel Materials | CRO | resources | company.sector.red_stripe.refining | 语义行业：精炼（refining） |
| red_stripe_vower | 苦修实验室 | Ascetic Labs | ASC | industry | company.sector.red_stripe_vower.advanced_materials | 语义行业：先进材料（advanced_materials） |
| red_stripe_vower | 归庭生活 | Reclaim Living | RLI | civil | company.sector.red_stripe_vower.consumer_goods | 语义行业：消费品（consumer_goods） |
| red_stripe_vower | 余烬动力 | Ashen Power | APO | resources | company.sector.red_stripe_vower.energy_processing | 语义行业：能源加工（energy_processing） |
| red_stripe_vower | 旧誓航务 | Oldoath Marine | OLM | civil | company.sector.red_stripe_vower.fleet_services | 语义行业：舰队勤务（fleet_services） |
| red_stripe_vower | 归曙农社 | Dawnreturn Farms | DFA | civil | company.sector.red_stripe_vower.food_production | 语义行业：食品生产（food_production） |
| red_stripe_vower | 折桅船厂 | Brokenmast Shipyard | BSH | industry | company.sector.red_stripe_vower.heavy_industry | 语义行业：重工业（heavy_industry） |
| red_stripe_vower | 赎罪医院 | Penance Hospital | HOS | medical_research | company.sector.red_stripe_vower.medical_sciences | 语义行业：医药生科（medical_sciences） |
| red_stripe_vower | 砾誓矿业 | Gravelvow Mining | GRM | resources | company.sector.red_stripe_vower.mining | 语义行业：采矿（mining） |
| red_stripe_vower | 断梁材料 | Brokenbeam Materials | BRO | resources | company.sector.red_stripe_vower.refining | 语义行业：精炼（refining） |

#### [roider.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/roider.csv) · 星岩工会

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| roider | 岩笛民生合作社 | Rockpiper Provisions Cooperative | RKP | civil | company.roider.rockpiper_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| roider | 碎岩采掘公社 | Orebreaker Mining Commune | OBR | resources | company.roider.orebreaker_mining | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| roider | 科罗文拆船工坊 | Korovin Breakers Works | KBW | industry | company.roider.korovin_breakers | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| roider | 矿工医护合作社 | Minerwell Medical Cooperative | MWC | medical_research | company.roider.minerwell_medical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| roider | 深岩拓殖社 | Deepstone Frontier Cooperative | DFC | frontier | company.roider.deepstone_frontier | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| roider | 岩芯科技系统 | Corestone Technologies | COT | industry | company.sector.roider.advanced_materials | 语义行业：先进材料（advanced_materials） |
| roider | 矿工生活集团 | Minerlife Consumer Group | MGC | civil | company.sector.roider.consumer_goods | 语义行业：消费品（consumer_goods） |
| roider | 深井能源集团 | Deepwell Energy Group | DEG | resources | company.sector.roider.energy_processing | 语义行业：能源加工（energy_processing） |
| roider | 小行星星际物流 | Beltrock Interstellar Logistics | BIL | civil | company.sector.roider.fleet_services | 语义行业：舰队勤务（fleet_services） |
| roider | 岩笛食品集团 | Rockpiper Foods Group | RGF | civil | company.sector.roider.food_production | 语义行业：食品生产（food_production） |
| roider | 拆甲重工集团 | Platebreak Heavy Industries | PLA | industry | company.sector.roider.heavy_industry | 语义行业：重工业（heavy_industry） |
| roider | 矿灯生物医药 | Minerlight Biopharma | MIN | medical_research | company.sector.roider.medical_sciences | 语义行业：医药生科（medical_sciences） |
| roider | 碎星资源集团 | Orebreaker Resources Group | OGR | resources | company.sector.roider.mining | 语义行业：采矿（mining） |
| roider | 熔砾材料工业 | Meltgravel Materials | MMA | resources | company.sector.roider.refining | 语义行业：精炼（refining） |

#### [SCY.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SCY.csv) · 世界之树科研殖民地

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| SCY | 根庭民生合作社 | Rootcourt Provisions | ADG | civil | company.scy.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| SCY | 根线材料集团 | Rootline Materials Group | RLM | resources | company.scy.rootline_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| SCY | 根界轨道工坊 | Worldroot Orbital Works | WRC | industry | company.scy.worldroot_research_cooperative | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| SCY | 根界生医系统 | Worldroot Biomedical | ADH | medical_research | company.scy.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| SCY | 根界新业研究 | Worldroot Ventures | ADI | frontier | company.scy.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| SCY | 世界树实验室 | Yggdrasill Labs | YGG | industry | company.sector.scy.advanced_materials | 语义行业：先进材料（advanced_materials） |
| SCY | 树居生活社 | Treehome Society | TSO | civil | company.sector.scy.consumer_goods | 语义行业：消费品（consumer_goods） |
| SCY | 根能动力 | Rootcore Power | ROP | resources | company.sector.scy.energy_processing | 语义行业：能源加工（energy_processing） |
| SCY | 枝航勤务 | Branchfleet Services | BRS | civil | company.sector.scy.fleet_services | 语义行业：舰队勤务（fleet_services） |
| SCY | 根穗合作社 | Rootgrain Cooperative | OOT | civil | company.sector.scy.food_production | 语义行业：食品生产（food_production） |
| SCY | 赫菲斯托斯船厂 | Hephaestus Shipyard | HEP | industry | company.sector.scy.heavy_industry | 语义行业：重工业（heavy_industry） |
| SCY | 森芯生物 | Forestcore Bio | FOB | medical_research | company.sector.scy.medical_sciences | 语义行业：医药生科（medical_sciences） |
| SCY | 根脉采掘 | Rootvein Extraction | ROE | resources | company.sector.scy.mining | 语义行业：采矿（mining） |
| SCY | 年轮材料 | Ringwood Materials | ING | resources | company.sector.scy.refining | 语义行业：精炼（refining） |

#### [SGB.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SGB.csv) · 链戍集团军

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| SGB | 戍链供应合作社 | Chainward Supply Cooperative | ADJ | civil | company.sgb.civil_candidate | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| SGB | 链轨工业集团 | Chainrail Works | CRW | resources | company.sgb.chainrail_works | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| SGB | 链卫安保集团 | Chainward Security Group | CWG | industry | company.sgb.chainward_security_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| SGB | 链医勤务系统 | Chainmed Service Systems | ADK | medical_research | company.sgb.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| SGB | 链戍新业集团 | Shackles Ventures | ADL | frontier | company.sgb.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| SGB | 链网实验室 | Chainmesh Labs | CHL | industry | company.sector.sgb.advanced_materials | 语义行业：先进材料（advanced_materials） |
| SGB | 戍堡服务社 | Bastionline Services | BSE | civil | company.sector.sgb.consumer_goods | 语义行业：消费品（consumer_goods） |
| SGB | 栅能动力 | Gridlock Power | GRI | resources | company.sector.sgb.energy_processing | 语义行业：能源加工（energy_processing） |
| SGB | 监航勤务集团 | Watchchain Services Group | WGS | civil | company.sector.sgb.fleet_services | 语义行业：舰队勤务（fleet_services） |
| SGB | 锁穗食品 | Chainsheaf Foods | CHA | civil | company.sector.sgb.food_production | 语义行业：食品生产（food_production） |
| SGB | 枷铸重工集团 | Shackleforge Industries Group | SGI | industry | company.sector.sgb.heavy_industry | 语义行业：重工业（heavy_industry） |
| SGB | 链甲诊所 | Chainmed Clinic | CHC | medical_research | company.sector.sgb.medical_sciences | 语义行业：医药生科（medical_sciences） |
| SGB | 链轨矿业 | Chainrail Mining | CHM | resources | company.sector.sgb.mining | 语义行业：采矿（mining） |
| SGB | 锁钢材料 | Locksteel Materials | LOC | resources | company.sector.sgb.refining | 语义行业：精炼（refining） |

#### [shadow_ships.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/shadow_ships.csv) · 暗影重建局（WISP版）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| shadow_industry | 影市消费合作社 | Mirage Market Cooperative | MMC | civil | company.shadow_industry.mirage_market_cooperative | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| shadow_industry | 暗井材料集团 | Darkwell Materials Group | DMG | resources | company.shadow_industry.darkwell_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| shadow_industry | 影锻集团 | Umbra Forge Group | UMB | industry | company.shadow_industry.umbra_forge_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| shadow_industry | 帷护系统集团 | Veilcare Systems | VCS | medical_research | company.shadow_industry.veilcare_systems | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| shadow_industry | 影锻新业系统 | Umbra Ventures | ADM | frontier | company.shadow_industry.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| shadow_industry | 暗网科技系统 | Umbraweb Systems | UMS | industry | company.sector.shadow_industry.advanced_materials | 语义行业：先进材料（advanced_materials） |
| shadow_industry | 暮市消费集团 | Gloammarket Consumer Group | GGC | civil | company.sector.shadow_industry.consumer_goods | 语义行业：消费品（consumer_goods） |
| shadow_industry | 影核能源集团 | Shadowcore Energy Group | SHG | resources | company.sector.shadow_industry.energy_processing | 语义行业：能源加工（energy_processing） |
| shadow_industry | 隐梭星际物流 | Shadowdart Interstellar Logistics | INT | civil | company.sector.shadow_industry.fleet_services | 语义行业：舰队勤务（fleet_services） |
| shadow_industry | 影禾食品工业 | Shadegrain Food Industries | SFI | civil | company.sector.shadow_industry.food_production | 语义行业：食品生产（food_production） |
| shadow_industry | 帷锻重工集团 | Veilforge Heavy Industries | VEH | industry | company.sector.shadow_industry.heavy_industry | 语义行业：重工业（heavy_industry） |
| shadow_industry | 帷护生物医药 | Veilcare Biopharma | VEB | medical_research | company.sector.shadow_industry.medical_sciences | 语义行业：医药生科（medical_sciences） |
| shadow_industry | 暗井资源集团 | Darkwell Resources Group | DRE | resources | company.sector.shadow_industry.mining | 语义行业：采矿（mining） |
| shadow_industry | 幽钢材料工业 | Umbrasteel Materials | UMM | resources | company.sector.shadow_industry.refining | 语义行业：精炼（refining） |

#### [sikr.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sikr.csv) · 圣艾瑞斯联邦

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| sikr_saniris | 双澜民生公社 | Twinwave Provisions Commune | TPC | civil | company.sikr.twinwave_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| sikr_saniris | 海渊采掘社 | Abyssal Extraction Cooperative | AEC | resources | company.sikr.abyssal_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| sikr_saniris | 潮城船坞 | Tidecity Shipyards | TCS | industry | company.sikr.tidecity_shipyards | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| sikr_saniris | 澜心生医研究所 | Tideheart Biomedical Institute | TBI | medical_research | company.sikr.tideheart_biomedical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| sikr_saniris | 深蓝拓殖署 | Deepblue Colonization Bureau | DCB | frontier | company.sikr.deepblue_colonization | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| sikr_saniris | 深澜科技系统 | Deepwave Technologies | DTE | industry | company.sector.sikr_saniris.advanced_materials | 语义行业：先进材料（advanced_materials） |
| sikr_saniris | 海居消费集团 | Seacrest Consumer Group | SGC | civil | company.sector.sikr_saniris.consumer_goods | 语义行业：消费品（consumer_goods） |
| sikr_saniris | 潮核能源集团 | Tidecore Energy Group | TGE | resources | company.sector.sikr_saniris.energy_processing | 语义行业：能源加工（energy_processing） |
| sikr_saniris | 港潮星际航务 | Harbortide Interstellar Marine | HAI | civil | company.sector.sikr_saniris.fleet_services | 语义行业：舰队勤务（fleet_services） |
| sikr_saniris | 双澜食品集团 | Twinwave Foods Group | TWI | civil | company.sector.sikr_saniris.food_production | 语义行业：食品生产（food_production） |
| sikr_saniris | 澜城重工集团 | Tideforge Heavy Industries | TIH | industry | company.sector.sikr_saniris.heavy_industry | 语义行业：重工业（heavy_industry） |
| sikr_saniris | 澜愈生物医药 | Tideheal Biopharma | TIB | medical_research | company.sector.sikr_saniris.medical_sciences | 语义行业：医药生科（medical_sciences） |
| sikr_saniris | 渊脉资源集团 | Abyssalvein Resources Group | GRO | resources | company.sector.sikr_saniris.mining | 语义行业：采矿（mining） |
| sikr_saniris | 渊钢材料工业 | Deepsteel Materials | DEM | resources | company.sector.sikr_saniris.refining | 语义行业：精炼（refining） |

#### [Silence_K1eer4y.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Silence_K1eer4y.csv) · 人类联合帝国

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| Imperium_of_Man | 诺维斯民生集团 | Novus Provision Group | NPG | civil | company.imperium_of_man.novus_provision_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| Imperium_of_Man | 钯金材料集团 | Palladium Materials Group | PMG | resources | company.imperium_of_man.palladium_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| Imperium_of_Man | 维拉工业集团 | Veyra Industrial Group | VEI | industry | company.imperium_of_man.veyra_industrial_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| Imperium_of_Man | 以太系统集团 | Aetheric Systems Group | ASG | medical_research | company.imperium_of_man.aetheric_systems_group | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| Imperium_of_Man | 人类帝国诺维斯 | Novus Ventures Group | AAN | frontier | company.imperium_of_man.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| Imperium_of_Man | 机魂实验室 | Machinspirit Labs | MAL | industry | company.sector.imperium_of_man.advanced_materials | 语义行业：先进材料（advanced_materials） |
| Imperium_of_Man | 帝舍家居 | Regia Home | REH | civil | company.sector.imperium_of_man.consumer_goods | 语义行业：消费品（consumer_goods） |
| Imperium_of_Man | 神烛能源 | Votive Energy | VOT | resources | company.sector.imperium_of_man.energy_processing | 语义行业：能源加工（energy_processing） |
| Imperium_of_Man | 星诏航务 | Starwrit Marine | SMA | civil | company.sector.imperium_of_man.fleet_services | 语义行业：舰队勤务（fleet_services） |
| Imperium_of_Man | 诺仓农业社 | Novgranary Farms | NOV | civil | company.sector.imperium_of_man.food_production | 语义行业：食品生产（food_production） |
| Imperium_of_Man | 铁权重工集团 | Ironsee Industries Group | IGI | industry | company.sector.imperium_of_man.heavy_industry | 语义行业：重工业（heavy_industry） |
| Imperium_of_Man | 圣愈医院 | Sanctcare Hospital | SAH | medical_research | company.sector.imperium_of_man.medical_sciences | 语义行业：医药生科（medical_sciences） |
| Imperium_of_Man | 赤钯矿业 | Redpall Mining | EDP | resources | company.sector.imperium_of_man.mining | 语义行业：采矿（mining） |
| Imperium_of_Man | 圣钢材料 | Sanctsteel Materials | NCT | resources | company.sector.imperium_of_man.refining | 语义行业：精炼（refining） |

#### [stardustventures.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/stardustventures.csv) · 星尘风险投资公司（星尘冒险船包）

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| stardust_ventures | 彗路民生合作社 | Cometrail Provisions Cooperative | CPC | civil | company.stardustventures.cometrail_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| stardust_ventures | 星屑回收社 | Starduster Recovery Cooperative | SRC | resources | company.stardustventures.starduster_recovery | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| stardust_ventures | 远航船坞 | Longvoyage Shipyards | LVS | industry | company.stardustventures.longvoyage_shipyards | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| stardust_ventures | 深航生医研究所 | Deepcruise Bioscience Institute | DBI | medical_research | company.stardustventures.deepcruise_bioscience | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| stardust_ventures | 风眼开拓公司 | Stormeye Ventures | SEV | frontier | company.stardustventures.stormeye_ventures | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| stardust_ventures | 星图科技系统 | Starchart Systems | STS | industry | company.sector.stardust_ventures.advanced_materials | 语义行业：先进材料（advanced_materials） |
| stardust_ventures | 航梦消费科技 | Dreamwake Consumer Tech | DRT | civil | company.sector.stardust_ventures.consumer_goods | 语义行业：消费品（consumer_goods） |
| stardust_ventures | 风眼能源集团 | Stormeye Energy Group | STO | resources | company.sector.stardust_ventures.energy_processing | 语义行业：能源加工（energy_processing） |
| stardust_ventures | 深空星际物流 | Deepspace Interstellar Logistics | DEI | civil | company.sector.stardust_ventures.fleet_services | 语义行业：舰队勤务（fleet_services） |
| stardust_ventures | 彗穗食品工业 | Cometsheaf Food Industries | CFI | civil | company.sector.stardust_ventures.food_production | 语义行业：食品生产（food_production） |
| stardust_ventures | 远航重工系统 | Longvoyage Industrial Systems | LIS | industry | company.sector.stardust_ventures.heavy_industry | 语义行业：重工业（heavy_industry） |
| stardust_ventures | 彗医生物医药 | Cometmed Biopharma | COB | medical_research | company.sector.stardust_ventures.medical_sciences | 语义行业：医药生科（medical_sciences） |
| stardust_ventures | 星屑资源集团 | Starduster Resources Group | STG | resources | company.sector.stardust_ventures.mining | 语义行业：采矿（mining） |
| stardust_ventures | 流星材料工业 | Meteoric Materials | ETE | resources | company.sector.stardust_ventures.refining | 语义行业：精炼（refining） |

#### [Sylphon_RnD.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Sylphon_RnD.csv) · 希尔芬研究所

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| sylphon | 风铃消费集团 | Windbell Consumer Group | WCG | civil | company.sylphon.windbell_consumer_group | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| sylphon | 流风材料集团 | Sylph Materials Group | SGM | resources | company.sylphon.sylph_materials_group | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| sylphon | 风轨工业集团 | Sylph Rail Industries | SYR | industry | company.sylphon.sylphon_research_group | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| sylphon | 风栖生医系统 | Sylph Biomedical | ADN | medical_research | company.sylphon.medical_research_candidate | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| sylphon | 希尔芬新业研究 | Sylphon Ventures | ADO | frontier | company.sylphon.frontier_candidate | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| sylphon | 希尔芬实验室 | Sylphon Labs | SYL | industry | company.sector.sylphon.advanced_materials | 语义行业：先进材料（advanced_materials） |
| sylphon | 铃居生活 | Bellhome Living | BEL | civil | company.sector.sylphon.consumer_goods | 语义行业：消费品（consumer_goods） |
| sylphon | 风轨动力 | Windrail Power | WIP | resources | company.sector.sylphon.energy_processing | 语义行业：能源加工（energy_processing） |
| sylphon | 轻风航务 | Zephyrfleet Marine | ZEP | civil | company.sector.sylphon.fleet_services | 语义行业：舰队勤务（fleet_services） |
| sylphon | 风麦食品 | Windgrain Foods | WIF | civil | company.sector.sylphon.food_production | 语义行业：食品生产（food_production） |
| sylphon | 气动重工集团 | Aeroforge Industries Group | AER | industry | company.sector.sylphon.heavy_industry | 语义行业：重工业（heavy_industry） |
| sylphon | 清息医院 | Calmbreath Hospital | CAL | medical_research | company.sector.sylphon.medical_sciences | 语义行业：医药生科（medical_sciences） |
| sylphon | 气流矿业 | Aircurrent Mining | AIR | resources | company.sector.sylphon.mining | 语义行业：采矿（mining） |
| sylphon | 风晶材料 | Galecrystal Materials | GAL | resources | company.sector.sylphon.refining | 语义行业：精炼（refining） |

#### [TouchOfVanilla_vri.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/TouchOfVanilla_vri.csv) · 沃兰缇亚归复局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| vri | 复疆民生公社 | Revoldia Provisions Commune | RVP | civil | company.vri.revoldia_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| vri | 返土采掘联合体 | Reclaimsoil Extraction Combine | RSE | resources | company.vri.reclaimsoil_extraction | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| vri | 再铸船工社 | Recast Shipwrights Cooperative | VRS | industry | company.vri.recast_shipwrights | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| vri | 回春生医研究所 | Renewal Bioscience Institute | RBS | medical_research | company.vri.renewal_bioscience | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| vri | 旧疆开拓署 | Oldreach Frontier Authority | OFA | frontier | company.vri.oldreach_frontier | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| vri | 回春实验室 | Renewal Labs | LAB | industry | company.sector.vri.advanced_materials | 语义行业：先进材料（advanced_materials） |
| vri | 返居百货 | Reclaimhome Goods | RGO | civil | company.sector.vri.consumer_goods | 语义行业：消费品（consumer_goods） |
| vri | 旧壤电站 | Oldsoil Power | OLP | resources | company.sector.vri.energy_processing | 语义行业：能源加工（energy_processing） |
| vri | 旧疆航务 | Oldreach Marine | LDR | civil | company.sector.vri.fleet_services | 语义行业：舰队勤务（fleet_services） |
| vri | 复疆农社 | Revoldia Farms | REV | civil | company.sector.vri.food_production | 语义行业：食品生产（food_production） |
| vri | 重铸造船厂 | Reforge Shipyard | RSH | industry | company.sector.vri.heavy_industry | 语义行业：重工业（heavy_industry） |
| vri | 新生医院 | Newbirth Hospital | NEH | medical_research | company.sector.vri.medical_sciences | 语义行业：医药生科（medical_sciences） |
| vri | 返土采掘 | Reclaimsoil Extraction | REE | resources | company.sector.vri.mining | 语义行业：采矿（mining） |
| vri | 复铸材料厂 | Refound Materials Works | RWM | resources | company.sector.vri.refining | 语义行业：精炼（refining） |

#### [TTSC.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/TTSC.csv) · 速子特勤局

| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |
|---|---|---|---|---|---|---|
| TTSC | 密线民生合作社 | Cipherline Provisions Cooperative | CLP | civil | company.ttsc.cipherline_provisions | 旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务 |
| TTSC | 暗流采办联合社 | Underflow Procurement Union | UPU | resources | company.ttsc.underflow_procurement | 旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工 |
| TTSC | 特勤船坞 | Specialworks Slipways | SWS | industry | company.ttsc.specialworks_slipways | 旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料 |
| TTSC | 缄默生医所 | Silentwatch Biomedical Institute | SBI | medical_research | company.ttsc.silentwatch_biomedical | 旧宽类回退：医药科研（medical_research）；对应医药生科 |
| TTSC | 无痕新业公司 | Traceless Ventures | TRV | frontier | company.ttsc.traceless_ventures | 旧宽类回退：前沿（frontier）；属于未归类备用名称 |
| TTSC | 无声实验室 | Traceless Labs | TRA | industry | company.sector.ttsc.advanced_materials | 语义行业：先进材料（advanced_materials） |
| TTSC | 隐市百货 | Cryptomarket Goods | CRG | civil | company.sector.ttsc.consumer_goods | 语义行业：消费品（consumer_goods） |
| TTSC | 默能电力 | Silentflow Power | SIP | resources | company.sector.ttsc.energy_processing | 语义行业：能源加工（energy_processing） |
| TTSC | 潜航勤务 | Silentrun Services | SIL | civil | company.sector.ttsc.fleet_services | 语义行业：舰队勤务（fleet_services） |
| TTSC | 密穗食品社 | Ciphersheaf Foods | CIP | civil | company.sector.ttsc.food_production | 语义行业：食品生产（food_production） |
| TTSC | 特勤船业 | Specialworks Shipyard | SPE | industry | company.sector.ttsc.heavy_industry | 语义行业：重工业（heavy_industry） |
| TTSC | 缄默诊所 | Silentwatch Clinic | SIC | medical_research | company.sector.ttsc.medical_sciences | 语义行业：医药生科（medical_sciences） |
| TTSC | 暗流矿业 | Underflow Mining | UNM | resources | company.sector.ttsc.mining | 语义行业：采矿（mining） |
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
| unitedpamed | 联合研究院 | United Research Institute | URI | industry | company.sector.unitedpamed.advanced_materials | 语义行业：先进材料（advanced_materials） |
| unitedpamed | 鎏金家居 | Gilded Living | GIL | civil | company.sector.unitedpamed.consumer_goods | 语义行业：消费品（consumer_goods） |
| unitedpamed | 共同体能源 | Shared Grid Energy | SGE | resources | company.sector.unitedpamed.energy_processing | 语义行业：能源加工（energy_processing） |
| unitedpamed | 帕梅德航务 | Pamed Marine Operations | PMO | civil | company.sector.unitedpamed.fleet_services | 语义行业：舰队勤务（fleet_services） |
| unitedpamed | 丰约农庄 | Accord Harvest | AHA | civil | company.sector.unitedpamed.food_production | 语义行业：食品生产（food_production） |
| unitedpamed | 高塔重工 | Towerworks Industries | TOI | industry | company.sector.unitedpamed.heavy_industry | 语义行业：重工业（heavy_industry） |
| unitedpamed | 共济医院 | Commons Hospital | COH | medical_research | company.sector.unitedpamed.medical_sciences | 语义行业：医药生科（medical_sciences） |
| unitedpamed | 象牙矿业 | Ivory Dawn Mining | IDM | resources | company.sector.unitedpamed.mining | 语义行业：采矿（mining） |
| unitedpamed | 协晶材料 | Concordia Materials | ONC | resources | company.sector.unitedpamed.refining | 语义行业：精炼（refining） |
| xhanempire | 国教实验室 | Doctrinal Labs | DOL | industry | company.sector.xhanempire.advanced_materials | 语义行业：先进材料（advanced_materials） |
| xhanempire | 信众百货 | Dogma Goods | DOG | civil | company.sector.xhanempire.consumer_goods | 语义行业：消费品（consumer_goods） |
| xhanempire | 锡能电站 | Xhangrid Power | XHP | resources | company.sector.xhanempire.energy_processing | 语义行业：能源加工（energy_processing） |
| xhanempire | 律令航务 | Statute Marine | ATU | civil | company.sector.xhanempire.fleet_services | 语义行业：舰队勤务（fleet_services） |
| xhanempire | 教义农庄 | Doctrine Farms | DOF | civil | company.sector.xhanempire.food_production | 语义行业：食品生产（food_production） |
| xhanempire | 钧衡重工集团 | Glaive Industries Group | GGI | industry | company.sector.xhanempire.heavy_industry | 语义行业：重工业（heavy_industry） |
| xhanempire | 教廷医院 | Ecclesia Hospital | ECH | medical_research | company.sector.xhanempire.medical_sciences | 语义行业：医药生科（medical_sciences） |
| xhanempire | 锡罕矿业 | Xhan Mining | XHA | resources | company.sector.xhanempire.mining | 语义行业：采矿（mining） |
| xhanempire | 主权材料 | Sovereign Materials | SOV | resources | company.sector.xhanempire.refining | 语义行业：精炼（refining） |


## 4. 修改或新增名称适配

1. 只修改现有显示名时，优先使用游戏内 LunaLib 的 `company.displayNameOverridesZh/En`（按 `CompanyId=显示名`）或 `companyNames.player*`（仅五个玩家默认公司）；不改 CSV 和稳定身份。
2. 新增内置回退公司时，在 `sector_bourse/mod/sector_bourse/data/config/sector_bourse/company_catalog.d/` 添加或修改对应 CSV；若该文件需要随本模组固定清单发布，还要把文件名登记到 [`CompanyCatalogSettings.java`](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/CompanyCatalogSettings.java) 的 `BUILTIN_CATALOG_FILE_NAMES`。
3. 新增第三方 Mod 分片时，放到该 Mod 自己的 `data/config/sector_bourse/company_catalog.d/<ModId>.csv`，无需改动本模组代码；加载器会按规范 `SourceModId` 和唯一规范化键匹配。
4. 字段规则、10 列顺序和 Mod ID 匹配细则见 [公司目录与第三方 Mod 扩展](modding-extension.md)。
