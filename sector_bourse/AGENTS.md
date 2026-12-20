# Sector Bourse 源码注释规则

> 当前仓库是只保留公开机制文档的代码快照时，`docs/design`、`docs/verification` 和
> `docs/reference` 位于单独的私有文档仓库。此时涉及这些内部文档的规则以源码、配置、测试和真实
> 运行结果为准；需要在本地完整工作区查阅内部文档时，再使用私有文档仓库的对应文件。

## 语言

1. 第一方 Java 和 Rust 源码注释只使用简体中文。
2. 代码标识符、类型名、API 名、协议名、错误码、资源键和标准标签保留英文。
3. 玩家可见文本属于本地化资源，不受本规则约束。
4. 第三方、vendored、生成代码的许可证和原始注释保持原样。
5. 禁止继续生成 `SXB-DESIGN-EN`、`SXB-RISK-EN`、`SXB-BUG-EN` 或
   `SXB-LIMITATION-EN`。

## 文件头

每个第一方 Java 和 Rust 源码文件都必须在文件开头保留中文文件头。简单 DTO、枚举、短函数、
纯数据接口和直接转发适配器使用简短文件头；复杂模块使用详细文件头。

文件头只写当前实现能够证明的信息：

- 文件、模块和主要类型。
- 具体职责：输入、输出、状态变化和业务结果。
- 必须保持的边界与不变量。
- 失败、恢复、线程、生命周期、持久化或 ABI 语义。
- 有证据的已知风险和限制。
- 最近修改时间。

简单类型可以只写具体职责和边界；组合根、事务、状态机、持久化、恢复、ABI、游戏 API 适配器和
复杂测试还必须写失败语义、线程/生命周期、已知风险和未验证项。

禁止使用“本文件实现 X”“属于某层”“定义并维护字段”“执行当前层次允许行为”等目录复述。
文件头必须根据真实实现编写，不得根据包名自动编造职责。

## 局部注释

局部注释只在解释代码无法直接表达的契约时出现：

- 算法理由、顺序依赖、并发假设和缓存失效。
- 失败回滚、重试、幂等和资源所有权。
- 协议怪癖、兼容分支、workaround 和精确触发条件。
- 已确认 bug 的复现路径、影响和暂不修复原因。

已有详细内部注释不得为了缩短文件而删除。即使内容较长，只要解释算法、顺序、不变量、事务、
并发、生命周期、失败恢复、兼容、持久化或 ABI 边界，就必须保留并翻译；无法判断价值时先保留。
只有机械双语头、逐字复述字段/getter/赋值的注释和纯装饰分隔线可以直接删除。

不翻译下一行代码，不复述变量名，不写未来计划或过程日志。风险标记统一使用
`SXB-DESIGN`、`SXB-RISK`、`SXB-BUG`、`SXB-LIMITATION`，标记后的说明使用中文。

注释只描述当前实现的职责、边界、不变量、协议和失败语义，不记录代码来源或迁移过程。
禁止出现“承接 Java 业务”“旧 Java 实现”“迁移自/移植自某实现”“参考某 Mod、模组、参考图或
参考终端”等来源叙述，也不得用 `Java-compatible`、“与 Java 对拍/一致/兼容”代替当前契约。
需要说明兼容性时，直接写清现在必须保持的格式、字段顺序、哈希、行为或失败边界。Java 宿主、
JNI、Java2D 等真实运行边界可以描述，但不得借此记录历史来源。

## 工具

文件头工具只允许处理显式指定的路径，并要求提供具体中文职责；没有描述时拒绝生成。

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File sector_bourse/tools/update-java-file-headers.ps1 `
  -Paths sector_bourse/src/main/java/org/sectorbourse/example/Example.java `
  -Description "把不可变订单命令写入订单 owner，并在失败时保持预占和账本不变。"
```

Rust 文件使用同一规则：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File sector_bourse/tools/update-rust-file-headers.ps1 `
  -Paths sector_bourse/rust/crates/sxb-application/src/example.rs `
  -Description "校验并发布同一代的六个状态域，根对象最后写入。"
```

删除旧机械文件头时显式使用 `-RemoveManagedHeader`。禁止在未指定路径时全库生成或刷新描述；
批量补头前必须先逐文件或按小批次确认真实职责。修改文件时同步更新“最近修改”。

提交前运行：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File sector_bourse/tools/audit-source-comments.ps1
pwsh -NoProfile -ExecutionPolicy Bypass -File sector_bourse/tools/verify-comment-only-change.ps1
pwsh -NoProfile -ExecutionPolicy Bypass -File sector_bourse/tools/verify-comment-retention.ps1
```

审计只扫描 Java/Rust 的真实注释 token，不修改字符串、本地化资源或第三方许可证。注释整理不得
改变程序行为；代码等价检查必须通过。注释保留检查用于防止详细内部说明被以“精简”为由删除；
需要同时运行编译、Javadoc、lint 和相关测试。

## 设计意图、风险和已知问题

1. 设计意图在全量审查或契约确认后补充，不从类名推断。
2. `SXB-BUG`、`SXB-RISK` 和 `SXB-LIMITATION` 只能来自代码审查、真实测试、故障注入或现场
   路径推演；没有证据的猜测不得写成事实。
3. 文件头只汇总影响整个文件理解的契约；触发点级风险写在对应代码附近。
4. 注释批次与业务代码批次分开提交。

## 文档治理

1. 默认不设最低字数。只有用户明确要求某个一次性方案达到指定篇幅时才执行；日常设计、状态和
   阶段文档以最少必要信息为准。
2. 每个主题只能有一个权威 owner。当前产品范围以
   `docs/design/20-current-product-scope-and-simple-operations.md` 为准，其他文档只引用，
   不复制第二套产品阶段。
3. 当前有效文档只保留：目标、边界、稳定契约、验收和未验证项。历史审查、旧方案比较和已废弃
   数值直接删除；需要追溯时使用 Git，不新建 review 副本。
4. 新增内容前先判断它是否会改变实现、测试或玩家行为。不会改变三者的背景说明不进入当前文档。
5. 主设计文档建议不超过 20,000 字符；超过时必须拆成 owner 文档或附录，并在文档索引说明
   原因。范围、状态和计划入口优先控制在 20,000 字符以内。
6. 当前状态只写入 `docs/verification/current-handoff.md` 和
   `docs/design/27-implementation-gap-register.md`。不创建逐批 verification、目标总账、
   阶段百分比或逐提交流水账。
7. 文档修改必须更新 `last_updated`；范围变化必须同步文档索引和权威 owner。自动化扫描发现旧
   杠杆、旧阶段、已删除功能或固定商品数量时，必须标为历史或移除。
8. 任何临时文档、任务规则、审计清单或新增配置都必须写清 owner、唯一用途以及删除、归并
   或原位替换条件。长期通用规则归 `AGENTS.md`；只服务于一次迁移的方案归对应迁移 owner，
   完成后从工作树删除并同步索引，Git 历史是唯一归档，不保留“归档副本”。机器证据复用
   单一文件原位更新，不按批次复制；除生产所需权威配置外，不得为工作包新增长期配置文件。
9. 删除默认在每个竖切片完成时执行，不等整个迁移结束：同片删除被替代的 Java/协议/配置、
   无构建或测试调用者的探针与脚本、失效预览、旧候选哈希和悬空文档引用。安装候选替换时
   同步只保留当前候选的一份 `install-candidate-*.sha256`；`current-handoff.md`、`27` 与
   `github-reference-matrix.md` 原位替换当前事实，禁止追加逐提交复核章节。`audit-docs.ps1`
   与 `audit-repository-hygiene.ps1` 是持续门禁，任何新脚本或工具目录都必须先接入实际任务，
   一次性使用结束后在下一片删除。

## Rust-first 实现边界

1. 所有新功能默认用 Rust 实现，包括业务规则、状态转换、校验、聚合、估值、会计、风险、
   排序、投影、派生数值、数据转换、持久化序列化、协议逻辑、算法和仿真。不得因为改动小、
   写 Java 更快或“以后有空再迁”而新增 Java 业务逻辑。

2. Java 只允许承担 Starsector 和 JVM 无法绕开的宿主接口：`BaseModPlugin`/Campaign
   生命周期、Campaign/Economy/Market/Industry API 观察、玩家输入事件捕获、JNI 声明与
   传输封装、原版钱包/存档/月报调用、OpenGL/字体/窗口资源调用、LunaLib 公开接口适配，
   以及由 IDL 生成的 Java 消息类型。Java 适配器不得持有业务状态或推导第二套结果。

3. UI framework 的 measure/layout/paint/hit dispatch 和实际游戏绘制可以留在 Java，因为它
   直接依赖 Starsector UI/OpenGL API；但金融、公司、市场、订单、风险、指标、图表数据、
   排名、汇总、格式化规则和任何会影响业务结果的输入都必须由 Rust 输出 committed 只读结果。
   如果一段 Java 逻辑可以在 Rust 中计算且不与游戏对象交互，就必须迁到 Rust。

4. 遗留 Java 代码不因“暂时不与 Rust 冲突”而保留。`modules.*`、`application.*`、
   `bootstrap.runtime.*`、`adapters.persistence.memory.*`、`compat.legacy.*`、手写 codec、
   手写 JNI DTO/schema 和 `uireadmodel` 中的业务投影/计算/汇总都属于待迁移债务，必须在
   WP1/WP3/WP6 中迁到 Rust 或删除。旧格式导入逻辑也必须用 Rust 实现；确需 Java 的
   瞬时包装器只能调用游戏 API，不得承载领域逻辑，并必须有明确删除条件。

5. 例外只允许出现在 Starsector/Java/OpenGL API 强制要求 Java 的边界，并且必须在
   `docs/design/33-single-authority-and-persistence-architecture.md` 与
   `docs/design/34-architecture-migration-workpackages.md` 记录强制原因、允许包名、
   失败边界和退出条件。不得用“适配器”名义新增 Java 业务模块。

6. 架构测试、ArchUnit 或发布 JAR 字节码清单必须阻止新的 Java 业务包和旧权威路径重新进入
   生产产物；违反 Rust-first 白名单的批次不得提交或安装。

## Starsector/宿主 API 证据门禁

1. 凡是涉及 Starsector、LunaLib、LWJGL、OpenGL、游戏资源、Campaign 生命周期、存档回调、
   EconomyAPI、MarketAPI、Industry、输入或原生库接口的改动，编码前必须先核验实际安装版本
   的 API，不得凭记忆、类名猜测或示例臆造方法签名。

2. 查证由代理自主完成，不要求玩家逐步配合：读取本机 `starsector-core` 下的
   `starfarer.api.jar`、`starfarer_obf.jar`、`fs.common_obf.jar`、`lwjgl.jar` 等实际 JAR
   与类清单（`jar tf`），用 `javap -p -c -s -constants` 检查 API 和实现类的真实签名、继承、
   调用指令、异常、同步、资源释放和状态变化；优先读取官方文档、官方/公开源码与固定 SHA 的
   成熟 Mod 参考。必要时在仓库内编写针对真实 API JAR 的离线编译探针或纯 Java 反射/字节码审计测试。

3. 最少记录材料必须包括：游戏版本；`starfarer.api.jar`、实现 JAR 和相关前置 JAR 的路径
   与 SHA-256；实际类/方法/字段签名与关键调用链；调用线程和生命周期；返回值、异常、事件
   是否被消费、资源释放及失败语义。不能把“编译通过”当作运行时行为已经证明。

4. 不得把 API 查证转嫁给玩家。只有静态字节码、公开源码、离线探针都无法确定的运行时现象，
   才把它汇总进下一次玩家主动打开游戏时的批量可丢弃存档验收；单个 API 改动不得要求玩家
   随时上线确认。在运行时证据缺失期间，代码必须标记为未验证或保持在 fail-closed 边界，
   不得用猜测、未验证反射、字符串调用或 `LinkageError` 吞异常伪装完成。

5. 如果现有 API 没有所需能力，必须记录为不可用或被游戏接口阻止。游戏接口适配器只在薄
   边界内调用宿主 API；业务状态和计算仍归 Rust。接口查证结果写入当前 WP 或缺口证据，
   涉及新参考时同步更新 `docs/reference/github-reference-matrix.md`。API 版本变更后必须
   重新读取游戏代码并核验签名、行为和编译门禁，旧结论不能沿用。

## 共享中心批量 cutover 与代理所有权

1. `CoreSessionRuntime`、持久化总线和协议总装等共享中心入口采用单一批量 cutover：
   先冻结完整契约，再在长期隔离分支完成全部模块、调用方迁移和旧实现删除。
2. 分支内部可以按互不重叠模块独立编译和单测，但不得把半接线状态合入 `main`，不得保留
   双生产回退，也不得把同一批共享总装拆成多个同时改写同一组 runtime/bootstrap/restore
   文件的并发小切片。
3. 整批完成后统一审查、集成门禁，并通过一个 PR 合并。每个完整模块由一个代理从头负责到
   尾，禁止在代理之间转交未完成实现；主会话只负责冻结契约、审查、冲突合并和最终验收。
4. 文件与模块拆分按完整职责边界处理，同一声明周期、owner、失败/恢复契约和测试入口的
   代码保持在同一模块；禁止按单个类、方法、字段、DTO 或零碎步骤过度拆细。只有职责、
   调用边界或测试范围确实独立时才拆成新文件，避免产生大量相互包装的碎片模块。
5. 每次开工前先选择功能、契约和验证强度不变的最快等价方案。优先一次完成一个完整
   功能模块的批量实现、接线和定向验证，再统一处理编译错误与冲突；不得为了形式整齐、
   便于逐提交展示或降低单次思考量而增加文件数、交接次数或重复门禁轮次。若较慢方案
   只是更保守或更零碎，而不会带来功能正确性收益，直接采用较快方案。

## 快轨竖切片与门禁分层

本节是长期执行约定，不因当前目标完成、WP 结束或迁移文档归档而删除。

1. 每个 WP 必须拆成可独立提交的竖切片。一个切片同时交付真实实现、对应回归测试、需要
   删除的旧路径和当前证据；不得先铺长期重复适配层，再把接线与删除留成下一批。
2. 默认循环固定为：读取最小必要真实代码/字节码，完成一个竖切片，运行受影响定向测试，
   检查差异并提交。接口哈希未变时复用已有 `jar tf`/`javap` 证据，不重复调查同一事实。
3. 每个切片只运行受影响测试、格式或依赖门禁；完整 `check`、`rustCheck`、全套字节码、
   本地化和全预览只在 WP 退出、安装候选前和最终验收执行。修改共享持久化、ABI 或协议时，
   只追加最小的跨语言或保存/重载定向门禁，不自动升级成全量门禁。
4. 禁止无理由使用 `--rerun-tasks`、`clean` 或重跑未受影响的预览。UI 切片只重建受影响页面
   的 1920×1080 母版和像素证据；其他比例与全部页面在 WP 退出时统一检查。运行时 GL 证据
   只进 WP8 的玩家批量验收。
5. 宿主 API 证据按本机 JAR SHA-256 和类/成员集合缓存。只有 JAR 哈希、目标接口或待验证
   字节码调用链变化时才重新读取；证据保存为机器可审计的紧凑记录，不在多个文档重复粘贴。
6. 文档在契约变化或 WP 边界更新一次；竖切片提交说明写清定向验证和遗留风险，不逐测试
   刷新 `current-handoff.md`，不新建逐批状态副本。
7. 必须等待玩家的运行时探针统一排队到玩家下一次自然打开游戏时执行，不阻塞可独立完成的
   离线切片，也不要求玩家逐步上线确认。游戏未打开时继续推进不依赖运行时的实现与证据。
8. 同一技术问题连续两个定向尝试没有缩小失败面时，停止重复尝试，记录具体阻塞证据并转做
   同 WP 的其他独立切片；不得把时间继续消耗在重复 `javap`、重复预览或全量门禁上。
