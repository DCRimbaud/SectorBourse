# Sector Bourse / 星区交易所

《星区交易所》是面向 Starsector `0.98a-RC8` 的独立股票交易 Mod。当前只交付股票交易：真实报价、公司、订单、成交、持仓、现金与保证金账户、做空、借券、强平、熔断、公司行动和保存兼容。基金不列入制作计划；期货与指数留待后续大版本更新；其他商品不得用空壳页面或假数据占位。

当前阶段尚未达到“玩家可用”验收。代码、测试和离线预览已有基础，但最新 UI 尚未完成全量布局、控件、焦点、透明壳层、图表和性能复核；正式 Campaign 保存、退出、重启和读档仍需玩家主动参与验证。

## 当前权威

1. 当前代码、配置、测试和真实运行结果。
2. 保存在私有文档仓库中的产品范围、缺口、验证与领域契约文档。

本仓库只保留面向玩家和模组开发者的机制文档入口；内部设计、实现进度和验证证据不随源码发布。

## 当前边界

- 生产市场节奏为每个游戏日 `1` tick，市场最低图表周期为日 K。
- Rust 是账本、订单、成交、持仓、风险、市场、公司状态和所有业务投影的唯一权威。
- Java 只承担 Starsector 生命周期、游戏 API、纯绘制/布局框架、资源查找、薄 JNI 适配和生成 DTO；
  不在 Java 计算金融、公司、市场、风险、图表指标或格式化结果。
- 普通保证金杠杆逐单可选 `1.0x` 到 `5.0x`，默认 `2.0x`；发布配置默认上限为 `2.0x`。
- 默认英文，完整支持简体中文。
- 游戏内配置硬前置为 LunaLib（LunaLib 自身依赖 LazyLib）；无需 MagicLib、GraphicsLib 或 Nexerelin。
- 前置 Mod、游戏核心和正式存档均为只读外部环境。项目不得修改或重打包第三方 Mod。
- 不在自动化流程中启动游戏、使用游戏副本或修改玩家正式存档。

## 版本规则

当前预发布版本线固定为 `0.9.x-preview`。三段版本分别对应大版本更新、小版本更新和修复：
纯修复或安装候选只递增第三段；形成一组可交付功能或兼容性变化时才更新第二段；达到完整
`1.0` 验收门槛后才更新第一段。`build.gradle` 与 `mod/sector_bourse/mod_info.json` 必须保持
同一版本，并由入口契约测试锁定当前版本线。

## 构建

```powershell
.\gradlew.bat check rustCheck `
  -PstarsectorApiJar=C:\YXXH\Starsector\starsector-core\starfarer.api.jar `
  --no-daemon
```

需要单独生成可加载 Mod 时才运行：

```powershell
.\gradlew.bat assembleMod `
  -PstarsectorApiJar=C:\YXXH\Starsector\starsector-core\starfarer.api.jar `
  --no-daemon
```

生成并发布中英文两个互斥可选安装包：

```powershell
.\gradlew.bat packageModReleases `
  -PstarsectorApiJar=C:\YXXH\Starsector\starsector-core\starfarer.api.jar `
  --no-daemon
```

`packageModReleases` 聚合所有自动发现的语言包任务；带 `-PstarsectorApiJar` 的普通 `build` 也会自动依赖该任务并产出全部语言 Zip，不提供 API 的离线 `build` 保持可用且不打包。显式调用语言装配/打包任务但缺少 API 会明确失败，不会静默跳过。

两个包使用相同 `id = "sector_bourse"`，安装时只能选择其中一个；切换语言不会改变存档或启用列表身份。元数据来源、扩展字段规则、生成目录与任务说明见 [Mod 元数据与双语安装包](docs/modding/mod-metadata.md)。

构建通过不等于游戏内验收。安装同步、SHA-256 对账和实机验证由私有文档仓库跟踪记录。

## 目录

```text
sector_bourse/
├── mod/sector_bourse/       # 资源、配置和可加载入口骨架
├── rust/                    # 领域权威、ABI 和 Rust 测试
├── src/main/                # Java 8 核心合同、读模型和测试
├── src/starsectorAdapter/   # Java 17 Starsector 适配器、UI 和 JNI 客户端
├── src/saveProbeTest/       # 保存与原生桥探针
└── docs/                    # 玩家和模组开发者可见的机制文档
```

## 文档

- [文档入口](docs/README.md)
- [模组机制文档规范](docs/modding/README.md)

历史提交由 Git 保存。每个切片完成时同步删除失效实现、无调用者脚本/探针、旧候选哈希、旧预览和
过期文档副本；不再把路线流水、阶段百分比、旧测试数或已完成任务追加到当前文档。
