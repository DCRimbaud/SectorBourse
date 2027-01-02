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

1. 运行一键初始化命令，以日语 `ja-JP` 为例：

```powershell
python tools/naming/render_company_name_locale_packs.py --bootstrap-locale ja-JP
```

命令只在 locale 规范、尚未注册且对应产物均不存在时写入，自动完成四件事：

- 从 `en-US` 生成 `src/main/resources/data/config/sector_bourse/i18n/ja-JP/`，并把各文件 `locale` 改为 `ja-JP`，保留 `fallbackLocale = "en-US"`、片段集合、键、参数和与英文一致的 `sourceRevision`；
- 把 `ja-JP` 加入 `catalog.json` 的 `locales` 数组；
- 生成 `mod/metadata/locales/ja-JP.json` 元数据模板；
- 生成 `tools/naming/locales/ja-JP/company-names.tsv` 全量公司名翻译表。

默认以英文作为公司名参考；需要中文参考时使用
`--bootstrap-locale ja-JP --seed zh-Hans`。初始化产物的界面文本与元数据仍是英文种子，公司名按
`--seed` 填充，只有键覆盖完整，不代表已经翻译；已有语言、目录或翻译表不会被覆盖。

2. 翻译初始化产物：

- `i18n/<locale>/common.json`、`ui.json`、`errors.json` 中的 `text`；
- `mod/metadata/locales/<locale>.json` 中的 `name`、`description` 及需要本地化的可选字段；
- `tools/naming/locales/<locale>/company-names.tsv` 的第二列 `LocalizedName`，保留第一列公司编号和表头。

翻译时保留键名、`params` 参数名与类型、格式符和 `maxLength`。正文可以按语言习惯省略未使用的可选参数，也可以多次使用同一占位符，但只能使用 `params` 已声明的占位符，不能保留未替换的大括号字段。不要增加英文 canonical 中不存在的键，也不要手改生成出来的 `company-names.json`。

LunaLib 玩家设置页的标签、说明和单选项也使用 `sxb.settings.*` 键，并随其他界面文本放在 `common.json`。单选选项译文不得包含英文逗号，同一字段的各选项在同一语言内不得重名；读取玩家配置时适配层会扫描全部已加载语言，把任意语言保存过的显示标签还原为稳定值，因此切换语言不会让旧设置失效。

3. 生成固定公司名并校验，再运行构建验证：

```powershell
python tools/naming/render_company_name_locale_packs.py
python tools/naming/render_company_name_locale_packs.py --check
```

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

## 语言如何生效

默认配置 `display.language = auto`，运行期按以下顺序选择区域：

1. 游戏区域覆盖值或核心本地化包 `localization_version.json` 只要声明为简体中文，就使用 `zh-Hans`；
2. 否则优先使用核心本地化包声明的有效区域；
3. 没有本地化包声明时使用游戏区域覆盖值；
4. 两者都不可用时回退 `en-US`。

因此新增第三语言时，除了把语言加入 `catalog.json`，还需要让游戏区域覆盖值或本地化包声明为该语言的规范标签（例如 `ja-JP`）。LunaLib 玩家设置页不提供单独语言选择，`display.language` 只是兼容保留的内部回退项。安装包元数据中的语言只影响 `mod_info.json` 展示，不会反向决定运行期界面语言。

## 公司名称语言包

已适配势力的固定公司名按稳定 `CompanyId` 放入各语言的 `company-names.json` 分片，键名为
`sxb.company.name.<CompanyId>`。`manifest.json` 的 `fragments` 必须包含
`company-names.json`，否则文件虽然存在也不会被运行期加载。公司更名只改翻译值，不改
`CompanyId`、Ticker、行业归属或存档身份。

新增语言时，固定公司名的最简流程：

1. 运行一键初始化命令，自动注册 locale、生成界面文本骨架、元数据模板和完整公司名待译表：

```powershell
python tools/naming/render_company_name_locale_packs.py --bootstrap-locale ja-JP
```

2. 按上文翻译界面文本与元数据，并编辑 `tools/naming/locales/ja-JP/company-names.tsv`，保留表头 `CompanyId	LocalizedName`，只翻译第二列。
3. 运行下面的命令生成 `company-names.json` 并自动补齐 manifest 片段声明：

```powershell
python tools/naming/render_company_name_locale_packs.py
python tools/naming/render_company_name_locale_packs.py --check
```

已有 locale 目录时仍可用 `--init-locale <locale>` 单独生成公司名翻译模板；该命令要求 locale 已登记到 `catalog.json`。

`zh-Hans` 与 `en-US` 不维护独立翻译表，生成脚本直接读取公司目录的中英文固定列。未适配势力
的运行时随机公司具有 `RUNTIME_GENERATED` 来源，其公司编号未进入静态公司名分片时，显示层
会回退到公司条目自带的中文或英文基础名；未来若要让这类随机名称也支持第三语言，需要新增
与词根、形态一一对应的语言词元包，而不是伪造静态 CompanyId 翻译。
