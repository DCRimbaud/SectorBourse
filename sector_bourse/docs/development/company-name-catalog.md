# 公司名称与适配目录

适用范围：`0.9.x-preview` 测试线。本页列出公司名称的代码入口、CSV 数据位置，以及当前已经提供内置中英文名称适配的公司。实际运行结果以当前仓库的 CSV 和游戏内 `settings.json` 为准。

## 1. 名称来源与优先级

| 顺序 | 来源 | 仓库位置 | 说明 |
|---|---|---|---|
| 1 | 原版公司基础目录 | [`company_catalog.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.csv) | `SourceModId=vanilla`，当前 30 家公司 |
| 2 | 本模组玩家公司默认目录 | [`company_catalog.d/sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv) | `SourceModId=sector_bourse`，当前 5 家玩家势力默认公司 |
| 3 | 第三方 Mod 内置回退分片 | [`company_catalog.d/`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d) | 当前 53 个文件、305 条公司记录；仅在对应 Mod 启用且没有外部同名分片时使用 |
| 4 | 第三方 Mod 外部覆盖分片 | Mod 根目录的 `data/config/sector_bourse/company_catalog.d/<ModId>.csv` | 外部文件优先于本模组随包内置回退 |
| 5 | 玩家五类默认公司名 | `settings.json` 的 `companyNames.player*` | 映射到 `sector_bourse.csv` 的五个稳定 `CompanyId`；空字符串表示沿用 CSV 默认值 |
| 6 | 玩家自定义显示名覆盖 | `settings.json` 的 `company.displayNameOverridesZh` / `displayNameOverridesEn` | 按稳定 `CompanyId` 覆盖显示文本，只影响显示，不改变公司身份 |

公司目录按启用 Mod 的规范 `SourceModId` 精确匹配；精确没有命中时再尝试内置回退；仍没有命中时才使用 NFKC、小写、仅保留字母数字的规范化键回退。只有候选唯一时才接受，不做编辑距离或模糊猜测。玩家显示名覆盖不改变 CSV 中的中英文基础名、`CompanyId`、`Ticker`、持仓或历史。

上述 CSV 与外部覆盖提供人工确定的名称。公开且拥有合格运营产业、但没有专属分片或缺失类别的势力，会再进入 Rust 运行时命名：优先按匹配主题选词，没有主题命中时使用中性词根；生成条目带 `RUNTIME_GENERATED` 来源、稳定规范 ID 与逐势力诊断。`NO_COMPANY`、隐藏/可见性未知、没有合格运营产业或词库容量不足的势力不会强行生成，因此“没有专属 CSV”只表示未人工适配，不等于一定没有公司。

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

当前仓库共有 55 个公司目录 CSV 文件、340 条唯一公司记录：原版 30 条、本模组玩家默认公司 5 条、第三方 Mod 内置适配 305 条。当前全部记录的 `ChineseName` 与 `EnglishName` 均非空，且 `CompanyId` 与 `Ticker` 均无重复。

### 3.1 Starsector / 远行星号原版公司：`company_catalog.csv`

所属 Mod：Starsector / 远行星号原版；文件：[`company_catalog.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.csv)（`SourceModId=vanilla`）

| 势力中文名 | 势力 `FactionId` | 类别 `CategoryId` | 中文名 | EnglishName | Ticker |
|---|---|---|---|---|---|
| 霸主 | hegemony | civil | 哈尔登民生集团 | Halden Provisions Group | HPG |
| 霸主 | hegemony | resources | 科尔文材料集团 | Corvin Materials Group | CMG |
| 霸主 | hegemony | industry | 奥雷利安工业集团 | Aurelian Industrial Group | AIG |
| 霸主 | hegemony | medical_research | 霸主卡西安军医 | Hegemony Cassian Medical | AAA |
| 霸主 | hegemony | frontier | 霸主前沿产业集团 | Hegemony Frontier Industries | AAB |
| 速子科技 | tritachyon | civil | 三相基因集团 | TriArc Genomics Group | TRI |
| 速子科技 | tritachyon | resources | 速子矢量集团 | Tachyon Vector Group | TVS |
| 速子科技 | tritachyon | industry | 远洋系统集团 | Pelagic Systems Group | PDY |
| 速子科技 | tritachyon | medical_research | 速子三相生医 | TriArc Biomedical | AAC |
| 速子科技 | tritachyon | frontier | 速子科技前沿产业集团 | Tri-Tachyon Frontier Industries | AAD |
| 英仙座联盟 | persean_league | civil | 德墨忒尔农业集团 | Demeter Agricultural Group | DMT |
| 英仙座联盟 | persean_league | resources | 子午线金属集团 | Meridian Metals Group | MMD |
| 英仙座联盟 | persean_league | industry | 萨耳珀东工业集团 | Sarpedon Industrial Group | SAR |
| 英仙座联盟 | persean_league | medical_research | 英仙萨耳珀东生医 | Sarpedon Biomedical | AAE |
| 英仙座联盟 | persean_league | frontier | 英仙子午线新业 | Meridian Ventures | AAF |
| 辛达强权 | sindrian_diktat | civil | 德拉孔舰队系统 | Drakon Fleet Systems | DFS |
| 辛达强权 | sindrian_diktat | resources | 辛达安达拉达动力 | Andrada Fuel & Power | AFP |
| 辛达强权 | sindrian_diktat | industry | 辛达德拉孔国防 | Drakon Defense Systems | AAG |
| 辛达强权 | sindrian_diktat | medical_research | 普拉克斯民生供应集团 | Praxis Civil Supply Group | PCS |
| 辛达强权 | sindrian_diktat | frontier | 辛达普拉克斯新业 | Praxis Ventures | AAH |
| 卢德教会 | luddic_church | civil | 天佑丰收信托 | Providence Harvest Trust | PRV |
| 卢德教会 | luddic_church | resources | 圣化金属合作社 | Sanctified Metals Cooperative | SMT |
| 卢德教会 | luddic_church | industry | 卢德圣化军备 | Sanctified Arms Cooperative | AAI |
| 卢德教会 | luddic_church | medical_research | 卢德慈誓医疗 | Luddic Merciful Medical | AAJ |
| 卢德教会 | luddic_church | frontier | 卢德朝圣新业 | Pilgrim Ventures Trust | AAK |
| 非势力团体 | independent | civil | 自由农户合作社 | Freeholder Agricultural Cooperative | FAC |
| 非势力团体 | independent | resources | 边疆材料集团 | Solidax Materials Group | FMT |
| 非势力团体 | independent | industry | 轨道工厂制造公司 | Orbital Factory Manufacturing | OFM |
| 非势力团体 | independent | medical_research | 自由医师合作社 | Free Clinician Cooperative | AAL |
| 非势力团体 | independent | frontier | 独立者前沿产业集团 | Independent Frontier Industries | AAM |

### 3.2 玩家势力默认公司：`sector_bourse.csv`

文件：[`sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv)（`SourceModId=sector_bourse`）

所属 Mod：星区交易所（Sector Bourse）；所属势力：玩家（player）。

| Mod 中文名 | 势力中文名（FactionId） | 类别 `CategoryId` | 设置覆盖键 | 中文默认名 | English 默认名 | Ticker |
|---|---|---|---|---|---|---|
| 星区交易所（Sector Bourse） | 玩家（player） | civil | `companyNames.playerCivil` | 澄明民生供给 | Clarion Provisions | PLR |
| 星区交易所（Sector Bourse） | 玩家（player） | resources | `companyNames.playerResources` | 织流资源开发 | Weftstream Resources | FRC |
| 星区交易所（Sector Bourse） | 玩家（player） | industry | `companyNames.playerIndustry` | 构境精密重工 | Worldframe Heavy Industries | FCI |
| 星区交易所（Sector Bourse） | 玩家（player） | medical_research | `companyNames.playerMedicalResearch` | 知微生命科学 | Acumen Life Sciences | PLM |
| 星区交易所（Sector Bourse） | 玩家（player） | frontier | `companyNames.playerFrontier` | 映界深空探索 | Parallax Deep Exploration | PLF |

这五家公司同时支持 `company.displayNameOverridesZh` / `displayNameOverridesEn` 按稳定 `CompanyId` 做最后显示覆盖；`settings.json` 中默认覆盖文本为空。

### 3.3 第三方 Mod 内置名称适配：`company_catalog.d/*.csv`

以下 53 个分片是随本模组发布的内置回退名称适配，共 305 家公司。表内公司目录按势力分组，每组标明数量；公司格式为“中文名 / EnglishName [Ticker]”，每条公司名与 Ticker 分行显示。每行同时对应上方的同名 CSV 文件。

| CSV 文件 | Mod 中文名 | `SourceModId` | 势力中文名（FactionId） | 数量 | 已适配公司名称（中文 / EnglishName [Ticker]） |
|---|---|---|---|---:|---|
| [ArcLightBureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ArcLightBureau.csv) | 弧光设计局 | `ArcLightBureau` | 弧光设计局（TDB，5） | 5 | 弧庭民生合作社 / Arcourt Provisions [ADP]<br>弧光系统集团 / Arc Light Systems [ALS]<br>弧束工业集团 / Arcbeam Industries [ABI]<br>弧光生医系统 / Arclight Biomedical [ADQ]<br>弧光新业设计 / Arc Light Ventures [ADR] |
| [Avali_Mod_Core.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Avali_Mod_Core.csv) | AEF-阿瓦隆远征队 | `Avali_Mod_Core` | Avali 探索舰队（avali_explorer，5） | 5 | 羽巢民生合作社 / Feathernest Provisions Cooperative [FNC]<br>绒潮资源合作社 / Downstream Resources Cooperative [WCL]<br>天翼系统集团 / Aetherwing Systems Group [AWS]<br>暖羽研究合作社 / Warmplume Research Cooperative [AAU]<br>远巢探索工业 / Farnest Explorations [AAV] |
| [blackrock_driveyards.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/blackrock_driveyards.csv) | 黑石船坞 | `blackrock_driveyards` | 黑石（blackrock_driveyards，5） | 5 | 苔庭民生集团 / Mossgard Provisions Group [MLC]<br>玄岩材料集团 / Quarryline Materials Group [QLM]<br>黑曜锻造集团 / Obsidian Forge Group [OFG]<br>玄石医疗系统 / Sable Medical Systems [SMS]<br>曜隙新业系统 / Obsidian Gap Ventures [AAW] |
| [BlueSeaFisher.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/BlueSeaFisher.csv) | 蓝海渔业 | `BlueSeaFisher` | 蓝海渔业（BlueSeaFisher，5） | 5 | 蓝流渔业合作社 / Blue Current Fisheries [BCF]<br>潮脉资源集团 / Tideline Resources Group [TEG]<br>礁铸重工集团 / Reefcast Heavy Industries [HHI]<br>深蓝生物系统 / Deepblue Biosystems [AAX]<br>海图新业公司 / Seachart Ventures [AAY] |
| [Dia_TheBlueGlacier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Dia_TheBlueGlacier.csv) | 蓝冰河势力扩展 | `Dia_TheBlueGlacier` | 蓝冰河联合体（TheBlueGlacier，5） | 5 | 霜线民生集团 / Frostline Provisions [PGI]<br>霜库集团 / Rimevault Group [RVG]<br>蓝冰重工系统 / Blue Glacier Heavy Systems [ADS]<br>霜芯生医集团 / Frostcore Biomedical [ADT]<br>蓝冰新业联合体 / Blue Glacier Ventures [ADU] |
| [diableavionics.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/diableavionics.csv) | 恶魔航电 | `diableavionics` | 恶魔航电（diableavionics，5） | 5 | 烬穗民生集团 / Emberspire Provisions Group [EFI]<br>绯脉资源集团 / Crimsonvein Resources [SSG]<br>赤翼航电集团 / Crimson Wing Avionics [CWA]<br>赤羽生医系统 / Crimsonplume Biomedical [ABB]<br>赤翼新业系统 / Crimsonwing Ventures [ABC] |
| [EmergentThreats_IX_Revival.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/EmergentThreats_IX_Revival.csv) | 威胁渐显：第九战斗群复兴 | `EmergentThreats_IX_Revival` | 第九战斗群（ix_battlegroup，5）<br>三一世界（ix_trinity，5） | 10 | **第九战斗群（5）**<br>孤波民生联合体 / Soliton Provisions Consortium [SPC]<br>深锚资源系统 / Deepanchor Resources [NAI]<br>视差防务集团 / Parallax Defense Group [PXD]<br>低温战医系统 / Cryofield Medical Systems [ABR]<br>战群新业系统 / Battlegroup Ventures [ABS]<br><br>**三一世界（5）**<br>盟约民生集团 / Pact Provisions Group [PPG]<br>三序系统集团 / Triune Systems [TRS]<br>三序轨道工坊 / Trinity Orbital Works [TOW]<br>三愿生医系统 / Trivow Biomedical [ABT]<br>三序新业联合体 / Triune Ventures [ABU] |
| [Eridani_Combine.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Eridani_Combine.csv) | 天苑四-行星联合实业 | `Eridani_Combine` | 天苑四-行星联合实业（EridaniCombine，5） | 5 | 新曙民生集团 / Newdawn Provisions Group [NDP]<br>岩脉联合材料 / Vein Combine Materials [HCG]<br>穹轨工业联合体 / Orbitweave Industries [ABD]<br>新原生物合作社 / Newfield Bioscience [ABE]<br>联合新业公司 / Combine Ventures [ABF] |
| [FarsightDrive.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FarsightDrive.csv) | 远视驱动 | `FarsightDrive` | 远视驱动（Farsight_Drive，5） | 5 | 视界生活系统 / Horizon Living Systems [ABG]<br>深矢量资源集团 / Deepvector Resources [DVI]<br>远视系统集团 / Farsight Systems Group [FSY]<br>盲区生医集团 / Blindspot Biomedical [LVG]<br>远视新业系统 / Farsight Ventures [ABH] |
| [fob.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/fob.csv) | 博尔肯基金会 | `fob` | 博尔肯基金会（fob，5） | 5 | 丰藏民生信托 / Hoardwell Provisions Trust [QFI]<br>寂海采掘信托 / Stillsea Extraction Trust [ABJ]<br>深档基金会 / Deep Archive Foundation [DAF]<br>静库研究信托 / Quietvault Research Trust [ABK]<br>深档新业信托 / Deep Archive Ventures [ABL] |
| [FSF_MilitaryCorporation.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FSF_MilitaryCorporation.csv) | FSF军事公司 | `FSF_MilitaryCorporation` | FSF军事公司（aEP_FSF，5） | 5 | 安序民生集团 / Orderline Provisions Group [PWG]<br>固材资源集团 / Frontier Materials Group [FTM]<br>战线安全集团 / Frontline Security Group [FSG]<br>实战医疗系统 / Fieldwise Medical Systems [AAS]<br>快线新业集团 / Fastline Ventures [AAT] |
| [Goat_Aviation_Bureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Goat_Aviation_Bureau.csv) | 羊头航务局 | `Goat_Aviation_Bureau` | 羊头航务局（Goat_Aviation_Bureau，5） | 5 | 航角生活合作社 / Hornline Living Cooperative [ABM]<br>锚脊资源集团 / Anchorridge Resources [ABN]<br>冠坞工业集团 / Crownyard Industries [CYI]<br>高港医疗集团 / Highport Medical Group [HPM]<br>航务新业集团 / Bureau Ventures [ABO] |
| [HaloDynamicsShipIndustry.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HaloDynamicsShipIndustry.csv) | 光环动力舰船工业 | `HaloDynamicsShipIndustry` | 光环动力舰船工业（HSI，5） | 5 | 暗幕消费集团 / Vanta Consumer Group [VCG]<br>蜃景系统集团 / Mirage Systems Group [MSG]<br>光环动力工业集团 / Halo Dynamics Industrial Group [HDI]<br>光环暗幕生医 / Vanta Biomedical Systems [AAQ]<br>光环蜃景新业 / Mirage Ventures Group [AAR] |
| [Hdbyunm.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Hdbyunm.csv) | 威胁侵染 | `Hdbyunm` | 侵染威胁（threat_qr，5） | 5 | 围控生资合作社 / Containment Provisions Cooperative [NCP]<br>纳米熔炉联合体 / Nanoforge Collective [NFC]<br>红线围控系统 / Redline Containment Systems [RDL]<br>隔离生医系统 / Quarantine Biomedical [ADV]<br>侵染新业围控 / Threat Containment Ventures [ADW] |
| [HMI_brighton.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI_brighton.csv) | 布莱顿联邦 | `HMI_brighton` | 布莱顿（brighton，5） | 5 | 归途商贸合作社 / Refuge Exchange Cooperative [REC]<br>灯塔工业集团 / Beacon Industrial Group [BIG]<br>安港防务系统 / Haven Gate Defense Systems [HGD]<br>庇护医疗合作社 / Haven Medical Cooperative [AAZ]<br>新岸开发公司 / Newshore Development [ABA] |
| [HMI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI.csv) | 风险矿业公司 | `HMI` | 风险矿业（HMI，5） | 5 | 拓荒丰收信托 / Frontier Harvest Trust [FHT]<br>鸦行材料集团 / Ravenstride Materials Group [RVN]<br>拓险重工集团 / Prospector Heavy Industries [PHI]<br>红脉医疗系统 / Redvein Medical Systems [ABP]<br>风险新业集团 / Hazard Ventures [ABQ] |
| [Jadeite_design.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Jadeite_design.csv) | 翡翠工程局 | `Jadeite_design` | 翡翠工程局（Jadeite_design，5） | 5 | 石庭民生合作社 / Stonecourt Provisions [ABV]<br>硅庭材料集团 / Silicate Materials Group [SMG]<br>翡翠精密集团 / Jadeite Precision Group [JPG]<br>晶格生医系统 / Lattice Biomedical [ABW]<br>翡翠新业设计 / Jadeite Ventures [ABX] |
| [JKF.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/JKF.csv) | 极客联盟（J GEEK Federation） | `JKF` | 极客联盟（jkf，5）<br>极之道（jkf_PJ，5） | 10 | **极客联盟（5）**<br>极客民生合作社 / Federation Provisions Cooperative [FPC]<br>晶源矿业集团 / Crystal Origin Mining Group [COM]<br>极客锻造集团 / Geek Forge Group [GFG]<br>能晶生医合作社 / Crystalcare Cooperative [ABY]<br>极客新业系统 / Geek Ventures [ABZ]<br><br>**极之道（5）**<br>逆潮水产合作社 / Ripcurrent Aquaculture Cooperative [RAC]<br>终序动力集团 / Final Order Dynamics [FOD]<br>阶序材料集团 / Orderbound Materials [OBM]<br>逆序生医系统 / Counterorder Biomedical [ACA]<br>终序新业系统 / Final Order Ventures [ACB] |
| [kk.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kk.csv) | 天工联合船舶设计局 | `kk` | 天工联合船舶设计局（CFU，5） | 5 | 流光工坊集团 / Lumen Atelier Group [LAG]<br>晶格材料集团 / Lattice Materials Group [LMG]<br>天工集团 / Celestial Forge Group [CFG]<br>天工螺旋生医 / Helix Biomedical Systems [AAO]<br>天工棱镜新业 / Prism Ventures Consortium [AAP] |
| [knights_of_ludd.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/knights_of_ludd.csv) | 卢德骑士团 | `knights_of_ludd` | 卢德骑士团（knights_of_selkie，5） | 5 | 誓穗农粮信托 / Oathgrain Trust [OGT]<br>圣誓采掘信托 / Oathstone Extraction Trust [ACC]<br>誓盾防务集团 / Oathshield Defense Group [OSD]<br>慈誓医疗使命 / Merciful Oath Medical Mission [ACD]<br>骑士团新业信托 / Order Ventures Trust [ACE] |
| [LLI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/LLI.csv) | 楼兰军工综合体 | `LLI` | 楼兰军工综合体（LLI，5） | 5 | 楼兰民生供应集团 / Loulan Civil Supply Group [LCS]<br>楼兰材料集团 / Loulan Materials Group [LMA]<br>铁誓防务集团 / Ironvow Defense Group [IVD]<br>楼兰保全医疗 / Loulan Safeguard Medical [ACF]<br>楼兰新业公司 / Loulan Ventures [ACG] |
| [looted_sector_cn.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/looted_sector_cn.csv) | 绿皮星域 中文版 | `looted_sector_cn` | 血斧（ls_ba，5）<br>恶月（ls_bm，5）<br>死颅（ls_ds，5）<br>邪日（ls_es，5）<br>高夫（ls_go，5） | 25 | **血斧（5）**<br>赤爪生活合作社 / Redclaw Living Cooperative [RCI]<br>赤牙采掘联合体 / Redfang Extraction Union [ACH]<br>血斧承包集团 / Bloodaxe Contracting Group [BAC]<br>血契医疗公社 / Bloodpact Medical Commune [ACI]<br>血斧新业商社 / Bloodaxe Ventures [ACJ]<br><br>**恶月（5）**<br>夜掠商社 / Nightreave Trading House [NRS]<br>月铸工坊 / Moonmint Works [MMW]<br>银牙工业集团 / Silverfang Industries [ACK]<br>月市医疗商社 / Moonmarket Medical [ACL]<br>恶月新业商社 / Bad Moon Ventures [ACM]<br><br>**死颅（5）**<br>蓝运打捞集团 / Blueluck Salvage [BLS]<br>颅颚锻造集团 / Skullmaw Forge [SKF]<br>拾荒回收集团 / Scrapwake Recovery Group [SWE]<br>蓝骨医疗作坊 / Bluebone Medical Works [ACN]<br>死颅新业打捞 / Deathskull Ventures [ACO]<br><br>**邪日（5）**<br>红轮生活工坊 / Redwheel Living Works [RSW]<br>灰牙材料集团 / Ashfang Materials Group [AFM]<br>轰轮工业集团 / Blastwheel Industries [ACP]<br>疾驰医疗队 / Rapidcare Medical [ACQ]<br>邪日新业竞速 / Evil Sun Ventures [ACR]<br><br>**高夫（5）**<br>战日民生集团 / Warsun Provisions Group [WSP]<br>颚线材料集团 / Jawline Materials Group [JLM]<br>铁颚工业联合体 / Ironjaw Industrial Union [IJU]<br>战骨医疗系统 / Warbone Medical [ACS]<br>高夫新业工业 / Goff Ventures [ACT] |
| `Mayasuran Navy.csv` | 玛雅苏兰海军 | `Mayasuran Navy` | 玛雅苏兰（mayasura，5） | 5 | 玛雅苏兰国民供应 / Mayasuran National Supply [MNC]<br>玛雅苏兰资源开发 / Mayasuran Resource Development [MNR]<br>玛雅苏兰海军船坞 / Mayasuran Naval Yard [MNI]<br>玛雅苏兰海军医院 / Mayasuran Naval Hospital [MNM]<br>玛雅苏兰远洋开拓 / Mayasuran Oceanic Frontier [MNF] |
| [mik.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/mik.csv) | 秘甘智库 | `mik` | 秘甘智库（mik，5） | 5 | 橘园民生合作社 / Orangegrove Provisions Cooperative [OGP]<br>秘甘材料集团 / Mikan Materials Group [MKM]<br>智园工业集团 / Mikan Industrial Group [CGT]<br>知源生医集团 / Cognition Biomedical [ACU]<br>秘甘新业研究 / Mikan Ventures [ACV] |
| [misaier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/misaier.csv) | 迷赛尔科技 | `misaier` | 迷赛尔科技（misaier，5） | 5 | 迷赛尔民用工坊 / Civilian Works Cooperative [CWC]<br>幻配材料集团 / Assembly Materials Group [AMG]<br>幻理系统集团 / Mirage Logic Group [MLG]<br>幻合生医集团 / Mirage Biomedical [ACZ]<br>迷赛尔新业系统 / Misaier Ventures [ADA] |
| [MPS.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/MPS.csv) | 天船三星海物流 | `MPS` | 天船三星海物流（MirfakParcelService，5） | 5 | 航光消费合作社 / Waylight Consumer Cooperative [WLC]<br>蓝金工业服务集团 / Bluegold Industrial Services [BIS]<br>航途工业系统 / Wayline Industrial Systems [ACW]<br>航线医疗合作社 / Routeline Medical [ACX]<br>航途新业集团 / Wayline Ventures [ACY] |
| [ORK.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ORK.csv) | 布塔赫联盟 | `ORK` | 布塔赫联盟（orks，5） | 5 | 岩灶民生合作社 / Rockhearth Provisions [ADB]<br>岩垒工业联合体 / Rokworks Union [RKW]<br>岩脊工业集团 / Rokridge Industries [RKI]<br>岩脉医疗队 / Rockline Medical [ADC]<br>布塔赫新业联合体 / Bultach Ventures [ADD] |
| [Polaris_Prime.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Polaris_Prime.csv) | 北极星之首（Polaris Prime） | `Polaris_Prime` | 北极星（plsp，5） | 5 | 静线民生集团 / Hushline Provisions Group [HLP]<br>极星材料集团 / Guiding Star Materials Group [GSM]<br>寒矢系统集团 / Cryovector Systems [CVS]<br>寒区生医中心 / Coldfield Biomedical [ADE]<br>北极新业系统 / Polaris Ventures [ADF] |
| [Red_stripe.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Red_stripe.csv) | 红条骑士团 | `Red_stripe` | 红条骑士团（red_stripe，5）<br>红条誓言者（red_stripe_vower，5） | 10 | **红条骑士团（5）**<br>真知消费集团 / Verity Consumer Group [VER]<br>誓约能源集团 / Vow Energy Group [VEG]<br>圣约工业集团 / Testament Industrial Group [TIG]<br>红条圣约军医 / Testament Medical Systems [RSM]<br>红条信条新业 / Creed Ventures Group [RSF]<br><br>**红条誓言者（5）**<br>归曙民生合作社 / Dawnreturn Provisions Cooperative [DPC]<br>赤砾采掘工会 / Redgravel Extraction Union [REU]<br>断桅船台 / Brokenmast Slipways [BMS]<br>苦修野战医团 / Ascetic Field Medical Corps [AFC]<br>破誓控股 / Oathbreak Holdings [OBH] |
| [SCY.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SCY.csv) | 世界之树科研殖民地 | `SCY` | 世界之树科研殖民地（SCY，5） | 5 | 根庭民生合作社 / Rootcourt Provisions [ADG]<br>根线材料集团 / Rootline Materials Group [RLM]<br>根界轨道工坊 / Worldroot Orbital Works [WRC]<br>根界生医系统 / Worldroot Biomedical [ADH]<br>根界新业研究 / Worldroot Ventures [ADI] |
| [SGB.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SGB.csv) | 链戍集团军 | `SGB` | 链戍集团军（SGB，5） | 5 | 戍链供应合作社 / Chainward Supply Cooperative [ADJ]<br>链轨工业集团 / Chainrail Works [CRW]<br>链卫安保集团 / Chainward Security Group [CWG]<br>链医勤务系统 / Chainmed Service Systems [ADK]<br>链戍新业集团 / Shackles Ventures [ADL] |
| [shadow_ships.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/shadow_ships.csv) | 暗影重建局（WISP版） | `shadow_ships` | 暗影船坞（shadow_industry，5） | 5 | 影市消费合作社 / Mirage Market Cooperative [MMC]<br>暗井材料集团 / Darkwell Materials Group [DMG]<br>影锻集团 / Umbra Forge Group [UMB]<br>帷护系统集团 / Veilcare Systems [VCS]<br>影锻新业系统 / Umbra Ventures [ADM] |
| [Silence_K1eer4y.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Silence_K1eer4y.csv) | 人类联合帝国 | `Silence_K1eer4y` | 人类联合帝国（Imperium_of_Man，5） | 5 | 诺维斯民生集团 / Novus Provision Group [NPG]<br>钯金材料集团 / Palladium Materials Group [PMG]<br>维拉工业集团 / Veyra Industrial Group [VEI]<br>以太系统集团 / Aetheric Systems Group [ASG]<br>人类帝国诺维斯 / Novus Ventures Group [AAN] |
| [Sylphon_RnD.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Sylphon_RnD.csv) | 希尔芬研究所 | `Sylphon_RnD` | 希尔芬研究所（sylphon，5） | 5 | 风铃消费集团 / Windbell Consumer Group [WCG]<br>流风材料集团 / Sylph Materials Group [SGM]<br>风轨工业集团 / Sylph Rail Industries [SYR]<br>风栖生医系统 / Sylph Biomedical [ADN]<br>希尔芬新业研究 / Sylphon Ventures [ADO] |
| [XhanEmpire.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/XhanEmpire.csv) | 锡罕帝国 | `XhanEmpire` | 帕梅德共同体（unitedpamed，5）<br>锡罕帝国（xhanempire，5） | 10 | **帕梅德共同体（5）**<br>丰收盟约信托 / Harvest Accord Trust [HAT]<br>协和材料集团 / Concord Materials Group [CNM]<br>协和防务系统 / Concordia Defense Systems [CDY]<br>帕梅德高端医疗 / Pamed Elite Medical [ADX]<br>共同体新业信托 / Pamed Ventures Trust [ADY]<br><br>**锡罕帝国（5）**<br>教义民生集团 / Doctrine Provisions Group [DPV]<br>锡罕动力集团 / Xhan Power Group [XPG]<br>主权锻造集团 / Sovereign Forge Group [SFG]<br>国教医疗系统 / Xhan State Medical [ADZ]<br>主权新业集团 / Xhan Ventures [AEA] |
| [adversary.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/adversary.csv) | 乐园残响（Adversary） | `adversary` | 乐园残响（adversary，5） | 5 | 孤垒民生合作社 / Lonekeep Provisions Cooperative [LKC]<br>霜垣采掘公司 / Frostwall Extraction Company [FWE]<br>逆锋防务工坊 / Counterward Defense Works [CDW]<br>静区野战医院 / Quietzone Field Hospital [QFH]<br>遗境开拓公司 / Aftermath Frontiers [AMF] |
| [apex_design.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/apex_design.csv) | Apex设计集团 | `apex_design` | Apex设计集团（apex_design，5） | 5 | 工盟生活合作社 / Workercraft Living Cooperative [WKC]<br>锻脊材料社 / Forgeridge Materials Cooperative [FMS]<br>群峰船工联合社 / Summit Shipwrights Union [SSU]<br>工坊战医协作组 / Workshop Medical Collective [WMC]<br>共峰新业联合体 / Commonpeak Ventures [CPV] |
| [CFT.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/CFT.csv) | 卡特贸易公司 | `CFT` | 卡特贸易公司（CFT，5） | 5 | 自由灶港商社 / Freehaven Hearth Traders [FHH]<br>漂锚打捞行 / Driftanchor Salvage House [DAH]<br>烟湾船具工坊 / Smokebay Rigging Works [SRW]<br>远舷医务所 / Farside Infirmary [FSI]<br>无旗贸易行 / Flagless Trading House [FTH] |
| [CjyToyBox.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/CjyToyBox.csv) | 星际小卖部 | `CjyToyBox` | 幸存者（ctb_trader，5） | 5 | 复萌民生公社 / Rebloom Provisions Commune [RPC]<br>灰烬回收社 / Cinderhaul Salvage Cooperative [CSC]<br>续生制造工坊 / Continuance Fabrication Works [CFW]<br>复生生物研究所 / Reviva Bioscience Institute [RBI]<br>余烬拓殖公司 / Emberrest Colonization Company [ECC] |
| [domainReformed.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/domainReformed.csv) | 新人之领 | `domainReformed` | 重建主义者（DR，5） | 5 | 旧庭民生社 / Oldcourt Provisioning Society [OPS]<br>复域材料所 / Reclaimant Materials Bureau [RCM]<br>重序船工联合体 / Reorder Shipwrights Combine [RSC]<br>旧纪野战医团 / Domainfield Medical Corps [DMC]<br>新序拓殖公司 / Neworder Frontier Company [NRF] |
| [domhist.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/domhist.csv) | 人之领历史协会 | `domhist` | 人之领历史协会（domhist，5） | 5 | 藏史民生社 / Historyward Provisions Society [HPS]<br>旧库材料会 / Oldvault Materials Conservancy [OMC]<br>纪年修复工坊 / Annals Restoration Works [ARW]<br>忆庭生医所 / Mnemonic Biomedical Institute [MBI]<br>遗篇探索基金 / Legacypage Exploration Fund [LEF] |
| [Imperium.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Imperium.csv) | 星际帝国 | `Imperium` | 星际帝国（interstellarimperium，5） | 5 | 御灶民政公社 / Imperial Hearth Provisions Commune [IHC]<br>紫岩采掘署 / Porphyry Extraction Directorate [PED]<br>执政官船坞 / Consular Shipyards [CSY]<br>禁卫野战医团 / Praetorian Field Medical Corps [PMC]<br>帝权拓殖公司 / Imperial Writ Ventures [IWV] |
| [JYD.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/JYD.csv) | 鬣犬矿业 | `JYD` | 鬣犬矿业（JYD，5） | 5 | 狗星矿工合作社 / Dogstar Miners' Cooperative [DSC]<br>碎星采掘互助会 / Junkfield Mining Mutual [JMM]<br>废铁犬船坞 / Scrapdog Shipyard [SDS]<br>矿伤医务站 / Mineward Medical Post [MMP]<br>小行星拓荒队 / Asteroid Prospectors [ASP] |
| [kadur_remnant.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kadur_remnant.csv) | 卡杜尔残党 | `kadur_remnant` | 卡杜尔残党（kadur_remnant，5） | 5 | 遗民灶社 / Remnant Hearth Cooperative [RHC]<br>圣灰采掘会 / Sacredash Extraction Order [SEO]<br>殉道船台 / Martyrdom Slipways [MDS]<br>苦痕医团 / Scarward Medical Corps [SMC]<br>归乡朝圣社 / Homeward Pilgrim League [HPL] |
| [kyeltziv.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kyeltziv.csv) | 凯尔捷夫技术官僚 | `kyeltziv` | 凯尔捷夫技术官僚（kyeltziv，5） | 5 | 机巢生活社 / Dronehive Living Cooperative [DLC]<br>稀相采掘所 / Exoticphase Extraction Bureau [EEB]<br>同调无人机工坊 / Synchrodrone Works [SDW]<br>控域生医中心 / Controlfield Bioscience Center [CBC]<br>新技拓殖局 / Neotech Frontier Directorate [NFD] |
| [mayorate.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/mayorate.csv) | 市长领 | `mayorate` | 市长领（mayorate，5） | 5 | 自治领民生署 / Mayordom Provisions Directorate [MPD]<br>拓井采掘社 / Wellward Extraction Cooperative [WEC]<br>市政机造工坊 / Civic Machine Works [CMW]<br>机政医疗署 / Civic Health Directorate [CHD]<br>外域代行社 / Outland Mandate Agency [OMA] |
| [Nightcross.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Nightcross.csv) | 夜十字军械 | `Nightcross` | 夜十字军械（nightcross，5） | 5 | 夜垣民生合作社 / Nightwall Provisions Cooperative [NWP]<br>铸夜材料行 / Forgenight Materials House [FMH]<br>渡鸦军械工坊 / Ravenmark Ordnance Works [ROW]<br>夜巡野战医团 / Nightwatch Field Medical Corps [NFM]<br>星痕新业公司 / Starscar Ventures [SCV] |
| [nomads.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/nomads.csv) | 游牧民族 | `nomads` | 游牧民族（nomads，5） | 5 | 迁徙灶社 / Caravan Hearth Society [CHS]<br>浮牧采集社 / Driftherd Gathering Cooperative [DGC]<br>船舱工匠会 / Hullwake Artisans' Guild [HAG]<br>旅途医务舱 / Wayfarer Medical Bay [WMB]<br>无岸探索公司 / Shoreless Exploration Company [SEC] |
| [roider.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/roider.csv) | 星岩工会 | `roider` | 星岩工会（roider，5） | 5 | 岩笛民生合作社 / Rockpiper Provisions Cooperative [RKP]<br>碎岩采掘公社 / Orebreaker Mining Commune [OBR]<br>科罗文拆船工坊 / Korovin Breakers Works [KBW]<br>矿工医护合作社 / Minerwell Medical Cooperative [MWC]<br>深岩拓殖社 / Deepstone Frontier Cooperative [DFC] |
| [sikr.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sikr.csv) | 圣艾瑞斯联邦 | `sikr` | 圣艾瑞斯联邦（sikr_saniris，5） | 5 | 双澜民生公社 / Twinwave Provisions Commune [TPC]<br>海渊采掘社 / Abyssal Extraction Cooperative [AEC]<br>潮城船坞 / Tidecity Shipyards [TCS]<br>澜心生医研究所 / Tideheart Biomedical Institute [TBI]<br>深蓝拓殖署 / Deepblue Colonization Bureau [DCB] |
| [stardustventures.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/stardustventures.csv) | 星尘风险投资公司（星尘冒险船包） | `stardustventures` | 星尘风险投资公司（stardust_ventures，5） | 5 | 彗路民生合作社 / Cometrail Provisions Cooperative [CPC]<br>星屑回收社 / Starduster Recovery Cooperative [SRC]<br>远航船坞 / Longvoyage Shipyards [LVS]<br>深航生医研究所 / Deepcruise Bioscience Institute [DBI]<br>风眼开拓公司 / Stormeye Ventures [SEV] |
| [TouchOfVanilla_vri.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/TouchOfVanilla_vri.csv) | 沃兰缇亚归复局 | `TouchOfVanilla_vri` | 沃兰缇亚归复局（vri，5） | 5 | 复疆民生公社 / Revoldia Provisions Commune [RVP]<br>返土采掘联合体 / Reclaimsoil Extraction Combine [RSE]<br>再铸船工社 / Recast Shipwrights Cooperative [VRS]<br>回春生医研究所 / Renewal Bioscience Institute [RBS]<br>旧疆开拓署 / Oldreach Frontier Authority [OFA] |
| [TTSC.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/TTSC.csv) | 速子特勤局 | `TTSC` | 速子特勤局（TTSC，5） | 5 | 密线民生合作社 / Cipherline Provisions Cooperative [CLP]<br>暗流采办联合社 / Underflow Procurement Union [UPU]<br>特勤船坞 / Specialworks Slipways [SWS]<br>缄默生医所 / Silentwatch Biomedical Institute [SBI]<br>无痕新业公司 / Traceless Ventures [TRV] |

## 4. 修改或新增名称适配

1. 只修改现有显示名时，优先使用游戏内 LunaLib 的 `company.displayNameOverridesZh/En`（按 `CompanyId=显示名`）或 `companyNames.player*`（仅五个玩家默认公司）；不改 CSV 和稳定身份。
2. 新增内置回退公司时，在 `sector_bourse/mod/sector_bourse/data/config/sector_bourse/company_catalog.d/` 添加或修改对应 CSV；若该文件需要随本模组固定清单发布，还要把文件名登记到 [`CompanyCatalogSettings.java`](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/CompanyCatalogSettings.java) 的 `BUILTIN_CATALOG_FILE_NAMES`。
3. 新增第三方 Mod 分片时，放到该 Mod 自己的 `data/config/sector_bourse/company_catalog.d/<ModId>.csv`，无需改动本模组代码；加载器会按规范 `SourceModId` 和唯一规范化键匹配。
4. 字段规则、10 列顺序和 Mod ID 匹配细则见 [公司目录与第三方 Mod 扩展](modding-extension.md)。
