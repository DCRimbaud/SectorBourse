//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-protocol/tests/stream_corruption_properties.rs
//! Crate：sxb-protocol
//!
//! 职责：
//!   通过公开增量流编码与解码 API 对四种协议信封执行固定 seed 的多帧分块重放、
//!   逐字节单比特翻转、确定种子插入/删除/替换和全边界截断性质测试。
//!
//! 边界与不变量：
//!   测试只持有内存字节，不访问生产 ABI、JNI、存档、游戏生命周期或共享文档；任何被
//!   解码器接受的变异输入都必须能按同一规范帧重新编码为完全相同的字节，禁止忽略填充、
//!   重复字段、长度偏差或未知内容后返回成功。
//!
//! 失败与恢复：
//!   所有 panic 都转换为携带固定 seed、操作、偏移、字节长度和 SHA-256 的失败信息；
//!   每个异常帧必须返回明确错误，或仅返回协议模型且继续受规范重编码约束。
//!
//! 已知风险：
//!   本测试证明 Rust 解码器的确定性 fail-closed 与规范闭合，不替代跨语言 JNI
//!   传输、真实 JNI 分配、宿主线程或实机网络恢复验证。
//!
//! 最近修改：2026-12-20 17:30:00 +08:00。
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use std::error::Error;
use std::panic::{catch_unwind, AssertUnwindSafe};
use sxb_protocol::{
    decode_stream_frame, decode_stream_frames, encode_stream_frame, Envelope, Handshake,
    PayloadFragment, ProtocolError, ReadOnlyMarketQuote, SmallFrame, StreamDecoder,
    STREAM_LENGTH_PREFIX_BYTES,
};

type TestResult<T> = Result<T, Box<dyn Error>>;

const FIXED_SEED: u64 = 0x5342_5052_4f54_4f31;
const MUTATION_CASES: usize = 768;
const MAXIMUM_FRAME_BYTES: usize = 1_048_576;

#[derive(Clone, Copy)]
enum MutationOperation {
    BitFlip,
    Replace,
    Insert,
    Delete,
}

impl MutationOperation {
    const fn label(self) -> &'static str {
        match self {
            Self::BitFlip => "bit-flip",
            Self::Replace => "replace",
            Self::Insert => "insert",
            Self::Delete => "delete",
        }
    }
}

struct DeterministicRng {
    state: u64,
}

impl DeterministicRng {
    const fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut value = self.state;
        value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        value ^ (value >> 31)
    }

    fn bounded(&mut self, upper: usize) -> usize {
        if upper <= 1 {
            return 0;
        }
        let Ok(upper_u64) = u64::try_from(upper) else {
            return 0;
        };
        let Some(remainder) = self.next_u64().checked_rem(upper_u64) else {
            return 0;
        };
        usize::try_from(remainder).unwrap_or(0)
    }
}

fn sample_small_frame(_payload_len: usize) -> SmallFrame {
    let mut request = sxb_protocol::RequestEnvelopeV1T::default();
    request.operation = sxb_protocol::LiveOperation::CLOSE;
    request.body = sxb_protocol::OperationRequestLowT::SxbOp008CloseRequestV1(Box::default());
    SmallFrame {
        message_id: 0x0102_0304_0506_0708,
        correlation_id: 0x1112_1314_1516_1718,
        kind: 7,
        flags: 0,
        operation: sxb_protocol::LiveOperation::CLOSE,
        direction: sxb_protocol::FrameDirection::Request,
        schema_version: u32::from(sxb_protocol::SCHEMA_VERSION),
        request: Some(Box::new(request)),
        response: None,
    }
}

fn sample_quote() -> ReadOnlyMarketQuote {
    let mut quote_hash = [0u8; 32];
    for (index, byte) in quote_hash.iter_mut().enumerate() {
        *byte = u8::try_from(index.saturating_add(0x20)).unwrap_or(0);
    }
    ReadOnlyMarketQuote {
        instrument_id: "equity:stream-properties".to_owned(),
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
        transfer_id: "stream-property-transfer-001".to_owned(),
        total_bytes: 73,
        payload_offset: 0,
        chunk_index: 0,
        chunk_count: 1,
        payload_sha256: [0x44; 32],
        chunk: vec![0x33; 73],
        operation: sxb_protocol::LiveOperation::CLOSE,
        direction: sxb_protocol::FrameDirection::Request,
        schema_version: u32::from(sxb_protocol::SCHEMA_VERSION),
    }
}

fn sample_frames() -> Vec<Envelope> {
    vec![
        Envelope::Handshake(Handshake::fixed()),
        Envelope::SmallFrame(Box::new(sample_small_frame(37))),
        Envelope::PayloadFragment(sample_fragment()),
        Envelope::ReadOnlyMarketQuote(sample_quote()),
    ]
}

fn encode_frames(frames: &[Envelope]) -> TestResult<Vec<u8>> {
    let mut output = Vec::new();
    for frame in frames {
        let encoded = encode_stream_frame(frame)?;
        output.extend_from_slice(&encoded);
    }
    Ok(output)
}

fn catch_decode(
    bytes: &[u8],
) -> Result<Result<Vec<Envelope>, sxb_protocol::ProtocolError>, String> {
    catch_unwind(AssertUnwindSafe(|| {
        decode_stream_frames(bytes, MAXIMUM_FRAME_BYTES)
    }))
    .map_err(|payload| panic_text(payload.as_ref()))
}

fn panic_text(payload: &(dyn std::any::Any + Send)) -> String {
    if let Some(message) = payload.downcast_ref::<&str>() {
        return (*message).to_owned();
    }
    if let Some(message) = payload.downcast_ref::<String>() {
        return message.clone();
    }
    "non-string panic payload".to_owned()
}

fn sha256_hex(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}

fn verify_canonical_or_rejected(label: &str, bytes: &[u8]) -> TestResult<()> {
    let decoded = match catch_decode(bytes) {
        Ok(decoded) => decoded,
        Err(message) => {
            return Err(format!(
                "{label}: decoder panicked: {message}; len={}; sha256={}",
                bytes.len(),
                sha256_hex(bytes)
            )
            .into());
        }
    };
    let Ok(frames) = decoded else {
        return Ok(());
    };
    let canonical = encode_frames(&frames)?;
    if canonical.as_slice() != bytes {
        return Err(format!(
            "{label}: corrupted bytes were accepted and normalized; len={}; sha256={}; canonical_len={}; canonical_sha256={}",
            bytes.len(),
            sha256_hex(bytes),
            canonical.len(),
            sha256_hex(&canonical)
        )
        .into());
    }
    Ok(())
}

#[test]
fn every_prefix_boundary_yields_exact_frames_or_fails_closed() -> TestResult<()> {
    let frames = sample_frames();
    let encoded_frames = frames
        .iter()
        .map(encode_stream_frame)
        .collect::<Result<Vec<_>, _>>()?;
    let mut boundaries = Vec::with_capacity(encoded_frames.len().saturating_add(1));
    let mut boundary = 0usize;
    boundaries.push(boundary);
    for encoded in &encoded_frames {
        boundary = boundary
            .checked_add(encoded.len())
            .ok_or("stream length overflow")?;
        boundaries.push(boundary);
    }
    let stream = encoded_frames.concat();
    if stream.len() != boundary {
        return Err("stream boundary accounting mismatch".into());
    }

    for end in 0..=stream.len() {
        let prefix = stream
            .get(..end)
            .ok_or("stream truncation escaped encoded stream")?;
        let decoded = catch_decode(prefix).map_err(|message| {
            format!(
                "truncated stream end={end}: decoder panicked: {message}; len={}; sha256={}",
                prefix.len(),
                sha256_hex(prefix)
            )
        })?;
        if let Some(frame_count) = boundaries.iter().position(|candidate| *candidate == end) {
            let expected = frames
                .get(..frame_count)
                .ok_or("boundary frame count escaped fixture")?
                .to_vec();
            assert_eq!(
                decoded,
                Ok(expected),
                "boundary end={end} did not decode the complete frame prefix"
            );
        } else {
            assert!(
                decoded.is_err(),
                "partial frame end={end} unexpectedly decoded as {decoded:?}"
            );
        }
    }
    Ok(())
}

#[test]
fn every_single_bit_flip_is_rejected_or_exactly_canonical() -> TestResult<()> {
    let stream = encode_frames(&sample_frames())?;
    let mut saw_guarded_flatbuffer_panic = false;
    let mut saw_noncanonical_encoding = false;
    for offset in 0..stream.len() {
        for bit in 0..8u8 {
            let mut mutated = stream.clone();
            let Some(target) = mutated.get_mut(offset) else {
                return Err("bit-flip offset escaped stream".into());
            };
            *target ^= 1u8 << bit;
            let label = format!("single-bit-flip/offset={offset}/bit={bit}");
            verify_canonical_or_rejected(&label, &mutated)?;
            let observed = catch_decode(&mutated)
                .map_err(|message| format!("{label}: decoder panicked after guard: {message}"))?;
            match observed {
                Err(ProtocolError::MalformedBufferLayout(detail))
                    if detail.contains("decoder dropped malformed input") =>
                {
                    saw_guarded_flatbuffer_panic = true;
                }
                Err(ProtocolError::NonCanonicalFlatBufferEncoding) => {
                    saw_noncanonical_encoding = true;
                }
                _ => {}
            }
            if offset < STREAM_LENGTH_PREFIX_BYTES && catch_decode(&mutated)?.is_ok() {
                return Err(format!(
                    "{label}: mutated stream length prefix was unexpectedly accepted"
                )
                .into());
            }
        }
    }
    assert!(
        saw_guarded_flatbuffer_panic,
        "fixed protocol fixtures did not exercise guarded FlatBuffers verifier panic"
    );
    assert!(
        saw_noncanonical_encoding,
        "fixed protocol fixtures did not exercise noncanonical FlatBuffers rejection"
    );
    Ok(())
}

#[test]
fn fixed_seed_byte_mutations_fail_closed_or_reencode_exactly() -> TestResult<()> {
    let original = encode_frames(&sample_frames())?;
    let mut rng = DeterministicRng::new(FIXED_SEED);
    for case_index in 0..MUTATION_CASES {
        let operation = match rng.bounded(4) {
            0 => MutationOperation::BitFlip,
            1 => MutationOperation::Replace,
            2 => MutationOperation::Insert,
            _ => MutationOperation::Delete,
        };
        let mut mutated = original.clone();
        let detail = match operation {
            MutationOperation::BitFlip => {
                let offset = rng.bounded(mutated.len());
                let bit = u8::try_from(rng.bounded(8))?;
                let target = mutated
                    .get_mut(offset)
                    .ok_or("bit-flip offset escaped stream")?;
                *target ^= 1u8 << bit;
                format!("offset={offset}/bit={bit}")
            }
            MutationOperation::Replace => {
                let offset = rng.bounded(mutated.len());
                let original_byte = *mutated.get(offset).ok_or("replace offset escaped stream")?;
                let replacement_span = rng.bounded(255);
                let replacement = u8::try_from((replacement_span + 1) % 256)?;
                let replacement = if replacement == original_byte {
                    replacement.wrapping_add(1)
                } else {
                    replacement
                };
                let target = mutated
                    .get_mut(offset)
                    .ok_or("replace offset escaped stream")?;
                *target = replacement;
                format!("offset={offset}/byte={replacement:#04x}")
            }
            MutationOperation::Insert => {
                let offset = rng.bounded(mutated.len().saturating_add(1));
                let inserted = u8::try_from(rng.bounded(256))?;
                mutated.insert(offset, inserted);
                format!("offset={offset}/byte={inserted:#04x}")
            }
            MutationOperation::Delete => {
                if mutated.is_empty() {
                    return Err("fixture stream became empty".into());
                }
                let offset = rng.bounded(mutated.len());
                let removed = mutated.remove(offset);
                format!("offset={offset}/byte={removed:#04x}")
            }
        };
        let label = format!(
            "fixed-seed/seed={FIXED_SEED:#018x}/case={case_index}/operation={}/{}",
            operation.label(),
            detail
        );
        verify_canonical_or_rejected(&label, &mutated)?;
    }
    Ok(())
}

#[test]
fn fixed_seed_incremental_chunking_preserves_all_frames() -> TestResult<()> {
    let frames = sample_frames();
    let stream = encode_frames(&frames)?;
    for seed_round in 0..32u64 {
        let mut rng = DeterministicRng::new(FIXED_SEED ^ seed_round.wrapping_mul(0x9e37_79b9));
        let mut decoder = StreamDecoder::new(MAXIMUM_FRAME_BYTES);
        let mut decoded = Vec::new();
        let mut offset = 0usize;
        while offset < stream.len() {
            let remaining = stream.len().saturating_sub(offset);
            let chunk_len = rng.bounded(remaining.min(23)).saturating_add(1);
            let end = offset
                .checked_add(chunk_len)
                .ok_or("chunk end overflow")?
                .min(stream.len());
            let chunk = stream
                .get(offset..end)
                .ok_or("chunk range escaped stream")?;
            let received = catch_unwind(AssertUnwindSafe(|| decoder.feed(chunk)))
                .map_err(|payload| {
                    format!(
                        "seed_round={seed_round}/offset={offset}: incremental decoder panicked: {}",
                        panic_text(payload.as_ref())
                    )
                })?
                .map_err(|failure| {
                    format!(
                        "seed_round={seed_round}/offset={offset}: incremental decode failed: {failure}"
                    )
                })?;
            decoded.extend(received);
            offset = end;
        }
        decoder.finish()?;
        assert_eq!(
            decoded, frames,
            "seed_round={seed_round} chunking changed frames"
        );
    }
    Ok(())
}

#[test]
fn direct_single_frame_decoder_rejects_truncated_length_prefix_and_tail() -> TestResult<()> {
    let frame = Envelope::SmallFrame(Box::new(sample_small_frame(31)));
    let stream = encode_stream_frame(&frame)?;
    for end in 0..stream.len() {
        let prefix = stream
            .get(..end)
            .ok_or("single-frame truncation escaped stream")?;
        let decoded = catch_unwind(AssertUnwindSafe(|| {
            decode_stream_frame(prefix, MAXIMUM_FRAME_BYTES)
        }))
        .map_err(|payload| {
            format!(
                "single-frame end={end}: decoder panicked: {}",
                panic_text(payload.as_ref())
            )
        })?;
        assert!(
            decoded.is_err(),
            "single-frame truncation end={end} unexpectedly decoded"
        );
    }
    let mut trailing = stream;
    trailing.push(0x00);
    let decoded = catch_unwind(AssertUnwindSafe(|| {
        decode_stream_frame(&trailing, MAXIMUM_FRAME_BYTES)
    }))
    .map_err(|payload| {
        format!(
            "single-frame trailing byte: decoder panicked: {}",
            panic_text(payload.as_ref())
        )
    })?;
    assert!(
        decoded.is_err(),
        "single-frame trailing byte unexpectedly decoded"
    );
    Ok(())
}
