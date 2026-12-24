//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-protocol/src/error.rs
//! Crate：sxb-protocol
//!
//! 职责：
//!   为握手、wire 帧、只读行情模型、FlatBuffers 严格结构检查、分片与重组提供无歧义的
//!   fail-closed 错误，并细分长度前缀流帧的截断、超限、空帧与尾随字节失败。
//!
//! 边界与不变量：
//!   错误类型只承载静态上下文和已校验的数值，不吞掉协议不匹配；调用方不得在捕获错误后继续按
//!   半解码结果解释消息。
//!
//! 已知风险：
//!   FlatBuffers 运行时校验错误直接保留其结构化原因；生产接入时需决定是否映射为稳定诊断码。
//!
//! 最近修改：2026-12-20 17:40:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use flatbuffers::InvalidFlatbuffer;
use std::error::Error;
use std::fmt::{Display, Formatter};

/// 协议 spike 的 fail-closed 错误。
#[allow(missing_docs)] // 变体字段名均为协议上下文中的自描述标识。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum ProtocolError {
    /// 输入短于完整 wire 帧头。
    FrameTooShort { minimum: usize, actual: usize },
    /// 外层帧头 magic 不是 `SXBP`。
    InvalidFrameMagic,
    /// wire 帧头 ABI 版本不受支持。
    UnsupportedAbi { expected: u32, actual: u32 },
    /// wire 帧头 schema 版本不受支持。
    UnsupportedSchema { expected: u16, actual: u16 },
    /// 外层帧头携带未知消息类型。
    UnknownFrameKind(u16),
    /// 外层帧头消息类型与调用的解码接口不匹配。
    FrameKindMismatch { expected: u16, actual: u16 },
    /// 外层帧头 flags 非零。
    NonZeroFrameFlags(u16),
    /// 帧头声明长度与实际输入不一致。
    FrameLengthMismatch { declared: usize, actual: usize },
    /// 单帧声明长度超过该消息族边界。
    FrameTooLarge { maximum: usize, actual: usize },
    /// 字节流长度前缀不足 4 字节。
    IncompleteStreamLengthPrefix { actual: usize },
    /// 字节流帧声明长度为 0，缺少协议 envelope。
    EmptyStreamFrame,
    /// 字节流帧声明长度超过调用方显式设置的传输上限。
    StreamFrameTooLarge { declared: usize, maximum: usize },
    /// 字节流在声明帧载荷收齐前结束。
    TruncatedStreamFrame { declared: usize, received: usize },
    /// 单帧流解码输入在声明长度之后仍包含尾随字节。
    TrailingStreamBytes { expected: usize, actual: usize },
    /// 增量流解码器已因较早的错误进入不可继续状态。
    StreamDecoderPoisoned,
    /// FlatBuffers payload 缺少或携带错误 file identifier。
    InvalidFileIdentifier,
    /// FlatBuffers 运行时不接受该结构。
    InvalidFlatBuffer(InvalidFlatbuffer),
    /// FlatBuffers payload 可解析但字节不是当前 schema 的唯一规范编码。
    NonCanonicalFlatBufferEncoding,
    /// 枚举转换或长度计算溢出。
    LengthOverflow,
    /// 格式化后的结构范围不在输入缓冲区内。
    MalformedBufferLayout(&'static str),
    /// 已知表的 vtable 槽位少于当前 schema。
    MissingTableFields {
        table: &'static str,
        expected: usize,
        actual: usize,
    },
    /// 已知表的 vtable 多出当前 schema 未定义字段。
    UnknownTableFields {
        table: &'static str,
        expected: usize,
        actual: usize,
    },
    /// 当前 schema 的必需字段缺失。
    MissingRequiredField {
        table: &'static str,
        field: &'static str,
    },
    /// union 判别值为 0，缺少消息体。
    MissingUnionBody,
    /// union 判别值超出当前 schema。
    UnknownUnionType(u8),
    /// union 消息体与外层帧 kind 不一致。
    EnvelopeBodyMismatch { expected: &'static str, actual: u8 },
    /// 缓冲区中存在不属于任何已知对象或填充的非零字节。
    UnexpectedNonZeroByte { offset: usize },
    /// 握手 ABI 与当前构建不一致。
    HandshakeAbiMismatch { expected: u32, actual: u32 },
    /// 握手 core version 与当前构建不一致。
    HandshakeCoreVersionMismatch { expected: u32, actual: u32 },
    /// 握手 build ID 与当前构建不一致。
    HandshakeBuildIdMismatch,
    /// 握手 schema 版本与当前构建不一致。
    HandshakeSchemaMismatch { expected: u16, actual: u16 },
    /// 握手声明的最小/最大 schema 范围与当前构建不一致。
    HandshakeSchemaRangeMismatch {
        expected_min: u16,
        actual_min: u16,
        expected_max: u16,
        actual_max: u16,
    },
    /// 握手协议指纹长度不是 32 字节。
    HandshakeFingerprintLength { actual: usize },
    /// 握手协议指纹与当前 schema 摘要不一致。
    HandshakeFingerprintMismatch,
    /// 小帧 flags 非零。
    SmallFrameFlagsNotZero { actual: u16 },
    /// 小帧 payload 超过单帧边界。
    SmallFramePayloadTooLarge { actual: usize, maximum: usize },
    /// 小帧内部 schema 版本与当前构建不一致。
    SmallFrameSchemaMismatch { expected: u32, actual: u32 },
    /// 小帧方向与请求/响应 body 不一致或同时存在多个 body。
    SmallFrameBodyDirectionMismatch,
    /// 小帧外层操作码与内部 envelope 操作码不一致。
    SmallFrameOperationMismatch,
    /// 未知 LiveOperation 枚举值。
    UnknownLiveOperation(u16),
    /// 未知 FrameDirection 枚举值。
    UnknownFrameDirection(u8),
    /// 只读行情模型的 instrument ID 为空或超过边界。
    InvalidInstrumentIdLength {
        actual: usize,
        minimum: usize,
        maximum: usize,
    },
    /// 只读行情模型的 state generation 为 0。
    InvalidQuoteStateGeneration,
    /// 只读行情模型的价格字段不为正数。
    NonPositiveQuotePrice { field: &'static str, actual: i64 },
    /// 只读行情模型的最优买价高于最优卖价。
    CrossedMarketQuote { best_bid: i64, best_ask: i64 },
    /// 分片 transfer ID 为空或超过边界。
    InvalidTransferIdLength {
        actual: usize,
        minimum: usize,
        maximum: usize,
    },
    /// 分片整包摘要长度不是 32 字节。
    InvalidDigestLength { expected: usize, actual: usize },
    /// 分片数量为 0，或空载荷被拆成多个分片。
    InvalidChunkCount { actual: u32, total_bytes: u64 },
    /// 分片下标不在 `chunk_count` 范围内。
    ChunkIndexOutOfRange { index: u32, count: u32 },
    /// 分片字节范围超过声明的 `total_bytes`。
    ChunkRangeOutOfRange {
        offset: u64,
        length: u64,
        total_bytes: u64,
    },
    /// 分片请求的 chunk 大小非法。
    InvalidChunkSize { actual: usize, maximum: usize },
    /// 分片或重组值超过调用方设置的资源边界。
    LimitExceeded {
        limit: &'static str,
        actual: u64,
        maximum: u64,
    },
    /// 同一 transfer ID 的分片元数据不一致。
    FragmentMetadataMismatch(&'static str),
    /// 同一分片下标重复到达。
    DuplicateChunk { index: u32 },
    /// 完整分片集合的偏移不连续或发生重叠。
    ChunkLayoutInvalid {
        expected_offset: u64,
        actual_offset: u64,
    },
    /// 分片全部收齐后的总字节数与声明不一致。
    ChunkCoverageMismatch {
        expected_total: u64,
        actual_total: u64,
    },
    /// 重组完成但整包 SHA-256 不匹配。
    DigestMismatch,
    /// 分片序列为空。
    EmptyFragmentSequence,
    /// 分片尚未收齐。
    MissingChunks { received: u32, expected: u32 },
    /// 完成后的重组器再次收到分片。
    TransferAlreadyComplete,
}

impl Display for ProtocolError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::FrameTooShort { minimum, actual } => {
                write!(formatter, "frame is shorter than {minimum} bytes: {actual}")
            }
            Self::InvalidFrameMagic => formatter.write_str("invalid frame magic"),
            Self::UnsupportedAbi { expected, actual } => {
                write!(formatter, "unsupported ABI {actual}, expected {expected}")
            }
            Self::UnsupportedSchema { expected, actual } => {
                write!(formatter, "unsupported schema {actual}, expected {expected}")
            }
            Self::UnknownFrameKind(kind) => write!(formatter, "unknown frame kind {kind}"),
            Self::FrameKindMismatch { expected, actual } => {
                write!(formatter, "frame kind {actual} does not match expected {expected}")
            }
            Self::NonZeroFrameFlags(flags) => {
                write!(formatter, "frame flags must be zero, got {flags:#x}")
            }
            Self::FrameLengthMismatch { declared, actual } => write!(
                formatter,
                "frame payload length mismatch: declared {declared}, actual {actual}"
            ),
            Self::FrameTooLarge { maximum, actual } => {
                write!(formatter, "frame payload exceeds {maximum} bytes: {actual}")
            }
            Self::IncompleteStreamLengthPrefix { actual } => {
                write!(
                    formatter,
                    "incomplete stream length prefix: {actual} of 4 bytes"
                )
            }
            Self::EmptyStreamFrame => {
                formatter.write_str("stream frame length must be non-zero")
            }
            Self::StreamFrameTooLarge { declared, maximum } => write!(
                formatter,
                "stream frame length exceeds transport maximum {maximum}: {declared}"
            ),
            Self::TruncatedStreamFrame { declared, received } => write!(
                formatter,
                "truncated stream frame: declared {declared}, received {received}"
            ),
            Self::TrailingStreamBytes { expected, actual } => write!(
                formatter,
                "trailing bytes after stream frame: expected {expected}, actual {actual}"
            ),
            Self::StreamDecoderPoisoned => {
                formatter.write_str("stream decoder is poisoned after an earlier error")
            }
            Self::InvalidFileIdentifier => formatter.write_str("invalid FlatBuffers identifier"),
            Self::InvalidFlatBuffer(error) => write!(formatter, "invalid FlatBuffer: {error}"),
            Self::NonCanonicalFlatBufferEncoding => {
                formatter.write_str("FlatBuffer payload is not canonically encoded")
            }
            Self::LengthOverflow => formatter.write_str("protocol length overflow"),
            Self::MalformedBufferLayout(detail) => {
                write!(formatter, "malformed FlatBuffer layout: {detail}")
            }
            Self::MissingTableFields {
                table,
                expected,
                actual,
            } => write!(
                formatter,
                "{table} vtable has too few fields: expected {expected}, actual {actual}"
            ),
            Self::UnknownTableFields {
                table,
                expected,
                actual,
            } => write!(
                formatter,
                "{table} vtable has unknown fields: expected {expected}, actual {actual}"
            ),
            Self::MissingRequiredField { table, field } => {
                write!(formatter, "{table} is missing required field {field}")
            }
            Self::MissingUnionBody => formatter.write_str("envelope union body is missing"),
            Self::UnknownUnionType(kind) => write!(formatter, "unknown union type {kind}"),
            Self::EnvelopeBodyMismatch { expected, actual } => write!(
                formatter,
                "envelope body type {actual} does not match {expected}"
            ),
            Self::UnexpectedNonZeroByte { offset } => {
                write!(formatter, "unreferenced non-zero byte at offset {offset}")
            }
            Self::HandshakeAbiMismatch { expected, actual } => write!(
                formatter,
                "handshake ABI mismatch: expected {expected}, actual {actual}"
            ),
            Self::HandshakeCoreVersionMismatch { expected, actual } => write!(
                formatter,
                "handshake core version mismatch: expected {expected}, actual {actual}"
            ),
            Self::HandshakeBuildIdMismatch => formatter.write_str("handshake build ID mismatch"),
            Self::HandshakeSchemaMismatch { expected, actual } => write!(
                formatter,
                "handshake schema mismatch: expected {expected}, actual {actual}"
            ),
            Self::HandshakeSchemaRangeMismatch {
                expected_min,
                actual_min,
                expected_max,
                actual_max,
            } => write!(
                formatter,
                "handshake schema range mismatch: expected {expected_min}..={expected_max}, actual {actual_min}..={actual_max}"
            ),
            Self::HandshakeFingerprintLength { actual } => {
                write!(formatter, "handshake fingerprint length must be 32, got {actual}")
            }
            Self::HandshakeFingerprintMismatch => {
                formatter.write_str("handshake protocol fingerprint mismatch")
            }
            Self::SmallFrameFlagsNotZero { actual } => {
                write!(formatter, "small-frame flags must be zero, got {actual:#x}")
            }
            Self::SmallFramePayloadTooLarge { actual, maximum } => write!(
                formatter,
                "small-frame payload exceeds {maximum} bytes: {actual}"
            ),
            Self::SmallFrameSchemaMismatch { expected, actual } => write!(
                formatter,
                "small-frame schema mismatch: expected {expected}, actual {actual}"
            ),
            Self::SmallFrameBodyDirectionMismatch => {
                formatter.write_str("small-frame body does not match its declared direction")
            }
            Self::SmallFrameOperationMismatch => {
                formatter.write_str("small-frame operation does not match its body envelope")
            }
            Self::UnknownLiveOperation(operation) => {
                write!(formatter, "unknown live operation {operation}")
            }
            Self::UnknownFrameDirection(direction) => {
                write!(formatter, "unknown frame direction {direction}")
            }
            Self::InvalidInstrumentIdLength {
                actual,
                minimum,
                maximum,
            } => write!(
                formatter,
                "instrument ID length {actual} outside {minimum}..={maximum}"
            ),
            Self::InvalidQuoteStateGeneration => {
                formatter.write_str("read-only market quote state generation must be non-zero")
            }
            Self::NonPositiveQuotePrice { field, actual } => {
                write!(formatter, "quote price field {field} must be positive, got {actual}")
            }
            Self::CrossedMarketQuote { best_bid, best_ask } => write!(
                formatter,
                "crossed market quote: best bid {best_bid} exceeds best ask {best_ask}"
            ),
            Self::InvalidTransferIdLength {
                actual,
                minimum,
                maximum,
            } => write!(
                formatter,
                "transfer ID length {actual} outside {minimum}..={maximum}"
            ),
            Self::InvalidDigestLength { expected, actual } => {
                write!(formatter, "digest length must be {expected}, got {actual}")
            }
            Self::InvalidChunkCount { actual, total_bytes } => write!(
                formatter,
                "invalid chunk count {actual} for total_bytes {total_bytes}"
            ),
            Self::ChunkIndexOutOfRange { index, count } => {
                write!(formatter, "chunk index {index} outside {count} chunks")
            }
            Self::ChunkRangeOutOfRange {
                offset,
                length,
                total_bytes,
            } => write!(
                formatter,
                "chunk range {offset}+{length} exceeds total_bytes {total_bytes}"
            ),
            Self::InvalidChunkSize { actual, maximum } => {
                write!(formatter, "chunk size {actual} outside 1..={maximum}")
            }
            Self::LimitExceeded {
                limit,
                actual,
                maximum,
            } => write!(formatter, "{limit} exceeds limit {maximum}: {actual}"),
            Self::FragmentMetadataMismatch(field) => {
                write!(formatter, "fragment metadata mismatch: {field}")
            }
            Self::DuplicateChunk { index } => {
                write!(formatter, "duplicate fragment chunk {index}")
            }
            Self::ChunkLayoutInvalid {
                expected_offset,
                actual_offset,
            } => write!(
                formatter,
                "fragment layout mismatch: expected offset {expected_offset}, actual {actual_offset}"
            ),
            Self::ChunkCoverageMismatch {
                expected_total,
                actual_total,
            } => write!(
                formatter,
                "fragment coverage mismatch: expected {expected_total}, actual {actual_total}"
            ),
            Self::DigestMismatch => formatter.write_str("reassembled payload SHA-256 mismatch"),
            Self::EmptyFragmentSequence => formatter.write_str("fragment sequence is empty"),
            Self::MissingChunks { received, expected } => {
                write!(formatter, "missing fragments: received {received} of {expected}")
            }
            Self::TransferAlreadyComplete => formatter.write_str("fragment transfer is complete"),
        }
    }
}

impl Error for ProtocolError {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::InvalidFlatBuffer(error) => Some(error),
            _ => None,
        }
    }
}
