# WP3 协议最小 spike

本目录是 WP3 生成式协议的独立竖切片，不接入生产 ABI、JNI 或存档路径。

## 唯一 schema

- 唯一源文件：[`sxb_protocol.fbs`](sxb_protocol.fbs)
- 采用的生成器：官方 FlatBuffers `flatc 26.12.11`
- Root：`sxb.protocol.ProtocolEnvelope`
- File identifier：`SXPB`
- 消息族：`HandshakeV1`、`SmallFrameV1`、`PayloadFragmentV1`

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

大载荷分片显式携带 `total_bytes`、`payload_offset`、`chunk_index`、`chunk_count` 和整包
SHA-256。重组器要求元数据一致、下标不重复、区间连续且无重叠，并在完整后校验整包摘要。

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

生成物：

- Rust：`sector_bourse/rust/crates/sxb-protocol/src/generated/sxb_protocol_generated.rs`
- Java：`sector_bourse/protocol/generated/java/sxb/protocol/*.java`

生成物不得手改。修改协议时先改 `sxb_protocol.fbs`，重新运行脚本，再运行 crate 测试。

## Java 8/17 编译验证

Maven Central 的 `com.google.flatbuffers:flatbuffers-java` 当前最高发布为 `25.2.10`，没有
`26.12.11` 制品。因此验证脚本下载官方 `v26.12.11` 源码包（SHA-256
`7eefcb763e8bb200a92559334f6b508eb1635332a1caab9bc8f5aba94d438db7`），把其中 24 个
Java runtime 源文件与 11 个生成类一起编译：

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File sector_bourse/protocol/verify-java.ps1
```

脚本分别运行 `javac --release 8` 和 `javac --release 17`；本机 JDK 17.0.2 实测两者均成功，
各产出 61 个 class。它只证明生成 Java 源码可编译，不冒充 JNI 或运行期互操作验证。

## 本次环境证据

- 初始 PATH 中没有 `flatc` 或 `protoc`。
- 本机已有 `protoc 35.1`（`grpc.tools 2.84.0`）与 `protoc 3.19.1`（MATLAB R2022b），但优先
  选择 FlatBuffers。
- 从官方 release 下载并运行 `flatc 26.12.11` 成功；生成命令和版本检查由 `generate.ps1`
  固化。
