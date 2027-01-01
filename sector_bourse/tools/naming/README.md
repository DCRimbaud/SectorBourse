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
`company_catalog.d/*.csv` 中存在有效条目，该势力就必须在人工 CSV 中固定保存 5 条宽类回退名
和 9 条 `company.sector.<势力>.<行业>` 语义行业名；运行时缺少条目会报告
`CURATED_CATALOG_INCOMPLETE`，不会回退到随机词库。

更新固定名后运行以下命令刷新公司清单文档：

```powershell
pwsh -File tools\naming\render_company_catalog_doc.ps1
```

固定显示名逐条维护在 [`curated_sector_names.tsv`](curated_sector_names.tsv)：每个已适配势力的
九条语义行业各自拥有独立中英文品牌，不再从原有五条宽类名称机械抽词或轮转后缀。修改名称时只改
这份人工表，再运行脚本校验覆盖、全库唯一性、稳定公司编号与三字母 Ticker 后写回目录：

```powershell
python tools\naming\refresh_curated_sector_catalogs.py
python tools\naming\refresh_curated_sector_catalogs.py --check
```

脚本只写回人工 CSV 的 `company.sector.*` 条目，保留原有五条宽类回退名；它不会在运行时
起名，也不会从旧名自动派生新显示名。修改人工表后必须重新运行 `--check`、Python 定向测试和
公司目录资源合同测试。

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
