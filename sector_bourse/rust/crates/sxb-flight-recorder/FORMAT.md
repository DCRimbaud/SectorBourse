# Flight Recorder Snapshot Format v1

该格式只描述 `sxb-flight-recorder` 的内存快照，不包含业务存档内容。所有多字节整数均为大端序，
固定长度字段无填充。解析器必须先验证 magic、版本、头长、载荷长度和计数守恒，再验证尾部
SHA-256；校验范围为从 magic 开始到载荷末尾的全部字节，不包含末尾 32 字节摘要。

## 文件头（68 字节）

| 偏移 | 长度 | 字段 | 约束 |
|---:|---:|---|---|
| 0 | 8 | `magic` | 固定 ASCII `SXBFR001` |
| 8 | 2 | `formatVersion` | `u16`，当前为 `1` |
| 10 | 2 | `headerBytes` | `u16`，固定为 `68` |
| 12 | 8 | `capacity` | `u64`，必须大于 0 |
| 20 | 8 | `retainedCount` | `u64`，必须等于 `min(capacity, acceptedCount)` |
| 28 | 16 | `acceptedCount` | `u128`，当前窗口生命周期累计接收数 |
| 44 | 16 | `droppedCount` | `u128`，必须等于 `acceptedCount - retainedCount` |
| 60 | 8 | `payloadLength` | `u64`，必须等于文件总长减 `68 + 32` |

文件头后紧跟 `retainedCount` 条记录，按最旧到最新排列；最后 32 字节为 SHA-256。

## 记录编码

每条记录至少 105 字节，字段顺序如下：

| 顺序 | 长度 | 字段 | 约束 |
|---:|---:|---|---|
| 1 | 1 | `kind` | `1`=Boundary，`2`=Incident |
| 2 | 1 | `reserved` | 固定为 `0` |
| 3 | 2 | `stage` | 非零 `u16` |
| 4 | 8 | `generation` | `u64` |
| 5 | 8 | `sequence` | `u64` |
| 6 | 8 | `gameDay` | `u64` |
| 7 | 8 | `tick` | `u64` |
| 8 | 8 | `ledgerTick` | `u64` |
| 9 | 8 | `startedAt` | 调用方单调 tick |
| 10 | 8 | `finishedAt` | 调用方单调 tick |
| 11 | 1 | `elapsedPresent` | `0` 或 `1` |
| 12 | 8 | `elapsedTicks` | `elapsedPresent=0` 时必须为 `0`；否则等于 `finishedAt - startedAt` |
| 13 | 2 | `anomalyFlags` | 低 3 位有效；bit0 必须与 `elapsedPresent == 0` 一致，bit1/bit2 不得与已保留历史已知矛盾；无淘汰历史时必须逐条精确 |
| 14 | 32 | `stateHash` | 原始 32 字节 |
| 15 | 1 | `operationPresent` | `0` 或 `1` |
| 16 | 0/1 | `operationLength` | 仅存在时写入，`1..=160` |
| 17 | 0..160 | `operationId` | 合法且不含控制/空白字符的 UTF-8 |
| 18 | 1 | `attemptPresent` | `0` 或 `1` |
| 19 | 0/1 | `attemptLength` | 仅存在时写入，`1..=160` |
| 20 | 0..160 | `attemptId` | 合法且不含控制/空白字符的 UTF-8 |

异常位：bit0=`INVALID_TIME_RANGE`，bit1=`OUT_OF_ORDER_TIMESTAMP`，
bit2=`DUPLICATE_STAGE`。时间倒置仍保留原记录并以 `elapsedPresent=0` 表示。
发生淘汰后，快照不保留被淘汰记录，因此 bit1/bit2 为真时可能来自已淘汰历史；解码器只拒绝
缺少已保留历史已能证明的位，并在 `droppedCount=0` 时要求位与保留历史完全一致。
