# 持久化、ABI 与恢复

本页说明 Sector Bourse 生产运行时的 Java/Rust 边界、FlatBuffers 传输、handle 栅栏、单键快照保存和 fail-closed 恢复语义。配置项入口见 [配置与存档](../mechanics/configuration-and-saves.md)，整体分层见 [系统架构与边界](architecture.md)。

## 1. 边界与唯一权威

生产链路只允许一份可写权威：

1. **Starsector 宿主**：在游戏主线程读取 Campaign、经济、市场、行业、商品与存档 API；这些对象只作为不可变观察输入，日切 worker 只能接收已复制的值快照。
2. **Java 薄适配层**：冻结宿主观察、编码生成 DTO、组装请求、把生成结果画到 retained UI，不持有业务状态机或第二套计算公式。
3. **Rust 权威核心**：校验栅栏与输入，在候选状态上执行订单、成交、持仓、现金、账本、风险、公司、市场与持久化操作，成功后一次提交。
4. **只读投影**：界面、图表、账户、订单与诊断只消费同一份 committed observation；失败时保留最后可读视图并停止写入。

## 2. 协议与生成绑定

### 2.1 单一 schema

`protocol/sxb_protocol.fbs` 是 Java/JNI/Rust 生产协议的唯一源：

- FlatBuffers `26.12.11`，文件标识 `SXPB`，根类型 `sxb.protocol.ProtocolEnvelope`；
- 外层消息头固定 `16` 字节，包含 magic、ABI 版本、schema 版本、消息类型、flags 和载荷长度；
- 操作族当前覆盖 `0–162` 共 `163` 个typed操作；
- Rust 与 Java 类型、操作绑定、wire binding 全部由 `protocol/generate.ps1` 生成，生成物不得手工修改；
  同一脚本会按 LF 归一化后的 schema 字节同步 Java 握手指纹与握手 golden，`-Check` 同时拒绝过期生成物、Java 指纹和 golden；
- 小帧载荷上限为 `64 KiB`，更大的逻辑帧拆成带偏移、序号、总长度与整包 SHA-256 的 `PayloadFragmentV1`，重组时必须连续、无重叠且摘要一致。

未知 magic、未知版本、扩展 vtable、未知 union、越界 vector、尾随字节和非规范编码都按协议错误处理，不允许“尽量解析”或静默降级为另一套 JSON 协议。

### 2.2 多线程与大载荷

- JNI 入口按当前线程和 handle 隔离未完成的分片与待拉取响应；同一 handle 默认只允许创建线程使用。
- 市场日切可由 owner 主线程签发一次性 worker 租约：worker 认领后临时成为 handle owner，提交结束必须在 finally 归还；令牌、认领次数和原 owner 都由 Rust Registry 校验，Java pending 栅栏同时冻结原 adapter 的其余入口。
- 分片重组失败会清空该 handle 的未完成传输，后续请求必须从完整帧重新开始。
- 生成绑定把请求和结果映射为强类型 FlatBuffers 表，避免 Java 侧手工拼 JSON 与字符串键访问。

## 3. Handle、栅栏与幂等

### 3.1 Handle 生命周期

- Rust 以正整数 handle 标识一次运行时；`0` 保留给无状态纯投影操作。
- handle 记录创建线程、generation、sequence、当前市场时钟和 committed 状态；租约外跨线程调用、重复认领、已关闭 handle、旧 generation 或过期 sequence 返回稳定诊断码。
- 恢复或替换运行时会在完整校验成功后创建新的 handle，旧 handle 不再可用，避免 Java 继续向半恢复状态写入。

### 3.2 观察栅栏

每个已提交观察至少绑定：

- `generation`：运行时/战役数据代次；
- `sequence`：同一 generation 内的提交序号；
- `gameDay` 与 `tick`：游戏时间与市场 tick；
- `stateHash`：当前提交状态的规范摘要；
- `operationContext`：请求来源、稳定 `operationId`、尝试次数、`attemptId` 与派生 `incidentId`。

写操作必须带同一栅栏内的 `expectedSequence`、游戏日/tick 和客户端业务幂等键。预览本身不改变 sequence；提交、撤单、日切、分红、结算等真实状态变化在成功事务后递增 sequence。若响应丢失，客户端以同一幂等键和上一 sequence 重试时，Rust 可识别“上一提交已成功但响应丢失”的重放，不重复成交或记账。

### 3.3 命令事务

- **Preview**：在候选状态的只读视图上计算拒绝原因、最大可买、预占、费用与风险，不发布任何副作用。
- **Submit**：复核同一栅栏与输入，构造完整候选状态；所有域一起校验成功后由唯一 commit 点发布。
- **失败**：领域拒绝返回稳定错误码与玩家消息键，原状态和 sequence 保持不变；只有协议/句柄/传输/恢复/原子性故障才使 authority 不可写。

## 4. 生产快照

### 4.1 保存链路

保存使用一个不透明快照 key，游戏内固定写入 Campaign `PersistentData` 的：

```text
sector_bourse.save
```

导出链路如下：

1. Java 请求 ABI120 `EXPORT_COMMITTED_SNAPSHOT`；
2. Rust 将当前 `LiveCommittedStateV1` 编码为版本化二进制域文档 `CommittedSnapshotBinaryDocument`，外层使用 `SXBS` 封装，包含格式版本、快照种类、载荷长度和 SHA-256；
3. 该二进制文档再进入 `sxb-snapshot-vnext` 单键 envelope：`SXB-ONLY` magic、schema、状态长度、压缩长度、状态与压缩流摘要、`coreBuildId`、固定 zstd 参数与单帧校验，外层附加完整 envelope SHA-256；
4. ABI120 返回原始 envelope 字节与元数据；Java 适配器按普通 Base64 文本写入 `sector_bourse.save`；
5. 写入前检查 owner 线程、持久化 map 对象身份和现有值类型；写入失败时保留旧文本，不把“尝试保存”报告成成功。

Rust 同时提供带 `SXB1:` 前缀的稳定文本编解码接口，供离线工具和明确使用文本协议的边界调用；当前游戏 PersistentData 适配器保存的是 Base64 编码的原始 envelope。

### 4.2 快照包含的状态

单键文档覆盖同一事务边界内的域快照，包括：

- 运行时会话与现金/股票主状态；
- 市场状态、市场时钟、价格路径与冲击；
- 订单、预占、成交、持仓、现金与账本；
- 保证金容量、借券池、空头、强平与风险事件；
- 公司目录、公司日、生命周期、停产账本与估值输入；
- 公开事件与公司资讯；
- 分红运行时、基金域与商品目录/报价的兼容状态；
- 终止事件、终止执行/结算队列与战役开局冻结配置。

每个域都保留独立版本与规范校验；跨域关联（generation、公司/标的身份、序列、命令回执、账本业务键）在恢复时重新验证，不能只靠各域“单独能解码”就接受。

### 4.3 恢复链路

读档只通过 ABI121 `RESTORE_COMMITTED_SNAPSHOT` 原子恢复：

1. 从 `sector_bourse.save` 一次读取文本，缺失才允许进入全新 bootstrap；类型错误或 map 身份变化直接拒绝；
2. Base64 解码原始 envelope，逐项校验 magic、版本、flags、长度、单 zstd 帧、无字典、固定压缩参数、压缩流摘要、解压长度与状态摘要；
3. 用固定编码参数重编码并逐字节比对，拒绝非规范压缩流或额外尾随数据；
4. 解码 `SXBS` 内部文档和各域二进制快照，重建完整候选状态；
5. 重新计算 observation、generation/day/tick/sequence/stateHash 与所有跨域证据；
6. 将重建状态重新编码为规范字节，必须与输入状态文档逐字节一致；
7. 全部通过后才创建新的可写 handle；任一失败都不发布半恢复句柄，也不覆盖原 `sector_bourse.save`。

### 4.4 资源边界

`sxb-snapshot-vnext` 的业务总量默认不配置固定上限：`maxStateBytes`、`maxCompressedBytes` 和 `maxEnvelopeBytes` 默认为 `None`。代码只保留协议字段、解码窗口、块大小、核心构建 ID 等物理资源边界。分块磁盘快照适配器也默认不按 payload 总量拒绝，避免把测试阶段的临时预算固化为长期游玩上限。

### 4.5 版本与旧档

- 当前 envelope schema 为 `v1`，committed state 文档与各域还有独立 schema；任一未知版本或 `coreBuildId` 不匹配都 fail closed。
- `sxb-legacy-import` 与 `sxb-legacy-snapshot-import` 保留旧数据预检、解析、映射、确认与损坏矩阵测试，属于隔离迁移工具；当前 ABI121 生产读档不会在失败后自动猜测或迁移未知旧档。
- 公司目录身份迁移有独立的显式计划/确认路径；它处理目录映射，不替代快照版本恢复。
- 测试阶段若调整状态结构，应提供显式迁移与回归，不允许在加载时悄悄改变旧档含义。

## 5. 失败语义与诊断

| 层级 | 示例 | 行为 |
|---|---|---|
| 领域拒绝 | 现金/保证金不足、停牌、价格条件不满足 | 返回本地化玩家原因与稳定原因码，不改状态，不关闭 authority |
| 协议拒绝 | 错误 magic/版本/vtable、分片乱序、摘要不符 | 拒绝该请求，清空未完成传输；不进入业务解析 |
| 栅栏拒绝 | 旧 generation/sequence、跨线程、handle 已关闭 | 返回 `SXB-HANDLE-*` / `SXB-LIVE-*` 诊断，不写入 |
| 快照拒绝 | 截断、坏哈希、未知版本、非规范压缩 | 恢复失败，保留原值与最后可读状态，禁止写入 |
| 致命 authority 故障 | 事务原子性、panic、句柄/恢复失败 | authority 进入不可用或只读恢复路径，UI 显示明确状态 |

`operationContext` 让一次点击、重试和最终失败在日志、诊断事件与玩家问题报告中保持同一 `operationId`/`incidentId`；`playerMessageKey` 面向玩家，`diagnosticCode` 面向排查，两者不能互相替代。

## 6. 代码入口

- [协议 schema](../../protocol/sxb_protocol.fbs)
- [协议说明](../../protocol/README.md)
- [Rust ABI](../../rust/crates/sxb-abi/src/lib.rs)
- [单键快照实现](../../rust/crates/sxb-snapshot-vnext/src/single_key.rs)
- [生产 committed snapshot 编解码](../../rust/crates/sxb-abi/src/live_committed_snapshot.rs)
- [Java 单键存储适配器](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/StarsectorSingleKeySnapshotStoreV1.java)
- [Java 宿主运行时持久化边界](../../src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/RustHostRuntimePersistenceV1.java)
