//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-protocol/src/codec.rs
//! Crate：sxb-protocol
//!
//! 职责：
//!   使用 flatc 生成的 FlatBuffers 类型编码固定握手、小帧、只读行情模型和分片消息，并以固定
//!   wire 帧头、schema 指纹、精确 vtable 槽位数及字节归属检查执行 fail-closed 解码；同时提供
//!   拥有所有权的 envelope 枚举与通用分派。
//!
//! 边界与不变量：
//!   FlatBuffers 本身会忽略额外 vtable 槽位，因此不能只依赖默认 verifier；每次解码必须同时通过
//!   运行时 verifier、当前 schema 槽位检查、必需字段检查和未归属非零字节检查。
//!
//! 已知风险：
//!   当前仅服务独立 spike；未知字段策略采用严格拒绝而非向前兼容，生产 schema 演进必须显式升级
//!   schema 版本与协议指纹。
//!
//! 最近修改：2026-12-20 17:40:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::generated::sxb::protocol::{
    finish_protocol_envelope_buffer, root_as_protocol_envelope_with_opts, HandshakeV1,
    HandshakeV1Args, MessageBody, PayloadFragmentV1, PayloadFragmentV1Args, ProtocolEnvelope,
    ProtocolEnvelopeArgs, ReadOnlyMarketQuoteV1, ReadOnlyMarketQuoteV1Args, SmallFrameV1,
    SmallFrameV1Args,
};
use crate::{
    protocol_fingerprint, MessageKind, ProtocolError, ABI_VERSION, BUILD_ID, CORE_VERSION,
    FILE_IDENTIFIER, MAX_FRAGMENT_CHUNK_BYTES, MAX_INSTRUMENT_ID_BYTES,
    MAX_SMALL_FRAME_PAYLOAD_BYTES, MAX_SUPPORTED_SCHEMA_VERSION, MAX_TRANSFER_ID_BYTES,
    MIN_SUPPORTED_SCHEMA_VERSION, SCHEMA_VERSION,
};
use flatbuffers::{FlatBufferBuilder, Table, VerifierOptions};
use std::ops::Range;
use std::panic::{catch_unwind, AssertUnwindSafe};

pub(crate) const FRAME_HEADER_BYTES: usize = 16;
const FRAME_MAGIC: &[u8; 4] = b"SXBP";
const MAX_HANDSHAKE_ENCODED_BYTES: usize = 1024;
const MAX_SMALL_FRAME_ENCODED_BYTES: usize = MAX_SMALL_FRAME_PAYLOAD_BYTES + 1024;
const MAX_FRAGMENT_ENCODED_BYTES: usize = MAX_FRAGMENT_CHUNK_BYTES + MAX_TRANSFER_ID_BYTES + 1024;
const MAX_READ_ONLY_MARKET_QUOTE_ENCODED_BYTES: usize = 1024;

/// 固定握手消息。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Handshake {
    /// 协议 ABI 版本。
    pub abi_version: u32,
    /// Rust core 版本。
    pub core_version: u32,
    /// 当前构建标识。
    pub build_id: String,
    /// 当前 schema 版本。
    pub schema_version: u16,
    /// 支持的最小 schema 版本。
    pub min_supported_schema_version: u16,
    /// 支持的最大 schema 版本。
    pub max_supported_schema_version: u16,
    /// 当前 `.fbs` 源字节的 SHA-256 协议指纹。
    pub protocol_fingerprint: [u8; 32],
}

impl Handshake {
    /// 构造当前构建唯一有效的固定握手。
    #[must_use]
    pub fn fixed() -> Self {
        Self {
            abi_version: ABI_VERSION,
            core_version: CORE_VERSION,
            build_id: BUILD_ID.to_owned(),
            schema_version: SCHEMA_VERSION,
            min_supported_schema_version: MIN_SUPPORTED_SCHEMA_VERSION,
            max_supported_schema_version: MAX_SUPPORTED_SCHEMA_VERSION,
            protocol_fingerprint: protocol_fingerprint(),
        }
    }
}

/// 普通二进制小帧。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SmallFrame {
    /// 单调消息 ID。
    pub message_id: u64,
    /// 对端关联 ID。
    pub correlation_id: u64,
    /// 上层命令或读模型种类。
    pub kind: u16,
    /// 保留 flags；当前必须为 0。
    pub flags: u16,
    /// 小帧载荷，不得超过 `MAX_SMALL_FRAME_PAYLOAD_BYTES`。
    pub payload: Vec<u8>,
}

/// 具名只读行情模型，供跨语言协议切片验证结构化模型编解码。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ReadOnlyMarketQuote {
    /// 金融工具稳定 ID。
    pub instrument_id: String,
    /// 行情所属游戏日。
    pub game_day: u32,
    /// 生成该行情时的权威状态代次。
    pub state_generation: u64,
    /// 最优买价，单位为 minor units。
    pub best_bid_minor_units: i64,
    /// 最优卖价，单位为 minor units。
    pub best_ask_minor_units: i64,
    /// 最近成交价，单位为 minor units。
    pub last_price_minor_units: i64,
    /// 模型规范内容的 32 字节摘要。
    pub quote_hash: [u8; 32],
}

/// 显式大载荷分片。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PayloadFragment {
    /// 一次传输的稳定 ID。
    pub transfer_id: String,
    /// 整包总字节数。
    pub total_bytes: u64,
    /// 当前 chunk 在整包中的起始偏移。
    pub payload_offset: u64,
    /// 当前 chunk 下标。
    pub chunk_index: u32,
    /// 总 chunk 数。
    pub chunk_count: u32,
    /// 整包 SHA-256。
    pub payload_sha256: [u8; 32],
    /// 当前 chunk 字节。
    pub chunk: Vec<u8>,
}

/// 已完成严格校验并拥有所有权的单一协议 envelope。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Envelope {
    /// 固定握手消息。
    Handshake(Handshake),
    /// 普通二进制小帧。
    SmallFrame(SmallFrame),
    /// 显式大载荷分片。
    PayloadFragment(PayloadFragment),
    /// 只读行情模型。
    ReadOnlyMarketQuote(ReadOnlyMarketQuote),
}

impl Envelope {
    /// 返回该 envelope 对应的外层 `MessageKind`。
    #[must_use]
    pub const fn kind(&self) -> MessageKind {
        match self {
            Self::Handshake(_) => MessageKind::Handshake,
            Self::SmallFrame(_) => MessageKind::SmallFrame,
            Self::PayloadFragment(_) => MessageKind::PayloadFragment,
            Self::ReadOnlyMarketQuote(_) => MessageKind::ReadOnlyMarketQuote,
        }
    }
}

impl From<Handshake> for Envelope {
    fn from(value: Handshake) -> Self {
        Self::Handshake(value)
    }
}

impl From<SmallFrame> for Envelope {
    fn from(value: SmallFrame) -> Self {
        Self::SmallFrame(value)
    }
}

impl From<PayloadFragment> for Envelope {
    fn from(value: PayloadFragment) -> Self {
        Self::PayloadFragment(value)
    }
}

impl From<ReadOnlyMarketQuote> for Envelope {
    fn from(value: ReadOnlyMarketQuote) -> Self {
        Self::ReadOnlyMarketQuote(value)
    }
}

/// 校验握手是否精确匹配当前构建。
pub fn validate_handshake(handshake: &Handshake) -> Result<(), ProtocolError> {
    if handshake.abi_version != ABI_VERSION {
        return Err(ProtocolError::HandshakeAbiMismatch {
            expected: ABI_VERSION,
            actual: handshake.abi_version,
        });
    }
    if handshake.core_version != CORE_VERSION {
        return Err(ProtocolError::HandshakeCoreVersionMismatch {
            expected: CORE_VERSION,
            actual: handshake.core_version,
        });
    }
    if handshake.build_id != BUILD_ID {
        return Err(ProtocolError::HandshakeBuildIdMismatch);
    }
    if handshake.schema_version != SCHEMA_VERSION {
        return Err(ProtocolError::HandshakeSchemaMismatch {
            expected: SCHEMA_VERSION,
            actual: handshake.schema_version,
        });
    }
    if handshake.min_supported_schema_version != MIN_SUPPORTED_SCHEMA_VERSION
        || handshake.max_supported_schema_version != MAX_SUPPORTED_SCHEMA_VERSION
    {
        return Err(ProtocolError::HandshakeSchemaRangeMismatch {
            expected_min: MIN_SUPPORTED_SCHEMA_VERSION,
            actual_min: handshake.min_supported_schema_version,
            expected_max: MAX_SUPPORTED_SCHEMA_VERSION,
            actual_max: handshake.max_supported_schema_version,
        });
    }
    if handshake.protocol_fingerprint != protocol_fingerprint() {
        return Err(ProtocolError::HandshakeFingerprintMismatch);
    }
    Ok(())
}

/// 校验小帧字段边界。
pub fn validate_small_frame(frame: &SmallFrame) -> Result<(), ProtocolError> {
    if frame.flags != 0 {
        return Err(ProtocolError::SmallFrameFlagsNotZero {
            actual: frame.flags,
        });
    }
    if frame.payload.len() > MAX_SMALL_FRAME_PAYLOAD_BYTES {
        return Err(ProtocolError::SmallFramePayloadTooLarge {
            actual: frame.payload.len(),
            maximum: MAX_SMALL_FRAME_PAYLOAD_BYTES,
        });
    }
    Ok(())
}

/// 校验只读行情模型的字段边界与价差顺序。
pub fn validate_read_only_market_quote(quote: &ReadOnlyMarketQuote) -> Result<(), ProtocolError> {
    let instrument_id_bytes = quote.instrument_id.len();
    if instrument_id_bytes == 0 || instrument_id_bytes > MAX_INSTRUMENT_ID_BYTES {
        return Err(ProtocolError::InvalidInstrumentIdLength {
            actual: instrument_id_bytes,
            minimum: 1,
            maximum: MAX_INSTRUMENT_ID_BYTES,
        });
    }
    if quote.state_generation == 0 {
        return Err(ProtocolError::InvalidQuoteStateGeneration);
    }
    if quote.best_bid_minor_units <= 0 {
        return Err(ProtocolError::NonPositiveQuotePrice {
            field: "best_bid_minor_units",
            actual: quote.best_bid_minor_units,
        });
    }
    if quote.best_ask_minor_units <= 0 {
        return Err(ProtocolError::NonPositiveQuotePrice {
            field: "best_ask_minor_units",
            actual: quote.best_ask_minor_units,
        });
    }
    if quote.last_price_minor_units <= 0 {
        return Err(ProtocolError::NonPositiveQuotePrice {
            field: "last_price_minor_units",
            actual: quote.last_price_minor_units,
        });
    }
    if quote.best_bid_minor_units > quote.best_ask_minor_units {
        return Err(ProtocolError::CrossedMarketQuote {
            best_bid: quote.best_bid_minor_units,
            best_ask: quote.best_ask_minor_units,
        });
    }
    Ok(())
}

/// 校验单个分片的 schema 语义与单帧边界。
pub fn validate_payload_fragment(fragment: &PayloadFragment) -> Result<(), ProtocolError> {
    validate_payload_fields(
        &fragment.transfer_id,
        fragment.total_bytes,
        fragment.payload_offset,
        fragment.chunk_index,
        fragment.chunk_count,
        &fragment.payload_sha256,
        &fragment.chunk,
    )
}

pub(crate) fn validate_payload_fields(
    transfer_id: &str,
    total_bytes: u64,
    payload_offset: u64,
    chunk_index: u32,
    chunk_count: u32,
    payload_sha256: &[u8],
    chunk: &[u8],
) -> Result<(), ProtocolError> {
    let transfer_id_bytes = transfer_id.len();
    if transfer_id_bytes == 0 || transfer_id_bytes > MAX_TRANSFER_ID_BYTES {
        return Err(ProtocolError::InvalidTransferIdLength {
            actual: transfer_id_bytes,
            minimum: 1,
            maximum: MAX_TRANSFER_ID_BYTES,
        });
    }
    if payload_sha256.len() != 32 {
        return Err(ProtocolError::InvalidDigestLength {
            expected: 32,
            actual: payload_sha256.len(),
        });
    }
    if chunk_count == 0 || (total_bytes == 0 && chunk_count != 1) {
        return Err(ProtocolError::InvalidChunkCount {
            actual: chunk_count,
            total_bytes,
        });
    }
    if chunk_index >= chunk_count {
        return Err(ProtocolError::ChunkIndexOutOfRange {
            index: chunk_index,
            count: chunk_count,
        });
    }
    if chunk.len() > MAX_FRAGMENT_CHUNK_BYTES {
        return Err(ProtocolError::InvalidChunkSize {
            actual: chunk.len(),
            maximum: MAX_FRAGMENT_CHUNK_BYTES,
        });
    }
    let chunk_length = u64::try_from(chunk.len()).map_err(|_| ProtocolError::LengthOverflow)?;
    let chunk_end = payload_offset
        .checked_add(chunk_length)
        .ok_or(ProtocolError::LengthOverflow)?;
    if chunk_end > total_bytes {
        return Err(ProtocolError::ChunkRangeOutOfRange {
            offset: payload_offset,
            length: chunk_length,
            total_bytes,
        });
    }
    Ok(())
}

/// 按外层帧类型编码一个拥有所有权的协议 envelope，返回完整 SXBP wire 帧。
pub fn encode_envelope(envelope: &Envelope) -> Result<Vec<u8>, ProtocolError> {
    let mut output = Vec::new();
    write_envelope_frame(envelope, &mut output)?;
    Ok(output)
}

/// 把完整 SXBP wire 帧追加到调用方缓冲；成功时保留原内容并追加单帧，失败时不追加。
pub(crate) fn write_envelope_frame(
    envelope: &Envelope,
    output: &mut Vec<u8>,
) -> Result<(), ProtocolError> {
    match envelope {
        Envelope::Handshake(value) => write_handshake_frame(value, output),
        Envelope::SmallFrame(value) => write_small_frame(value, output),
        Envelope::PayloadFragment(value) => write_payload_fragment_frame(value, output),
        Envelope::ReadOnlyMarketQuote(value) => write_read_only_market_quote_frame(value, output),
    }
}

/// 编码固定握手并添加外层 wire 帧头。
pub fn encode_handshake(handshake: &Handshake) -> Result<Vec<u8>, ProtocolError> {
    let mut output = Vec::new();
    write_handshake_frame(handshake, &mut output)?;
    Ok(output)
}

fn write_handshake_frame(handshake: &Handshake, output: &mut Vec<u8>) -> Result<(), ProtocolError> {
    validate_handshake(handshake)?;

    let mut builder = FlatBufferBuilder::with_capacity(256);
    let build_id = builder.create_string(&handshake.build_id);
    let fingerprint = builder.create_vector(&handshake.protocol_fingerprint);
    let body = HandshakeV1::create(
        &mut builder,
        &HandshakeV1Args {
            abi_version: handshake.abi_version,
            core_version: handshake.core_version,
            build_id: Some(build_id),
            schema_version: handshake.schema_version,
            min_supported_schema_version: handshake.min_supported_schema_version,
            max_supported_schema_version: handshake.max_supported_schema_version,
            protocol_fingerprint: Some(fingerprint),
        },
    );
    let envelope = ProtocolEnvelope::create(
        &mut builder,
        &ProtocolEnvelopeArgs {
            body_type: MessageBody::HandshakeV1,
            body: Some(body.as_union_value()),
        },
    );
    finish_protocol_envelope_buffer(&mut builder, envelope);
    append_wire_frame(MessageKind::Handshake, builder.finished_data(), output)
}

/// 按外层帧的 `MessageKind` 严格解码一个拥有所有权的协议 envelope。
pub fn decode_envelope(bytes: &[u8]) -> Result<Envelope, ProtocolError> {
    let (kind, payload) = parse_wire_frame_any(bytes)?;
    match kind.0 {
        value if value == MessageKind::Handshake.0 => {
            decode_handshake_payload(payload).map(Envelope::Handshake)
        }
        value if value == MessageKind::SmallFrame.0 => {
            decode_small_frame_payload(payload).map(Envelope::SmallFrame)
        }
        value if value == MessageKind::PayloadFragment.0 => {
            decode_payload_fragment_payload(payload).map(Envelope::PayloadFragment)
        }
        value if value == MessageKind::ReadOnlyMarketQuote.0 => {
            decode_read_only_market_quote_payload(payload).map(Envelope::ReadOnlyMarketQuote)
        }
        _ => Err(ProtocolError::UnknownFrameKind(kind.0)),
    }
}

/// 解码固定握手并校验 ABI、版本、build ID 与协议指纹。
pub fn decode_handshake(bytes: &[u8]) -> Result<Handshake, ProtocolError> {
    let payload = parse_wire_frame(bytes, MessageKind::Handshake, MAX_HANDSHAKE_ENCODED_BYTES)?;
    decode_handshake_payload(payload)
}

fn decode_handshake_payload(payload: &[u8]) -> Result<Handshake, ProtocolError> {
    guard_flatbuffer_decode("handshake decoder dropped malformed input", || {
        decode_handshake_payload_inner(payload)
    })
}

fn decode_handshake_payload_inner(payload: &[u8]) -> Result<Handshake, ProtocolError> {
    let envelope = verified_envelope(payload)?;
    let mut ranges = Vec::with_capacity(8);
    ranges.push(0..8);
    strict_table(&envelope._tab, "ProtocolEnvelope", 2, payload, &mut ranges)?;
    expect_body(&envelope, MessageBody::HandshakeV1, "HandshakeV1")?;
    let body = envelope
        .body_as_handshake_v1()
        .ok_or(ProtocolError::MissingRequiredField {
            table: "ProtocolEnvelope",
            field: "body",
        })?;
    strict_table(&body._tab, "HandshakeV1", 7, payload, &mut ranges)?;

    let build_id_text = body.build_id().ok_or(ProtocolError::MissingRequiredField {
        table: "HandshakeV1",
        field: "build_id",
    })?;
    record_string_range(payload, build_id_text, &mut ranges)?;
    let fingerprint_vector =
        body.protocol_fingerprint()
            .ok_or(ProtocolError::MissingRequiredField {
                table: "HandshakeV1",
                field: "protocol_fingerprint",
            })?;
    let fingerprint_bytes = fingerprint_vector.bytes();
    if fingerprint_bytes.len() != 32 {
        return Err(ProtocolError::HandshakeFingerprintLength {
            actual: fingerprint_bytes.len(),
        });
    }
    record_vector_range(payload, fingerprint_bytes, &mut ranges)?;
    let mut fingerprint = [0u8; 32];
    fingerprint.copy_from_slice(fingerprint_bytes);

    let handshake = Handshake {
        abi_version: body.abi_version(),
        core_version: body.core_version(),
        build_id: build_id_text.to_owned(),
        schema_version: body.schema_version(),
        min_supported_schema_version: body.min_supported_schema_version(),
        max_supported_schema_version: body.max_supported_schema_version(),
        protocol_fingerprint: fingerprint,
    };
    ensure_only_known_nonzero_bytes(payload, &mut ranges)?;
    validate_handshake(&handshake)?;
    ensure_canonical_payload(payload, &encode_handshake(&handshake)?)?;
    Ok(handshake)
}

/// 编码小帧并添加外层 wire 帧头。
pub fn encode_small_frame(frame: &SmallFrame) -> Result<Vec<u8>, ProtocolError> {
    let mut output = Vec::new();
    write_small_frame(frame, &mut output)?;
    Ok(output)
}

fn write_small_frame(frame: &SmallFrame, output: &mut Vec<u8>) -> Result<(), ProtocolError> {
    validate_small_frame(frame)?;

    let capacity = frame
        .payload
        .len()
        .checked_add(256)
        .ok_or(ProtocolError::LengthOverflow)?;
    let mut builder = FlatBufferBuilder::with_capacity(capacity);
    let payload = builder.create_vector(&frame.payload);
    let body = SmallFrameV1::create(
        &mut builder,
        &SmallFrameV1Args {
            message_id: frame.message_id,
            correlation_id: frame.correlation_id,
            kind: frame.kind,
            flags: frame.flags,
            payload: Some(payload),
        },
    );
    let envelope = ProtocolEnvelope::create(
        &mut builder,
        &ProtocolEnvelopeArgs {
            body_type: MessageBody::SmallFrameV1,
            body: Some(body.as_union_value()),
        },
    );
    finish_protocol_envelope_buffer(&mut builder, envelope);
    append_wire_frame(MessageKind::SmallFrame, builder.finished_data(), output)
}

/// 解码小帧并拒绝未知字段、错误 union、越界长度和非零 flags。
pub fn decode_small_frame(bytes: &[u8]) -> Result<SmallFrame, ProtocolError> {
    let payload = parse_wire_frame(
        bytes,
        MessageKind::SmallFrame,
        MAX_SMALL_FRAME_ENCODED_BYTES,
    )?;
    decode_small_frame_payload(payload)
}

fn decode_small_frame_payload(payload: &[u8]) -> Result<SmallFrame, ProtocolError> {
    guard_flatbuffer_decode("small-frame decoder dropped malformed input", || {
        decode_small_frame_payload_inner(payload)
    })
}

fn decode_small_frame_payload_inner(payload: &[u8]) -> Result<SmallFrame, ProtocolError> {
    let envelope = verified_envelope(payload)?;
    let mut ranges = Vec::with_capacity(8);
    ranges.push(0..8);
    strict_table(&envelope._tab, "ProtocolEnvelope", 2, payload, &mut ranges)?;
    expect_body(&envelope, MessageBody::SmallFrameV1, "SmallFrameV1")?;
    let body = envelope
        .body_as_small_frame_v1()
        .ok_or(ProtocolError::MissingRequiredField {
            table: "ProtocolEnvelope",
            field: "body",
        })?;
    strict_table(&body._tab, "SmallFrameV1", 5, payload, &mut ranges)?;

    let payload_vector = body.payload().ok_or(ProtocolError::MissingRequiredField {
        table: "SmallFrameV1",
        field: "payload",
    })?;
    let payload_bytes = payload_vector.bytes();
    record_vector_range(payload, payload_bytes, &mut ranges)?;

    let frame = SmallFrame {
        message_id: body.message_id(),
        correlation_id: body.correlation_id(),
        kind: body.kind(),
        flags: body.flags(),
        payload: payload_bytes.to_vec(),
    };
    ensure_only_known_nonzero_bytes(payload, &mut ranges)?;
    validate_small_frame(&frame)?;
    ensure_canonical_payload(payload, &encode_small_frame(&frame)?)?;
    Ok(frame)
}

/// 编码只读行情模型并添加外层 wire 帧头。
pub fn encode_read_only_market_quote(
    quote: &ReadOnlyMarketQuote,
) -> Result<Vec<u8>, ProtocolError> {
    let mut output = Vec::new();
    write_read_only_market_quote_frame(quote, &mut output)?;
    Ok(output)
}

fn write_read_only_market_quote_frame(
    quote: &ReadOnlyMarketQuote,
    output: &mut Vec<u8>,
) -> Result<(), ProtocolError> {
    validate_read_only_market_quote(quote)?;

    let capacity = quote
        .instrument_id
        .len()
        .checked_add(256)
        .ok_or(ProtocolError::LengthOverflow)?;
    let mut builder = FlatBufferBuilder::with_capacity(capacity);
    let instrument_id = builder.create_string(&quote.instrument_id);
    let quote_hash = builder.create_vector(&quote.quote_hash);
    let body = ReadOnlyMarketQuoteV1::create(
        &mut builder,
        &ReadOnlyMarketQuoteV1Args {
            instrument_id: Some(instrument_id),
            game_day: quote.game_day,
            state_generation: quote.state_generation,
            best_bid_minor_units: quote.best_bid_minor_units,
            best_ask_minor_units: quote.best_ask_minor_units,
            last_price_minor_units: quote.last_price_minor_units,
            quote_hash: Some(quote_hash),
        },
    );
    let envelope = ProtocolEnvelope::create(
        &mut builder,
        &ProtocolEnvelopeArgs {
            body_type: MessageBody::ReadOnlyMarketQuoteV1,
            body: Some(body.as_union_value()),
        },
    );
    finish_protocol_envelope_buffer(&mut builder, envelope);
    append_wire_frame(
        MessageKind::ReadOnlyMarketQuote,
        builder.finished_data(),
        output,
    )
}

/// 解码只读行情模型并拒绝未知字段、错误 union、越界字符串或错误摘要长度。
pub fn decode_read_only_market_quote(bytes: &[u8]) -> Result<ReadOnlyMarketQuote, ProtocolError> {
    let payload = parse_wire_frame(
        bytes,
        MessageKind::ReadOnlyMarketQuote,
        MAX_READ_ONLY_MARKET_QUOTE_ENCODED_BYTES,
    )?;
    decode_read_only_market_quote_payload(payload)
}

fn decode_read_only_market_quote_payload(
    payload: &[u8],
) -> Result<ReadOnlyMarketQuote, ProtocolError> {
    guard_flatbuffer_decode("market-quote decoder dropped malformed input", || {
        decode_read_only_market_quote_payload_inner(payload)
    })
}

fn decode_read_only_market_quote_payload_inner(
    payload: &[u8],
) -> Result<ReadOnlyMarketQuote, ProtocolError> {
    let envelope = verified_envelope(payload)?;
    let mut ranges = Vec::with_capacity(8);
    ranges.push(0..8);
    strict_table(&envelope._tab, "ProtocolEnvelope", 2, payload, &mut ranges)?;
    expect_body(
        &envelope,
        MessageBody::ReadOnlyMarketQuoteV1,
        "ReadOnlyMarketQuoteV1",
    )?;
    let body = envelope.body_as_read_only_market_quote_v1().ok_or(
        ProtocolError::MissingRequiredField {
            table: "ProtocolEnvelope",
            field: "body",
        },
    )?;
    strict_table(&body._tab, "ReadOnlyMarketQuoteV1", 7, payload, &mut ranges)?;

    let instrument_id_text = body
        .instrument_id()
        .ok_or(ProtocolError::MissingRequiredField {
            table: "ReadOnlyMarketQuoteV1",
            field: "instrument_id",
        })?;
    record_string_range(payload, instrument_id_text, &mut ranges)?;
    let quote_hash_vector = body
        .quote_hash()
        .ok_or(ProtocolError::MissingRequiredField {
            table: "ReadOnlyMarketQuoteV1",
            field: "quote_hash",
        })?;
    let quote_hash_bytes = quote_hash_vector.bytes();
    if quote_hash_bytes.len() != 32 {
        return Err(ProtocolError::InvalidDigestLength {
            expected: 32,
            actual: quote_hash_bytes.len(),
        });
    }
    record_vector_range(payload, quote_hash_bytes, &mut ranges)?;
    let mut quote_hash = [0u8; 32];
    quote_hash.copy_from_slice(quote_hash_bytes);

    let quote = ReadOnlyMarketQuote {
        instrument_id: instrument_id_text.to_owned(),
        game_day: body.game_day(),
        state_generation: body.state_generation(),
        best_bid_minor_units: body.best_bid_minor_units(),
        best_ask_minor_units: body.best_ask_minor_units(),
        last_price_minor_units: body.last_price_minor_units(),
        quote_hash,
    };
    ensure_only_known_nonzero_bytes(payload, &mut ranges)?;
    validate_read_only_market_quote(&quote)?;
    ensure_canonical_payload(payload, &encode_read_only_market_quote(&quote)?)?;
    Ok(quote)
}

/// 编码大载荷分片并添加外层 wire 帧头。
pub fn encode_payload_fragment(fragment: &PayloadFragment) -> Result<Vec<u8>, ProtocolError> {
    let mut output = Vec::new();
    write_payload_fragment_frame(fragment, &mut output)?;
    Ok(output)
}

fn write_payload_fragment_frame(
    fragment: &PayloadFragment,
    output: &mut Vec<u8>,
) -> Result<(), ProtocolError> {
    validate_payload_fragment(fragment)?;

    let capacity = fragment
        .chunk
        .len()
        .checked_add(fragment.transfer_id.len())
        .and_then(|value| value.checked_add(256))
        .ok_or(ProtocolError::LengthOverflow)?;
    let mut builder = FlatBufferBuilder::with_capacity(capacity);
    let transfer_id = builder.create_string(&fragment.transfer_id);
    let digest = builder.create_vector(&fragment.payload_sha256);
    let chunk = builder.create_vector(&fragment.chunk);
    let body = PayloadFragmentV1::create(
        &mut builder,
        &PayloadFragmentV1Args {
            transfer_id: Some(transfer_id),
            total_bytes: fragment.total_bytes,
            payload_offset: fragment.payload_offset,
            chunk_index: fragment.chunk_index,
            chunk_count: fragment.chunk_count,
            payload_sha256: Some(digest),
            chunk: Some(chunk),
        },
    );
    let envelope = ProtocolEnvelope::create(
        &mut builder,
        &ProtocolEnvelopeArgs {
            body_type: MessageBody::PayloadFragmentV1,
            body: Some(body.as_union_value()),
        },
    );
    finish_protocol_envelope_buffer(&mut builder, envelope);
    append_wire_frame(
        MessageKind::PayloadFragment,
        builder.finished_data(),
        output,
    )
}

/// 解码大载荷分片并拒绝未知字段、错误摘要长度或越界 chunk。
pub fn decode_payload_fragment(bytes: &[u8]) -> Result<PayloadFragment, ProtocolError> {
    let payload = parse_wire_frame(
        bytes,
        MessageKind::PayloadFragment,
        MAX_FRAGMENT_ENCODED_BYTES,
    )?;
    decode_payload_fragment_payload(payload)
}

fn decode_payload_fragment_payload(payload: &[u8]) -> Result<PayloadFragment, ProtocolError> {
    guard_flatbuffer_decode("payload-fragment decoder dropped malformed input", || {
        decode_payload_fragment_payload_inner(payload)
    })
}

fn decode_payload_fragment_payload_inner(payload: &[u8]) -> Result<PayloadFragment, ProtocolError> {
    let envelope = verified_envelope(payload)?;
    let mut ranges = Vec::with_capacity(8);
    ranges.push(0..8);
    strict_table(&envelope._tab, "ProtocolEnvelope", 2, payload, &mut ranges)?;
    expect_body(
        &envelope,
        MessageBody::PayloadFragmentV1,
        "PayloadFragmentV1",
    )?;
    let body =
        envelope
            .body_as_payload_fragment_v1()
            .ok_or(ProtocolError::MissingRequiredField {
                table: "ProtocolEnvelope",
                field: "body",
            })?;
    strict_table(&body._tab, "PayloadFragmentV1", 7, payload, &mut ranges)?;

    let transfer_id_text = body
        .transfer_id()
        .ok_or(ProtocolError::MissingRequiredField {
            table: "PayloadFragmentV1",
            field: "transfer_id",
        })?;
    record_string_range(payload, transfer_id_text, &mut ranges)?;
    let digest_vector = body
        .payload_sha256()
        .ok_or(ProtocolError::MissingRequiredField {
            table: "PayloadFragmentV1",
            field: "payload_sha256",
        })?;
    let digest_bytes = digest_vector.bytes();
    if digest_bytes.len() != 32 {
        return Err(ProtocolError::InvalidDigestLength {
            expected: 32,
            actual: digest_bytes.len(),
        });
    }
    record_vector_range(payload, digest_bytes, &mut ranges)?;
    let chunk_vector = body.chunk().ok_or(ProtocolError::MissingRequiredField {
        table: "PayloadFragmentV1",
        field: "chunk",
    })?;
    let chunk_bytes = chunk_vector.bytes();
    record_vector_range(payload, chunk_bytes, &mut ranges)?;

    let mut digest = [0u8; 32];
    digest.copy_from_slice(digest_bytes);
    let total_bytes = body.total_bytes();
    let payload_offset = body.payload_offset();
    let chunk_index = body.chunk_index();
    let chunk_count = body.chunk_count();
    validate_payload_fields(
        transfer_id_text,
        total_bytes,
        payload_offset,
        chunk_index,
        chunk_count,
        &digest,
        chunk_bytes,
    )?;

    let fragment = PayloadFragment {
        transfer_id: transfer_id_text.to_owned(),
        total_bytes,
        payload_offset,
        chunk_index,
        chunk_count,
        payload_sha256: digest,
        chunk: chunk_bytes.to_vec(),
    };
    ensure_only_known_nonzero_bytes(payload, &mut ranges)?;
    ensure_canonical_payload(payload, &encode_payload_fragment(&fragment)?)?;
    Ok(fragment)
}

fn append_wire_frame(
    kind: MessageKind,
    payload: &[u8],
    output: &mut Vec<u8>,
) -> Result<(), ProtocolError> {
    let payload_length = u32::try_from(payload.len()).map_err(|_| ProtocolError::LengthOverflow)?;
    let wire_length = FRAME_HEADER_BYTES
        .checked_add(payload.len())
        .ok_or(ProtocolError::LengthOverflow)?;
    output
        .len()
        .checked_add(wire_length)
        .ok_or(ProtocolError::LengthOverflow)?;
    let abi_header = u16::try_from(ABI_VERSION).map_err(|_| ProtocolError::LengthOverflow)?;
    output
        .try_reserve(wire_length)
        .map_err(|_| ProtocolError::LengthOverflow)?;
    output.extend_from_slice(FRAME_MAGIC);
    output.extend_from_slice(&abi_header.to_le_bytes());
    output.extend_from_slice(&SCHEMA_VERSION.to_le_bytes());
    output.extend_from_slice(&kind.0.to_le_bytes());
    output.extend_from_slice(&0u16.to_le_bytes());
    output.extend_from_slice(&payload_length.to_le_bytes());
    output.extend_from_slice(payload);
    Ok(())
}

fn parse_wire_frame(
    bytes: &[u8],
    expected_kind: MessageKind,
    maximum_payload: usize,
) -> Result<&[u8], ProtocolError> {
    let (actual_kind, declared_payload_usize) = parse_frame_header(bytes)?;
    if declared_payload_usize > maximum_payload {
        return Err(ProtocolError::FrameTooLarge {
            maximum: maximum_payload,
            actual: declared_payload_usize,
        });
    }
    let actual_payload = bytes
        .len()
        .checked_sub(FRAME_HEADER_BYTES)
        .ok_or(ProtocolError::LengthOverflow)?;
    if actual_payload != declared_payload_usize {
        return Err(ProtocolError::FrameLengthMismatch {
            declared: declared_payload_usize,
            actual: actual_payload,
        });
    }
    if actual_kind != expected_kind {
        return Err(ProtocolError::FrameKindMismatch {
            expected: expected_kind.0,
            actual: actual_kind.0,
        });
    }
    Ok(&bytes[FRAME_HEADER_BYTES..])
}

fn parse_wire_frame_any(bytes: &[u8]) -> Result<(MessageKind, &[u8]), ProtocolError> {
    let (kind, declared_payload_usize) = parse_frame_header(bytes)?;
    let maximum_payload = maximum_encoded_bytes(kind);
    if declared_payload_usize > maximum_payload {
        return Err(ProtocolError::FrameTooLarge {
            maximum: maximum_payload,
            actual: declared_payload_usize,
        });
    }
    let actual_payload = bytes
        .len()
        .checked_sub(FRAME_HEADER_BYTES)
        .ok_or(ProtocolError::LengthOverflow)?;
    if actual_payload != declared_payload_usize {
        return Err(ProtocolError::FrameLengthMismatch {
            declared: declared_payload_usize,
            actual: actual_payload,
        });
    }
    Ok((kind, &bytes[FRAME_HEADER_BYTES..]))
}

fn parse_frame_header(bytes: &[u8]) -> Result<(MessageKind, usize), ProtocolError> {
    if bytes.len() < FRAME_HEADER_BYTES {
        return Err(ProtocolError::FrameTooShort {
            minimum: FRAME_HEADER_BYTES,
            actual: bytes.len(),
        });
    }
    if &bytes[0..4] != FRAME_MAGIC {
        return Err(ProtocolError::InvalidFrameMagic);
    }

    let actual_abi = u32::from(read_u16_le(bytes, 4));
    if actual_abi != ABI_VERSION {
        return Err(ProtocolError::UnsupportedAbi {
            expected: ABI_VERSION,
            actual: actual_abi,
        });
    }
    let actual_schema = read_u16_le(bytes, 6);
    if actual_schema != SCHEMA_VERSION {
        return Err(ProtocolError::UnsupportedSchema {
            expected: SCHEMA_VERSION,
            actual: actual_schema,
        });
    }

    let kind_value = read_u16_le(bytes, 8);
    let actual_kind = parse_message_kind(kind_value)?;
    let flags = read_u16_le(bytes, 10);
    if flags != 0 {
        return Err(ProtocolError::NonZeroFrameFlags(flags));
    }

    let declared_payload = read_u32_le(bytes, 12);
    let declared_payload_usize =
        usize::try_from(declared_payload).map_err(|_| ProtocolError::LengthOverflow)?;
    Ok((actual_kind, declared_payload_usize))
}

fn maximum_encoded_bytes(kind: MessageKind) -> usize {
    match kind.0 {
        value if value == MessageKind::Handshake.0 => MAX_HANDSHAKE_ENCODED_BYTES,
        value if value == MessageKind::SmallFrame.0 => MAX_SMALL_FRAME_ENCODED_BYTES,
        value if value == MessageKind::PayloadFragment.0 => MAX_FRAGMENT_ENCODED_BYTES,
        value if value == MessageKind::ReadOnlyMarketQuote.0 => {
            MAX_READ_ONLY_MARKET_QUOTE_ENCODED_BYTES
        }
        _ => 0,
    }
}

fn parse_message_kind(value: u16) -> Result<MessageKind, ProtocolError> {
    match value {
        _ if value == MessageKind::Handshake.0 => Ok(MessageKind::Handshake),
        _ if value == MessageKind::SmallFrame.0 => Ok(MessageKind::SmallFrame),
        _ if value == MessageKind::PayloadFragment.0 => Ok(MessageKind::PayloadFragment),
        _ if value == MessageKind::ReadOnlyMarketQuote.0 => Ok(MessageKind::ReadOnlyMarketQuote),
        _ => Err(ProtocolError::UnknownFrameKind(value)),
    }
}

fn verified_envelope(payload: &[u8]) -> Result<ProtocolEnvelope<'_>, ProtocolError> {
    if payload.len() < 8 || &payload[4..8] != FILE_IDENTIFIER {
        return Err(ProtocolError::InvalidFileIdentifier);
    }
    let options = VerifierOptions {
        max_depth: 4,
        max_tables: 4,
        max_apparent_size: payload.len().saturating_mul(2).max(256),
        ignore_missing_null_terminator: false,
    };
    root_as_protocol_envelope_with_opts(&options, payload).map_err(ProtocolError::InvalidFlatBuffer)
}

/// 把 FlatBuffers 运行时在畸形 vtable/offset 上的算术 panic 隔离为稳定协议错误。
///
/// 生成代码和依赖 verifier 面对不可信字节仍可能在内部做未受检减法；允许该 panic 越过
/// Rust/JNI 边界会导致宿主中止或未定义失败语义，因此统一拦截整次生成解码。
fn guard_flatbuffer_decode<T>(
    diagnostic: &'static str,
    decode: impl FnOnce() -> Result<T, ProtocolError>,
) -> Result<T, ProtocolError> {
    match catch_unwind(AssertUnwindSafe(decode)) {
        Ok(result) => result,
        Err(_) => Err(ProtocolError::MalformedBufferLayout(diagnostic)),
    }
}

fn ensure_canonical_payload(payload: &[u8], encoded_frame: &[u8]) -> Result<(), ProtocolError> {
    let canonical_payload =
        encoded_frame
            .get(FRAME_HEADER_BYTES..)
            .ok_or(ProtocolError::MalformedBufferLayout(
                "canonical frame header",
            ))?;
    if canonical_payload != payload {
        return Err(ProtocolError::NonCanonicalFlatBufferEncoding);
    }
    Ok(())
}

fn expect_body(
    envelope: &ProtocolEnvelope<'_>,
    expected: MessageBody,
    expected_name: &'static str,
) -> Result<(), ProtocolError> {
    let actual = envelope.body_type();
    if actual == MessageBody::NONE {
        return Err(ProtocolError::MissingUnionBody);
    }
    if actual.0 > MessageBody::ENUM_MAX {
        return Err(ProtocolError::UnknownUnionType(actual.0));
    }
    if actual != expected {
        return Err(ProtocolError::EnvelopeBodyMismatch {
            expected: expected_name,
            actual: actual.0,
        });
    }
    Ok(())
}

fn strict_table(
    table: &Table<'_>,
    table_name: &'static str,
    expected_fields: usize,
    payload: &[u8],
    ranges: &mut Vec<Range<usize>>,
) -> Result<(), ProtocolError> {
    let vtable = table.vtable();
    let actual_fields = vtable.num_fields();
    if actual_fields > expected_fields {
        return Err(ProtocolError::UnknownTableFields {
            table: table_name,
            expected: expected_fields,
            actual: actual_fields,
        });
    }
    if actual_fields < expected_fields {
        return Err(ProtocolError::MissingTableFields {
            table: table_name,
            expected: expected_fields,
            actual: actual_fields,
        });
    }

    let vtable_range = subslice_range(payload, vtable.as_bytes(), 0, 0)?;
    record_range(payload.len(), vtable_range, ranges)?;

    let object_start = table.loc();
    let object_end = object_start
        .checked_add(vtable.object_inline_num_bytes())
        .ok_or(ProtocolError::LengthOverflow)?;
    record_range(payload.len(), object_start..object_end, ranges)?;
    Ok(())
}

fn record_string_range(
    payload: &[u8],
    value: &str,
    ranges: &mut Vec<Range<usize>>,
) -> Result<(), ProtocolError> {
    let range = subslice_range(payload, value.as_bytes(), 4, 1)?;
    record_range(payload.len(), range, ranges)
}

fn record_vector_range(
    payload: &[u8],
    value: &[u8],
    ranges: &mut Vec<Range<usize>>,
) -> Result<(), ProtocolError> {
    let range = subslice_range(payload, value, 4, 0)?;
    record_range(payload.len(), range, ranges)
}

fn subslice_range(
    payload: &[u8],
    value: &[u8],
    prefix_bytes: usize,
    suffix_bytes: usize,
) -> Result<Range<usize>, ProtocolError> {
    let payload_address = payload.as_ptr() as usize;
    let value_address = value.as_ptr() as usize;
    let start_address = value_address
        .checked_sub(prefix_bytes)
        .ok_or(ProtocolError::MalformedBufferLayout("slice prefix"))?;
    let value_end_address = value_address
        .checked_add(value.len())
        .ok_or(ProtocolError::MalformedBufferLayout("slice end"))?;
    let end_address = value_end_address
        .checked_add(suffix_bytes)
        .ok_or(ProtocolError::MalformedBufferLayout("slice suffix"))?;
    let start = start_address
        .checked_sub(payload_address)
        .ok_or(ProtocolError::MalformedBufferLayout("slice before buffer"))?;
    let end =
        end_address
            .checked_sub(payload_address)
            .ok_or(ProtocolError::MalformedBufferLayout(
                "slice end before buffer",
            ))?;
    if start > end || end > payload.len() {
        return Err(ProtocolError::MalformedBufferLayout("slice outside buffer"));
    }
    Ok(start..end)
}

fn record_range(
    payload_length: usize,
    range: Range<usize>,
    ranges: &mut Vec<Range<usize>>,
) -> Result<(), ProtocolError> {
    if range.start > range.end || range.end > payload_length {
        return Err(ProtocolError::MalformedBufferLayout("range outside buffer"));
    }
    ranges.push(range);
    Ok(())
}

fn ensure_only_known_nonzero_bytes(
    payload: &[u8],
    ranges: &mut [Range<usize>],
) -> Result<(), ProtocolError> {
    ranges.sort_by(|left, right| {
        left.start
            .cmp(&right.start)
            .then_with(|| left.end.cmp(&right.end))
    });

    let mut cursor = 0usize;
    for range in ranges.iter() {
        if range.start > cursor {
            ensure_zero_slice(payload, cursor..range.start)?;
        }
        if range.end > cursor {
            cursor = range.end;
        }
    }
    if cursor < payload.len() {
        ensure_zero_slice(payload, cursor..payload.len())?;
    }
    Ok(())
}

fn ensure_zero_slice(payload: &[u8], range: Range<usize>) -> Result<(), ProtocolError> {
    if let Some(relative) = payload[range.clone()].iter().position(|byte| *byte != 0) {
        return Err(ProtocolError::UnexpectedNonZeroByte {
            offset: range.start.saturating_add(relative),
        });
    }
    Ok(())
}

fn read_u16_le(bytes: &[u8], offset: usize) -> u16 {
    u16::from_le_bytes([bytes[offset], bytes[offset.saturating_add(1)]])
}

fn read_u32_le(bytes: &[u8], offset: usize) -> u32 {
    u32::from_le_bytes([
        bytes[offset],
        bytes[offset.saturating_add(1)],
        bytes[offset.saturating_add(2)],
        bytes[offset.saturating_add(3)],
    ])
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        decode_handshake, decode_read_only_market_quote, decode_small_frame, encode_handshake,
        encode_read_only_market_quote, encode_small_frame, protocol_fingerprint_hex, Handshake,
        ProtocolError, ReadOnlyMarketQuote, SmallFrame, MAX_INSTRUMENT_ID_BYTES,
        MAX_SMALL_FRAME_PAYLOAD_BYTES,
    };

    fn read_i32_at(bytes: &[u8], offset: usize) -> Result<i32, &'static str> {
        let end = offset.checked_add(4).ok_or("offset overflow")?;
        let slice = bytes.get(offset..end).ok_or("i32 outside buffer")?;
        Ok(i32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
    }

    fn write_u16_at(bytes: &mut [u8], offset: usize, value: u16) -> Result<(), &'static str> {
        let end = offset.checked_add(2).ok_or("offset overflow")?;
        let slice = bytes.get_mut(offset..end).ok_or("u16 outside buffer")?;
        slice.copy_from_slice(&value.to_le_bytes());
        Ok(())
    }

    fn write_u32_at(bytes: &mut [u8], offset: usize, value: u32) -> Result<(), &'static str> {
        let end = offset.checked_add(4).ok_or("offset overflow")?;
        let slice = bytes.get_mut(offset..end).ok_or("u32 outside buffer")?;
        slice.copy_from_slice(&value.to_le_bytes());
        Ok(())
    }

    fn write_i32_at(bytes: &mut [u8], offset: usize, value: i32) -> Result<(), &'static str> {
        let end = offset.checked_add(4).ok_or("offset overflow")?;
        let slice = bytes.get_mut(offset..end).ok_or("i32 outside buffer")?;
        slice.copy_from_slice(&value.to_le_bytes());
        Ok(())
    }

    fn field_position(
        payload: &[u8],
        table_position: usize,
        voffset: u16,
    ) -> Result<Option<usize>, &'static str> {
        let soffset = read_i32_at(payload, table_position)?;
        let vtable_position = if soffset >= 0 {
            table_position
                .checked_sub(usize::try_from(soffset).map_err(|_| "negative soffset")?)
                .ok_or("vtable before buffer")?
        } else {
            table_position
                .checked_add(
                    usize::try_from(soffset.unsigned_abs()).map_err(|_| "soffset overflow")?,
                )
                .ok_or("vtable after buffer")?
        };
        let vtable_entry = vtable_position
            .checked_add(usize::from(voffset))
            .ok_or("vtable entry overflow")?;
        let vtable_size_end = vtable_position
            .checked_add(2)
            .ok_or("vtable size overflow")?;
        let size_slice = payload
            .get(vtable_position..vtable_size_end)
            .ok_or("vtable size outside buffer")?;
        let vtable_size = usize::from(u16::from_le_bytes([size_slice[0], size_slice[1]]));
        if usize::from(voffset).saturating_add(2) > vtable_size {
            return Ok(None);
        }
        let entry_end = vtable_entry.checked_add(2).ok_or("vtable entry overflow")?;
        let entry = payload
            .get(vtable_entry..entry_end)
            .ok_or("vtable entry outside buffer")?;
        let field_offset = usize::from(u16::from_le_bytes([entry[0], entry[1]]));
        if field_offset == 0 {
            return Ok(None);
        }
        Ok(Some(
            table_position
                .checked_add(field_offset)
                .ok_or("field position overflow")?,
        ))
    }

    fn append_unknown_vtable_slot(
        wire: &mut Vec<u8>,
        table_position: usize,
    ) -> Result<(), &'static str> {
        let table_offset = FRAME_HEADER_BYTES
            .checked_add(table_position)
            .ok_or("table offset overflow")?;
        let soffset = read_i32_at(wire, table_offset)?;
        let vtable_offset = if soffset >= 0 {
            table_offset
                .checked_sub(usize::try_from(soffset).map_err(|_| "negative soffset")?)
                .ok_or("vtable before buffer")?
        } else {
            table_offset
                .checked_add(
                    usize::try_from(soffset.unsigned_abs()).map_err(|_| "soffset overflow")?,
                )
                .ok_or("vtable after buffer")?
        };
        let vtable_size_end = vtable_offset.checked_add(2).ok_or("vtable size overflow")?;
        let size_slice = wire
            .get(vtable_offset..vtable_size_end)
            .ok_or("vtable size outside buffer")?;
        let old_size = usize::from(u16::from_le_bytes([size_slice[0], size_slice[1]]));
        let old_end = vtable_offset
            .checked_add(old_size)
            .ok_or("vtable end overflow")?;
        let mut new_vtable = wire
            .get(vtable_offset..old_end)
            .ok_or("vtable outside buffer")?
            .to_vec();
        let new_size = old_size.checked_add(2).ok_or("vtable size overflow")?;
        let new_size_u16 = u16::try_from(new_size).map_err(|_| "vtable too large")?;
        new_vtable
            .get_mut(0..2)
            .ok_or("vtable size prefix missing")?
            .copy_from_slice(&new_size_u16.to_le_bytes());
        new_vtable.extend_from_slice(&[0, 0]);

        let new_vtable_offset = wire.len();
        wire.extend_from_slice(&new_vtable);
        let new_soffset_i64 = i64::try_from(table_offset)
            .map_err(|_| "table overflow")?
            .checked_sub(i64::try_from(new_vtable_offset).map_err(|_| "vtable overflow")?)
            .ok_or("soffset arithmetic overflow")?;
        let new_soffset = i32::try_from(new_soffset_i64).map_err(|_| "soffset overflow")?;
        write_i32_at(wire, table_offset, new_soffset)?;

        let payload_length = wire
            .len()
            .checked_sub(FRAME_HEADER_BYTES)
            .ok_or("payload length underflow")?;
        let payload_length_u32 = u32::try_from(payload_length).map_err(|_| "payload too large")?;
        write_u32_at(wire, 12, payload_length_u32)?;
        Ok(())
    }

    fn sample_small_frame() -> SmallFrame {
        SmallFrame {
            message_id: 0x0102_0304_0506_0708,
            correlation_id: 0x1112_1314_1516_1718,
            kind: 7,
            flags: 0,
            payload: vec![0x5a; 512],
        }
    }

    fn sample_read_only_market_quote() -> ReadOnlyMarketQuote {
        let mut quote_hash = [0u8; 32];
        for (index, byte) in quote_hash.iter_mut().enumerate() {
            *byte = u8::try_from(index.saturating_add(0x10)).unwrap_or(0);
        }
        ReadOnlyMarketQuote {
            instrument_id: "equity:alpha".to_owned(),
            game_day: 12,
            state_generation: 42,
            best_bid_minor_units: 1_250,
            best_ask_minor_units: 1_260,
            last_price_minor_units: 1_255,
            quote_hash,
        }
    }

    #[test]
    fn protocol_fingerprint_is_stable() {
        assert_eq!(protocol_fingerprint().len(), 32);
        assert_eq!(
            protocol_fingerprint_hex(),
            "ec18c98ffea7a6de9028f1707e7cc68e35a224e68d79f6222718de8109acb8c0"
        );
    }

    #[test]
    fn fixed_handshake_roundtrips() {
        let expected = Handshake::fixed();
        let encoded = encode_handshake(&expected);
        assert!(encoded.is_ok());
        let Ok(wire) = encoded else {
            return;
        };
        assert_eq!(&wire[0..4], FRAME_MAGIC);
        assert_eq!(decode_handshake(&wire), Ok(expected));
    }

    #[test]
    fn invalid_handshake_fields_are_rejected() {
        let mut handshake = Handshake::fixed();
        handshake.abi_version = ABI_VERSION.saturating_add(1);
        assert!(matches!(
            encode_handshake(&handshake),
            Err(ProtocolError::HandshakeAbiMismatch { .. })
        ));

        let mut fingerprint_wire = encode_handshake(&Handshake::fixed());
        assert!(fingerprint_wire.is_ok());
        if let Ok(wire) = fingerprint_wire.as_mut() {
            let fingerprint = protocol_fingerprint();
            let position = find_subslice(&wire[FRAME_HEADER_BYTES..], &fingerprint);
            assert!(position.is_some());
            if let Some(position) = position {
                wire[FRAME_HEADER_BYTES.saturating_add(position)] ^= 0xff;
            }
        }
        assert!(matches!(
            fingerprint_wire.as_deref().map(decode_handshake),
            Ok(Err(ProtocolError::HandshakeFingerprintMismatch))
        ));

        let mut build_id_wire = encode_handshake(&Handshake::fixed());
        assert!(build_id_wire.is_ok());
        if let Ok(wire) = build_id_wire.as_mut() {
            let position = find_subslice(&wire[FRAME_HEADER_BYTES..], BUILD_ID.as_bytes());
            assert!(position.is_some());
            if let Some(position) = position {
                wire[FRAME_HEADER_BYTES.saturating_add(position)] = b'x';
            }
        }
        assert!(matches!(
            build_id_wire.as_deref().map(decode_handshake),
            Ok(Err(ProtocolError::HandshakeBuildIdMismatch))
        ));
    }

    #[test]
    fn small_frame_roundtrips_empty_and_large_payloads() {
        let mut empty = sample_small_frame();
        empty.payload.clear();
        assert_eq!(
            encode_small_frame(&empty).and_then(|wire| decode_small_frame(&wire)),
            Ok(empty)
        );

        let mut full = sample_small_frame();
        full.payload = vec![0x33; MAX_SMALL_FRAME_PAYLOAD_BYTES];
        assert_eq!(
            encode_small_frame(&full).and_then(|wire| decode_small_frame(&wire)),
            Ok(full)
        );
    }

    #[test]
    fn small_frame_rejects_invalid_domain_fields() {
        let mut frame = sample_small_frame();
        frame.flags = 1;
        assert!(matches!(
            encode_small_frame(&frame),
            Err(ProtocolError::SmallFrameFlagsNotZero { actual: 1 })
        ));

        frame.flags = 0;
        frame.payload = vec![0; MAX_SMALL_FRAME_PAYLOAD_BYTES.saturating_add(1)];
        assert!(matches!(
            encode_small_frame(&frame),
            Err(ProtocolError::SmallFramePayloadTooLarge { .. })
        ));
    }

    #[test]
    fn read_only_market_quote_roundtrips_with_exact_frame_kind() {
        let expected = sample_read_only_market_quote();
        let encoded = encode_read_only_market_quote(&expected);
        assert!(encoded.is_ok());
        let Ok(wire) = encoded else {
            return;
        };
        assert_eq!(&wire[0..4], FRAME_MAGIC);
        assert_eq!(read_u16_le(&wire, 8), MessageKind::ReadOnlyMarketQuote.0);
        assert_eq!(decode_read_only_market_quote(&wire), Ok(expected));
        assert!(matches!(
            decode_small_frame(&wire),
            Err(ProtocolError::FrameKindMismatch {
                expected: 2,
                actual: 4
            })
        ));
    }

    #[test]
    fn read_only_market_quote_rejects_invalid_domain_fields() {
        let mut quote = sample_read_only_market_quote();
        quote.instrument_id.clear();
        assert!(matches!(
            encode_read_only_market_quote(&quote),
            Err(ProtocolError::InvalidInstrumentIdLength {
                actual: 0,
                minimum: 1,
                ..
            })
        ));

        quote.instrument_id = "x".repeat(MAX_INSTRUMENT_ID_BYTES.saturating_add(1));
        assert!(matches!(
            encode_read_only_market_quote(&quote),
            Err(ProtocolError::InvalidInstrumentIdLength { .. })
        ));

        quote = sample_read_only_market_quote();
        quote.state_generation = 0;
        assert_eq!(
            encode_read_only_market_quote(&quote),
            Err(ProtocolError::InvalidQuoteStateGeneration)
        );

        quote = sample_read_only_market_quote();
        quote.best_bid_minor_units = 0;
        assert!(matches!(
            encode_read_only_market_quote(&quote),
            Err(ProtocolError::NonPositiveQuotePrice {
                field: "best_bid_minor_units",
                actual: 0
            })
        ));

        quote = sample_read_only_market_quote();
        quote.best_bid_minor_units = 1_300;
        assert!(matches!(
            encode_read_only_market_quote(&quote),
            Err(ProtocolError::CrossedMarketQuote {
                best_bid: 1_300,
                best_ask: 1_260
            })
        ));
    }

    #[test]
    fn malformed_wire_headers_fail_closed() {
        let encoded = encode_small_frame(&sample_small_frame());
        assert!(encoded.is_ok());
        let Ok(wire) = encoded else {
            return;
        };

        assert!(matches!(
            decode_small_frame(&wire[..FRAME_HEADER_BYTES.saturating_sub(1)]),
            Err(ProtocolError::FrameTooShort { .. })
        ));

        let mut bad_magic = wire.clone();
        bad_magic[0] = b'X';
        assert!(matches!(
            decode_small_frame(&bad_magic),
            Err(ProtocolError::InvalidFrameMagic)
        ));

        let mut bad_abi = wire.clone();
        assert!(write_u16_at(&mut bad_abi, 4, 2).is_ok());
        assert!(matches!(
            decode_small_frame(&bad_abi),
            Err(ProtocolError::UnsupportedAbi {
                expected: 1,
                actual: 2
            })
        ));

        let mut bad_schema = wire.clone();
        assert!(write_u16_at(&mut bad_schema, 6, 2).is_ok());
        assert!(matches!(
            decode_small_frame(&bad_schema),
            Err(ProtocolError::UnsupportedSchema {
                expected: 1,
                actual: 2
            })
        ));

        let mut unknown_kind = wire.clone();
        assert!(write_u16_at(&mut unknown_kind, 8, 99).is_ok());
        assert!(matches!(
            decode_small_frame(&unknown_kind),
            Err(ProtocolError::UnknownFrameKind(99))
        ));

        let mut mismatched_kind = wire.clone();
        assert!(write_u16_at(&mut mismatched_kind, 8, 1).is_ok());
        assert!(matches!(
            decode_small_frame(&mismatched_kind),
            Err(ProtocolError::FrameKindMismatch {
                expected: 2,
                actual: 1
            })
        ));

        let mut bad_flags = wire.clone();
        assert!(write_u16_at(&mut bad_flags, 10, 1).is_ok());
        assert!(matches!(
            decode_small_frame(&bad_flags),
            Err(ProtocolError::NonZeroFrameFlags(1))
        ));

        let mut truncated = wire.clone();
        truncated.pop();
        assert!(matches!(
            decode_small_frame(&truncated),
            Err(ProtocolError::FrameLengthMismatch { .. })
        ));

        let mut trailing = wire.clone();
        trailing.push(0);
        assert!(matches!(
            decode_small_frame(&trailing),
            Err(ProtocolError::FrameLengthMismatch { .. })
        ));
    }

    #[test]
    fn malformed_flatbuffer_structure_fails_closed() {
        let encoded = encode_small_frame(&sample_small_frame());
        assert!(encoded.is_ok());
        let Ok(wire) = encoded else {
            return;
        };

        let mut bad_identifier = wire.clone();
        bad_identifier[FRAME_HEADER_BYTES.saturating_add(4)] = b'X';
        assert!(matches!(
            decode_small_frame(&bad_identifier),
            Err(ProtocolError::InvalidFileIdentifier)
        ));

        let payload = &wire[FRAME_HEADER_BYTES..];
        let root_table = usize::try_from(read_u32_le(payload, 0)).unwrap_or(usize::MAX);
        let body_type_position = field_position(payload, root_table, 4).unwrap_or(None);
        assert!(body_type_position.is_some(), "missing body type field");
        let Some(body_type_position) = body_type_position else {
            return;
        };

        let mut unknown_union = wire.clone();
        unknown_union[FRAME_HEADER_BYTES.saturating_add(body_type_position)] = 99;
        assert!(matches!(
            decode_small_frame(&unknown_union),
            Err(ProtocolError::UnknownUnionType(99))
        ));

        let mut root_unknown = wire.clone();
        assert!(append_unknown_vtable_slot(&mut root_unknown, root_table).is_ok());
        assert!(matches!(
            decode_small_frame(&root_unknown),
            Err(ProtocolError::UnknownTableFields {
                table: "ProtocolEnvelope",
                ..
            })
        ));

        let body_field_position = field_position(payload, root_table, 6).unwrap_or(None);
        assert!(body_field_position.is_some(), "missing body offset field");
        let Some(body_field_position) = body_field_position else {
            return;
        };
        let body_offset =
            usize::try_from(read_u32_le(payload, body_field_position)).unwrap_or(usize::MAX);
        let body_table = body_field_position.checked_add(body_offset);
        assert!(body_table.is_some(), "body offset overflow");
        let Some(body_table) = body_table else {
            return;
        };
        let mut body_unknown = wire.clone();
        assert!(append_unknown_vtable_slot(&mut body_unknown, body_table).is_ok());
        assert!(matches!(
            decode_small_frame(&body_unknown),
            Err(ProtocolError::UnknownTableFields {
                table: "SmallFrameV1",
                ..
            })
        ));

        let mut unreferenced_nonzero = wire.clone();
        unreferenced_nonzero.push(0x7f);
        let new_payload_length = u32::try_from(
            unreferenced_nonzero
                .len()
                .saturating_sub(FRAME_HEADER_BYTES),
        )
        .unwrap_or(0);
        assert!(write_u32_at(&mut unreferenced_nonzero, 12, new_payload_length).is_ok());
        assert!(matches!(
            decode_small_frame(&unreferenced_nonzero),
            Err(ProtocolError::UnexpectedNonZeroByte { .. })
        ));
    }

    fn find_subslice(haystack: &[u8], needle: &[u8]) -> Option<usize> {
        haystack
            .windows(needle.len())
            .position(|window| window == needle)
    }
}
