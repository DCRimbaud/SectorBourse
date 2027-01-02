# 公司目录与第三方 Mod 扩展

本页说明第三方 Mod 如何提供 Sector Bourse 公司目录分片、身份如何稳定匹配、语言与安装包怎样生成，以及扩展时必须遵守的边界。发布元数据的完整字段规则见 [Mod 元数据与双语安装包](../modding/mod-metadata.md)。

## 1. 扩展边界

Sector Bourse 只通过 Starsector 的 `SettingsAPI`/`ModManagerAPI` 读取已启用 Mod 的数据：

- 不枚举游戏目录、不扫描未启用 Mod、不重打包或修改第三方 Mod；
- 第三方公司目录以“一个 Mod 对应一个 CSV 分片”的方式提供；
- 运行时读取到的是不可变观察，公司是否挂牌仍由 Rust 生命周期、市场和目录投影决定；提供目录条目不会绕过上市门槛或创建股票；
- 目录 `CompanyId` 与稳定身份一经进入存档，不因显示名或 Ticker 改名而改变；改名只影响显示。

## 2. 公司目录分片

### 2.1 文件位置与命名

第三方 Mod 在自己的根目录提供：

```text
data/config/sector_bourse/company_catalog.d/<ModId>.csv
```

例如启用 Mod 的 ID 是 `MyMod`，优先尝试：

- `MyMod.csv`（原样）
- `mymod.csv`（小写）
- `mymod.csv` 在空格替换为 `-` 或 `_` 后的安全文件名

文件名 token 不允许路径分隔符、控制字符、Windows 禁止字符、`.`/`..` 或首尾空白。加载器不会遍历目录，而是按确定性的候选路径调用宿主 `loadCSV`；缺失文件视为没有分片。第三方外部文件优先于本模组随包发布的同名兼容回退，单个第三方分片解析失败只跳过该分片并记录警告，不阻断其它来源。

### 2.2 CSV 列

分片必须使用 UTF-8、带表头，并恰好包含以下 10 列：

```csv
CompanyId,ProfileId,SourceModId,FactionId,CategoryId,ChineseName,EnglishName,Ticker,CatalogSource,RuntimeState
```

| 列 | 含义与约束 |
|---|---|
| `CompanyId` | 稳定公司身份，非空、最多 192 个 UTF-16 code unit；同一目录内唯一 |
| `ProfileId` | 公司画像身份，非空、最多 192 个 UTF-16 code unit |
| `SourceModId` | 规范来源 Mod ID，非空、最多 128 个 UTF-16 code unit；同一分片必须全部相同 |
| `FactionId` | 所属势力 ID，非空、最多 128 个 UTF-16 code unit；同一势力可对应多个具体行业，以 `ProfileId` 区分 |
| `CategoryId` | 宽口径经济类别，如 `civil`、`resources`、`industry`；非空、最多 64 个 UTF-16 code unit |
| `ChineseName` | 简体中文显示名，非空、最多 10 个 Unicode code point |
| `EnglishName` | 英文显示名，非空、最多 64 个 code point |
| `Ticker` | `2–5` 个大写 ASCII 字母或数字，例如 `FRC` |
| `CatalogSource` | 目录来源标记，非空、最多 64 个 UTF-16 code unit；常见值有 `MANUAL`、`DEFAULT_FACTION_TEMPLATE` |
| `RuntimeState` | 建议生命周期状态；常用状态包括 `PUBLIC`、`ELIGIBLE_UNLISTED`、`DORMANT`、`CANDIDATE`、`LISTING_REVIEW`、`LISTING_APPROVED`、`PENDING_LISTING` |

公司目录通过 Rust ABI155 定向校验：重复 `CompanyId`、重复 `(FactionId, ProfileId)`、空/非法字段或与文件来源不一致的 `SourceModId` 都会被拒绝。不会把坏分片的部分行零散合入。

同一 Mod 分片可以在相同 `SourceModId` 下登记该 Mod 的多个势力（包括中途抵达的分裂势力），每个已适配势力提供九条 `company.sector.<势力>.<行业>` 语义行业记录，不再提供旧五宽类回退行。手工分片和外部覆盖仍优先；没有专属分片的公开合格势力由运行时命名根据势力名称、背景描述、公开标签与实际产业证据补齐缺失行业，并生成稳定的中英文名和诊断。背景描述与名称证据的权重高于当前产业标签；类别没有对应主题证据时只使用通用公司形式，不生成未经观察的“生物科技/研究所”等业务后缀。`NO_COMPANY`、隐藏势力、没有合格运营产业的势力不会生成公司。

## 3. Mod ID 匹配与兼容

`SourceModId` 始终是决定公司身份和可移植编号的规范值，不能根据启用时的 mod ID 大小写或标点变化改写。加载顺序为：

1. 先尝试所有启用 Mod 的精确 ID 匹配外部文件；
2. 精确没有命中时，再尝试随模组发布的内置兼容分片；
3. 仍无精确命中时，才使用规范化 key 回退：NFKC、`Locale.ROOT` 小写并只保留 Unicode 字母与数字；
4. 若多个启用 ID、多个外部候选文件或多个 `SourceModId` 映射到同一 key，记录歧义并跳过，不做编辑距离、拼音或模糊猜测；
5. 外部文件优先，外部没有匹配才使用内置回退。

这使 Mod ID 的大小写、空格、下划线和连字符变化可以在键唯一时兼容，同时避免两个不同 Mod 被错误合并到同一公司目录。

## 4. 游戏入口与本地化资源

### 4.1 快捷栏技能

入口由 `mod/sector_bourse/data/campaign/abilities.csv` 定义，玩家快捷栏技能打开交易终端。修改入口描述时应保持 `id`、技能类型和插件绑定稳定，并同步验证本地化键与 `GameEntryContractTest`。

### 4.2 Mod 元数据与语言包

- `src/main/resources/data/config/sector_bourse/i18n/catalog.json` 是运行期语言清单唯一入口；
- `mod/metadata/base.json` 只放语言无关字段；
- `mod/metadata/locales/<locale>.json` 放单语的 `name`、`description` 及可选扩展字段；
- 语言文件不能覆盖 `id`、`version`、`gameVersion`、`modPlugin`、`jars`、`dependencies` 等受保护键；
- 运行期目录、元数据源和 `catalog.json` 必须使用同一组 locale；`generateModMetadata` 生成各语言 `mod_info.json`，`packageModReleases` 生成同 Mod ID 的互斥语言 Zip；
- 两个语言包安装到同一个 `mods/sector_bourse/` 路径，只能安装其中一个；切换语言替换该目录即可，存档与 Mod 启用身份不变。

运行期 UI 文本位于 `src/main/resources/data/config/sector_bourse/i18n/<locale>/` 并随 Mod 发布为 `mod/sector_bourse/data/config/sector_bourse/i18n/<locale>/`；新增键需同时提供中英文，并在 `validateLocalization` 通过后再提交。完整接入流程见 [语言包接入指南](../modding/localization.md)。

## 5. 添加公司目录的推荐流程

1. 确认目标 Mod 的稳定 `id`、势力 ID、行业/经济类别和玩家可读中英文名；
2. 为每家公司生成稳定、不可重复的 `CompanyId` 和 `ProfileId`，不要用显示名或随机数；
3. 只在本 Mod 自己的资源目录放置 `company_catalog.d/<ModId>.csv`；
4. 在已启用该 Mod 的 Campaign 中核对公司候选、行业筛选、上市生命周期与财务投影；
5. 若需要接入内置回退，再在发布前把对应分片纳入本仓库的固定清单，并补充 `company_catalog.d` 加载与匹配测试；
6. 更新中英文文档或发布说明，不修改第三方 Mod 安装包，也不把参考 Mod 的专有文案复制进本仓库。

## 6. 关键源码

- [公司目录加载与 Mod ID 匹配](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/CompanyCatalogSettings.java)
- [公司目录条目合同](../../rust/crates/sxb-corporate/src/company_lifecycle_engine.rs)
- [公司候选与目录投影](../../rust/crates/sxb-application/src/company_catalog_candidate_directory.rs)
- [公司目录契约 ABI](../../rust/crates/sxb-abi/src/live_runtime_company_economy_equity_closure.rs)
- [运行时公司准入与双语命名](../../rust/crates/sxb-application/src/company_runtime_naming.rs)
- [公司名称与适配目录](company-name-catalog.md)
- [Mod 元数据与双语安装包](../modding/mod-metadata.md)
