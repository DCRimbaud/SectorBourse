# 公司名称与适配目录

适用范围：`0.9.x-preview` 测试线。本页列出公司名称的代码入口、CSV 数据位置，以及当前已经提供内置中英文名称适配的公司。实际运行结果以当前仓库的 CSV 和游戏内 `settings.json` 为准。

## 1. 名称来源与优先级

| 顺序 | 来源 | 仓库位置 | 说明 |
|---|---|---|---|
| 1 | 原版公司基础目录 | [`company_catalog.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.csv) | `SourceModId=vanilla`，当前 30 家公司 |
| 2 | 本模组玩家公司默认目录 | [`company_catalog.d/sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv) | `SourceModId=sector_bourse`，当前 5 家玩家势力默认公司 |
| 3 | 第三方 Mod 内置回退分片 | [`company_catalog.d/`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d) | 当前 35 个文件、210 条公司记录；仅在对应 Mod 启用且没有外部同名分片时使用 |
| 4 | 第三方 Mod 外部覆盖分片 | Mod 根目录的 `data/config/sector_bourse/company_catalog.d/<ModId>.csv` | 外部文件优先于本模组随包内置回退 |
| 5 | 玩家五类默认公司名 | `settings.json` 的 `companyNames.player*` | 映射到 `sector_bourse.csv` 的五个稳定 `CompanyId`；空字符串表示沿用 CSV 默认值 |
| 6 | 玩家自定义显示名覆盖 | `settings.json` 的 `company.displayNameOverridesZh` / `displayNameOverridesEn` | 按稳定 `CompanyId` 覆盖显示文本，只影响显示，不改变公司身份 |

公司目录按启用 Mod 的规范 `SourceModId` 精确匹配；精确没有命中时再尝试内置回退；仍没有命中时才使用 NFKC、小写、仅保留字母数字的规范化键回退。只有候选唯一时才接受，不做编辑距离或模糊猜测。玩家显示名覆盖不改变 CSV 中的中英文基础名、`CompanyId`、`Ticker`、持仓或历史。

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

当前仓库共有 37 个公司目录 CSV 文件、245 条唯一公司记录：原版 30 条、本模组玩家默认公司 5 条、第三方 Mod 内置适配 210 条。当前全部记录的 `ChineseName` 与 `EnglishName` 均非空，且 `CompanyId` 与 `Ticker` 均无重复。

### 3.1 原版公司：`company_catalog.csv`

文件：[`company_catalog.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.csv)（`SourceModId=vanilla`）

| 势力 `FactionId` | 类别 `CategoryId` | 中文名 | EnglishName | Ticker |
|---|---|---|---|---|
| hegemony | civil | 哈尔登民生集团 | Halden Provisions Group | HPG |
| hegemony | resources | 科尔文材料集团 | Corvin Materials Group | CMG |
| hegemony | industry | 奥雷利安工业集团 | Aurelian Industrial Group | AIG |
| hegemony | medical_research | 霸主卡西安军医 | Hegemony Cassian Medical | AAA |
| hegemony | frontier | 霸主前沿产业集团 | Hegemony Frontier Industries | AAB |
| tritachyon | civil | 三相基因集团 | TriArc Genomics Group | TRI |
| tritachyon | resources | 速子矢量集团 | Tachyon Vector Group | TVS |
| tritachyon | industry | 远洋系统集团 | Pelagic Systems Group | PDY |
| tritachyon | medical_research | 速子三相生医 | TriArc Biomedical | AAC |
| tritachyon | frontier | 速子科技前沿产业集团 | Tri-Tachyon Frontier Industries | AAD |
| persean_league | civil | 德墨忒尔农业集团 | Demeter Agricultural Group | DMT |
| persean_league | resources | 子午线金属集团 | Meridian Metals Group | MMD |
| persean_league | industry | 萨耳珀东工业集团 | Sarpedon Industrial Group | SAR |
| persean_league | medical_research | 英仙萨耳珀东生医 | Sarpedon Biomedical | AAE |
| persean_league | frontier | 英仙子午线新业 | Meridian Ventures | AAF |
| sindrian_diktat | civil | 德拉孔舰队系统 | Drakon Fleet Systems | DFS |
| sindrian_diktat | resources | 辛达安达拉达动力 | Andrada Fuel & Power | AFP |
| sindrian_diktat | industry | 辛达德拉孔国防 | Drakon Defense Systems | AAG |
| sindrian_diktat | medical_research | 普拉克斯民生供应集团 | Praxis Civil Supply Group | PCS |
| sindrian_diktat | frontier | 辛达普拉克斯新业 | Praxis Ventures | AAH |
| luddic_church | civil | 天佑丰收信托 | Providence Harvest Trust | PRV |
| luddic_church | resources | 圣化金属合作社 | Sanctified Metals Cooperative | SMT |
| luddic_church | industry | 卢德圣化军备 | Sanctified Arms Cooperative | AAI |
| luddic_church | medical_research | 卢德慈誓医疗 | Luddic Merciful Medical | AAJ |
| luddic_church | frontier | 卢德朝圣新业 | Pilgrim Ventures Trust | AAK |
| independent | civil | 自由农户合作社 | Freeholder Agricultural Cooperative | FAC |
| independent | resources | 边疆材料集团 | Solidax Materials Group | FMT |
| independent | industry | 轨道工厂制造公司 | Orbital Factory Manufacturing | OFM |
| independent | medical_research | 自由医师合作社 | Free Clinician Cooperative | AAL |
| independent | frontier | 独立者前沿产业集团 | Independent Frontier Industries | AAM |

### 3.2 玩家势力默认公司：`sector_bourse.csv`

文件：[`sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv)（`SourceModId=sector_bourse`）

| 类别 `CategoryId` | 设置覆盖键 | 中文默认名 | English 默认名 | Ticker |
|---|---|---|---|---|
| civil | `companyNames.playerCivil` | 澄明民生供给 | Clarion Provisions | PLR |
| resources | `companyNames.playerResources` | 织流资源开发 | Weftstream Resources | FRC |
| industry | `companyNames.playerIndustry` | 构境精密重工 | Worldframe Heavy Industries | FCI |
| medical_research | `companyNames.playerMedicalResearch` | 知微生命科学 | Acumen Life Sciences | PLM |
| frontier | `companyNames.playerFrontier` | 映界深空探索 | Parallax Deep Exploration | PLF |

这五家公司同时支持 `company.displayNameOverridesZh` / `displayNameOverridesEn` 按稳定 `CompanyId` 做最后显示覆盖；`settings.json` 中默认覆盖文本为空。

### 3.3 第三方 Mod 内置名称适配：`company_catalog.d/*.csv`

以下 35 个分片是随本模组发布的内置回退名称适配，共 210 家公司。表内格式为“中文名 / EnglishName [Ticker]”。每行同时对应上方的同名 CSV 文件。

| CSV 文件 | `SourceModId` | 数量 | 已适配公司名称（中文 / EnglishName [Ticker]） |
|---|---|---:|---|
| [ArcLightBureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ArcLightBureau.csv) | `ArcLightBureau` | 5 | 弧庭民生合作社 / Arcourt Provisions [ADP]；弧光系统集团 / Arc Light Systems [ALS]；弧束工业集团 / Arcbeam Industries [ABI]；弧光生医系统 / Arclight Biomedical [ADQ]；弧光新业设计 / Arc Light Ventures [ADR] |
| [Avali_Mod_Core.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Avali_Mod_Core.csv) | `Avali_Mod_Core` | 5 | 羽巢民生合作社 / Feathernest Provisions Cooperative [FNC]；绒潮资源合作社 / Downstream Resources Cooperative [WCL]；天翼系统集团 / Aetherwing Systems Group [AWS]；暖羽研究合作社 / Warmplume Research Cooperative [AAU]；远巢探索工业 / Farnest Explorations [AAV] |
| [blackrock_driveyards.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/blackrock_driveyards.csv) | `blackrock_driveyards` | 5 | 苔庭民生集团 / Mossgard Provisions Group [MLC]；玄岩材料集团 / Quarryline Materials Group [QLM]；黑曜锻造集团 / Obsidian Forge Group [OFG]；玄石医疗系统 / Sable Medical Systems [SMS]；曜隙新业系统 / Obsidian Gap Ventures [AAW] |
| [BlueSeaFisher.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/BlueSeaFisher.csv) | `BlueSeaFisher` | 5 | 蓝流渔业合作社 / Blue Current Fisheries [BCF]；潮脉资源集团 / Tideline Resources Group [TEG]；礁铸重工集团 / Reefcast Heavy Industries [HHI]；深蓝生物系统 / Deepblue Biosystems [AAX]；海图新业公司 / Seachart Ventures [AAY] |
| [Dia_TheBlueGlacier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Dia_TheBlueGlacier.csv) | `Dia_TheBlueGlacier` | 5 | 霜线民生集团 / Frostline Provisions [PGI]；霜库集团 / Rimevault Group [RVG]；蓝冰重工系统 / Blue Glacier Heavy Systems [ADS]；霜芯生医集团 / Frostcore Biomedical [ADT]；蓝冰新业联合体 / Blue Glacier Ventures [ADU] |
| [diableavionics.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/diableavionics.csv) | `diableavionics` | 5 | 烬穗民生集团 / Emberspire Provisions Group [EFI]；绯脉资源集团 / Crimsonvein Resources [SSG]；赤翼航电集团 / Crimson Wing Avionics [CWA]；赤羽生医系统 / Crimsonplume Biomedical [ABB]；赤翼新业系统 / Crimsonwing Ventures [ABC] |
| [EmergentThreats_IX_Revival.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/EmergentThreats_IX_Revival.csv) | `EmergentThreats_IX_Revival` | 10 | 孤波民生联合体 / Soliton Provisions Consortium [SPC]；深锚资源系统 / Deepanchor Resources [NAI]；视差防务集团 / Parallax Defense Group [PXD]；低温战医系统 / Cryofield Medical Systems [ABR]；战群新业系统 / Battlegroup Ventures [ABS]；盟约民生集团 / Pact Provisions Group [PPG]；三序系统集团 / Triune Systems [TRS]；三序轨道工坊 / Trinity Orbital Works [TOW]；三愿生医系统 / Trivow Biomedical [ABT]；三序新业联合体 / Triune Ventures [ABU] |
| [Eridani_Combine.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Eridani_Combine.csv) | `Eridani_Combine` | 5 | 新曙民生集团 / Newdawn Provisions Group [NDP]；岩脉联合材料 / Vein Combine Materials [HCG]；穹轨工业联合体 / Orbitweave Industries [ABD]；新原生物合作社 / Newfield Bioscience [ABE]；联合新业公司 / Combine Ventures [ABF] |
| [FarsightDrive.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FarsightDrive.csv) | `FarsightDrive` | 5 | 视界生活系统 / Horizon Living Systems [ABG]；深矢量资源集团 / Deepvector Resources [DVI]；远视系统集团 / Farsight Systems Group [FSY]；盲区生医集团 / Blindspot Biomedical [LVG]；远视新业系统 / Farsight Ventures [ABH] |
| [fob.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/fob.csv) | `fob` | 5 | 丰藏民生信托 / Hoardwell Provisions Trust [QFI]；寂海采掘信托 / Stillsea Extraction Trust [ABJ]；深档基金会 / Deep Archive Foundation [DAF]；静库研究信托 / Quietvault Research Trust [ABK]；深档新业信托 / Deep Archive Ventures [ABL] |
| [FSF_MilitaryCorporation.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/FSF_MilitaryCorporation.csv) | `FSF_MilitaryCorporation` | 5 | 安序民生集团 / Orderline Provisions Group [PWG]；固材资源集团 / Frontier Materials Group [FTM]；战线安全集团 / Frontline Security Group [FSG]；实战医疗系统 / Fieldwise Medical Systems [AAS]；快线新业集团 / Fastline Ventures [AAT] |
| [Goat_Aviation_Bureau.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Goat_Aviation_Bureau.csv) | `Goat_Aviation_Bureau` | 5 | 航角生活合作社 / Hornline Living Cooperative [ABM]；锚脊资源集团 / Anchorridge Resources [ABN]；冠坞工业集团 / Crownyard Industries [CYI]；高港医疗集团 / Highport Medical Group [HPM]；航务新业集团 / Bureau Ventures [ABO] |
| [HaloDynamicsShipIndustry.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HaloDynamicsShipIndustry.csv) | `HaloDynamicsShipIndustry` | 5 | 暗幕消费集团 / Vanta Consumer Group [VCG]；蜃景系统集团 / Mirage Systems Group [MSG]；光环动力工业集团 / Halo Dynamics Industrial Group [HDI]；光环暗幕生医 / Vanta Biomedical Systems [AAQ]；光环蜃景新业 / Mirage Ventures Group [AAR] |
| [Hdbyunm.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Hdbyunm.csv) | `Hdbyunm` | 5 | 围控生资合作社 / Containment Provisions Cooperative [NCP]；纳米熔炉联合体 / Nanoforge Collective [NFC]；红线围控系统 / Redline Containment Systems [RDL]；隔离生医系统 / Quarantine Biomedical [ADV]；侵染新业围控 / Threat Containment Ventures [ADW] |
| [HMI_brighton.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI_brighton.csv) | `HMI_brighton` | 5 | 归途商贸合作社 / Refuge Exchange Cooperative [REC]；灯塔工业集团 / Beacon Industrial Group [BIG]；安港防务系统 / Haven Gate Defense Systems [HGD]；庇护医疗合作社 / Haven Medical Cooperative [AAZ]；新岸开发公司 / Newshore Development [ABA] |
| [HMI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/HMI.csv) | `HMI` | 5 | 拓荒丰收信托 / Frontier Harvest Trust [FHT]；鸦行材料集团 / Ravenstride Materials Group [RVN]；拓险重工集团 / Prospector Heavy Industries [PHI]；红脉医疗系统 / Redvein Medical Systems [ABP]；风险新业集团 / Hazard Ventures [ABQ] |
| [Jadeite_design.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Jadeite_design.csv) | `Jadeite_design` | 5 | 石庭民生合作社 / Stonecourt Provisions [ABV]；硅庭材料集团 / Silicate Materials Group [SMG]；翡翠精密集团 / Jadeite Precision Group [JPG]；晶格生医系统 / Lattice Biomedical [ABW]；翡翠新业设计 / Jadeite Ventures [ABX] |
| [JKF.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/JKF.csv) | `JKF` | 10 | 极客民生合作社 / Federation Provisions Cooperative [FPC]；晶源矿业集团 / Crystal Origin Mining Group [COM]；极客锻造集团 / Geek Forge Group [GFG]；能晶生医合作社 / Crystalcare Cooperative [ABY]；极客新业系统 / Geek Ventures [ABZ]；逆潮水产合作社 / Ripcurrent Aquaculture Cooperative [RAC]；终序动力集团 / Final Order Dynamics [FOD]；阶序材料集团 / Orderbound Materials [OBM]；逆序生医系统 / Counterorder Biomedical [ACA]；终序新业系统 / Final Order Ventures [ACB] |
| [kk.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/kk.csv) | `kk` | 5 | 流光工坊集团 / Lumen Atelier Group [LAG]；晶格材料集团 / Lattice Materials Group [LMG]；天工集团 / Celestial Forge Group [CFG]；天工螺旋生医 / Helix Biomedical Systems [AAO]；天工棱镜新业 / Prism Ventures Consortium [AAP] |
| [knights_of_ludd.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/knights_of_ludd.csv) | `knights_of_ludd` | 5 | 誓穗农粮信托 / Oathgrain Trust [OGT]；圣誓采掘信托 / Oathstone Extraction Trust [ACC]；誓盾防务集团 / Oathshield Defense Group [OSD]；慈誓医疗使命 / Merciful Oath Medical Mission [ACD]；骑士团新业信托 / Order Ventures Trust [ACE] |
| [LLI.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/LLI.csv) | `LLI` | 5 | 楼兰民生供应集团 / Loulan Civil Supply Group [LCS]；楼兰材料集团 / Loulan Materials Group [LMA]；铁誓防务集团 / Ironvow Defense Group [IVD]；楼兰保全医疗 / Loulan Safeguard Medical [ACF]；楼兰新业公司 / Loulan Ventures [ACG] |
| [looted_sector_cn.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/looted_sector_cn.csv) | `looted_sector_cn` | 25 | 赤爪生活合作社 / Redclaw Living Cooperative [RCI]；赤牙采掘联合体 / Redfang Extraction Union [ACH]；血斧承包集团 / Bloodaxe Contracting Group [BAC]；血契医疗公社 / Bloodpact Medical Commune [ACI]；血斧新业商社 / Bloodaxe Ventures [ACJ]；夜掠商社 / Nightreave Trading House [NRS]；月铸工坊 / Moonmint Works [MMW]；银牙工业集团 / Silverfang Industries [ACK]；月市医疗商社 / Moonmarket Medical [ACL]；恶月新业商社 / Bad Moon Ventures [ACM]；蓝运打捞集团 / Blueluck Salvage [BLS]；颅颚锻造集团 / Skullmaw Forge [SKF]；拾荒回收集团 / Scrapwake Recovery Group [SWE]；蓝骨医疗作坊 / Bluebone Medical Works [ACN]；死颅新业打捞 / Deathskull Ventures [ACO]；红轮生活工坊 / Redwheel Living Works [RSW]；灰牙材料集团 / Ashfang Materials Group [AFM]；轰轮工业集团 / Blastwheel Industries [ACP]；疾驰医疗队 / Rapidcare Medical [ACQ]；邪日新业竞速 / Evil Sun Ventures [ACR]；战日民生集团 / Warsun Provisions Group [WSP]；颚线材料集团 / Jawline Materials Group [JLM]；铁颚工业联合体 / Ironjaw Industrial Union [IJU]；战骨医疗系统 / Warbone Medical [ACS]；高夫新业工业 / Goff Ventures [ACT] |
| `Mayasuran Navy.csv` | `Mayasuran Navy` | 5 | 玛雅苏兰国民供应 / Mayasuran National Supply [MNC]；玛雅苏兰资源开发 / Mayasuran Resource Development [MNR]；玛雅苏兰海军船坞 / Mayasuran Naval Yard [MNI]；玛雅苏兰海军医院 / Mayasuran Naval Hospital [MNM]；玛雅苏兰远洋开拓 / Mayasuran Oceanic Frontier [MNF] |
| [mik.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/mik.csv) | `mik` | 5 | 橘园民生合作社 / Orangegrove Provisions Cooperative [OGP]；秘甘材料集团 / Mikan Materials Group [MKM]；智园工业集团 / Mikan Industrial Group [CGT]；知源生医集团 / Cognition Biomedical [ACU]；秘甘新业研究 / Mikan Ventures [ACV] |
| [misaier.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/misaier.csv) | `misaier` | 5 | 迷赛尔民用工坊 / Civilian Works Cooperative [CWC]；幻配材料集团 / Assembly Materials Group [AMG]；幻理系统集团 / Mirage Logic Group [MLG]；幻合生医集团 / Mirage Biomedical [ACZ]；迷赛尔新业系统 / Misaier Ventures [ADA] |
| [MPS.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/MPS.csv) | `MPS` | 5 | 航光消费合作社 / Waylight Consumer Cooperative [WLC]；蓝金工业服务集团 / Bluegold Industrial Services [BIS]；航途工业系统 / Wayline Industrial Systems [ACW]；航线医疗合作社 / Routeline Medical [ACX]；航途新业集团 / Wayline Ventures [ACY] |
| [ORK.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/ORK.csv) | `ORK` | 5 | 岩灶民生合作社 / Rockhearth Provisions [ADB]；岩垒工业联合体 / Rokworks Union [RKW]；岩脊工业集团 / Rokridge Industries [RKI]；岩脉医疗队 / Rockline Medical [ADC]；布塔赫新业联合体 / Bultach Ventures [ADD] |
| [Polaris_Prime.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Polaris_Prime.csv) | `Polaris_Prime` | 5 | 静线民生集团 / Hushline Provisions Group [HLP]；极星材料集团 / Guiding Star Materials Group [GSM]；寒矢系统集团 / Cryovector Systems [CVS]；寒区生医中心 / Coldfield Biomedical [ADE]；北极新业系统 / Polaris Ventures [ADF] |
| [Red_stripe.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Red_stripe.csv) | `Red_stripe` | 5 | 真知消费集团 / Verity Consumer Group [VER]；誓约能源集团 / Vow Energy Group [VEG]；圣约工业集团 / Testament Industrial Group [TIG]；红条圣约军医 / Testament Medical Systems [RSM]；红条信条新业 / Creed Ventures Group [RSF] |
| [SCY.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SCY.csv) | `SCY` | 5 | 根庭民生合作社 / Rootcourt Provisions [ADG]；根线材料集团 / Rootline Materials Group [RLM]；根界轨道工坊 / Worldroot Orbital Works [WRC]；根界生医系统 / Worldroot Biomedical [ADH]；根界新业研究 / Worldroot Ventures [ADI] |
| [SGB.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/SGB.csv) | `SGB` | 5 | 戍链供应合作社 / Chainward Supply Cooperative [ADJ]；链轨工业集团 / Chainrail Works [CRW]；链卫安保集团 / Chainward Security Group [CWG]；链医勤务系统 / Chainmed Service Systems [ADK]；链戍新业集团 / Shackles Ventures [ADL] |
| [shadow_ships.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/shadow_ships.csv) | `shadow_ships` | 5 | 影市消费合作社 / Mirage Market Cooperative [MMC]；暗井材料集团 / Darkwell Materials Group [DMG]；影锻集团 / Umbra Forge Group [UMB]；帷护系统集团 / Veilcare Systems [VCS]；影锻新业系统 / Umbra Ventures [ADM] |
| [Silence_K1eer4y.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Silence_K1eer4y.csv) | `Silence_K1eer4y` | 5 | 诺维斯民生集团 / Novus Provision Group [NPG]；钯金材料集团 / Palladium Materials Group [PMG]；维拉工业集团 / Veyra Industrial Group [VEI]；以太系统集团 / Aetheric Systems Group [ASG]；人类帝国诺维斯 / Novus Ventures Group [AAN] |
| [Sylphon_RnD.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/Sylphon_RnD.csv) | `Sylphon_RnD` | 5 | 风铃消费集团 / Windbell Consumer Group [WCG]；流风材料集团 / Sylph Materials Group [SGM]；风轨工业集团 / Sylph Rail Industries [SYR]；风栖生医系统 / Sylph Biomedical [ADN]；希尔芬新业研究 / Sylphon Ventures [ADO] |
| [XhanEmpire.csv](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/XhanEmpire.csv) | `XhanEmpire` | 10 | 丰收盟约信托 / Harvest Accord Trust [HAT]；协和材料集团 / Concord Materials Group [CNM]；协和防务系统 / Concordia Defense Systems [CDY]；帕梅德高端医疗 / Pamed Elite Medical [ADX]；共同体新业信托 / Pamed Ventures Trust [ADY]；教义民生集团 / Doctrine Provisions Group [DPV]；锡罕动力集团 / Xhan Power Group [XPG]；主权锻造集团 / Sovereign Forge Group [SFG]；国教医疗系统 / Xhan State Medical [ADZ]；主权新业集团 / Xhan Ventures [AEA] |

## 4. 修改或新增名称适配

1. 只修改现有显示名时，优先使用游戏内 LunaLib 的 `company.displayNameOverridesZh/En`（按 `CompanyId=显示名`）或 `companyNames.player*`（仅五个玩家默认公司）；不改 CSV 和稳定身份。
2. 新增内置回退公司时，在 `sector_bourse/mod/sector_bourse/data/config/sector_bourse/company_catalog.d/` 添加或修改对应 CSV；若该文件需要随本模组固定清单发布，还要把文件名登记到 [`CompanyCatalogSettings.java`](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/CompanyCatalogSettings.java) 的 `BUILTIN_CATALOG_FILE_NAMES`。
3. 新增第三方 Mod 分片时，放到该 Mod 自己的 `data/config/sector_bourse/company_catalog.d/<ModId>.csv`，无需改动本模组代码；加载器会按规范 `SourceModId` 和唯一规范化键匹配。
4. 字段规则、10 列顺序和 Mod ID 匹配细则见 [公司目录与第三方 Mod 扩展](modding-extension.md)。
