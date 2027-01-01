[CmdletBinding()]
param(
  [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
)

$ErrorActionPreference = 'Stop'

$catalogDir = Join-Path $RepoRoot 'mod\sector_bourse\data\config\sector_bourse\company_catalog.d'
$docPath = Join-Path $RepoRoot 'docs\development\company-name-catalog.md'
$modNamesPath = Join-Path $PSScriptRoot 'company_catalog_mod_names.tsv'

$sectorNames = @{
  food_production = '食品生产'
  mining = '采矿'
  refining = '精炼'
  energy_processing = '能源加工'
  heavy_industry = '重工业'
  consumer_goods = '消费品'
  fleet_services = '舰队勤务'
  medical_sciences = '医药生科'
  advanced_materials = '先进材料'
}

$categoryDescriptions = @{
  civil = '旧宽类回退：民生（civil）；运行时可按观察结果回退到食品生产、消费品或舰队勤务'
  resources = '旧宽类回退：资源（resources）；运行时可按观察结果回退到采矿、精炼或能源加工'
  industry = '旧宽类回退：工业（industry）；运行时可按观察结果回退到重工业或先进材料'
  medical_research = '旧宽类回退：医药科研（medical_research）；对应医药生科'
  frontier = '旧宽类回退：前沿（frontier）；属于未归类备用名称'
}

$modNames = @{}
foreach ($row in (Import-Csv -Delimiter "`t" -LiteralPath $modNamesPath)) {
  $modNames[$row.CsvFile] = $row.ModChineseName
}

function ConvertTo-MarkdownCell([string]$Value) {
  if ($null -eq $Value) { return '' }
  return $Value.Replace('|', '\|').Replace("`r", ' ').Replace("`n", ' ')
}

function Resolve-IndustryLabel([string]$ProfileId, [string]$CategoryId) {
  if ($ProfileId -match '^company\.sector\.[^.]+\.([a-z0-9_]+)$') {
    $sectorId = $Matches[1]
    if ($sectorNames.ContainsKey($sectorId)) {
      return "语义行业：$($sectorNames[$sectorId])（$sectorId）"
    }
    return "语义行业：$sectorId"
  }
  if ($categoryDescriptions.ContainsKey($CategoryId)) {
    return $categoryDescriptions[$CategoryId]
  }
  return "未知目录宽类：$CategoryId"
}

$sectorRoot = Split-Path $catalogDir -Parent
$baseCatalogPath = Join-Path $sectorRoot 'company_catalog.csv'
$playerCatalogPath = Join-Path $catalogDir 'sector_bourse.csv'
$baseRows = @(Import-Csv -LiteralPath $baseCatalogPath)
$playerRows = @(Import-Csv -LiteralPath $playerCatalogPath)
$thirdPartyFiles = @(Get-ChildItem -LiteralPath $catalogDir -Filter '*.csv' -File |
    Where-Object { $_.Name -ne 'sector_bourse.csv' } |
    Sort-Object Name)
$thirdPartyRows = @()
foreach ($file in $thirdPartyFiles) {
  $thirdPartyRows += @(Import-Csv -LiteralPath $file.FullName)
}
$totalRows = $baseRows.Count + $playerRows.Count + $thirdPartyRows.Count

$overrideKeys = @{
  'company.player.civil_default' = '`companyNames.playerCivil`'
  'company.player.resources_default' = '`companyNames.playerResources`'
  'company.player.industry_default' = '`companyNames.playerIndustry`'
  'company.player.medical_research_default' = '`companyNames.playerMedicalResearch`'
  'company.player.frontier_default' = '`companyNames.playerFrontier`'
}

$section = [System.Collections.Generic.List[string]]::new()
$section.Add('## 3. 已适配公司清单')
$section.Add('')
$section.Add(('当前仓库共有 {0} 条人工固定公司记录：原版 {1} 条、本模组玩家默认公司 {2} 条、第三方 Mod 内置适配 {3} 条。每个已适配势力固定保留 **5 条宽类回退名称 + 9 条语义行业名称**，因此人工适配势力不会在运行时从随机词库补名；若人工目录缺少某个语义行业条目，运行时会报告 `CURATED_CATALOG_INCOMPLETE`，而不会偷偷生成随机名称。随机词库只用于没有任何人工目录条目的未适配势力。' -f ($baseRows.Count + $playerRows.Count + $thirdPartyRows.Count), $baseRows.Count, $playerRows.Count, $thirdPartyRows.Count))
$section.Add('')
$section.Add('下列表格均采用“一家公司一行”。`对应行业 / 用途` 会区分两类记录：')
$section.Add('')
$section.Add('- **语义行业公司**：`ProfileId` 为 `company.sector.<势力>.<行业>`，直接对应九个上市公司行业之一。')
$section.Add('- **旧宽类回退公司**：仅按 `civil / resources / industry / medical_research / frontier` 五个宽类提供兼容名称；运行时优先使用同一势力的人工语义行业公司。')
$section.Add('')
$section.Add('### 3.1 Starsector / 远行星号原版公司：`company_catalog.csv`')
$section.Add('')
$section.Add(('所属 Mod：Starsector / 远行星号原版；文件：[`company_catalog.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.csv)（`SourceModId=vanilla`）。共 {0} 条固定记录。' -f $baseRows.Count))
$section.Add('')
$section.Add('| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |')
$section.Add('|---|---|---|---|---|---|---|')
foreach ($entry in $baseRows) {
  $cells = @(
    (ConvertTo-MarkdownCell $entry.FactionId)
    (ConvertTo-MarkdownCell $entry.ChineseName)
    (ConvertTo-MarkdownCell $entry.EnglishName)
    (ConvertTo-MarkdownCell $entry.Ticker)
    (ConvertTo-MarkdownCell $entry.CategoryId)
    (ConvertTo-MarkdownCell $entry.ProfileId)
    (ConvertTo-MarkdownCell (Resolve-IndustryLabel $entry.ProfileId $entry.CategoryId))
  )
  $section.Add('| ' + ($cells -join ' | ') + ' |')
}
$section.Add('')
$section.Add('### 3.2 玩家势力默认公司：`sector_bourse.csv`')
$section.Add('')
$section.Add(('文件：[`sector_bourse.csv`](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/sector_bourse.csv)（`SourceModId=sector_bourse`）。所属 Mod：星区交易所（Sector Bourse）；所属势力：玩家（player）。共 {0} 条固定记录；旧五宽类行继续映射 `settings.json` 的五个 `companyNames.player*` 覆盖键，语义行业行使用各自固定名称。' -f $playerRows.Count))
$section.Add('')
$section.Add('| 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 | 设置覆盖键 |')
$section.Add('|---|---|---|---|---|---|---|')
foreach ($entry in $playerRows) {
  $override = if ($overrideKeys.ContainsKey($entry.ProfileId)) { $overrideKeys[$entry.ProfileId] } else { '—' }
  $cells = @(
    (ConvertTo-MarkdownCell $entry.ChineseName)
    (ConvertTo-MarkdownCell $entry.EnglishName)
    (ConvertTo-MarkdownCell $entry.Ticker)
    (ConvertTo-MarkdownCell $entry.CategoryId)
    (ConvertTo-MarkdownCell $entry.ProfileId)
    (ConvertTo-MarkdownCell (Resolve-IndustryLabel $entry.ProfileId $entry.CategoryId))
    $override
  )
  $section.Add('| ' + ($cells -join ' | ') + ' |')
}
$section.Add('')
$section.Add('### 3.3 第三方 Mod 内置名称适配：`company_catalog.d/*.csv`')
$section.Add('')
$section.Add("以下 $($thirdPartyFiles.Count) 个分片是随本模组发布的人工固定名称适配，共 $($thirdPartyRows.Count) 条记录。每个势力均固定拥有 5 条宽类回退名称与 9 条语义行业名称；这些名称来自仓库 CSV，而不是运行时随机词库。")
$section.Add('')

foreach ($file in $thirdPartyFiles) {
  $fileName = $file.Name
  $modName = if ($modNames.ContainsKey($fileName)) { $modNames[$fileName] } else { '未登记' }
  $link = "[$fileName](../../mod/sector_bourse/data/config/sector_bourse/company_catalog.d/$fileName)"
  # 文件链接只放在分组标题，避免同一超长相对路径重复 854 次后撑宽表格第一列；
  # 中文名、英文名和 ProfileId 因此可以获得正常列宽，不必竖排折行。
  $section.Add("#### $link · $(ConvertTo-MarkdownCell $modName)")
  $section.Add('')
  $section.Add('| 势力（FactionId） | 中文名 | EnglishName | Ticker | CategoryId | ProfileId | 对应行业 / 用途 |')
  $section.Add('|---|---|---|---|---|---|---|')
  foreach ($entry in @(Import-Csv -LiteralPath $file.FullName)) {
    $industry = Resolve-IndustryLabel $entry.ProfileId $entry.CategoryId
    $cells = @(
      (ConvertTo-MarkdownCell $entry.FactionId)
      (ConvertTo-MarkdownCell $entry.ChineseName)
      (ConvertTo-MarkdownCell $entry.EnglishName)
      (ConvertTo-MarkdownCell $entry.Ticker)
      (ConvertTo-MarkdownCell $entry.CategoryId)
      (ConvertTo-MarkdownCell $entry.ProfileId)
      (ConvertTo-MarkdownCell $industry)
    )
    $section.Add('| ' + ($cells -join ' | ') + ' |')
  }
  $section.Add('')
}
$section.Add('')
$section.Add('')

$document = [System.IO.File]::ReadAllText($docPath)
$startMarker = '## 3. 已适配公司清单'
$endMarker = '## 4. 修改或新增名称适配'
$startIndex = $document.IndexOf($startMarker, [System.StringComparison]::Ordinal)
$endIndex = $document.IndexOf($endMarker, [System.StringComparison]::Ordinal)
if ($startIndex -lt 0 -or $endIndex -lt 0 -or $endIndex -le $startIndex) {
  throw 'company-name-catalog.md is missing section 3 or section 4'
}
$replacement = ($section -join "`n")
$updated = $document.Substring(0, $startIndex) + $replacement + $document.Substring($endIndex)
[System.IO.File]::WriteAllText($docPath, $updated, [System.Text.UTF8Encoding]::new($false))
