# 语言包接入指南

本页面向翻译贡献者和发布维护者，说明如何为 Sector Bourse 增加运行期语言包。当前随包正式维护的文字是 `en-US` 与 `zh-Hans`；其他语言使用同一套机制，不需要修改 Java、Rust、账本、存档或哈希逻辑。

## 唯一入口

运行期语言集合只由下面的文件决定：

```text
sector_bourse/src/main/resources/data/config/sector_bourse/i18n/catalog.json
```

语言清单格式固定为：

```json
{
  "schema": "sector_bourse.i18n.catalog.v1",
  "fallbackLocale": "en-US",
  "locales": ["en-US", "zh-Hans"]
}
```

- `en-US` 必须存在，并作为逐键回退的 canonical 语言。
- locale 必须是规范标签，例如 `fr-FR`、`pt-BR`、`ja-JP`；不能写 `fr-fr`、`zh_CN` 或带空格的别名。
- 清单中的每个 locale 都必须有同名运行期目录和同名元数据文件，三者由校验器强制对齐。
- 没有加入清单的目录、清单中存在但目录缺失、重复 locale 都会使构建失败。

## 新增语言

1. 复制 `i18n/en-US/` 为 `i18n/<locale>/`。
2. 修改 `manifest.json`、`common.json`、`ui.json`、`errors.json`、`company-names.json` 中的 `locale` 字段为新标签；保留 `fallbackLocale = "en-US"`、片段集合和与英文一致的 `sourceRevision`。
3. 翻译每条消息的 `text`，保留键名、`params` 参数名与类型、格式符和 `maxLength`。正文可以按语言习惯省略未使用的可选参数，也可以多次使用同一占位符，但只能使用 `params` 已声明的占位符，不能保留未替换的大括号字段。不要增加英文 canonical 中不存在的键。
4. 在 `catalog.json` 的 `locales` 数组中加入新标签。
5. 新建 `mod/metadata/locales/<locale>.json`，至少提供非空的 `name` 和 `description`，其余字段按 [Mod 元数据与多语言安装包](mod-metadata.md) 处理。
6. 运行：

```powershell
.\gradlew.bat validateLocalization generateModMetadata
```

校验报告写入 `build/reports/localization/validation.txt`，其中包含每种语言相对英文 canonical 的键覆盖率、占位符、格式符、长度和 revision 检查结果。新增语言可以依赖父级语言或英文逐键回退，但正式发布前应尽量完成全部词条；至少必须覆盖 `config/i18n/required-core-keys.txt` 中的核心键。

## 自动打包

`catalog.json` 和 `mod/metadata/locales/` 必须包含同一组 locale。两者对齐后：

- `generateModMetadata` 为每种语言生成 `mod_info.json`；
- `packageModReleases` 自动注册并构建所有语言的安装 Zip；
- `verifyReleaseJar` 校验发布 JAR 包含清单声明的全部语言 manifest；
- 运行期加载器按清单加载语言包，请求区域缺失时先尝试父级标签，再逐键回退 `en-US`。

语言参数只影响显示文本，不写入市场、账户、订单、公司、存档或业务哈希。不要为新增语言新增业务枚举、存档字段或 Rust 分支。

## 公司名称语言包

已适配势力的固定公司名按稳定 `CompanyId` 放入各语言的 `company-names.json` 分片，键名为
`sxb.company.name.<CompanyId>`。`manifest.json` 的 `fragments` 必须包含
`company-names.json`，否则文件虽然存在也不会被运行期加载。公司更名只改翻译值，不改
`CompanyId`、Ticker、行业归属或存档身份。

新增语言时，固定公司名的最简流程：

1. 按上文把新 locale 加入 `i18n/catalog.json`，并准备好同 locale 的 `manifest.json` 与其他 UI 分片。
2. 运行下面的命令，从当前公司目录自动生成完整待译模板（默认以英文填充，避免漏公司或手抄编号）：

```powershell
python tools/naming/render_company_name_locale_packs.py --init-locale ja-JP
```

3. 编辑 `tools/naming/locales/ja-JP/company-names.tsv`，保留表头 `CompanyId	LocalizedName`，只翻译第二列。
4. 运行下面的命令生成 `company-names.json` 并自动补齐 manifest 片段声明：

```powershell
python tools/naming/render_company_name_locale_packs.py
python tools/naming/render_company_name_locale_packs.py --check
```

`zh-Hans` 与 `en-US` 不维护独立翻译表，生成脚本直接读取公司目录的中英文固定列。未适配势力
的运行时随机公司具有 `RUNTIME_GENERATED` 来源，其公司编号未进入静态公司名分片时，显示层
会回退到公司条目自带的中文或英文基础名；未来若要让这类随机名称也支持第三语言，需要新增
与词根、形态一一对应的语言词元包，而不是伪造静态 CompanyId 翻译。
