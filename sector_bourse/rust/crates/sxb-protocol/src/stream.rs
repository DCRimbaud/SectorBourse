//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-protocol/src/stream.rs
//! Crate：sxb-protocol
//!
//! 职责：
//!   在现有 16 字节 SXBP wire 帧之外增加固定的 4 字节大端长度前缀，把完整 SXBP 帧作为可增量
//!   解析的字节流帧；提供单帧编解码、向调用方缓冲追加帧，以及支持任意切片喂入的流解码器。
//!
//! 边界与不变量：
//!   每个流帧由 4 字节大端长度 N 和紧随其后的 N 字节完整 SXBP 帧组成，N 必须非零且只描述包含
//!   单个 `ProtocolEnvelope` 的完整 SXBP 帧。N 的上限只来自调用方显式传入的传输边界，没有内置
//!   业务容量默认值；解码器在读到长度前缀后先检查零长度和上限，再按实际到达字节增长缓存，
//!   不按声明长度预分配。任意截断、超限、尾随字节、损坏 SXBP 帧或非法 envelope 均 fail-closed；
//!   增量解码器出错后进入 poisoned 状态，必须显式 `reset` 才能继续。
//!
//! 失败与生命周期：
//!   `feed` 只在返回前复制调用方切片，不保留借用，调用方可在返回后复用输入缓冲。`finish`
//!   消费解码器并拒绝未完成前缀或未收齐载荷。`write_stream_frame` 失败时保持输出缓冲原有内容不变。
//!
//! 已知风险：
//!   当前字节流分帧只在 Rust crate 内验证，尚未接入跨语言传输或生产 ABI；调用方必须按真实
//!   传输通道选择并执行显式帧上限。
//!
//! 最近修改：2026-12-20 15:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::codec::write_envelope_frame;
use crate::{decode_envelope, Envelope, ProtocolError};

/// 字节流帧的大端长度前缀字节数。
pub const STREAM_LENGTH_PREFIX_BYTES: usize = 4;

/// 把一个协议 envelope 编码为长度前缀字节流帧。
///
/// 前缀值等于紧随其后的完整 SXBP 帧字节数；该帧固定包含一个 `ProtocolEnvelope`。编码端不应用
/// 传输上限，解码端必须由调用方显式配置 `maximum_frame_bytes`。
pub fn encode_stream_frame(envelope: &Envelope) -> Result<Vec<u8>, ProtocolError> {
    let mut output = Vec::new();
    write_stream_frame(envelope, &mut output)?;
    Ok(output)
}

/// 把一个长度前缀字节流帧追加到调用方缓冲。
///
/// 前缀值为紧随其后完整 SXBP 帧的 4 字节大端无符号整数。若 envelope 校验或长度转换失败，
/// 返回错误且不改变 `output` 原有内容。
pub fn write_stream_frame(envelope: &Envelope, output: &mut Vec<u8>) -> Result<(), ProtocolError> {
    let start = output.len();
    let prefix_end = start
        .checked_add(STREAM_LENGTH_PREFIX_BYTES)
        .ok_or(ProtocolError::LengthOverflow)?;
    output
        .try_reserve(STREAM_LENGTH_PREFIX_BYTES)
        .map_err(|_| ProtocolError::LengthOverflow)?;
    output.extend_from_slice(&[0u8; STREAM_LENGTH_PREFIX_BYTES]);

    if let Err(error) = write_envelope_frame(envelope, output) {
        output.truncate(start);
        return Err(error);
    }

    let frame_length = match output.len().checked_sub(prefix_end) {
        Some(length) => length,
        None => {
            output.truncate(start);
            return Err(ProtocolError::LengthOverflow);
        }
    };
    if frame_length == 0 {
        output.truncate(start);
        return Err(ProtocolError::EmptyStreamFrame);
    }
    let frame_length_u32 = match u32::try_from(frame_length) {
        Ok(length) => length,
        Err(_) => {
            output.truncate(start);
            return Err(ProtocolError::LengthOverflow);
        }
    };
    let Some(prefix) = output.get_mut(start..prefix_end) else {
        output.truncate(start);
        return Err(ProtocolError::LengthOverflow);
    };
    prefix.copy_from_slice(&frame_length_u32.to_be_bytes());
    Ok(())
}

/// 严格解码恰好一个长度前缀字节流帧。
///
/// `maximum_frame_bytes` 是调用方为本传输通道设置的完整 SXBP 帧字节上限，不包含 4 字节前缀；
/// API 不提供默认值。声明长度超过该值时会在检查载荷完整性前立即返回错误。声明帧之后仍有任何
/// 字节都会作为尾随数据拒绝。
pub fn decode_stream_frame(
    bytes: &[u8],
    maximum_frame_bytes: usize,
) -> Result<Envelope, ProtocolError> {
    if bytes.len() < STREAM_LENGTH_PREFIX_BYTES {
        return Err(ProtocolError::IncompleteStreamLengthPrefix {
            actual: bytes.len(),
        });
    }
    let Some(prefix_bytes) = bytes.get(..STREAM_LENGTH_PREFIX_BYTES) else {
        return Err(ProtocolError::LengthOverflow);
    };
    let mut prefix = [0u8; STREAM_LENGTH_PREFIX_BYTES];
    prefix.copy_from_slice(prefix_bytes);
    let declared_u32 = u32::from_be_bytes(prefix);
    let declared = usize::try_from(declared_u32).map_err(|_| ProtocolError::LengthOverflow)?;
    if declared == 0 {
        return Err(ProtocolError::EmptyStreamFrame);
    }
    if declared > maximum_frame_bytes {
        return Err(ProtocolError::StreamFrameTooLarge {
            declared,
            maximum: maximum_frame_bytes,
        });
    }

    let actual = bytes
        .len()
        .checked_sub(STREAM_LENGTH_PREFIX_BYTES)
        .ok_or(ProtocolError::LengthOverflow)?;
    if actual < declared {
        return Err(ProtocolError::TruncatedStreamFrame {
            declared,
            received: actual,
        });
    }
    if actual > declared {
        return Err(ProtocolError::TrailingStreamBytes {
            expected: declared,
            actual,
        });
    }
    let frame_end = STREAM_LENGTH_PREFIX_BYTES
        .checked_add(declared)
        .ok_or(ProtocolError::LengthOverflow)?;
    let frame = bytes
        .get(STREAM_LENGTH_PREFIX_BYTES..frame_end)
        .ok_or(ProtocolError::LengthOverflow)?;
    decode_envelope(frame)
}

/// 一次解码整个字节流中的零个或多个完整帧，并拒绝残留的截断前缀或截断帧。
///
/// `maximum_frame_bytes` 与 `decode_stream_frame` 相同，只作为调用方显式传输边界。空输入返回空
/// 列表；任何未形成完整流帧的尾随字节都会在结束时失败。
pub fn decode_stream_frames(
    bytes: &[u8],
    maximum_frame_bytes: usize,
) -> Result<Vec<Envelope>, ProtocolError> {
    let mut decoder = StreamDecoder::new(maximum_frame_bytes);
    let frames = decoder.feed(bytes)?;
    decoder.finish()?;
    Ok(frames)
}

/// 支持任意切片边界的增量长度前缀流帧解码器。
#[derive(Debug)]
pub struct StreamDecoder {
    maximum_frame_bytes: usize,
    prefix: [u8; STREAM_LENGTH_PREFIX_BYTES],
    prefix_len: usize,
    declared_frame_bytes: Option<usize>,
    frame_buffer: Vec<u8>,
    failed: bool,
}

impl StreamDecoder {
    /// 使用调用方显式提供的单帧传输上限创建解码器。
    ///
    /// 上限只计算长度前缀之后的完整 SXBP 帧字节数，不包含 4 字节前缀。构造器不提供默认值，
    /// 也不设置固定业务容量上限。
    #[must_use]
    pub const fn new(maximum_frame_bytes: usize) -> Self {
        Self {
            maximum_frame_bytes,
            prefix: [0u8; STREAM_LENGTH_PREFIX_BYTES],
            prefix_len: 0,
            declared_frame_bytes: None,
            frame_buffer: Vec::new(),
            failed: false,
        }
    }

    /// 返回调用方配置的完整 SXBP 帧字节上限。
    #[must_use]
    pub const fn maximum_frame_bytes(&self) -> usize {
        self.maximum_frame_bytes
    }

    /// 返回当前尚未完成的长度前缀和帧载荷字节总数。
    #[must_use]
    pub fn buffered_bytes(&self) -> usize {
        self.prefix_len.saturating_add(self.frame_buffer.len())
    }

    /// 清空未完成状态并解除 poisoned 状态，保留已分配的载荷缓冲容量。
    pub fn reset(&mut self) {
        self.prefix = [0u8; STREAM_LENGTH_PREFIX_BYTES];
        self.prefix_len = 0;
        self.declared_frame_bytes = None;
        self.frame_buffer.clear();
        self.failed = false;
    }

    /// 喂入任意长度切片并返回本次调用完成的全部 envelope。
    ///
    /// 解码器在返回前复制输入，调用方可立即复用输入缓冲。一次调用可以完成此前缓存的帧并继续
    /// 解析同一切片中的多个帧；未完整前缀或未收齐载荷不报错，留给后续 `feed` 补齐。读到声明长度
    /// 后会先检查零长度和 `maximum_frame_bytes`，再且仅再按本次实际到达的载荷字节增长缓存。
    ///
    /// 遇到任何协议错误后解码器进入 poisoned 状态，后续 `feed` 返回 `StreamDecoderPoisoned`；
    /// 调用方必须先显式 `reset` 才能开始新流。
    pub fn feed(&mut self, input: &[u8]) -> Result<Vec<Envelope>, ProtocolError> {
        if self.failed {
            return Err(ProtocolError::StreamDecoderPoisoned);
        }

        let mut decoded = Vec::new();
        let mut cursor = 0usize;
        while cursor < input.len() {
            if self.declared_frame_bytes.is_none() {
                let prefix_remaining = STREAM_LENGTH_PREFIX_BYTES.saturating_sub(self.prefix_len);
                let input_remaining = input.len().saturating_sub(cursor);
                let take = prefix_remaining.min(input_remaining);
                let input_end = match cursor.checked_add(take) {
                    Some(value) => value,
                    None => return self.fail_with(ProtocolError::LengthOverflow),
                };
                let Some(input_chunk) = input.get(cursor..input_end) else {
                    return self.fail_with(ProtocolError::LengthOverflow);
                };
                let prefix_end = match self.prefix_len.checked_add(take) {
                    Some(value) => value,
                    None => return self.fail_with(ProtocolError::LengthOverflow),
                };
                let Some(prefix_slot) = self.prefix.get_mut(self.prefix_len..prefix_end) else {
                    return self.fail_with(ProtocolError::LengthOverflow);
                };
                prefix_slot.copy_from_slice(input_chunk);
                self.prefix_len = prefix_end;
                cursor = input_end;
                if self.prefix_len < STREAM_LENGTH_PREFIX_BYTES {
                    break;
                }
                if let Err(error) = self.begin_declared_frame() {
                    self.fail();
                    return Err(error);
                }
            }

            let Some(declared) = self.declared_frame_bytes else {
                return self.fail_with(ProtocolError::LengthOverflow);
            };
            if self.frame_buffer.len() == declared {
                self.decode_buffered_frame(&mut decoded)?;
                continue;
            }
            if self.frame_buffer.len() > declared {
                return self.fail_with(ProtocolError::LengthOverflow);
            }

            let needed = declared.saturating_sub(self.frame_buffer.len());
            let input_remaining = input.len().saturating_sub(cursor);
            let take = needed.min(input_remaining);
            if take != 0 {
                let input_end = match cursor.checked_add(take) {
                    Some(value) => value,
                    None => return self.fail_with(ProtocolError::LengthOverflow),
                };
                let Some(input_chunk) = input.get(cursor..input_end) else {
                    return self.fail_with(ProtocolError::LengthOverflow);
                };
                self.frame_buffer.extend_from_slice(input_chunk);
                cursor = input_end;
            }
            if self.frame_buffer.len() == declared {
                self.decode_buffered_frame(&mut decoded)?;
            } else {
                break;
            }
        }
        Ok(decoded)
    }

    /// 结束当前流并拒绝未完成的长度前缀或截断帧。
    ///
    /// 正常完成返回 `Ok(())`；此前 `feed` 已失败时返回 `StreamDecoderPoisoned`。
    pub fn finish(self) -> Result<(), ProtocolError> {
        if self.failed {
            return Err(ProtocolError::StreamDecoderPoisoned);
        }
        if let Some(declared) = self.declared_frame_bytes {
            return Err(ProtocolError::TruncatedStreamFrame {
                declared,
                received: self.frame_buffer.len(),
            });
        }
        if self.prefix_len != 0 {
            return Err(ProtocolError::IncompleteStreamLengthPrefix {
                actual: self.prefix_len,
            });
        }
        Ok(())
    }

    fn begin_declared_frame(&mut self) -> Result<(), ProtocolError> {
        let declared_u32 = u32::from_be_bytes(self.prefix);
        let declared = usize::try_from(declared_u32).map_err(|_| ProtocolError::LengthOverflow)?;
        if declared == 0 {
            return Err(ProtocolError::EmptyStreamFrame);
        }
        if declared > self.maximum_frame_bytes {
            return Err(ProtocolError::StreamFrameTooLarge {
                declared,
                maximum: self.maximum_frame_bytes,
            });
        }
        self.declared_frame_bytes = Some(declared);
        Ok(())
    }

    fn decode_buffered_frame(&mut self, decoded: &mut Vec<Envelope>) -> Result<(), ProtocolError> {
        match decode_envelope(&self.frame_buffer) {
            Ok(envelope) => {
                decoded.push(envelope);
                self.frame_buffer.clear();
                self.prefix = [0u8; STREAM_LENGTH_PREFIX_BYTES];
                self.prefix_len = 0;
                self.declared_frame_bytes = None;
                Ok(())
            }
            Err(error) => self.fail_with(error),
        }
    }

    fn fail(&mut self) {
        self.prefix = [0u8; STREAM_LENGTH_PREFIX_BYTES];
        self.prefix_len = 0;
        self.declared_frame_bytes = None;
        self.frame_buffer.clear();
        self.failed = true;
    }

    fn fail_with<T>(&mut self, error: ProtocolError) -> Result<T, ProtocolError> {
        self.fail();
        Err(error)
    }
}

#[cfg(test)]
mod tests {
    use super::{
        decode_stream_frame, decode_stream_frames, encode_stream_frame, write_stream_frame,
        StreamDecoder, STREAM_LENGTH_PREFIX_BYTES,
    };
    use crate::codec::FRAME_HEADER_BYTES;
    use crate::{
        decode_envelope, Envelope, Handshake, PayloadFragment, ProtocolError, ReadOnlyMarketQuote,
        SmallFrame, BUILD_ID,
    };
    use flatbuffers::InvalidFlatbuffer;

    fn sample_small_frame() -> SmallFrame {
        let body = crate::OperationRequestLowT::SxbOp008CloseRequestV1(Box::default());
        SmallFrame {
            message_id: 0x0102_0304_0506_0708,
            correlation_id: 0x1112_1314_1516_1718,
            kind: 7,
            flags: 0,
            operation: crate::LiveOperation::CLOSE,
            direction: crate::FrameDirection::Request,
            schema_version: u32::from(crate::SCHEMA_VERSION),
            request: Some(Box::new(crate::RequestEnvelopeV1T {
                schema_version: u32::from(crate::SCHEMA_VERSION),
                operation: crate::LiveOperation::CLOSE,
                operation_context: None,
                diagnostic_session_handle_id: 0,
                body,
                high_body: crate::OperationRequestHighT::NONE,
            })),
            response: None,
        }
    }

    fn sample_quote() -> ReadOnlyMarketQuote {
        let mut quote_hash = [0u8; 32];
        for (index, byte) in quote_hash.iter_mut().enumerate() {
            *byte = u8::try_from(index.saturating_add(0x20)).unwrap_or(0);
        }
        ReadOnlyMarketQuote {
            instrument_id: "equity:stream".to_owned(),
            game_day: 17,
            state_generation: 91,
            best_bid_minor_units: 1_500,
            best_ask_minor_units: 1_520,
            last_price_minor_units: 1_510,
            quote_hash,
        }
    }

    fn sample_fragment() -> PayloadFragment {
        PayloadFragment {
            transfer_id: "stream-transfer-001".to_owned(),
            total_bytes: 37,
            payload_offset: 0,
            chunk_index: 0,
            chunk_count: 1,
            payload_sha256: [0x44; 32],
            chunk: vec![0x33; 37],
            operation: crate::LiveOperation::CLOSE,
            direction: crate::FrameDirection::Request,
            schema_version: u32::from(crate::SCHEMA_VERSION),
        }
    }

    fn sample_envelopes() -> Vec<Envelope> {
        vec![
            Envelope::Handshake(Handshake::fixed()),
            Envelope::SmallFrame(Box::new(sample_small_frame())),
            Envelope::PayloadFragment(sample_fragment()),
            Envelope::ReadOnlyMarketQuote(sample_quote()),
        ]
    }

    fn encoded_stream(envelope: &Envelope) -> Vec<u8> {
        let result = encode_stream_frame(envelope);
        assert!(result.is_ok(), "stream encode failed: {result:?}");
        result.unwrap_or_default()
    }

    fn feed_ok(decoder: &mut StreamDecoder, input: &[u8]) -> Vec<Envelope> {
        let result = decoder.feed(input);
        assert!(result.is_ok(), "stream feed failed: {result:?}");
        result.unwrap_or_default()
    }

    fn decode_one_ok(bytes: &[u8], maximum_frame_bytes: usize) -> Envelope {
        let result = decode_stream_frame(bytes, maximum_frame_bytes);
        assert!(result.is_ok(), "stream decode failed: {result:?}");
        match result {
            Ok(envelope) => envelope,
            Err(_) => Envelope::Handshake(Handshake::fixed()),
        }
    }

    fn read_u16_le(bytes: &[u8], offset: usize) -> Option<u16> {
        let end = offset.checked_add(2)?;
        let slice = bytes.get(offset..end)?;
        Some(u16::from_le_bytes([slice[0], slice[1]]))
    }

    fn read_u32_le(bytes: &[u8], offset: usize) -> Option<u32> {
        let end = offset.checked_add(4)?;
        let slice = bytes.get(offset..end)?;
        Some(u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
    }

    fn read_i32_le(bytes: &[u8], offset: usize) -> Option<i32> {
        let end = offset.checked_add(4)?;
        let slice = bytes.get(offset..end)?;
        Some(i32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
    }

    fn body_type_offset(payload: &[u8]) -> Option<usize> {
        let root_table = usize::try_from(read_u32_le(payload, 0)?).ok()?;
        let soffset = read_i32_le(payload, root_table)?;
        let vtable_position = if soffset >= 0 {
            root_table.checked_sub(usize::try_from(soffset).ok()?)?
        } else {
            root_table.checked_add(usize::try_from(soffset.unsigned_abs()).ok()?)?
        };
        let entry_position = vtable_position.checked_add(4)?;
        let field_offset = usize::from(read_u16_le(payload, entry_position)?);
        if field_offset == 0 {
            return None;
        }
        root_table.checked_add(field_offset)
    }

    #[test]
    fn all_four_envelopes_roundtrip_through_stream_framing() {
        for envelope in sample_envelopes() {
            let wire_result = crate::encode_envelope(&envelope);
            assert!(wire_result.is_ok());
            let Ok(wire) = wire_result else {
                return;
            };
            assert_eq!(decode_envelope(&wire), Ok(envelope.clone()));

            let stream = encoded_stream(&envelope);
            let wire_length = u32::try_from(wire.len()).unwrap_or(u32::MAX);
            assert!(stream.starts_with(&wire_length.to_be_bytes()));
            assert_eq!(
                stream.get(STREAM_LENGTH_PREFIX_BYTES..),
                Some(wire.as_slice())
            );
            assert_eq!(decode_one_ok(&stream, stream.len()), envelope);
        }
    }

    #[test]
    fn every_two_way_split_roundtrips_all_messages() {
        for envelope in sample_envelopes() {
            let stream = encoded_stream(&envelope);
            let maximum = stream.len();
            for split in 0..=stream.len() {
                let Some(first) = stream.get(..split) else {
                    continue;
                };
                let Some(second) = stream.get(split..) else {
                    continue;
                };
                let mut decoder = StreamDecoder::new(maximum);
                let mut frames = feed_ok(&mut decoder, first);
                frames.extend(feed_ok(&mut decoder, second));
                assert!(decoder.finish().is_ok());
                assert_eq!(frames, vec![envelope.clone()]);
            }
        }
    }

    #[test]
    fn single_byte_feed_and_one_feed_multiple_frames() {
        let envelopes = sample_envelopes();
        let mut concatenated = Vec::new();
        for envelope in &envelopes {
            concatenated.extend_from_slice(&encoded_stream(envelope));
        }

        let maximum = concatenated.len();
        let all_at_once = decode_stream_frames(&concatenated, maximum);
        assert_eq!(all_at_once, Ok(envelopes.clone()));

        let mut decoder = StreamDecoder::new(maximum);
        let mut decoded = Vec::new();
        let mut byte = [0u8; 1];
        for &value in &concatenated {
            byte[0] = value;
            let mut current = feed_ok(&mut decoder, &byte);
            decoded.append(&mut current);
        }
        assert!(decoder.finish().is_ok());
        assert_eq!(decoded, envelopes);

        let mut trailing = concatenated;
        trailing.push(0x7f);
        assert!(matches!(
            decode_stream_frames(&trailing, maximum),
            Err(ProtocolError::IncompleteStreamLengthPrefix { actual: 1 })
        ));
    }

    #[test]
    fn caller_input_and_decoder_buffers_are_reusable() {
        let envelope = Envelope::SmallFrame(Box::new(sample_small_frame()));
        let stream = encoded_stream(&envelope);
        let mut decoder = StreamDecoder::new(stream.len());
        let mut decoded = Vec::new();
        let mut scratch = [0u8; 7];

        for chunk in stream.chunks(7) {
            let Some(target) = scratch.get_mut(..chunk.len()) else {
                continue;
            };
            target.copy_from_slice(chunk);
            let mut current = feed_ok(&mut decoder, target);
            scratch.fill(0xee);
            decoded.append(&mut current);
        }
        assert!(decoder.finish().is_ok());
        assert_eq!(decoded, vec![envelope.clone()]);

        let mut reusable = StreamDecoder::new(stream.len());
        let half = stream.len().div_ceil(2);
        let Some(first) = stream.get(..half) else {
            return;
        };
        let _ = feed_ok(&mut reusable, first);
        let capacity = reusable.frame_buffer.capacity();
        assert!(capacity > 0);
        reusable.reset();
        assert_eq!(reusable.frame_buffer.capacity(), capacity);
        assert_eq!(feed_ok(&mut reusable, &stream), vec![envelope]);
        assert!(reusable.finish().is_ok());
    }

    #[test]
    fn zero_length_and_oversized_frames_fail_before_buffering_payload() {
        let zero = [0u8; STREAM_LENGTH_PREFIX_BYTES];
        assert_eq!(
            decode_stream_frame(&zero, 1024),
            Err(ProtocolError::EmptyStreamFrame)
        );

        let mut zero_decoder = StreamDecoder::new(1024);
        assert_eq!(
            zero_decoder.feed(&zero),
            Err(ProtocolError::EmptyStreamFrame)
        );
        assert_eq!(zero_decoder.buffered_bytes(), 0);
        assert_eq!(
            zero_decoder.feed(&zero),
            Err(ProtocolError::StreamDecoderPoisoned)
        );
        zero_decoder.reset();
        assert_eq!(
            zero_decoder.feed(&zero),
            Err(ProtocolError::EmptyStreamFrame)
        );

        let declared = 1_000_000usize;
        let maximum = 64usize;
        let prefix = u32::try_from(declared).unwrap_or(u32::MAX).to_be_bytes();
        assert_eq!(
            decode_stream_frame(&prefix, maximum),
            Err(ProtocolError::StreamFrameTooLarge { declared, maximum })
        );

        let mut combined = prefix.to_vec();
        combined.extend_from_slice(&[0x55; 32]);
        let mut decoder = StreamDecoder::new(maximum);
        assert_eq!(
            decoder.feed(&combined),
            Err(ProtocolError::StreamFrameTooLarge { declared, maximum })
        );
        assert_eq!(decoder.buffered_bytes(), 0);
        assert_eq!(decoder.frame_buffer.capacity(), 0);
        assert_eq!(decoder.feed(&[]), Err(ProtocolError::StreamDecoderPoisoned));
    }

    #[test]
    fn truncated_frame_waits_for_remaining_bytes_and_finish_rejects_partial_input() {
        let envelope = Envelope::PayloadFragment(sample_fragment());
        let stream = encoded_stream(&envelope);
        let split = stream.len().div_ceil(2);
        let Some(first) = stream.get(..split) else {
            return;
        };
        let Some(second) = stream.get(split..) else {
            return;
        };

        let mut decoder = StreamDecoder::new(stream.len());
        assert!(feed_ok(&mut decoder, first).is_empty());
        assert!(decoder.buffered_bytes() > 0);
        assert_eq!(feed_ok(&mut decoder, second), vec![envelope]);
        assert!(decoder.finish().is_ok());

        let declared = stream.len().saturating_sub(STREAM_LENGTH_PREFIX_BYTES);
        assert_eq!(
            decode_stream_frame(first, stream.len()),
            Err(ProtocolError::TruncatedStreamFrame {
                declared,
                received: first.len().saturating_sub(STREAM_LENGTH_PREFIX_BYTES),
            })
        );
        assert_eq!(
            decode_stream_frame(&[], stream.len()),
            Err(ProtocolError::IncompleteStreamLengthPrefix { actual: 0 })
        );

        let Some(two_prefix_bytes) = stream.get(..2) else {
            return;
        };
        let mut prefix_decoder = StreamDecoder::new(stream.len());
        assert!(feed_ok(&mut prefix_decoder, two_prefix_bytes).is_empty());
        assert_eq!(
            prefix_decoder.finish(),
            Err(ProtocolError::IncompleteStreamLengthPrefix { actual: 2 })
        );

        let mut truncated_decoder = StreamDecoder::new(stream.len());
        assert!(feed_ok(&mut truncated_decoder, first).is_empty());
        let received = first.len().saturating_sub(STREAM_LENGTH_PREFIX_BYTES);
        assert_eq!(
            truncated_decoder.finish(),
            Err(ProtocolError::TruncatedStreamFrame { declared, received })
        );
    }

    #[test]
    fn corrupt_envelopes_and_trailing_data_fail_closed() {
        let envelope = Envelope::SmallFrame(Box::new(sample_small_frame()));
        let stream = encoded_stream(&envelope);
        let maximum = stream.len();

        let mut bad_magic = stream.clone();
        if let Some(slice) = bad_magic.get_mut(4..8) {
            slice.copy_from_slice(b"XXXX");
        }
        assert_eq!(
            decode_stream_frame(&bad_magic, maximum),
            Err(ProtocolError::InvalidFrameMagic)
        );

        let mut unknown_kind = stream.clone();
        let kind_offset = STREAM_LENGTH_PREFIX_BYTES.saturating_add(8);
        if let Some(slice) = unknown_kind.get_mut(kind_offset..kind_offset.saturating_add(2)) {
            slice.copy_from_slice(&99u16.to_le_bytes());
        }
        assert_eq!(
            decode_stream_frame(&unknown_kind, maximum),
            Err(ProtocolError::UnknownFrameKind(99))
        );

        let mut bad_identifier = stream.clone();
        let identifier_offset = STREAM_LENGTH_PREFIX_BYTES
            .saturating_add(FRAME_HEADER_BYTES)
            .saturating_add(4);
        if let Some(byte) = bad_identifier.get_mut(identifier_offset) {
            *byte = b'X';
        }
        assert_eq!(
            decode_stream_frame(&bad_identifier, maximum),
            Err(ProtocolError::InvalidFileIdentifier)
        );

        let mut trailing = stream.clone();
        trailing.push(0x7f);
        assert_eq!(
            decode_stream_frame(&trailing, maximum),
            Err(ProtocolError::TrailingStreamBytes {
                expected: stream.len().saturating_sub(STREAM_LENGTH_PREFIX_BYTES),
                actual: trailing.len().saturating_sub(STREAM_LENGTH_PREFIX_BYTES),
            })
        );

        let mut unreferenced = stream;
        unreferenced.push(0x7f);
        let new_frame_length = u32::try_from(
            unreferenced
                .len()
                .saturating_sub(STREAM_LENGTH_PREFIX_BYTES),
        )
        .unwrap_or(u32::MAX);
        if let Some(prefix) = unreferenced.get_mut(..STREAM_LENGTH_PREFIX_BYTES) {
            prefix.copy_from_slice(&new_frame_length.to_be_bytes());
        }
        let inner_payload_length = u32::try_from(
            unreferenced
                .len()
                .saturating_sub(STREAM_LENGTH_PREFIX_BYTES)
                .saturating_sub(FRAME_HEADER_BYTES),
        )
        .unwrap_or(u32::MAX);
        let inner_length_offset = STREAM_LENGTH_PREFIX_BYTES.saturating_add(12);
        if let Some(length_field) =
            unreferenced.get_mut(inner_length_offset..inner_length_offset.saturating_add(4))
        {
            length_field.copy_from_slice(&inner_payload_length.to_le_bytes());
        }
        assert!(matches!(
            decode_stream_frame(&unreferenced, unreferenced.len()),
            Err(ProtocolError::NonCanonicalFlatBufferEncoding)
        ));
    }

    #[test]
    fn invalid_utf8_and_unknown_union_enum_fail_closed() {
        let handshake = Envelope::Handshake(Handshake::fixed());
        let mut invalid_utf8 = encoded_stream(&handshake);
        let payload_start = STREAM_LENGTH_PREFIX_BYTES.saturating_add(FRAME_HEADER_BYTES);
        let Some(payload) = invalid_utf8.get(payload_start..) else {
            return;
        };
        let Some(build_id_offset) = payload
            .windows(BUILD_ID.len())
            .position(|window| window == BUILD_ID.as_bytes())
        else {
            return;
        };
        let target = payload_start.saturating_add(build_id_offset);
        if let Some(byte) = invalid_utf8.get_mut(target) {
            *byte = 0xff;
        }
        assert!(matches!(
            decode_stream_frame(&invalid_utf8, invalid_utf8.len()),
            Err(ProtocolError::InvalidFlatBuffer(
                InvalidFlatbuffer::Utf8Error { .. }
            ))
        ));

        let small_frame = Envelope::SmallFrame(Box::new(sample_small_frame()));
        let mut unknown_union = encoded_stream(&small_frame);
        let Some(payload) = unknown_union.get(payload_start..) else {
            return;
        };
        let Some(union_offset) = body_type_offset(payload) else {
            return;
        };
        let target = payload_start.saturating_add(union_offset);
        if let Some(byte) = unknown_union.get_mut(target) {
            *byte = 99;
        }
        assert_eq!(
            decode_stream_frame(&unknown_union, unknown_union.len()),
            Err(ProtocolError::UnknownUnionType(99))
        );
    }

    #[test]
    fn write_stream_frame_appends_complete_frame_and_is_atomic_on_error() {
        let envelope = Envelope::SmallFrame(Box::new(sample_small_frame()));
        let expected = encoded_stream(&envelope);
        let mut output = vec![0xaa, 0xbb];
        let original = output.clone();

        assert!(write_stream_frame(&envelope, &mut output).is_ok());
        assert_eq!(output.get(..2), Some(original.as_slice()));
        assert_eq!(output.get(2..), Some(expected.as_slice()));

        let content_before = output.clone();
        let invalid = Envelope::SmallFrame(Box::new(SmallFrame {
            flags: 1,
            ..sample_small_frame()
        }));
        assert!(matches!(
            write_stream_frame(&invalid, &mut output),
            Err(ProtocolError::SmallFrameFlagsNotZero { actual: 1 })
        ));
        assert_eq!(output, content_before);
    }
}
