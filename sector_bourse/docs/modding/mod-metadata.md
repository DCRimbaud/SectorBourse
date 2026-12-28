# Mod 元数据与双语安装包

Starsector 的 `ModManager` 只读取每个 Mod 目录下的单个静态 `mod_info.json`，不会在运行时根据游戏语言切换 `name` 或 `description`。因此本项目不把两种语言塞进同一字段，而是从同一份非语言基础模板生成两个互斥的可选安装包。

## 包身份与安装

- `en-US` 与 `zh-Hans` 两个安装包都使用 `id = "sector_bourse"`，并共享相同版本、插件、JAR、依赖和游戏版本字段。
- 两个包必须互斥安装：只把其中一个 `sector_bourse/` 目录放入 Starsector 的 `mods` 目录，不要把两个包同时安装或合并到同一目录。
- 存档和游戏内启用列表按 Mod `id` 识别项目，不按安装包语言区分。切换语言时替换已安装的 `sector_bourse/` 目录即可，不需要新建存档或改变启用列表身份。
- `mod/sector_bourse/mod_info.json` 保留为可直接开发加载的英文规范回退，内容与生成的 `en-US` 元数据保持一致；它不是第三个发布包。

## 元数据来源

- `mod/metadata/base.json` 保存语言无关字段：`schemaVersion`、`id`、`author`、`gameVersion`、`dependencies`、`modPlugin`、`jars` 等。它不得定义 `version`，生成时由 Gradle `project.version` 注入，避免出现第二份版本源。
- `mod/metadata/locales/en-US.json` 与 `mod/metadata/locales/zh-Hans.json` 分别保存单语 `name`、`description`，并可携带 `shortDescription`、`tagline`、`features`、`links`、`credits`、`keywords`、`changelog` 等可选扩展字段。
- 生成器要求每个 locale 的 `name`、`description` 都是非空字符串，并拒绝 locale 覆盖任何受保护键。受保护键由 `base.json` 的全部键加 `version` 动态组成，因此以后在基础模板新增身份或运行字段时也会自动受到保护。
- 除 `name`、`description` 外，locale 中未被保护的字段按原值通用保留：字符串、数组、对象、数字和布尔值都会进入生成物，不需要修改字段白名单或生成器代码。

## 生成物与发布任务

元数据生成任务：

```powershell
.\gradlew.bat generateModMetadata
```

输出为：

- `build/generated/mod-metadata/en-US/mod_info.json`
- `build/generated/mod-metadata/zh-Hans/mod_info.json`

两个安装目录装配任务分别为 `assembleModEnUs` 和 `assembleModZhHans`，目录位于 `build/mod-install/en-US/sector_bourse/` 与 `build/mod-install/zh-Hans/sector_bourse/`。两个 Zip 发布任务分别为 `packageModEnUs` 和 `packageModZhHans`，归档位于 `build/distributions/`，文件名格式为 `SectorBourse-<version>-<locale>.zip`，包内顶层目录固定为 `sector_bourse/`。聚合任务 `packageModReleases` 自动依赖所有发现的 `packageMod<Locale>` 任务。

带真实 Starsector API 的完整装配命令：

```powershell
.\gradlew.bat packageModReleases `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar
```

提供 `-PstarsectorApiJar`（或 `STARSECTOR_API_JAR`）时，普通 `build` 会自动依赖 `packageModReleases`，默认产出全部已发现语言的 Zip；不提供 API 时，离线 `build` 保持可用且不会打包语言发布包。显式调用任意 `assembleMod<Locale>` 或 `packageMod<Locale>` 但缺少 API 时，任务会在 `doFirst` 以明确错误失败，不会静默跳过并留下没有归档的 `BUILD SUCCESSFUL`。

原有 `assembleMod` 任务继续用于把构建产物同步到 `mod/sector_bourse/` 的开发目录，保持原有兼容行为。`verifyModMetadataRules` 任务校验通用扩展字段保留和受保护键拒绝规则。

## 新增语言或字段

新增完整语言时，运行期 UI 与安装包必须成组接入，详细步骤见 [语言包接入指南](localization.md)：

1. 在 `src/main/resources/data/config/sector_bourse/i18n/` 增加同名语言目录，并把规范 locale 写入 `catalog.json`。
2. 在 `mod/metadata/locales/` 新建 `<locale>.json`，至少提供单语 `name` 和 `description`。
3. 运行 `validateLocalization generateModMetadata`；校验器会确认语言清单、运行期目录和元数据目录使用同一组 locale。
4. Gradle 会根据 locale 文件名自动注册对应的 `assembleMod<LocaleSuffix>` 与 `packageMod<LocaleSuffix>` 任务，并自动纳入 `packageModReleases` 聚合任务，例如 `fr-CA.json` 对应 `assembleModFrCa` 和 `packageModFrCa`。

新增扩展字段时，直接写入对应 locale JSON 即可。生成器会把它原样复制到该语言生成物；只有需要所有语言共享的新非语言字段才加入 `base.json`，加入后它会自动成为受保护键并复制到每个语言的安装包。不要在 locale 中重复 `id`、`version`、`gameVersion`、`modPlugin`、`jars`、`dependencies` 或其他基础模板字段。

独立契约测试 `ModMetadataPackagingContractTest` 固定检查双语字段分离、基础身份一致、版本与 `build.gradle`/开发回退元数据一致、扩展字段保留、locale 不包含受保护键，以及生成物为无占位符的 UTF-8 文本。
