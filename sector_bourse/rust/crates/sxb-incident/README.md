# sxb-incident

独立 incident 诊断包核心 crate，不直接接触生产存档、ABI、JNI、游戏宿主或 UI。
生产由 `sxb-application` 会话 owner 经 ABI144–147 组合，核心只接收已脱敏模型与注入时间。

## v1 契约

- 顶层 magic 为 `SXBINCDP`，独立 `WIRE_FORMAT_VERSION = 1` 与
  `INCIDENT_SCHEMA_VERSION = 1`；不与正式存档、ABI 或协议版本共用编号。
- 包头固定 24 字节：magic、wire 版本、schema 版本、总长度、section 数量。
- 尾部固定 32 字节 SHA-256，覆盖整段包头与全部 section。
- section 顺序固定为 `ENV(1)`、可选 `CONF(2)`、可选 `UI(3)`、`HIST(4)`、`FAIL(5)`；
  必选 `ENV/HIST/FAIL`，可选 section 可缺省。
- 已知 section 各自带 `sectionVersion`；未知版本、未知 section、重复 section、非规范顺序、
  缺失必选 section、截断、尾随字节、非法长度、非法 UTF-8/枚举/布尔和控制字符全部拒绝。

## 模型

- `ENV`：`game`、`mod`、`build`、`ABI`、`schema`、`protocol` 与脱敏策略上下文。
- `CONF`：可选配置 schema、来源、开发者模式与运行时策略版本。
- `UI`：可选 surface/view/focus/last-hit 占位。
- `HIST`：只用于诊断的有界近期动作环，保存容量、累计丢弃数、动作边界、阶段、
  `operationId`/`attemptId` 与脱敏摘要；解码时动作数超过容量直接拒绝，不截断。
- `FAIL`：incident ID、原因码、玩家文案键、严重度、可恢复性、业务状态影响、
  重试/幂等语义、首次/最后时间、累计次数和脱敏摘要。

## 脱敏与正式存档

- 所有文本字段只能构造为 `RedactedText`；敏感赋值与用户目录路径在写入模型前遮蔽，
  赋值键名统一识别 snake_case、camelCase、kebab-case 和 header 形式；控制字符、双向控制
  和零宽格式字符直接拒绝，超长堆栈或其他文本直接拒绝而非截断。
- `RedactionContext` 是必选环境字段，策略版本固定 1；`FormalSaveContentPolicy` 只有
  `Excluded`，解码其他值返回 `FormalSaveCopyForbidden`。
- 包模型不提供任意二进制或正式存档载荷字段，离线校验器只处理 incident 包字节。

## 日志隔离

- `DiagnosticLogRelay` 只接收已脱敏文本，构造时预留固定队列容量；满队列拒绝新日志并累计
  背压计数，不阻塞交易或账本调用。
- 日志器返回失败或 panic 时，中继吞并异常并把当前条目保留在队首等待后续有限刷写；日志器
  执行期间再次入队或刷写会被非递归守卫拒绝并计数。
- 日志中继没有文件、时钟或全局静态状态，单实例只能在其 owner 线程内使用。

## 离线校验

```rust
let report = sxb_incident::validate_offline(&package_bytes)?;
```

校验器执行完整解码与规范重编码比对，返回 schema/wire 版本、SHA-256、实际 section 集合、
动作数、丢弃计数和 incident 累计次数，不回显诊断文本。
