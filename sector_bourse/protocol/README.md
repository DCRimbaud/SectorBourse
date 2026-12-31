# Sector Bourse 生产协议与生成

本目录是 Java/JNI/Rust live 生产链路的唯一协议源。`sxb_protocol.fbs` 同时生成 Rust 与
Java 类型；生产命令、只读模型、握手和大载荷分片不再经过手写 JSON、动态字段树或字符串键协议。

## 唯一 schema

- 唯一源文件：[`sxb_protocol.fbs`](sxb_protocol.fbs)
- 采用的生成器：官方 FlatBuffers `flatc 26.12.11`
- Root：`sxb.protocol.ProtocolEnvelope`
- File identifier：`SXPB`
- 消息族：`HandshakeV1`、`SmallFrameV1`、`PayloadFragmentV1`、`ReadOnlyMarketQuoteV1`
- 操作族：`LiveOperation` 0–162 共 163 个操作，其中 154 为市场订单风险投影，155 为公司/经济/
  股权/持久化域契约收口，156 为 runtime/settlement/ledger 三域契约收口，157 为合并设置 JSON，
  158 为开发者模式市场数据集录制，159 为公司日观察的最小生命周期状态与停产账本读取，
  160 为下一市场日原始开盘观察的最小 lane carry 读取，161 为公司历史新闻档案读取，
  162 为已提交公司目录读取/严格追加事务
  规范化；`OperationRequestLow/High` 与
  `OperationResultLow/High` 拆分保证 Java `ubyte` union 上限内的完整强类型覆盖

外层帧头固定为 16 字节小端格式：

| 偏移 | 长度 | 字段 |
|---:|---:|---|
| 0 | 4 | magic `SXBP` |
| 4 | 2 | ABI 版本 |
| 6 | 2 | schema 版本 |
| 8 | 2 | `MessageKind` |
| 10 | 2 | flags，当前必须为 0 |
| 12 | 4 | FlatBuffers payload 字节数 |

FlatBuffers payload 使用 `file_identifier` `SXPB`。`HandshakeV1` 固定携带 ABI、core version、
build ID、schema 支持范围和 32 字节协议指纹。协议指纹是域分隔标签
`SXB-PROTOCOL-FINGERPRINT-V1\0` 与按 LF 归一化后的本 schema 源字节的 SHA-256。

未知结构按 fail-closed 处理：外层 magic/版本/kind/flags/长度必须精确匹配；FlatBuffers
根标识、union 标签、每张表的 vtable 槽位数、字段范围、字符串终止符和向量边界必须符合当前
schema；任何额外 vtable 槽位、未知 union 标签或无法归属的非零字节都会被拒绝。

小帧 payload 上限为 64 KiB。更大的逻辑帧使用 `PayloadFragmentV1` 显式分片，分片携带
`total_bytes`、`payload_offset`、`chunk_index`、`chunk_count`、操作码、方向、schema 版本与
整包 SHA-256。重组器要求元数据一致、下标不重复、偏移与长度连续且无重叠，并在完整后校验
整包摘要。

`ReadOnlyMarketQuoteV1` 是具名只读模型，外层 `MessageKind.ReadOnlyMarketQuote = 4`，union
标签为 4。模型携带 `instrument_id`、`game_day`、`state_generation`、最优买卖价、最近成交价和
32 字节 `quote_hash`；Rust 编码与解码要求 instrument ID 为 1..=96 UTF-8 字节、
`state_generation` 非零、三项价格均为正且 `best_ask_minor_units >= best_bid_minor_units`。

分片偏移字段使用 `payload_offset` 而非 `chunk_offset`：`flatc 26.12.11` 的 Java 生成器会为
`chunk: [ubyte]` 参数生成 `chunkOffset`，若 schema 字段也叫 `chunk_offset` 会产生重名并导致
生成 Java 源码无法编译。

## 可复现生成

脚本固定下载官方 Windows 发布包，并校验 ZIP 的 SHA-256：

```text
https://github.com/google/flatbuffers/releases/download/v26.12.11/Windows.flatc.binary.zip
SHA-256: 941472ec6cddf8c08ffca6ad93d7b2894bfa58c57bac658ac3f059ecd148bb2f
```

从仓库根目录运行：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File sector_bourse/protocol/generate.ps1
pwsh -NoProfile -ExecutionPolicy Bypass -File sector_bourse/protocol/generate.ps1 -Check
```

脚本默认把下载和解压缓存放到 `CARGO_TARGET_DIR\wp3-protocol-tools`；未设置
`CARGO_TARGET_DIR` 时放到 `%LOCALAPPDATA%\sector-bourse-tools\wp3-protocol`。也可通过
`-FlatcPath` 或 `FLATC` 指定本机已安装的同一版本 `flatc`。

生成流程依次执行：

1. `flatc` 生成 Rust 与 Java FlatBuffers 类型。
2. `normalize_generated.py` 规范化 Java 生成物。
3. `generate_java_operation_bindings.py` 生成 163 个操作的 Java typed 请求/结果绑定。
4. `generate_wire_bindings.py` 根据 `derive_schema.py` 的可达类型分析生成 102 个 wire
   binding 文件，当前覆盖 865 个可达记录。

`ACCOUNT_SNAPSHOT`（操作 11）在原有账户、持仓、成交和流水字段末尾追加
`daily_history` 日度账本聚合。Java 只校验排序、净额等式和字段完整性，不在 Java 侧重算业务金额。

生成物：

- Rust：`sector_bourse/rust/crates/sxb-protocol/src/generated/sxb_protocol_generated.rs`
- Java：`sector_bourse/protocol/generated/java/sxb/protocol/*.java`

生成物不得手改。修改协议时先改 `sxb_protocol.fbs`，重新运行脚本，再运行 crate 测试。
脚本会把 `flatc` 在 Windows 生成的 CRLF 统一规范为 LF，避免仓库 `.gitattributes` 要求的 LF
与生成检查哈希不一致。

## Java 8/17 编译与运行验证

Maven Central 的 `com.google.flatbuffers:flatbuffers-java` 当前最高发布为 `25.2.10`，没有
`26.12.11` 制品。因此仓库在 `protocol/runtime/java` 内置官方 `v26.12.11` 的 24 个 Java
runtime 源文件，并随附 `protocol/runtime/LICENSE`（Apache License 2.0）。这些源文件与生成
类型一起进入核心 JAR，生产运行不依赖额外安装 FlatBuffers。

验证脚本下载官方 `v26.12.11` 源码包（SHA-256
`7eefcb763e8bb200a92559334f6b508eb1635332a1caab9bc8f5aba94d438db7`），分别编译 Java 8
与 Java 17 字节码并运行协议自检：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File sector_bourse/protocol/verify-java.ps1
```

脚本显式使用 UTF-8 源编码，分别运行 `javac --release 8` 和 `javac --release 17`，断言自检
class major version 为 52 和 61，再用当前 JVM 运行两套 class。当前验证基线为 24 个 runtime
源文件、2,449 个生成源和 1 个协议自检类，release 8/17 各生成 3,708 个 class。

## 生产接线

- Rust `sxb-protocol` 负责握手、小帧、分片、严格校验和协议指纹。
- Rust `sxb-abi` 的 `live_protocol_jni`、`live_protocol_dispatch` 与
  `live_protocol_typed_arms` 执行 163 个操作的二进制分派，保留 operationContext、诊断会话
  句柄、generation/sequence 栅栏、错误契约和旧 ABI fail-closed。
- Java `GeneratedLiveOperationBindingsV1`、`ProtocolWireFrameCodecV1`、
  `LiveProtocolFrameTransportV1`、`LiveRuntimeTypedClientV1` 与
  `LiveRuntimeDomainAdapterV1` 构成生产 typed 客户端。
- ABI122 host market lane 与 ABI137 participant bootstrap 使用
  `SxbParticipantMarketContextViewV1` 及其子表传递完整参与者上下文；规范
  `SXB-PMC-1:` 字符串保留在 typed 表内供 ABI141 派生 tick 链路使用，Java 不再解析其二进制正文。
- ABI123 NPC 终止结算成功回执使用生成式 `SxbTerminationPriceRecordSnapshotV1`、
  `SxbTerminationExecutionPlanSnapshotV1`、`SxbTerminationLiquidityQuoteSnapshotV1`、
  `SxbTerminationExecutionBatchSnapshotV1`、`SxbTerminationSettlementCashflowSnapshotV1`、
  `SxbTerminationExecutionQueueSnapshotV1` 与 `SxbLedgerWireLedgerTransactionWireV1` 传递完整快照；
  `settlement_result_snapshot` 继续保留 Rust 持久化与哈希所需的 opaque 字节。
- ABI124 价格历史读取保留日样本分页，并通过 `include_intraday` 显式切换到逐日细步路径；
  日内样本的 `tick` 是当日路径步号而非外部市场 tick。排他游标 `(before_day_id, before_tick)`
  只限制单页读取量，不限制历史总量；旧请求缺省 `include_intraday=false`。
- ABI148 以单个 handle 栅栏批量投影市场广度、市场筛选/排序、行业聚合/热度排名、公司筛选与
  筛选摘要；Java 只提交 UI 状态和本地化显示名，排序、聚合、收益与语义色由 Rust committed
  状态计算。
- ABI149 以单个 handle 栅栏批量投影工作台账户净资产、冻结资金、风险 tone 与订单上下文计数；
  Java 只做本地化、格式化和布局，缺失投影时失败关闭。
- ABI150 以单个 handle 栅栏批量投影会话交易 Presenter 的持仓成本、有效杠杆、退出计划价格、
  平仓数量、票据现金/保证金容量、预占摘要、显示百分比/成交量与公司行业供给商品；句柄 0 保留
  无状态投影，Java 只做本地化、格式化和布局，缺失投影时失败关闭。
- ABI151 无状态聚合投影 Stage 5 基金身份、NAV 截止调度、综合指数认证来源、货币基金估值与
  商品日终标记/到期结算计划；Java 只转交 Rust 返回的命令计划，不保留基金公式或日终筛选规则。
- ABI152 无状态聚合投影钱包 binary32 规范文本、位模式、HALF_UP 定点换算、观察状态分类与规范
  SHA-256；Java 只保留不可变 DTO 映射，不保留 Float 格式化、舍入或哈希公式。
- ABI153 无状态聚合投影公司历史新闻条目的字段闭合、entryId、稳定排序、重复身份拒绝、按公司
  筛选/夹紧分页与规范 SHA-256；ABI122 host snapshot 与旧 JOURNAL 导入共用同一 Rust 档案核心，
  Java 只保留不可变 DTO、生成类型映射与协议传输。
- ABI154 无状态聚合投影七个市场规范对象的字段校验与 SHA-256、订单预占策略哈希、股票风险
  策略与默认策略哈希、预占派生现金金额和完整 bps 换算；ABI122 host snapshot 直接携带 Rust
  已计算的快照/日状态/冲击哈希，ABI12 预占视图直接携带派生金额，Java 只保留不可变 DTO、
  生成类型映射与协议传输。
- ABI155 无状态聚合收口公司、经济、股权与持久化域契约的字段规范化、范围/闭合校验、稳定排序
  与规范哈希（generation、公司身份/目录/生命周期、经济观察/板块分类/公司投影政策、停产基线与
  默认投影政策）；ABI102/122/138 同步返回 Rust 派生的 complete、marketIds、
  sourceClassificationHashes、definitionHash、stateHash/observationHash 与 eligibility 证据，
  Java 只保留不可变 DTO、生成类型映射、协议传输与窄 host 端口。
- ABI126 的普通计划结果同步携带 `projection_batch`，日开路径直接复用该批次而不再追加一次
  ABI102 投影；ABI138 的公司日观察接收日开阶段已由 Rust 产出的分类批次，仅传完整性与失败
  计数，避免重复分类和整份市场载荷二次上传。
- ABI156 无状态聚合投影运行时、结算与账本契约的校验、顺序、金额算术和规范哈希；Java 只保留
  不可变 DTO、生成类型映射、协议传输和宿主窄端口，不保留第二套公式或验证状态机。
- ABI157 无状态规范化宿主合并设置 JSON，由 Rust 严格解析重复键、转义、嵌套深度与数值格式，
  输出 typed 玩家设置树、campaign-start 严格校验结果和钱包扩展开关；Java 仅映射生成 DTO 并
  向 ABI129/ABI130 传递，不再保留手写 JSON 解析或字段提取规则。
- ABI158 handle 操作以 `dataset_action` 区分 `ENQUEUE`、`FLUSH`、`DISCARD`：日推进只把
  committed market owner 的只读快照引用放入当前 handle 的内存队列，不访问磁盘；
  `afterGameSave` 成功后同步 `FLUSH`，校验同 generation/day/tick 幂等文件、维护 manifest 并
  原子写出 `market-dataset-v1` 与 `company-disruption-observation-v1` 到 Java 传入的 common 根；
  保存失败或退出未保存时不落盘，关闭采集开关或关闭 handle 时丢弃尚未保存的队列。Java 只解析
  common 路径、检查开关与 authority/session 身份并转发调用，不序列化 JSON 或写文件。
- 旧 `LiveRuntimeClientV1`、`LiveRuntimeReadSchemaV1`、`LiveRuntimeJsonWriteV1`、
  `LiveRuntimeEnvelopeV1`、`LiveOperationProtocolV1`、`LiveOperationTransportV1` 与
  `LiveRuntimeNativeTransportV1` 已删除；生产源码不再引用手写 live JSON codec/parser。
- 测试、影子探针和历史兼容导入仍可使用受控 JSON，但不在生产 live 调用链上，不构成双生产
  回退。

## 跨语言 golden vector

- 握手：`golden/handshake_v1.hex`
- 只读行情：`golden/read_only_market_quote_v1.hex`
- 钱包 binary32：`golden/wallet_float_java17_v1.tsv`（12,000 条真实 Java 17 位模式冻结差分）

Rust 测试校验本端编码与上述 hex 逐字节一致，并从同一输入严格解码；Java 自检同样对 golden
执行编码比对和解码字段校验。两端任一编码布局或固定字段变化都会使定向测试失败。

## 当前验证基线

- `flatc 26.12.11`；102 个 wire binding 文件、865 个可达记录、163 个操作绑定。
- 协议指纹：`08f45033da623d1f1f0ca0c6e45bcb3d4be38a96bfdf8b2e8879c6b2910a10fd`。
- Java release 8/17 自检通过；Rust 协议、ABI、应用、领域、仿真与属性测试通过。
- 离线 JVM/JNI 探针覆盖分配、GC、P50/P95/P99 与 handle 生命周期；结果不代表 Starsector
  游戏实机帧时、宿主回调时序或真实 Campaign 存档路径。
