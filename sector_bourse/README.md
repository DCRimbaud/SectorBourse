# Sector Bourse 工程说明

> 项目介绍、安装步骤、玩法速览与图标展示请阅读仓库根目录的 [README](../README.md)。

本目录是 `sector_bourse` 工程根，包含 Rust 单权威核心、Starsector 适配层、协议生成器、测试与公开机制文档。当前版本线为 `0.9.x-preview`，面向 Starsector `0.98a-RC8`。

> 当前是测试线，不是正式 1.0。正式 1.0 的真实 Campaign 数据闭环、五域校准、模型冻结和完整实机验收尚未完成；模型参数、界面和预发布存档格式仍可能调整。已识别的能力缺口会在各机制页面和 [常见问题 FAQ](docs/mechanics/faq.md) 中明确标注，例如保证金融资利息目前尚未接入生产计提。

版本路线：`1.0` 计划完成股票交易核心并通过最终验收；`1.1` 起引入交易总监，争取在 `1.1–1.5` 逐步完成；`2.0` 计划加入指数。交易总监与正式指数交易属于未来计划，当前测试版没有这些功能。

## 架构边界

- Rust 持有账本、订单、成交、持仓、市场、公司、风险、图表指标与全部业务投影的唯一写权威。
- Java 仅承担 Starsector 生命周期、OpenGL/UI 纯布局绘制、JNI 薄适配、资源查找与生成 DTO。
- 游戏内配置入口为 LunaLib；发布配置依赖 LunaLib 与 LazyLib，不要求 MagicLib、GraphicsLib 或 Nexerelin。
- 自动化流程不启动游戏、不修改游戏核心或正式存档，也不重打包第三方 Mod。
- 玩家势力拥有的公开市场公司与 NPC 公司同权参与公司生命周期，自动上市/退市；玩家不会因拥有殖民地或产业而自动持有上市公司股份。

## 构建

以下命令均以 `sector_bourse` 目录为工作目录，将 `<Starsector 目录>` 替换为实际安装路径。

```powershell
.\gradlew.bat check rustCheck `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar `
  --no-daemon
```

需要单独生成可加载 Mod 时才运行：

```powershell
.\gradlew.bat assembleMod `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar `
  --no-daemon
```

生成并发布中英文两个互斥可选安装包：

```powershell
.\gradlew.bat packageModReleases `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar `
  --no-daemon
```

`packageModReleases` 聚合所有自动发现的语言包任务；带 `-PstarsectorApiJar` 的普通 `build` 也会自动依赖该任务并产出全部语言 Zip，不提供 API 的离线 `build` 保持可用且不打包。显式调用语言装配/打包任务但缺少 API 会明确失败，不会静默跳过。两个包使用相同 `id = "sector_bourse"`，安装时只能选择其中一个。

元数据来源、扩展字段规则、生成目录与任务说明见 [Mod 元数据与双语安装包](docs/modding/mod-metadata.md)。

## 定向验证

```powershell
# Rust 核心测试
cd rust
cargo test --locked -p sxb-corporate --lib
cargo test --locked -p sxb-application --lib economy_
cd ..

# Java / UI / 合约
.\gradlew.bat test --tests "org.sectorbourse.integration.GameEntryContractTest" `
  -PstarsectorApiJar=<Starsector 目录>\starsector-core\starfarer.api.jar --no-daemon
.\gradlew.bat uiFrameworkTest --no-daemon
.\gradlew.bat spotlessCheck --no-daemon
```

构建通过不等于实机验收；发布前仍需在真实 Campaign 中验证 UI、交互、数据、保存/读档与长期运行性能。

## 版本规则

当前预发布版本线固定为 `0.9.x-preview`。三段版本分别对应大版本、小版本和修复：
纯修复或安装候选只递增第三段；形成一组可交付功能或兼容性变化时才更新第二段；达到完整 `1.0` 验收门槛后才更新第一段。`build.gradle` 与 `mod/sector_bourse/mod_info.json` 必须保持同一版本，并由入口契约测试锁定当前版本线。

## 目录

```text
├── mod/sector_bourse/       # 资源、配置和可加载入口骨架
│   ├── data/campaign/       # 快捷栏技能定义
│   ├── graphics/            # 技能图标、UI 品牌资源
│   └── data/config/         # 行业公司目录与默认配置
├── rust/                    # 领域权威、ABI 和 Rust 测试
├── src/main/                # Java 8 核心合同、读模型和测试
├── src/starsectorAdapter/   # Java 17 Starsector 适配器、UI 和 JNI 客户端
├── src/saveProbeTest/       # 保存与原生桥探针
├── protocol/                # FlatBuffers 协议与生成器
├── tools/                   # 数据导出、训练和诊断脚本
└── docs/                    # 机制、开发者参考与 Mod 扩展文档
```

## 文档

- [项目首页](../README.md)
- [文档入口](docs/README.md)
- [开发者文档入口](docs/development/README.md)
- [系统架构与边界](docs/development/architecture.md)
- [持久化、ABI 与恢复](docs/development/persistence-and-abi.md)
- [测试与诊断](docs/development/testing-and-diagnostics.md)
- [模组机制文档规范](docs/modding/README.md)
- [公司目录与第三方 Mod 扩展](docs/development/modding-extension.md)
- [公司名称与适配目录](docs/development/company-name-catalog.md)

## 开发约定

- 新业务规则、状态、计算、投影与协议逻辑优先写入 Rust；不得在旧 Java 路径扩张业务能力。
- 修改游戏接口前先核对本机 Starsector 的实际 API/字节码、线程与生命周期，不凭记忆猜签名。
- 文件头注释与常量定义注释使用简体中文；局部注释以解释当前职责、数据流、不变量和失败恢复为主。
- 不提交长期 WIP stash；大改按完整可验收批次在独立分支完成并合并，合并后清理失效分支与临时构建目录。
- 查询 GitHub UI/代码参考资料时，只采用最近 12 个月有更新或创建不超过 2 年、且高 star 的活跃项目。
- UI 布局、控件、字体、图表或视觉资源变更后，必须更新对应版本 `docs/assets/previews/<版本>/`，并在发布前明确提醒玩家按新版本重拍实机截图；旧版本截图不得冒充新版界面。

## 许可

本项目采用 [PolyForm Noncommercial License 1.0.0](../LICENSE)，仅允许非商业用途；商业使用需另行获得版权持有人的明确许可。完整条款见仓库根目录 `LICENSE`。
