# UI 扩展与数据链接入

本页面向维护交易终端的开发者，说明新增页面、页签、块或交互控件时必须接入的共享基础设施。适用入口为生产 retained UI；离线预览只用于视觉与结构检查，不能替代生产清单、运行时观察或实机验收。

## 单一描述入口

### 页签与本地化标题

`UiLocalizedTabV1` 只声明三项稳定信息：动作后缀 `id()`、双语资源键 `labelKey()`、本地化目录不可用时的英文 `fallbackLabel()`。同类页签统一由 `UiLocalizedTabSetV1` 建立不可变顺序和索引，Presenter 不得自行维护第二份标题数组或顺序表。

当前接入示例：

- `AccountActivityModeV1`：账本、日历、成交、风险事件；同时声明是否分页和单页行容量策略。
- `CompanyResearchSectionV1`：概览、经营资产、财务、股东股本、资讯。

新增页签时，先在描述枚举中填写 `id`、中文/英文本地化键和英文回退，再由 Presenter 读取 `tabSet().labels(session()::label)` 与 `selectedIndex(...)`，由输入层调用 `fromId(...)` 恢复模式。不要在按钮文案、状态类或账本中写语言判断。

本地化键必须同步加入 `en-US` 和 `zh-Hans` 的资源分片。`UiStaticLocalizationKeyAuditTest` 会同时核对共享页签描述和源码中的静态键，`validateLocalization` 会检查所有已声明语言的键集合、占位符和长度约束。

### 动态字段与 retained 控件

`UiProductionDataChainV1` 是 retained 控件和动态字段的唯一生产契约注册表：

- `bindField(node, id)` 声明动态字段的 Rust 已提交快照来源、ABI 字段、解析器、ViewModel 字段和真实绘制处理器。
- `bindControl(node, id)` 声明交互控件的真实绘制/命中处理器、动作表达式、点击后必须变化的 ViewModel 字段与 committed 刷新要求。
- `handlesAction(concreteActionId)` 从同一注册表派生合法动作路由；动作表达式只接受精确值、单个尾随 `*` 前缀，以及用 `|` 分隔的多个路由。

在生产 inventory 收集作用域中，未知字段或控件会在构造期抛出 `IllegalArgumentException`。普通组件单元测试可以不进入生产作用域，但运行时一旦安装数据链观察器，`UiRoot` 会立即扫描 retained 树并报告未绑定交互节点，仅对同一节点去重，不等到玩家点击才暴露。

仍由文本选项、快捷路由或旧命令直接派发、没有 Button/Tabs/Input 承载的动作，集中声明在 `TradingWorkstationDataChainHealthV1` 的 `DIRECT_COMMAND_PATTERNS`。不要把已绑定 retained 控件的动作再复制进该表。

### 弹层与悬浮卡分层

`UiLayerKindV1` 提供三类不同输入契约，不能为了省事全部改成模态框：

- `MODAL`：交易确认、数字输入、迁移确认等必须阻断背景操作的流程；只由显式确认、取消或 ESC 关闭。
- `FLOATING_WINDOW`：可拖动、可留驻的非模态信息窗，基类为 `FloatingWindowV1`。它只拦截自身矩形命中的输入，窗口外点击继续落到下层热力图、表格或按钮；切换页面、切换筛选范围或关闭选中对象时必须由会话输入层清理状态。公司热力图选中卡是当前接入示例。
- `HOVER_CARD`：由 `UiHoverCardControllerV1` 管理短延迟出现、约两秒浅色边框进度锁定、安全移动走廊、离开缓冲和手动关闭。锁定后允许鼠标移入卡片继续操作；边框进度只使用主题 `border` / `focus` token，不得借用涨跌、警告或装饰色。

悬浮卡不得读取或修改交易权威状态，只持有已格式化的展示字段和显式动作回调。会改变资金、持仓、订单或持久化的流程仍走 `MODAL`。新组件不得各自复制一套延时、锁定、外部点击或拖动状态机。

### 装甲切角与面板边沿

所有面板、卡片与按钮共享 `TradingWorkstationChromeV1.insetArmorRingCut` 与 `insetArmorFaceCut`，预览和实机壳层也必须调用同一公式。外圈、亮带、暗槽和面层在斜边处统一按平均法向厚度平行内缩，每一层都落在下层实色区域内：这样倒角边沿连续且有凸起台阶，不会因为多层共线抗锯齿反复叠出背景白缝。不要再把任一层切角改回 `cut - horizontal - vertical` 的共线写法，也不要为单层另调不同公式。深色按钮面（例如浅色主题选中青色按钮）的倒角高光必须限制在同色系低亮度范围，不能直接混入高比例白色形成近白浅环。

## 新增页面或组件

一个完整批次应同时完成以下接线：

1. 在共享描述或不可变 Content 规格中声明稳定 ID、文案、顺序和边界校验；不要从视图类里临时拼接业务状态。
2. 在 retained View 创建控件时立即调用 `UiProductionDataChainV1.bindField` / `bindControl`。表、热力图、日历格、滑杆和输入框都属于交互控件。
   只读指标统一使用 `ReadOnlyDataContentV1.MetricsV1` / `MetricStripViewV1`，不要为新页面再写一套卡片布局。
3. 在 `UiProductionDataChainV1` 登记字段和控件，写明来源、ABI、解析器、真实处理器、动作表达式与 committed 后置字段。
4. 在状态类和输入层接入模式恢复、点击路由、边界夹紧与生命周期清理；会话关闭、读档或页面销毁后不得遗留上一会话的选中态。
5. 把该模式或弹窗的真实 Content/View 加入 `TradingWorkstationProductionSceneV1`。凡是只在特定模式、筛选浮窗或弹窗中出现的新控件，都要构造对应的生产场景变体，让自动 inventory 覆盖它。
6. 同步维护语言包资源；`UiStaticLocalizationKeyAuditTest` 会自动发现 `catalog.json` 中的全部语言和所有 `UiLocalizedTabV1` 枚举，并扫描全部生产 UI 源码中的静态本地化键，不需要再手工补测试清单。
7. 只使用 `UiTheme` 语义令牌和当前主题的方向色 API；不要在 View、Content 或业务投影里硬编码红绿方向或新的 RGB 主题色。
8. 保留 retained 节点并通过原地内容更新减少重建；新增昂贵路径时使用现有 `RuntimePerformanceTelemetryV1.recordUiStage(...)` 采样，而不是只在日志里打印耗时。
9. 在 `tools/ui_preview/org/sectorbourse/preview/PreviewScenarioCatalogV1.java` 登记预览场景。该注册表同时驱动 PowerShell 的中英文 × 浅色/深色渲染和 Gradle 产物门禁；不要另改 `render-redesign-preview.ps1` 里的任务列表。

### 语义色调与方向表面

`UiSemanticToneV1` 是所有 UI 色调的唯一语义目录；`UiThemedToneV1` 让页面自己的 `ToneV1` 只负责映射语义，不再各自复制颜色 `switch`。新增内容规格时应直接声明 `UiSemanticToneV1`，或定义实现 `UiThemedToneV1` 的领域枚举。

热力图、日历等大面积方向编码统一调用 `UiTheme.Colors.directionalFill(UiSemanticToneV1, intensity, pressed)`，并使用 `directionalInk(fill)` 自动选择可读前景。该方法只接受 `POSITIVE` 或 `NEGATIVE`，从活动主题实际的涨跌 token 与表面色派生三档平涂色，不读取 RGB 通道判断红绿，也不保存固定表面色；因此 LunaLib 切换方向、主题替换 token 或后续新增方向组件都会自动沿用同一约定。`UiThemeExtensionContractTest` 会拒绝新增的本地 `Tone` 颜色映射或零参数 `argb()` 副本。

## 跨语言清单夹具

`rust/crates/sxb-application/tests/fixtures/ui_data_chain_production_inventory.json` 是 Java 自动汇总清单与 Rust 验证器之间的门禁夹具，不得手工改摘要。

完成生产控件或场景变体变更后运行：

```powershell
.\gradlew.bat writeUiDataChainFixture
```

该任务从真实 `TradingWorkstationProductionSceneV1.productionInventory()` 生成 UTF-8 内容并原子替换夹具；夹具与当前生产场景不一致时，`ProductionUiDataChainInventoryV1Test` 会失败。

## 自动覆盖门禁

新增功能不应依赖维护者在评审时临时想起主题、本地化、数据链或预览图。以下门禁直接扫描目录或消费共享注册表，新增文件落在旧清单之外时会失败：

- `UiThemeExtensionContractTest` 扫描整个运行时 UI 目录：除共享 `UiSemanticToneV1` / `UiThemedToneV1` 外，任何领域 Tone 枚举都必须接入统一主题解析，运行时代码不得绕过活动主题直接取涨跌色常量。
- `UiStaticLocalizationKeyAuditTest` 自动发现 `catalog.json` 的全部语言和实现 `UiLocalizedTabV1` 的枚举，核对所有静态 `label` / `productLabel` / `text` 键在每种语言分片中存在，并要求页签英文回退不含中文。
- `ProductionUiDataChainInventoryV1Test` 扫描全部运行时 UI 源码中的字面动作与 `UiRoot` 构造，要求字面控件动作已在 `UiProductionDataChainV1` 登记、每个生产 `UiRoot` 都安装数据链观察器，并核对每个 `WorkspaceId` 都有对应生产表面组。
- `PreviewScenarioCatalogV1` 是预览场景唯一声明源：`--self-test` 自动检查所有玩家可见 `WorkspaceId`、预览工作区和本地化页签均有场景；`verifyUiPreviewArtifacts` 检查 `light/zh-Hans`、`light/en-US`、`dark/zh-Hans`、`dark/en-US` 四套 PNG、图集 README 引用及 `DIAGNOSTIC_COUNT=0`。新增场景后必须重新渲染中英文浅深四套图，构建门禁不会允许缺图通过。

## 定向验证

新增或修改 UI 接线后，至少运行受影响门禁：

```powershell
.\gradlew.bat uiFrameworkTest validateLocalization
.\gradlew.bat test --tests org.sectorbourse.integration.UiStaticLocalizationKeyAuditTest --tests org.sectorbourse.integration.GameEntryContractTest
.\gradlew.bat auditSourceComments
```

`uiViewportEvidence` 会直接布局共享生产场景，并在 1366×768、1920×1080、2560×1440 三套逻辑视口下检查节点越界、文本截断/重叠、命中丢失和未绑定交互控件。它和 Java2D 预览都不能替代游戏内 GL、实际字体、输入法与 Campaign 生命周期验收。
