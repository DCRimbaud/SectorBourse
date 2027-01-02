# 公司命名词库语料工具

`mine_company_naming_corpus.py` 用仓库内人工确认过的公司目录分片和已安装 Mod 的势力背景，
提取中英文对齐的品牌词干候选。它只产出候选报告，不直接修改运行时词库，也不要求玩家安装
Python 之外的工具。

## 提取逻辑

1. 读取 `company_catalog.csv` 与 `company_catalog.d/*.csv` 的全部人工公司记录；
2. 按 `company_forms.tsv` 和各经济类别的常见行业描述词，剥离组织后缀，得到中英文品牌词干；
3. 指定 `--mods-root` 时，用 `mod_info.json` 的 Mod ID 定位目录，读取 `descriptions.csv`
   与 `.faction` 中该势力的描述文本；
4. 用 `theme_aliases.tsv` 的同名词表提取主题弱标签，输出频次、类别、主题、示例和是否已在
   词库中的候选 TSV。

候选频次只用于缩小人工审查范围，不代表可以自动入词。新增运行时词条仍须人工检查中文搭配、
英文自然度、语义边界和与既有名称/Ticker 的冲突。

## 已适配势力的固定公司名

随机词库只服务没有任何人工目录条目的未适配势力。只要某势力在 `company_catalog.csv` 或
`company_catalog.d/*.csv` 中存在有效条目，该势力就必须在人工 CSV 中固定保存
9 条 `company.sector.<势力>.<行业>` 语义行业名；旧五条宽类目录行已全部移除，运行时缺少条目会报告
`CURATED_CATALOG_INCOMPLETE`，不会回退到随机词库。

更新固定名后运行以下命令刷新公司清单文档：

```powershell
pwsh -File tools\naming\render_company_catalog_doc.ps1
```

固定显示名逐条维护在 [`curated_sector_names.tsv`](curated_sector_names.tsv)：每个已适配势力的
九条语义行业各自拥有独立中英文品牌，不再保留原有五条宽类名称。修改名称时只改
这份人工表，再运行脚本校验覆盖、全库唯一性、稳定公司编号与三字母 Ticker 后写回目录：

### 命名终审标准

- 面向英仙座跨星区经营的大公司，而不是项目代号、服务站或地方小作坊；中文名称至少四字，
  不允许裸两字短品牌。
- 不强制写出行业字段，但品牌语义应与行业方向相容，并带有企业规模感；例如装备制造可用
  “重工、工业、船舶”，生命健康可用“生物、医药、医疗、生命科学”。
- 后缀必须随品牌语境自然分散，同一势力最多三条以“集团”结尾，且至少出现三种不同的双字尾部；
  不能整组统一为“集团”或所有行业都机械追加同一个词。
- 行业词必须服从真实商品锚点，不能只看九个行业标签猜语义：
  - 消费品锚定生活用品、奢侈品、宠物食品、工艺品以及特色酒食；商品与消费属性由品牌语义承担，
    公司形态只用“集团、实业、控股、国际、股份”等真实企业后缀，禁止把“消费品、收藏品、奢侈品、
    生活集团、工艺集团、味业集团”当作公司名，也禁止“家居、百货、零售、商贸、供应”等地面渠道词。
  - 舰队勤务锚定船员、陆战队员与舰队人员保障，后缀使用“航务、勤务、服务、保障、船员服务、
    兵员服务”等，不能写成普通货运物流、航运或打捞。
  - 医药生科锚定药品、器官与生命科学研究，使用“生物医药、医药科技、生命科学、生物科技”等；
    不得写成诊所、医院或常规医疗服务中心。
  - 先进材料锚定人之领标准零件，使用“先进材料、精密材料、精密部件、精密制造、精密系统”等；
    不能写成数据、网络、智能软件或泛科技公司。
- 稀有度决定行业公司不能用低产量特产反客为主：蓝龙虾、特色酒类、舰船模型、晶体奢侈品等
  小众商品只在确有明确生产背景时作为品牌气质参考，不得把整个主营行业公司改名为海产、酒业
  或收藏品公司；例如辛达强权的主粮农业仍应保持粮油主食语义。高产量、广泛流通的主营商品才
  决定行业公司的基本语义，稀有商品只作为局部产品线解释。
- 禁止“合作社、公社、工坊、诊所、医院、农庄、食品社、食品行、机械厂、造船厂、冶炼厂、
  电站、矿场、服务社”等小机构尾部；“实验室、研究院”只用于品牌本身具有科研属性的科技主体。
- 这些规则由 `test_refresh_curated_sector_catalogs.py` 的命名终审门禁强制检查，修改人工表后必须
  通过该测试，不能只依赖人工印象。

### 国际化随机品牌池

随机品牌的国际化不是把英文音译成拗口中文，也不是逐词直译。当前词库采用两类互补素材：

- 人工现代词根与国际化语义概念：英文由简短、可读、有意义的现代词组合（如语义双词品牌），
  中文采用自然品牌字面或原创短品牌，不强迫逐词对应；
- 既有主题词根与搭配：只用于补足背景化、工业化和专有主题，不能再把“合作社、诊所、工坊、
  家居、百货、零售、消费品、收藏品”等旧形态带进新目录。

九个语义行业各自有独立形态白名单；运行时对同一批生成使用全局品牌去重、两字品牌前缀复用
控制，并对同一势力避开重复企业尾部。国际化概念表由脚本确定性生成，修改生成规则后必须运行
检查和 Python 定向测试：

```powershell
python tools\naming\generate_international_brand_roots.py
python tools\naming\generate_international_brand_roots.py --check
python -m unittest discover -s tools\naming -p "test_*.py"
```

公司运行时探针用生产命名函数为一批势力生成九行业目录，用于审查真实随机构建结果而不是
只看静态词表：

```powershell
cargo run --manifest-path rust/Cargo.toml -p sxb-application `
  --example company_naming_probe -- `
  build\naming\generation-input.json build\naming\random-generation-v3.json
```

```powershell
python tools\naming\refresh_curated_sector_catalogs.py
python tools\naming\refresh_curated_sector_catalogs.py --check
```

脚本只写回人工 CSV 的 `company.sector.*` 条目，并删除旧宽类行；它不会在运行时
起名，也不会从旧名自动派生新显示名。修改人工表后必须重新运行 `--check`、Python 定向测试和
公司目录资源合同测试。

### 公司名称语言包

固定公司目录的显示名由 `tools/naming/render_company_name_locale_packs.py` 生成到
`src/main/resources/data/config/sector_bourse/i18n/<locale>/company-names.json`，键为
`sxb.company.name.<CompanyId>`。`zh-Hans` 和 `en-US` 直接取目录中英文列；新增语言时运行
一键初始化，脚本会生成新语言目录、注册 locale、创建元数据模板并列出全部公司编号：

```powershell
python tools/naming/render_company_name_locale_packs.py --bootstrap-locale ja-JP
# 按 docs/modding/localization.md 翻译界面文本、元数据和第二列公司名
python tools/naming/render_company_name_locale_packs.py
python tools/naming/render_company_name_locale_packs.py --check
```

已有语言目录时，也可以用 `--init-locale ja-JP` 单独生成公司名翻译模板；初始化命令会列出全部公司编号，生成后脚本会写入对应 `company-names.json` 并确保
`manifest.json` 已声明该片段。修改固定公司名时只需更新 `curated_sector_names.tsv`，再依次运行
目录刷新脚本和名称语言包脚本，不要直接手改生成的 JSON。运行时随机生成的未适配势力公司不在
静态公司名表内，当前按条目自带中文/英文基础名回退；第三语言若要覆盖随机名称，需要增加词元级
语言包，不能手填伪造公司编号。

## 使用

```powershell
python tools\naming\mine_company_naming_corpus.py `
  --mods-root "C:\YXXH\Starsector\mods" `
  --output build\naming\company-name-candidates.tsv
```

仅查看尚未进入词库的候选：

```powershell
python tools\naming\mine_company_naming_corpus.py `
  --mods-root "C:\YXXH\Starsector\mods" `
  --only-new
```

把已适配势力的显示名、背景文本和人工公司导出为离线重放输入：

```powershell
python tools\naming\mine_company_naming_corpus.py `
  --mods-root "C:\YXXH\Starsector\mods" `
  --export-factions build\naming\curated-factions.json
```

该 JSON 只包含语料侧观察，不含运行时 handle；用于检查新词库在人工适配势力上的泛化效果。

运行定向测试：

```powershell
python -m unittest discover -s tools\naming -p "test_*.py"
```
