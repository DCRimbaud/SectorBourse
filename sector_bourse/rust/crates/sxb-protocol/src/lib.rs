//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-protocol/src/lib.rs
//! Crate：sxb-protocol
//!
//! 职责：
//!   以单一 FlatBuffers schema 为源，提供生产握手、小帧、只读行情模型、显式大载荷分片、
//!   严格解码、4 字节大端长度前缀的增量字节流分帧与分配/耗时采样接口。
//!
//! 边界与不变量：
//!   不接入生产 ABI、JNI、存档或游戏生命周期；所有 wire 输入必须通过版本、长度、结构和指纹
//!   校验，未知字段、未知枚举值、不完整分片和损坏流帧均 fail-closed。流分帧的传输上限只由
//!   调用方显式提供，不设置固定业务容量默认值。
//!
//! 已知风险：
//!   当前只验证生成物与 golden vector 的跨语言运行期互操作；未在真实 JRE 8 进程运行，且 JNI
//!   分配/GC 指标与生产接线尚未验证。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END
#![deny(missing_docs)]

mod codec;
mod error;
mod fragment;
mod sampling;
mod stream;

#[allow(
    dead_code,
    deprecated,
    missing_docs,
    unsafe_code,
    unused_imports,
    clippy::all,
    clippy::arithmetic_side_effects,
    clippy::expect_used,
    clippy::panic,
    clippy::unwrap_used
)]
#[rustfmt::skip]
#[path = "generated/sxb_protocol_generated.rs"]
pub mod generated;

use sha2::{Digest, Sha256};

pub use codec::{
    decode_envelope, decode_fragmented_small_frame, decode_handshake, decode_payload_fragment,
    decode_read_only_market_quote, decode_small_frame, encode_envelope, encode_handshake,
    encode_operation_frames, encode_payload_fragment, encode_read_only_market_quote,
    encode_small_frame, validate_handshake, validate_payload_fragment,
    validate_read_only_market_quote, validate_small_frame, Envelope, Handshake, PayloadFragment,
    ReadOnlyMarketQuote, SmallFrame, MAX_ENCODED_FRAME_BYTES,
};
pub use error::ProtocolError;
pub use fragment::{
    fragment_frame_payload, fragment_payload, reassemble_payload, FragmentAssembler,
    ReassemblyLimits,
};
pub use sampling::{
    AllocationMeter, LatencySummary, ProtocolOperation, ProtocolSample, ProtocolSampler,
};
pub use stream::{
    decode_stream_frame, decode_stream_frames, encode_stream_frame, write_stream_frame,
    StreamDecoder, STREAM_LENGTH_PREFIX_BYTES,
};

/// FlatBuffers schema 生成的协议类型。
pub use generated::sxb::protocol::{
    FrameDirection, LiveOperation, MessageKind, OperationContextV1T, OperationRequestHighT,
    OperationRequestLowT, OperationResultHighT, OperationResultLowT, RequestEnvelopeV1T,
    ResponseEnvelopeV1T,
};

/// 当前固定握手的 ABI 版本。
pub const ABI_VERSION: u32 = 40;

/// 当前固定握手的 core version。
pub const CORE_VERSION: u32 = 1;

/// 当前生产协议的固定 build ID。
pub const BUILD_ID: &str = concat!(
    "sector-bourse-core-",
    env!("CARGO_PKG_VERSION"),
    "-protocol-v1"
);

/// 当前 schema 版本。
pub const SCHEMA_VERSION: u16 = 1;

/// 当前构建支持的最小 schema 版本。
pub const MIN_SUPPORTED_SCHEMA_VERSION: u16 = 1;

/// 当前构建支持的最大 schema 版本。
pub const MAX_SUPPORTED_SCHEMA_VERSION: u16 = 1;

/// 小帧 payload 的单帧字节边界，更大的载荷必须显式分片。
pub const MAX_SMALL_FRAME_PAYLOAD_BYTES: usize = 64 * 1024;

/// 单个大载荷分片允许携带的最大 chunk 字节数。
pub const MAX_FRAGMENT_CHUNK_BYTES: usize = 64 * 1024;

/// 单个逻辑帧允许承载的最大 payload 字节数；超过小帧阈值时必须显式分片。
pub const MAX_LOGICAL_FRAME_BYTES: usize = 512 * 1024 * 1024;

/// 分片 transfer ID 的最大 UTF-8 字节数。
pub const MAX_TRANSFER_ID_BYTES: usize = 128;

/// 只读行情模型 instrument ID 的最大 UTF-8 字节数。
pub const MAX_INSTRUMENT_ID_BYTES: usize = 96;

/// FlatBuffers 根标识。
pub const FILE_IDENTIFIER: &[u8; 4] = b"SXPB";

const PROTOCOL_FINGERPRINT_DOMAIN: &[u8] = b"SXB-PROTOCOL-FINGERPRINT-V1\0";
const SCHEMA_SOURCE: &[u8] = include_bytes!("../../../../protocol/sxb_protocol.fbs");
const HEX_DIGITS: &[u8; 16] = b"0123456789abcdef";

/// 计算当前 schema 的 32 字节协议指纹。
///
/// 指纹输入是域分隔标签和按 LF 归一化后的同一份 `.fbs` 源字节，因此检出换行差异不会改变结果，
/// 任何 schema 字段、类型或顺序变化都会改变指纹。
#[must_use]
pub fn protocol_fingerprint() -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(PROTOCOL_FINGERPRINT_DOMAIN);

    let mut index = 0usize;
    while index < SCHEMA_SOURCE.len() {
        let byte = SCHEMA_SOURCE[index];
        if byte == b'\r' {
            hasher.update(b"\n");
            let next_is_lf = SCHEMA_SOURCE
                .get(index.saturating_add(1))
                .is_some_and(|next| *next == b'\n');
            index = index.saturating_add(if next_is_lf { 2 } else { 1 });
        } else {
            hasher.update([byte]);
            index = index.saturating_add(1);
        }
    }

    let digest = hasher.finalize();
    let mut output = [0u8; 32];
    output.copy_from_slice(digest.as_slice());
    output
}

/// 返回当前 schema 协议指纹的小写十六进制文本。
#[must_use]
pub fn protocol_fingerprint_hex() -> String {
    let fingerprint = protocol_fingerprint();
    let mut output = String::with_capacity(64);
    for byte in fingerprint {
        output.push(char::from(HEX_DIGITS[usize::from(byte >> 4)]));
        output.push(char::from(HEX_DIGITS[usize::from(byte & 0x0f)]));
    }
    output
}
