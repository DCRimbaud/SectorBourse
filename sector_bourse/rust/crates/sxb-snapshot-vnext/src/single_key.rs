//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-snapshot-vnext/src/single_key.rs
//! Crate：sxb-snapshot-vnext
//!
//! 职责：
//!   编解码默认单 key 不透明快照的版本化二进制 envelope 与严格 Base64 稳定文本。
//!
//! 边界与不变量：
//!   单 envelope 只承载一个 zstd frame；schema、coreBuildId、状态长度与 SHA-256、
//!   压缩参数与压缩流 SHA-256 和外层 SHA-256 均须闭合；状态内容不设默认业务总量上限。
//!
//! 失败与恢复：
//!   未知版本、截断、尾随字节、坏 hash、长度溢出和非规范编码均 fail closed；
//!   解码按固定块流式校验，调用方在完整成功前不得发布目标状态。
//!
//! 已知风险：
//!   非规范压缩流通过固定参数重编码拒绝，因此 v1 解码身份绑定当前 zstd 实现行为。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END

use crate::codec::{lower_hex, read_chunk, ZSTD_COMPRESSION_LEVEL};
use crate::{SnapshotError, SnapshotErrorKind};
use sha2::{Digest, Sha256};
use std::io::{self, Read, Write};

/// 单 key 快照的二进制 envelope schema 版本。
pub const SINGLE_KEY_SCHEMA_VERSION: u32 = 1;
/// Java `PersistentData` map 中唯一的 SXB 保存 key。
pub const SINGLE_KEY_SNAPSHOT_KEY: &str = "sector_bourse.save";
/// 单 key v1 固定使用的 zstd 压缩等级。
pub const SINGLE_KEY_ZSTD_COMPRESSION_LEVEL: i32 = ZSTD_COMPRESSION_LEVEL;
/// 单 key v1 固定使用的 zstd window log。
pub const SINGLE_KEY_ZSTD_WINDOW_LOG: u8 = 23;
/// 单 key 稳定文本的版本前缀。
pub const SINGLE_KEY_TEXT_PREFIX: &str = "SXB1:";

const ENVELOPE_MAGIC: &[u8; 8] = b"SXB-ONLY";
const ENVELOPE_FLAGS_ZERO: u32 = 0;
const ZSTD_CODEC_ID: u8 = 1;
const FRAME_COUNT: u8 = 1;
const FIXED_HEADER_LEN: usize = 102;
const CHECKSUM_LEN: usize = 32;
const MINIMUM_ENVELOPE_LEN: usize = FIXED_HEADER_LEN + CHECKSUM_LEN;
const STREAM_BUFFER_LEN: usize = 65_536;
const STREAM_PREALLOC_LIMIT: u64 = 1_048_576;

const OFF_MAGIC: usize = 0;
const OFF_SCHEMA_VERSION: usize = 8;
const OFF_FLAGS: usize = 12;
const OFF_STATE_LEN: usize = 16;
const OFF_COMPRESSED_LEN: usize = 24;
const OFF_STATE_SHA256: usize = 32;
const OFF_COMPRESSED_SHA256: usize = 64;
const OFF_CORE_BUILD_ID_LEN: usize = 96;
const OFF_CODEC_ID: usize = 98;
const OFF_COMPRESSION_LEVEL: usize = 99;
const OFF_WINDOW_LOG: usize = 100;
const OFF_FRAME_COUNT: usize = 101;

/// 单 key 快照编解码的物理资源边界，不表达业务状态容量。
///
/// 默认不限制状态、压缩载荷或 envelope 总量；zstd 解码窗口仍限制为可配置的物理内存边界。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct SingleKeySnapshotLimits {
    max_state_bytes: Option<u64>,
    max_compressed_bytes: Option<u64>,
    max_envelope_bytes: Option<u64>,
    max_core_build_id_bytes: usize,
    max_zstd_window_log: u8,
}

impl Default for SingleKeySnapshotLimits {
    fn default() -> Self {
        Self {
            max_state_bytes: None,
            max_compressed_bytes: None,
            max_envelope_bytes: None,
            max_core_build_id_bytes: 128,
            max_zstd_window_log: 27,
        }
    }
}

impl SingleKeySnapshotLimits {
    /// 返回配置的未压缩状态字节上限；`None` 表示不按业务总量拒绝。
    #[must_use]
    pub const fn max_state_bytes(self) -> Option<u64> {
        self.max_state_bytes
    }

    /// 返回配置的压缩载荷字节上限；`None` 表示不限制。
    #[must_use]
    pub const fn max_compressed_bytes(self) -> Option<u64> {
        self.max_compressed_bytes
    }

    /// 返回配置的完整二进制 envelope 字节上限；`None` 表示不限制。
    #[must_use]
    pub const fn max_envelope_bytes(self) -> Option<u64> {
        self.max_envelope_bytes
    }

    /// 返回配置的 `coreBuildId` 最大字节数。
    #[must_use]
    pub const fn max_core_build_id_bytes(self) -> usize {
        self.max_core_build_id_bytes
    }

    /// 返回 zstd 解码允许的最大 window log。
    #[must_use]
    pub const fn max_zstd_window_log(self) -> u8 {
        self.max_zstd_window_log
    }

    /// 设置未压缩状态的物理字节上限。
    #[must_use]
    pub const fn with_max_state_bytes(mut self, value: u64) -> Self {
        self.max_state_bytes = Some(value);
        self
    }

    /// 移除未压缩状态总量上限。
    #[must_use]
    pub const fn without_state_limit(mut self) -> Self {
        self.max_state_bytes = None;
        self
    }

    /// 设置压缩载荷的物理字节上限。
    #[must_use]
    pub const fn with_max_compressed_bytes(mut self, value: u64) -> Self {
        self.max_compressed_bytes = Some(value);
        self
    }

    /// 移除压缩载荷上限。
    #[must_use]
    pub const fn without_compressed_limit(mut self) -> Self {
        self.max_compressed_bytes = None;
        self
    }

    /// 设置完整二进制 envelope 的物理字节上限。
    #[must_use]
    pub const fn with_max_envelope_bytes(mut self, value: u64) -> Self {
        self.max_envelope_bytes = Some(value);
        self
    }

    /// 移除 envelope 总量上限。
    #[must_use]
    pub const fn without_envelope_limit(mut self) -> Self {
        self.max_envelope_bytes = None;
        self
    }

    /// 设置 `coreBuildId` 最大字节数。
    #[must_use]
    pub const fn with_max_core_build_id_bytes(mut self, value: usize) -> Self {
        self.max_core_build_id_bytes = value;
        self
    }

    /// 设置 zstd 解码允许的最大 window log。
    #[must_use]
    pub const fn with_max_zstd_window_log(mut self, value: u8) -> Self {
        self.max_zstd_window_log = value;
        self
    }
}

/// 单 key 快照 envelope 的已校验元数据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SingleKeySnapshotMetadata {
    core_build_id: String,
    state_len: u64,
    compressed_len: u64,
    envelope_len: u64,
    state_sha256: [u8; 32],
    compressed_sha256: [u8; 32],
}

impl SingleKeySnapshotMetadata {
    /// 返回 envelope schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        SINGLE_KEY_SCHEMA_VERSION
    }

    /// 返回生成该快照的 Rust 核心 build 标识。
    #[must_use]
    pub fn core_build_id(&self) -> &str {
        &self.core_build_id
    }

    /// 返回未压缩状态载荷字节数。
    #[must_use]
    pub const fn state_len(&self) -> u64 {
        self.state_len
    }

    /// 返回单个 zstd frame 的压缩载荷字节数。
    #[must_use]
    pub const fn compressed_len(&self) -> u64 {
        self.compressed_len
    }

    /// 返回完整二进制 envelope 字节数。
    #[must_use]
    pub const fn envelope_len(&self) -> u64 {
        self.envelope_len
    }

    /// 返回未压缩状态载荷的原始 SHA-256。
    #[must_use]
    pub const fn state_sha256(&self) -> [u8; 32] {
        self.state_sha256
    }

    /// 返回未压缩状态载荷的小写十六进制 SHA-256。
    #[must_use]
    pub fn state_sha256_hex(&self) -> String {
        lower_hex(&self.state_sha256)
    }

    /// 返回压缩载荷的原始 SHA-256。
    #[must_use]
    pub const fn compressed_sha256(&self) -> [u8; 32] {
        self.compressed_sha256
    }

    /// 返回压缩载荷的小写十六进制 SHA-256。
    #[must_use]
    pub fn compressed_sha256_hex(&self) -> String {
        lower_hex(&self.compressed_sha256)
    }

    /// 返回固定使用的 zstd 压缩等级。
    #[must_use]
    pub const fn zstd_compression_level(&self) -> i32 {
        SINGLE_KEY_ZSTD_COMPRESSION_LEVEL
    }

    /// 返回固定使用的 zstd window log。
    #[must_use]
    pub const fn zstd_window_log(&self) -> u8 {
        SINGLE_KEY_ZSTD_WINDOW_LOG
    }
}

/// 一次成功编码的单 key 稳定二进制快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EncodedSingleKeySnapshot {
    metadata: SingleKeySnapshotMetadata,
    envelope: Vec<u8>,
}

impl EncodedSingleKeySnapshot {
    /// 返回 envelope 元数据。
    #[must_use]
    pub const fn metadata(&self) -> &SingleKeySnapshotMetadata {
        &self.metadata
    }

    /// 返回完整稳定二进制 envelope。
    #[must_use]
    pub fn envelope(&self) -> &[u8] {
        &self.envelope
    }

    /// 返回完整稳定二进制 envelope 的别名。
    #[must_use]
    pub fn as_bytes(&self) -> &[u8] {
        &self.envelope
    }

    /// 消耗结果并返回二进制 envelope。
    #[must_use]
    pub fn into_envelope(self) -> Vec<u8> {
        self.envelope
    }

    /// 编码为可直接写入 `PersistentData` 的严格 Base64 稳定文本。
    pub fn to_storage_string(&self) -> Result<String, SnapshotError> {
        encode_storage_text(&self.envelope)
    }
}

/// 一次完整校验后的单 key 快照恢复结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DecodedSingleKeySnapshot {
    metadata: SingleKeySnapshotMetadata,
    state: Vec<u8>,
}

impl DecodedSingleKeySnapshot {
    /// 返回恢复所用 envelope 元数据。
    #[must_use]
    pub const fn metadata(&self) -> &SingleKeySnapshotMetadata {
        &self.metadata
    }

    /// 返回完整重建并校验过的状态字节。
    #[must_use]
    pub fn state(&self) -> &[u8] {
        &self.state
    }

    /// 消耗结果并返回重建状态字节。
    #[must_use]
    pub fn into_state(self) -> Vec<u8> {
        self.state
    }
}

/// 使用默认物理边界编码一个单 key 快照。
pub fn encode_single_key_snapshot(
    core_build_id: &str,
    state: &[u8],
) -> Result<EncodedSingleKeySnapshot, SnapshotError> {
    encode_single_key_snapshot_with_limits(core_build_id, state, SingleKeySnapshotLimits::default())
}

/// 使用调用方物理边界编码一个单 key 快照。
pub fn encode_single_key_snapshot_with_limits(
    core_build_id: &str,
    state: &[u8],
    limits: SingleKeySnapshotLimits,
) -> Result<EncodedSingleKeySnapshot, SnapshotError> {
    encode_single_key_snapshot_from_reader_with_limits(core_build_id, state, limits)
}

/// 使用默认物理边界从 `Read` 流式压缩并编码一个单 key 快照。
///
/// 输入状态不整体复制；压缩输出直接写入最终 envelope，内存随压缩输出增长。
pub fn encode_single_key_snapshot_from_reader<R>(
    core_build_id: &str,
    reader: R,
) -> Result<EncodedSingleKeySnapshot, SnapshotError>
where
    R: Read,
{
    encode_single_key_snapshot_from_reader_with_limits(
        core_build_id,
        reader,
        SingleKeySnapshotLimits::default(),
    )
}

/// 使用调用方物理边界从 `Read` 流式压缩并编码一个单 key 快照。
pub fn encode_single_key_snapshot_from_reader_with_limits<R>(
    core_build_id: &str,
    mut reader: R,
    limits: SingleKeySnapshotLimits,
) -> Result<EncodedSingleKeySnapshot, SnapshotError>
where
    R: Read,
{
    validate_limits(limits)?;
    validate_core_build_id(core_build_id, limits)?;

    let core_build_id_len = u16::try_from(core_build_id.len()).map_err(|_| {
        error(
            SnapshotErrorKind::InvalidCoreBuildId,
            "coreBuildId length does not fit u16",
        )
    })?;
    let prefix_len = FIXED_HEADER_LEN
        .checked_add(core_build_id.len())
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "envelope prefix overflows",
            )
        })?;
    ensure_envelope_minimum(prefix_len, limits)?;

    let mut initial = Vec::with_capacity(prefix_len);
    initial.resize(FIXED_HEADER_LEN, 0);
    initial.extend_from_slice(core_build_id.as_bytes());
    let sink = EnvelopeWriter {
        bytes: initial,
        compressed_hasher: Sha256::new(),
        compressed_len: 0,
        max_compressed_bytes: limits.max_compressed_bytes,
        max_envelope_bytes: limits.max_envelope_bytes,
        limit_exceeded: false,
    };
    let mut encoder = zstd::stream::write::Encoder::new(sink, SINGLE_KEY_ZSTD_COMPRESSION_LEVEL)
        .map_err(|failure| {
            error(
                SnapshotErrorKind::CompressionFailed,
                format!("failed to create zstd encoder: {failure}"),
            )
        })?;
    configure_zstd_encoder(&mut encoder).map_err(|failure| {
        error(
            SnapshotErrorKind::CompressionFailed,
            format!("failed to configure zstd encoder: {failure}"),
        )
    })?;

    let mut buffer = vec![0_u8; STREAM_BUFFER_LEN];
    let mut state_hasher = Sha256::new();
    let mut state_len = 0_u64;
    loop {
        let read = read_chunk(&mut reader, &mut buffer)?;
        if read == 0 {
            break;
        }
        let chunk = buffer.get(..read).ok_or_else(|| {
            error(
                SnapshotErrorKind::SourceReadFailed,
                "state chunk is missing",
            )
        })?;
        let read_u64 = u64::try_from(read).map_err(|_| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "state length overflows u64",
            )
        })?;
        let next_state_len = state_len.checked_add(read_u64).ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "state length overflows u64",
            )
        })?;
        if limits
            .max_state_bytes
            .is_some_and(|maximum| next_state_len > maximum)
        {
            return Err(error(
                SnapshotErrorKind::LimitExceeded,
                "state length exceeds configured physical maximum",
            ));
        }
        if let Err(failure) = encoder.write_all(chunk) {
            if encoder.get_ref().limit_exceeded {
                return Err(error(
                    SnapshotErrorKind::LimitExceeded,
                    "compressed snapshot exceeds configured physical maximum",
                ));
            }
            return Err(error(
                SnapshotErrorKind::CompressionFailed,
                format!("zstd compression failed: {failure}"),
            ));
        }
        state_hasher.update(chunk);
        state_len = next_state_len;
    }

    let mut sink = match encoder.try_finish() {
        Ok(sink) => sink,
        Err((encoder, failure)) => {
            if encoder.get_ref().limit_exceeded {
                return Err(error(
                    SnapshotErrorKind::LimitExceeded,
                    "compressed snapshot exceeds configured physical maximum",
                ));
            }
            return Err(error(
                SnapshotErrorKind::CompressionFailed,
                format!("failed to finish zstd frame: {failure}"),
            ));
        }
    };
    if sink.compressed_len == 0 {
        return Err(error(
            SnapshotErrorKind::NonCanonicalEncoding,
            "compressed snapshot must contain a non-empty zstd frame",
        ));
    }

    let state_sha256: [u8; 32] = state_hasher.finalize().into();
    let compressed_sha256: [u8; 32] = sink.compressed_hasher.finalize().into();
    let compressed_len = sink.compressed_len;
    let envelope_len = u64::try_from(sink.bytes.len())
        .ok()
        .and_then(|value| value.checked_add(CHECKSUM_LEN as u64))
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "envelope length overflows u64",
            )
        })?;
    if limits
        .max_envelope_bytes
        .is_some_and(|maximum| envelope_len > maximum)
    {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "encoded snapshot exceeds configured physical maximum",
        ));
    }

    let header = build_header(
        core_build_id_len,
        state_len,
        compressed_len,
        state_sha256,
        compressed_sha256,
    );
    let header_target = sink.bytes.get_mut(..FIXED_HEADER_LEN).ok_or_else(|| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "envelope header is missing",
        )
    })?;
    header_target.copy_from_slice(&header);
    let envelope_checksum = Sha256::digest(&sink.bytes);
    sink.bytes.extend_from_slice(&envelope_checksum);

    let metadata = SingleKeySnapshotMetadata {
        core_build_id: core_build_id.to_owned(),
        state_len,
        compressed_len,
        envelope_len,
        state_sha256,
        compressed_sha256,
    };
    Ok(EncodedSingleKeySnapshot {
        metadata,
        envelope: sink.bytes,
    })
}

/// 使用默认物理边界编码并返回可直接写入单个 String key 的稳定文本。
pub fn encode_single_key_snapshot_string(
    core_build_id: &str,
    state: &[u8],
) -> Result<String, SnapshotError> {
    encode_single_key_snapshot_string_with_limits(
        core_build_id,
        state,
        SingleKeySnapshotLimits::default(),
    )
}

/// 使用调用方物理边界编码并返回可直接写入单个 String key 的稳定文本。
pub fn encode_single_key_snapshot_string_with_limits(
    core_build_id: &str,
    state: &[u8],
    limits: SingleKeySnapshotLimits,
) -> Result<String, SnapshotError> {
    encode_single_key_snapshot_with_limits(core_build_id, state, limits)?.to_storage_string()
}

/// 使用默认物理边界严格解码并完整校验一个单 key 二进制 envelope。
pub fn decode_single_key_snapshot(
    envelope: &[u8],
) -> Result<DecodedSingleKeySnapshot, SnapshotError> {
    decode_single_key_snapshot_with_limits(envelope, SingleKeySnapshotLimits::default())
}

/// 使用调用方物理边界严格解码并完整校验一个单 key 二进制 envelope。
pub fn decode_single_key_snapshot_with_limits(
    envelope: &[u8],
    limits: SingleKeySnapshotLimits,
) -> Result<DecodedSingleKeySnapshot, SnapshotError> {
    validate_limits(limits)?;
    let parsed = parse_envelope(envelope, limits)?;
    let initial_capacity = parsed.metadata.state_len.min(STREAM_PREALLOC_LIMIT);
    let initial_capacity_usize = usize::try_from(initial_capacity).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "state preallocation does not fit usize",
        )
    })?;
    let mut state = Vec::with_capacity(initial_capacity_usize);
    let metadata = decode_parsed_to_with_limits(parsed, limits, &mut state)?;
    Ok(DecodedSingleKeySnapshot { metadata, state })
}

/// 使用默认物理边界严格解码稳定文本并完整校验快照。
pub fn decode_single_key_snapshot_text(
    text: &str,
) -> Result<DecodedSingleKeySnapshot, SnapshotError> {
    decode_single_key_snapshot_text_with_limits(text, SingleKeySnapshotLimits::default())
}

/// 使用调用方物理边界严格解码稳定文本并完整校验快照。
pub fn decode_single_key_snapshot_text_with_limits(
    text: &str,
    limits: SingleKeySnapshotLimits,
) -> Result<DecodedSingleKeySnapshot, SnapshotError> {
    validate_limits(limits)?;
    let envelope = decode_storage_text(text, limits)?;
    decode_single_key_snapshot_with_limits(&envelope, limits)
}

/// 使用默认物理边界流式解压并写入目标，不在内存中拼装完整状态。
pub fn decode_single_key_snapshot_to<W>(
    envelope: &[u8],
    writer: &mut W,
) -> Result<SingleKeySnapshotMetadata, SnapshotError>
where
    W: Write + ?Sized,
{
    decode_single_key_snapshot_to_with_limits(envelope, SingleKeySnapshotLimits::default(), writer)
}

/// 使用调用方物理边界流式解压并写入目标，不在内存中拼装完整状态。
///
/// 所有结构、hash 与非规范编码错误均 fail closed；目标写入失败返回
/// [`SnapshotErrorKind::TargetWriteFailed`]，失败前目标可能已收到部分字节。
pub fn decode_single_key_snapshot_to_with_limits<W>(
    envelope: &[u8],
    limits: SingleKeySnapshotLimits,
    writer: &mut W,
) -> Result<SingleKeySnapshotMetadata, SnapshotError>
where
    W: Write + ?Sized,
{
    validate_limits(limits)?;
    let parsed = parse_envelope(envelope, limits)?;
    decode_parsed_to_with_limits(parsed, limits, writer)
}

fn decode_parsed_to_with_limits<W>(
    parsed: ParsedEnvelope<'_>,
    limits: SingleKeySnapshotLimits,
    writer: &mut W,
) -> Result<SingleKeySnapshotMetadata, SnapshotError>
where
    W: Write + ?Sized,
{
    let mut decoder = zstd::stream::read::Decoder::new(parsed.compressed)
        .map_err(|failure| {
            error(
                SnapshotErrorKind::DecompressionFailed,
                format!("failed to create zstd decoder: {failure}"),
            )
        })?
        .single_frame();
    decoder
        .window_log_max(u32::from(limits.max_zstd_window_log))
        .map_err(|failure| {
            error(
                SnapshotErrorKind::DecompressionFailed,
                format!("failed to configure zstd decoder window: {failure}"),
            )
        })?;

    let mut canonical = new_canonical_encoder(parsed.compressed)?;
    let mut buffer = vec![0_u8; STREAM_BUFFER_LEN];
    let mut filled = 0_usize;
    let mut actual_len = 0_u64;
    let mut state_hasher = Sha256::new();

    loop {
        let target = buffer.get_mut(filled..).ok_or_else(|| {
            error(
                SnapshotErrorKind::DecompressionFailed,
                "decompression buffer offset exceeds capacity",
            )
        })?;
        let read = decoder.read(target).map_err(|failure| {
            error(
                SnapshotErrorKind::DecompressionFailed,
                format!("zstd decompression failed: {failure}"),
            )
        })?;
        if read == 0 {
            break;
        }
        filled = filled.checked_add(read).ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "decompressed length overflows usize",
            )
        })?;
        if filled == buffer.len() {
            let chunk = buffer
                .get(..filled)
                .ok_or_else(|| error(SnapshotErrorKind::DecompressionFailed, "chunk is missing"))?;
            process_state_chunk(
                chunk,
                &mut canonical,
                &mut state_hasher,
                &mut actual_len,
                parsed.metadata.state_len,
                writer,
            )?;
            filled = 0;
        }
    }

    if filled > 0 {
        let chunk = buffer
            .get(..filled)
            .ok_or_else(|| error(SnapshotErrorKind::DecompressionFailed, "chunk is missing"))?;
        process_state_chunk(
            chunk,
            &mut canonical,
            &mut state_hasher,
            &mut actual_len,
            parsed.metadata.state_len,
            writer,
        )?;
    }

    if actual_len != parsed.metadata.state_len {
        return Err(error(
            SnapshotErrorKind::PayloadLengthMismatch,
            "decompressed state length differs from envelope declaration",
        ));
    }
    finish_canonical_encoder(canonical, parsed.compressed)?;
    let state_sha256: [u8; 32] = state_hasher.finalize().into();
    if state_sha256.as_slice() != parsed.metadata.state_sha256.as_slice() {
        return Err(error(
            SnapshotErrorKind::StateHashMismatch,
            "decompressed state SHA-256 differs from envelope declaration",
        ));
    }
    Ok(parsed.metadata)
}

struct ParsedEnvelope<'a> {
    metadata: SingleKeySnapshotMetadata,
    compressed: &'a [u8],
}

fn parse_envelope<'a>(
    bytes: &'a [u8],
    limits: SingleKeySnapshotLimits,
) -> Result<ParsedEnvelope<'a>, SnapshotError> {
    if bytes.len() < MINIMUM_ENVELOPE_LEN {
        return Err(error(
            SnapshotErrorKind::Truncated,
            "single-key envelope is shorter than fixed header and checksum",
        ));
    }

    let magic = field::<8>(bytes, OFF_MAGIC)?;
    if &magic != ENVELOPE_MAGIC {
        return Err(error(
            SnapshotErrorKind::InvalidSingleKeySnapshot,
            "single-key envelope magic is invalid",
        ));
    }
    let schema_version = u32::from_be_bytes(field::<4>(bytes, OFF_SCHEMA_VERSION)?);
    if schema_version != SINGLE_KEY_SCHEMA_VERSION {
        return Err(error(
            SnapshotErrorKind::UnsupportedVersion,
            format!("unsupported single-key snapshot schema version {schema_version}"),
        ));
    }
    let flags = u32::from_be_bytes(field::<4>(bytes, OFF_FLAGS)?);
    if flags != ENVELOPE_FLAGS_ZERO {
        return Err(error(
            SnapshotErrorKind::NonCanonicalEncoding,
            "single-key envelope flags must be zero",
        ));
    }

    let state_len = u64::from_be_bytes(field::<8>(bytes, OFF_STATE_LEN)?);
    let compressed_len = u64::from_be_bytes(field::<8>(bytes, OFF_COMPRESSED_LEN)?);
    let state_sha256 = field::<32>(bytes, OFF_STATE_SHA256)?;
    let compressed_sha256 = field::<32>(bytes, OFF_COMPRESSED_SHA256)?;
    let core_build_id_len = usize::from(u16::from_be_bytes(field::<2>(
        bytes,
        OFF_CORE_BUILD_ID_LEN,
    )?));
    let codec_id = field::<1>(bytes, OFF_CODEC_ID)?[0];
    let compression_level = i8::from_be_bytes(field::<1>(bytes, OFF_COMPRESSION_LEVEL)?);
    let window_log = field::<1>(bytes, OFF_WINDOW_LOG)?[0];
    let frame_count = field::<1>(bytes, OFF_FRAME_COUNT)?[0];

    if core_build_id_len == 0 {
        return Err(error(
            SnapshotErrorKind::InvalidCoreBuildId,
            "coreBuildId must not be empty",
        ));
    }
    if core_build_id_len > limits.max_core_build_id_bytes {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "coreBuildId length exceeds configured physical maximum",
        ));
    }
    if codec_id != ZSTD_CODEC_ID {
        return Err(error(
            SnapshotErrorKind::UnsupportedCompression,
            format!("unsupported single-key compression codec {codec_id}"),
        ));
    }
    if i32::from(compression_level) != SINGLE_KEY_ZSTD_COMPRESSION_LEVEL {
        return Err(error(
            SnapshotErrorKind::UnsupportedCompression,
            format!("unsupported single-key zstd level {compression_level}"),
        ));
    }
    if window_log != SINGLE_KEY_ZSTD_WINDOW_LOG {
        return Err(error(
            SnapshotErrorKind::UnsupportedCompression,
            format!("unsupported single-key zstd window log {window_log}"),
        ));
    }
    if frame_count != FRAME_COUNT {
        return Err(error(
            SnapshotErrorKind::NonCanonicalEncoding,
            "single-key envelope must declare exactly one zstd frame",
        ));
    }
    if compressed_len == 0 {
        return Err(error(
            SnapshotErrorKind::NonCanonicalEncoding,
            "single-key compressed payload must not be empty",
        ));
    }

    let prefix_len = FIXED_HEADER_LEN
        .checked_add(core_build_id_len)
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "envelope prefix overflows",
            )
        })?;
    let prefix_len_u64 = u64::try_from(prefix_len).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "envelope prefix overflows u64",
        )
    })?;
    let compressed_end_u64 = prefix_len_u64.checked_add(compressed_len).ok_or_else(|| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "compressed length overflows u64",
        )
    })?;
    let expected_len_u64 = compressed_end_u64
        .checked_add(CHECKSUM_LEN as u64)
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "envelope length overflows u64",
            )
        })?;
    if limits
        .max_envelope_bytes
        .is_some_and(|maximum| expected_len_u64 > maximum)
    {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "envelope length exceeds configured physical maximum",
        ));
    }
    let expected_len = usize::try_from(expected_len_u64).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "envelope length does not fit usize",
        )
    })?;
    if bytes.len() < expected_len {
        return Err(error(
            SnapshotErrorKind::Truncated,
            "single-key envelope ended before its declared length",
        ));
    }
    if bytes.len() > expected_len {
        return Err(error(
            SnapshotErrorKind::TrailingBytes,
            "single-key envelope contains bytes after its declared end",
        ));
    }

    let checksum_offset = expected_len.checked_sub(CHECKSUM_LEN).ok_or_else(|| {
        error(
            SnapshotErrorKind::InvalidSingleKeySnapshot,
            "checksum offset underflow",
        )
    })?;
    let body = bytes
        .get(..checksum_offset)
        .ok_or_else(|| error(SnapshotErrorKind::Truncated, "envelope body is missing"))?;
    let stored_checksum = bytes
        .get(checksum_offset..)
        .ok_or_else(|| error(SnapshotErrorKind::Truncated, "envelope checksum is missing"))?;
    let actual_checksum = Sha256::digest(body);
    if stored_checksum != actual_checksum.as_slice() {
        return Err(error(
            SnapshotErrorKind::EnvelopeHashMismatch,
            "single-key envelope SHA-256 does not match its bytes",
        ));
    }

    let build_end = FIXED_HEADER_LEN
        .checked_add(core_build_id_len)
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "coreBuildId range overflows",
            )
        })?;
    let core_build_id_bytes = bytes.get(FIXED_HEADER_LEN..build_end).ok_or_else(|| {
        error(
            SnapshotErrorKind::Truncated,
            "coreBuildId bytes are missing",
        )
    })?;
    if !core_build_id_bytes
        .iter()
        .all(|byte| (0x21..=0x7e).contains(byte))
    {
        return Err(error(
            SnapshotErrorKind::InvalidCoreBuildId,
            "coreBuildId must be visible ASCII without spaces",
        ));
    }
    let core_build_id = std::str::from_utf8(core_build_id_bytes)
        .map_err(|_| {
            error(
                SnapshotErrorKind::InvalidCoreBuildId,
                "coreBuildId is not valid UTF-8",
            )
        })?
        .to_owned();

    let compressed_len_usize = usize::try_from(compressed_len).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "compressed length does not fit usize",
        )
    })?;
    let compressed_end = build_end.checked_add(compressed_len_usize).ok_or_else(|| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "compressed range overflows usize",
        )
    })?;
    if compressed_end != checksum_offset || compressed_end > bytes.len() {
        return Err(error(
            SnapshotErrorKind::InvalidSingleKeySnapshot,
            "compressed payload range is not closed by envelope checksum",
        ));
    }
    let compressed = bytes.get(build_end..compressed_end).ok_or_else(|| {
        error(
            SnapshotErrorKind::Truncated,
            "compressed payload is missing",
        )
    })?;

    let actual_compressed_sha256 = Sha256::digest(compressed);
    if actual_compressed_sha256.as_slice() != compressed_sha256.as_slice() {
        return Err(error(
            SnapshotErrorKind::CompressedHashMismatch,
            "compressed payload SHA-256 differs from envelope declaration",
        ));
    }
    if limits
        .max_compressed_bytes
        .is_some_and(|maximum| compressed_len > maximum)
    {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "compressed payload exceeds configured physical maximum",
        ));
    }
    if limits
        .max_state_bytes
        .is_some_and(|maximum| state_len > maximum)
    {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "declared state length exceeds configured physical maximum",
        ));
    }

    validate_zstd_frame_shape(compressed)?;
    let metadata = SingleKeySnapshotMetadata {
        core_build_id,
        state_len,
        compressed_len,
        envelope_len: expected_len_u64,
        state_sha256,
        compressed_sha256,
    };
    Ok(ParsedEnvelope {
        metadata,
        compressed,
    })
}

fn validate_zstd_frame_shape(compressed: &[u8]) -> Result<(), SnapshotError> {
    let frame_size = zstd::zstd_safe::find_frame_compressed_size(compressed).map_err(|code| {
        error(
            SnapshotErrorKind::DecompressionFailed,
            format!(
                "zstd frame header is invalid: {}",
                zstd::zstd_safe::get_error_name(code)
            ),
        )
    })?;
    if frame_size != compressed.len() {
        return Err(error(
            SnapshotErrorKind::NonCanonicalEncoding,
            "compressed payload must contain exactly one zstd frame without trailing bytes",
        ));
    }
    let content_size = zstd::zstd_safe::get_frame_content_size(compressed).map_err(|_| {
        error(
            SnapshotErrorKind::DecompressionFailed,
            "zstd frame content-size header is invalid",
        )
    })?;
    if content_size.is_some() {
        return Err(error(
            SnapshotErrorKind::NonCanonicalEncoding,
            "single-key v1 zstd frame must use streaming canonical encoding without content size",
        ));
    }
    if zstd::zstd_safe::get_dict_id_from_frame(compressed).is_some() {
        return Err(error(
            SnapshotErrorKind::NonCanonicalEncoding,
            "single-key v1 zstd frame must not reference a dictionary",
        ));
    }
    Ok(())
}

struct EnvelopeWriter {
    bytes: Vec<u8>,
    compressed_hasher: Sha256,
    compressed_len: u64,
    max_compressed_bytes: Option<u64>,
    max_envelope_bytes: Option<u64>,
    limit_exceeded: bool,
}

impl Write for EnvelopeWriter {
    fn write(&mut self, buffer: &[u8]) -> io::Result<usize> {
        let buffer_u64 = u64::try_from(buffer.len())
            .map_err(|_| io::Error::other("compressed write length overflows u64"))?;
        let next_compressed = self
            .compressed_len
            .checked_add(buffer_u64)
            .ok_or_else(|| io::Error::other("compressed length overflows u64"))?;
        let current_bytes_u64 = u64::try_from(self.bytes.len())
            .map_err(|_| io::Error::other("envelope length overflows u64"))?;
        let next_envelope = current_bytes_u64
            .checked_add(buffer_u64)
            .and_then(|value| value.checked_add(CHECKSUM_LEN as u64))
            .ok_or_else(|| io::Error::other("envelope length overflows u64"))?;
        let exceeds_compressed = self
            .max_compressed_bytes
            .is_some_and(|maximum| next_compressed > maximum);
        let exceeds_envelope = self
            .max_envelope_bytes
            .is_some_and(|maximum| next_envelope > maximum);
        if exceeds_compressed || exceeds_envelope {
            self.limit_exceeded = true;
            return Err(io::Error::other(
                "compressed snapshot exceeds configured physical maximum",
            ));
        }
        self.bytes.extend_from_slice(buffer);
        self.compressed_hasher.update(buffer);
        self.compressed_len = next_compressed;
        Ok(buffer.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn configure_zstd_encoder<W>(encoder: &mut zstd::stream::write::Encoder<'_, W>) -> io::Result<()>
where
    W: Write,
{
    encoder.window_log(u32::from(SINGLE_KEY_ZSTD_WINDOW_LOG))?;
    encoder.include_checksum(false)?;
    encoder.include_dictid(false)?;
    encoder.include_contentsize(false)?;
    Ok(())
}

fn new_canonical_encoder(
    expected: &[u8],
) -> Result<zstd::stream::write::Encoder<'static, CanonicalCompareWriter<'_>>, SnapshotError> {
    let writer = CanonicalCompareWriter {
        expected,
        offset: 0,
        mismatch: false,
    };
    let mut encoder = zstd::stream::write::Encoder::new(writer, SINGLE_KEY_ZSTD_COMPRESSION_LEVEL)
        .map_err(|failure| {
            error(
                SnapshotErrorKind::CompressionFailed,
                format!("failed to create canonical zstd verifier: {failure}"),
            )
        })?;
    configure_zstd_encoder(&mut encoder).map_err(|failure| {
        error(
            SnapshotErrorKind::CompressionFailed,
            format!("failed to configure canonical zstd verifier: {failure}"),
        )
    })?;
    Ok(encoder)
}

fn process_state_chunk<W>(
    chunk: &[u8],
    canonical: &mut zstd::stream::write::Encoder<'static, CanonicalCompareWriter<'_>>,
    state_hasher: &mut Sha256,
    actual_len: &mut u64,
    declared_len: u64,
    writer: &mut W,
) -> Result<(), SnapshotError>
where
    W: Write + ?Sized,
{
    let chunk_u64 = u64::try_from(chunk.len()).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "state chunk length overflows u64",
        )
    })?;
    let next_len = actual_len.checked_add(chunk_u64).ok_or_else(|| {
        error(
            SnapshotErrorKind::PayloadLengthMismatch,
            "state length overflows u64",
        )
    })?;
    if next_len > declared_len {
        return Err(error(
            SnapshotErrorKind::PayloadLengthMismatch,
            "decompressed state exceeds envelope declaration",
        ));
    }
    if let Err(failure) = canonical.write_all(chunk) {
        if canonical.get_ref().mismatch {
            return Err(error(
                SnapshotErrorKind::NonCanonicalEncoding,
                "compressed payload is not the canonical v1 zstd encoding",
            ));
        }
        return Err(error(
            SnapshotErrorKind::CompressionFailed,
            format!("canonical zstd verification failed: {failure}"),
        ));
    }
    state_hasher.update(chunk);
    writer.write_all(chunk).map_err(|failure| {
        error(
            SnapshotErrorKind::TargetWriteFailed,
            format!("snapshot output write failed: {failure}"),
        )
    })?;
    *actual_len = next_len;
    Ok(())
}

fn finish_canonical_encoder(
    canonical: zstd::stream::write::Encoder<'static, CanonicalCompareWriter<'_>>,
    expected: &[u8],
) -> Result<(), SnapshotError> {
    let writer = match canonical.try_finish() {
        Ok(writer) => writer,
        Err((encoder, failure)) => {
            if encoder.get_ref().mismatch {
                return Err(error(
                    SnapshotErrorKind::NonCanonicalEncoding,
                    "compressed payload is not the canonical v1 zstd encoding",
                ));
            }
            return Err(error(
                SnapshotErrorKind::CompressionFailed,
                format!("canonical zstd verification failed: {failure}"),
            ));
        }
    };
    if writer.mismatch || writer.offset != expected.len() {
        return Err(error(
            SnapshotErrorKind::NonCanonicalEncoding,
            "compressed payload length or bytes differ from canonical v1 zstd encoding",
        ));
    }
    Ok(())
}

struct CanonicalCompareWriter<'a> {
    expected: &'a [u8],
    offset: usize,
    mismatch: bool,
}

impl Write for CanonicalCompareWriter<'_> {
    fn write(&mut self, buffer: &[u8]) -> io::Result<usize> {
        if self.mismatch {
            return Err(io::Error::other("canonical zstd output already mismatched"));
        }
        let end = match self.offset.checked_add(buffer.len()) {
            Some(end) => end,
            None => {
                self.mismatch = true;
                return Err(io::Error::other("canonical zstd output length overflows"));
            }
        };
        let expected = match self.expected.get(self.offset..end) {
            Some(expected) => expected,
            None => {
                self.mismatch = true;
                return Err(io::Error::other(
                    "canonical zstd output is longer than compressed payload",
                ));
            }
        };
        if expected != buffer {
            self.mismatch = true;
            return Err(io::Error::other(
                "canonical zstd output differs from compressed payload",
            ));
        }
        self.offset = end;
        Ok(buffer.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn build_header(
    core_build_id_len: u16,
    state_len: u64,
    compressed_len: u64,
    state_sha256: [u8; 32],
    compressed_sha256: [u8; 32],
) -> [u8; FIXED_HEADER_LEN] {
    let mut header = [0_u8; FIXED_HEADER_LEN];
    header[0..8].copy_from_slice(ENVELOPE_MAGIC);
    header[8..12].copy_from_slice(&SINGLE_KEY_SCHEMA_VERSION.to_be_bytes());
    header[12..16].copy_from_slice(&ENVELOPE_FLAGS_ZERO.to_be_bytes());
    header[16..24].copy_from_slice(&state_len.to_be_bytes());
    header[24..32].copy_from_slice(&compressed_len.to_be_bytes());
    header[32..64].copy_from_slice(&state_sha256);
    header[64..96].copy_from_slice(&compressed_sha256);
    header[96..98].copy_from_slice(&core_build_id_len.to_be_bytes());
    header[98] = ZSTD_CODEC_ID;
    header[99] = u8::from_be_bytes(
        i8::try_from(SINGLE_KEY_ZSTD_COMPRESSION_LEVEL)
            .unwrap_or(0)
            .to_be_bytes(),
    );
    header[100] = SINGLE_KEY_ZSTD_WINDOW_LOG;
    header[101] = FRAME_COUNT;
    header
}

fn ensure_envelope_minimum(
    prefix_len: usize,
    limits: SingleKeySnapshotLimits,
) -> Result<(), SnapshotError> {
    let minimum_envelope = prefix_len
        .checked_add(CHECKSUM_LEN)
        .and_then(|value| u64::try_from(value).ok())
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "minimum envelope overflows",
            )
        })?;
    if limits
        .max_envelope_bytes
        .is_some_and(|maximum| minimum_envelope > maximum)
    {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "configured envelope maximum is smaller than fixed envelope structure",
        ));
    }
    Ok(())
}

fn validate_limits(limits: SingleKeySnapshotLimits) -> Result<(), SnapshotError> {
    if limits.max_state_bytes == Some(0)
        || limits.max_compressed_bytes == Some(0)
        || limits.max_envelope_bytes == Some(0)
        || limits.max_core_build_id_bytes == 0
        || limits.max_core_build_id_bytes > usize::from(u16::MAX)
        || limits.max_zstd_window_log < SINGLE_KEY_ZSTD_WINDOW_LOG
        || limits.max_zstd_window_log > 31
    {
        return Err(error(
            SnapshotErrorKind::InvalidLimits,
            "single-key limits must be positive and within wire-compatible physical bounds",
        ));
    }
    Ok(())
}

fn validate_core_build_id(
    core_build_id: &str,
    limits: SingleKeySnapshotLimits,
) -> Result<(), SnapshotError> {
    if core_build_id.is_empty() {
        return Err(error(
            SnapshotErrorKind::InvalidCoreBuildId,
            "coreBuildId must not be empty",
        ));
    }
    if core_build_id.len() > limits.max_core_build_id_bytes {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "coreBuildId length exceeds configured physical maximum",
        ));
    }
    if !core_build_id
        .bytes()
        .all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(error(
            SnapshotErrorKind::InvalidCoreBuildId,
            "coreBuildId must be visible ASCII without spaces",
        ));
    }
    Ok(())
}

fn encode_storage_text(envelope: &[u8]) -> Result<String, SnapshotError> {
    let encoded_len = envelope.len().div_ceil(3).checked_mul(4).ok_or_else(|| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "text length overflows usize",
        )
    })?;
    let total_len = SINGLE_KEY_TEXT_PREFIX
        .len()
        .checked_add(encoded_len)
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::LimitExceeded,
                "text length overflows usize",
            )
        })?;
    let mut output = String::new();
    output.try_reserve_exact(total_len).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "unable to reserve stable text output",
        )
    })?;
    output.push_str(SINGLE_KEY_TEXT_PREFIX);

    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    for chunk in envelope.chunks(3) {
        let first = chunk[0];
        let second = chunk.get(1).copied().unwrap_or(0);
        let third = chunk.get(2).copied().unwrap_or(0);
        output.push(char::from(ALPHABET[usize::from(first >> 2)]));
        output.push(char::from(
            ALPHABET[usize::from(((first & 0x03) << 4) | (second >> 4))],
        ));
        if chunk.len() >= 2 {
            output.push(char::from(
                ALPHABET[usize::from(((second & 0x0f) << 2) | (third >> 6))],
            ));
        } else {
            output.push('=');
        }
        if chunk.len() == 3 {
            output.push(char::from(ALPHABET[usize::from(third & 0x3f)]));
        } else {
            output.push('=');
        }
    }
    Ok(output)
}

fn decode_storage_text(
    text: &str,
    limits: SingleKeySnapshotLimits,
) -> Result<Vec<u8>, SnapshotError> {
    let encoded = text.strip_prefix(SINGLE_KEY_TEXT_PREFIX).ok_or_else(|| {
        error(
            SnapshotErrorKind::InvalidSnapshotText,
            "stable snapshot text prefix is invalid",
        )
    })?;
    if encoded.is_empty() || encoded.len() % 4 != 0 {
        return Err(error(
            SnapshotErrorKind::InvalidSnapshotText,
            "stable snapshot Base64 length is invalid",
        ));
    }
    let bytes = encoded.as_bytes();
    let padding = if bytes.ends_with(b"==") {
        2_usize
    } else if bytes.ends_with(b"=") {
        1_usize
    } else {
        0_usize
    };
    let group_count = bytes.len() / 4;
    let decoded_len = group_count
        .checked_mul(3)
        .and_then(|value| value.checked_sub(padding))
        .ok_or_else(|| {
            error(
                SnapshotErrorKind::InvalidSnapshotText,
                "Base64 length underflows",
            )
        })?;
    let decoded_len_u64 = u64::try_from(decoded_len).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "decoded envelope length overflows u64",
        )
    })?;
    if limits
        .max_envelope_bytes
        .is_some_and(|maximum| decoded_len_u64 > maximum)
    {
        return Err(error(
            SnapshotErrorKind::LimitExceeded,
            "stable snapshot text exceeds configured envelope maximum",
        ));
    }
    let mut output = Vec::new();
    output.try_reserve_exact(decoded_len).map_err(|_| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "unable to reserve decoded envelope",
        )
    })?;

    for (index, chunk) in bytes.chunks_exact(4).enumerate() {
        let is_last = index == group_count.saturating_sub(1);
        let first = base64_value(chunk[0])?;
        let second = base64_value(chunk[1])?;
        if chunk[2] == b'=' {
            if !is_last || chunk[3] != b'=' || (second & 0x0f) != 0 {
                return Err(error(
                    SnapshotErrorKind::InvalidSnapshotText,
                    "stable snapshot Base64 padding is non-canonical",
                ));
            }
            output.push((first << 2) | (second >> 4));
            continue;
        }
        let third = base64_value(chunk[2])?;
        if chunk[3] == b'=' {
            if !is_last || (third & 0x03) != 0 {
                return Err(error(
                    SnapshotErrorKind::InvalidSnapshotText,
                    "stable snapshot Base64 padding is non-canonical",
                ));
            }
            output.push((first << 2) | (second >> 4));
            output.push((second << 4) | (third >> 2));
            continue;
        }
        let fourth = base64_value(chunk[3])?;
        output.push((first << 2) | (second >> 4));
        output.push((second << 4) | (third >> 2));
        output.push((third << 6) | fourth);
    }
    Ok(output)
}

fn base64_value(value: u8) -> Result<u8, SnapshotError> {
    match value {
        b'A'..=b'Z' => Ok(value.wrapping_sub(b'A')),
        b'a'..=b'z' => Ok(value.wrapping_sub(b'a').wrapping_add(26)),
        b'0'..=b'9' => Ok(value.wrapping_sub(b'0').wrapping_add(52)),
        b'+' => Ok(62),
        b'/' => Ok(63),
        _ => Err(error(
            SnapshotErrorKind::InvalidSnapshotText,
            "stable snapshot Base64 character is invalid",
        )),
    }
}

fn field<const N: usize>(bytes: &[u8], offset: usize) -> Result<[u8; N], SnapshotError> {
    let end = offset.checked_add(N).ok_or_else(|| {
        error(
            SnapshotErrorKind::LimitExceeded,
            "field offset overflows usize",
        )
    })?;
    let slice = bytes.get(offset..end).ok_or_else(|| {
        error(
            SnapshotErrorKind::Truncated,
            "single-key envelope ended before fixed field",
        )
    })?;
    slice.try_into().map_err(|_| {
        error(
            SnapshotErrorKind::InvalidSingleKeySnapshot,
            "fixed field has unexpected length",
        )
    })
}

fn error(kind: SnapshotErrorKind, diagnostic: impl Into<String>) -> SnapshotError {
    SnapshotError::new(kind, diagnostic)
}
