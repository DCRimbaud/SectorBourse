//! 生产 FlatBuffers wire 帧的严格编解码。
//!
//! 边界：16 字节外层帧只承载生成协议的握手、typed small frame、显式分片和只读行情。
//! 任何未知枚举、缺失 union、版本/指纹不符、非规范编码或截断输入都必须 fail closed。

use crate::generated::sxb::protocol::{
    finish_protocol_envelope_buffer, root_as_protocol_envelope_with_opts, FrameDirection,
    HandshakeV1, HandshakeV1Args, LiveOperation, MessageBody, PayloadFragmentV1T, ProtocolEnvelope,
    ProtocolEnvelopeArgs, ReadOnlyMarketQuoteV1, SmallFrameBody, SmallFrameBodyT, SmallFrameV1T,
};
use crate::{
    protocol_fingerprint, MessageKind, ProtocolError, ABI_VERSION, BUILD_ID, CORE_VERSION,
    FILE_IDENTIFIER, MAX_FRAGMENT_CHUNK_BYTES, MAX_INSTRUMENT_ID_BYTES,
    MAX_SMALL_FRAME_PAYLOAD_BYTES, MAX_SUPPORTED_SCHEMA_VERSION, MAX_TRANSFER_ID_BYTES,
    MIN_SUPPORTED_SCHEMA_VERSION, SCHEMA_VERSION,
};
use flatbuffers::{FlatBufferBuilder, Table, VerifierOptions};
use std::panic::{catch_unwind, AssertUnwindSafe};

pub(crate) const FRAME_HEADER_BYTES: usize = 16;
const FRAME_MAGIC: &[u8; 4] = b"SXBP";
const MAX_HANDSHAKE_ENCODED_BYTES: usize = 2048;
const MAX_SMALL_FRAME_ENCODED_BYTES: usize = MAX_SMALL_FRAME_PAYLOAD_BYTES;
const MAX_FRAGMENT_ENCODED_BYTES: usize = MAX_FRAGMENT_CHUNK_BYTES + 2048;
const MAX_READ_ONLY_MARKET_QUOTE_ENCODED_BYTES: usize = 2048;

/// 单个入站 wire 帧允许携带的最大编码字节数，包含 16 字节外层帧头。
pub const MAX_ENCODED_FRAME_BYTES: usize = FRAME_HEADER_BYTES + MAX_FRAGMENT_ENCODED_BYTES;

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

/// 生产小帧；请求或响应必须与方向一一对应。
#[derive(Clone, Debug, PartialEq)]
pub struct SmallFrame {
    /// 单调消息 ID。
    pub message_id: u64,
    /// 对端关联 ID。
    pub correlation_id: u64,
    /// 上层命令或读模型种类。
    pub kind: u16,
    /// 保留 flags；当前必须为 0。
    pub flags: u16,
    /// 生成协议操作码。
    pub operation: LiveOperation,
    /// 请求或响应方向。
    pub direction: FrameDirection,
    /// 逻辑帧 schema 版本。
    pub schema_version: u32,
    /// 生成的强类型请求 envelope。
    pub request: Option<Box<crate::generated::sxb::protocol::RequestEnvelopeV1T>>,
    /// 生成的强类型响应 envelope。
    pub response: Option<Box<crate::generated::sxb::protocol::ResponseEnvelopeV1T>>,
}

/// 具名只读行情模型。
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

/// 显式大载荷分片；chunk 只承载已生成的 FlatBuffers 逻辑帧字节。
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
    /// 被分片逻辑帧的操作码。
    pub operation: LiveOperation,
    /// 被分片逻辑帧的方向。
    pub direction: FrameDirection,
    /// 分片 schema 版本。
    pub schema_version: u32,
}

/// 已完成严格校验并拥有所有权的单一协议 envelope。
#[derive(Clone, Debug, PartialEq)]
pub enum Envelope {
    /// 固定握手消息。
    Handshake(Handshake),
    /// typed 小帧。
    SmallFrame(Box<SmallFrame>),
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
        Self::SmallFrame(Box::new(value))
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

/// 校验小帧字段边界及方向/envelope 对应关系。
pub fn validate_small_frame(frame: &SmallFrame) -> Result<(), ProtocolError> {
    if frame.flags != 0 {
        return Err(ProtocolError::SmallFrameFlagsNotZero {
            actual: frame.flags,
        });
    }
    if frame.schema_version != u32::from(SCHEMA_VERSION) {
        return Err(ProtocolError::SmallFrameSchemaMismatch {
            expected: u32::from(SCHEMA_VERSION),
            actual: frame.schema_version,
        });
    }
    match (frame.direction, &frame.request, &frame.response) {
        (FrameDirection::Request, Some(request), None) => {
            if request.schema_version != u32::from(SCHEMA_VERSION)
                || request.operation != frame.operation
            {
                return Err(ProtocolError::SmallFrameOperationMismatch);
            }
            let low_present = !matches!(
                request.body,
                crate::generated::sxb::protocol::OperationRequestLowT::NONE
            );
            let high_present = !matches!(
                request.high_body,
                crate::generated::sxb::protocol::OperationRequestHighT::NONE
            );
            if low_present == high_present {
                return Err(ProtocolError::MissingUnionBody);
            }
        }
        (FrameDirection::Response, None, Some(response)) => {
            if response.schema_version != u32::from(SCHEMA_VERSION)
                || response.operation != frame.operation
            {
                return Err(ProtocolError::SmallFrameOperationMismatch);
            }
        }
        _ => return Err(ProtocolError::SmallFrameBodyDirectionMismatch),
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
    )?;
    if fragment.schema_version != u32::from(SCHEMA_VERSION) {
        return Err(ProtocolError::SmallFrameSchemaMismatch {
            expected: u32::from(SCHEMA_VERSION),
            actual: fragment.schema_version,
        });
    }
    Ok(())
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

/// 编码一个拥有所有权的协议 envelope。
pub fn encode_envelope(envelope: &Envelope) -> Result<Vec<u8>, ProtocolError> {
    let mut output = Vec::new();
    write_envelope_frame(envelope, &mut output)?;
    Ok(output)
}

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
    finish_envelope(
        &mut builder,
        MessageBody::HandshakeV1,
        body.as_union_value(),
        MessageKind::Handshake,
        output,
    )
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
        let envelope = verified_envelope(payload)?;
        strict_table(&envelope._tab, "ProtocolEnvelope", 2, payload)?;
        expect_body(&envelope, MessageBody::HandshakeV1, "HandshakeV1")?;
        let body = envelope
            .body_as_handshake_v1()
            .ok_or(ProtocolError::MissingUnionBody)?;
        strict_table(&body._tab, "HandshakeV1", 7, payload)?;
        let build_id = body.build_id().ok_or(ProtocolError::MissingRequiredField {
            table: "HandshakeV1",
            field: "build_id",
        })?;
        let fingerprint = body
            .protocol_fingerprint()
            .ok_or(ProtocolError::MissingRequiredField {
                table: "HandshakeV1",
                field: "protocol_fingerprint",
            })?
            .bytes();
        if fingerprint.len() != 32 {
            return Err(ProtocolError::HandshakeFingerprintLength {
                actual: fingerprint.len(),
            });
        }
        let mut bytes = [0u8; 32];
        bytes.copy_from_slice(fingerprint);
        let handshake = Handshake {
            abi_version: body.abi_version(),
            core_version: body.core_version(),
            build_id: build_id.to_owned(),
            schema_version: body.schema_version(),
            min_supported_schema_version: body.min_supported_schema_version(),
            max_supported_schema_version: body.max_supported_schema_version(),
            protocol_fingerprint: bytes,
        };
        validate_handshake(&handshake)?;
        ensure_canonical_payload(payload, &encode_handshake(&handshake)?)?;
        Ok(handshake)
    })
}

/// 编码 typed 小帧并添加外层 wire 帧头。
pub fn encode_small_frame(frame: &SmallFrame) -> Result<Vec<u8>, ProtocolError> {
    let mut output = Vec::new();
    write_small_frame(frame, &mut output)?;
    Ok(output)
}

fn write_small_frame(frame: &SmallFrame, output: &mut Vec<u8>) -> Result<(), ProtocolError> {
    let payload = build_small_frame_payload(frame)?;
    if payload.len() > MAX_SMALL_FRAME_PAYLOAD_BYTES {
        return Err(ProtocolError::SmallFramePayloadTooLarge {
            actual: payload.len(),
            maximum: MAX_SMALL_FRAME_PAYLOAD_BYTES,
        });
    }
    append_wire_frame(MessageKind::SmallFrame, &payload, output)
}

fn build_small_frame_payload(frame: &SmallFrame) -> Result<Vec<u8>, ProtocolError> {
    validate_small_frame(frame)?;
    let body = match (frame.direction, &frame.request, &frame.response) {
        (FrameDirection::Request, Some(request), None) => {
            SmallFrameBodyT::RequestEnvelopeV1(request.clone())
        }
        (FrameDirection::Response, None, Some(response)) => {
            SmallFrameBodyT::ResponseEnvelopeV1(response.clone())
        }
        _ => return Err(ProtocolError::SmallFrameBodyDirectionMismatch),
    };
    let mut builder = FlatBufferBuilder::with_capacity(512);
    let owned = SmallFrameV1T {
        message_id: frame.message_id,
        correlation_id: frame.correlation_id,
        kind: frame.kind,
        flags: frame.flags,
        operation: frame.operation,
        direction: frame.direction,
        schema_version: frame.schema_version,
        body,
    };
    let table = owned.pack(&mut builder);
    let envelope = ProtocolEnvelope::create(
        &mut builder,
        &ProtocolEnvelopeArgs {
            body_type: MessageBody::SmallFrameV1,
            body: Some(table.as_union_value()),
        },
    );
    finish_protocol_envelope_buffer(&mut builder, envelope);
    Ok(builder.finished_data().to_vec())
}

/// 将逻辑小帧编码为单个小帧，或在超过 64 KiB 时编码为显式分片。
pub fn encode_operation_frames(
    frame: &SmallFrame,
    max_logical_bytes: usize,
    transfer_id: &str,
) -> Result<Vec<Vec<u8>>, ProtocolError> {
    if max_logical_bytes == 0 {
        return Err(ProtocolError::InvalidChunkSize {
            actual: 0,
            maximum: MAX_FRAGMENT_CHUNK_BYTES,
        });
    }
    let payload = build_small_frame_payload(frame)?;
    if payload.len() > max_logical_bytes {
        return Err(ProtocolError::FrameTooLarge {
            maximum: max_logical_bytes,
            actual: payload.len(),
        });
    }
    if payload.len() <= MAX_SMALL_FRAME_PAYLOAD_BYTES {
        let mut output = Vec::new();
        append_wire_frame(MessageKind::SmallFrame, &payload, &mut output)?;
        return Ok(vec![output]);
    }
    let fragments = crate::fragment::fragment_frame_payload(
        transfer_id,
        frame.operation,
        frame.direction,
        &payload,
        MAX_FRAGMENT_CHUNK_BYTES,
    )?;
    fragments
        .iter()
        .map(encode_payload_fragment)
        .collect::<Result<Vec<_>, _>>()
}

/// 解码 typed 小帧并拒绝未知字段、错误 union 或缺失 envelope。
pub fn decode_small_frame(bytes: &[u8]) -> Result<SmallFrame, ProtocolError> {
    let payload = parse_wire_frame(
        bytes,
        MessageKind::SmallFrame,
        MAX_SMALL_FRAME_ENCODED_BYTES,
    )?;
    decode_small_frame_payload(payload).map(|frame| *frame)
}

fn decode_small_frame_payload(payload: &[u8]) -> Result<Box<SmallFrame>, ProtocolError> {
    decode_small_frame_payload_with_limit(payload, MAX_SMALL_FRAME_PAYLOAD_BYTES)
}

/// 解码由显式分片重组得到的规范小帧载荷。
pub fn decode_fragmented_small_frame(
    payload: &[u8],
    max_logical_bytes: usize,
) -> Result<SmallFrame, ProtocolError> {
    decode_small_frame_payload_with_limit(payload, max_logical_bytes).map(|frame| *frame)
}

fn decode_small_frame_payload_with_limit(
    payload: &[u8],
    max_logical_bytes: usize,
) -> Result<Box<SmallFrame>, ProtocolError> {
    if payload.len() > max_logical_bytes {
        return Err(ProtocolError::FrameTooLarge {
            maximum: max_logical_bytes,
            actual: payload.len(),
        });
    }
    guard_flatbuffer_decode("small-frame decoder dropped malformed input", || {
        let envelope = verified_envelope(payload)?;
        strict_table(&envelope._tab, "ProtocolEnvelope", 2, payload)?;
        expect_body(&envelope, MessageBody::SmallFrameV1, "SmallFrameV1")?;
        let body = envelope
            .body_as_small_frame_v1()
            .ok_or(ProtocolError::MissingUnionBody)?;
        strict_table(&body._tab, "SmallFrameV1", 9, payload)?;
        let operation = validate_live_operation(body.operation().0)?;
        let direction = validate_direction(body.direction().0)?;
        let (request, response) = match body.body_type() {
            SmallFrameBody::RequestEnvelopeV1 => {
                let request = body
                    .body_as_request_envelope_v1()
                    .ok_or(ProtocolError::MissingUnionBody)?;
                strict_table(&request._tab, "RequestEnvelopeV1", 8, payload)?;
                (Some(Box::new(request.unpack())), None)
            }
            SmallFrameBody::ResponseEnvelopeV1 => {
                let response = body
                    .body_as_response_envelope_v1()
                    .ok_or(ProtocolError::MissingUnionBody)?;
                strict_table(&response._tab, "ResponseEnvelopeV1", 14, payload)?;
                (None, Some(Box::new(response.unpack())))
            }
            SmallFrameBody::NONE => return Err(ProtocolError::MissingUnionBody),
            value => return Err(ProtocolError::UnknownUnionType(value.0)),
        };
        let frame = Box::new(SmallFrame {
            message_id: body.message_id(),
            correlation_id: body.correlation_id(),
            kind: body.kind(),
            flags: body.flags(),
            operation,
            direction,
            schema_version: body.schema_version(),
            request,
            response,
        });
        validate_small_frame(&frame)?;
        if build_small_frame_payload(&frame)? != payload {
            return Err(ProtocolError::NonCanonicalFlatBufferEncoding);
        }
        Ok(frame)
    })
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
    let mut builder = FlatBufferBuilder::with_capacity(256);
    let instrument_id = builder.create_string(&quote.instrument_id);
    let quote_hash = builder.create_vector(&quote.quote_hash);
    let body = ReadOnlyMarketQuoteV1::create(
        &mut builder,
        &crate::generated::sxb::protocol::ReadOnlyMarketQuoteV1Args {
            instrument_id: Some(instrument_id),
            game_day: quote.game_day,
            state_generation: quote.state_generation,
            best_bid_minor_units: quote.best_bid_minor_units,
            best_ask_minor_units: quote.best_ask_minor_units,
            last_price_minor_units: quote.last_price_minor_units,
            quote_hash: Some(quote_hash),
        },
    );
    finish_envelope(
        &mut builder,
        MessageBody::ReadOnlyMarketQuoteV1,
        body.as_union_value(),
        MessageKind::ReadOnlyMarketQuote,
        output,
    )
}

/// 解码只读行情模型。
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
        let envelope = verified_envelope(payload)?;
        strict_table(&envelope._tab, "ProtocolEnvelope", 2, payload)?;
        expect_body(
            &envelope,
            MessageBody::ReadOnlyMarketQuoteV1,
            "ReadOnlyMarketQuoteV1",
        )?;
        let body = envelope
            .body_as_read_only_market_quote_v1()
            .ok_or(ProtocolError::MissingUnionBody)?;
        strict_table(&body._tab, "ReadOnlyMarketQuoteV1", 7, payload)?;
        let instrument_id = body
            .instrument_id()
            .ok_or(ProtocolError::MissingRequiredField {
                table: "ReadOnlyMarketQuoteV1",
                field: "instrument_id",
            })?;
        let hash = body
            .quote_hash()
            .ok_or(ProtocolError::MissingRequiredField {
                table: "ReadOnlyMarketQuoteV1",
                field: "quote_hash",
            })?
            .bytes();
        if hash.len() != 32 {
            return Err(ProtocolError::InvalidDigestLength {
                expected: 32,
                actual: hash.len(),
            });
        }
        let mut quote_hash = [0u8; 32];
        quote_hash.copy_from_slice(hash);
        let quote = ReadOnlyMarketQuote {
            instrument_id: instrument_id.to_owned(),
            game_day: body.game_day(),
            state_generation: body.state_generation(),
            best_bid_minor_units: body.best_bid_minor_units(),
            best_ask_minor_units: body.best_ask_minor_units(),
            last_price_minor_units: body.last_price_minor_units(),
            quote_hash,
        };
        validate_read_only_market_quote(&quote)?;
        ensure_canonical_payload(payload, &encode_read_only_market_quote(&quote)?)?;
        Ok(quote)
    })
}

/// 编码大载荷分片。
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
    let mut builder = FlatBufferBuilder::with_capacity(
        fragment
            .chunk
            .len()
            .saturating_add(fragment.transfer_id.len())
            .saturating_add(256),
    );
    let owned = PayloadFragmentV1T {
        transfer_id: Some(fragment.transfer_id.clone()),
        total_bytes: fragment.total_bytes,
        payload_offset: fragment.payload_offset,
        chunk_index: fragment.chunk_index,
        chunk_count: fragment.chunk_count,
        payload_sha256: Some(fragment.payload_sha256.to_vec()),
        chunk: Some(fragment.chunk.clone()),
        operation: fragment.operation,
        direction: fragment.direction,
        schema_version: fragment.schema_version,
    };
    let body = owned.pack(&mut builder);
    finish_envelope(
        &mut builder,
        MessageBody::PayloadFragmentV1,
        body.as_union_value(),
        MessageKind::PayloadFragment,
        output,
    )
}

/// 解码大载荷分片。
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
        let envelope = verified_envelope(payload)?;
        strict_table(&envelope._tab, "ProtocolEnvelope", 2, payload)?;
        expect_body(
            &envelope,
            MessageBody::PayloadFragmentV1,
            "PayloadFragmentV1",
        )?;
        let body = envelope
            .body_as_payload_fragment_v1()
            .ok_or(ProtocolError::MissingUnionBody)?;
        strict_table(&body._tab, "PayloadFragmentV1", 10, payload)?;
        let transfer_id = body
            .transfer_id()
            .ok_or(ProtocolError::MissingRequiredField {
                table: "PayloadFragmentV1",
                field: "transfer_id",
            })?
            .to_owned();
        let digest = body
            .payload_sha256()
            .ok_or(ProtocolError::MissingRequiredField {
                table: "PayloadFragmentV1",
                field: "payload_sha256",
            })?
            .bytes();
        let chunk = body
            .chunk()
            .ok_or(ProtocolError::MissingRequiredField {
                table: "PayloadFragmentV1",
                field: "chunk",
            })?
            .bytes();
        if digest.len() != 32 {
            return Err(ProtocolError::InvalidDigestLength {
                expected: 32,
                actual: digest.len(),
            });
        }
        let mut payload_sha256 = [0u8; 32];
        payload_sha256.copy_from_slice(digest);
        let fragment = PayloadFragment {
            transfer_id,
            total_bytes: body.total_bytes(),
            payload_offset: body.payload_offset(),
            chunk_index: body.chunk_index(),
            chunk_count: body.chunk_count(),
            payload_sha256,
            chunk: chunk.to_vec(),
            operation: validate_live_operation(body.operation().0)?,
            direction: validate_direction(body.direction().0)?,
            schema_version: body.schema_version(),
        };
        validate_payload_fragment(&fragment)?;
        ensure_canonical_payload(payload, &encode_payload_fragment(&fragment)?)?;
        Ok(fragment)
    })
}

fn validate_live_operation(value: u16) -> Result<LiveOperation, ProtocolError> {
    if value > LiveOperation::ENUM_MAX {
        return Err(ProtocolError::UnknownLiveOperation(value));
    }
    Ok(LiveOperation(value))
}

fn validate_direction(value: u8) -> Result<FrameDirection, ProtocolError> {
    if value > FrameDirection::ENUM_MAX {
        return Err(ProtocolError::UnknownFrameDirection(value));
    }
    Ok(FrameDirection(value))
}

fn finish_envelope(
    builder: &mut FlatBufferBuilder<'_>,
    body_type: MessageBody,
    body: flatbuffers::WIPOffset<flatbuffers::UnionWIPOffset>,
    kind: MessageKind,
    output: &mut Vec<u8>,
) -> Result<(), ProtocolError> {
    let envelope = ProtocolEnvelope::create(
        builder,
        &ProtocolEnvelopeArgs {
            body_type,
            body: Some(body),
        },
    );
    finish_protocol_envelope_buffer(builder, envelope);
    let payload = builder.finished_data();
    if kind == MessageKind::SmallFrame && payload.len() > MAX_SMALL_FRAME_PAYLOAD_BYTES {
        return Err(ProtocolError::SmallFramePayloadTooLarge {
            actual: payload.len(),
            maximum: MAX_SMALL_FRAME_PAYLOAD_BYTES,
        });
    }
    append_wire_frame(kind, payload, output)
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
        .try_reserve(wire_length)
        .map_err(|_| ProtocolError::LengthOverflow)?;
    output.extend_from_slice(FRAME_MAGIC);
    output.extend_from_slice(
        &u16::try_from(ABI_VERSION)
            .map_err(|_| ProtocolError::LengthOverflow)?
            .to_le_bytes(),
    );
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
    let (actual_kind, declared) = parse_frame_header(bytes)?;
    if declared > maximum_payload {
        return Err(ProtocolError::FrameTooLarge {
            maximum: maximum_payload,
            actual: declared,
        });
    }
    let actual = bytes
        .len()
        .checked_sub(FRAME_HEADER_BYTES)
        .ok_or(ProtocolError::LengthOverflow)?;
    if actual != declared {
        return Err(ProtocolError::FrameLengthMismatch { declared, actual });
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
    let (kind, declared) = parse_frame_header(bytes)?;
    let maximum = maximum_encoded_bytes(kind);
    if declared > maximum {
        return Err(ProtocolError::FrameTooLarge {
            maximum,
            actual: declared,
        });
    }
    let actual = bytes
        .len()
        .checked_sub(FRAME_HEADER_BYTES)
        .ok_or(ProtocolError::LengthOverflow)?;
    if actual != declared {
        return Err(ProtocolError::FrameLengthMismatch { declared, actual });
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
    let abi = u32::from(read_u16_le(bytes, 4));
    if abi != ABI_VERSION {
        return Err(ProtocolError::UnsupportedAbi {
            expected: ABI_VERSION,
            actual: abi,
        });
    }
    let schema = read_u16_le(bytes, 6);
    if schema != SCHEMA_VERSION {
        return Err(ProtocolError::UnsupportedSchema {
            expected: SCHEMA_VERSION,
            actual: schema,
        });
    }
    let kind = parse_message_kind(read_u16_le(bytes, 8))?;
    let flags = read_u16_le(bytes, 10);
    if flags != 0 {
        return Err(ProtocolError::NonZeroFrameFlags(flags));
    }
    Ok((
        kind,
        usize::try_from(read_u32_le(bytes, 12)).map_err(|_| ProtocolError::LengthOverflow)?,
    ))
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
        max_depth: 64,
        max_tables: payload.len().saturating_mul(2).max(256),
        max_apparent_size: payload.len().saturating_mul(64).max(1024),
        ignore_missing_null_terminator: false,
    };
    root_as_protocol_envelope_with_opts(&options, payload).map_err(ProtocolError::InvalidFlatBuffer)
}

fn guard_flatbuffer_decode<T>(
    diagnostic: &'static str,
    decode: impl FnOnce() -> Result<T, ProtocolError>,
) -> Result<T, ProtocolError> {
    catch_unwind(AssertUnwindSafe(decode))
        .unwrap_or(Err(ProtocolError::MalformedBufferLayout(diagnostic)))
}

fn ensure_canonical_payload(payload: &[u8], encoded_frame: &[u8]) -> Result<(), ProtocolError> {
    if encoded_frame
        .get(FRAME_HEADER_BYTES..)
        .ok_or(ProtocolError::MalformedBufferLayout(
            "canonical frame header",
        ))?
        != payload
    {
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
    name: &'static str,
    expected: usize,
    payload: &[u8],
) -> Result<(), ProtocolError> {
    let actual = table.vtable().num_fields();
    if actual > expected {
        return Err(ProtocolError::UnknownTableFields {
            table: name,
            expected,
            actual,
        });
    }
    let vtable = table.vtable();
    let bytes = vtable.as_bytes();
    let start = bytes.as_ptr() as usize;
    let payload_start = payload.as_ptr() as usize;
    if start < payload_start
        || start.saturating_add(bytes.len()) > payload_start.saturating_add(payload.len())
    {
        return Err(ProtocolError::MalformedBufferLayout(
            "vtable outside payload",
        ));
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
